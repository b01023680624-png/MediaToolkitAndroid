package com.mediatoolkit.android.core

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class DownloadEngine(
    private val context: Context,
    private val fetcher: ManifestFetcher,
    private val nativeTools: NativeTools,
    private val multiNetwork: MultiNetworkManager? = null,
    private val isWifiOnlyMode: () -> Boolean = { false }
) {
    private val aesKeyCache = ConcurrentHashMap<String, ByteArray>()
    private val activeCalls = ConcurrentHashMap<String, MutableSet<Call>>()
    // Serializes FFmpeg auto-compression to 1 active encode at a time while other jobs download in parallel
    private val compressSemaphore = Semaphore(1)

    /**
     * Immediately aborts every in-flight OkHttp socket for [jobId] so Pause & Cancel
     * react in milliseconds instead of waiting for blocking reads or 25s timeouts.
     */
    fun cancelActiveCalls(jobId: String) {
        val calls = activeCalls[jobId] ?: return
        val snapshot = synchronized(calls) { calls.toList() }
        for (c in snapshot) {
            try {
                c.cancel()
            } catch (_: Exception) {
            }
        }
    }

    private fun registerCall(jobId: String, call: Call) {
        val set = activeCalls.getOrPut(jobId) { Collections.synchronizedSet(mutableSetOf()) }
        set.add(call)
    }

    private fun unregisterCall(jobId: String, call: Call) {
        activeCalls[jobId]?.remove(call)
    }

    fun workspaceDir(jobId: String): File = File(context.filesDir, "mtk_jobs/$jobId")

    fun deleteResolvedPlaylist(jobId: String, trackId: String) {
        try {
            File(workspaceDir(jobId), "resolved_$trackId.json").delete()
        } catch (_: Exception) {
        }
    }

    fun saveResolvedPlaylist(
        jobId: String,
        trackId: String,
        resolved: ResolvedMediaPlaylist,
        sourceMediaUrl: String = "",
        isDash: Boolean = false
    ) {
        try {
            val dir = workspaceDir(jobId).apply { mkdirs() }
            val obj = JSONObject()
            obj.put("initUrl", resolved.initUrl)
            obj.put("isSubtitle", resolved.isSubtitle)
            if (sourceMediaUrl.isNotBlank()) obj.put("mediaUrl", sourceMediaUrl)
            obj.put("isDash", isDash)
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

    /**
     * Loads a cached resolved playlist only if it still matches [expectedMediaUrl].
     * Prevents stale expired HLS segment URLs from being replayed after Update Link!
     */
    fun loadResolvedPlaylist(
        jobId: String,
        trackId: String,
        expectedMediaUrl: String = ""
    ): ResolvedMediaPlaylist? {
        val f = File(workspaceDir(jobId), "resolved_$trackId.json")
        if (!f.isFile) return null
        return try {
            val obj = JSONObject(f.readText())
            val cachedUrl = obj.optString("mediaUrl", "")
            val isDash = obj.optBoolean("isDash", false)
            if (!isCachedPlaylistValid(cachedUrl, isDash, expectedMediaUrl)) {
                return null
            }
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
        val jobId = initialJob.jobId
        val leaseKey = "job:$jobId"
        var job = initialJob.copy(
            status = JobStatus.RUNNING,
            speedBytesPerSec = 0L,
            etaSeconds = 0L,
            boostStatusLine = "",
            pausedByNetworkLoss = false,
            detail = "Preparing workspace..."
        )
        onStateUpdate(job)
        multiNetwork?.acquireLease(leaseKey)

        try {
            runJobInternal(job, leaseKey, isStopped, onStateUpdate, onLog)
        } finally {
            multiNetwork?.releaseLease(leaseKey)
            cancelActiveCalls(jobId)
            activeCalls.remove(jobId)
        }
    }

    private suspend fun runJobInternal(
        initialJob: DownloadJobState,
        leaseKey: String,
        isStopped: () -> Boolean,
        onStateUpdate: (DownloadJobState) -> Unit,
        onLog: (String) -> Unit
    ): DownloadJobState {
        val jobId = initialJob.jobId
        var job = initialJob

        // Pre-flight storage safety check (#5)
        val availBytes = checkAvailableStorageBytes()
        if (availBytes < MIN_FREE_STORAGE_BYTES) {
            val msg = "Low storage space (${FormatUtils.formatBytes(availBytes)} free). Free up space and tap Resume."
            onLog("ERROR: $msg")
            return job.copy(status = JobStatus.FAILED, activePhase = "", boostStatusLine = "", detail = msg)
        }

        val wsDir = workspaceDir(jobId)
        val tmpRoot = File(wsDir, "tmp").apply { mkdirs() }
        val tracksDir = File(wsDir, "tracks").apply { mkdirs() }
        val headersMap = CommandParser.parseHeadersMap(job.headers)

        val multipathSession = multiNetwork?.createJobSession(isWifiOnlyMode())
            ?: MultipathJobSession {
                listOf(
                    SegmentRoute(
                        descriptor = RouteDescriptor("default", "Primary", RouteTransport.DEFAULT, true),
                        client = fetcher.activeSegmentClient()
                    )
                )
            }
        var boostBannerLogged = false

        val updatedTracks = job.tracks.toMutableList()
        var completedTracksBytes = updatedTracks.sumOf {
            if (it.hasValidSavedFile()) File(it.savedFile).length() else 0L
        }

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
                    downloadedBytes = completedTracksBytes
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
                val isDashTrack = track.mediaUrl.contains(".mpd", ignoreCase = true) ||
                    (track.preResolved != null && track.mediaUrl.equals(job.sourceUrl, ignoreCase = true) && job.sourceUrl.contains(".mpd", ignoreCase = true))
                val resolved = track.preResolved
                    ?: loadResolvedPlaylist(jobId, track.trackId, expectedMediaUrl = track.mediaUrl)
                    ?: run {
                        onLog("Fetching media playlist for ${track.label}...")
                        val (finalUrl, body) = fetchTextCancellable(jobId, track.mediaUrl, headersMap, isStopped)
                        ManifestParser.parseHlsMediaPlaylist(
                            content = body,
                            baseUrl = finalUrl,
                            isSubtitle = track.kind == TrackKind.SUBTITLE
                        )
                    }

                if (isStopped()) throw CancellationException("Paused")
                if (resolved.segments.isEmpty()) {
                    throw RuntimeException("No segments found for ${track.label}")
                }
                // Persist segment list tagged with track.mediaUrl so DASH/HLS jobs survive app restart
                // while automatically invalidating if Update Link changes track.mediaUrl
                saveResolvedPlaylist(
                    jobId = jobId,
                    trackId = track.trackId,
                    resolved = resolved,
                    sourceMediaUrl = track.mediaUrl,
                    isDash = isDashTrack
                )

                val trackTmpDir = File(tmpRoot, track.trackId).apply { mkdirs() }
                val totalCount = resolved.segments.size + if (resolved.initUrl.isNotBlank()) 1 else 0
                val speedTracker = SpeedTracker(windowMs = 3000L, bucketMs = 250L)

                // Pre-scan already downloaded segments ONCE (prevents double-counting on Resume/Rescue!)
                var preExistingCount = 0
                var preExistingBytes = 0L
                val pendingInitial = mutableListOf<SegmentItem>()

                val initFile = if (resolved.initUrl.isNotBlank()) {
                    val f = File(trackTmpDir, "init.seg")
                    if (!f.isFile || f.length() == 0L) {
                        val b = downloadFileWithRetry(
                            jobId = jobId,
                            url = resolved.initUrl,
                            headers = headersMap,
                            dest = f,
                            retries = job.retryCount,
                            isStopped = isStopped,
                            multipathSession = multipathSession,
                            forcePrimaryInitial = true,
                            onLog = onLog,
                            onChunkBytes = { n -> speedTracker.recordBytes(n) }
                        )
                        preExistingCount++
                        // Note: bytes from init segment already counted inside speedTracker
                        if (b <= 0L && f.isFile) preExistingBytes += f.length()
                    } else {
                        preExistingCount++
                        preExistingBytes += f.length()
                    }
                    f
                } else null

                for (seg in resolved.segments) {
                    if (isStopped()) throw CancellationException("Paused")
                    val segFile = File(trackTmpDir, String.format("seg_%06d.seg", seg.index))
                    if (segFile.isFile && segFile.length() > 0L) {
                        preExistingCount++
                        preExistingBytes += segFile.length()
                    } else {
                        pendingInitial += seg
                    }
                }

                val doneCounter = AtomicInteger(preExistingCount)
                val completedSegBytesOnDisk = AtomicLong(preExistingBytes)
                val expiredLinkDetected = AtomicBoolean(false)
                val expiredLinkReason = AtomicReference("")

                // Emit immediate resume state if segments were already cached on disk
                if (preExistingCount > 0) {
                    val initPct = (preExistingCount.toFloat() / totalCount.toFloat()) * 100f
                    updatedTracks[tIdx] = updatedTracks[tIdx].copy(progress = initPct)
                    job = job.copy(
                        tracks = updatedTracks.toList(),
                        progress = computeOverallProgress(updatedTracks, job.autoMux, false),
                        downloadedBytes = completedTracksBytes + preExistingBytes + speedTracker.totalBytes(),
                        detail = "${track.label}: $preExistingCount/$totalCount (${initPct.toInt()}%)"
                    )
                    onStateUpdate(job)
                }

                // Fixed worker pool + dedicated 500ms live speed/ETA UI ticker (no coroutine explosion!)
                suspend fun runSegmentPass(targets: List<SegmentItem>, retriesPerSeg: Int): List<SegmentItem> {
                    if (targets.isEmpty()) return emptyList()
                    val cursor = AtomicInteger(0)
                    val failedList = Collections.synchronizedList(mutableListOf<SegmentItem>())
                    val consecutiveExpired = AtomicInteger(0)
                    val workerCount = job.threadCount.coerceIn(1, 24).coerceAtMost(targets.size)

                    if (!boostBannerLogged) {
                        val activeRoutes = multiNetwork?.resolveActiveRoutes(isWifiOnlyMode()).orEmpty()
                        if (activeRoutes.size >= 2) {
                            boostBannerLogged = true
                            onLog("Multi-Network Boost active: bonding ${activeRoutes.joinToString(" + ") { it.descriptor.label }}")
                        }
                    }

                    fun emitLiveProgress() {
                        if (isStopped()) return
                        val done = doneCounter.get().coerceIn(0, totalCount)
                        val pct = (done.toFloat() / totalCount.toFloat()) * 100f
                        val liveSpeed = speedTracker.bytesPerSecond()
                        val liveTotalBytes = completedTracksBytes + preExistingBytes + speedTracker.totalBytes()
                        val remainingSegs = (totalCount - done).coerceAtLeast(0)
                        val avgSegBytes = if (done > 0) {
                            completedSegBytesOnDisk.get().toDouble() / done.toDouble()
                        } else 0.0
                        val eta = if (liveSpeed > 1024L && remainingSegs > 0 && avgSegBytes > 0.0) {
                            ((remainingSegs * avgSegBytes) / liveSpeed.toDouble()).toLong()
                        } else 0L

                        updatedTracks[tIdx] = updatedTracks[tIdx].copy(progress = pct)
                        job = job.copy(
                            tracks = updatedTracks.toList(),
                            progress = computeOverallProgress(updatedTracks, job.autoMux, false),
                            speedBytesPerSec = liveSpeed,
                            downloadedBytes = liveTotalBytes,
                            etaSeconds = eta,
                            boostStatusLine = multipathSession.formatLiveBoostLine(),
                            detail = "${track.label}: $done/$totalCount (${pct.toInt()}%)"
                        )
                        onStateUpdate(job)
                    }

                    coroutineScope {
                        // Single lightweight 500ms UI ticker: shows true live speed & drops to 0 B/s on stall
                        val ticker = launch(Dispatchers.IO) {
                            while (isActive && !isStopped() && !expiredLinkDetected.get()) {
                                delay(500L)
                                emitLiveProgress()
                            }
                        }

                        try {
                            val workers = List(workerCount) {
                                launch(Dispatchers.IO) {
                                    while (isActive && !isStopped() && !expiredLinkDetected.get()) {
                                        val i = cursor.getAndIncrement()
                                        if (i >= targets.size) break
                                        val seg = targets[i]
                                        val segFile = File(trackTmpDir, String.format("seg_%06d.seg", seg.index))
                                        if (segFile.isFile && segFile.length() > 0L) {
                                            continue
                                        }
                                        try {
                                            val byteCount = if (seg.keyMethod == "AES-128" && seg.keyUri.isNotBlank()) {
                                                val keyBytes = fetchAesKey(jobId, seg.keyUri, headersMap, isStopped, multipathSession, onLog)
                                                val encrypted = downloadBytesWithRetry(
                                                    jobId = jobId,
                                                    url = seg.url,
                                                    headers = headersMap,
                                                    retries = retriesPerSeg,
                                                    isStopped = isStopped,
                                                    multipathSession = multipathSession,
                                                    forcePrimaryInitial = false,
                                                    totalWorkers = workerCount,
                                                    remainingSegmentsProvider = { (targets.size - cursor.get()).coerceAtLeast(0) },
                                                    onLog = onLog,
                                                    onChunkBytes = { n -> speedTracker.recordBytes(n) }
                                                )
                                                val plain = decryptAes128(encrypted, keyBytes, seg.keyIvHex)
                                                writeAtomically(segFile, plain)
                                                plain.size.toLong()
                                            } else {
                                                downloadFileWithRetry(
                                                    jobId = jobId,
                                                    url = seg.url,
                                                    headers = headersMap,
                                                    dest = segFile,
                                                    retries = retriesPerSeg,
                                                    isStopped = isStopped,
                                                    multipathSession = multipathSession,
                                                    forcePrimaryInitial = false,
                                                    totalWorkers = workerCount,
                                                    remainingSegmentsProvider = { (targets.size - cursor.get()).coerceAtLeast(0) },
                                                    onLog = onLog,
                                                    onChunkBytes = { n -> speedTracker.recordBytes(n) }
                                                )
                                            }
                                            consecutiveExpired.set(0)
                                            completedSegBytesOnDisk.addAndGet(byteCount)
                                            doneCounter.incrementAndGet()
                                        } catch (ce: CancellationException) {
                                            throw ce
                                        } catch (e: Exception) {
                                            if (isStopped()) throw CancellationException("Paused")
                                            failedList.add(seg)
                                            val msg = e.message.orEmpty()
                                            val isExpiredHttp = e is IllegalStateException &&
                                                (msg.contains("HTTP 410") || msg.contains("HTTP 403") || msg.contains("HTTP 401"))
                                            if (isExpiredHttp) {
                                                val hitCount = consecutiveExpired.incrementAndGet()
                                                if (hitCount <= 6) {
                                                    onLog("WARN: Segment ${seg.index} failed: $msg")
                                                }
                                                if (hitCount >= 6 && expiredLinkDetected.compareAndSet(false, true)) {
                                                    expiredLinkReason.set(msg)
                                                    onLog("WARN: Stream token expired ($msg) — stopping immediately so you can tap Update Link (all ${doneCounter.get()} saved segments are safe).")
                                                }
                                            } else {
                                                consecutiveExpired.set(0)
                                                onLog("WARN: Segment ${seg.index} failed: $msg")
                                            }
                                        }
                                    }
                                }
                            }
                            workers.joinAll()
                        } finally {
                            ticker.cancel()
                        }
                    }

                    if (!isStopped()) {
                        emitLiveProgress()
                    }
                    return failedList.toList()
                }

                // Main pass + up to 2 automatic missing-segment rescue passes (#5)!
                var missingSegs = runSegmentPass(pendingInitial, job.retryCount)
                var rescuePass = 1
                while (missingSegs.isNotEmpty() && !expiredLinkDetected.get() && rescuePass <= 2 && !isStopped()) {
                    onLog("Auto-retry pass $rescuePass/2 for ${missingSegs.size} missing segment(s)...")
                    job = job.copy(
                        speedBytesPerSec = 0L,
                        boostStatusLine = "",
                        detail = "${track.label}: Retrying ${missingSegs.size} missing segment(s) (pass $rescuePass/2)..."
                    )
                    onStateUpdate(job)
                    delay(1500L * rescuePass)
                    missingSegs = runSegmentPass(missingSegs, (job.retryCount + 1).coerceAtMost(6))
                    rescuePass++
                }

                if (isStopped()) throw CancellationException("Paused")

                if (expiredLinkDetected.get()) {
                    // Discard cached HLS segment list so the next Update Link / Resume always fetches fresh URLs
                    if (!isDashTrack) {
                        deleteResolvedPlaylist(jobId, track.trackId)
                    }
                    val reason = expiredLinkReason.get().ifBlank { "HTTP 410/403" }
                    throw RuntimeException(
                        "Link expired ($reason) at ${doneCounter.get()}/$totalCount segments — tap Update Link with a fresh command to finish the remaining ${totalCount - doneCounter.get()} segment(s)."
                    )
                }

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
                    boostStatusLine = "",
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
                        boostStatusLine = "",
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
                val finalSize = finalTrackFile.length()
                completedTracksBytes += finalSize

                updatedTracks[tIdx] = updatedTracks[tIdx].copy(
                    status = TrackStatus.COMPLETED,
                    progress = 100f,
                    savedFile = finalTrackFile.absolutePath,
                    error = ""
                )
                job = job.copy(
                    tracks = updatedTracks.toList(),
                    progress = computeOverallProgress(updatedTracks, job.autoMux, false),
                    speedBytesPerSec = 0L,
                    etaSeconds = 0L,
                    boostStatusLine = "",
                    downloadedBytes = completedTracksBytes,
                    detail = "Saved ${track.label} ✓"
                )
                onStateUpdate(job)
                onLog("Saved ${track.label} ✓ (${FormatUtils.formatBytes(finalSize)})")

            } catch (ce: CancellationException) {
                updatedTracks[tIdx] = updatedTracks[tIdx].copy(status = TrackStatus.PENDING)
                throw ce
            } catch (e: Exception) {
                if (isStopped()) {
                    updatedTracks[tIdx] = updatedTracks[tIdx].copy(status = TrackStatus.PENDING)
                    throw CancellationException("Paused")
                }
                updatedTracks[tIdx] = updatedTracks[tIdx].copy(
                    status = TrackStatus.FAILED,
                    error = e.message ?: "Track failed"
                )
                val savedCount = updatedTracks.count { it.hasValidSavedFile() }
                val failDetail = "Failed on ${track.label}: ${e.message} ($savedCount track(s) safely saved — tap Resume or Update Link)"
                onLog("ERROR: $failDetail")
                return job.copy(
                    tracks = updatedTracks.toList(),
                    status = JobStatus.FAILED,
                    activePhase = "",
                    speedBytesPerSec = 0L,
                    etaSeconds = 0L,
                    boostStatusLine = "",
                    detail = failDetail
                )
            }
        }

        // Network phase is finished — release boost radio lease before offline FFmpeg muxing/compressing!
        multiNetwork?.releaseLease(leaseKey)

        // Step 4: Final Lossless Muxing with bundled ARM64 FFmpeg + Export to Downloads/MediaToolkit/
        val completedTracks = updatedTracks.filter { it.hasValidSavedFile() }
        if (completedTracks.isEmpty()) {
            return job.copy(status = JobStatus.FAILED, activePhase = "", boostStatusLine = "", detail = "No tracks completed.")
        }

        val requiredMuxBytes = completedTracks.sumOf { File(it.savedFile).length() } + 32L * 1024L * 1024L
        val freeNow = checkAvailableStorageBytes()
        if (freeNow < requiredMuxBytes) {
            val msg = "Not enough free storage to mux (${FormatUtils.formatBytes(freeNow)} free, need ~${FormatUtils.formatBytes(requiredMuxBytes)}). Free space and tap Resume — all tracks are safely saved!"
            onLog("ERROR: $msg")
            return job.copy(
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
            if (isStopped()) throw CancellationException("Paused")
            if (!ok) {
                return job.copy(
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
            return job.copy(
                tracks = updatedTracks.toList(),
                status = JobStatus.FAILED,
                activePhase = "",
                detail = "Output file was empty (0 KB) — keeping saved tracks for Resume."
            )
        }

        var exportSource: File = stagedFinal
        val isVideoCandidate = stagedFinal.extension.lowercase() in setOf("mp4", "mkv", "ts", "mov", "webm")
        if (job.autoCompress && isVideoCandidate) {
            val compressCfg = SmartCompressConfig.fromJson(job.compressConfigJson, job.compressPresetId)
            val compExt = compressCfg.effectiveContainer()
            val compOut = File(wsDir, "${safeName}_compressed.$compExt")
            val origBytes = stagedFinal.length()

            // Immediately enter "compressing" phase so DownloadRepository frees the network slot
            // and starts downloading the next queued job right away!
            val waitingForPrev = compressSemaphore.availablePermits == 0
            job = job.copy(
                activePhase = "compressing",
                speedBytesPerSec = 0L,
                etaSeconds = 0L,
                detail = if (waitingForPrev) {
                    "Download done ✓ — waiting for previous compression to finish..."
                } else {
                    "Compressing (${compressCfg.summary()})..."
                }
            )
            onStateUpdate(job)
            if (waitingForPrev) {
                onLog("Download finished — queued for Auto-Compress while previous encode completes...")
            }

            val compOk = compressSemaphore.withPermit {
                if (isStopped()) throw CancellationException("Paused")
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
                toolsRunner.runSmartCompressOnLocalFile(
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
            }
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
            return job.copy(
                tracks = updatedTracks.toList(),
                status = JobStatus.FAILED,
                activePhase = "",
                detail = "Export verification failed (0 KB written) — keeping saved tracks for Resume."
            )
        }
        onLog("Exported & verified final file -> $exportedPath (${FormatUtils.formatBytes(exportedBytes)}) ✓")

        // Clean up temporary workspace ONLY after verified non-zero export!
        wsDir.deleteRecursively()

        return job.copy(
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

    private suspend fun fetchTextCancellable(
        jobId: String,
        url: String,
        headers: Map<String, String>,
        isStopped: () -> Boolean
    ): Pair<String, String> {
        if (isStopped()) throw CancellationException("Paused")
        val reqBuilder = Request.Builder().url(url)
        if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            reqBuilder.header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/128.0.0.0 Mobile Safari/537.36")
        }
        for ((k, v) in headers) reqBuilder.header(k, v)
        val call = fetcher.client.newCall(reqBuilder.build())
        registerCall(jobId, call)
        try {
            call.execute().use { resp ->
                if (isStopped()) throw CancellationException("Paused")
                if (!resp.isSuccessful) {
                    throw RuntimeException("HTTP ${resp.code} fetching manifest: ${resp.message}")
                }
                val finalUrl = resp.request.url.toString()
                val body = resp.body?.string() ?: throw RuntimeException("Empty manifest response.")
                return finalUrl to body
            }
        } catch (e: Exception) {
            if (isStopped() || call.isCanceled()) throw CancellationException("Paused")
            throw e
        } finally {
            unregisterCall(jobId, call)
        }
    }

    private class RetryOnPrimaryRouteException : RuntimeException()

    private suspend fun fetchAesKey(
        jobId: String,
        uri: String,
        headers: Map<String, String>,
        isStopped: () -> Boolean,
        multipathSession: MultipathJobSession? = null,
        onLog: (String) -> Unit = {}
    ): ByteArray {
        aesKeyCache[uri]?.let { return it }
        val bytes = downloadBytesWithRetry(
            jobId = jobId,
            url = uri,
            headers = headers,
            retries = 3,
            isStopped = isStopped,
            multipathSession = multipathSession,
            forcePrimaryInitial = true,
            onLog = onLog,
            onChunkBytes = {}
        )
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

    private fun buildSegmentRequest(url: String, headers: Map<String, String>): Request {
        val reqBuilder = Request.Builder().url(url)
        if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            reqBuilder.header(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
            )
        }
        if (headers.keys.none { it.equals("Accept-Encoding", ignoreCase = true) }) {
            reqBuilder.header("Accept-Encoding", "identity")
        }
        if (headers.keys.none { it.equals("Connection", ignoreCase = true) }) {
            reqBuilder.header("Connection", "keep-alive")
        }
        for ((k, v) in headers) reqBuilder.header(k, v)
        return reqBuilder.build()
    }

    private suspend fun downloadBytesWithRetry(
        jobId: String,
        url: String,
        headers: Map<String, String>,
        retries: Int,
        isStopped: () -> Boolean,
        multipathSession: MultipathJobSession? = null,
        forcePrimaryInitial: Boolean = false,
        totalWorkers: Int = 1,
        remainingSegmentsProvider: () -> Int = { Int.MAX_VALUE },
        onLog: (String) -> Unit = {},
        onChunkBytes: (Long) -> Unit
    ): ByteArray {
        var lastErr: Exception? = null
        val maxRetries = retries.coerceIn(0, 10)
        var forcePrimary = forcePrimaryInitial
        var secondaryFailoverUsed = false
        var attempt = 0
        while (attempt <= maxRetries) {
            if (isStopped()) throw CancellationException("Paused")
            val lease = if (multipathSession == null) {
                null
            } else if (forcePrimary) {
                multipathSession.acquirePrimaryOnly()
            } else {
                multipathSession.acquireRoute(
                    totalWorkers = totalWorkers,
                    remainingQueueSegments = remainingSegmentsProvider()
                )
            }
            val client = lease?.route?.client ?: fetcher.activeSegmentClient()
            val routeId = lease?.route?.descriptor?.id ?: "default"
            val req = buildSegmentRequest(url, headers)
            val call = client.newCall(req)
            registerCall(jobId, call)
            try {
                val result = call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val code = resp.code
                        if (code == 401 || code == 403 || code == 404 || code == 410) {
                            if (multipathSession != null &&
                                !forcePrimary &&
                                !secondaryFailoverUsed &&
                                (code == 401 || code == 403 || code == 410) &&
                                multipathSession.onAuthHttpError(routeId, code, onLog)
                            ) {
                                throw RetryOnPrimaryRouteException()
                            }
                            throw IllegalStateException("HTTP $code (link may have expired)")
                        }
                        throw RuntimeException("HTTP $code")
                    }
                    val body = resp.body ?: throw RuntimeException("Empty body")
                    val baos = ByteArrayOutputStream(65536)
                    val buf = ByteArray(65536)
                    body.byteStream().use { inp ->
                        while (true) {
                            if (isStopped()) {
                                call.cancel()
                                throw CancellationException("Paused")
                            }
                            val n = inp.read(buf)
                            if (n == -1) break
                            if (n > 0) {
                                val nb = n.toLong()
                                baos.write(buf, 0, n)
                                onChunkBytes(nb)
                                multipathSession?.onChunkBytes(routeId, nb)
                            }
                        }
                    }
                    baos.toByteArray()
                }
                multipathSession?.onSegmentSuccess(routeId)
                return result
            } catch (_: RetryOnPrimaryRouteException) {
                secondaryFailoverUsed = true
                forcePrimary = true
                continue
            } catch (ce: CancellationException) {
                throw ce
            } catch (fatal: IllegalStateException) {
                throw fatal
            } catch (e: Exception) {
                if (isStopped() || call.isCanceled()) throw CancellationException("Paused")
                lastErr = e
                val shouldFailover = multipathSession != null &&
                    !forcePrimary &&
                    !secondaryFailoverUsed &&
                    multipathSession.onIoError(routeId, e.message ?: e.javaClass.simpleName, onLog)
                if (shouldFailover) {
                    secondaryFailoverUsed = true
                    forcePrimary = true
                    continue
                }
                if (attempt < maxRetries) {
                    val isRateLimited = e.message?.contains("429") == true || e.message?.contains("503") == true
                    val baseMs = if (isRateLimited) 1200L else 350L
                    val expMs = (baseMs * (1L shl attempt.coerceAtMost(4))).coerceAtMost(5000L)
                    val jitter = (System.nanoTime() and 0xFFL)
                    delay(expMs + jitter)
                }
                attempt++
            } finally {
                unregisterCall(jobId, call)
                lease?.release()
            }
        }
        throw lastErr ?: RuntimeException("Download failed")
    }

    /**
     * Streams a segment directly to disk in 64 KB chunks (low RAM, instant mid-segment cancel,
     * and real-time chunk-level speed metering) before atomically renaming `.part` -> final file.
     */
    private suspend fun downloadFileWithRetry(
        jobId: String,
        url: String,
        headers: Map<String, String>,
        dest: File,
        retries: Int,
        isStopped: () -> Boolean,
        multipathSession: MultipathJobSession? = null,
        forcePrimaryInitial: Boolean = false,
        totalWorkers: Int = 1,
        remainingSegmentsProvider: () -> Int = { Int.MAX_VALUE },
        onLog: (String) -> Unit = {},
        onChunkBytes: (Long) -> Unit
    ): Long {
        var lastErr: Exception? = null
        val maxRetries = retries.coerceIn(0, 10)
        val part = File(dest.parentFile, "${dest.name}.part")
        var forcePrimary = forcePrimaryInitial
        var secondaryFailoverUsed = false
        var attempt = 0
        while (attempt <= maxRetries) {
            if (isStopped()) throw CancellationException("Paused")
            val lease = if (multipathSession == null) {
                null
            } else if (forcePrimary) {
                multipathSession.acquirePrimaryOnly()
            } else {
                multipathSession.acquireRoute(
                    totalWorkers = totalWorkers,
                    remainingQueueSegments = remainingSegmentsProvider()
                )
            }
            val client = lease?.route?.client ?: fetcher.activeSegmentClient()
            val routeId = lease?.route?.descriptor?.id ?: "default"
            val req = buildSegmentRequest(url, headers)
            val call = client.newCall(req)
            registerCall(jobId, call)
            try {
                val writtenBytes = call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val code = resp.code
                        if (code == 401 || code == 403 || code == 404 || code == 410) {
                            if (multipathSession != null &&
                                !forcePrimary &&
                                !secondaryFailoverUsed &&
                                (code == 401 || code == 403 || code == 410) &&
                                multipathSession.onAuthHttpError(routeId, code, onLog)
                            ) {
                                throw RetryOnPrimaryRouteException()
                            }
                            throw IllegalStateException("HTTP $code (link may have expired)")
                        }
                        throw RuntimeException("HTTP $code")
                    }
                    val body = resp.body ?: throw RuntimeException("Empty body")
                    var written = 0L
                    val buf = ByteArray(65536)
                    BufferedOutputStream(FileOutputStream(part), 131072).use { out ->
                        body.byteStream().use { inp ->
                            while (true) {
                                if (isStopped()) {
                                    call.cancel()
                                    throw CancellationException("Paused")
                                }
                                val n = inp.read(buf)
                                if (n == -1) break
                                if (n > 0) {
                                    val nb = n.toLong()
                                    out.write(buf, 0, n)
                                    written += nb
                                    onChunkBytes(nb)
                                    multipathSession?.onChunkBytes(routeId, nb)
                                }
                            }
                        }
                    }
                    if (written <= 0L) {
                        part.delete()
                        throw RuntimeException("Empty segment body")
                    }
                    if (!part.renameTo(dest)) {
                        part.copyTo(dest, overwrite = true)
                        part.delete()
                    }
                    written
                }
                multipathSession?.onSegmentSuccess(routeId)
                return writtenBytes
            } catch (_: RetryOnPrimaryRouteException) {
                part.delete()
                secondaryFailoverUsed = true
                forcePrimary = true
                continue
            } catch (ce: CancellationException) {
                part.delete()
                throw ce
            } catch (fatal: IllegalStateException) {
                part.delete()
                throw fatal
            } catch (e: Exception) {
                part.delete()
                if (isStopped() || call.isCanceled()) throw CancellationException("Paused")
                lastErr = e
                val shouldFailover = multipathSession != null &&
                    !forcePrimary &&
                    !secondaryFailoverUsed &&
                    multipathSession.onIoError(routeId, e.message ?: e.javaClass.simpleName, onLog)
                if (shouldFailover) {
                    secondaryFailoverUsed = true
                    forcePrimary = true
                    continue
                }
                if (attempt < maxRetries) {
                    val isRateLimited = e.message?.contains("429") == true || e.message?.contains("503") == true
                    val baseMs = if (isRateLimited) 1200L else 350L
                    val expMs = (baseMs * (1L shl attempt.coerceAtMost(4))).coerceAtMost(5000L)
                    val jitter = (System.nanoTime() and 0xFFL)
                    delay(expMs + jitter)
                }
                attempt++
            } finally {
                unregisterCall(jobId, call)
                lease?.release()
            }
        }
        throw lastErr ?: RuntimeException("Download failed")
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

        fun isCachedPlaylistValid(cachedUrl: String, isDash: Boolean, expectedMediaUrl: String): Boolean {
            if (expectedMediaUrl.isBlank()) return true
            if (cachedUrl.isNotBlank() && cachedUrl != expectedMediaUrl) return false
            // Legacy cache file (pre-v1.4.4 without mediaUrl): discard for HLS so fresh mediaUrl is always fetched
            if (cachedUrl.isBlank() && !isDash && !expectedMediaUrl.contains(".mpd", ignoreCase = true)) {
                return false
            }
            return true
        }

        /**
         * Realistic progress weighting so a 4.5 GB Video track represents ~80% of the bar
         * instead of being weighted equally with a 30 KB subtitle track.
         */
        fun computeOverallProgress(tracks: List<TrackTask>, autoMux: Boolean, muxDone: Boolean): Float {
            if (tracks.isEmpty()) return 0f
            var totalWeight = 0f
            var doneWeight = 0f
            for (t in tracks) {
                val w = when (t.kind) {
                    TrackKind.VIDEO -> 80f
                    TrackKind.AUDIO -> 10f
                    TrackKind.SUBTITLE -> 3f
                }
                totalWeight += w
                val frac = if (t.status == TrackStatus.COMPLETED) 1f else (t.progress.coerceIn(0f, 100f) / 100f)
                doneWeight += w * frac
            }
            if (autoMux && tracks.size > 1) {
                totalWeight += 7f
                if (muxDone) doneWeight += 7f
            }
            if (totalWeight <= 0f) return 0f
            return ((doneWeight / totalWeight) * 100f).coerceIn(0f, 100f)
        }
    }
}
