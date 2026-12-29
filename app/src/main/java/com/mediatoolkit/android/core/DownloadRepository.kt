package com.mediatoolkit.android.core

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.core.content.ContextCompat
import com.mediatoolkit.android.service.DownloadForegroundService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class DownloadRepository private constructor(private val appContext: Context) {

    private val prefs = appContext.getSharedPreferences("mediatoolkit_prefs", Context.MODE_PRIVATE)

    val fetcher = ManifestFetcher()
    val nativeTools = NativeTools(appContext)
    val multiNetwork = MultiNetworkManager(
        context = appContext,
        fetcher = fetcher,
        initialMode = NetworkBoostMode.fromId(prefs.getString("network_boost_mode", NetworkBoostMode.OFF.id))
    )
    val engine = DownloadEngine(
        context = appContext,
        fetcher = fetcher,
        nativeTools = nativeTools,
        multiNetwork = multiNetwork,
        isWifiOnlyMode = { wifiOnlyMode }
    )
    val toolsRunner = MediaToolsRunner(appContext, nativeTools, engine)
    val history = DownloadHistory(File(appContext.filesDir, "download_history.json"))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateFile = File(appContext.filesDir, "jobs_state.json")

    private val _jobs = MutableStateFlow<List<DownloadJobState>>(emptyList())
    val jobs: StateFlow<List<DownloadJobState>> = _jobs.asStateFlow()

    private val activeCoroutines = ConcurrentHashMap<String, Job>()
    private val compressingJobIds = ConcurrentHashMap.newKeySet<String>()
    private val stopFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val pauseFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val networkPauseFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val jobGenerations = ConcurrentHashMap<String, Long>()
    private val generationSeq = AtomicLong(0L)
    private val lastNotifUpdateMs = AtomicLong(0L)
    private val persistLock = Any()
    private val persistQueued = AtomicBoolean(false)

    @Volatile
    var autoReconnectEnabled: Boolean = prefs.getBoolean("auto_reconnect", true)
        set(value) {
            field = value
            prefs.edit().putBoolean("auto_reconnect", value).apply()
        }

    @Volatile
    var wifiOnlyMode: Boolean = prefs.getBoolean("wifi_only_mode", false)
        set(value) {
            field = value
            prefs.edit().putBoolean("wifi_only_mode", value).apply()
            if (value && networkBoostMode.usesCellular) {
                networkBoostMode = if (networkBoostMode == NetworkBoostMode.ALL_AVAILABLE) {
                    NetworkBoostMode.DUAL_WIFI
                } else {
                    NetworkBoostMode.OFF
                }
            }
            multiNetwork.publishSnapshot(wifiOnlyMode = value)
            if (value && !isOnUnmeteredWifi() && !multiNetwork.hasAnyUsableNetwork(wifiOnlyMode = true)) {
                pauseRunningForNetwork("Wi-Fi Only mode enabled on mobile data — auto-pausing...")
            } else if (!value) {
                resumeNetworkPausedJobs("Wi-Fi Only mode disabled — resuming downloads ✓")
                scheduleNext()
            }
        }

    @Volatile
    var networkBoostMode: NetworkBoostMode =
        NetworkBoostMode.fromId(prefs.getString("network_boost_mode", NetworkBoostMode.OFF.id))
        set(value) {
            field = value
            prefs.edit().putString("network_boost_mode", value.id).apply()
            multiNetwork.mode = value
            multiNetwork.publishSnapshot(wifiOnlyMode = wifiOnlyMode)
        }

    @Volatile
    var maxConcurrentJobs: Int = prefs.getInt("max_concurrent_jobs", 1).coerceIn(1, 3)
        set(value) {
            val clamped = value.coerceIn(1, 3)
            field = clamped
            prefs.edit().putInt("max_concurrent_jobs", clamped).apply()
            scheduleNext()
        }

    @Volatile
    var autoCompressDefault: Boolean = prefs.getBoolean("auto_compress_default", false)
        set(value) {
            field = value
            prefs.edit().putBoolean("auto_compress_default", value).apply()
        }

    @Volatile
    var multiTcpHttp1: Boolean = prefs.getBoolean("multi_tcp_http1", true)
        set(value) {
            field = value
            fetcher.forceMultiTcpHttp1 = value
            prefs.edit().putBoolean("multi_tcp_http1", value).apply()
            multiNetwork.publishSnapshot(wifiOnlyMode = wifiOnlyMode)
        }

    @Volatile
    var dnsMode: DnsMode = DnsMode.fromId(prefs.getString("dns_mode", DnsMode.SYSTEM_IPV4_FIRST.id))
        set(value) {
            field = value
            fetcher.smartDns.mode = value
            multiNetwork.onDnsModeChanged(value)
            prefs.edit().putString("dns_mode", value.id).apply()
        }

    @Volatile
    var defaultCompressPresetId: String =
        prefs.getString("default_compress_preset", CompressPresetId.HW_HEVC_HQ.name)
            ?: CompressPresetId.HW_HEVC_HQ.name
        set(value) {
            field = value
            prefs.edit().putString("default_compress_preset", value).apply()
        }

    @Volatile
    var defaultCompressConfigJson: String =
        prefs.getString("default_compress_config_json", "").orEmpty()
        set(value) {
            field = value
            prefs.edit().putString("default_compress_config_json", value).apply()
        }

    fun getDefaultCompressConfig(): SmartCompressConfig =
        SmartCompressConfig.fromJson(defaultCompressConfigJson, defaultCompressPresetId)

    fun saveDefaultCompressConfig(cfg: SmartCompressConfig) {
        defaultCompressPresetId = cfg.presetId.name
        defaultCompressConfigJson = cfg.toJson()
    }

    @Volatile
    private var toolEncodeRunning: Boolean = false
    @Volatile
    private var activeToolCancelCallback: (() -> Unit)? = null

    fun beginToolEncodeForeground(title: String, detail: String, onCancel: () -> Unit) {
        toolEncodeRunning = true
        activeToolCancelCallback = onCancel
        if (activeCoroutines.isEmpty()) {
            try {
                val intent = Intent(appContext, DownloadForegroundService::class.java).apply {
                    putExtra("title", title)
                    putExtra("detail", detail)
                    putExtra("progress", 0)
                    putExtra("paused", false)
                    putExtra("is_encode", true)
                }
                ContextCompat.startForegroundService(appContext, intent)
            } catch (_: Exception) {
            }
        }
    }

    fun updateToolEncodeForeground(title: String, detail: String, progress: Int) {
        if (activeCoroutines.isEmpty() && toolEncodeRunning) {
            DownloadForegroundService.updateNotification(
                context = appContext,
                title = title,
                detail = detail,
                progress = progress,
                isPaused = false,
                isEncode = true
            )
        }
    }

    fun endToolEncodeForeground(result: ToolRunResult, title: String) {
        toolEncodeRunning = false
        activeToolCancelCallback = null
        if (result.success && result.outputPath.isNotBlank()) {
            DownloadForegroundService.showCompletedNotification(
                context = appContext,
                title = title,
                detail = result.message,
                outputPath = result.outputPath,
                outputUri = result.outputUri
            )
        }
        if (activeCoroutines.isEmpty()) {
            DownloadForegroundService.stopService(appContext)
        }
    }

    fun cancelActiveToolEncode() {
        activeToolCancelCallback?.invoke()
    }

    init {
        fetcher.forceMultiTcpHttp1 = multiTcpHttp1
        fetcher.smartDns.mode = dnsMode
        loadPersistedJobs()
        for (j in _jobs.value) {
            history.recordJob(j)
        }
        registerNetworkCallback()
    }

    fun isOnUnmeteredWifi(): Boolean {
        return try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        } catch (_: Exception) {
            true
        }
    }

    private fun pauseRunningForNetwork(reasonLog: String) {
        val running = _jobs.value.filter { it.status == JobStatus.RUNNING && !it.isCriticalPhase }
        for (job in running) {
            networkPauseFlags[job.jobId]?.set(true)
            pauseFlags[job.jobId]?.set(true)
            stopFlags[job.jobId]?.set(true)
            activeCoroutines[job.jobId]?.cancel()
            scope.launch(Dispatchers.IO) { engine.cancelActiveCalls(job.jobId) }
            updateJob(job.jobId) { existing ->
                existing.copy(
                    status = JobStatus.PAUSED,
                    activePhase = "",
                    speedBytesPerSec = 0L,
                    etaSeconds = 0L,
                    boostStatusLine = "",
                    pausedByNetworkLoss = true,
                    detail = if (wifiOnlyMode) "Paused (waiting for Wi-Fi — will auto-resume)"
                    else "Paused (no internet — will auto-resume when back online)"
                )
            }
            appendLog(job.jobId, reasonLog)
        }
        if (running.isNotEmpty()) savePersistedJobsAsync()
    }

    private fun resumeNetworkPausedJobs(reasonLog: String) {
        val toResume = _jobs.value.filter { it.status == JobStatus.PAUSED && it.pausedByNetworkLoss }
        for (job in toResume) {
            appendLog(job.jobId, reasonLog)
            resume(job.jobId)
        }
    }

    private fun registerNetworkCallback() {
        try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                override fun onLost(network: Network) {
                    // Only pause if NO usable network remains (prevents false pauses on Xiaomi HyperOS
                    // or Multi-Network Boost when an auxiliary mobile/2nd-Wi-Fi link drops!)
                    if ((autoReconnectEnabled || wifiOnlyMode) &&
                        !multiNetwork.hasAnyUsableNetwork(wifiOnlyMode = wifiOnlyMode, excludingNetwork = network)
                    ) {
                        pauseRunningForNetwork("Network disconnected — auto-pausing (will auto-resume when back online)...")
                    }
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    if (wifiOnlyMode && !isWifi && !isOnUnmeteredWifi() && !multiNetwork.hasAnyUsableNetwork(wifiOnlyMode = true)) {
                        pauseRunningForNetwork("Switched to mobile data (Wi-Fi Only mode) — auto-pausing until Wi-Fi returns...")
                    } else if (isWifi && (autoReconnectEnabled || wifiOnlyMode)) {
                        resumeNetworkPausedJobs("Wi-Fi restored — auto-resuming download ✓")
                        scheduleNext()
                    }
                }

                override fun onAvailable(network: Network) {
                    if (wifiOnlyMode && !isOnUnmeteredWifi() && !multiNetwork.hasAnyUsableNetwork(wifiOnlyMode = true)) return
                    if (autoReconnectEnabled || wifiOnlyMode) {
                        resumeNetworkPausedJobs("Network restored — auto-resuming download ✓")
                        scheduleNext()
                    }
                }
            })
        } catch (_: Exception) {
        }
    }

    fun findDuplicate(url: String, saveName: String, muxFormat: String): DuplicateMatch? =
        history.findDuplicate(
            url = url,
            saveName = saveName,
            muxFormat = muxFormat,
            queueJobs = _jobs.value,
            context = appContext
        )

    fun saveProbedStreams(jobId: String, probed: StreamProbeResult) {
        try {
            val dir = engine.workspaceDir(jobId).apply { mkdirs() }
            val obj = JSONObject()
            obj.put("manifestType", probed.manifestType)
            obj.put("sourceUrl", probed.sourceUrl)

            fun serializeTracks(list: List<StreamTrack>): JSONArray {
                val arr = JSONArray()
                for (t in list) {
                    val o = JSONObject()
                    o.put("kind", t.kind.name)
                    o.put("index", t.index)
                    o.put("groupId", t.groupId)
                    o.put("resolution", t.resolution)
                    o.put("bandwidthBps", t.bandwidthBps)
                    o.put("codecs", t.codecs)
                    o.put("frameRate", t.frameRate)
                    o.put("language", t.language)
                    o.put("name", t.name)
                    o.put("channels", t.channels)
                    o.put("role", t.role)
                    o.put("extension", t.extension)
                    o.put("mediaUrl", t.mediaUrl)
                    arr.put(o)
                }
                return arr
            }

            obj.put("videos", serializeTracks(probed.videos))
            obj.put("audios", serializeTracks(probed.audios))
            obj.put("subtitles", serializeTracks(probed.subtitles))
            File(dir, "probed.json").writeText(obj.toString(2))
        } catch (_: Exception) {
        }
    }

    fun loadProbedStreams(jobId: String): StreamProbeResult? {
        val f = File(engine.workspaceDir(jobId), "probed.json")
        if (!f.isFile) return null
        return try {
            val obj = JSONObject(f.readText())
            fun parseArr(key: String, kind: TrackKind): List<StreamTrack> {
                val arr = obj.optJSONArray(key) ?: return emptyList()
                val out = mutableListOf<StreamTrack>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    out += StreamTrack(
                        kind = kind,
                        index = o.optInt("index", i),
                        groupId = o.optString("groupId", ""),
                        resolution = o.optString("resolution", ""),
                        bandwidthBps = o.optLong("bandwidthBps", 0L),
                        codecs = o.optString("codecs", ""),
                        frameRate = o.optString("frameRate", ""),
                        language = o.optString("language", ""),
                        name = o.optString("name", ""),
                        channels = o.optString("channels", ""),
                        role = o.optString("role", ""),
                        extension = o.optString("extension", ""),
                        mediaUrl = o.optString("mediaUrl", "")
                    )
                }
                return out
            }
            StreamProbeResult(
                manifestType = obj.optString("manifestType", "HLS"),
                sourceUrl = obj.optString("sourceUrl", ""),
                videos = parseArr("videos", TrackKind.VIDEO),
                audios = parseArr("audios", TrackKind.AUDIO),
                subtitles = parseArr("subtitles", TrackKind.SUBTITLE)
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun buildTrackTasks(
        sourceUrl: String,
        selectedVideo: StreamTrack?,
        selectedAudios: List<StreamTrack>,
        selectedSubtitles: List<StreamTrack>,
        existingTracks: List<TrackTask> = emptyList()
    ): List<TrackTask> {
        // Index existing saved tracks by matchKey so Edit Tracks NEVER re-downloads them!
        val existingByKey = existingTracks
            .filter { it.matchKey.isNotBlank() }
            .associateBy { it.matchKey }

        fun makeTrack(
            defaultId: String,
            track: StreamTrack,
            label: String,
            ext: String
        ): TrackTask {
            val key = track.stableMatchKey()
            val prev = existingByKey[key]
            if (prev != null && prev.hasValidSavedFile()) {
                return prev.copy(
                    label = label,
                    mediaUrl = track.mediaUrl,
                    preResolved = track.preResolved ?: prev.preResolved,
                    status = TrackStatus.COMPLETED,
                    progress = 100f
                )
            }
            return TrackTask(
                trackId = prev?.trackId ?: defaultId,
                kind = track.kind,
                label = label,
                language = track.language,
                mediaUrl = track.mediaUrl,
                extension = ext,
                matchKey = key,
                preResolved = track.preResolved,
                status = TrackStatus.PENDING,
                progress = prev?.progress ?: 0f,
                savedFile = prev?.savedFile.orEmpty()
            )
        }

        val tracks = mutableListOf<TrackTask>()
        if (selectedVideo != null) {
            tracks += makeTrack(
                defaultId = "video_0",
                track = selectedVideo,
                label = "Video (${selectedVideo.resolution.ifBlank { "Best" }})",
                ext = selectedVideo.extension
            )
        }
        selectedAudios.forEachIndexed { i, a ->
            val lbl = "Audio (${a.name.ifBlank { a.language }.ifBlank { a.groupId }.ifBlank { "#${i + 1}" }})"
            tracks += makeTrack("audio_$i", a, lbl, a.extension)
        }
        selectedSubtitles.forEachIndexed { i, s ->
            val lbl = "Sub (${s.name.ifBlank { s.language }.ifBlank { "#${i + 1}" }})"
            tracks += makeTrack("sub_$i", s, lbl, s.extension.ifBlank { "vtt" })
        }

        if (tracks.isEmpty()) {
            tracks += TrackTask(
                trackId = "video_0",
                kind = TrackKind.VIDEO,
                label = "Stream",
                language = "",
                mediaUrl = sourceUrl,
                extension = ""
            )
        }
        return tracks
    }

    fun enqueue(
        sourceUrl: String,
        headers: List<String>,
        keys: List<String>,
        saveName: String,
        muxFormat: String,
        autoMux: Boolean,
        threadCount: Int,
        retryCount: Int,
        probed: StreamProbeResult?,
        selectedVideo: StreamTrack?,
        selectedAudios: List<StreamTrack>,
        selectedSubtitles: List<StreamTrack>,
        autoStart: Boolean = true,
        autoCompress: Boolean = false,
        compressPresetId: String = defaultCompressPresetId,
        compressConfigJson: String = defaultCompressConfigJson
    ): DownloadJobState {
        val jobId = UUID.randomUUID().toString().take(8)
        val tracks = buildTrackTasks(sourceUrl, selectedVideo, selectedAudios, selectedSubtitles)
        if (probed != null) {
            saveProbedStreams(jobId, probed)
        }
        val isDash = probed?.manifestType?.equals("DASH", ignoreCase = true) == true
        for (t in tracks) {
            t.preResolved?.let {
                engine.saveResolvedPlaylist(jobId, t.trackId, it, sourceMediaUrl = t.mediaUrl, isDash = isDash)
            }
        }

        val cleanName = CommandParser.sanitizeFilename(saveName).ifBlank {
            "stream_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}"
        }

        val job = DownloadJobState(
            jobId = jobId,
            title = cleanName,
            sourceUrl = sourceUrl,
            headers = headers,
            keys = keys,
            saveName = cleanName,
            muxFormat = if (muxFormat.equals("mkv", true)) "mkv" else "mp4",
            autoMux = autoMux,
            autoCompress = autoCompress,
            compressPresetId = compressPresetId,
            compressConfigJson = compressConfigJson,
            threadCount = threadCount.coerceIn(1, 24),
            retryCount = retryCount.coerceIn(0, 15),
            tracks = tracks,
            status = if (autoStart) JobStatus.QUEUED else JobStatus.PAUSED,
            hasProbedStreams = probed != null,
            detail = if (autoStart) "Queued..." else "Added to queue (Paused)",
            createdAt = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        )

        _jobs.update { listOf(job) + it }
        scope.launch(Dispatchers.IO) { history.recordJob(job) }
        savePersistedJobsAsync()
        if (autoStart) {
            scheduleNext()
        }
        return job
    }

    /**
     * #2 Edit Tracks mid-job while preserving every ✓ Saved track already on disk.
     */
    fun updateJobTracks(
        jobId: String,
        probed: StreamProbeResult,
        selectedVideo: StreamTrack?,
        selectedAudios: List<StreamTrack>,
        selectedSubtitles: List<StreamTrack>,
        saveName: String,
        muxFormat: String,
        autoResume: Boolean
    ): String {
        val current = _jobs.value.find { it.jobId == jobId }
            ?: throw IllegalArgumentException("Job not found")
        if (current.status == JobStatus.RUNNING) {
            throw IllegalStateException("Pause the job before editing tracks.")
        }

        saveProbedStreams(jobId, probed)
        val newTracks = buildTrackTasks(
            sourceUrl = current.sourceUrl,
            selectedVideo = selectedVideo,
            selectedAudios = selectedAudios,
            selectedSubtitles = selectedSubtitles,
            existingTracks = current.tracks
        )
        val isDash = probed.manifestType.equals("DASH", ignoreCase = true)
        for (t in newTracks) {
            if (t.hasValidSavedFile()) continue
            val pre = t.preResolved
            if (pre != null) {
                engine.saveResolvedPlaylist(jobId, t.trackId, pre, sourceMediaUrl = t.mediaUrl, isDash = isDash)
            } else {
                engine.deleteResolvedPlaylist(jobId, t.trackId)
            }
        }

        val cleanName = CommandParser.sanitizeFilename(saveName).ifBlank { current.saveName }
        val fmt = if (muxFormat.equals("mkv", true)) "mkv" else "mp4"
        val keptSaved = newTracks.count { it.hasValidSavedFile() }

        updateJob(jobId) { job ->
            job.copy(
                title = cleanName,
                saveName = cleanName,
                muxFormat = fmt,
                tracks = newTracks,
                hasProbedStreams = true,
                detail = "Tracks updated ($keptSaved saved kept) — tap Resume to continue"
            )
        }
        val summary = newTracks.joinToString(" • ") {
            "${if (it.hasValidSavedFile()) "✓" else "○"} ${it.label}"
        }
        appendLog(jobId, "--- Edited tracks: $summary ---")
        savePersistedJobs()
        if (autoResume) {
            resume(jobId)
        }
        return summary
    }

    /**
     * #1 Update Link & Resume: refreshes expired URL, headers, keys, and track segment playlists
     * while keeping 100% of already-completed tracks and downloaded tmp/ segments!
     */
    suspend fun updateJobLink(
        jobId: String,
        rawUrlOrCommand: String,
        autoResume: Boolean = true
    ): String {
        val current = _jobs.value.find { it.jobId == jobId }
            ?: throw IllegalArgumentException("Job not found")
        if (current.status == JobStatus.RUNNING) {
            throw IllegalStateException("Pause the job before updating its link.")
        }

        val parsed = CommandParser.parsePastedCommand(rawUrlOrCommand)
        val newUrl = when {
            parsed.detected && parsed.url.isNotBlank() -> parsed.url
            parsed.url.isNotBlank() -> parsed.url
            else -> rawUrlOrCommand.trim().removeSurrounding("\"").removeSurrounding("'")
        }
        if (!newUrl.startsWith("http://", true) && !newUrl.startsWith("https://", true)) {
            throw IllegalArgumentException("Enter a valid http:// or https:// URL or full N_m3u8DL-RE / curl command.")
        }

        val newHeaders = if (parsed.headers.isNotEmpty()) parsed.headers else current.headers
        val newKeys = if (parsed.keys.isNotEmpty()) parsed.keys else current.keys
        val newFmt = if (parsed.muxFormat.isNotBlank()) parsed.muxFormat else current.muxFormat

        // Re-probe the refreshed manifest so incomplete tracks get fresh signed URLs/DASH segments!
        var refreshedProbed: StreamProbeResult? = null
        val refreshedTracks = try {
            val probed = fetcher.probeStreams(newUrl, newHeaders)
            refreshedProbed = probed
            saveProbedStreams(jobId, probed)
            val isDash = probed.manifestType.equals("DASH", ignoreCase = true)
            val allFresh = probed.videos + probed.audios + probed.subtitles
            val byKey = allFresh.associateBy { it.stableMatchKey() }

            current.tracks.map { old ->
                if (old.hasValidSavedFile()) {
                    old // Already saved on disk — never touch!
                } else {
                    val matched = byKey[old.matchKey]
                        ?: when (old.kind) {
                            TrackKind.VIDEO -> allFresh.firstOrNull {
                                it.kind == TrackKind.VIDEO &&
                                    it.resolution.isNotBlank() &&
                                    old.label.contains(it.resolution, ignoreCase = true)
                            }
                            TrackKind.AUDIO, TrackKind.SUBTITLE -> allFresh.firstOrNull {
                                it.kind == old.kind &&
                                    old.language.isNotBlank() &&
                                    it.language.equals(old.language, true) &&
                                    it.name.isNotBlank() &&
                                    old.label.contains(it.name, ignoreCase = true)
                            } ?: allFresh.firstOrNull {
                                it.kind == old.kind &&
                                    old.language.isNotBlank() &&
                                    it.language.equals(old.language, true)
                            } ?: allFresh.firstOrNull {
                                it.kind == old.kind &&
                                    it.name.isNotBlank() &&
                                    old.label.contains(it.name, ignoreCase = true)
                            }
                        }
                        ?: allFresh.firstOrNull { it.kind == old.kind }

                    if (matched != null) {
                        val pre = matched.preResolved
                        if (pre != null) {
                            engine.saveResolvedPlaylist(jobId, old.trackId, pre, sourceMediaUrl = matched.mediaUrl, isDash = isDash)
                        } else {
                            // CRITICAL for HLS: delete stale expired resolved_<trackId>.json so fresh mediaUrl is fetched!
                            engine.deleteResolvedPlaylist(jobId, old.trackId)
                        }
                        old.copy(
                            mediaUrl = matched.mediaUrl,
                            preResolved = pre,
                            status = TrackStatus.PENDING,
                            error = ""
                        )
                    } else {
                        engine.deleteResolvedPlaylist(jobId, old.trackId)
                        old.copy(status = TrackStatus.PENDING, error = "")
                    }
                }
            }
        } catch (e: Exception) {
            if (current.tracks.size == 1 && !current.tracks[0].hasValidSavedFile()) {
                appendLog(jobId, "WARN: Direct playlist fallback (${e.message}); updating track URL directly.")
                engine.deleteResolvedPlaylist(jobId, current.tracks[0].trackId)
                listOf(current.tracks[0].copy(mediaUrl = newUrl, preResolved = null, status = TrackStatus.PENDING, error = ""))
            } else {
                throw IllegalStateException("Could not load the new link (${e.message}). Make sure the pasted command/URL is fresh and not expired.")
            }
        }

        val parts = mutableListOf("URL")
        if (parsed.headers.isNotEmpty()) parts += "${newHeaders.size} header(s)"
        if (parsed.keys.isNotEmpty()) parts += "${newKeys.size} key(s)"
        if (refreshedProbed != null) parts += "refreshed track links"
        val summary = parts.joinToString(", ")

        updateJob(jobId) { job ->
            job.copy(
                sourceUrl = newUrl,
                headers = newHeaders,
                keys = newKeys,
                muxFormat = newFmt,
                tracks = refreshedTracks,
                hasProbedStreams = job.hasProbedStreams || refreshedProbed != null,
                pausedByNetworkLoss = false,
                detail = "Updated stream link ($summary) — keeping saved tracks & segments"
            )
        }
        appendLog(jobId, "--- Updated stream source ($summary) & cleared stale playlist cache (saved segments kept) ---")
        savePersistedJobs()
        if (autoResume) {
            resume(jobId)
        }
        return summary
    }

    /**
     * Quickly renames a queued, paused, failed, or canceled job without re-probing streams.
     */
    fun renameJob(jobId: String, newName: String): Boolean {
        val clean = CommandParser.sanitizeFilename(newName)
        if (clean.isBlank()) return false
        var renamed = false
        updateJob(jobId) { job ->
            if (job.status == JobStatus.RUNNING || job.status == JobStatus.COMPLETED) return@updateJob job
            renamed = true
            job.copy(title = clean, saveName = clean)
        }
        if (renamed) {
            appendLog(jobId, "--- Renamed to '$clean' ---")
            savePersistedJobsAsync()
        }
        return renamed
    }

    fun pause(jobId: String) {
        networkPauseFlags[jobId]?.set(false)
        pauseFlags[jobId]?.set(true)
        stopFlags[jobId]?.set(true)
        compressingJobIds.remove(jobId)
        activeCoroutines.remove(jobId)?.cancel()
        scope.launch(Dispatchers.IO) { engine.cancelActiveCalls(jobId) }
        updateJob(jobId) {
            if (it.status == JobStatus.RUNNING || it.status == JobStatus.QUEUED) {
                it.copy(
                    status = JobStatus.PAUSED,
                    activePhase = "",
                    speedBytesPerSec = 0L,
                    etaSeconds = 0L,
                    boostStatusLine = "",
                    pausedByNetworkLoss = false,
                    detail = "Paused at ${it.progress.toInt()}% — tap Resume to continue"
                )
            } else it
        }
        savePersistedJobsAsync()
        if (activeCoroutines.isEmpty() && !toolEncodeRunning) {
            DownloadForegroundService.stopService(appContext)
        }
    }

    fun resume(jobId: String) {
        updateJob(jobId) { job ->
            if (job.status !in listOf(JobStatus.PAUSED, JobStatus.FAILED, JobStatus.CANCELED)) return@updateJob job
            val resetTracks = job.tracks.map { t ->
                if (t.status == TrackStatus.COMPLETED && t.savedFile.isNotBlank()) {
                    t.copy(status = TrackStatus.COMPLETED, progress = 100f)
                } else {
                    t.copy(status = TrackStatus.PENDING, error = "")
                }
            }
            job.copy(
                tracks = resetTracks,
                status = JobStatus.QUEUED,
                speedBytesPerSec = 0L,
                etaSeconds = 0L,
                boostStatusLine = "",
                pausedByNetworkLoss = false,
                detail = "Resuming (keeping saved tracks & segments)..."
            )
        }
        savePersistedJobsAsync()
        scheduleNext()
    }

    fun cancel(jobId: String) {
        networkPauseFlags[jobId]?.set(false)
        pauseFlags[jobId]?.set(false)
        stopFlags[jobId]?.set(true)
        compressingJobIds.remove(jobId)
        activeCoroutines.remove(jobId)?.cancel()
        scope.launch(Dispatchers.IO) { engine.cancelActiveCalls(jobId) }
        updateJob(jobId) {
            if (it.status in listOf(JobStatus.RUNNING, JobStatus.QUEUED, JobStatus.PAUSED)) {
                it.copy(
                    status = JobStatus.CANCELED,
                    activePhase = "",
                    speedBytesPerSec = 0L,
                    etaSeconds = 0L,
                    boostStatusLine = "",
                    pausedByNetworkLoss = false,
                    detail = "Canceled by user"
                )
            } else it
        }
        savePersistedJobsAsync()
        if (activeCoroutines.isEmpty() && !toolEncodeRunning) {
            DownloadForegroundService.stopService(appContext)
        }
    }

    fun remove(jobId: String, deleteWorkspace: Boolean = true) {
        if (activeCoroutines.containsKey(jobId)) return
        _jobs.update { list -> list.filterNot { it.jobId == jobId } }
        if (deleteWorkspace) {
            scope.launch(Dispatchers.IO) {
                try {
                    engine.workspaceDir(jobId).deleteRecursively()
                } catch (_: Exception) {
                }
            }
        }
        savePersistedJobsAsync()
    }

    fun pauseAll() {
        val activeOrQueued = _jobs.value.filter { it.status == JobStatus.RUNNING || it.status == JobStatus.QUEUED }
        for (j in activeOrQueued) {
            if (!j.isCriticalPhase) {
                pause(j.jobId)
            }
        }
    }

    fun resumeAll() {
        val paused = _jobs.value.filter { it.status == JobStatus.PAUSED }
        if (paused.isEmpty()) return
        val pausedIds = paused.map { it.jobId }.toSet()
        _jobs.update { list ->
            list.map { job ->
                if (job.jobId !in pausedIds) job else {
                    val resetTracks = job.tracks.map { t ->
                        if (t.status == TrackStatus.COMPLETED && t.savedFile.isNotBlank()) {
                            t.copy(status = TrackStatus.COMPLETED, progress = 100f)
                        } else {
                            t.copy(status = TrackStatus.PENDING, error = "")
                        }
                    }
                    job.copy(
                        tracks = resetTracks,
                        status = JobStatus.QUEUED,
                        speedBytesPerSec = 0L,
                        etaSeconds = 0L,
                        boostStatusLine = "",
                        pausedByNetworkLoss = false,
                        detail = "Queued for resume..."
                    )
                }
            }
        }
        savePersistedJobsAsync()
        scheduleNext()
    }

    fun retryAllFailed() {
        val failed = _jobs.value.filter { it.status == JobStatus.FAILED || it.status == JobStatus.CANCELED }
        if (failed.isEmpty()) return
        val failedIds = failed.map { it.jobId }.toSet()
        _jobs.update { list ->
            list.map { job ->
                if (job.jobId !in failedIds) job else {
                    val resetTracks = job.tracks.map { t ->
                        if (t.status == TrackStatus.COMPLETED && t.savedFile.isNotBlank()) {
                            t.copy(status = TrackStatus.COMPLETED, progress = 100f)
                        } else {
                            t.copy(status = TrackStatus.PENDING, error = "")
                        }
                    }
                    job.copy(
                        tracks = resetTracks,
                        status = JobStatus.QUEUED,
                        speedBytesPerSec = 0L,
                        etaSeconds = 0L,
                        boostStatusLine = "",
                        pausedByNetworkLoss = false,
                        detail = "Retrying (keeping saved tracks & segments)..."
                    )
                }
            }
        }
        savePersistedJobsAsync()
        scheduleNext()
    }

    fun moveJob(jobId: String, delta: Int) {
        _jobs.update { current ->
            val list = current.toMutableList()
            val idx = list.indexOfFirst { it.jobId == jobId }
            if (idx < 0) return@update current
            val target = (idx + delta).coerceIn(0, list.lastIndex)
            if (target == idx) return@update current
            val item = list.removeAt(idx)
            list.add(target, item)
            list
        }
        savePersistedJobsAsync()
    }

    fun scheduleNext() {
        if (wifiOnlyMode && !isOnUnmeteredWifi()) {
            val queued = _jobs.value.filter { it.status == JobStatus.QUEUED }
            for (j in queued) {
                updateJob(j.jobId) {
                    it.copy(
                        status = JobStatus.PAUSED,
                        pausedByNetworkLoss = true,
                        detail = "Waiting for Wi-Fi (Wi-Fi Only mode enabled)"
                    )
                }
            }
            return
        }
        // Pipeline: jobs currently in "compressing" phase free up the download slot so the next
        // queued job can download immediately while encoding runs in the background!
        // Cap pending compressing jobs at 2 so disk doesn't accumulate unbounded uncompressed files.
        while (true) {
            val activeDownloaders = activeCoroutines.keys.count { it !in compressingJobIds }
            val compressingCount = compressingJobIds.size
            if (activeDownloaders >= maxConcurrentJobs || compressingCount >= 2) break
            val next = _jobs.value.lastOrNull {
                it.status == JobStatus.QUEUED && !activeCoroutines.containsKey(it.jobId)
            } ?: break
            if (activeCoroutines.isEmpty()) {
                startForegroundService(next)
            }
            launchJob(next.jobId)
        }
    }

    private fun startForegroundService(job: DownloadJobState) {
        try {
            val intent = Intent(appContext, DownloadForegroundService::class.java).apply {
                putExtra("title", job.title)
                putExtra("detail", job.detail)
                putExtra("progress", job.progress.toInt())
                putExtra("paused", false)
            }
            ContextCompat.startForegroundService(appContext, intent)
        } catch (_: Exception) {
        }
    }

    private fun updateAggregateNotification(updated: DownloadJobState, force: Boolean = false) {
        val now = System.currentTimeMillis()
        val prev = lastNotifUpdateMs.get()
        if (!force && (now - prev < 1200L || !lastNotifUpdateMs.compareAndSet(prev, now))) {
            return
        }
        if (force) lastNotifUpdateMs.set(now)

        val running = _jobs.value.filter { it.status == JobStatus.RUNNING }
        if (running.isEmpty()) return
        if (running.size > 1) {
            val downloading = running.filter { it.activePhase != "compressing" }
            val compressing = running.filter { it.activePhase == "compressing" }
            val totalSpeed = downloading.sumOf { it.speedBytesPerSec }
            val speedStr = if (totalSpeed > 0L) "${FormatUtils.formatSpeed(totalSpeed)}  •  " else ""
            if (downloading.isNotEmpty() && compressing.isNotEmpty()) {
                val dl = downloading.first()
                val cp = compressing.first()
                DownloadForegroundService.updateNotification(
                    appContext,
                    "Downloading ${downloading.size} • Compressing ${compressing.size}",
                    "${speedStr}${dl.title} (${dl.progress.toInt()}%) | Compress ${cp.title} (${cp.progress.toInt()}%)",
                    dl.progress.toInt().coerceIn(0, 100),
                    isPaused = false
                )
            } else {
                val avgPct = running.map { it.progress }.average().toInt().coerceIn(0, 100)
                val verb = if (compressing.size == running.size) "Compressing" else "Downloading"
                DownloadForegroundService.updateNotification(
                    appContext,
                    "$verb ${running.size} videos ($avgPct%)",
                    "${speedStr}${updated.title}: ${updated.progress.toInt()}%",
                    avgPct,
                    isPaused = false
                )
            }
        } else {
            val metrics = updated.speedMetricsText()
            val notifText = if (metrics.isNotBlank()) "$metrics  •  ${updated.detail}" else updated.detail
            DownloadForegroundService.updateNotification(
                appContext,
                updated.title,
                notifText,
                updated.progress.toInt(),
                isPaused = false
            )
        }
    }

    private fun launchJob(jobId: String) {
        val current = _jobs.value.find { it.jobId == jobId } ?: return
        val gen = generationSeq.incrementAndGet()
        val stopFlag = AtomicBoolean(false)
        val pauseFlag = AtomicBoolean(false)
        val netPauseFlag = AtomicBoolean(false)
        jobGenerations[jobId] = gen
        stopFlags[jobId] = stopFlag
        pauseFlags[jobId] = pauseFlag
        networkPauseFlags[jobId] = netPauseFlag
        compressingJobIds.remove(jobId)

        // Flip immediately to RUNNING so UI feels instant on Resume / Start
        updateJob(jobId) { existing ->
            if (existing.status == JobStatus.QUEUED) {
                existing.copy(status = JobStatus.RUNNING, detail = "Starting...")
            } else existing
        }

        val coroutine = scope.launch {
            try {
                val result = engine.runJob(
                    initialJob = current,
                    isStopped = { stopFlag.get() || jobGenerations[jobId] != gen },
                    onStateUpdate = { updated ->
                        // Never allow stale updates from a paused/canceled run to overwrite UI state!
                        if (stopFlag.get() || jobGenerations[jobId] != gen) return@runJob
                        updateJob(jobId) { existing ->
                            updated.copy(logs = existing.logs)
                        }
                        // As soon as a job moves to compression, free its download slot & start next queued download!
                        if (updated.activePhase == "compressing") {
                            if (compressingJobIds.add(jobId)) {
                                scheduleNext()
                            }
                        } else {
                            compressingJobIds.remove(jobId)
                        }
                        updateAggregateNotification(updated)
                    },
                    onLog = { line ->
                        appendLog(jobId, line)
                    }
                )
                if (stopFlag.get() || jobGenerations[jobId] != gen) return@launch
                updateJob(jobId) { existing -> result.copy(logs = existing.logs) }
                history.recordJob(result)
                if (result.status == JobStatus.COMPLETED) {
                    DownloadForegroundService.showCompletedNotification(
                        context = appContext,
                        title = result.title,
                        detail = result.detail,
                        outputPath = result.outputPath,
                        outputUri = result.outputUri
                    )
                }
            } catch (_: CancellationException) {
                if (jobGenerations[jobId] != gen) return@launch
                val paused = pauseFlag.get()
                val byNet = netPauseFlag.get()
                updateJob(jobId) { existing ->
                    existing.copy(
                        status = if (paused) JobStatus.PAUSED else JobStatus.CANCELED,
                        activePhase = "",
                        speedBytesPerSec = 0L,
                        etaSeconds = 0L,
                        boostStatusLine = "",
                        pausedByNetworkLoss = byNet,
                        detail = when {
                            byNet && wifiOnlyMode -> "Paused (waiting for Wi-Fi — will auto-resume)"
                            byNet -> "Paused (no internet — will auto-resume when back online)"
                            paused -> "Paused at ${existing.progress.toInt()}% — tap Resume to continue"
                            else -> "Canceled"
                        }
                    )
                }
                _jobs.value.find { it.jobId == jobId }?.let { history.recordJob(it) }
                appendLog(jobId, if (paused) "--- Paused (saved segments kept) ---" else "--- Canceled ---")
            } finally {
                if (jobGenerations[jobId] == gen) {
                    compressingJobIds.remove(jobId)
                    activeCoroutines.remove(jobId)
                    stopFlags.remove(jobId)
                    pauseFlags.remove(jobId)
                    networkPauseFlags.remove(jobId)
                }
                savePersistedJobsAsync()
                val nextQueued = _jobs.value.any { it.status == JobStatus.QUEUED }
                if (nextQueued) {
                    scheduleNext()
                }
                if (activeCoroutines.isEmpty() && !toolEncodeRunning) {
                    DownloadForegroundService.stopService(appContext)
                }
            }
        }
        activeCoroutines[jobId] = coroutine
    }

    private fun updateJob(jobId: String, transform: (DownloadJobState) -> DownloadJobState) {
        _jobs.update { list ->
            list.map { if (it.jobId == jobId) transform(it) else it }
        }
    }

    private fun appendLog(jobId: String, line: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        updateJob(jobId) { job ->
            val next = (job.logs + "[$ts] $line").takeLast(400)
            job.copy(logs = next)
        }
    }

    private fun savePersistedJobsAsync() {
        if (!persistQueued.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            try {
                // Small coalesce delay so rapid clicks/transitions write once off the Main thread
                kotlinx.coroutines.delay(120L)
            } catch (_: Exception) {
            } finally {
                persistQueued.set(false)
            }
            savePersistedJobs()
        }
    }

    private fun savePersistedJobs() {
        synchronized(persistLock) {
            try {
                val arr = JSONArray()
                for (job in _jobs.value.take(50)) {
                    val obj = JSONObject()
                    obj.put("jobId", job.jobId)
                    obj.put("title", job.title)
                    obj.put("sourceUrl", job.sourceUrl)
                    obj.put("headers", JSONArray(job.headers))
                    obj.put("keys", JSONArray(job.keys))
                    obj.put("saveName", job.saveName)
                    obj.put("muxFormat", job.muxFormat)
                    obj.put("autoMux", job.autoMux)
                    obj.put("autoCompress", job.autoCompress)
                    obj.put("compressPresetId", job.compressPresetId)
                    obj.put("compressConfigJson", job.compressConfigJson)
                    obj.put("threadCount", job.threadCount)
                    obj.put("retryCount", job.retryCount)
                    val persistedStatus = if (job.status == JobStatus.RUNNING || job.status == JobStatus.QUEUED) {
                        JobStatus.PAUSED.name
                    } else job.status.name
                    obj.put("status", persistedStatus)
                    obj.put("progress", job.progress.toDouble())
                    obj.put("detail", job.detail)
                    obj.put("downloadedBytes", job.downloadedBytes)
                    obj.put("hasProbedStreams", job.hasProbedStreams)
                    obj.put("outputPath", job.outputPath)
                    obj.put("outputUri", job.outputUri)
                    obj.put("createdAt", job.createdAt)
                    val tArr = JSONArray()
                    for (t in job.tracks) {
                        val to = JSONObject()
                        to.put("trackId", t.trackId)
                        to.put("kind", t.kind.name)
                        to.put("label", t.label)
                        to.put("language", t.language)
                        to.put("mediaUrl", t.mediaUrl)
                        to.put("extension", t.extension)
                        to.put("matchKey", t.matchKey)
                        to.put("status", if (t.hasValidSavedFile()) TrackStatus.COMPLETED.name else TrackStatus.PENDING.name)
                        to.put("progress", if (t.hasValidSavedFile()) 100.0 else t.progress.toDouble())
                        to.put("savedFile", t.savedFile)
                        tArr.put(to)
                    }
                    obj.put("tracks", tArr)
                    arr.put(obj)
                }
                val tmp = File(stateFile.parentFile, "${stateFile.name}.tmp")
                tmp.writeText(arr.toString(2))
                if (!tmp.renameTo(stateFile)) {
                    tmp.copyTo(stateFile, overwrite = true)
                    tmp.delete()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun loadPersistedJobs() {
        if (!stateFile.isFile) return
        try {
            val arr = JSONArray(stateFile.readText())
            val loaded = mutableListOf<DownloadJobState>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val hdrs = mutableListOf<String>()
                o.optJSONArray("headers")?.let { a -> for (k in 0 until a.length()) hdrs += a.getString(k) }
                val keys = mutableListOf<String>()
                o.optJSONArray("keys")?.let { a -> for (k in 0 until a.length()) keys += a.getString(k) }
                val tracks = mutableListOf<TrackTask>()
                o.optJSONArray("tracks")?.let { a ->
                    for (k in 0 until a.length()) {
                        val to = a.getJSONObject(k)
                        tracks += TrackTask(
                            trackId = to.getString("trackId"),
                            kind = TrackKind.valueOf(to.getString("kind")),
                            label = to.getString("label"),
                            language = to.optString("language", ""),
                            mediaUrl = to.optString("mediaUrl", ""),
                            extension = to.optString("extension", ""),
                            matchKey = to.optString("matchKey", ""),
                            status = runCatching { TrackStatus.valueOf(to.optString("status", "PENDING")) }.getOrDefault(TrackStatus.PENDING),
                            progress = to.optDouble("progress", 0.0).toFloat(),
                            savedFile = to.optString("savedFile", "")
                        )
                    }
                }
                loaded += DownloadJobState(
                    jobId = o.getString("jobId"),
                    title = o.getString("title"),
                    sourceUrl = o.optString("sourceUrl", ""),
                    headers = hdrs,
                    keys = keys,
                    saveName = o.optString("saveName", o.getString("title")),
                    muxFormat = o.optString("muxFormat", "mp4"),
                    autoMux = o.optBoolean("autoMux", true),
                    autoCompress = o.optBoolean("autoCompress", false),
                    compressPresetId = o.optString("compressPresetId", CompressPresetId.HW_HEVC_HQ.name),
                    compressConfigJson = o.optString("compressConfigJson", ""),
                    threadCount = o.optInt("threadCount", 8),
                    retryCount = o.optInt("retryCount", 3),
                    tracks = tracks,
                    status = runCatching { JobStatus.valueOf(o.optString("status", "PAUSED")) }.getOrDefault(JobStatus.PAUSED),
                    progress = o.optDouble("progress", 0.0).toFloat(),
                    detail = o.optString("detail", "Paused — tap Resume to continue"),
                    downloadedBytes = o.optLong("downloadedBytes", 0L),
                    hasProbedStreams = o.optBoolean("hasProbedStreams", false),
                    outputPath = o.optString("outputPath", ""),
                    outputUri = o.optString("outputUri", ""),
                    createdAt = o.optString("createdAt", "")
                )
            }
            _jobs.value = loaded
        } catch (_: Exception) {
        }
    }

    companion object {
        @Volatile
        private var instance: DownloadRepository? = null

        fun getInstance(context: Context): DownloadRepository =
            instance ?: synchronized(this) {
                instance ?: DownloadRepository(context.applicationContext).also { instance = it }
            }
    }
}
