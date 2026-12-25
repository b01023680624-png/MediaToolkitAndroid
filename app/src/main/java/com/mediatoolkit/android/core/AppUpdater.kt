package com.mediatoolkit.android.core

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class AppUpdateInfo(
    val updateAvailable: Boolean,
    val latestTag: String,
    val title: String,
    val notes: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long
)

object AppUpdater {

    private val client = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun parseVersionTuple(tag: String): List<Int> {
        val core = tag.trim().removePrefix("v").removePrefix("V").substringBefore("-")
        return core.split(".").mapNotNull { it.toIntOrNull() }.ifEmpty { listOf(0) }
    }

    fun isRemoteNewer(
        currentVersion: String,
        installedTag: String,
        remoteTag: String
    ): Boolean {
        val cleanRemote = remoteTag.trim()
        if (cleanRemote.isBlank()) return false
        if (installedTag.isNotBlank() && installedTag.equals(cleanRemote, ignoreCase = true)) {
            return false
        }
        val curTuple = parseVersionTuple(currentVersion)
        val remTuple = parseVersionTuple(cleanRemote)
        val maxLen = maxOf(curTuple.size, remTuple.size)
        for (i in 0 until maxLen) {
            val c = curTuple.getOrElse(i) { 0 }
            val r = remTuple.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        // Same base version (e.g. 1.1.0): check build suffix or changed installedTag
        val curBuild = Regex("build\\.(\\d+)", RegexOption.IGNORE_CASE).find(installedTag)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val remBuild = Regex("build\\.(\\d+)", RegexOption.IGNORE_CASE).find(cleanRemote)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        if (installedTag.isNotBlank() && remBuild > curBuild) return true
        return false
    }

    suspend fun checkForUpdate(
        repo: String,
        currentVersion: String,
        installedTag: String = ""
    ): AppUpdateInfo = withContext(Dispatchers.IO) {
        val apiUrl = "https://api.github.com/repos/$repo/releases/latest"
        val req = Request.Builder()
            .url(apiUrl)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "MediaToolkitAndroid/$currentVersion")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw RuntimeException("GitHub returned HTTP ${resp.code}")
            }
            val body = resp.body?.string() ?: throw RuntimeException("Empty response from GitHub")
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "").trim()
            val title = json.optString("name", tag).ifBlank { tag }
            val notes = json.optString("body", "").trim()
            val assets = json.optJSONArray("assets")

            var apkUrl = ""
            var apkSize = 0L
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val name = a.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = a.optString("browser_download_url", "")
                        apkSize = a.optLong("size", 0L)
                        break
                    }
                }
            }
            if (apkUrl.isBlank()) {
                throw RuntimeException("Latest release ($tag) does not contain an APK asset.")
            }

            AppUpdateInfo(
                updateAvailable = isRemoteNewer(currentVersion, installedTag, tag),
                latestTag = tag,
                title = title,
                notes = notes,
                apkDownloadUrl = apkUrl,
                apkSizeBytes = apkSize
            )
        }
    }

    suspend fun downloadApk(
        context: Context,
        downloadUrl: String,
        onProgress: (Float, Long, Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val apkFile = File(updatesDir, "MediaToolkitAndroid_update.apk")
        val partFile = File(updatesDir, "MediaToolkitAndroid_update.apk.part")

        val req = Request.Builder()
            .url(downloadUrl)
            .header("User-Agent", "MediaToolkitAndroid")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw RuntimeException("Download failed: HTTP ${resp.code}")
            }
            val body = resp.body ?: throw RuntimeException("Empty APK download body")
            val total = body.contentLength()
            var downloaded = 0L
            val buf = ByteArray(65536)

            FileOutputStream(partFile).use { out ->
                body.byteStream().use { inp ->
                    var n: Int
                    var lastEmit = 0L
                    while (inp.read(buf).also { n = it } != -1) {
                        out.write(buf, 0, n)
                        downloaded += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 120L || (total > 0 && downloaded >= total)) {
                            lastEmit = now
                            val pct = if (total > 0) (downloaded.toFloat() / total.toFloat()) * 100f else -1f
                            onProgress(pct, downloaded, total)
                        }
                    }
                }
            }
        }

        if (!partFile.renameTo(apkFile)) {
            partFile.copyTo(apkFile, overwrite = true)
            partFile.delete()
        }
        apkFile
    }

    fun launchInstaller(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
