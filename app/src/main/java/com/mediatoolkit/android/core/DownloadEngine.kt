package com.mediatoolkit.android.core

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class DownloadEngine(
    private val context: Context,
    private val fetcher: ManifestFetcher,
    private val nativeTools: NativeTools
) {
    private val aesKeyCache = ConcurrentHashMap<String, ByteArray>()

    fun workspaceDir(jobId: String): File = File(context.filesDir, "mtk_jobs/$jobId")

    suspend fun runJob(
        initialJob: DownloadJobState,
        isStopped: () -> Boolean,
        onStateUpdate: (DownloadJobState) -> Unit,
        onLog: (String) -> Unit
    ): DownloadJobState = withContext(Dispatchers.IO) {
        var job = initialJob.copy(status = JobStatus.RUNNING, detail = "Preparing workspace...")
        onStateUpdate(job)

        val wsDir = workspaceDir(job.jobId)
        val tmpRoot = File(wsDir, "tmp").apply { mkdirs() }
        val tracksDir = File(wsDir, "tracks").apply { mkdirs() }
        val headersMap = CommandParser.parseHeadersMap(job.headers)

        val updatedTracks = job.tracks.toMutableList()

        // Step 1: Download, Merge & Decrypt each incomplete track (skipping already-saved tracks!)
        for (tIdx in updatedTracks.indices) {
            if (isStopped()) throw CancellationException("Paused or canceled")

            val track = updatedTracks[tIdx]
            if (track.hasValidSavedFile()) {
                onLog("Skipping already saved track: ${track.label} ✓")
                updatedTracks[tIdx] = track.copy(status = TrackStatus.COMPLETED, progress = 100f)
                job = job.copy(tracks = updatedTracks.toList(), progress = computeOverallProgress(updatedTracks, job.autoMux, false))
                onStateUpdate(job)
                continue
            }

            updatedTracks[tIdx] = track.copy(status = TrackStatus.RUNNING, error = "")
            job = job.copy(
                tracks = updatedTracks.toList(),
                activePhase = "downloading",
                detail = "Stage [${tIdx + 1}/${updatedTracks.size}]: Resolving ${track.label}..."
            )
            onStateUpdate(job)
            onLog("--- Stage [${tIdx + 1}/${updatedTracks.size}]: ${track.label} ---")

            try {
                val resolved = track.preResolved ?: run {
                    val (finalUrl, body) = fetcher.fetchText(track.mediaUrl, headersMap)
                    ManifestParser.parseHlsMediaPlaylist(
                        content = body,
                        baseUrl = finalUrl,
                        isSubtitle = track.kind == TrackKind.SUBTITLE
                    )
                }

                if (resolved.segments.isEmpty()) {
                    throw RuntimeException("No segments found for ${track.label}")
                }

                val trackTmpDir = File(tmpRoot, track.trackId).apply { mkdirs() }
                val totalCount = resolved.segments.size + if (resolved.initUrl.isNotBlank()) 1 else 0
                val doneCounter = AtomicInteger(0)

                // Download init segment if present (fMP4)
                val initFile = if (resolved.initUrl.isNotBlank()) {
                    val f = File(trackTmpDir, "init.seg")
                    if (!f.isFile || f.length() == 0L) {
                        downloadFileWithRetry(resolved.initUrl, headersMap, f, job.retryCount, isStopped)
                    }
                    doneCounter.incrementAndGet()
                    f
                } else null

                // Download all media segments concurrently with per-segment resume!
                val sem = Semaphore(job.threadCount.coerceIn(1, 16))
                val failedSegments = AtomicInteger(0)

                coroutineScope {
                    val tasks = resolved.segments.map { seg ->
                        async(Dispatchers.IO) {
                            sem.withPermit {
                                if (isStopped()) throw CancellationException("Paused")
                                val segFile = File(trackTmpDir, String.format("seg_%06d.seg", seg.index))
                                if (!segFile.isFile || segFile.length() == 0L) {
                                    try {
                                        if (seg.keyMethod == "AES-128" && seg.keyUri.isNotBlank()) {
                                            val keyBytes = fetchAesKey(seg.keyUri, headersMap)
                                            val encrypted = downloadBytesWithRetry(seg.url, headersMap, job.retryCount, isStopped)
                                            val plain = decryptAes128(encrypted, keyBytes, seg.keyIvHex)
                                            writeAtomically(segFile, plain)
                                        } else {
                                            downloadFileWithRetry(seg.url, headersMap, segFile, job.retryCount, isStopped)
                                        }
                                    } catch (ce: CancellationException) {
                                        throw ce
                                    } catch (e: Exception) {
                                        failedSegments.incrementAndGet()
                                        onLog("WARN: Segment ${seg.index} failed: ${e.message}")
                                        return@withPermit
                                    }
                                }
                                val done = doneCounter.incrementAndGet()
                                if (done == totalCount || done % 5 == 0) {
                                    val pct = (done.toFloat() / totalCount.toFloat()) * 100f
                                    updatedTracks[tIdx] = updatedTracks[tIdx].copy(progress = pct)
                                    job = job.copy(
                                        tracks = updatedTracks.toList(),
                                        progress = computeOverallProgress(updatedTracks, job.autoMux, false),
                                        detail = "${track.label}: $done/$totalCount (${pct.toInt()}%)"
                                    )
                                    onStateUpdate(job)
                                }
                            }
                        }
                    }
                    tasks.awaitAll()
                }

                if (isStopped()) throw CancellationException("Paused")

                val missing = failedSegments.get()
                if (missing > 0) {
                    throw RuntimeException("$missing of ${resolved.segments.size} segment(s) failed — click Resume to retry only missing segments.")
                }

                // Step 2: Merge segments cleanly into raw track file
                job = job.copy(activePhase = "merging", detail = "Merging ${track.label}...")
                onStateUpdate(job)
                onLog("Merging ${resolved.segments.size} segments for ${track.label}...")

                val ext = when {
                    track.kind == TrackKind.SUBTITLE -> track.extension.ifBlank { "vtt" }
                    initFile != null -> "mp4"
                    track.kind == TrackKind.AUDIO -> "m4a"
                    else -> "ts"
                }
                val mergedFile = File(tracksDir, "${track.trackId}_merged.$ext")
                if (track.kind == TrackKind.SUBTITLE) {
                    mergeSubtitleSegments(resolved.segments, trackTmpDir, mergedFile)
                } else {
                    mergeBinarySegments(initFile, resolved.segments, trackTmpDir, mergedFile)
                }

                // Step 3: Decrypt with bundled ARM64 mp4decrypt if keys were supplied (video/audio only)
                var finalTrackFile = mergedFile
                if (job.keys.isNotEmpty() && track.kind != TrackKind.SUBTITLE) {
                    job = job.copy(activePhase = "decrypting", detail = "Decrypting ${track.label} with mp4decrypt...")
                    onStateUpdate(job)
                    val decFile = File(tracksDir, "${track.trackId}_dec.$ext")
                    val ok = nativeTools.runMp4Decrypt(
                        keys = job.keys,
                        inputFile = mergedFile,
                        outputFile = decFile,
                        onLog = onLog,
                        isCanceled = isStopped
                    )
                    if (!ok) {
                        decFile.delete()
                        throw RuntimeException("mp4decrypt failed on ${track.label} (raw segments safely kept for Resume).")
                    }
                    mergedFile.delete()
                    finalTrackFile = decFile
                }

                // ONLY clean up raw segments AFTER merge + decryption verified!
                trackTmpDir.deleteRecursively()

                updatedTracks[tIdx] = updatedTracks[tIdx].copy(
                    status = TrackStatus.COMPLETED,
                    progress = 100f,
                    savedFile = finalTrackFile.absolutePath,
                    error = ""
                )
                job = job.copy(
                    tracks = updatedTracks.toList(),
                    progress = computeOverallProgress(updatedTracks, job.autoMux, false),
                    detail = "Saved ${track.label} ✓"
                )
                onStateUpdate(job)
                onLog("Saved ${track.label} ✓ (${finalTrackFile.length() / 1024} KB)")

            } catch (ce: CancellationException) {
                updatedTracks[tIdx] = updatedTracks[tIdx].copy(status = TrackStatus.PENDING)
                throw ce
            } catch (e: Exception) {
                updatedTracks[tIdx] = updatedTracks[tIdx].copy(
                    status = TrackStatus.FAILED,
                    error = e.message ?: "Track failed"
                )
                val savedCount = updatedTracks.count { it.hasValidSavedFile() }
                val failDetail = "Failed on ${track.label}: ${e.message} ($savedCount track(s) safely saved — tap Resume)"
                onLog("ERROR: $failDetail")
                return@withContext job.copy(
                    tracks = updatedTracks.toList(),
                    status = JobStatus.FAILED,
                    activePhase = "",
                    detail = failDetail
                )
            }
        }

        // Step 4: Final Lossless Muxing with bundled ARM64 FFmpeg + Export to Downloads/MediaToolkit/
        val completedTracks = updatedTracks.filter { it.hasValidSavedFile() }
        if (completedTracks.isEmpty()) {
            return@withContext job.copy(status = JobStatus.FAILED, activePhase = "", detail = "No tracks completed.")
        }

        val safeName = CommandParser.sanitizeFilename(job.saveName).ifBlank { "media_${job.jobId}" }
        val fmt = if (job.muxFormat.equals("mkv", true)) "mkv" else "mp4"

        val stagedFinal: File = if (job.autoMux || completedTracks.size > 1) {
            job = job.copy(activePhase = "muxing", detail = "Muxing ${completedTracks.size} track(s) with FFmpeg...")
            onStateUpdate(job)
            val muxOut = File(wsDir, "$safeName.$fmt")
            val ok = nativeTools.runFfmpegMux(
                tracks = completedTracks,
                outputFile = muxOut,
                muxFormat = fmt,
                onLog = onLog,
                isCanceled = isStopped
            )
            if (!ok) {
                return@withContext job.copy(
                    tracks = updatedTracks.toList(),
                    status = JobStatus.FAILED,
                    activePhase = "",
                    detail = "FFmpeg mux failed (all completed tracks are still saved — tap Resume)."
                )
            }
            muxOut
        } else {
            File(completedTracks.first().savedFile)
        }

        val outExt = stagedFinal.extension.ifBlank { fmt }
        val displayFileName = "$safeName.$outExt"
        val (exportedPath, exportedUri) = exportToPublicDownloads(stagedFinal, displayFileName)
        onLog("Exported final file -> $exportedPath ✓")

        // Clean up temporary workspace after successful export!
        wsDir.deleteRecursively()

        job.copy(
            tracks = updatedTracks.toList(),
            status = JobStatus.COMPLETED,
            progress = 100f,
            activePhase = "",
            outputPath = exportedPath,
            outputUri = exportedUri,
            detail = "Completed -> $displayFileName"
        )
    }

    private fun computeOverallProgress(tracks: List<TrackTask>, autoMux: Boolean, muxDone: Boolean): Float {
        if (tracks.isEmpty()) return 0f
        val totalWeight = tracks.size + if (autoMux) 1 else 0
        var done = 0f
        for (t in tracks) {
            done += if (t.hasValidSavedFile()) 1f else (t.progress.coerceIn(0f, 100f) / 100f)
        }
        if (autoMux && muxDone) done += 1f
        return ((done / totalWeight.toFloat()) * 100f).coerceIn(0f, 100f)
    }

    private suspend fun fetchAesKey(uri: String, headers: Map<String, String>): ByteArray {
        aesKeyCache[uri]?.let { return it }
        val bytes = downloadBytesWithRetry(uri, headers, 3) { false }
        aesKeyCache[uri] = bytes
        return bytes
    }

    private fun decryptAes128(data: ByteArray, key: ByteArray, ivHex: String): ByteArray {
        val cleanHex = ivHex.removePrefix("0x").removePrefix("0X").padStart(32, '0').takeLast(32)
        val iv = ByteArray(16) { idx ->
            cleanHex.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    private suspend fun downloadBytesWithRetry(
        url: String,
        headers: Map<String, String>,
        retries: Int,
        isStopped: () -> Boolean
    ): ByteArray {
        var lastErr: Exception? = null
        for (attempt in 0..retries) {
            if (isStopped()) throw CancellationException("Paused")
            try {
                val reqBuilder = Request.Builder().url(url)
                for ((k, v) in headers) reqBuilder.header(k, v)
                fetcher.client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
                    return resp.body?.bytes() ?: throw RuntimeException("Empty body")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                lastErr = e
                if (attempt < retries) delay(400L * (attempt + 1))
            }
        }
        throw lastErr ?: RuntimeException("Download failed")
    }

    private suspend fun downloadFileWithRetry(
        url: String,
        headers: Map<String, String>,
        dest: File,
        retries: Int,
        isStopped: () -> Boolean
    ) {
        val bytes = downloadBytesWithRetry(url, headers, retries, isStopped)
        writeAtomically(dest, bytes)
    }

    private fun writeAtomically(dest: File, data: ByteArray) {
        val part = File(dest.parentFile, "${dest.name}.part")
        FileOutputStream(part).use { it.write(data) }
        if (!part.renameTo(dest)) {
            part.copyTo(dest, overwrite = true)
            part.delete()
        }
    }

    private fun mergeBinarySegments(initFile: File?, segments: List<SegmentItem>, tmpDir: File, outFile: File) {
        BufferedOutputStream(FileOutputStream(outFile), 65536).use { out ->
            val buf = ByteArray(65536)
            fun copyIn(f: File) {
                FileInputStream(f).use { inp ->
                    var n: Int
                    while (inp.read(buf).also { n = it } != -1) {
                        out.write(buf, 0, n)
                    }
                }
            }
            if (initFile != null && initFile.isFile) copyIn(initFile)
            for (seg in segments) {
                val f = File(tmpDir, String.format("seg_%06d.seg", seg.index))
                if (f.isFile) copyIn(f)
            }
        }
    }

    private fun mergeSubtitleSegments(segments: List<SegmentItem>, tmpDir: File, outFile: File) {
        val sb = StringBuilder()
        var wroteHeader = false
        for (seg in segments) {
            val f = File(tmpDir, String.format("seg_%06d.seg", seg.index))
            if (!f.isFile) continue
            val text = f.readText(Charsets.UTF_8).trim()
            if (text.isEmpty()) continue
            val lines = text.lines()
            if (lines.firstOrNull()?.startsWith("WEBVTT", ignoreCase = true) == true) {
                if (!wroteHeader) {
                    sb.appendLine("WEBVTT")
                    sb.appendLine()
                    wroteHeader = true
                }
                val body = lines.drop(1).dropWhile { it.isBlank() || it.startsWith("X-TIMESTAMP-MAP", ignoreCase = true) }
                sb.appendLine(body.joinToString("\n"))
                sb.appendLine()
            } else {
                sb.appendLine(text)
                sb.appendLine()
            }
        }
        outFile.writeText(sb.toString(), Charsets.UTF_8)
    }

    private fun exportToPublicDownloads(src: File, displayName: String): Pair<String, String> {
        val mime = when (src.extension.lowercase()) {
            "mkv" -> "video/x-matroska"
            "m4a" -> "audio/mp4"
            "vtt" -> "text/vtt"
            "srt" -> "application/x-subrip"
            else -> "video/mp4"
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/MediaToolkit")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(src).use { inp -> inp.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                return "Downloads/MediaToolkit/$displayName" to uri.toString()
            }
        }

        @Suppress("DEPRECATION")
        val pubDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "MediaToolkit"
        ).apply { mkdirs() }
        val dest = File(pubDir, displayName)
        src.copyTo(dest, overwrite = true)
        return dest.absolutePath to ""
    }
}
