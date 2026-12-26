package com.mediatoolkit.android.core

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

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
                "${probe.colorPrimaries}/${probe.colorRange} • ${probe.formattedDuration()} • " +
                "${FormatUtils.formatBytes(inputFile.length())} • ${probe.audioStreams} audio, ${probe.subtitleStreams} sub(s)"
        )

        data class EncodeAttempt(
            val label: String,
            val hwEncoder: String?,
            val use10Bit: Boolean,
            val hwBFrames: Boolean,
            val applyHevcBsf: Boolean
        )

        fun buildAttempts(): List<EncodeAttempt> = when (config.codec) {
            VideoCodecChoice.HW_HEVC -> buildList {
                if (config.cinemaSharpTuning) {
                    add(EncodeAttempt("Hardware HEVC VBR + B-frames + BT.709 VUI", "hevc_mediacodec", use10Bit = false, hwBFrames = true, applyHevcBsf = true))
                }
                add(EncodeAttempt("Hardware HEVC VBR + BT.709 VUI", "hevc_mediacodec", use10Bit = false, hwBFrames = false, applyHevcBsf = true))
                add(EncodeAttempt("Hardware HEVC VBR", "hevc_mediacodec", use10Bit = false, hwBFrames = false, applyHevcBsf = false))
                add(EncodeAttempt("Software libx265 fallback", null, use10Bit = false, hwBFrames = false, applyHevcBsf = false))
            }
            VideoCodecChoice.HW_AV1 -> listOf(
                EncodeAttempt("Hardware AV1 VBR", "av1_mediacodec", use10Bit = false, hwBFrames = false, applyHevcBsf = false),
                EncodeAttempt("Hardware HEVC fallback", "hevc_mediacodec", use10Bit = false, hwBFrames = false, applyHevcBsf = true),
                EncodeAttempt("Software libx265 fallback", null, use10Bit = false, hwBFrames = false, applyHevcBsf = false)
            )
            VideoCodecChoice.HEVC_X265 -> buildList {
                if (config.prefer10Bit) {
                    add(EncodeAttempt("x265 10-Bit${if (config.cinemaSharpTuning) " Cinema Sharp" else ""}", null, use10Bit = true, hwBFrames = false, applyHevcBsf = false))
                }
                add(EncodeAttempt("x265${if (config.cinemaSharpTuning) " Cinema Sharp" else ""}", null, use10Bit = false, hwBFrames = false, applyHevcBsf = false))
            }
            VideoCodecChoice.H264_X264 -> listOf(
                EncodeAttempt("H.264 (libx264)", null, use10Bit = false, hwBFrames = false, applyHevcBsf = false)
            )
        }

        val attempts = buildAttempts()
        for ((idx, attempt) in attempts.withIndex()) {
            if (isCanceled()) return@withContext false
            if (outputFile.exists()) outputFile.delete()
            val args = SmartEncoder.buildFfmpegArgs(
                inputFile = inputFile,
                outputFile = outputFile,
                config = config,
                probe = probe,
                hardwareEncoderName = attempt.hwEncoder,
                use10Bit = attempt.use10Bit,
                enableHwBFrames = attempt.hwBFrames,
                applyHevcMetadataBsf = attempt.applyHevcBsf
            )
            onLog("Running FFmpeg (${attempt.label}) -> ${outputFile.name}...")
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
                return@withContext false
            }
            if (code == 0 && outputFile.isFile && outputFile.length() > 0L) {
                return@withContext true
            }
            if (idx < attempts.lastIndex) {
                onLog("${attempt.label} not supported on this device/build — trying ${attempts[idx + 1].label}...")
            }
        }
        false
    }

    suspend fun runPreviewSample(
        inputUri: Uri,
        config: SmartCompressConfig,
        startTimeInput: String = "",
        onLog: (String) -> Unit,
        isCanceled: () -> Boolean
    ): PreviewSampleResult = withContext(Dispatchers.IO) {
        try {
            val sourceDisplay = getDisplayName(inputUri)
            val inFile = stageUriCached(inputUri, onLog)
            val originalBytes = inFile.length()
            val probe = probeMedia(inFile)
            val sampleDur = if (probe.durationSec > 12.0) 10.0 else (probe.durationSec * 0.5).coerceAtLeast(3.0)
            val sampleStart = SmartEncoder.resolveSampleStartSec(startTimeInput, probe.durationSec, sampleDur)

            val previewDir = File(context.cacheDir, "previews").apply { mkdirs() }
            previewDir.listFiles()?.forEach { it.delete() }
            val ext = config.effectiveContainer()
            val outFile = File(previewDir, "sample_${System.currentTimeMillis()}.$ext")

            val startLabel = FormatUtils.formatEta(sampleStart.toLong()).ifBlank { "00:00" }
            onLog(
                "Encoding ${sampleDur.toInt()}s sample starting at $startLabel " +
                    "(${config.summary()} • ${probe.colorPrimaries}/${probe.colorRange})..."
            )

            data class SampleAttempt(
                val label: String,
                val hwEncoder: String?,
                val use10Bit: Boolean,
                val hwBFrames: Boolean,
                val applyHevcBsf: Boolean
            )

            val attempts = when (config.codec) {
                VideoCodecChoice.HW_HEVC -> buildList {
                    if (config.cinemaSharpTuning) {
                        add(SampleAttempt("HW HEVC VBR + B-frames + BT.709 VUI", "hevc_mediacodec", false, true, true))
                    }
                    add(SampleAttempt("HW HEVC VBR + BT.709 VUI", "hevc_mediacodec", false, false, true))
                    add(SampleAttempt("HW HEVC VBR", "hevc_mediacodec", false, false, false))
                    add(SampleAttempt("x265 fallback", null, false, false, false))
                }
                VideoCodecChoice.HW_AV1 -> listOf(
                    SampleAttempt("HW AV1 VBR", "av1_mediacodec", false, false, false),
                    SampleAttempt("HW HEVC fallback", "hevc_mediacodec", false, false, true),
                    SampleAttempt("x265 fallback", null, false, false, false)
                )
                VideoCodecChoice.HEVC_X265 -> buildList {
                    if (config.prefer10Bit) {
                        add(SampleAttempt("x265 10-Bit Cinema Sharp", null, true, false, false))
                    }
                    add(SampleAttempt("x265${if (config.cinemaSharpTuning) " Cinema Sharp" else ""}", null, false, false, false))
                }
                VideoCodecChoice.H264_X264 -> listOf(
                    SampleAttempt("H.264 (libx264)", null, false, false, false)
                )
            }

            var ok = false
            for ((idx, attempt) in attempts.withIndex()) {
                if (isCanceled()) break
                if (outFile.exists()) outFile.delete()
                val args = SmartEncoder.buildFfmpegArgs(
                    inputFile = inFile,
                    outputFile = outFile,
                    config = config,
                    probe = probe,
                    hardwareEncoderName = attempt.hwEncoder,
                    use10Bit = attempt.use10Bit,
                    enableHwBFrames = attempt.hwBFrames,
                    applyHevcMetadataBsf = attempt.applyHevcBsf,
                    sampleStartSec = sampleStart,
                    sampleDurationSec = sampleDur
                )
                onLog("Sample encoder: ${attempt.label}...")
                val code = nativeTools.runProcess(nativeTools.ffmpegBinary, args, onLog, isCanceled)
                if (!isCanceled() && code == 0 && outFile.isFile && outFile.length() > 0L) {
                    ok = true
                    break
                }
                if (!isCanceled() && idx < attempts.lastIndex) {
                    onLog("${attempt.label} not supported — trying ${attempts[idx + 1].label}...")
                }
            }

            if (isCanceled()) return@withContext PreviewSampleResult(false, "Preview canceled.")
            if (!ok) return@withContext PreviewSampleResult(false, "Could not encode 10s sample — check logs.")

            val sampleBytes = outFile.length()
            val estFull = SmartEncoder.estimateFullSizeFromSample(sampleBytes, sampleDur, probe.durationSec)
            val savingsPct = if (originalBytes > 0L && estFull > 0L) {
                (((originalBytes - estFull).toDouble() / originalBytes.toDouble()) * 100.0).toInt().coerceIn(-100, 99)
            } else 0

            val msg = if (estFull > 0L) {
                "10s sample @ $startLabel (${FormatUtils.formatBytes(sampleBytes)}) • Estimated full size: ~${FormatUtils.formatBytes(estFull)} " +
                    "(from ${FormatUtils.formatBytes(originalBytes)}, ${if (savingsPct >= 0) "$savingsPct% smaller" else "${-savingsPct}% larger"})"
            } else {
                "10s sample @ $startLabel (${FormatUtils.formatBytes(sampleBytes)})"
            }
            onLog("$msg ✓")
            PreviewSampleResult(
                success = true,
                message = msg,
                previewFilePath = outFile.absolutePath,
                sampleSizeBytes = sampleBytes,
                estimatedFullBytes = estFull,
                originalBytes = originalBytes,
                estimatedSavingsPct = savingsPct,
                startSec = sampleStart,
                durationSec = sampleDur,
                presetTag = config.shortTag(),
                sourceName = sourceDisplay,
                ext = ext
            )
        } catch (e: Exception) {
            onLog("ERROR: ${e.message}")
            PreviewSampleResult(false, e.message ?: "Preview failed")
        }
    }

    /**
     * Permanently exports a generated 10s preview sample to Downloads/MediaToolkit/COMPARE_*
     * so the user can compare multiple presets side-by-side in any player and delete them later.
     */
    suspend fun savePreviewSampleToDownloads(
        preview: PreviewSampleResult,
        onLog: (String) -> Unit
    ): ToolRunResult = withContext(Dispatchers.IO) {
        try {
            val f = File(preview.previewFilePath)
            if (!f.isFile || f.length() <= 0L) {
                return@withContext ToolRunResult(false, "Sample file expired — tap Test 10s Sample again.")
            }
            val filename = SmartEncoder.buildCompareSampleFilename(
                sourceDisplayName = preview.sourceName,
                tag = preview.presetTag.ifBlank { "sample" },
                startSec = preview.startSec,
                ext = preview.ext
            )
            val (path, uriStr, bytes) = engine.exportToPublicDownloads(f, filename)
            if (bytes <= 0L) return@withContext ToolRunResult(false, "Failed to save sample (0 KB).")
            onLog("Saved comparison sample -> $path (${FormatUtils.formatBytes(bytes)}) ✓")
            ToolRunResult(true, "Saved -> $filename (${FormatUtils.formatBytes(bytes)})", path, uriStr, bytes)
        } catch (e: Exception) {
            onLog("ERROR saving sample: ${e.message}")
            ToolRunResult(false, e.message ?: "Failed to save sample")
        }
    }

    /**
     * Losslessly extracts the exact same 10-second slice from the original video (`-c copy`)
     * to Downloads/MediaToolkit/COMPARE_<name>_ORIGINAL_at_<time>.mkv for side-by-side A/B comparison.
     */
    suspend fun saveOriginalSampleClipToDownloads(
        inputUri: Uri,
        startSec: Double,
        durationSec: Double,
        sourceName: String,
        onLog: (String) -> Unit,
        isCanceled: () -> Boolean
    ): ToolRunResult = withContext(Dispatchers.IO) {
        val workDir = newWorkDir()
        try {
            val inFile = stageUriCached(inputUri, onLog)
            val origExt = sourceName.substringAfterLast('.', "mkv")
                .lowercase(Locale.US)
                .takeIf { it in setOf("mkv", "mp4", "webm", "mov", "ts") } ?: "mkv"
            val filename = SmartEncoder.buildCompareSampleFilename(
                sourceDisplayName = sourceName.ifBlank { getDisplayName(inputUri) },
                tag = "ORIGINAL",
                startSec = startSec,
                ext = origExt
            )
            val outFile = File(workDir, filename)
            val args = mutableListOf("-hide_banner", "-y")
            if (startSec > 0.0) {
                args += listOf("-ss", String.format(Locale.US, "%.2f", startSec))
            }
            args += listOf(
                "-i", inFile.absolutePath,
                "-t", String.format(Locale.US, "%.2f", durationSec.coerceAtLeast(3.0)),
                "-map", "0:v:0",
                "-map", "0:a:0?",
                "-c", "copy"
            )
            if (origExt == "mp4") args += listOf("-movflags", "+faststart")
            args += outFile.absolutePath

            onLog("Extracting lossless Original ${durationSec.toInt()}s reference clip -> $filename...")
            val code = nativeTools.runProcess(nativeTools.ffmpegBinary, args, onLog, isCanceled)
            if (isCanceled()) return@withContext ToolRunResult(false, "Canceled.")
            if (code != 0 || !outFile.isFile || outFile.length() <= 0L) {
                return@withContext ToolRunResult(false, "Failed to extract original reference clip (exit $code).")
            }
            val (path, uriStr, bytes) = engine.exportToPublicDownloads(outFile, filename)
            if (bytes <= 0L) return@withContext ToolRunResult(false, "Export verification failed (0 KB).")
            onLog("Saved original reference -> $path (${FormatUtils.formatBytes(bytes)}) ✓")
            ToolRunResult(true, "Saved -> $filename (${FormatUtils.formatBytes(bytes)})", path, uriStr, bytes)
        } catch (e: Exception) {
            onLog("ERROR extracting original clip: ${e.message}")
            ToolRunResult(false, e.message ?: "Failed to extract original clip")
        } finally {
            workDir.deleteRecursively()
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
