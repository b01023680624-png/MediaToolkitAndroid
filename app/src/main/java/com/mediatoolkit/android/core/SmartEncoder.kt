package com.mediatoolkit.android.core

import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

enum class CompressPresetCategory(val title: String) {
    FAST_HARDWARE("Fast — Phone Hardware (~8× Speed)"),
    MAX_QUALITY("Max Quality — Software CPU (Sharpest per MB)"),
    COMPACT_COMPAT("Compact Size & Compatibility"),
    CUSTOM("Custom Settings")
}

enum class CompressPresetId(
    val category: CompressPresetCategory,
    val label: String,
    val speedBadge: String,
    val savingsBadge: String,
    val subtitle: String
) {
    HW_HEVC_HQ(
        category = CompressPresetCategory.FAST_HARDWARE,
        label = "HW HEVC HQ",
        speedBadge = "~8× Fast (HW)",
        savingsBadge = "~48–55% smaller",
        subtitle = "Best everyday choice: ~2.5 Mbps VBR, B-frames + HEVC bitstream BT.709 color lock, keeps all audio & subs."
    ),
    HW_HEVC_FAST(
        category = CompressPresetCategory.FAST_HARDWARE,
        label = "HW HEVC Compact",
        speedBadge = "~8× Fast (HW)",
        savingsBadge = "~62–68% smaller",
        subtitle = "Smaller fast hardware encode (~1.6 Mbps VBR, bitstream BT.709 lock, keeps all audio & subs)."
    ),
    HW_AV1_FAST(
        category = CompressPresetCategory.FAST_HARDWARE,
        label = "HW AV1",
        speedBadge = "Fast (HW AV1)",
        savingsBadge = "~68–75% smaller",
        subtitle = "Next-gen hardware AV1 with BT.709 color lock (auto-falls back to HW HEVC / x265 if unsupported)."
    ),
    HEVC_10BIT_CINEMA(
        category = CompressPresetCategory.MAX_QUALITY,
        label = "x265 Cinema Sharp",
        speedBadge = "~1× Speed (CPU)",
        savingsBadge = "~50–62% smaller",
        subtitle = "Maximum sharpness: CRF 22, no-SAO, deblock -1,-1, AQ3, psy-rd 2.0, BT.709 VUI lock."
    ),
    HEVC_1080_BALANCED(
        category = CompressPresetCategory.MAX_QUALITY,
        label = "x265 1080p Balanced",
        speedBadge = "~1.2× Speed (CPU)",
        savingsBadge = "~62–72% smaller",
        subtitle = "High-efficiency 1080p software x265 (CRF 25, BT.709 lock, keeps all audio & subs)."
    ),
    HEVC_720_COMPACT(
        category = CompressPresetCategory.COMPACT_COMPAT,
        label = "720p Compact",
        speedBadge = "Medium (CPU)",
        savingsBadge = "~75–84% smaller",
        subtitle = "Downscales to 720p HEVC for maximum phone storage savings (BT.709 lock, keeps all audio & subs)."
    ),
    H264_COMPAT(
        category = CompressPresetCategory.COMPACT_COMPAT,
        label = "H.264 Universal",
        speedBadge = "Medium (CPU)",
        savingsBadge = "~45–55% smaller",
        subtitle = "MP4 H.264 (CRF 22, BT.709 lock) for maximum compatibility with older TVs and players."
    ),
    CUSTOM(
        category = CompressPresetCategory.CUSTOM,
        label = "Custom",
        speedBadge = "Custom",
        savingsBadge = "Custom",
        subtitle = "Fine-tune codec, Quality (CRF) or Target Size (MB), resolution, speed, audio, 10-bit & container."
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
    val presetId: CompressPresetId = CompressPresetId.HW_HEVC_HQ,
    val codec: VideoCodecChoice = VideoCodecChoice.HW_HEVC,
    val crf: Int = 22,                  // 18 (near-lossless) .. 32 (very small)
    val targetSizeMb: Int = 0,          // > 0 overrides CRF with calculated target bitrate
    val speedPreset: String = "fast",   // veryfast | fast | medium
    val maxHeight: Int = 0,             // 0 = Keep Original, 1080, 720, 480
    val container: String = "mkv",      // "mkv" (keeps all webvtt/srt/ass subs) | "mp4"
    val audioChoice: AudioEncodeChoice = AudioEncodeChoice.COPY,
    val keepAllStreams: Boolean = true,
    val prefer10Bit: Boolean = false,   // Optional 10-bit Main10 (auto-falls back to 8-bit if FFmpeg build is 8-bit)
    val cinemaSharpTuning: Boolean = true, // Disables SAO blur & softens deblocking on x265; enables B-frames on HW
    val deleteOriginalAfterVerified: Boolean = false
) {
    fun effectiveContainer(): String {
        val base = if (container.equals("mp4", true)) "mp4" else "mkv"
        return if (audioChoice == AudioEncodeChoice.OPUS_96) "mkv" else base
    }

    fun shortTag(): String = when (presetId) {
        CompressPresetId.HW_HEVC_HQ -> "HW_HEVC_HQ"
        CompressPresetId.HW_HEVC_FAST -> "HW_HEVC_Compact"
        CompressPresetId.HW_AV1_FAST -> "HW_AV1"
        CompressPresetId.HEVC_10BIT_CINEMA -> "x265_Cinema"
        CompressPresetId.HEVC_1080_BALANCED -> "x265_Balanced"
        CompressPresetId.HEVC_720_COMPACT -> "720p_Compact"
        CompressPresetId.H264_COMPAT -> "H264"
        CompressPresetId.CUSTOM -> {
            val c = when (codec) {
                VideoCodecChoice.HW_HEVC -> "HW_HEVC"
                VideoCodecChoice.HW_AV1 -> "HW_AV1"
                VideoCodecChoice.HEVC_X265 -> "x265"
                VideoCodecChoice.H264_X264 -> "H264"
            }
            if (targetSizeMb > 0) "${c}_${targetSizeMb}MB" else "${c}_CRF${crf}"
        }
    }

    fun summary(): String {
        if (presetId != CompressPresetId.CUSTOM) {
            return "${presetId.label} (${presetId.savingsBadge})"
        }
        val mode = if (targetSizeMb > 0) "Target ${targetSizeMb} MB" else "CRF $crf"
        val res = if (maxHeight > 0) "${maxHeight}p" else "Original"
        val codecShort = when (codec) {
            VideoCodecChoice.HEVC_X265 -> "x265"
            VideoCodecChoice.HW_HEVC -> "HW HEVC"
            VideoCodecChoice.HW_AV1 -> "HW AV1"
            VideoCodecChoice.H264_X264 -> "H.264"
        }
        return "Custom: $codecShort • $mode • $res • ${effectiveContainer().uppercase()}"
    }

    fun toJson(): String {
        val o = JSONObject()
        o.put("presetId", presetId.name)
        o.put("codec", codec.name)
        o.put("crf", crf)
        o.put("targetSizeMb", targetSizeMb)
        o.put("speedPreset", speedPreset)
        o.put("maxHeight", maxHeight)
        o.put("container", container)
        o.put("audioChoice", audioChoice.name)
        o.put("keepAllStreams", keepAllStreams)
        o.put("prefer10Bit", prefer10Bit)
        o.put("cinemaSharpTuning", cinemaSharpTuning)
        return o.toString()
    }

    companion object {
        fun fromJson(raw: String?, fallbackPresetId: String = CompressPresetId.HW_HEVC_HQ.name): SmartCompressConfig {
            val fallbackPreset = runCatching { CompressPresetId.valueOf(fallbackPresetId) }
                .getOrDefault(CompressPresetId.HW_HEVC_HQ)
            if (raw.isNullOrBlank()) return fromPreset(fallbackPreset)
            return try {
                val o = JSONObject(raw)
                val preset = runCatching {
                    CompressPresetId.valueOf(o.optString("presetId", fallbackPreset.name))
                }.getOrDefault(fallbackPreset)
                if (preset != CompressPresetId.CUSTOM) {
                    return fromPreset(preset)
                }
                SmartCompressConfig(
                    presetId = CompressPresetId.CUSTOM,
                    codec = runCatching { VideoCodecChoice.valueOf(o.optString("codec", VideoCodecChoice.HW_HEVC.name)) }
                        .getOrDefault(VideoCodecChoice.HW_HEVC),
                    crf = o.optInt("crf", 22).coerceIn(16, 35),
                    targetSizeMb = o.optInt("targetSizeMb", 0).coerceIn(0, 50000),
                    speedPreset = o.optString("speedPreset", "fast").ifBlank { "fast" },
                    maxHeight = o.optInt("maxHeight", 0),
                    container = o.optString("container", "mkv").ifBlank { "mkv" },
                    audioChoice = runCatching { AudioEncodeChoice.valueOf(o.optString("audioChoice", AudioEncodeChoice.COPY.name)) }
                        .getOrDefault(AudioEncodeChoice.COPY),
                    keepAllStreams = o.optBoolean("keepAllStreams", true),
                    prefer10Bit = o.optBoolean("prefer10Bit", false),
                    cinemaSharpTuning = o.optBoolean("cinemaSharpTuning", true)
                )
            } catch (_: Exception) {
                fromPreset(fallbackPreset)
            }
        }

        fun fromPreset(preset: CompressPresetId, deleteOriginal: Boolean = false): SmartCompressConfig =
            when (preset) {
                CompressPresetId.HW_HEVC_HQ -> SmartCompressConfig(
                    presetId = preset,
                    codec = VideoCodecChoice.HW_HEVC,
                    crf = 22,
                    targetSizeMb = 0,
                    speedPreset = "fast",
                    maxHeight = 0,
                    container = "mkv",
                    audioChoice = AudioEncodeChoice.COPY,
                    keepAllStreams = true,
                    prefer10Bit = false,
                    cinemaSharpTuning = true,
                    deleteOriginalAfterVerified = deleteOriginal
                )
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
                    prefer10Bit = false,
                    cinemaSharpTuning = true,
                    deleteOriginalAfterVerified = deleteOriginal
                )
                CompressPresetId.HEVC_10BIT_CINEMA -> SmartCompressConfig(
                    presetId = preset,
                    codec = VideoCodecChoice.HEVC_X265,
                    crf = 22,
                    targetSizeMb = 0,
                    speedPreset = "fast",
                    maxHeight = 0,
                    container = "mkv",
                    audioChoice = AudioEncodeChoice.COPY,
                    keepAllStreams = true,
                    prefer10Bit = false,
                    cinemaSharpTuning = true,
                    deleteOriginalAfterVerified = deleteOriginal
                )
                CompressPresetId.HW_AV1_FAST -> SmartCompressConfig(
                    presetId = preset,
                    codec = VideoCodecChoice.HW_AV1,
                    crf = 24,
                    targetSizeMb = 0,
                    speedPreset = "veryfast",
                    maxHeight = 0,
                    container = "mkv",
                    audioChoice = AudioEncodeChoice.COPY,
                    keepAllStreams = true,
                    prefer10Bit = false,
                    cinemaSharpTuning = true,
                    deleteOriginalAfterVerified = deleteOriginal
                )
                CompressPresetId.HEVC_1080_BALANCED -> SmartCompressConfig(
                    presetId = preset,
                    codec = VideoCodecChoice.HEVC_X265,
                    crf = 25,
                    targetSizeMb = 0,
                    speedPreset = "fast",
                    maxHeight = 0,
                    container = "mkv",
                    audioChoice = AudioEncodeChoice.COPY,
                    keepAllStreams = true,
                    prefer10Bit = false,
                    cinemaSharpTuning = false,
                    deleteOriginalAfterVerified = deleteOriginal
                )
                CompressPresetId.HEVC_720_COMPACT -> SmartCompressConfig(
                    presetId = preset,
                    codec = VideoCodecChoice.HEVC_X265,
                    crf = 25,
                    targetSizeMb = 0,
                    speedPreset = "fast",
                    maxHeight = 720,
                    container = "mkv",
                    audioChoice = AudioEncodeChoice.COPY,
                    keepAllStreams = true,
                    prefer10Bit = false,
                    cinemaSharpTuning = false,
                    deleteOriginalAfterVerified = deleteOriginal
                )
                CompressPresetId.H264_COMPAT -> SmartCompressConfig(
                    presetId = preset,
                    codec = VideoCodecChoice.H264_X264,
                    crf = 22,
                    targetSizeMb = 0,
                    speedPreset = "veryfast",
                    maxHeight = 0,
                    container = "mp4",
                    audioChoice = AudioEncodeChoice.COPY,
                    keepAllStreams = true,
                    prefer10Bit = false,
                    cinemaSharpTuning = false,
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
    val colorRange: String = "tv",          // "tv" (limited) | "pc" (full)
    val colorPrimaries: String = "bt709",   // "bt709" | "bt2020" | "smpte170m" | "bt470bg"
    val colorTrc: String = "bt709",         // "bt709" | "smpte2084" | "arib-std-b67" | "smpte170m"
    val colorSpace: String = "bt709",       // "bt709" | "bt2020nc" | "smpte170m" | "bt470bg"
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
    val estimatedSavingsPct: Int = 0,
    val startSec: Double = 0.0,
    val durationSec: Double = 10.0,
    val presetTag: String = "",
    val sourceName: String = "",
    val ext: String = "mkv",
    val savedPath: String = "",
    val savedUri: String = "",
    val savedOriginalPath: String = "",
    val savedOriginalUri: String = ""
)

object SmartEncoder {

    private val DURATION_RE = Regex("""Duration:\s*(\d{2,3}):(\d{2}):(\d{2}(?:\.\d+)?)""")
    private val BITRATE_RE = Regex("""bitrate:\s*(\d+)\s*kb/s""")
    private val VIDEO_STREAM_RE = Regex("""Stream\s+#\d+:\d+.*?Video:\s*([a-zA-Z0-9_]+).*?(\d{3,5})x(\d{3,5})""")
    private val PIX_COLOR_RE = Regex("""yuv\w*\(([^)]+)\)""", RegexOption.IGNORE_CASE)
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
        var colorRange = "tv"
        var colorPrimaries = "bt709"
        var colorTrc = "bt709"
        var colorSpace = "bt709"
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
                    // Parse source color metadata e.g. yuv420p(tv, bt709, progressive)
                    // or yuv420p10le(tv, bt2020nc/bt2020/smpte2084, progressive)
                    PIX_COLOR_RE.find(line)?.let { cm ->
                        val parts = cm.groupValues[1].split(",").map { it.trim().lowercase(Locale.US) }
                        for (p in parts) {
                            when {
                                p == "pc" || p == "full" -> colorRange = "pc"
                                p == "tv" || p == "limited" -> colorRange = "tv"
                                p == "bt709" -> {
                                    colorSpace = "bt709"
                                    colorPrimaries = "bt709"
                                    colorTrc = "bt709"
                                }
                                p.contains("/") -> {
                                    val slash = p.split("/")
                                    if (slash.size >= 3) {
                                        colorSpace = sanitizeColorTag(slash[0], "bt709")
                                        colorPrimaries = sanitizeColorTag(slash[1], "bt709")
                                        colorTrc = sanitizeColorTag(slash[2], "bt709")
                                    }
                                }
                                p == "smpte170m" -> {
                                    colorSpace = "smpte170m"
                                    colorPrimaries = "smpte170m"
                                    colorTrc = "smpte170m"
                                }
                                p == "bt470bg" -> {
                                    colorSpace = "bt470bg"
                                    colorPrimaries = "bt470bg"
                                    colorTrc = "gamma28"
                                }
                            }
                        }
                    }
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
            colorRange = colorRange,
            colorPrimaries = colorPrimaries,
            colorTrc = colorTrc,
            colorSpace = colorSpace,
            audioStreams = audioCount,
            subtitleStreams = subCount
        )
    }

    private fun sanitizeColorTag(raw: String, fallback: String): String {
        val clean = raw.trim().lowercase(Locale.US)
        val allowed = setOf(
            "bt709", "bt2020", "bt2020nc", "smpte2084", "arib-std-b67",
            "smpte170m", "bt470bg", "gamma28"
        )
        return if (clean in allowed) clean else fallback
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
     * Estimates a quality-tuned hardware HEVC or AV1 bitrate based on source resolution & CRF.
     * - HW_HEVC_HQ (CRF 22) -> ~2500 kbps for 1080p (~2.2–2.4 GB on 2h19m movie, razor sharp!)
     * - HW_HEVC_FAST (CRF 26) -> ~1600 kbps for 1080p (~1.6 GB, compact)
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
        val base1080 = when {
            config.crf <= 20 -> 2950
            config.crf <= 22 -> 2500
            config.crf <= 24 -> 2000
            config.crf <= 26 -> 1600
            config.crf <= 28 -> 1200
            else -> 950
        }
        val av1Adjusted = if (isAv1) (base1080 * 0.80).roundToInt() else base1080
        val scaled = when {
            effectiveHeight >= 1800 -> (av1Adjusted * 2.4).roundToInt()
            effectiveHeight >= 1000 -> av1Adjusted
            effectiveHeight >= 700 -> (av1Adjusted * 0.58).roundToInt()
            else -> (av1Adjusted * 0.35).roundToInt()
        }
        // Cap at 68% of original total bitrate so we always produce real space savings
        return if (probe.totalBitrateKbps > 800) {
            minOf(scaled, (probe.totalBitrateKbps * 0.68).roundToInt()).coerceAtLeast(350)
        } else {
            scaled.coerceAtLeast(350)
        }
    }

    /**
     * Builds an FFmpeg `hevc_metadata` bitstream filter expression that stamps exact
     * ISO/IEC 23008-2 VUI colour/range flags directly into hardware-encoded HEVC SPS headers
     * so Android players render identical brightness & gamma to the H.264 source.
     */
    fun buildHevcMetadataBsf(probe: MediaProbeSummary): String {
        val prim = when (probe.colorPrimaries.lowercase(Locale.US)) {
            "bt709" -> 1
            "bt2020" -> 9
            "smpte170m" -> 6
            "bt470bg" -> 5
            else -> 1
        }
        val trc = when (probe.colorTrc.lowercase(Locale.US)) {
            "bt709" -> 1
            "smpte2084" -> 16
            "arib-std-b67" -> 18
            "smpte170m" -> 6
            "gamma28" -> 5
            else -> 1
        }
        val mat = when (probe.colorSpace.lowercase(Locale.US)) {
            "bt709" -> 1
            "bt2020nc" -> 9
            "smpte170m" -> 6
            "bt470bg" -> 5
            else -> 1
        }
        val fullRange = if (probe.colorRange.equals("pc", ignoreCase = true)) 1 else 0
        return "hevc_metadata=colour_primaries=$prim:transfer_characteristics=$trc:matrix_coefficients=$mat:video_full_range_flag=$fullRange"
    }

    /**
     * Builds the complete FFmpeg CLI argument list with explicit BT.709/source color lock,
     * HEVC bitstream VUI stamping (`hevc_metadata`), hardware B-frames (`-strict experimental -bf 2`),
     * and x265 Cinema Sharp flags.
     */
    fun buildFfmpegArgs(
        inputFile: File,
        outputFile: File,
        config: SmartCompressConfig,
        probe: MediaProbeSummary,
        hardwareEncoderName: String? = null,
        use10Bit: Boolean = false,
        enableHwBFrames: Boolean = false,
        applyHevcMetadataBsf: Boolean = true,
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

        val fmt = config.effectiveContainer()
        if (config.keepAllStreams && sampleDurationSec == null) {
            args += listOf("-map", "0:v:0", "-map", "0:a?", "-map", "0:s?")
        } else {
            args += listOf("-map", "0:v:0", "-map", "0:a:0?")
        }

        if (config.maxHeight > 0) {
            args += listOf("-vf", "scale=-2:'min(${config.maxHeight},ih)'")
        }

        val targetKbps = if (config.targetSizeMb > 0 && probe.durationSec > 1.0) {
            computeTargetVideoBitrateKbps(config.targetSizeMb, probe.durationSec, config.audioChoice, probe.audioStreams)
        } else 0

        // Explicit color space & range preservation (container + bitstream VUI)
        val cRange = probe.colorRange.ifBlank { "tv" }
        val cPrim = probe.colorPrimaries.ifBlank { "bt709" }
        val cTrc = probe.colorTrc.ifBlank { "bt709" }
        val cSpace = probe.colorSpace.ifBlank { "bt709" }
        val x265Range = if (cRange == "pc") "full" else "limited"

        if (!hardwareEncoderName.isNullOrBlank()) {
            val isAv1 = hardwareEncoderName.contains("av1", ignoreCase = true)
            val isHevc = hardwareEncoderName.contains("hevc", ignoreCase = true)
            val hwKbps = computeHwBitrateKbps(config, probe, isAv1 = isAv1)
            args += listOf(
                "-c:v", hardwareEncoderName,
                "-ndk_codec", "1",
                "-bitrate_mode", "vbr",
                "-g", "120",
                "-b:v", "${hwKbps}k",
                "-maxrate", "${(hwKbps * 1.5).roundToInt()}k",
                "-bufsize", "${hwKbps * 2}k",
                "-pix_fmt", "yuv420p"
            )
            if (enableHwBFrames) {
                args += listOf("-strict", "experimental", "-bf", "2")
            }
            args += listOf(
                "-color_range", cRange,
                "-color_primaries", cPrim,
                "-color_trc", cTrc,
                "-colorspace", cSpace
            )
            if (isHevc && applyHevcMetadataBsf) {
                args += listOf("-bsf:v", buildHevcMetadataBsf(probe))
            }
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
                    args += listOf(
                        "-pix_fmt", "yuv420p",
                        "-color_range", cRange,
                        "-color_primaries", cPrim,
                        "-color_trc", cTrc,
                        "-colorspace", cSpace
                    )
                }
                VideoCodecChoice.HEVC_X265, VideoCodecChoice.HW_HEVC, VideoCodecChoice.HW_AV1 -> {
                    val preset = if (config.codec == VideoCodecChoice.HW_HEVC || config.codec == VideoCodecChoice.HW_AV1) {
                        "veryfast"
                    } else config.speedPreset
                    args += listOf("-c:v", "libx265", "-preset", preset, "-g", "120")
                    if (targetKbps > 0) {
                        args += listOf("-b:v", "${targetKbps}k", "-maxrate", "${(targetKbps * 1.35).roundToInt()}k", "-bufsize", "${targetKbps * 2}k")
                    } else {
                        args += listOf("-crf", config.crf.coerceIn(16, 35).toString())
                    }
                    if (use10Bit) {
                        args += listOf("-pix_fmt", "yuv420p10le", "-profile:v", "main10")
                    } else {
                        args += listOf("-pix_fmt", "yuv420p")
                    }

                    // Explicit VUI colorimetry + Cinema Sharp flags (no-sao, gentler deblocking, AQ3)
                    val x265Params = mutableListOf(
                        "colorprim=$cPrim",
                        "transfer=$cTrc",
                        "colormatrix=$cSpace",
                        "range=$x265Range"
                    )
                    if (config.cinemaSharpTuning) {
                        x265Params += listOf(
                            "no-sao=1",
                            "deblock=-1,-1",
                            "aq-mode=3",
                            "psy-rd=2.0",
                            "psy-rdoq=1.0"
                        )
                    }
                    args += listOf(
                        "-x265-params", x265Params.joinToString(":"),
                        "-color_range", cRange,
                        "-color_primaries", cPrim,
                        "-color_trc", cTrc,
                        "-colorspace", cSpace
                    )
                    if (fmt == "mp4") {
                        args += listOf("-tag:v", "hvc1")
                    }
                }
            }
        }

        when (config.audioChoice) {
            AudioEncodeChoice.COPY -> args += listOf("-c:a", "copy")
            AudioEncodeChoice.AAC_128 -> args += listOf("-c:a", "aac", "-b:a", "128k")
            AudioEncodeChoice.OPUS_96 -> args += listOf("-c:a", "libopus", "-b:a", "96k")
        }

        if (config.keepAllStreams && sampleDurationSec == null) {
            args += listOf("-c:s", if (fmt == "mp4") "mov_text" else "copy")
        }

        if (fmt == "mp4") {
            args += listOf("-movflags", "+faststart")
        }

        args += outputFile.absolutePath
        return args
    }

    /**
     * Parses a user-entered timestamp like "90", "12:30", or "1:05:20" into seconds.
     * Returns null if blank or invalid.
     */
    fun parseTimestampToSeconds(raw: String): Double? {
        val clean = raw.trim()
        if (clean.isEmpty() || clean.equals("auto", ignoreCase = true)) return null
        val parts = clean.split(":")
        return when (parts.size) {
            1 -> parts[0].toDoubleOrNull()?.takeIf { it >= 0.0 }
            2 -> {
                val m = parts[0].toDoubleOrNull() ?: return null
                val s = parts[1].toDoubleOrNull() ?: return null
                if (m < 0 || s < 0) null else m * 60.0 + s
            }
            3 -> {
                val h = parts[0].toDoubleOrNull() ?: return null
                val m = parts[1].toDoubleOrNull() ?: return null
                val s = parts[2].toDoubleOrNull() ?: return null
                if (h < 0 || m < 0 || s < 0) null else h * 3600.0 + m * 60.0 + s
            }
            else -> null
        }
    }

    /**
     * Resolves a user's sample start input (blank = Auto 35%, "50%" = percentage, or "MM:SS"/"HH:MM:SS")
     * safely within [0, durationSec - sampleDurationSec].
     */
    fun resolveSampleStartSec(rawInput: String, durationSec: Double, sampleDurationSec: Double = 10.0): Double {
        val clean = rawInput.trim()
        val rawSec = when {
            clean.isEmpty() || clean.equals("auto", ignoreCase = true) -> {
                if (durationSec > 35.0) durationSec * 0.35 else 0.0
            }
            clean.endsWith("%") -> {
                val pct = clean.removeSuffix("%").trim().toDoubleOrNull()?.coerceIn(0.0, 95.0)
                if (pct != null && durationSec > 0.0) durationSec * (pct / 100.0) else 0.0
            }
            else -> parseTimestampToSeconds(clean) ?: if (durationSec > 35.0) durationSec * 0.35 else 0.0
        }
        val maxStart = if (durationSec > sampleDurationSec) (durationSec - sampleDurationSec) else 0.0
        return rawSec.coerceIn(0.0, maxStart.coerceAtLeast(0.0))
    }

    /**
     * Builds a clean, sortable filename for side-by-side comparison clips saved to Downloads/MediaToolkit
     * (all prefixed with COMPARE_ so they group together and are effortless to delete later).
     */
    fun buildCompareSampleFilename(
        sourceDisplayName: String,
        tag: String,
        startSec: Double,
        ext: String
    ): String {
        val base = CommandParser.sanitizeFilename(sourceDisplayName.substringBeforeLast('.'))
            .ifBlank { "video" }
            .take(28)
        val cleanTag = CommandParser.sanitizeFilename(tag).ifBlank { "sample" }
        val total = startSec.roundToLong().coerceAtLeast(0L)
        val h = total / 3600L
        val m = (total % 3600L) / 60L
        val s = total % 60L
        val stamp = if (h > 0) String.format(Locale.US, "%dh%02dm%02ds", h, m, s)
        else String.format(Locale.US, "%02dm%02ds", m, s)
        val cleanExt = ext.trim().lowercase(Locale.US).ifBlank { "mkv" }
        return "COMPARE_${base}_${cleanTag}_at_${stamp}.$cleanExt"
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
