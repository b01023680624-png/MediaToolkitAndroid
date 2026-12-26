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

    // Reuse the staged local copy when user runs "Test 10s Sample" followed by full "Smart Compress"
    // on the same 4+ GB video, avoiding copying gigabytes twice.
    @Volatile
    private var cachedStageUri: String = ""
    @Volatile
    private var cachedStageFile: File? = null

    fun clearStagedCache() {
        cachedStageUri = ""
        try {
            cachedStageFile?.parentFile?.deleteRecursively()
        } catch (_: Exception) {
        }
        cachedStageFile = null
    }

    private fun stageUriCached(uri: Uri, onLog: (String) -> Unit): File {
        val uriStr = uri.toString()
        val existing = cachedStageFile
        if (cachedStageUri == uriStr && existing != null && existing.isFile && existing.length() > 0L) {
            onLog("Using already-staged local copy (${FormatUtils.formatBytes(existing.length())})...")
            return existing
        }
        clearStagedCache()
        val dir = File(context.cacheDir, "mtk_stage_cache").apply { mkdirs() }
        val display = getDisplayName(uri)
        onLog("Staging $display for native FFmpeg...")
        val f = stageUriToFile(uri, dir, "staged_input")
        onLog("Staged ${FormatUtils.formatBytes(f.length())} ✓")
        cachedStageUri = uriStr
        cachedStageFile = f
        return f
    }

    suspend fun probeMedia(inputFile: File): MediaProbeSummary = withContext(Dispatchers.IO) {
        val lines = mutableListOf<String>()
        try {
            nativeTools.runProcess(
                nativeTools.ffmpegBinary,
                listOf("-hide_banner", "-i", inputFile.absolutePath),
                onLog = { lines += it },
                isCanceled = { false }
            )
        } catch (_: Exception) {
        }
        SmartEncoder.parseInspectOutput(lines)
    }

    /**
     * Runs SmartEncoder on a local File (used by both Tools -> Smart Compress AND post-download Auto-Compress).
     * Automatically falls back from Hardware HEVC to fast libx265 if MediaCodec CLI is unavailable.
     */
    suspend fun runSmartCompressOnLocalFile(
        inputFile: File,
        outputFile: File,
        config: SmartCompressConfig,
        onLog: (String) -> Unit,
        onProgress: (EncodeProgressUpdate) -> Unit,
        isCanceled: () -> Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        val probe = probeMedia(inputFile)
        onLog(
            "Source: ${probe.videoCodec.ifBlank { "video" }} ${probe.width}x${probe.height} • " +
                "${probe.formattedDuration()} • ${FormatUtils.formatBytes(inputFile.length())} • " +
                "${probe.audioStreams} audio, ${probe.subtitleStreams} sub(s)"
        )

        suspend fun attemptEncode(hwEncoder: String?): Boolean {
            if (outputFile.exists()) outputFile.delete()
            val args = SmartEncoder.buildFfmpegArgs(
                inputFile = inputFile,
                outputFile = outputFile,
                config = config,
                probe = probe,
                hardwareEncoderName = hwEncoder
            )
            val label = hwEncoder ?: config.codec.label
            onLog("Running FFmpeg ($label) -> ${outputFile.name}...")
            val code = nativeTools.runProcess(
                bin = nativeTools.ffmpegBinary,
                args = args,
                onLog = { line ->
                    val upd = SmartEncoder.parseProgressLine(line, probe.durationSec)
                    if (upd != null) {
                        onProgress(upd)
                    } else if (!line.startsWith("frame=")) {
                        onLog(line)
                    }
                },
                isCanceled = isCanceled
            )
            if (isCanceled()) {
                outputFile.delete()
                return false
            }
            return code == 0 && outputFile.isFile && outputFile.length() > 0L
        }

        when (config.codec) {
            VideoCodecChoice.HW_AV1 -> {
                if (attemptEncode("av1_mediacodec") || isCanceled()) return@withContext !isCanceled()
                onLog("Hardware AV1 unavailable on this device — trying Hardware HEVC (hevc_mediacodec)...")
                if (attemptEncode("hevc_mediacodec") || isCanceled()) return@withContext !isCanceled()
                onLog("Hardware HEVC unavailable — falling back to fast libx265...")
                attemptEncode(null)
            }
            VideoCodecChoice.HW_HEVC -> {
                if (attemptEncode("hevc_mediacodec") || isCanceled()) return@withContext !isCanceled()
                onLog("Hardware HEVC unavailable in CLI mode — switching cleanly to fast libx265...")
                attemptEncode(null)
            }
            else -> attemptEncode(null)
        }
    }

    suspend fun runPreviewSample(
        inputUri: Uri,
        config: SmartCompressConfig,
        onLog: (String) -> Unit,
        isCanceled: () -> Boolean
    ): PreviewSampleResult = withContext(Dispatchers.IO) {
        try {
            val inFile = stageUriCached(inputUri, onLog)
            val originalBytes = inFile.length()
            val probe = probeMedia(inFile)
            val sampleDur = if (probe.durationSec > 12.0) 10.0 else (probe.durationSec * 0.5).coerceAtLeast(3.0)
            val sampleStart = if (probe.durationSec > 35.0) probe.durationSec * 0.35 else 0.0

            val previewDir = File(context.cacheDir, "previews").apply { mkdirs() }
            previewDir.listFiles()?.forEach { it.delete() }
            val ext = config.effectiveContainer()
            val outFile = File(previewDir, "sample_${System.currentTimeMillis()}.$ext")

            onLog(
                "Encoding ${sampleDur.toInt()}s sample starting at ${FormatUtils.formatEta(sampleStart.toLong()).ifBlank { "00:00" }} " +
                    "(${config.summary()})..."
            )

            suspend fun trySample(hwEncoder: String?): Boolean {
                if (outFile.exists()) outFile.delete()
                val args = SmartEncoder.buildFfmpegArgs(
                    inputFile = inFile,
                    outputFile = outFile,
                    config = config,
                    probe = probe,
                    hardwareEncoderName = hwEncoder,
                    sampleStartSec = sampleStart,
                    sampleDurationSec = sampleDur
                )
                val code = nativeTools.runProcess(nativeTools.ffmpegBinary, args, onLog, isCanceled)
                return !isCanceled() && code == 0 && outFile.isFile && outFile.length() > 0L
            }

            val ok = when (config.codec) {
                VideoCodecChoice.HW_AV1 -> {
                    val av1 = trySample("av1_mediacodec")
                    if (av1 || isCanceled()) av1 else {
                        onLog("Hardware AV1 sample unavailable — trying Hardware HEVC...")
                        val hevc = trySample("hevc_mediacodec")
                        if (hevc || isCanceled()) hevc else {
                            onLog("Hardware HEVC sample unavailable — testing fast libx265 fallback...")
                            trySample(null)
                        }
                    }
                }
                VideoCodecChoice.HW_HEVC -> {
                    val hw = trySample("hevc_mediacodec")
                    if (!hw && !isCanceled()) {
                        onLog("Hardware HEVC sample unavailable — testing fast libx265 fallback...")
                        trySample(null)
                    } else hw
                }
                else -> trySample(null)
            }

            if (isCanceled()) return@withContext PreviewSampleResult(false, "Preview canceled.")
            if (!ok) return@withContext PreviewSampleResult(false, "Could not encode 10s sample — check logs.")

            val sampleBytes = outFile.length()
            val estFull = SmartEncoder.estimateFullSizeFromSample(sampleBytes, sampleDur, probe.durationSec)
            val savingsPct = if (originalBytes > 0L && estFull > 0L) {
                (((originalBytes - estFull).toDouble() / originalBytes.toDouble()) * 100.0).toInt().coerceIn(-100, 99)
            } else 0

            val msg = if (estFull > 0L) {
                "10s sample ready (${FormatUtils.formatBytes(sampleBytes)}) • Estimated full size: ~${FormatUtils.formatBytes(estFull)} " +
                    "(from ${FormatUtils.formatBytes(originalBytes)}, ${if (savingsPct >= 0) "$savingsPct% smaller" else "${-savingsPct}% larger"})"
            } else {
                "10s sample ready (${FormatUtils.formatBytes(sampleBytes)})"
            }
            onLog("$msg ✓")
            PreviewSampleResult(
                success = true,
                message = msg,
                previewFilePath = outFile.absolutePath,
                sampleSizeBytes = sampleBytes,
                estimatedFullBytes = estFull,
                originalBytes = originalBytes,
                estimatedSavingsPct = savingsPct
            )
        } catch (e: Exception) {
            onLog("ERROR: ${e.message}")
            PreviewSampleResult(false, e.message ?: "Preview failed")
        }
    }

    suspend fun runSmartCompress(
        inputUri: Uri,
        config: SmartCompressConfig,
        outputBaseName: String,
        originalLibraryItem: LibraryMediaItem?,
        onLog: (String) -> Unit,
        onProgress: (EncodeProgressUpdate) -> Unit,
        isCanceled: () -> Boolean
    ): ToolRunResult = withContext(Dispatchers.IO) {
        val workDir = newWorkDir()
        try {
            val inFile = stageUriCached(inputUri, onLog)
            val origBytes = inFile.length()
            val freeBytes = engine.checkAvailableStorageBytes()
            if (freeBytes < origBytes / 2 + 256L * 1024L * 1024L) {
                return@withContext ToolRunResult(
                    false,
                    "Low free storage (${FormatUtils.formatBytes(freeBytes)} free). Free up space before re-encoding."
                )
            }

            val ext = config.effectiveContainer()
            val safeName = CommandParser.sanitizeFilename(outputBaseName)
                .ifBlank { "compressed_${System.currentTimeMillis() / 1000}" }
            val outFile = File(workDir, "$safeName.$ext")

            val ok = runSmartCompressOnLocalFile(
                inputFile = inFile,
                outputFile = outFile,
                config = config,
                onLog = onLog,
                onProgress = onProgress,
                isCanceled = isCanceled
            )
            if (isCanceled()) return@withContext ToolRunResult(false, "Encoding canceled.")
            if (!ok) return@withContext ToolRunResult(false, "Smart Compress failed — check tool logs.")

            val (path, uriStr, bytes) = engine.exportToPublicDownloads(outFile, "$safeName.$ext")
            if (bytes <= 0L) return@withContext ToolRunResult(false, "Export verification failed (0 KB).")

            val savedPct = if (origBytes > 0L) {
                (((origBytes - bytes).toDouble() / origBytes.toDouble()) * 100.0).toInt()
            } else 0
            val savedNote = if (savedPct > 0) " — $savedPct% smaller!" else ""

            var deletedNote = ""
            if (config.deleteOriginalAfterVerified && originalLibraryItem != null) {
                val deleted = MediaLibraryManager.deleteMedia(context, originalLibraryItem)
                if (deleted) {
                    deletedNote = " (original deleted ✓)"
                    onLog("Verified new file > 0 KB and safely deleted original: ${originalLibraryItem.name}")
                }
            }

            clearStagedCache()
            onLog("Saved -> $path (${FormatUtils.formatBytes(bytes)}$savedNote)$deletedNote ✓")
            ToolRunResult(
                success = true,
                message = "Saved $safeName.$ext (${FormatUtils.formatBytes(bytes)} from ${FormatUtils.formatBytes(origBytes)}$savedNote)$deletedNote",
                outputPath = path,
                outputUri = uriStr,
                outputSizeBytes = bytes
            )
        } catch (e: Exception) {
            onLog("ERROR: ${e.message}")
            ToolRunResult(false, e.message ?: "Smart Compress failed")
        } finally {
            workDir.deleteRecursively()
        }
    }

    suspend fun runCompress(
        inputUri: Uri,
        preset: String, // legacy wrapper
        outputBaseName: String,
        onLog: (String) -> Unit,
        isCanceled: () -> Boolean
    ): ToolRunResult {
        val cfg = when (preset) {
            "720p" -> SmartCompressConfig.fromPreset(CompressPresetId.HEVC_720_COMPACT)
            "480p" -> SmartCompressConfig.fromPreset(CompressPresetId.CUSTOM).copy(maxHeight = 480, crf = 26)
            else -> SmartCompressConfig.fromPreset(CompressPresetId.HEVC_1080_BALANCED)
        }
        return runSmartCompress(inputUri, cfg, outputBaseName, null, onLog, {}, isCanceled)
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
