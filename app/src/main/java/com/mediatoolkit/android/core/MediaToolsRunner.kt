package com.mediatoolkit.android.core

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

data class ToolRunResult(
    val success: Boolean,
    val message: String,
    val outputPath: String = "",
    val outputUri: String = "",
    val outputSizeBytes: Long = 0L
)

class MediaToolsRunner(
    private val context: Context,
    private val nativeTools: NativeTools,
    private val engine: DownloadEngine
) {

    fun getDisplayName(uri: Uri): String {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = c.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "input_media" } ?: "input_media"
    }

    private fun stageUriToFile(uri: Uri, workDir: File, prefix: String): File {
        val displayName = getDisplayName(uri)
        val ext = displayName.substringAfterLast('.', "").lowercase().take(8)
        val safeExt = if (ext.matches(Regex("[a-z0-9]+"))) ".$ext" else ".bin"
        val dest = File(workDir, "${prefix}$safeExt")
        context.contentResolver.openInputStream(uri)?.use { inp ->
            FileOutputStream(dest).use { out -> inp.copyTo(out, 65536) }
        } ?: throw IllegalStateException("Could not open selected file: $displayName")
        if (!dest.isFile || dest.length() <= 0L) {
            throw IllegalStateException("Selected file is empty: $displayName")
        }
        return dest
    }

    private fun newWorkDir(): File = File(context.cacheDir, "mtk_tools_${System.currentTimeMillis()}").apply { mkdirs() }

    suspend fun runRemux(
        videoUri: Uri,
        audioUri: Uri?,
        subUri: Uri?,
        outputBaseName: String,
        outputFormat: String,
        onLog: (String) -> Unit,
        isCanceled: () -> Boolean
    ): ToolRunResult = withContext(Dispatchers.IO) {
        val workDir = newWorkDir()
        try {
            val fmt = if (outputFormat.equals("mkv", true)) "mkv" else "mp4"
            onLog("Staging selected input files...")
            val vFile = stageUriToFile(videoUri, workDir, "video")
            val aFile = audioUri?.let { stageUriToFile(it, workDir, "audio") }
            val sFile = subUri?.let { stageUriToFile(it, workDir, "sub") }

            val safeName = CommandParser.sanitizeFilename(outputBaseName)
                .ifBlank { "remux_${System.currentTimeMillis() / 1000}" }
            val outFile = File(workDir, "$safeName.$fmt")

            val args = mutableListOf("-hide_banner", "-y", "-i", vFile.absolutePath)
            var inputIdx = 1
            var audioInputIdx = -1
            var subInputIdx = -1
            if (aFile != null) {
                args += listOf("-i", aFile.absolutePath)
                audioInputIdx = inputIdx++
            }
            if (sFile != null) {
                args += listOf("-i", sFile.absolutePath)
                subInputIdx = inputIdx++
            }

            args += listOf("-map", "0:v:0?")
            if (audioInputIdx >= 0) {
                args += listOf("-map", "$audioInputIdx:a:0?")
            } else {
                args += listOf("-map", "0:a?")
            }
            if (subInputIdx >= 0) {
                args += listOf("-map", "$subInputIdx:s:0?")
            } else {
                args += listOf("-map", "0:s?")
            }

            args += listOf("-c:v", "copy", "-c:a", "copy")
            if (subInputIdx >= 0) {
                args += listOf("-c:s", if (fmt == "mp4") "mov_text" else "copy")
            } else {
                args += listOf("-c:s", if (fmt == "mp4") "mov_text" else "copy")
            }
            if (fmt == "mp4") args += listOf("-movflags", "+faststart")
            args += outFile.absolutePath

            onLog("Running FFmpeg lossless remux -> $safeName.$fmt...")
            val code = nativeTools.runProcess(nativeTools.ffmpegBinary, args, onLog, isCanceled)
            if (isCanceled()) return@withContext ToolRunResult(false, "Canceled.")
            if (code != 0 || !outFile.isFile || outFile.length() <= 0L) {
                return@withContext ToolRunResult(false, "FFmpeg remux failed (exit code $code). Check logs.")
            }

            val (path, uriStr, bytes) = engine.exportToPublicDownloads(outFile, "$safeName.$fmt")
            if (bytes <= 0L) return@withContext ToolRunResult(false, "Export verification failed (0 KB).")
            onLog("Saved -> $path (${FormatUtils.formatBytes(bytes)}) ✓")
            ToolRunResult(true, "Saved $safeName.$fmt (${FormatUtils.formatBytes(bytes)})", path, uriStr, bytes)
        } catch (e: Exception) {
            onLog("ERROR: ${e.message}")
            ToolRunResult(false, e.message ?: "Remux failed")
        } finally {
            workDir.deleteRecursively()
        }
    }

    suspend fun runTrim(
        inputUri: Uri,
        startTime: String,
        endTime: String,
        reencode: Boolean,
        outputBaseName: String,
        onLog: (String) -> Unit,
        isCanceled: () -> Boolean
    ): ToolRunResult = withContext(Dispatchers.IO) {
        val workDir = newWorkDir()
        try {
            onLog("Staging input media...")
            val inFile = stageUriToFile(inputUri, workDir, "trim_in")
            val ext = inFile.extension.lowercase().ifBlank { "mp4" }
            val outExt = if (ext in setOf("mp4", "mkv", "m4a", "mp3", "mov", "webm")) ext else "mp4"
            val safeName = CommandParser.sanitizeFilename(outputBaseName)
                .ifBlank { "trimmed_${System.currentTimeMillis() / 1000}" }
            val outFile = File(workDir, "$safeName.$outExt")

            val args = mutableListOf("-hide_banner", "-y")
            if (startTime.isNotBlank()) args += listOf("-ss", startTime.trim())
            args += listOf("-i", inFile.absolutePath)
            if (endTime.isNotBlank()) args += listOf("-to", endTime.trim())
            if (reencode) {
                args += listOf("-c:v", "libx264", "-preset", "veryfast", "-crf", "22", "-c:a", "aac", "-b:a", "192k")
            } else {
                args += listOf("-c", "copy")
            }
            if (outExt == "mp4") args += listOf("-movflags", "+faststart")
            args += outFile.absolutePath

            onLog("Running FFmpeg trim (${if (reencode) "accurate re-encode" else "lossless copy"})...")
            val code = nativeTools.runProcess(nativeTools.ffmpegBinary, args, onLog, isCanceled)
            if (isCanceled()) return@withContext ToolRunResult(false, "Canceled.")
            if (code != 0 || !outFile.isFile || outFile.length() <= 0L) {
                return@withContext ToolRunResult(false, "FFmpeg trim failed (exit code $code).")
            }

            val (path, uriStr, bytes) = engine.exportToPublicDownloads(outFile, "$safeName.$outExt")
            if (bytes <= 0L) return@withContext ToolRunResult(false, "Export verification failed (0 KB).")
            onLog("Saved -> $path (${FormatUtils.formatBytes(bytes)}) ✓")
            ToolRunResult(true, "Trimmed -> $safeName.$outExt (${FormatUtils.formatBytes(bytes)})", path, uriStr, bytes)
        } catch (e: Exception) {
            onLog("ERROR: ${e.message}")
            ToolRunResult(false, e.message ?: "Trim failed")
        } finally {
            workDir.deleteRecursively()
        }
    }

    suspend fun runExtractAudio(
        inputUri: Uri,
        mode: String, // "m4a_copy" | "m4a_aac" | "mp3"
        outputBaseName: String,
        onLog: (String) -> Unit,
        isCanceled: () -> Boolean
    ): ToolRunResult = withContext(Dispatchers.IO) {
        val workDir = newWorkDir()
        try {
            onLog("Staging input media...")
            val inFile = stageUriToFile(inputUri, workDir, "audio_src")
            val outExt = if (mode == "mp3") "mp3" else "m4a"
            val safeName = CommandParser.sanitizeFilename(outputBaseName)
                .ifBlank { "audio_${System.currentTimeMillis() / 1000}" }
            val outFile = File(workDir, "$safeName.$outExt")

            val args = mutableListOf("-hide_banner", "-y", "-i", inFile.absolutePath, "-vn")
            when (mode) {
                "m4a_copy" -> args += listOf("-c:a", "copy")
                "mp3" -> args += listOf("-c:a", "libmp3lame", "-b:a", "192k")
                else -> args += listOf("-c:a", "aac", "-b:a", "192k")
            }
            args += outFile.absolutePath

            onLog("Extracting audio ($mode) -> $safeName.$outExt...")
            val code = nativeTools.runProcess(nativeTools.ffmpegBinary, args, onLog, isCanceled)
            if (isCanceled()) return@withContext ToolRunResult(false, "Canceled.")
            if (code != 0 || !outFile.isFile || outFile.length() <= 0L) {
                return@withContext ToolRunResult(false, "Audio extraction failed (exit code $code). Try M4A (AAC 192k).")
            }

            val (path, uriStr, bytes) = engine.exportToPublicDownloads(outFile, "$safeName.$outExt")
            if (bytes <= 0L) return@withContext ToolRunResult(false, "Export verification failed (0 KB).")
            onLog("Saved -> $path (${FormatUtils.formatBytes(bytes)}) ✓")
            ToolRunResult(true, "Extracted -> $safeName.$outExt (${FormatUtils.formatBytes(bytes)})", path, uriStr, bytes)
        } catch (e: Exception) {
            onLog("ERROR: ${e.message}")
            ToolRunResult(false, e.message ?: "Extract audio failed")
        } finally {
            workDir.deleteRecursively()
        }
    }

    suspend fun runCompress(
        inputUri: Uri,
        preset: String, // "720p" | "480p" | "same_crf26"
        outputBaseName: String,
        onLog: (String) -> Unit,
        isCanceled: () -> Boolean
    ): ToolRunResult = withContext(Dispatchers.IO) {
        val workDir = newWorkDir()
        try {
            onLog("Staging input video...")
            val inFile = stageUriToFile(inputUri, workDir, "comp_in")
            val safeName = CommandParser.sanitizeFilename(outputBaseName)
                .ifBlank { "compressed_${System.currentTimeMillis() / 1000}" }
            val outFile = File(workDir, "$safeName.mp4")

            val args = mutableListOf("-hide_banner", "-y", "-i", inFile.absolutePath)
            when (preset) {
                "720p" -> args += listOf("-vf", "scale=-2:'min(720,ih)'", "-c:v", "libx264", "-preset", "veryfast", "-crf", "24", "-c:a", "aac", "-b:a", "128k")
                "480p" -> args += listOf("-vf", "scale=-2:'min(480,ih)'", "-c:v", "libx264", "-preset", "veryfast", "-crf", "26", "-c:a", "aac", "-b:a", "96k")
                else -> args += listOf("-c:v", "libx264", "-preset", "veryfast", "-crf", "26", "-c:a", "aac", "-b:a", "128k")
            }
            args += listOf("-movflags", "+faststart", outFile.absolutePath)

            onLog("Compressing video ($preset) -> $safeName.mp4...")
            val code = nativeTools.runProcess(nativeTools.ffmpegBinary, args, onLog, isCanceled)
            if (isCanceled()) return@withContext ToolRunResult(false, "Canceled.")
            if (code != 0 || !outFile.isFile || outFile.length() <= 0L) {
                return@withContext ToolRunResult(false, "Compression failed (exit code $code).")
            }

            val (path, uriStr, bytes) = engine.exportToPublicDownloads(outFile, "$safeName.mp4")
            if (bytes <= 0L) return@withContext ToolRunResult(false, "Export verification failed (0 KB).")
            onLog("Saved -> $path (${FormatUtils.formatBytes(bytes)}) ✓")
            ToolRunResult(true, "Compressed -> $safeName.mp4 (${FormatUtils.formatBytes(bytes)})", path, uriStr, bytes)
        } catch (e: Exception) {
            onLog("ERROR: ${e.message}")
            ToolRunResult(false, e.message ?: "Compression failed")
        } finally {
            workDir.deleteRecursively()
        }
    }

    suspend fun runLocalDecrypt(
        inputUri: Uri,
        keysText: String,
        outputBaseName: String,
        onLog: (String) -> Unit,
        isCanceled: () -> Boolean
    ): ToolRunResult = withContext(Dispatchers.IO) {
        val workDir = newWorkDir()
        try {
            val keys = keysText.lines().mapNotNull { line ->
                val norm = CommandParser.normalizeKey(line)
                norm.ifBlank { null }
            }
            if (keys.isEmpty()) {
                return@withContext ToolRunResult(false, "Enter at least one KID:KEY pair.")
            }

            onLog("Staging encrypted file...")
            val inFile = stageUriToFile(inputUri, workDir, "enc_in")
            val ext = inFile.extension.lowercase().ifBlank { "mp4" }
            val safeName = CommandParser.sanitizeFilename(outputBaseName)
                .ifBlank { "decrypted_${System.currentTimeMillis() / 1000}" }
            val outFile = File(workDir, "$safeName.$ext")

            val ok = nativeTools.runMp4Decrypt(
                keys = keys,
                inputFile = inFile,
                outputFile = outFile,
                onLog = onLog,
                isCanceled = isCanceled
            )
            if (isCanceled()) return@withContext ToolRunResult(false, "Canceled.")
            if (!ok) {
                return@withContext ToolRunResult(false, "mp4decrypt failed — verify your KID:KEY values.")
            }

            val (path, uriStr, bytes) = engine.exportToPublicDownloads(outFile, "$safeName.$ext")
            if (bytes <= 0L) return@withContext ToolRunResult(false, "Export verification failed (0 KB).")
            onLog("Decrypted & saved -> $path (${FormatUtils.formatBytes(bytes)}) ✓")
            ToolRunResult(true, "Decrypted -> $safeName.$ext (${FormatUtils.formatBytes(bytes)})", path, uriStr, bytes)
        } catch (e: Exception) {
            onLog("ERROR: ${e.message}")
            ToolRunResult(false, e.message ?: "Decryption failed")
        } finally {
            workDir.deleteRecursively()
        }
    }

    suspend fun runInspect(
        inputUri: Uri,
        onLog: (String) -> Unit,
        isCanceled: () -> Boolean
    ): ToolRunResult = withContext(Dispatchers.IO) {
        val workDir = newWorkDir()
        try {
            val display = getDisplayName(inputUri)
            onLog("Inspecting: $display")
            val inFile = stageUriToFile(inputUri, workDir, "inspect")
            onLog("File Size: ${FormatUtils.formatBytes(inFile.length())}")
            nativeTools.runProcess(
                nativeTools.ffmpegBinary,
                listOf("-hide_banner", "-i", inFile.absolutePath),
                onLog = { line ->
                    if (!line.contains("At least one output file must be specified")) {
                        onLog(line)
                    }
                },
                isCanceled = isCanceled
            )
            ToolRunResult(true, "Inspected $display")
        } catch (e: Exception) {
            onLog("ERROR: ${e.message}")
            ToolRunResult(false, e.message ?: "Inspect failed")
        } finally {
            workDir.deleteRecursively()
        }
    }
}
