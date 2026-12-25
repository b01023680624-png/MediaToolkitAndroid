package com.mediatoolkit.android.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mediatoolkit.android.BuildConfig
import com.mediatoolkit.android.core.AppUpdateInfo
import com.mediatoolkit.android.core.AppUpdater
import com.mediatoolkit.android.core.CommandParser
import com.mediatoolkit.android.core.DownloadJobState
import com.mediatoolkit.android.core.DownloadRepository
import com.mediatoolkit.android.core.DuplicateMatch
import com.mediatoolkit.android.core.NativeToolStatus
import com.mediatoolkit.android.core.StreamProbeResult
import com.mediatoolkit.android.core.StreamTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

data class UpdateDialogState(
    val visible: Boolean = false,
    val checking: Boolean = false,
    val downloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val info: AppUpdateInfo? = null,
    val downloadedApk: File? = null,
    val error: String = ""
)

data class DownloaderUiState(
    val sourceInput: String = "",
    val saveName: String = "",
    val muxFormat: String = "mp4",
    val autoMux: Boolean = true,
    val keysText: String = "",
    val headersText: String = "",
    val threadCount: Int = 6,
    val retryCount: Int = 3,
    val isProbing: Boolean = false,
    val statusMessage: String = "",
    val isStatusError: Boolean = false,
    val probed: StreamProbeResult? = null,
    val selectedVideoIndex: Int = 0, // -1 means None (Audio Only)
    val selectedAudioIndices: Set<Int> = emptySet(),
    val selectedSubIndices: Set<Int> = emptySet(),
    val inspectedTrack: StreamTrack? = null,
    val duplicateMatch: DuplicateMatch? = null,
    val pendingDuplicateConfirm: DuplicateMatch? = null,
    val pendingAutoStart: Boolean = true,
    val historyCount: Int = 0,
    val autoReconnect: Boolean = true,
    val darkTheme: Boolean = true,
    val toolStatuses: List<NativeToolStatus> = emptyList()
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences("mediatoolkit_prefs", Context.MODE_PRIVATE)
    val repo = DownloadRepository.getInstance(application)
    val jobs: StateFlow<List<DownloadJobState>> = repo.jobs

    private val _ui = MutableStateFlow(
        DownloaderUiState(
            muxFormat = prefs.getString("mux_format", "mp4") ?: "mp4",
            threadCount = prefs.getInt("thread_count", 6),
            retryCount = prefs.getInt("retry_count", 3),
            darkTheme = prefs.getBoolean("dark_theme", true),
            autoReconnect = repo.autoReconnectEnabled,
            historyCount = repo.history.count()
        )
    )
    val ui: StateFlow<DownloaderUiState> = _ui.asStateFlow()

    private val _updateState = MutableStateFlow(UpdateDialogState())
    val updateState: StateFlow<UpdateDialogState> = _updateState.asStateFlow()

    init {
        refreshToolStatuses()
    }

    fun refreshToolStatuses() {
        viewModelScope.launch {
            val statuses = repo.nativeTools.checkToolStatuses()
            _ui.value = _ui.value.copy(toolStatuses = statuses)
        }
    }

    fun refreshDuplicateWarning() {
        val st = _ui.value
        val match = repo.findDuplicate(st.sourceInput, st.saveName, st.muxFormat)
        _ui.value = st.copy(duplicateMatch = match, historyCount = repo.history.count())
    }

    fun onSourceChanged(raw: String, autoProbeIfCommand: Boolean = true) {
        val parsed = CommandParser.parsePastedCommand(raw)
        if (parsed.detected && parsed.url.isNotBlank()) {
            val newSave = if (parsed.saveName.isNotBlank()) parsed.saveName else _ui.value.saveName
            val newFmt = if (parsed.muxFormat.isNotBlank()) parsed.muxFormat else _ui.value.muxFormat
            val dup = repo.findDuplicate(parsed.url, newSave, newFmt)
            _ui.value = _ui.value.copy(
                sourceInput = parsed.url,
                headersText = if (parsed.headers.isNotEmpty()) parsed.headers.joinToString("\n") else _ui.value.headersText,
                keysText = if (parsed.keys.isNotEmpty()) parsed.keys.joinToString("\n") else _ui.value.keysText,
                saveName = newSave,
                muxFormat = newFmt,
                threadCount = parsed.threadCount ?: _ui.value.threadCount,
                retryCount = parsed.retryCount ?: _ui.value.retryCount,
                duplicateMatch = dup,
                statusMessage = "Parsed command (${parsed.summary()}). Loading streams...",
                isStatusError = false
            )
            if (autoProbeIfCommand) {
                loadStreams()
            }
        } else {
            val dup = repo.findDuplicate(raw, _ui.value.saveName, _ui.value.muxFormat)
            _ui.value = _ui.value.copy(sourceInput = raw, duplicateMatch = dup)
        }
    }

    fun onSharedText(text: String) {
        if (text.isBlank()) return
        onSourceChanged(text.trim(), autoProbeIfCommand = true)
        val cur = _ui.value.sourceInput.trim()
        if (cur.startsWith("http://", true) || cur.startsWith("https://", true)) {
            if (!_ui.value.isProbing) loadStreams()
        }
    }

    fun updateSaveName(v: String) {
        val dup = repo.findDuplicate(_ui.value.sourceInput, v, _ui.value.muxFormat)
        _ui.value = _ui.value.copy(saveName = v, duplicateMatch = dup)
    }

    fun updateMuxFormat(v: String) {
        prefs.edit().putString("mux_format", v).apply()
        val dup = repo.findDuplicate(_ui.value.sourceInput, _ui.value.saveName, v)
        _ui.value = _ui.value.copy(muxFormat = v, duplicateMatch = dup)
    }

    fun updateAutoMux(v: Boolean) { _ui.value = _ui.value.copy(autoMux = v) }
    fun updateKeysText(v: String) { _ui.value = _ui.value.copy(keysText = v) }
    fun updateHeadersText(v: String) { _ui.value = _ui.value.copy(headersText = v) }

    fun updateThreadCount(v: Int) {
        val c = v.coerceIn(1, 16)
        _ui.value = _ui.value.copy(threadCount = c)
        prefs.edit().putInt("thread_count", c).apply()
    }

    fun updateRetryCount(v: Int) {
        val c = v.coerceIn(0, 15)
        _ui.value = _ui.value.copy(retryCount = c)
        prefs.edit().putInt("retry_count", c).apply()
    }

    fun toggleDarkTheme(dark: Boolean) {
        _ui.value = _ui.value.copy(darkTheme = dark)
        prefs.edit().putBoolean("dark_theme", dark).apply()
    }

    fun toggleAutoReconnect(enabled: Boolean) {
        repo.autoReconnectEnabled = enabled
        _ui.value = _ui.value.copy(autoReconnect = enabled)
    }

    fun clearDownloadHistory() {
        repo.history.clear()
        refreshDuplicateWarning()
    }

    fun clearForm() {
        _ui.value = _ui.value.copy(
            sourceInput = "",
            saveName = "",
            keysText = "",
            headersText = "",
            probed = null,
            selectedVideoIndex = 0,
            selectedAudioIndices = emptySet(),
            selectedSubIndices = emptySet(),
            inspectedTrack = null,
            duplicateMatch = null,
            pendingDuplicateConfirm = null,
            statusMessage = "",
            isStatusError = false
        )
    }

    fun loadStreams() {
        val url = _ui.value.sourceInput.trim()
        if (url.isBlank()) {
            _ui.value = _ui.value.copy(
                statusMessage = "Paste a .m3u8 / .mpd URL or full N_m3u8DL-RE command first.",
                isStatusError = true
            )
            return
        }
        val headers = _ui.value.headersText.lines().map { it.trim() }.filter { it.isNotBlank() }
        _ui.value = _ui.value.copy(
            isProbing = true,
            statusMessage = "Fetching Video qualities, Audio tracks & Subtitles...",
            isStatusError = false
        )
        viewModelScope.launch {
            try {
                val res = repo.fetcher.probeStreams(url, headers)
                val firstTrack = res.videos.firstOrNull() ?: res.audios.firstOrNull() ?: res.subtitles.firstOrNull()
                _ui.value = _ui.value.copy(
                    isProbing = false,
                    probed = res,
                    selectedVideoIndex = if (res.videos.isNotEmpty()) 0 else -1,
                    selectedAudioIndices = if (res.audios.isNotEmpty()) setOf(0) else emptySet(),
                    selectedSubIndices = res.subtitles.indices.toSet(),
                    inspectedTrack = firstTrack,
                    statusMessage = "Loaded ${res.manifestType}: ${res.videos.size} video(s), ${res.audios.size} audio(s), ${res.subtitles.size} subtitle(s).",
                    isStatusError = false
                )
            } catch (e: Exception) {
                _ui.value = _ui.value.copy(
                    isProbing = false,
                    statusMessage = "Could not load streams: ${e.message}",
                    isStatusError = true
                )
            }
        }
    }

    fun selectVideo(idx: Int) {
        val track = _ui.value.probed?.videos?.getOrNull(idx)
        _ui.value = _ui.value.copy(selectedVideoIndex = idx, inspectedTrack = track ?: _ui.value.inspectedTrack)
    }

    fun toggleAudio(idx: Int) {
        val next = _ui.value.selectedAudioIndices.toMutableSet()
        if (!next.add(idx)) next.remove(idx)
        val track = _ui.value.probed?.audios?.getOrNull(idx)
        _ui.value = _ui.value.copy(selectedAudioIndices = next, inspectedTrack = track ?: _ui.value.inspectedTrack)
    }

    fun selectBestAudioOnly() {
        val hasAudio = _ui.value.probed?.audios?.isNotEmpty() == true
        _ui.value = _ui.value.copy(selectedAudioIndices = if (hasAudio) setOf(0) else emptySet())
    }

    fun setAllAudios(indices: Collection<Int>, checked: Boolean) {
        val next = _ui.value.selectedAudioIndices.toMutableSet()
        if (checked) next.addAll(indices) else next.removeAll(indices.toSet())
        _ui.value = _ui.value.copy(selectedAudioIndices = next)
    }

    fun toggleSubtitle(idx: Int) {
        val next = _ui.value.selectedSubIndices.toMutableSet()
        if (!next.add(idx)) next.remove(idx)
        val track = _ui.value.probed?.subtitles?.getOrNull(idx)
        _ui.value = _ui.value.copy(selectedSubIndices = next, inspectedTrack = track ?: _ui.value.inspectedTrack)
    }

    fun setAllSubtitles(indices: Collection<Int>, checked: Boolean) {
        val next = _ui.value.selectedSubIndices.toMutableSet()
        if (checked) next.addAll(indices) else next.removeAll(indices.toSet())
        _ui.value = _ui.value.copy(selectedSubIndices = next)
    }

    fun submitDownload(autoStart: Boolean, bypassDuplicateCheck: Boolean = false): Boolean {
        val state = _ui.value
        val url = state.sourceInput.trim()
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
            _ui.value = state.copy(statusMessage = "Enter a valid http:// or https:// stream URL first.", isStatusError = true)
            return false
        }

        val probed = state.probed
        val selVid = if (probed != null && state.selectedVideoIndex >= 0) probed.videos.getOrNull(state.selectedVideoIndex) else null
        val selAuds = if (probed != null) state.selectedAudioIndices.sorted().mapNotNull { probed.audios.getOrNull(it) } else emptyList()
        val selSubs = if (probed != null) state.selectedSubIndices.sorted().mapNotNull { probed.subtitles.getOrNull(it) } else emptyList()

        if (probed != null && selVid == null && selAuds.isEmpty() && selSubs.isEmpty()) {
            _ui.value = state.copy(statusMessage = "Select at least one Video, Audio, or Subtitle track.", isStatusError = true)
            return false
        }

        if (!bypassDuplicateCheck) {
            val dup = repo.findDuplicate(url, state.saveName, state.muxFormat)
            if (dup != null) {
                _ui.value = state.copy(
                    duplicateMatch = dup,
                    pendingDuplicateConfirm = dup,
                    pendingAutoStart = autoStart
                )
                return false
            }
        }

        val headers = state.headersText.lines().map { it.trim() }.filter { it.isNotBlank() }
        val keys = state.keysText.lines().map { CommandParser.normalizeKey(it) }.filter { it.isNotBlank() }

        repo.enqueue(
            sourceUrl = url,
            headers = headers,
            keys = keys,
            saveName = state.saveName,
            muxFormat = state.muxFormat,
            autoMux = state.autoMux,
            threadCount = state.threadCount,
            retryCount = state.retryCount,
            probed = probed,
            selectedVideo = selVid,
            selectedAudios = selAuds,
            selectedSubtitles = selSubs,
            autoStart = autoStart
        )
        _ui.value = state.copy(
            pendingDuplicateConfirm = null,
            duplicateMatch = repo.findDuplicate(url, state.saveName, state.muxFormat),
            historyCount = repo.history.count(),
            statusMessage = if (autoStart) "Download started! Check the Queue tab for live progress." else "Added to Queue.",
            isStatusError = false
        )
        return true
    }

    fun dismissDuplicateConfirm() {
        _ui.value = _ui.value.copy(pendingDuplicateConfirm = null)
    }

    // ── #10 In-App APK Updater ───────────────────────────────────────────────────

    fun openUpdateDialog() {
        _updateState.value = UpdateDialogState(visible = true, checking = true)
        viewModelScope.launch {
            try {
                val installedTag = prefs.getString("installed_release_tag", "").orEmpty()
                val info = AppUpdater.checkForUpdate(
                    repo = BuildConfig.UPDATE_REPO,
                    currentVersion = BuildConfig.VERSION_NAME,
                    installedTag = installedTag
                )
                _updateState.value = _updateState.value.copy(checking = false, info = info, error = "")
            } catch (e: Exception) {
                _updateState.value = _updateState.value.copy(
                    checking = false,
                    error = "Could not check updates: ${e.message}"
                )
            }
        }
    }

    fun closeUpdateDialog() {
        _updateState.value = UpdateDialogState(visible = false)
    }

    fun downloadAndInstallUpdate(context: Context) {
        val info = _updateState.value.info ?: return
        _updateState.value = _updateState.value.copy(
            downloading = true,
            downloadProgress = 0f,
            error = ""
        )
        viewModelScope.launch {
            try {
                val apkFile = AppUpdater.downloadApk(context, info.apkDownloadUrl) { pct, done, total ->
                    _updateState.value = _updateState.value.copy(
                        downloadProgress = pct,
                        downloadedBytes = done,
                        totalBytes = total
                    )
                }
                prefs.edit().putString("installed_release_tag", info.latestTag).apply()
                _updateState.value = _updateState.value.copy(
                    downloading = false,
                    downloadProgress = 100f,
                    downloadedApk = apkFile
                )
                AppUpdater.launchInstaller(context, apkFile)
            } catch (e: Exception) {
                _updateState.value = _updateState.value.copy(
                    downloading = false,
                    error = "Update download failed: ${e.message}"
                )
            }
        }
    }
}
