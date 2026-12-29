package com.mediatoolkit.android.core

import java.io.File
import java.util.Locale

enum class TrackKind { VIDEO, AUDIO, SUBTITLE }

enum class TrackStatus { PENDING, RUNNING, COMPLETED, FAILED }

enum class JobStatus(val label: String) {
    QUEUED("Queued"),
    RUNNING("Running"),
    PAUSED("Paused"),
    COMPLETED("Completed"),
    FAILED("Failed"),
    CANCELED("Canceled")
}

object FormatUtils {
    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var v = bytes.toDouble()
        var idx = 0
        while (v >= 1024.0 && idx < units.lastIndex) {
            v /= 1024.0
            idx++
        }
        return if (idx == 0) "${bytes} B" else String.format(Locale.US, "%.1f %s", v, units[idx])
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return ""
        return "${formatBytes(bytesPerSec)}/s"
    }

    fun formatEta(seconds: Long): String {
        if (seconds <= 0L || seconds > 86400L * 7) return ""
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }
}

data class ParsedCommand(
    val detected: Boolean = false,
    val sourceKind: String = "",
    val url: String = "",
    val headers: List<String> = emptyList(),
    val keys: List<String> = emptyList(),
    val saveName: String = "",
    val muxFormat: String = "",
    val threadCount: Int? = null,
    val retryCount: Int? = null,
    val subFormat: String = ""
) {
    fun summary(): String {
        val parts = mutableListOf<String>()
        if (url.isNotBlank()) parts += "URL"
        if (headers.isNotEmpty()) parts += "${headers.size} header(s)"
        if (keys.isNotEmpty()) parts += "${keys.size} key(s)"
        if (saveName.isNotBlank()) parts += "name '$saveName'"
        if (muxFormat.isNotBlank()) parts += muxFormat.uppercase()
        if (threadCount != null) parts += "$threadCount threads"
        return parts.joinToString(", ")
    }
}

data class SegmentItem(
    val index: Int,
    val url: String,
    val keyMethod: String = "",
    val keyUri: String = "",
    val keyIvHex: String = ""
)

data class ResolvedMediaPlaylist(
    val initUrl: String = "",
    val segments: List<SegmentItem> = emptyList(),
    val isSubtitle: Boolean = false
)

data class StreamTrack(
    val kind: TrackKind,
    val index: Int,
    val groupId: String = "",
    val resolution: String = "",
    val bandwidthBps: Long = 0L,
    val codecs: String = "",
    val frameRate: String = "",
    val language: String = "",
    val name: String = "",
    val channels: String = "",
    val role: String = "",
    val extension: String = "",
    val mediaUrl: String = "",
    val preResolved: ResolvedMediaPlaylist? = null
) {
    val bandwidthKbps: Int
        get() = if (bandwidthBps > 0) Math.round(bandwidthBps / 1000.0).toInt() else 0

    val height: Int
        get() {
            val lower = resolution.lowercase()
            if (!lower.contains("x")) return 0
            return lower.substringAfter("x").toIntOrNull() ?: 0
        }

    /**
     * Token-independent identity key used to preserve already-saved tracks across Edit Tracks
     * and Update Link operations even after signed manifest URLs expire and change.
     */
    fun stableMatchKey(): String = when (kind) {
        TrackKind.VIDEO -> "V|${resolution.lowercase()}|${bandwidthKbps}|${codecs.substringBefore(".").lowercase()}|${groupId.lowercase()}"
        TrackKind.AUDIO -> "A|${groupId.lowercase()}|${language.lowercase()}|${name.lowercase()}|${bandwidthKbps}|${channels}"
        TrackKind.SUBTITLE -> "S|${groupId.lowercase()}|${language.lowercase()}|${name.lowercase()}|${role.lowercase()}|${extension.lowercase()}"
    }

    private fun isUuidLike(value: String): Boolean =
        Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", RegexOption.IGNORE_CASE)
            .containsMatchIn(value)

    private fun compactId(value: String): String {
        if (value.isBlank()) return ""
        return if (isUuidLike(value) || value.length > 24) value.take(14) + "…" else value
    }

    fun displayLabel(): String = when (kind) {
        TrackKind.VIDEO -> {
            val parts = mutableListOf<String>()
            if (resolution.isNotBlank()) {
                val tag = when (height) {
                    2160 -> "4K"
                    1440 -> "1440p"
                    1080 -> "1080p"
                    720 -> "720p"
                    480 -> "480p"
                    360 -> "360p"
                    else -> ""
                }
                parts += if (tag.isNotBlank()) "$resolution ($tag)" else resolution
            } else {
                parts += compactId(groupId).ifBlank { "Video #${index + 1}" }
            }
            if (bandwidthKbps > 0) {
                parts += if (bandwidthKbps >= 1000) {
                    String.format(Locale.US, "%.2f Mbps", bandwidthKbps / 1000.0)
                } else {
                    "$bandwidthKbps Kbps"
                }
            }
            if (frameRate.isNotBlank() && frameRate != "0" && frameRate != "0.0") {
                parts += "$frameRate fps"
            }
            if (codecs.isNotBlank()) {
                parts += codecs.substringBefore(".")
            }
            parts.joinToString(" • ")
        }

        TrackKind.AUDIO -> {
            val parts = mutableListOf<String>()
            val hasHuman = name.isNotBlank() || language.isNotBlank()
            if (hasHuman) {
                var primary = name.ifBlank { language }
                if (name.isNotBlank() && language.isNotBlank() && !name.contains(language, ignoreCase = true)) {
                    primary = "$name ($language)"
                }
                parts += primary
                if (groupId.isNotBlank() && !isUuidLike(groupId) && !primary.contains(groupId, ignoreCase = true)) {
                    parts += groupId
                }
            }
            if (bandwidthKbps > 0) parts += "$bandwidthKbps Kbps"
            if (channels.isNotBlank()) parts += "${channels}ch"
            if (codecs.isNotBlank()) parts += codecs.substringBefore(".")
            if (role.isNotBlank() && !role.equals("main", ignoreCase = true)) parts += role
            if (!hasHuman && groupId.isNotBlank()) parts += compactId(groupId)
            if (parts.isEmpty()) parts += "Audio #${index + 1}"
            parts.joinToString(" • ")
        }

        TrackKind.SUBTITLE -> {
            val parts = mutableListOf<String>()
            var primary = name.ifBlank { language }.ifBlank { compactId(groupId) }.ifBlank { "Subtitle #${index + 1}" }
            if (name.isNotBlank() && language.isNotBlank() && !name.contains(language, ignoreCase = true)) {
                primary = "$name ($language)"
            }
            parts += primary
            if (role.isNotBlank() && !role.equals("subtitle", ignoreCase = true) && !role.equals("main", ignoreCase = true)) {
                parts += role
            }
            if (extension.isNotBlank()) parts += extension.uppercase()
            if (groupId.isNotBlank() && !isUuidLike(groupId) && !primary.contains(groupId, ignoreCase = true)) {
                parts += groupId
            }
            parts.joinToString(" • ")
        }
    }

    fun detailSummaryLine(): String {
        val fields = mutableListOf<String>()
        if (resolution.isNotBlank()) fields += "Res: $resolution"
        if (name.isNotBlank()) fields += "Name: $name"
        if (language.isNotBlank()) fields += "Lang: $language"
        if (bandwidthKbps > 0) {
            val bw = if (bandwidthKbps >= 1000) {
                String.format(Locale.US, "%.2f Mbps", bandwidthKbps / 1000.0)
            } else {
                "$bandwidthKbps Kbps"
            }
            fields += "Bitrate: $bw"
        }
        if (channels.isNotBlank()) fields += "Channels: ${channels}ch"
        if (frameRate.isNotBlank() && frameRate != "0") fields += "FPS: $frameRate"
        if (codecs.isNotBlank()) fields += "Codec: $codecs"
        if (role.isNotBlank()) fields += "Role: $role"
        if (extension.isNotBlank()) fields += "Format: ${extension.uppercase()}"
        if (groupId.isNotBlank()) fields += "ID: $groupId"
        return if (fields.isNotEmpty()) fields.joinToString("  |  ") else displayLabel()
    }
}

data class StreamProbeResult(
    val manifestType: String, // "HLS" | "DASH"
    val sourceUrl: String,
    val videos: List<StreamTrack> = emptyList(),
    val audios: List<StreamTrack> = emptyList(),
    val subtitles: List<StreamTrack> = emptyList()
) {
    val totalCount: Int get() = videos.size + audios.size + subtitles.size
}

data class TrackTask(
    val trackId: String,
    val kind: TrackKind,
    val label: String,
    val language: String,
    val mediaUrl: String,
    val extension: String,
    val matchKey: String = "",
    val preResolved: ResolvedMediaPlaylist? = null,
    val status: TrackStatus = TrackStatus.PENDING,
    val progress: Float = 0f,
    val savedFile: String = "",
    val error: String = ""
) {
    fun hasValidSavedFile(): Boolean {
        if (savedFile.isBlank()) return false
        val f = File(savedFile)
        return f.isFile && f.length() > 0L
    }
}

data class DownloadJobState(
    val jobId: String,
    val title: String,
    val sourceUrl: String,
    val headers: List<String>,
    val keys: List<String>,
    val saveName: String,
    val muxFormat: String,
    val autoMux: Boolean,
    val autoCompress: Boolean = false,
    val compressPresetId: String = CompressPresetId.HW_HEVC_HQ.name,
    val compressConfigJson: String = "",
    val threadCount: Int,
    val retryCount: Int,
    val tracks: List<TrackTask>,
    val status: JobStatus = JobStatus.QUEUED,
    val progress: Float = 0f,
    val detail: String = "Waiting in queue...",
    val activePhase: String = "", // "" | "downloading" | "merging" | "decrypting" | "muxing" | "compressing"
    val speedBytesPerSec: Long = 0L,
    val downloadedBytes: Long = 0L,
    val etaSeconds: Long = 0L,
    val boostStatusLine: String = "",
    val hasProbedStreams: Boolean = false,
    val pausedByNetworkLoss: Boolean = false,
    val outputPath: String = "",
    val outputUri: String = "",
    val logs: List<String> = emptyList(),
    val createdAt: String = ""
) {
    val isCriticalPhase: Boolean
        get() = status == JobStatus.RUNNING && activePhase in setOf("merging", "decrypting", "muxing", "compressing")

    val criticalPhaseLabel: String
        get() = when (activePhase) {
            "merging" -> "Merging"
            "decrypting" -> "Decrypting"
            "muxing" -> "Muxing"
            "compressing" -> "Compressing"
            else -> ""
        }

    /**
     * Extracts the webpage URL from Referer (or Origin) header so the user can always
     * identify which page/episode a batch download came from and reopen it to refresh expired links.
     */
    fun refererUrl(): String {
        val map = CommandParser.parseHeadersMap(headers)
        val ref = map.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value?.trim().orEmpty()
        if (ref.startsWith("http://", true) || ref.startsWith("https://", true)) return ref
        val origin = map.entries.firstOrNull { it.key.equals("Origin", ignoreCase = true) }?.value?.trim().orEmpty()
        if (origin.startsWith("http://", true) || origin.startsWith("https://", true)) return origin
        return ""
    }

    /**
     * Returns a compact, readable identifier for this job's source (Referer path if present,
     * otherwise stream host + path without noisy auth query parameters).
     */
    fun sourceSummaryHint(): String {
        val ref = refererUrl()
        if (ref.isNotBlank()) {
            return "Page: ${compactUrlForDisplay(ref)}"
        }
        if (sourceUrl.isNotBlank()) {
            return "URL: ${compactUrlForDisplay(sourceUrl)}"
        }
        return ""
    }

    fun speedMetricsText(): String {
        val parts = mutableListOf<String>()
        if (speedBytesPerSec > 0L) {
            parts += FormatUtils.formatSpeed(speedBytesPerSec)
        } else if (status == JobStatus.RUNNING && activePhase == "downloading") {
            parts += "0 B/s"
        }
        if (downloadedBytes > 0L) parts += FormatUtils.formatBytes(downloadedBytes)
        if (etaSeconds > 0L) parts += "ETA ${FormatUtils.formatEta(etaSeconds)}"
        return parts.joinToString("  •  ")
    }

    fun trackSummaryText(): String {
        val parts = tracks.map { t ->
            val st = t.status
            val icon = when (st) {
                TrackStatus.COMPLETED -> "✓"
                TrackStatus.RUNNING -> "⟳"
                TrackStatus.FAILED -> "✕"
                TrackStatus.PENDING -> "○"
            }
            if (st == TrackStatus.RUNNING && t.progress > 0f) {
                "$icon ${t.label} (${t.progress.toInt()}%)"
            } else {
                "$icon ${t.label}"
            }
        }.toMutableList()
        if (autoMux && tracks.size > 1) {
            val mIcon = when {
                status == JobStatus.COMPLETED -> "✓"
                activePhase == "muxing" -> "⟳"
                else -> "○"
            }
            parts += "$mIcon Mux ${muxFormat.uppercase()}"
        }
        return parts.joinToString("  •  ")
    }
}
