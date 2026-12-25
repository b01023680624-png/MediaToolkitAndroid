package com.mediatoolkit.android.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

object LogSharer {

    private val client = OkHttpClient.Builder()
        .followRedirects(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val HEADER_SECRET_RE = Regex(
        """(?im)^(\s*(?:authorization|cookie|set-cookie|x-api-key|x-auth-token|proxy-authorization)\s*[:=]\s*)(.+)$"""
    )
    private val CLI_KEY_RE = Regex("""(?i)(--key\s+)(\S+)""")
    private val HEX_KEY_PAIR_RE = Regex("""\b[0-9a-fA-F]{32}:[0-9a-fA-F]{32}\b""")
    private val VOLATILE_URL_TOKEN_RE = Regex(
        """(?i)([?&/](?:token|hmac|sig|signature|auth|hdnts|exp|expires|psid|pathsig|policy|x-amz-signature|x-amz-security-token)=)([^&\s/"']+)"""
    )

    fun redactSensitiveText(raw: String): String {
        var out = raw
        out = HEADER_SECRET_RE.replace(out) { "${it.groupValues[1]}[REDACTED]" }
        out = CLI_KEY_RE.replace(out) { "${it.groupValues[1]}[REDACTED_KEY]" }
        out = HEX_KEY_PAIR_RE.replace(out, "[REDACTED_KID:KEY]")
        out = VOLATILE_URL_TOKEN_RE.replace(out) { "${it.groupValues[1]}[REDACTED]" }
        return out
    }

    fun buildJobDiagnosticReport(
        job: DownloadJobState,
        appVersion: String,
        deviceSummary: String
    ): String {
        val sb = StringBuilder()
        sb.appendLine("=== MediaToolkit Android Diagnostic Log ===")
        sb.appendLine("App Version : v$appVersion")
        sb.appendLine("Device      : $deviceSummary")
        sb.appendLine("Job ID      : ${job.jobId}")
        sb.appendLine("Title       : ${job.title}")
        sb.appendLine("Status      : ${job.status.label} (${job.progress.toInt()}%)")
        sb.appendLine("Detail      : ${job.detail}")
        sb.appendLine("Mux Format  : ${job.muxFormat.uppercase()} (autoMux=${job.autoMux})")
        sb.appendLine("Threads/Ret : ${job.threadCount} threads / ${job.retryCount} retries")
        sb.appendLine("Keys Count  : ${job.keys.size}")
        sb.appendLine("Headers Cnt : ${job.headers.size}")
        sb.appendLine("Source URL  : ${redactSensitiveText(job.sourceUrl)}")
        sb.appendLine()
        sb.appendLine("--- Tracks (${job.tracks.size}) ---")
        job.tracks.forEachIndexed { idx, t ->
            val savedInfo = if (t.hasValidSavedFile()) "SAVED" else t.status.name
            val errPart = if (t.error.isNotBlank()) " | err=${t.error}" else ""
            sb.appendLine("  [${idx + 1}] ${t.kind} | ${t.label} | $savedInfo (${t.progress.toInt()}%)$errPart")
        }
        sb.appendLine()
        sb.appendLine("--- Logs (${job.logs.size} lines) ---")
        for (line in job.logs) {
            sb.appendLine(redactSensitiveText(line))
        }
        return sb.toString()
    }

    fun buildToolsDiagnosticReport(
        toolTitle: String,
        logs: List<String>,
        appVersion: String,
        deviceSummary: String
    ): String {
        val sb = StringBuilder()
        sb.appendLine("=== MediaToolkit Android Tools Log ===")
        sb.appendLine("App Version : v$appVersion")
        sb.appendLine("Device      : $deviceSummary")
        sb.appendLine("Tool        : $toolTitle")
        sb.appendLine()
        for (line in logs) {
            sb.appendLine(redactSensitiveText(line))
        }
        return sb.toString()
    }

    suspend fun uploadLog(reportText: String): String = withContext(Dispatchers.IO) {
        val clean = redactSensitiveText(reportText).take(250_000)
        // Primary: paste.rs (matches PC MediaToolkitGUI)
        try {
            val req = Request.Builder()
                .url("https://paste.rs/")
                .header("User-Agent", "MediaToolkitAndroid")
                .post(clean.toRequestBody("text/plain; charset=utf-8".toMediaType()))
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string()?.trim().orEmpty()
                    if (body.startsWith("http://") || body.startsWith("https://")) {
                        return@withContext body.lines().first().trim()
                    }
                }
            }
        } catch (_: Exception) {
        }

        // Fallback: paste.sh / dpaste.org
        try {
            val formBody = okhttp3.FormBody.Builder()
                .add("content", clean)
                .add("syntax", "text")
                .add("expiry_days", "7")
                .build()
            val req = Request.Builder()
                .url("https://dpaste.com/api/v2/")
                .header("User-Agent", "MediaToolkitAndroid")
                .post(formBody)
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string()?.trim().orEmpty()
                    if (body.startsWith("http://") || body.startsWith("https://")) {
                        return@withContext body.lines().first().trim()
                    }
                }
            }
        } catch (_: Exception) {
        }

        throw RuntimeException("Could not reach paste.rs or dpaste.com — check internet connection or use Share / Copy instead.")
    }
}
