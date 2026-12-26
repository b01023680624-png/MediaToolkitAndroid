package com.mediatoolkit.android.core

import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

enum class CompressPresetId(val label: String, val subtitle: String) {
    HW_HEVC_FAST(
        "Hardware HEVC (Fast)",
        "Phone hardware chip (~8x speed, VBR + 5s GOP, ~65% smaller, keeps all audio & subs)"
    ),
    HW_AV1_FAST(
        "Hardware AV1 (Fast)",
        "Next-gen HW AV1 (~70–75% smaller at HW speed, auto-fallback to HW HEVC / x265)"
    ),
    HEVC_1080_BALANCED(
        "HEVC 1080p Balanced",
        "Software x265 best quality/size (~65–72% smaller, CRF 26, keeps all audio & subs)"
    ),
    HEVC_1080_HQ(
        "HEVC 1080p High Quality",
        "Software x265 near-lossless (~55–65% smaller, CRF 23, keeps all audio & subs)"
    ),
    HEVC_720_COMPACT(
        "HEVC 720p Compact",
        "Max phone storage savings (~78–84% smaller, sharp on mobile)"
    ),
    H264_COMPAT(
        "H.264 Universal",
        "Works on every older TV/device (~45–55% smaller, CRF 23)"
    ),
    CUSTOM(
        "Custom",
        "Choose codec, CRF or Target Size (MB), resolution, audio & container"
    )
}

enum class VideoCodecChoice(val label: String) {
    HW_HEVC("Hardware HEVC (Fast)"),
    HW_AV1("Hardware AV1 (Fast)"),
    HEVC_X265("H.265 / HEVC (libx265)"),
    H264_X264("H.264 (libx264)")
}

enum class AudioEncodeChoice(val label: String) {
    COPY("Copy Original (Best)"),
    AAC_128("AAC 128k"),
    OPUS_96("Opus 96k (Smallest)")
}

data class SmartCompressConfig(
    val presetId: CompressPresetId = CompressPresetId.HW_HEVC_FAST,
    val codec: VideoCodecChoice = VideoCodecChoice.HW_HEVC,
    val crf: Int = 26,                  // 18 (huge/near-lossless) .. 32 (very small)
    val targetSizeMb: Int = 0,          // > 0 overrides CRF with calculated target bitrate
    val speedPreset: String = "fast",   // veryfast | fast | medium
    val maxHeight: Int = 0,             // 0 = Keep Original, 1080, 720, 480
    val container: String = "mkv",      // "mkv" (keeps all webvtt/srt/ass subs) | "mp4"
    val audioChoice: AudioEncodeChoice = AudioEncodeChoice.COPY,
    val keepAllStreams: Boolean = true,
    val deleteOriginalAfterVerified: Boolean = false
) {
    fun effectiveContainer(): String {
        val base = if (container.equals("mp4", true)) "mp4" else "mkv"
        // Opus audio + WebVTT subtitles are cleanest inside MKV
        return if (audioChoice == AudioEncodeChoice.OPUS_96) "mkv" else base
    }

    fun summary(): String {
        if (presetId != CompressPresetId.CUSTOM) return presetId.label
        val mode = if (targetSizeMb > 0) "Target ${targetSizeMb} MB" else "CRF $crf"
        val res = if (maxHeight > 0) "${maxHeight}p" else "Original"
        val codecShort = when (codec) {
            VideoCodecChoice.HEVC_X265 -> "HEVC"
            VideoCodecChoice.HW_HEVC -> "HW HEVC"
            VideoCodecChoice.HW_AV1 -> "HW AV1"
            VideoCodecChoice.H264_X264 -> "H.264"
        }
        return "$codecShort • $mode • $res • ${effectiveContainer().uppercase()}"
    }

    companion object {
        fun fromPreset(preset: CompressPresetId, deleteOriginal: Boolean = false): SmartCompressConfig =
            when (preset) {
                CompressPresetId.HW_HEVC_FAST -> SmartCompressConfig(
                    presetId = preset,
                    codec = VideoCodecChoice.HW_HEVC,
                    crf = 26,
                    targetSizeMb = 0,
                    speedPreset = "veryfast",
                    maxHeight = 0,
                    container = "mkv",
                    audioChoice = AudioEncodeChoice.COPY,
                    keepAllStreams = true,
                    deleteOriginalAfterVerified = deleteOriginal
                )
                CompressPresetId.HW_AV1_FAST -> SmartCompressConfig(
                    presetId = preset,
                    codec = VideoCodecChoice.HW_AV1,
                    crf = 26,
                    targetSizeMb = 0,
                    speedPreset = "veryfast",
                    maxHeight = 0,
                    container = "mkv",
                    audioChoice = AudioEncodeChoice.COPY,
                    keepAllStreams = true,
                    deleteOriginalAfterVerified = deleteOriginal
                )
                CompressPresetId.HEVC_1080_BALANCED -> SmartCompressConfig(
                    presetId = preset,
                    codec = VideoCodecChoice.HEVC_X265,
                    crf = 26,
                    targetSizeMb = 0,
                    speedPreset = "fast",
                    maxHeight = 0,
                    container = "mkv",
                    audioChoice = AudioEncodeChoice.COPY,
                    keepAllStreams = true,
                    deleteOriginalAfterVerified = deleteOriginal
                )
                CompressPresetId.HEVC_1080_HQ -> SmartCompressConfig(
                    presetId = preset,
                    codec = VideoCodecChoice.HEVC_X265,
                    crf = 23,
                    targetSizeMb = 0,
                    speedPreset = "fast",
                    maxHeight = 0,
                    container = "mkv",
                    audioChoice = AudioEncodeChoice.COPY,
                    keepAllStreams = true,
                    deleteOriginalAfterVerified = deleteOriginal
                )
                CompressPresetId.HEVC_720_COMPACT -> SmartCompressConfig(
                    presetId = preset,
                    codec = VideoCodecChoice.HEVC_X265,
                    crf = 26,
                    targetSizeMb = 0,
                    speedPreset = "fast",
                    maxHeight = 720,
                    container = "mkv",
                    audioChoice = AudioEncodeChoice.COPY,
                    keepAllStreams = true,
                    deleteOriginalAfterVerified = deleteOriginal
                )
                CompressPresetId.H264_COMPAT -> SmartCompressConfig(
                    presetId = preset,
                    codec = VideoCodecChoice.H264_X264,
                    crf = 23,
                    targetSizeMb = 0,
                    speedPreset = "veryfast",
                    maxHeight = 0,
                    container = "mp4",
                    audioChoice = AudioEncodeChoice.COPY,
                    keepAllStreams = true,
                    deleteOriginalAfterVerified = deleteOriginal
                )
                CompressPresetId.CUSTOM -> SmartCompressConfig(
                    presetId = preset,
                    deleteOriginalAfterVerified = deleteOriginal
                )
            }
    }
}

data class MediaProbeSummary(
    val durationSec: Double = 0.0,
    val totalBitrateKbps: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val videoCodec: String = "",
    val audioStreams: Int = 0,
    val subtitleStreams: Int = 0
) {
    fun formattedDuration(): String = FormatUtils.formatEta(durationSec.roundToLong()).ifBlank { "00:00" }
}

data class EncodeProgressUpdate(
    val percent: Float,
    val currentSec: Double,
    val totalSec: Double,
    val speedFactor: Double,
    val etaSeconds: Long,
    val outSizeBytes: Long
) {
    fun summaryLine(): String {
        val parts = mutableListOf<String>()
        if (totalSec > 0.0) {
            val cur = FormatUtils.formatEta(currentSec.roundToLong()).ifBlank { "00:00" }
            val tot = FormatUtils.formatEta(totalSec.roundToLong()).ifBlank { "00:00" }
            parts += "$cur / $tot (${percent.roundToInt()}%)"
        } else if (currentSec > 0.0) {
            parts += FormatUtils.formatEta(currentSec.roundToLong())
        }
        if (speedFactor > 0.0) {
            parts += String.format(Locale.US, "%.2fx", speedFactor)
        }
        if (etaSeconds > 0L) {
            parts += "ETA ${FormatUtils.formatEta(etaSeconds)}"
        }
        if (outSizeBytes > 0L) {
            parts += FormatUtils.formatBytes(outSizeBytes)
        }
        return parts.joinToString("  •  ")
    }
}

data class PreviewSampleResult(
    val success: Boolean,
    val message: String,
    val previewFilePath: String = "",
    val sampleSizeBytes: Long = 0L,
    val estimatedFullBytes: Long = 0L,
    val originalBytes: Long = 0L,
    val estimatedSavingsPct: Int = 0
)

object SmartEncoder {

    private val DURATION_RE = Regex("""Duration:\s*(\d{2,3}):(\d{2}):(\d{2}(?:\.\d+)?)""")
    private val BITRATE_RE = Regex("""bitrate:\s*(\d+)\s*kb/s""")
    private val VIDEO_STREAM_RE = Regex("""Stream\s+#\d+:\d+.*?Video:\s*([a-zA-Z0-9_]+).*?(\d{3,5})x(\d{3,5})""")
    private val AUDIO_STREAM_RE = Regex("""Stream\s+#\d+:\d+.*?Audio:""")
    private val SUB_STREAM_RE = Regex("""Stream\s+#\d+:\d+.*?Subtitle:""")

    private val PROG_TIME_RE = Regex("""time=(\d{2,3}):(\d{2}):(\d{2}(?:\.\d+)?)""")
    private val PROG_SPEED_RE = Regex("""speed=\s*(\d+(?:\.\d+)?)x""")
    private val PROG_SIZE_RE = Regex("""size=\s*(\d+)\s*(KiB|kB|MiB|MB|B)""", RegexOption.IGNORE_CASE)

    fun parseInspectOutput(lines: List<String>): MediaProbeSummary {
        var durationSec = 0.0
        var totalBitrate = 0
        var width = 0
        var height = 0
        var videoCodec = ""
        var audioCount = 0
        var subCount = 0

        for (line in lines) {
            if (durationSec <= 0.0) {
                DURATION_RE.find(line)?.let { m ->
                    val h = m.groupValues[1].toDoubleOrNull() ?: 0.0
                    val min = m.groupValues[2].toDoubleOrNull() ?: 0.0
                    val sec = m.groupValues[3].toDoubleOrNull() ?: 0.0
                    durationSec = h * 3600.0 + min * 60.0 + sec
                }
            }
            if (totalBitrate <= 0) {
                BITRATE_RE.find(line)?.let { m ->
                    totalBitrate = m.groupValues[1].toIntOrNull() ?: 0
                }
            }
            if (videoCodec.isBlank()) {
                VIDEO_STREAM_RE.find(line)?.let { m ->
                    videoCodec = m.groupValues[1]
                    width = m.groupValues[2].toIntOrNull() ?: 0
                    height = m.groupValues[3].toIntOrNull() ?: 0
                }
            }
            if (AUDIO_STREAM_RE.containsMatchIn(line)) audioCount++
            if (SUB_STREAM_RE.containsMatchIn(line)) subCount++
        }

        return MediaProbeSummary(
            durationSec = durationSec,
            totalBitrateKbps = totalBitrate,
            width = width,
            height = height,
            videoCodec = videoCodec,
            audioStreams = audioCount,
            subtitleStreams = subCount
        )
    }

    fun parseProgressLine(line: String, totalDurationSec: Double): EncodeProgressUpdate? {
        val mTime = PROG_TIME_RE.find(line) ?: return null
        val h = mTime.groupValues[1].toDoubleOrNull() ?: 0.0
        val min = mTime.groupValues[2].toDoubleOrNull() ?: 0.0
        val sec = mTime.groupValues[3].toDoubleOrNull() ?: 0.0
        val curSec = h * 3600.0 + min * 60.0 + sec

        val speed = PROG_SPEED_RE.find(line)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        val outBytes = PROG_SIZE_RE.find(line)?.let { m ->
            val v = m.groupValues[1].toLongOrNull() ?: 0L
            when (m.groupValues[2].lowercase(Locale.US)) {
                "kib", "kb" -> v * 1024L
                "mib", "mb" -> v * 1024L * 1024L
                else -> v
            }
        } ?: 0L

        val pct = if (totalDurationSec > 0.0) {
            ((curSec / totalDurationSec) * 100.0).toFloat().coerceIn(0f, 99.9f)
        } else 0f

        val etaSec = if (totalDurationSec > curSec && speed > 0.01) {
            ((totalDurationSec - curSec) / speed).roundToLong().coerceAtLeast(1L)
        } else 0L

        return EncodeProgressUpdate(
            percent = pct,
            currentSec = curSec,
            totalSec = totalDurationSec,
            speedFactor = speed,
            etaSeconds = etaSec,
            outSizeBytes = outBytes
        )
    }

    /**
     * Computes target video bitrate (kbps) from desired output file size in MB and media duration.
     * Reserves room for audio + container overhead (~4%).
     */
    fun computeTargetVideoBitrateKbps(
        targetSizeMb: Int,
        durationSec: Double,
        audioChoice: AudioEncodeChoice,
        audioStreamCount: Int = 1
    ): Int {
        if (targetSizeMb <= 0 || durationSec <= 1.0) return 1800
        val usableBits = targetSizeMb.toDouble() * 1024.0 * 1024.0 * 8.0 * 0.96
        val totalKbps = usableBits / durationSec / 1000.0
        val perTrackAudioKbps = when (audioChoice) {
            AudioEncodeChoice.OPUS_96 -> 96.0
            AudioEncodeChoice.AAC_128 -> 128.0
            AudioEncodeChoice.COPY -> 160.0
        }
        val audioTotal = perTrackAudioKbps * audioStreamCount.coerceAtLeast(1)
        return (totalKbps - audioTotal).roundToInt().coerceIn(250, 25000)
    }

    /**
     * Estimates a sensible hardware HEVC or AV1 bitrate based on source resolution & CRF when no explicit
     * target size is provided (hardware encoders operate best in VBR bitrate mode with 5s GOP).
     */
    fun computeHwBitrateKbps(
        config: SmartCompressConfig,
        probe: MediaProbeSummary,
        isAv1: Boolean = false
    ): Int {
        if (config.targetSizeMb > 0 && probe.durationSec > 1.0) {
            return computeTargetVideoBitrateKbps(
                config.targetSizeMb,
                probe.durationSec,
                config.audioChoice,
                probe.audioStreams
            )
        }
        val effectiveHeight = when {
            config.maxHeight > 0 && probe.height > 0 -> minOf(config.maxHeight, probe.height)
            config.maxHeight > 0 -> config.maxHeight
            probe.height > 0 -> probe.height
            else -> 1080
        }
        // With 5-second GOP (-g 120) + VBR, MediaCodec no longer wastes bits on 1-second keyframes,
        // so 1450-1550 kbps HEVC (or ~1200 kbps AV1) looks super sharp for 1080p24 movies!
        val base1080 = when {
            config.crf <= 22 -> 2300
            config.crf <= 24 -> 1850
            config.crf <= 26 -> 1500
            config.crf <= 28 -> 1150
            else -> 900
        }
        val av1Adjusted = if (isAv1) (base1080 * 0.80).roundToInt() else base1080
        val scaled = when {
            effectiveHeight >= 1800 -> (av1Adjusted * 2.4).roundToInt()
            effectiveHeight >= 1000 -> av1Adjusted
            effectiveHeight >= 700 -> (av1Adjusted * 0.58).roundToInt()
            else -> (av1Adjusted * 0.35).roundToInt()
        }
        // Never exceed 60% of original total bitrate if known
        return if (probe.totalBitrateKbps > 800) {
            minOf(scaled, (probe.totalBitrateKbps * 0.60).roundToInt()).coerceAtLeast(350)
        } else {
            scaled.coerceAtLeast(350)
        }
    }

    /**
     * Builds the complete FFmpeg CLI argument list for full encode or 10-second preview sample.
     * @param hardwareEncoderName null for software CPU encoding, or "hevc_mediacodec" / "av1_mediacodec".
     */
    fun buildFfmpegArgs(
        inputFile: File,
        outputFile: File,
        config: SmartCompressConfig,
        probe: MediaProbeSummary,
        hardwareEncoderName: String? = null,
        sampleStartSec: Double? = null,
        sampleDurationSec: Double? = null
    ): List<String> {
        val args = mutableListOf("-hide_banner", "-y")
        if (sampleStartSec != null && sampleStartSec > 0.0) {
            args += listOf("-ss", String.format(Locale.US, "%.2f", sampleStartSec))
        }
        args += listOf("-i", inputFile.absolutePath)
        if (sampleDurationSec != null && sampleDurationSec > 0.0) {
            args += listOf("-t", String.format(Locale.US, "%.2f", sampleDurationSec))
        }

        // Stream mapping: preserve ALL video/audio/subtitle tracks when enabled!
        val fmt = config.effectiveContainer()
        if (config.keepAllStreams && sampleDurationSec == null) {
            args += listOf("-map", "0:v:0", "-map", "0:a?", "-map", "0:s?")
        } else {
            args += listOf("-map", "0:v:0", "-map", "0:a:0?")
        }

        // Optional resolution cap (preserves aspect ratio & ensures even width for yuv420p)
        if (config.maxHeight > 0) {
            args += listOf("-vf", "scale=-2:'min(${config.maxHeight},ih)'")
        }

        val targetKbps = if (config.targetSizeMb > 0 && probe.durationSec > 1.0) {
            computeTargetVideoBitrateKbps(config.targetSizeMb, probe.durationSec, config.audioChoice, probe.audioStreams)
        } else 0

        // Video encoder selection
        if (!hardwareEncoderName.isNullOrBlank()) {
            val isAv1 = hardwareEncoderName.contains("av1", ignoreCase = true)
            val hwKbps = computeHwBitrateKbps(config, probe, isAv1 = isAv1)
            args += listOf(
                "-c:v", hardwareEncoderName,
                "-ndk_codec", "1",
                "-bitrate_mode", "vbr",
                "-g", "120", // 5s GOP at 24fps (eliminates wasteful 1s default keyframes!)
                "-b:v", "${hwKbps}k",
                "-maxrate", "${(hwKbps * 1.5).roundToInt()}k",
                "-bufsize", "${hwKbps * 2}k"
            )
            if (fmt == "mp4" && !isAv1) {
                args += listOf("-tag:v", "hvc1")
            }
        } else {
            when (config.codec) {
                VideoCodecChoice.H264_X264 -> {
                    args += listOf("-c:v", "libx264", "-preset", config.speedPreset, "-g", "120")
                    if (targetKbps > 0) {
                        args += listOf("-b:v", "${targetKbps}k", "-maxrate", "${(targetKbps * 1.35).roundToInt()}k", "-bufsize", "${targetKbps * 2}k")
                    } else {
                        args += listOf("-crf", config.crf.coerceIn(16, 35).toString())
                    }
                    args += listOf("-pix_fmt", "yuv420p")
                }
                VideoCodecChoice.HEVC_X265, VideoCodecChoice.HW_HEVC, VideoCodecChoice.HW_AV1 -> {
                    // Software HEVC (also used as clean automatic fallback if HW encoder is unavailable)
                    val preset = if (config.codec == VideoCodecChoice.HW_HEVC || config.codec == VideoCodecChoice.HW_AV1) {
                        "veryfast"
                    } else config.speedPreset
                    args += listOf("-c:v", "libx265", "-preset", preset, "-g", "120")
                    if (targetKbps > 0) {
                        args += listOf("-b:v", "${targetKbps}k", "-maxrate", "${(targetKbps * 1.35).roundToInt()}k", "-bufsize", "${targetKbps * 2}k")
                    } else {
                        args += listOf("-crf", config.crf.coerceIn(16, 35).toString())
                    }
                    args += listOf("-pix_fmt", "yuv420p")
                    if (fmt == "mp4") {
                        args += listOf("-tag:v", "hvc1")
                    }
                }
            }
        }

        // Audio handling
        when (config.audioChoice) {
            AudioEncodeChoice.COPY -> args += listOf("-c:a", "copy")
            AudioEncodeChoice.AAC_128 -> args += listOf("-c:a", "aac", "-b:a", "128k")
            AudioEncodeChoice.OPUS_96 -> args += listOf("-c:a", "libopus", "-b:a", "96k")
        }

        // Subtitles handling
        if (config.keepAllStreams && sampleDurationSec == null) {
            args += listOf("-c:s", if (fmt == "mp4") "mov_text" else "copy")
        }

        if (fmt == "mp4") {
            args += listOf("-movflags", "+faststart")
        }

        args += outputFile.absolutePath
        return args
    }

    fun estimateFullSizeFromSample(
        sampleBytes: Long,
        sampleDurationSec: Double,
        totalDurationSec: Double
    ): Long {
        if (sampleBytes <= 0L || sampleDurationSec <= 0.5 || totalDurationSec <= 0.5) return 0L
        return (sampleBytes.toDouble() * (totalDurationSec / sampleDurationSec)).roundToLong()
    }
}
