package com.mediatoolkit.android.core

import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class HistoryEntry(
    val jobId: String,
    val title: String,
    val url: String,
    val normalizedUrl: String,
    val normalizedTitle: String,
    val outputPath: String = "",
    val status: String = "Added",
    val addedAt: String = "",
    val updatedAt: String = ""
)

data class DuplicateMatch(
    val source: String, // "queue" | "history" | "file"
    val reason: String,
    val title: String,
    val status: String,
    val whenText: String = "",
    val jobId: String = "",
    val outputPath: String = "",
    val fileSizeBytes: Long = 0L
) {
    fun bannerText(): String {
        val details = mutableListOf(status)
        if (whenText.isNotBlank()) details += whenText
        if (fileSizeBytes > 0L) details += FormatUtils.formatBytes(fileSizeBytes)
        details += reason
        val where = when (source) {
            "queue" -> "in Queue"
            "file" -> "in Downloads"
            else -> "in History"
        }
        return "Already added before ($where): \"$title\"  •  ${details.joinToString(" • ")}"
    }

    fun dialogText(): String {
        val lines = mutableListOf(
            "You already added or downloaded \"$title\" before.",
            "",
            "Match: $reason",
            "Status: $status"
        )
        if (whenText.isNotBlank()) lines += "When: $whenText"
        if (outputPath.isNotBlank()) {
            val sz = if (fileSizeBytes > 0L) " (${FormatUtils.formatBytes(fileSizeBytes)})" else ""
            lines += "File: $outputPath$sz"
        }
        if (source == "queue") {
            lines += ""
            lines += "Tip: Tap 'View Existing Job' to resume, edit, or update that job instead of adding a duplicate."
        }
        return lines.joinToString("\n")
    }
}

class DownloadHistory(private val historyFile: File) {

    private val entriesList = mutableListOf<HistoryEntry>()

    init {
        load()
    }

    fun entries(): List<HistoryEntry> = synchronized(entriesList) { entriesList.toList() }

    fun count(): Int = synchronized(entriesList) { entriesList.size }

    fun clear() {
        synchronized(entriesList) {
            entriesList.clear()
            saveLocked()
        }
    }

    fun recordJob(job: DownloadJobState) {
        val normUrl = normalizeStreamUrl(job.sourceUrl)
        val normTitle = normalizeTitle(job.saveName.ifBlank { job.title })
        if (normUrl.isBlank() && normTitle.isBlank()) return
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())

        synchronized(entriesList) {
            val idx = entriesList.indexOfFirst { it.jobId == job.jobId }
            if (idx >= 0) {
                val old = entriesList[idx]
                entriesList[idx] = old.copy(
                    title = job.saveName.ifBlank { job.title },
                    url = job.sourceUrl,
                    normalizedUrl = normUrl.ifBlank { old.normalizedUrl },
                    normalizedTitle = normTitle.ifBlank { old.normalizedTitle },
                    outputPath = job.outputPath.ifBlank { old.outputPath },
                    status = job.status.label,
                    updatedAt = now
                )
            } else {
                entriesList += HistoryEntry(
                    jobId = job.jobId,
                    title = job.saveName.ifBlank { job.title },
                    url = job.sourceUrl,
                    normalizedUrl = normUrl,
                    normalizedTitle = normTitle,
                    outputPath = job.outputPath,
                    status = job.status.label,
                    addedAt = now,
                    updatedAt = now
                )
                if (entriesList.size > MAX_ENTRIES) {
                    val dropCount = entriesList.size - MAX_ENTRIES
                    repeat(dropCount) { entriesList.removeAt(0) }
                }
            }
            saveLocked()
        }
    }

    fun findDuplicate(
        url: String,
        saveName: String,
        muxFormat: String = "mp4",
        queueJobs: List<DownloadJobState> = emptyList(),
        context: Context? = null
    ): DuplicateMatch? {
        val normUrl = normalizeStreamUrl(url)
        val normTitle = normalizeTitle(saveName)
        if (normUrl.isBlank() && normTitle.isBlank()) return null

        // 1. Check current Queue first (most actionable — user can tap View Existing Job)
        for (job in queueJobs) {
            val urlMatch = normUrl.isNotBlank() && normalizeStreamUrl(job.sourceUrl) == normUrl
            val titleMatch = normTitle.isNotBlank() && normalizeTitle(job.saveName.ifBlank { job.title }) == normTitle
            if (urlMatch || titleMatch) {
                val reason = when {
                    urlMatch && titleMatch -> "Same stream URL & title"
                    urlMatch -> "Same stream URL"
                    else -> "Same output title"
                }
                return DuplicateMatch(
                    source = "queue",
                    reason = reason,
                    title = job.saveName.ifBlank { job.title },
                    status = job.status.label,
                    whenText = if (job.createdAt.isNotBlank()) "Today ${job.createdAt}" else "",
                    jobId = job.jobId,
                    outputPath = job.outputPath
                )
            }
        }

        // 2. Check persistent download_history.json (survives queue clearing & restarts!)
        val snapshot = entries()
        for (entry in snapshot.asReversed()) {
            val urlMatch = normUrl.isNotBlank() && entry.normalizedUrl == normUrl
            val titleMatch = normTitle.isNotBlank() && entry.normalizedTitle == normTitle
            if (urlMatch || titleMatch) {
                val reason = when {
                    urlMatch && titleMatch -> "Same stream URL & title"
                    urlMatch -> "Same stream URL"
                    else -> "Same output title"
                }
                return DuplicateMatch(
                    source = "history",
                    reason = reason,
                    title = entry.title,
                    status = entry.status,
                    whenText = entry.updatedAt.ifBlank { entry.addedAt },
                    outputPath = entry.outputPath
                )
            }
        }

        // 3. Check if an output file already exists in Downloads/MediaToolkit/
        if (normTitle.isNotBlank() && context != null) {
            findExistingOutputFile(context, saveName, muxFormat)?.let { return it }
        }

        return null
    }

    private fun findExistingOutputFile(context: Context, saveName: String, muxFormat: String): DuplicateMatch? {
        val safe = CommandParser.sanitizeFilename(saveName)
        if (safe.isBlank()) return null
        val candidates = linkedSetOf(
            "$safe.${muxFormat.lowercase()}",
            "$safe.mp4",
            "$safe.mkv"
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val projection = arrayOf(
                    MediaStore.Downloads.DISPLAY_NAME,
                    MediaStore.Downloads.SIZE,
                    MediaStore.Downloads.DATE_MODIFIED
                )
                val sel = "${MediaStore.Downloads.RELATIVE_PATH} LIKE ? AND (${candidates.joinToString(" OR ") { "${MediaStore.Downloads.DISPLAY_NAME} = ?" }})"
                val args = arrayOf("%MediaToolkit%") + candidates.toTypedArray()
                context.contentResolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    projection,
                    sel,
                    args,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val name = cursor.getString(0) ?: safe
                        val size = cursor.getLong(1)
                        val mtime = cursor.getLong(2) * 1000L
                        if (size > 0L) {
                            val dateStr = if (mtime > 0L) SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(mtime)) else ""
                            return DuplicateMatch(
                                source = "file",
                                reason = "File already exists in Downloads/MediaToolkit",
                                title = name,
                                status = "Saved on phone",
                                whenText = dateStr,
                                outputPath = "Downloads/MediaToolkit/$name",
                                fileSizeBytes = size
                            )
                        }
                    }
                }
            } catch (_: Exception) {
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "MediaToolkit")
            if (dir.isDirectory) {
                for (fname in candidates) {
                    val f = File(dir, fname)
                    if (f.isFile && f.length() > 0L) {
                        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(f.lastModified()))
                        return DuplicateMatch(
                            source = "file",
                            reason = "File already exists in Downloads/MediaToolkit",
                            title = f.name,
                            status = "Saved on phone",
                            whenText = dateStr,
                            outputPath = f.absolutePath,
                            fileSizeBytes = f.length()
                        )
                    }
                }
            }
        }
        return null
    }

    private fun load() {
        if (!historyFile.isFile) return
        try {
            val arr = JSONArray(historyFile.readText())
            synchronized(entriesList) {
                entriesList.clear()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val url = o.optString("url", "")
                    val title = o.optString("title", "")
                    entriesList += HistoryEntry(
                        jobId = o.optString("jobId", ""),
                        title = title,
                        url = url,
                        normalizedUrl = o.optString("normalizedUrl").ifBlank { normalizeStreamUrl(url) },
                        normalizedTitle = o.optString("normalizedTitle").ifBlank { normalizeTitle(title) },
                        outputPath = o.optString("outputPath", ""),
                        status = o.optString("status", "Added"),
                        addedAt = o.optString("addedAt", ""),
                        updatedAt = o.optString("updatedAt", "")
                    )
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun saveLocked() {
        try {
            historyFile.parentFile?.mkdirs()
            val arr = JSONArray()
            for (e in entriesList.takeLast(MAX_ENTRIES)) {
                val o = JSONObject()
                o.put("jobId", e.jobId)
                o.put("title", e.title)
                o.put("url", e.url)
                o.put("normalizedUrl", e.normalizedUrl)
                o.put("normalizedTitle", e.normalizedTitle)
                o.put("outputPath", e.outputPath)
                o.put("status", e.status)
                o.put("addedAt", e.addedAt)
                o.put("updatedAt", e.updatedAt)
                arr.put(o)
            }
            val tmp = File(historyFile.parentFile, "${historyFile.name}.tmp")
            tmp.writeText(arr.toString(2))
            if (!tmp.renameTo(historyFile)) {
                tmp.copyTo(historyFile, overwrite = true)
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val MAX_ENTRIES = 1000

        private val VOLATILE_QUERY_KEYS = setOf(
            "auth", "e", "exp", "expires", "h", "hdnts", "hmac", "key-pair-id",
            "nonce", "pathsig", "policy", "psid", "rh", "sig", "signature", "st",
            "t", "timestamp", "token", "ts",
            "x-amz-credential", "x-amz-date", "x-amz-expires", "x-amz-security-token",
            "x-amz-signature", "x-amz-signedheaders"
        )

        private val VOLATILE_PATH_SEG_RE = Regex("^(exp|psid|hdnts|token|st|hmac|sig)=", RegexOption.IGNORE_CASE)
        private val GENERIC_TITLES = setOf("stream", "playlist", "master", "index", "manifest", "video", "audio", "download")
        private val AUTO_STAMP_RE = Regex("^[a-z0-9_-]+_\\d{8}_\\d{6}$", RegexOption.IGNORE_CASE)

        fun normalizeStreamUrl(url: String): String {
            val raw = url.trim().removeSurrounding("\"").removeSurrounding("'")
            if (raw.isBlank() || (!raw.startsWith("http://", true) && !raw.startsWith("https://", true))) {
                return ""
            }
            return try {
                val uri = URI(raw)
                val scheme = (uri.scheme ?: "https").lowercase(Locale.US)
                val host = (uri.host ?: "").lowercase(Locale.US)
                val port = if (uri.port > 0) ":${uri.port}" else ""
                val cleanPath = "/" + (uri.rawPath ?: "")
                    .split("/")
                    .filter { it.isNotBlank() && !VOLATILE_PATH_SEG_RE.containsMatchIn(it) }
                    .joinToString("/")
                val stableQs = (uri.rawQuery ?: "")
                    .split("&")
                    .filter { it.isNotBlank() }
                    .map { pair ->
                        val k = pair.substringBefore("=").lowercase(Locale.US)
                        val v = pair.substringAfter("=", "")
                        k to v
                    }
                    .filter { (k, _) -> k !in VOLATILE_QUERY_KEYS }
                    .sortedBy { it.first }
                    .joinToString("&") { (k, v) -> if (v.isEmpty()) k else "$k=$v" }
                val qPart = if (stableQs.isNotEmpty()) "?$stableQs" else ""
                "$scheme://$host$port$cleanPath$qPart"
            } catch (_: Exception) {
                raw.lowercase(Locale.US)
            }
        }

        fun normalizeTitle(name: String): String {
            val raw = name.trim()
                .replace(Regex("\\.(mp4|mkv|ts|m4a|mov|webm)$", RegexOption.IGNORE_CASE), "")
                .trim()
            if (raw.isBlank() || AUTO_STAMP_RE.matches(raw)) return ""
            val safe = CommandParser.sanitizeFilename(raw).lowercase(Locale.US)
            val collapsed = safe.replace(Regex("[\\s_\\-]+"), " ").trim()
            if (collapsed.length < 3 || collapsed in GENERIC_TITLES) return ""
            return collapsed
        }
    }
}
