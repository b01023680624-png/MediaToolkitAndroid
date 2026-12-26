package com.mediatoolkit.android.core

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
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
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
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

    fun saveResolvedPlaylist(jobId: String, trackId: String, resolved: ResolvedMediaPlaylist) {
        try {
            val dir = workspaceDir(jobId).apply { mkdirs() }
            val obj = JSONObject()
            obj.put("initUrl", resolved.initUrl)
            obj.put("isSubtitle", resolved.isSubtitle)
            val arr = JSONArray()
            for (s in resolved.segments) {
                val so = JSONObject()
                so.put("index", s.index)
                so.put("url", s.url)
                if (s.keyMethod.isNotBlank()) so.put("keyMethod", s.keyMethod)
                if (s.keyUri.isNotBlank()) so.put("keyUri", s.keyUri)
                if (s.keyIvHex.isNotBlank()) so.put("keyIvHex", s.keyIvHex)
                arr.put(so)
            }
            obj.put("segments", arr)
            File(dir, "resolved_$trackId.json").writeText(obj.toString())
        } catch (_: Exception) {
        }
    }

    fun loadResolvedPlaylist(jobId: String, trackId: String): ResolvedMediaPlaylist? {
        val f = File(workspaceDir(jobId), "resolved_$trackId.json")
        if (!f.isFile) return null
        return try {
            val obj = JSONObject(f.readText())
            val arr = obj.optJSONArray("segments") ?: return null
            val segs = mutableListOf<SegmentItem>()
            for (i in 0 until arr.length()) {
                val so = arr.getJSONObject(i)
                segs += SegmentItem(
                    index = so.getInt("index"),
                    url = so.getString("url"),
                    keyMethod = so.optString("keyMethod", ""),
                    keyUri = so.optString("keyUri", ""),
                    keyIvHex = so.optString("keyIvHex", "")
                )
            }
            ResolvedMediaPlaylist(
                initUrl = obj.optString("initUrl", ""),
                segments = segs,
                isSubtitle = obj.optBoolean("isSubtitle", false)
            )
        } catch (_: Exception) {
            null
        }
    }

    fun checkAvailableStorageBytes(): Long {
        return try {
            val stat = StatFs(context.filesDir.absolutePath)
            stat.availableBytes
        } catch (_: Exception) {
            Long.MAX_VALUE
        }
    }

    suspend fun runJob(
        initialJob: DownloadJobState,
        isStopped: () -> Boolean,
        onStateUpdate: (DownloadJobState) -> Unit,
        onLog: (String) -> Unit
    ): DownloadJobState = withContext(Dispatchers.IO) {
        var job = initialJob.copy(
            status = JobStatus.RUNNING,
            speedBytesPerSec = 0L,
            etaSeconds = 0L,
            pausedByNetworkLoss = false,
            detail = "Preparing workspace..."
        )
        onStateUpdate(job)

        // Pre-flight storage safety check (#5)
        val availBytes = checkAvailableStorageBytes()
        if (availBytes < MIN_FREE_STORAGE_BYTES) {
            val msg = "Low storage space (${FormatUtils.formatBytes(availBytes)} free). Free up space and tap Resume."
            onLog("ERROR: $msg")
            return@withContext job.copy(status = JobStatus.FAILED, activePhase = "", detail = msg)
        }

        val wsDir = workspaceDir(job.jobId)
        val tmpRoot = File(wsDir, "tmp").apply { mkdirs() }
        val tracksDir = File(wsDir, "tracks").apply { mkdirs() }
        val headersMap = CommandParser.parseHeadersMap(job.headers)

        val updatedTracks = job.tracks.toMutableList()
        val totalJobDownloadedBytes = AtomicLong(
            updatedTracks.sumOf { if (it.hasValidSavedFile()) File(it.savedFile).length() else 0L }
        )

        // Step 1: Download, Merge & Decrypt each incomplete track (skipping already-saved tracks!)
        for (tIdx in updatedTracks.indices) {
            if (isStopped()) throw CancellationException("Paused or canceled")

            val track = updatedTracks[tIdx]
            if (track.hasValidSavedFile()) {
                onLog("Skipping already saved track: ${track.label} ✓")
                updatedTracks[tIdx] = track.copy(status = TrackStatus.COMPLETED, progress = 100f)
                job = job.copy(
                    tracks = updatedTracks.toList(),
                    progress = computeOverallProgress(updatedTracks, job.autoMux, false),
                    downloadedBytes = totalJobDownloadedBytes.get()
                )
                onStateUpdate(job)
                continue
            }

            updatedTracks[tIdx] = track.copy(status = TrackStatus.RUNNING, error = "")
            job = job.copy(
                tracks = updatedTracks.toList(),
                activePhase = "downloading",
                speedBytesPerSec = 0L,
                etaSeconds = 0L,
                detail = "Stage [${tIdx + 1}/${updatedTracks.size}]: Resolving ${track.label}..."
            )
            onStateUpdate(job)
            onLog("--- Stage [${tIdx + 1}/${updatedTracks.size}]: ${track.label} ---")

            try {
                val resolved = track.preResolved
                    ?: loadResolvedPlaylist(job.jobId, track.trackId)
                    ?: run {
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
                // Persist segment list so DASH/HLS jobs survive full app restart
                saveResolvedPlaylist(job.jobId, track.trackId, resolved)

                val trackTmpDir = File(tmpRoot, track.trackId).apply { mkdirs() }
                val totalCount = resolved.segments.size + if (resolved.initUrl.isNotBlank()) 1 else 0
                val doneCounter = AtomicInteger(0)
                val sessionDownloadedBytes = AtomicLong(0L)
                val trackBytesOnDisk = AtomicLong(0L)
                val trackStartMs = System.currentTimeMillis()
                val lastUiEmitMs = AtomicLong(0L)

                // Download init segment if present (fMP4)
                val initFile = if (resolved.initUrl.isNotBlank()) {
                    val f = File(trackTmpDir, "init.seg")
                    if (!f.isFile || f.length() == 0L) {
                        val b = downloadFileWithRetry(resolved.initUrl, headersMap, f, job.retryCount, isStopped)
                        sessionDownloadedBytes.addAndGet(b)
                        totalJobDownloadedBytes.addAndGet(b)
                    }
                    trackBytesOnDisk.addAndGet(f.length())
                    doneCounter.incrementAndGet()
                    f
                } else null

                // Helper to run a concurrent pass over a list of segments (skips already-saved!)
                suspend fun runSegmentPass(targets: List<SegmentItem>, retriesPerSeg: Int): List<SegmentItem> {
                    val sem = Semaphore(job.threadCount.coerceIn(1, 16))
                    val failedList = java.util.Collections.synchronizedList(mutableListOf<SegmentItem>())

                    coroutineScope {
                        val tasks = targets.map { seg ->
                            async(Dispatchers.IO) {
                                sem.withPermit {
                                    if (isStopped()) throw CancellationException("Paused")
                                    val segFile = File(trackTmpDir, String.format("seg_%06d.seg", seg.index))
                                    if (!segFile.isFile || segFile.length() == 0L) {
                                        try {
                                            val byteCount = if (seg.keyMethod == "AES-128" && seg.keyUri.isNotBlank()) {
                                                val keyBytes = fetchAesKey(seg.keyUri, headersMap)
                                                val encrypted = downloadBytesWithRetry(seg.url, headersMap, retriesPerSeg, isStopped)
                                                val plain = decryptAes128(encrypted, keyBytes, seg.keyIvHex)
                                                writeAtomically(segFile, plain)
                                                plain.size.toLong()
                                            } else {
                                                downloadFileWithRetry(seg.url, headersMap, segFile, retriesPerSeg, isStopped)
                                            }
                                            sessionDownloadedBytes.addAndGet(byteCount)
                                            totalJobDownloadedBytes.addAndGet(byteCount)
                                            trackBytesOnDisk.addAndGet(byteCount)
                                        } catch (ce: CancellationException) {
                                            throw ce
                                        } catch (e: Exception) {
                                            failedList.add(seg)
                                            onLog("WARN: Segment ${seg.index} failed: ${e.message}")
                                            return@withPermit
                                        }
                                    } else {
                                        val existingLen = segFile.length()
                                        trackBytesOnDisk.addAndGet(existingLen)
                                        totalJobDownloadedBytes.addAndGet(existingLen)
                                    }

                                    val done = doneCounter.incrementAndGet()
                                    val now = System.currentTimeMillis()
                                    val prevEmit = lastUiEmitMs.get()
                                    if (done == totalCount || (now - prevEmit >= 350L && lastUiEmitMs.compareAndSet(prevEmit, now))) {
                                        val pct = (done.toFloat() / totalCount.toFloat()) * 100f
                                        val elapsedSec = ((now - trackStartMs).coerceAtLeast(250L)) / 1000.0
                                        val speed = (sessionDownloadedBytes.get() / elapsedSec).toLong()
                                        val remainingSegs = (totalCount - done).coerceAtLeast(0)
                                        val avgSegBytes = if (done > 0) trackBytesOnDisk.get().toDouble() / done else 0.0
                                        val eta = if (speed > 1024L && remainingSegs > 0 && avgSegBytes > 0.0) {
                                            ((remainingSegs * avgSegBytes) / speed).toLong()
                                        } else 0L

                                        updatedTracks[tIdx] = updatedTracks[tIdx].copy(progress = pct)
                                        job = job.copy(
                                            tracks = updatedTracks.toList(),
                                            progress = computeOverallProgress(updatedTracks, job.autoMux, false),
                                            speedBytesPerSec = speed,
                                            downloadedBytes = totalJobDownloadedBytes.get(),
                                            etaSeconds = eta,
                                            detail = "${track.label}: $done/$totalCount (${pct.toInt()}%)"
                                        )
                                        onStateUpdate(job)
                                    }
                                }
                            }
                        }
                        tasks.awaitAll()
                    }
                    return failedList.toList()
                }

                // Main pass + up to 2 automatic missing-segment rescue passes (#5)!
                var missingSegs = runSegmentPass(resolved.segments, job.retryCount)
                var rescuePass = 1
                while (missingSegs.isNotEmpty() && rescuePass <= 2 && !isStopped()) {
                    onLog("Auto-retry pass $rescuePass/2 for ${missingSegs.size} missing segment(s)...")
                    job = job.copy(
                        detail = "${track.label}: Retrying ${missingSegs.size} missing segment(s) (pass $rescuePass/2)..."
                    )
                    onStateUpdate(job)
                    delay(1500L * rescuePass)
                    missingSegs = runSegmentPass(missingSegs, (job.retryCount + 1).coerceAtMost(6))
                    rescuePass++
                }

                if (isStopped()) throw CancellationException("Paused")

                if (missingSegs.isNotEmpty()) {
                    throw RuntimeException(
                        "${missingSegs.size} of ${resolved.segments.size} segment(s) failed — tap Resume or Update Link to retry only missing segments."
                    )
                }

                // Step 2: Merge segments cleanly into raw track file (Critical Phase!)
                job = job.copy(
                    activePhase = "merging",
                    speedBytesPerSec = 0L,
                    etaSeconds = 0L,
                    detail = "Merging ${track.label}..."
                )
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

                // Step 3: Decrypt with bundled ARM64 mp4decrypt if keys were supplied (Critical Phase!)
                var finalTrackFile = mergedFile
                if (job.keys.isNotEmpty() && track.kind != TrackKind.SUBTITLE) {
                    job = job.copy(
                        activePhase = "decrypting",
                        detail = "Decrypting ${track.label} with mp4decrypt..."
                    )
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
                onLog("Saved ${track.label} ✓ (${FormatUtils.formatBytes(finalTrackFile.length())})")

            } catch (ce: CancellationException) {
                updatedTracks[tIdx] = updatedTracks[tIdx].copy(status = TrackStatus.PENDING)
                throw ce
            } catch (e: Exception) {
                updatedTracks[tIdx] = updatedTracks[tIdx].copy(
                    status = TrackStatus.FAILED,
                    error = e.message ?: "Track failed"
                )
                val savedCount = updatedTracks.count { it.hasValidSavedFile() }
                val failDetail = "Failed on ${track.label}: ${e.message} ($savedCount track(s) safely saved — tap Resume or Update Link)"
                onLog("ERROR: $failDetail")
                return@withContext job.copy(
                    tracks = updatedTracks.toList(),
                    status = JobStatus.FAILED,
                    activePhase = "",
                    speedBytesPerSec = 0L,
                    etaSeconds = 0L,
                    detail = failDetail
                )
            }
        }

        // Step 4: Final Lossless Muxing with bundled ARM64 FFmpeg + Export to Downloads/MediaToolkit/
        val completedTracks = updatedTracks.filter { it.hasValidSavedFile() }
        if (completedTracks.isEmpty()) {
            return@withContext job.copy(status = JobStatus.FAILED, activePhase = "", detail = "No tracks completed.")
        }

        val requiredMuxBytes = completedTracks.sumOf { File(it.savedFile).length() } + 32L * 1024L * 1024L
        val freeNow = checkAvailableStorageBytes()
        if (freeNow < requiredMuxBytes) {
            val msg = "Not enough free storage to mux (${FormatUtils.formatBytes(freeNow)} free, need ~${FormatUtils.formatBytes(requiredMuxBytes)}). Free space and tap Resume — all tracks are safely saved!"
            onLog("ERROR: $msg")
            return@withContext job.copy(
                tracks = updatedTracks.toList(),
                status = JobStatus.FAILED,
                activePhase = "",
                speedBytesPerSec = 0L,
                etaSeconds = 0L,
                detail = msg
            )
        }

        val safeName = CommandParser.sanitizeFilename(job.saveName).ifBlank { "media_${job.jobId}" }
        val fmt = if (job.muxFormat.equals("mkv", true)) "mkv" else "mp4"

        val stagedFinal: File = if (job.autoMux || completedTracks.size > 1) {
            job = job.copy(
                activePhase = "muxing",
                speedBytesPerSec = 0L,
                etaSeconds = 0L,
                detail = "Muxing ${completedTracks.size} track(s) with FFmpeg..."
            )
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

        if (!stagedFinal.isFile || stagedFinal.length() <= 0L) {
            return@withContext job.copy(
                tracks = updatedTracks.toList(),
                status = JobStatus.FAILED,
                activePhase = "",
                detail = "Output file was empty (0 KB) — keeping saved tracks for Resume."
            )
        }

        var exportSource: File = stagedFinal
        val isVideoCandidate = stagedFinal.extension.lowercase() in setOf("mp4", "mkv", "ts", "mov", "webm")
        if (job.autoCompress && isVideoCandidate) {
            val presetEnum = try {
                CompressPresetId.valueOf(job.compressPresetId)
            } catch (_: Exception) {
                CompressPresetId.HEVC_1080_BALANCED
            }
            val compressCfg = SmartCompressConfig.fromPreset(presetEnum)
            val compExt = compressCfg.effectiveContainer()
            val compOut = File(wsDir, "${safeName}_compressed.$compExt")
            val origBytes = stagedFinal.length()

            job = job.copy(
                activePhase = "compressing",
                speedBytesPerSec = 0L,
                etaSeconds = 0L,
                detail = "Compressing (${compressCfg.summary()})..."
            )
            onStateUpdate(job)
            onLog("--- Auto-Compressing ${FormatUtils.formatBytes(origBytes)} with ${compressCfg.summary()} ---")

            val toolsRunner = MediaToolsRunner(context, nativeTools, this@DownloadEngine)
            var lastEmit = 0L
            val compOk = toolsRunner.runSmartCompressOnLocalFile(
                inputFile = stagedFinal,
                outputFile = compOut,
                config = compressCfg,
                onLog = onLog,
                onProgress = { upd ->
                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= 750L) {
                        lastEmit = now
                        job = job.copy(
                            activePhase = "compressing",
                            progress = upd.percent.coerceIn(0f, 99f),
                            etaSeconds = upd.etaSeconds,
                            downloadedBytes = upd.outSizeBytes,
                            detail = "Compressing: ${upd.summaryLine()}"
                        )
                        onStateUpdate(job)
                    }
                },
                isCanceled = isStopped
            )
            if (isStopped()) throw CancellationException("Paused")
            if (compOk && compOut.isFile && compOut.length() > 0L) {
                val savedPct = if (origBytes > 0L) {
                    (((origBytes - compOut.length()).toDouble() / origBytes.toDouble()) * 100.0).toInt()
                } else 0
                onLog(
                    "Auto-Compress done: ${FormatUtils.formatBytes(origBytes)} -> ${FormatUtils.formatBytes(compOut.length())}" +
                        if (savedPct > 0) " ($savedPct% smaller) ✓" else " ✓"
                )
                exportSource = compOut
            } else {
                onLog("WARN: Auto-Compress failed — exporting original lossless muxed file instead so your download is preserved.")
            }
        }

        val outExt = exportSource.extension.ifBlank { fmt }
        val displayFileName = "$safeName.$outExt"
        val (exportedPath, exportedUri, exportedBytes) = exportToPublicDownloads(exportSource, displayFileName)
        if (exportedBytes <= 0L) {
            return@withContext job.copy(
                tracks = updatedTracks.toList(),
                status = JobStatus.FAILED,
                activePhase = "",
                detail = "Export verification failed (0 KB written) — keeping saved tracks for Resume."
            )
        }
        onLog("Exported & verified final file -> $exportedPath (${FormatUtils.formatBytes(exportedBytes)}) ✓")

        // Clean up temporary workspace ONLY after verified non-zero export!
        wsDir.deleteRecursively()

        job.copy(
            tracks = updatedTracks.toList(),
            status = JobStatus.COMPLETED,
            progress = 100f,
            activePhase = "",
            speedBytesPerSec = 0L,
            etaSeconds = 0L,
            downloadedBytes = exportedBytes,
            outputPath = exportedPath,
            outputUri = exportedUri,
            detail = "Completed -> $displayFileName (${FormatUtils.formatBytes(exportedBytes)})"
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
        val maxRetries = retries.coerceIn(0, 10)
        for (attempt in 0..maxRetries) {
            if (isStopped()) throw CancellationException("Paused")
            try {
                val reqBuilder = Request.Builder().url(url)
                for ((k, v) in headers) reqBuilder.header(k, v)
                fetcher.segmentClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val code = resp.code
                        if (code == 401 || code == 403 || code == 404 || code == 410) {
                            throw IllegalStateException("HTTP $code (link may have expired)")
                        }
                        throw RuntimeException("HTTP $code")
                    }
                    return resp.body?.bytes() ?: throw RuntimeException("Empty body")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (fatal: IllegalStateException) {
                throw fatal
            } catch (e: Exception) {
                lastErr = e
                if (attempt < maxRetries) {
                    val isRateLimited = e.message?.contains("429") == true || e.message?.contains("503") == true
                    val baseMs = if (isRateLimited) 1200L else 350L
                    val expMs = (baseMs * (1L shl attempt.coerceAtMost(4))).coerceAtMost(5000L)
                    val jitter = (System.nanoTime() and 0xFFL)
                    delay(expMs + jitter)
                }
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
    ): Long {
        val bytes = downloadBytesWithRetry(url, headers, retries, isStopped)
        writeAtomically(dest, bytes)
        return bytes.size.toLong()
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

    fun exportToPublicDownloads(src: File, displayName: String): Triple<String, String, Long> {
        val mime = when (src.extension.lowercase()) {
            "mkv" -> "video/x-matroska"
            "m4a" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            "aac" -> "audio/aac"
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
                var written = 0L
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(src).use { inp -> written = inp.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                return Triple("Downloads/MediaToolkit/$displayName", uri.toString(), written)
            }
        }

        @Suppress("DEPRECATION")
        val pubDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "MediaToolkit"
        ).apply { mkdirs() }
        val dest = File(pubDir, displayName)
        src.copyTo(dest, overwrite = true)
        return Triple(dest.absolutePath, "", dest.length())
    }

    companion object {
        private const val MIN_FREE_STORAGE_BYTES = 150L * 1024L * 1024L // 150 MB safety floor
    }
}
