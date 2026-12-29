package com.mediatoolkit.android.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mediatoolkit.android.BuildConfig
import com.mediatoolkit.android.core.AppUpdateInfo
import com.mediatoolkit.android.core.AppUpdater
import com.mediatoolkit.android.core.BatchCommandSplitter
import com.mediatoolkit.android.core.CommandParser
import com.mediatoolkit.android.core.CompressPresetId
import com.mediatoolkit.android.core.DnsMode
import com.mediatoolkit.android.core.DownloadJobState
import com.mediatoolkit.android.core.DownloadRepository
import com.mediatoolkit.android.core.DuplicateMatch
import com.mediatoolkit.android.core.LibraryMediaItem
import com.mediatoolkit.android.core.LogSharer
import com.mediatoolkit.android.core.MediaLibraryManager
import com.mediatoolkit.android.core.NativeToolStatus
import com.mediatoolkit.android.core.NetworkBoostMode
import com.mediatoolkit.android.core.NetworkBoostSnapshot
import com.mediatoolkit.android.core.PreviewSampleResult
import com.mediatoolkit.android.core.SmartCompressConfig
import com.mediatoolkit.android.core.StreamProbeResult
import com.mediatoolkit.android.core.StreamTrack
import com.mediatoolkit.android.core.ToolRunResult
import com.mediatoolkit.android.core.TrackPresetRules
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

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

data class SendLogDialogState(
    val visible: Boolean = false,
    val title: String = "",
    val reportText: String = "",
    val uploading: Boolean = false,
    val uploadedUrl: String = "",
    val error: String = ""
)

data class BatchImportState(
    val running: Boolean = false,
    val total: Int = 0,
    val processed: Int = 0,
    val added: Int = 0,
    val totalSubtitlesQueued: Int = 0,
    val skippedDuplicates: Int = 0,
    val failed: Int = 0,
    val statusLine: String = "",
    val summaryDone: Boolean = false
)

data class BatchDraftState(
    val rawText: String = "",
    val titlePrefix: String = "",
    val startNumText: String = "1",
    val muxFormat: String = "mkv",
    val skipDuplicates: Boolean = true,
    val autoStart: Boolean = true,
    val customNames: Map<Int, String> = emptyMap()
) {
    fun customNamesToJson(): String {
        val obj = org.json.JSONObject()
        for ((k, v) in customNames) {
            if (v.isNotBlank()) obj.put(k.toString(), v)
        }
        return obj.toString()
    }

    companion object {
        fun parseCustomNames(raw: String?): Map<Int, String> {
            if (raw.isNullOrBlank()) return emptyMap()
            return try {
                val obj = org.json.JSONObject(raw)
                val out = mutableMapOf<Int, String>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val idx = k.toIntOrNull() ?: continue
                    val v = obj.optString(k, "")
                    if (v.isNotBlank()) out[idx] = v
                }
                out
            } catch (_: Exception) {
                emptyMap()
            }
        }
    }
}

data class ToolsUiState(
    val running: Boolean = false,
    val activeTool: String = "",
    val progress: Float = 0f,
    val progressDetail: String = "",
    val statusMessage: String = "",
    val isError: Boolean = false,
    val logs: List<String> = emptyList(),
    val lastOutputPath: String = "",
    val lastOutputUri: String = "",
    val previewResult: PreviewSampleResult? = null,
    val preloadedLibraryItem: LibraryMediaItem? = null
)

data class DownloaderUiState(
    val sourceInput: String = "",
    val saveName: String = "",
    val muxFormat: String = "mp4",
    val autoMux: Boolean = true,
    val autoCompress: Boolean = false,
    val autoCompressConfig: SmartCompressConfig = SmartCompressConfig.fromPreset(CompressPresetId.HW_HEVC_HQ),
    val keysText: String = "",
    val headersText: String = "",
    val threadCount: Int = 8,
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
    val wifiOnlyMode: Boolean = false,
    val networkBoostMode: NetworkBoostMode = NetworkBoostMode.OFF,
    val multiTcpHttp1: Boolean = true,
    val dnsMode: DnsMode = DnsMode.SYSTEM_IPV4_FIRST,
    val maxConcurrentJobs: Int = 1,
    val presetRules: TrackPresetRules = TrackPresetRules(),
    val darkTheme: Boolean = true,
    val toolStatuses: List<NativeToolStatus> = emptyList()
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences("mediatoolkit_prefs", Context.MODE_PRIVATE)
    val repo = DownloadRepository.getInstance(application)
    val jobs: StateFlow<List<DownloadJobState>> = repo.jobs
    val boostSnapshot: StateFlow<NetworkBoostSnapshot> = repo.multiNetwork.snapshot

    private val _ui = MutableStateFlow(
        DownloaderUiState(
            muxFormat = prefs.getString("mux_format", "mp4") ?: "mp4",
            autoCompress = repo.autoCompressDefault,
            autoCompressConfig = repo.getDefaultCompressConfig(),
            threadCount = prefs.getInt("thread_count", 12).coerceIn(1, 24),
            retryCount = prefs.getInt("retry_count", 3).coerceIn(0, 15),
            darkTheme = prefs.getBoolean("dark_theme", true),
            autoReconnect = repo.autoReconnectEnabled,
            wifiOnlyMode = repo.wifiOnlyMode,
            networkBoostMode = repo.networkBoostMode,
            multiTcpHttp1 = repo.multiTcpHttp1,
            dnsMode = repo.dnsMode,
            maxConcurrentJobs = repo.maxConcurrentJobs,
            presetRules = TrackPresetRules(
                maxVideoHeight = prefs.getInt("preset_max_height", 0),
                audioOnly = prefs.getBoolean("preset_audio_only", false),
                preferredAudioLangs = prefs.getString("preset_audio_langs", "").orEmpty(),
                preferredSubLangs = prefs.getString("preset_sub_langs", "all")?.ifBlank { "all" } ?: "all"
            ),
            historyCount = repo.history.count()
        )
    )
    val ui: StateFlow<DownloaderUiState> = _ui.asStateFlow()

    private val _updateState = MutableStateFlow(UpdateDialogState())
    val updateState: StateFlow<UpdateDialogState> = _updateState.asStateFlow()

    private val _sendLogState = MutableStateFlow(SendLogDialogState())
    val sendLogState: StateFlow<SendLogDialogState> = _sendLogState.asStateFlow()

    private val _libraryItems = MutableStateFlow<List<LibraryMediaItem>>(emptyList())
    val libraryItems: StateFlow<List<LibraryMediaItem>> = _libraryItems.asStateFlow()

    private val _libraryLoading = MutableStateFlow(false)
    val libraryLoading: StateFlow<Boolean> = _libraryLoading.asStateFlow()

    private val _batchDraft = MutableStateFlow(
        BatchDraftState(
            rawText = prefs.getString("batch_draft_text", "").orEmpty(),
            titlePrefix = prefs.getString("batch_title_prefix", "").orEmpty(),
            startNumText = prefs.getString("batch_start_num", "1")?.ifBlank { "1" } ?: "1",
            muxFormat = prefs.getString("batch_mux_format", "mkv")?.ifBlank { "mkv" } ?: "mkv",
            skipDuplicates = prefs.getBoolean("batch_skip_duplicates", true),
            autoStart = prefs.getBoolean("batch_auto_start", true),
            customNames = BatchDraftState.parseCustomNames(prefs.getString("batch_custom_names", ""))
        )
    )
    val batchDraft: StateFlow<BatchDraftState> = _batchDraft.asStateFlow()

    private val _batchState = MutableStateFlow(BatchImportState())
    val batchState: StateFlow<BatchImportState> = _batchState.asStateFlow()
    private var batchJob: Job? = null

    private val _toolsState = MutableStateFlow(ToolsUiState())
    val toolsState: StateFlow<ToolsUiState> = _toolsState.asStateFlow()
    private var activeToolJob: Job? = null
    private val toolCancelFlag = AtomicBoolean(false)

    init {
        refreshToolStatuses()
        refreshLibrary()
    }

    fun refreshToolStatuses() {
        viewModelScope.launch {
            val statuses = repo.nativeTools.checkToolStatuses()
            _ui.value = _ui.value.copy(toolStatuses = statuses)
        }
    }

    // ── #8 Built-in Library Tab ──────────────────────────────────────────────────

    fun refreshLibrary() {
        viewModelScope.launch {
            _libraryLoading.value = true
            _libraryItems.value = MediaLibraryManager.listMediaFiles(getApplication())
            _libraryLoading.value = false
        }
    }

    fun renameLibraryItem(item: LibraryMediaItem, newName: String, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = MediaLibraryManager.renameMedia(getApplication(), item, newName)
            if (ok) refreshLibrary()
            onDone(ok)
        }
    }

    fun deleteLibraryItem(item: LibraryMediaItem, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = MediaLibraryManager.deleteMedia(getApplication(), item)
            if (ok) refreshLibrary()
            onDone(ok)
        }
    }

    // ── Downloader Form & Duplicate Check ────────────────────────────────────────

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
        val c = v.coerceIn(1, 24)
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

    fun toggleWifiOnly(enabled: Boolean) {
        repo.wifiOnlyMode = enabled
        _ui.value = _ui.value.copy(
            wifiOnlyMode = repo.wifiOnlyMode,
            networkBoostMode = repo.networkBoostMode
        )
    }

    fun updateNetworkBoostMode(mode: NetworkBoostMode) {
        if (mode.usesCellular && repo.wifiOnlyMode) {
            repo.wifiOnlyMode = false
        }
        repo.networkBoostMode = mode
        _ui.value = _ui.value.copy(
            networkBoostMode = repo.networkBoostMode,
            wifiOnlyMode = repo.wifiOnlyMode
        )
    }

    fun wakeAndTestBoostLinks() {
        repo.multiNetwork.pulsePreviewLease(durationMs = 40_000L)
        repo.multiNetwork.publishSnapshot(wifiOnlyMode = repo.wifiOnlyMode)
    }

    fun toggleMultiTcpHttp1(enabled: Boolean) {
        repo.multiTcpHttp1 = enabled
        _ui.value = _ui.value.copy(multiTcpHttp1 = enabled)
    }

    fun updateDnsMode(mode: DnsMode) {
        repo.dnsMode = mode
        _ui.value = _ui.value.copy(dnsMode = mode)
    }

    fun updateMaxConcurrentJobs(count: Int) {
        val clamped = count.coerceIn(1, 3)
        repo.maxConcurrentJobs = clamped
        _ui.value = _ui.value.copy(maxConcurrentJobs = clamped)
    }

    fun updatePresetRules(rules: TrackPresetRules) {
        _ui.value = _ui.value.copy(presetRules = rules)
        prefs.edit()
            .putInt("preset_max_height", rules.maxVideoHeight)
            .putBoolean("preset_audio_only", rules.audioOnly)
            .putString("preset_audio_langs", rules.preferredAudioLangs)
            .putString("preset_sub_langs", rules.preferredSubLangs)
            .apply()
    }

    fun applyPresetToCurrentStreams() {
        val probed = _ui.value.probed ?: return
        val (vidIdx, audSet, subSet) = _ui.value.presetRules.applyTo(probed)
        _ui.value = _ui.value.copy(
            selectedVideoIndex = vidIdx,
            selectedAudioIndices = audSet,
            selectedSubIndices = subSet,
            statusMessage = "Applied preset: ${_ui.value.presetRules.summary()}",
            isStatusError = false
        )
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
                val rules = _ui.value.presetRules
                val hasCustomPreset = rules.maxVideoHeight > 0 || rules.audioOnly ||
                    rules.preferredAudioLangs.isNotBlank() || rules.preferredSubLangs.isNotBlank()
                val (vidIdx, audSet, subSet) = if (hasCustomPreset) {
                    rules.applyTo(res)
                } else {
                    Triple(
                        if (res.videos.isNotEmpty()) 0 else -1,
                        if (res.audios.isNotEmpty()) setOf(0) else emptySet(),
                        res.subtitles.indices.toSet()
                    )
                }
                val firstTrack = res.videos.getOrNull(vidIdx)
                    ?: res.videos.firstOrNull()
                    ?: res.audios.firstOrNull()
                    ?: res.subtitles.firstOrNull()
                _ui.value = _ui.value.copy(
                    isProbing = false,
                    probed = res,
                    selectedVideoIndex = vidIdx,
                    selectedAudioIndices = audSet,
                    selectedSubIndices = subSet,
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
            autoStart = autoStart,
            autoCompress = state.autoCompress,
            compressPresetId = state.autoCompressConfig.presetId.name,
            compressConfigJson = state.autoCompressConfig.toJson()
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

    fun updateAutoCompress(enabled: Boolean) {
        repo.autoCompressDefault = enabled
        _ui.value = _ui.value.copy(autoCompress = enabled)
    }

    fun updateAutoCompressConfig(config: SmartCompressConfig) {
        repo.saveDefaultCompressConfig(config)
        _ui.value = _ui.value.copy(autoCompressConfig = config)
    }

    fun dismissDuplicateConfirm() {
        _ui.value = _ui.value.copy(pendingDuplicateConfirm = null)
    }

    // ── #7 Batch / Multi-Episode Import ──────────────────────────────────────────

    fun updateBatchDraft(transform: (BatchDraftState) -> BatchDraftState) {
        val next = transform(_batchDraft.value)
        _batchDraft.value = next
        prefs.edit()
            .putString("batch_draft_text", next.rawText)
            .putString("batch_title_prefix", next.titlePrefix)
            .putString("batch_start_num", next.startNumText)
            .putString("batch_mux_format", next.muxFormat)
            .putBoolean("batch_skip_duplicates", next.skipDuplicates)
            .putBoolean("batch_auto_start", next.autoStart)
            .putString("batch_custom_names", next.customNamesToJson())
            .apply()
    }

    fun resetBatchState() {
        batchJob?.cancel()
        _batchState.value = BatchImportState()
    }

    fun runBatchImport(
        rawInput: String,
        titlePrefix: String,
        startNumber: Int,
        muxFormat: String,
        rules: TrackPresetRules,
        skipDuplicates: Boolean,
        autoStart: Boolean,
        customNames: Map<Int, String> = emptyMap()
    ) {
        val entries = BatchCommandSplitter.parseBatchEntries(rawInput)
        if (entries.isEmpty()) {
            _batchState.value = BatchImportState(statusLine = "No valid URLs or commands detected.")
            return
        }
        updatePresetRules(rules)
        updateBatchDraft {
            it.copy(
                rawText = rawInput,
                titlePrefix = titlePrefix,
                startNumText = startNumber.coerceAtLeast(1).toString(),
                muxFormat = muxFormat,
                skipDuplicates = skipDuplicates,
                autoStart = autoStart,
                customNames = customNames
            )
        }
        batchJob?.cancel()
        batchJob = viewModelScope.launch {
            var added = 0
            var totalSubsQueued = 0
            var skipped = 0
            var failed = 0
            val defaultState = _ui.value
            val chosenMuxFmt = if (muxFormat.equals("mp4", ignoreCase = true)) "mp4" else "mkv"

            _batchState.value = BatchImportState(
                running = true,
                total = entries.size,
                statusLine = "Starting batch import of ${entries.size} item(s)..."
            )

            entries.forEachIndexed { idx, entry ->
                val epNum = startNumber + idx
                val parsed = entry.parsed
                val url = parsed.url
                val fallbackName = if (titlePrefix.isNotBlank()) {
                    "$titlePrefix${String.format("%02d", epNum)}"
                } else {
                    "Episode_${String.format("%02d", epNum)}"
                }
                val saveName = customNames[idx]?.trim()?.ifBlank { null }
                    ?: entry.detectedName().ifBlank { fallbackName }
                val muxFmt = parsed.muxFormat.ifBlank { chosenMuxFmt }

                _batchState.value = _batchState.value.copy(
                    processed = idx,
                    statusLine = "[${idx + 1}/${entries.size}] Probing $saveName..."
                )

                if (skipDuplicates && repo.findDuplicate(url, saveName, muxFmt) != null) {
                    skipped++
                    _batchState.value = _batchState.value.copy(
                        processed = idx + 1,
                        skippedDuplicates = skipped,
                        statusLine = "[${idx + 1}/${entries.size}] Skipped duplicate: $saveName"
                    )
                    return@forEachIndexed
                }

                try {
                    val probed = repo.fetcher.probeStreams(url, parsed.headers)
                    val (vidIdx, audSet, subSet) = rules.applyTo(probed)
                    val selVid = if (vidIdx >= 0) probed.videos.getOrNull(vidIdx) else null
                    val selAuds = audSet.sorted().mapNotNull { probed.audios.getOrNull(it) }
                    val selSubs = subSet.sorted().mapNotNull { probed.subtitles.getOrNull(it) }

                    repo.enqueue(
                        sourceUrl = url,
                        headers = parsed.headers,
                        keys = parsed.keys,
                        saveName = saveName,
                        muxFormat = muxFmt,
                        autoMux = defaultState.autoMux,
                        threadCount = parsed.threadCount ?: defaultState.threadCount,
                        retryCount = parsed.retryCount ?: defaultState.retryCount,
                        probed = probed,
                        selectedVideo = selVid,
                        selectedAudios = selAuds,
                        selectedSubtitles = selSubs,
                        autoStart = autoStart,
                        autoCompress = defaultState.autoCompress,
                        compressPresetId = defaultState.autoCompressConfig.presetId.name,
                        compressConfigJson = defaultState.autoCompressConfig.toJson()
                    )
                    added++
                    totalSubsQueued += selSubs.size
                    _batchState.value = _batchState.value.copy(
                        processed = idx + 1,
                        added = added,
                        totalSubtitlesQueued = totalSubsQueued,
                        skippedDuplicates = skipped,
                        failed = failed,
                        statusLine = "[${idx + 1}/${entries.size}] Queued $saveName (${selAuds.size} audio, ${selSubs.size} sub(s)) -> ${muxFmt.uppercase()}"
                    )
                } catch (_: Exception) {
                    failed++
                    _batchState.value = _batchState.value.copy(
                        processed = idx + 1,
                        added = added,
                        totalSubtitlesQueued = totalSubsQueued,
                        skippedDuplicates = skipped,
                        failed = failed
                    )
                }
            }

            if (added > 0 && failed == 0) {
                // Advance start number & clear pasted draft + custom names now that everything queued cleanly
                updateBatchDraft {
                    it.copy(
                        rawText = "",
                        customNames = emptyMap(),
                        startNumText = (startNumber + entries.size).toString()
                    )
                }
            }

            _ui.value = _ui.value.copy(historyCount = repo.history.count())
            _batchState.value = _batchState.value.copy(
                running = false,
                summaryDone = true,
                statusLine = "Done! Queued $added ($totalSubsQueued sub track(s)) • Skipped $skipped duplicate(s) • Failed $failed"
            )
        }
    }

    // ── #5 Standalone FFmpeg & mp4decrypt Tools + Smart Compress ─────────────────

    fun preloadLibraryItemForCompress(item: LibraryMediaItem) {
        _toolsState.value = _toolsState.value.copy(
            preloadedLibraryItem = item,
            previewResult = null,
            statusMessage = "Loaded from Library: ${item.name}",
            isError = false
        )
    }

    fun clearPreloadedLibraryItem() {
        _toolsState.value = _toolsState.value.copy(preloadedLibraryItem = null)
    }

    private fun launchTool(title: String, block: suspend ((String) -> Unit, () -> Boolean) -> ToolRunResult) {
        if (_toolsState.value.running) return
        toolCancelFlag.set(false)
        val keepPreloaded = _toolsState.value.preloadedLibraryItem
        val keepPreview = _toolsState.value.previewResult
        _toolsState.value = ToolsUiState(
            running = true,
            activeTool = title,
            statusMessage = "Running $title...",
            logs = listOf("--- Starting $title ---"),
            preloadedLibraryItem = keepPreloaded,
            previewResult = keepPreview
        )
        activeToolJob = viewModelScope.launch {
            val result = block(
                { line ->
                    val nextLogs = (_toolsState.value.logs + line).takeLast(300)
                    _toolsState.value = _toolsState.value.copy(logs = nextLogs)
                },
                { toolCancelFlag.get() }
            )
            _toolsState.value = _toolsState.value.copy(
                running = false,
                progress = if (result.success) 100f else 0f,
                progressDetail = "",
                statusMessage = result.message,
                isError = !result.success,
                lastOutputPath = result.outputPath,
                lastOutputUri = result.outputUri
            )
            if (result.success && result.outputPath.isNotBlank()) {
                refreshLibrary()
            }
        }
    }

    fun runToolPreviewSample(inputUri: Uri, config: SmartCompressConfig, startTimeInput: String = "") {
        if (_toolsState.value.running) return
        toolCancelFlag.set(false)
        val keepPreloaded = _toolsState.value.preloadedLibraryItem
        val startNote = startTimeInput.trim().ifBlank { "Auto 35%" }
        _toolsState.value = ToolsUiState(
            running = true,
            activeTool = "10s Sample Preview",
            statusMessage = "Encoding 10-second quality & size preview (@ $startNote)...",
            logs = listOf("--- Starting 10s Sample Preview (${config.summary()} @ $startNote) ---"),
            preloadedLibraryItem = keepPreloaded,
            previewResult = null
        )
        activeToolJob = viewModelScope.launch {
            val res = repo.toolsRunner.runPreviewSample(
                inputUri = inputUri,
                config = config,
                startTimeInput = startTimeInput,
                onLog = { line ->
                    val nextLogs = (_toolsState.value.logs + line).takeLast(300)
                    _toolsState.value = _toolsState.value.copy(logs = nextLogs)
                },
                isCanceled = { toolCancelFlag.get() }
            )
            _toolsState.value = _toolsState.value.copy(
                running = false,
                statusMessage = res.message,
                isError = !res.success,
                previewResult = if (res.success) res else null
            )
        }
    }

    fun saveCurrentPreviewSample() {
        val current = _toolsState.value.previewResult ?: return
        if (_toolsState.value.running) return
        viewModelScope.launch {
            _toolsState.value = _toolsState.value.copy(running = true, statusMessage = "Saving 10s sample to Downloads/MediaToolkit...")
            val res = repo.toolsRunner.savePreviewSampleToDownloads(
                preview = current,
                onLog = { line ->
                    val nextLogs = (_toolsState.value.logs + line).takeLast(300)
                    _toolsState.value = _toolsState.value.copy(logs = nextLogs)
                }
            )
            _toolsState.value = _toolsState.value.copy(
                running = false,
                statusMessage = res.message,
                isError = !res.success,
                lastOutputPath = if (res.success) res.outputPath else _toolsState.value.lastOutputPath,
                lastOutputUri = if (res.success) res.outputUri else _toolsState.value.lastOutputUri,
                previewResult = if (res.success) {
                    current.copy(savedPath = res.outputPath, savedUri = res.outputUri)
                } else current
            )
            if (res.success) refreshLibrary()
        }
    }

    fun saveOriginalComparisonSample(inputUri: Uri) {
        val current = _toolsState.value.previewResult ?: return
        if (_toolsState.value.running) return
        toolCancelFlag.set(false)
        viewModelScope.launch {
            _toolsState.value = _toolsState.value.copy(running = true, statusMessage = "Saving matching Original 10s clip for comparison...")
            val res = repo.toolsRunner.saveOriginalSampleClipToDownloads(
                inputUri = inputUri,
                startSec = current.startSec,
                durationSec = current.durationSec,
                sourceName = current.sourceName,
                onLog = { line ->
                    val nextLogs = (_toolsState.value.logs + line).takeLast(300)
                    _toolsState.value = _toolsState.value.copy(logs = nextLogs)
                },
                isCanceled = { toolCancelFlag.get() }
            )
            _toolsState.value = _toolsState.value.copy(
                running = false,
                statusMessage = res.message,
                isError = !res.success,
                lastOutputPath = if (res.success) res.outputPath else _toolsState.value.lastOutputPath,
                lastOutputUri = if (res.success) res.outputUri else _toolsState.value.lastOutputUri,
                previewResult = if (res.success) {
                    current.copy(savedOriginalPath = res.outputPath, savedOriginalUri = res.outputUri)
                } else current
            )
            if (res.success) refreshLibrary()
        }
    }

    fun runToolSmartCompress(
        inputUri: Uri,
        config: SmartCompressConfig,
        outputName: String,
        originalLibraryItem: LibraryMediaItem?
    ) {
        if (_toolsState.value.running) return
        toolCancelFlag.set(false)
        val title = outputName.ifBlank { "Smart Compress" }
        _toolsState.value = ToolsUiState(
            running = true,
            activeTool = "Smart Compress (${config.summary()})",
            progress = 0f,
            progressDetail = "Staging file & probing streams...",
            statusMessage = "Running Smart Compress in background (screen-off safe)...",
            logs = listOf("--- Starting Smart Compress (${config.summary()}) ---"),
            preloadedLibraryItem = originalLibraryItem,
            previewResult = _toolsState.value.previewResult
        )

        repo.beginToolEncodeForeground(
            title = "Compressing: $title",
            detail = "Staging file & starting FFmpeg...",
            onCancel = { cancelActiveTool() }
        )

        activeToolJob = viewModelScope.launch {
            var lastNotifEmit = 0L
            val result = repo.toolsRunner.runSmartCompress(
                inputUri = inputUri,
                config = config,
                outputBaseName = outputName,
                originalLibraryItem = originalLibraryItem,
                onLog = { line ->
                    val nextLogs = (_toolsState.value.logs + line).takeLast(300)
                    _toolsState.value = _toolsState.value.copy(logs = nextLogs)
                },
                onProgress = { upd ->
                    val summary = upd.summaryLine()
                    _toolsState.value = _toolsState.value.copy(
                        progress = upd.percent,
                        progressDetail = summary
                    )
                    val now = System.currentTimeMillis()
                    if (now - lastNotifEmit >= 650L) {
                        lastNotifEmit = now
                        repo.updateToolEncodeForeground(
                            title = "Compressing: $title",
                            detail = summary.ifBlank { "Encoding..." },
                            progress = upd.percent.toInt()
                        )
                    }
                },
                isCanceled = { toolCancelFlag.get() }
            )

            repo.endToolEncodeForeground(result, title)
            _toolsState.value = _toolsState.value.copy(
                running = false,
                progress = if (result.success) 100f else 0f,
                progressDetail = "",
                statusMessage = result.message,
                isError = !result.success,
                lastOutputPath = result.outputPath,
                lastOutputUri = result.outputUri,
                preloadedLibraryItem = if (result.success && config.deleteOriginalAfterVerified) null else originalLibraryItem
            )
            if (result.success) {
                refreshLibrary()
            }
        }
    }

    fun cancelActiveTool() {
        toolCancelFlag.set(true)
        activeToolJob?.cancel()
        repo.endToolEncodeForeground(ToolRunResult(false, "Canceled"), "Smart Compress")
        _toolsState.value = _toolsState.value.copy(
            running = false,
            progress = 0f,
            progressDetail = "",
            statusMessage = "Canceled.",
            isError = true
        )
    }

    fun clearToolLogs() {
        _toolsState.value = _toolsState.value.copy(
            logs = emptyList(),
            statusMessage = "",
            progressDetail = "",
            isError = false
        )
    }

    fun runToolRemux(videoUri: Uri, audioUri: Uri?, subUri: Uri?, outputName: String, format: String) {
        launchTool("Remux ($format)") { onLog, isCanceled ->
            repo.toolsRunner.runRemux(videoUri, audioUri, subUri, outputName, format, onLog, isCanceled)
        }
    }

    fun runToolTrim(inputUri: Uri, startTime: String, endTime: String, reencode: Boolean, outputName: String) {
        launchTool("Trim / Cut") { onLog, isCanceled ->
            repo.toolsRunner.runTrim(inputUri, startTime, endTime, reencode, outputName, onLog, isCanceled)
        }
    }

    fun runToolExtractAudio(inputUri: Uri, mode: String, outputName: String) {
        launchTool("Extract Audio") { onLog, isCanceled ->
            repo.toolsRunner.runExtractAudio(inputUri, mode, outputName, onLog, isCanceled)
        }
    }

    fun runToolDecrypt(inputUri: Uri, keysText: String, outputName: String) {
        launchTool("mp4decrypt") { onLog, isCanceled ->
            repo.toolsRunner.runLocalDecrypt(inputUri, keysText, outputName, onLog, isCanceled)
        }
    }

    fun runToolInspect(inputUri: Uri) {
        launchTool("Inspect Media") { onLog, isCanceled ->
            repo.toolsRunner.runInspect(inputUri, onLog, isCanceled)
        }
    }

    // ── #2 One-Tap Redacted Send Log ─────────────────────────────────────────────

    private fun deviceSummary(): String =
        "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})"

    fun openSendJobLog(job: DownloadJobState) {
        val report = LogSharer.buildJobDiagnosticReport(job, BuildConfig.VERSION_NAME, deviceSummary())
        _sendLogState.value = SendLogDialogState(
            visible = true,
            title = "Send Log — ${job.title}",
            reportText = report
        )
    }

    fun openSendToolsLog() {
        val ts = _toolsState.value
        val report = LogSharer.buildToolsDiagnosticReport(
            ts.activeTool.ifBlank { "FFmpeg / mp4decrypt Tool" },
            ts.logs,
            BuildConfig.VERSION_NAME,
            deviceSummary()
        )
        _sendLogState.value = SendLogDialogState(
            visible = true,
            title = "Send Tools Log",
            reportText = report
        )
    }

    fun uploadCurrentLog() {
        val text = _sendLogState.value.reportText
        if (text.isBlank()) return
        _sendLogState.value = _sendLogState.value.copy(uploading = true, error = "", uploadedUrl = "")
        viewModelScope.launch {
            try {
                val url = LogSharer.uploadLog(text)
                _sendLogState.value = _sendLogState.value.copy(uploading = false, uploadedUrl = url)
            } catch (e: Exception) {
                _sendLogState.value = _sendLogState.value.copy(
                    uploading = false,
                    error = e.message ?: "Upload failed"
                )
            }
        }
    }

    fun closeSendLogDialog() {
        _sendLogState.value = SendLogDialogState(visible = false)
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
