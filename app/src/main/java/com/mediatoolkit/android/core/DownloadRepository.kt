package com.mediatoolkit.android.core

import android.content.Context
import android.content.Intent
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

class DownloadRepository private constructor(private val appContext: Context) {

    val fetcher = ManifestFetcher()
    val nativeTools = NativeTools(appContext)
    val engine = DownloadEngine(appContext, fetcher, nativeTools)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateFile = File(appContext.filesDir, "jobs_state.json")

    private val _jobs = MutableStateFlow<List<DownloadJobState>>(emptyList())
    val jobs: StateFlow<List<DownloadJobState>> = _jobs.asStateFlow()

    private val activeCoroutines = ConcurrentHashMap<String, Job>()
    private val stopFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val pauseFlags = ConcurrentHashMap<String, AtomicBoolean>()

    init {
        loadPersistedJobs()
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
        selectedVideo: StreamTrack?,
        selectedAudios: List<StreamTrack>,
        selectedSubtitles: List<StreamTrack>,
        autoStart: Boolean = true
    ): DownloadJobState {
        val jobId = UUID.randomUUID().toString().take(8)
        val tracks = mutableListOf<TrackTask>()

        if (selectedVideo != null) {
            tracks += TrackTask(
                trackId = "video_0",
                kind = TrackKind.VIDEO,
                label = "Video (${selectedVideo.resolution.ifBlank { "Best" }})",
                language = "",
                mediaUrl = selectedVideo.mediaUrl,
                extension = selectedVideo.extension,
                preResolved = selectedVideo.preResolved
            )
        }
        selectedAudios.forEachIndexed { i, a ->
            tracks += TrackTask(
                trackId = "audio_$i",
                kind = TrackKind.AUDIO,
                label = "Audio (${a.name.ifBlank { a.language }.ifBlank { a.groupId }.ifBlank { "#${i + 1}" }})",
                language = a.language,
                mediaUrl = a.mediaUrl,
                extension = a.extension,
                preResolved = a.preResolved
            )
        }
        selectedSubtitles.forEachIndexed { i, s ->
            tracks += TrackTask(
                trackId = "sub_$i",
                kind = TrackKind.SUBTITLE,
                label = "Sub (${s.name.ifBlank { s.language }.ifBlank { "#${i + 1}" }})",
                language = s.language,
                mediaUrl = s.mediaUrl,
                extension = s.extension.ifBlank { "vtt" },
                preResolved = s.preResolved
            )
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
            threadCount = threadCount.coerceIn(1, 16),
            retryCount = retryCount.coerceIn(0, 15),
            tracks = tracks,
            status = if (autoStart) JobStatus.QUEUED else JobStatus.PAUSED,
            detail = if (autoStart) "Queued..." else "Added to queue (Paused)",
            createdAt = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        )

        _jobs.value = listOf(job) + _jobs.value
        savePersistedJobs()
        if (autoStart) {
            scheduleNext()
        }
        return job
    }

    fun pause(jobId: String) {
        pauseFlags[jobId]?.set(true)
        stopFlags[jobId]?.set(true)
        activeCoroutines[jobId]?.cancel()
        updateJob(jobId) {
            if (it.status == JobStatus.QUEUED) {
                it.copy(status = JobStatus.PAUSED, detail = "Paused — tap Resume to continue")
            } else it
        }
    }

    fun resume(jobId: String) {
        updateJob(jobId) { job ->
            if (job.status !in listOf(JobStatus.PAUSED, JobStatus.FAILED, JobStatus.CANCELED)) return@updateJob job
            val resetTracks = job.tracks.map { t ->
                if (t.hasValidSavedFile()) t.copy(status = TrackStatus.COMPLETED, progress = 100f)
                else t.copy(status = TrackStatus.PENDING, error = "")
            }
            job.copy(
                tracks = resetTracks,
                status = JobStatus.QUEUED,
                detail = "Resuming (keeping saved tracks & segments)..."
            )
        }
        scheduleNext()
    }

    fun cancel(jobId: String) {
        pauseFlags[jobId]?.set(false)
        stopFlags[jobId]?.set(true)
        activeCoroutines[jobId]?.cancel()
        updateJob(jobId) {
            if (it.status == JobStatus.QUEUED || it.status == JobStatus.PAUSED) {
                it.copy(status = JobStatus.CANCELED, activePhase = "", detail = "Canceled by user")
            } else it
        }
    }

    fun remove(jobId: String) {
        if (activeCoroutines.containsKey(jobId)) return
        engine.workspaceDir(jobId).deleteRecursively()
        _jobs.value = _jobs.value.filterNot { it.jobId == jobId }
        savePersistedJobs()
    }

    fun scheduleNext() {
        if (activeCoroutines.isNotEmpty()) return
        val next = _jobs.value.lastOrNull { it.status == JobStatus.QUEUED } ?: return
        startForegroundService(next)
        launchJob(next.jobId)
    }

    private fun startForegroundService(job: DownloadJobState) {
        try {
            val intent = Intent(appContext, DownloadForegroundService::class.java).apply {
                putExtra("title", job.title)
                putExtra("detail", job.detail)
                putExtra("progress", job.progress.toInt())
            }
            ContextCompat.startForegroundService(appContext, intent)
        } catch (_: Exception) {
            // Foreground notification unavailable on restricted context; job still runs cleanly
        }
    }

    private fun launchJob(jobId: String) {
        val current = _jobs.value.find { it.jobId == jobId } ?: return
        val stopFlag = AtomicBoolean(false)
        val pauseFlag = AtomicBoolean(false)
        stopFlags[jobId] = stopFlag
        pauseFlags[jobId] = pauseFlag

        val coroutine = scope.launch {
            try {
                val result = engine.runJob(
                    initialJob = current,
                    isStopped = { stopFlag.get() },
                    onStateUpdate = { updated ->
                        updateJob(jobId) { existing ->
                            updated.copy(logs = existing.logs)
                        }
                        DownloadForegroundService.updateNotification(
                            appContext,
                            updated.title,
                            updated.detail,
                            updated.progress.toInt()
                        )
                    },
                    onLog = { line ->
                        appendLog(jobId, line)
                    }
                )
                updateJob(jobId) { existing -> result.copy(logs = existing.logs) }
            } catch (_: CancellationException) {
                val paused = pauseFlag.get()
                updateJob(jobId) { existing ->
                    existing.copy(
                        status = if (paused) JobStatus.PAUSED else JobStatus.CANCELED,
                        activePhase = "",
                        detail = if (paused) "Paused at ${existing.progress.toInt()}% — tap Resume to continue" else "Canceled"
                    )
                }
                appendLog(jobId, if (paused) "--- Paused (saved segments kept) ---" else "--- Canceled ---")
            } finally {
                activeCoroutines.remove(jobId)
                stopFlags.remove(jobId)
                pauseFlags.remove(jobId)
                savePersistedJobs()
                val nextQueued = _jobs.value.any { it.status == JobStatus.QUEUED }
                if (nextQueued) {
                    scheduleNext()
                } else {
                    DownloadForegroundService.stopService(appContext)
                }
            }
        }
        activeCoroutines[jobId] = coroutine
    }

    private fun updateJob(jobId: String, transform: (DownloadJobState) -> DownloadJobState) {
        _jobs.value = _jobs.value.map { if (it.jobId == jobId) transform(it) else it }
    }

    private fun appendLog(jobId: String, line: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        updateJob(jobId) { job ->
            val next = (job.logs + "[$ts] $line").takeLast(400)
            job.copy(logs = next)
        }
    }

    private fun savePersistedJobs() {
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
                obj.put("threadCount", job.threadCount)
                obj.put("retryCount", job.retryCount)
                val persistedStatus = if (job.status == JobStatus.RUNNING || job.status == JobStatus.QUEUED) {
                    JobStatus.PAUSED.name
                } else job.status.name
                obj.put("status", persistedStatus)
                obj.put("progress", job.progress.toDouble())
                obj.put("detail", job.detail)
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
                    to.put("status", if (t.hasValidSavedFile()) TrackStatus.COMPLETED.name else TrackStatus.PENDING.name)
                    to.put("progress", if (t.hasValidSavedFile()) 100.0 else t.progress.toDouble())
                    to.put("savedFile", t.savedFile)
                    tArr.put(to)
                }
                obj.put("tracks", tArr)
                arr.put(obj)
            }
            stateFile.writeText(arr.toString(2))
        } catch (_: Exception) {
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
                    threadCount = o.optInt("threadCount", 6),
                    retryCount = o.optInt("retryCount", 3),
                    tracks = tracks,
                    status = runCatching { JobStatus.valueOf(o.optString("status", "PAUSED")) }.getOrDefault(JobStatus.PAUSED),
                    progress = o.optDouble("progress", 0.0).toFloat(),
                    detail = o.optString("detail", "Paused — tap Resume to continue"),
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
