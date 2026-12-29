package com.mediatoolkit.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mediatoolkit.android.BuildConfig
import com.mediatoolkit.android.core.AppUpdater
import com.mediatoolkit.android.core.CompressPresetId
import com.mediatoolkit.android.core.DnsMode
import com.mediatoolkit.android.core.DownloadJobState
import com.mediatoolkit.android.core.FormatUtils
import com.mediatoolkit.android.core.JobStatus
import com.mediatoolkit.android.core.NetworkBoostMode
import com.mediatoolkit.android.core.StreamProbeResult
import com.mediatoolkit.android.core.TrackKind
import com.mediatoolkit.android.core.compactUrlForDisplay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaToolkitApp(viewModel: MainViewModel) {
    val ui by viewModel.ui.collectAsState()
    val jobs by viewModel.jobs.collectAsState()
    val updateState by viewModel.updateState.collectAsState()
    val sendLogState by viewModel.sendLogState.collectAsState()
    var currentTab by remember { mutableIntStateOf(0) }
    var showBatchModal by remember { mutableStateOf(false) }
    val activeCount = jobs.count { it.status == JobStatus.RUNNING || it.status == JobStatus.QUEUED }

    MediaToolkitTheme(darkTheme = ui.darkTheme) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("MediaToolkit", fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
                            Text(
                                "v${BuildConfig.VERSION_NAME} • HLS/DASH • mp4decrypt • FFmpeg",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    actions = {
                        TextButton(onClick = { viewModel.openUpdateDialog() }) {
                            Icon(Icons.Default.SystemUpdate, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Update", fontWeight = FontWeight.SemiBold)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )
            },
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    NavigationBarItem(
                        selected = currentTab == 0,
                        onClick = { currentTab = 0 },
                        icon = { Icon(Icons.Default.Download, contentDescription = "Download") },
                        label = { Text("Download", fontSize = 10.sp) }
                    )
                    NavigationBarItem(
                        selected = currentTab == 1,
                        onClick = { currentTab = 1 },
                        icon = {
                            BadgedBox(
                                badge = {
                                    if (activeCount > 0) Badge { Text("$activeCount") }
                                }
                            ) {
                                Icon(Icons.Default.List, contentDescription = "Queue")
                            }
                        },
                        label = { Text("Queue", fontSize = 10.sp) }
                    )
                    NavigationBarItem(
                        selected = currentTab == 2,
                        onClick = { currentTab = 2 },
                        icon = { Icon(Icons.Default.VideoLibrary, contentDescription = "Library") },
                        label = { Text("Library", fontSize = 10.sp) }
                    )
                    NavigationBarItem(
                        selected = currentTab == 3,
                        onClick = { currentTab = 3 },
                        icon = { Icon(Icons.Default.Build, contentDescription = "Tools") },
                        label = { Text("Tools", fontSize = 10.sp) }
                    )
                    NavigationBarItem(
                        selected = currentTab == 4,
                        onClick = { currentTab = 4 },
                        icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                        label = { Text("Settings", fontSize = 10.sp) }
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when (currentTab) {
                    0 -> DownloadScreen(
                        ui = ui,
                        viewModel = viewModel,
                        onOpenQueue = { currentTab = 1 },
                        onOpenBatch = { showBatchModal = true }
                    )
                    1 -> QueueScreen(jobs = jobs, viewModel = viewModel)
                    2 -> LibraryScreen(
                        viewModel = viewModel,
                        onCompressItem = { item ->
                            viewModel.preloadLibraryItemForCompress(item)
                            currentTab = 3
                        }
                    )
                    3 -> ToolsScreen(viewModel = viewModel)
                    4 -> SettingsScreen(ui = ui, viewModel = viewModel)
                }
            }
        }

        // #10 In-App APK Updater Dialog
        if (updateState.visible) {
            UpdateAppDialog(
                state = updateState,
                viewModel = viewModel
            )
        }

        // #7 Batch / Multi-Episode Import Modal
        if (showBatchModal) {
            BatchImportModal(
                viewModel = viewModel,
                onDismiss = { showBatchModal = false },
                onOpenQueue = { currentTab = 1 }
            )
        }

        // #2 One-Tap Redacted Send Log Dialog
        if (sendLogState.visible) {
            SendLogDialog(
                state = sendLogState,
                onUpload = { viewModel.uploadCurrentLog() },
                onDismiss = { viewModel.closeSendLogDialog() }
            )
        }
    }
}

@Composable
fun UpdateAppDialog(state: UpdateDialogState, viewModel: MainViewModel) {
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = { if (!state.downloading) viewModel.closeUpdateDialog() },
        title = { Text("App Update", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Installed: v${BuildConfig.VERSION_NAME}",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                when {
                    state.checking -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text("Checking GitHub Releases...")
                        }
                    }
                    state.error.isNotBlank() -> {
                        Text(state.error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                    }
                    state.info != null -> {
                        val info = state.info
                        Text(
                            if (info.updateAvailable) "New version available: ${info.latestTag}" else "You're up to date (${info.latestTag})",
                            fontWeight = FontWeight.SemiBold,
                            color = if (info.updateAvailable) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface
                        )
                        if (info.apkSizeBytes > 0L) {
                            Text(
                                "APK size: ${FormatUtils.formatBytes(info.apkSizeBytes)}",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (info.notes.isNotBlank()) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Text(
                                    info.notes.take(600),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 160.dp)
                                        .verticalScroll(rememberScrollState())
                                        .padding(10.dp),
                                    fontSize = 12.sp
                                )
                            }
                        }
                        if (state.downloading) {
                            LinearProgressIndicator(
                                progress = { (state.downloadProgress / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                "Downloading APK: ${FormatUtils.formatBytes(state.downloadedBytes)} / ${FormatUtils.formatBytes(state.totalBytes)}",
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            val info = state.info
            if (state.downloadedApk != null && !state.downloading) {
                Button(onClick = { AppUpdater.launchInstaller(context, state.downloadedApk) }) {
                    Text("Install APK")
                }
            } else if (info != null && !state.checking && !state.downloading) {
                Button(onClick = { viewModel.downloadAndInstallUpdate(context) }) {
                    Text(if (info.updateAvailable) "Download & Install" else "Reinstall ${info.latestTag}")
                }
            }
        },
        dismissButton = {
            if (!state.downloading) {
                TextButton(onClick = { viewModel.closeUpdateDialog() }) { Text("Close") }
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadScreen(
    ui: DownloaderUiState,
    viewModel: MainViewModel,
    onOpenQueue: () -> Unit,
    onOpenBatch: () -> Unit
) {
    val context = LocalContext.current
    var showAdvanced by remember { mutableStateOf(false) }

    // #6 Duplicate confirmation dialog before adding a duplicate download
    ui.pendingDuplicateConfirm?.let { dup ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissDuplicateConfirm() },
            icon = { Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Already Added Before", fontWeight = FontWeight.Bold) },
            text = { Text(dup.dialogText(), fontSize = 13.sp) },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (dup.jobId.isNotBlank()) {
                        OutlinedButton(
                            onClick = {
                                viewModel.dismissDuplicateConfirm()
                                onOpenQueue()
                            }
                        ) {
                            Text("View Existing")
                        }
                    }
                    Button(
                        onClick = {
                            val ok = viewModel.submitDownload(
                                autoStart = ui.pendingAutoStart,
                                bypassDuplicateCheck = true
                            )
                            if (ok && ui.pendingAutoStart) onOpenQueue()
                        }
                    ) {
                        Text("Add Anyway")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissDuplicateConfirm() }) {
                    Text("Don't Add")
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Card 1: Source URL / Command
        SectionCard(title = "Stream Link or Command") {
            OutlinedTextField(
                value = ui.sourceInput,
                onValueChange = { viewModel.onSourceChanged(it) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Paste .m3u8 / .mpd link or full N_m3u8DL-RE / curl command...", fontSize = 13.sp) },
                maxLines = 4
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                        if (clip.isNotBlank()) viewModel.onSourceChanged(clip)
                    }
                ) {
                    Icon(Icons.Default.ContentPaste, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Paste")
                }
                OutlinedButton(onClick = { viewModel.clearForm() }) {
                    Icon(Icons.Default.Clear, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Clear")
                }
                OutlinedButton(onClick = onOpenBatch) {
                    Icon(Icons.Default.PlaylistAdd, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Batch")
                }
                Button(
                    onClick = { viewModel.loadStreams() },
                    enabled = !ui.isProbing
                ) {
                    if (ui.isProbing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Loading...")
                    } else {
                        Text("Load Streams")
                    }
                }
            }

            if (ui.statusMessage.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (ui.isStatusError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = ui.statusMessage,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (ui.isStatusError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }

            // #6 Live Duplicate Warning Banner
            ui.duplicateMatch?.let { dup ->
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = dup.bannerText(),
                            modifier = Modifier.weight(1f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        if (dup.jobId.isNotBlank()) {
                            Spacer(Modifier.width(6.dp))
                            TextButton(onClick = onOpenQueue) {
                                Text("View", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onErrorContainer)
                            }
                        }
                    }
                }
            }
        }

        // Card 2: Full-Width Tabbed Stream Picker
        ui.probed?.let { probe ->
            StreamPickerCard(probe = probe, ui = ui, viewModel = viewModel)
        }

        // Card 3: Output & Decryption
        SectionCard(title = "Output & Decryption") {
            OutlinedTextField(
                value = ui.saveName,
                onValueChange = { viewModel.updateSaveName(it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Save As (filename)") },
                placeholder = { Text("Auto-named if blank") },
                singleLine = true
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Format:", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FilterChip(
                    selected = ui.muxFormat == "mp4",
                    onClick = { viewModel.updateMuxFormat("mp4") },
                    label = { Text("MP4") }
                )
                FilterChip(
                    selected = ui.muxFormat == "mkv",
                    onClick = { viewModel.updateMuxFormat("mkv") },
                    label = { Text("MKV") }
                )
                Spacer(Modifier.weight(1f))
                Text("Auto-Mux", fontSize = 13.sp)
                Switch(checked = ui.autoMux, onCheckedChange = { viewModel.updateAutoMux(it) })
            }
            Spacer(Modifier.height(6.dp))
            var showCompressDialog by remember { mutableStateOf(false) }
            if (showCompressDialog) {
                CompressOptionsDialog(
                    initialConfig = ui.autoCompressConfig,
                    onSave = { cfg ->
                        viewModel.updateAutoCompressConfig(cfg)
                        showCompressDialog = false
                    },
                    onDismiss = { showCompressDialog = false }
                )
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (ui.autoCompress) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Auto-Compress After Download", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (ui.autoCompress) ui.autoCompressConfig.summary()
                                else "Off — saves lossless muxed file",
                                fontSize = 11.sp,
                                color = if (ui.autoCompress) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = ui.autoCompress, onCheckedChange = { viewModel.updateAutoCompress(it) })
                    }

                    if (ui.autoCompress) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            listOf(
                                CompressPresetId.HW_HEVC_HQ,
                                CompressPresetId.HW_HEVC_FAST,
                                CompressPresetId.HEVC_10BIT_CINEMA
                            ).forEach { preset ->
                                FilterChip(
                                    selected = ui.autoCompressConfig.presetId == preset,
                                    onClick = { viewModel.updateAutoCompressConfig(com.mediatoolkit.android.core.SmartCompressConfig.fromPreset(preset)) },
                                    label = { Text(preset.label, fontSize = 11.sp) }
                                )
                            }
                            OutlinedButton(onClick = { showCompressDialog = true }) {
                                Icon(Icons.Default.Tune, null, Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    if (ui.autoCompressConfig.presetId == CompressPresetId.CUSTOM) "Edit Custom"
                                    else "All / Custom...",
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = ui.keysText,
                onValueChange = { viewModel.updateKeysText(it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Decryption Key(s) (Optional)") },
                placeholder = { Text("KID:KEY (one per line, auto-filled from --key)") },
                maxLines = 3
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { viewModel.submitDownload(autoStart = false) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Add to Queue")
                }
                Button(
                    onClick = {
                        if (viewModel.submitDownload(autoStart = true)) {
                            onOpenQueue()
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Download, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Download Now")
                }
            }
        }

        // Card 4: Expandable Advanced Options
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showAdvanced = !showAdvanced },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val hdrCount = ui.headersText.lines().count { it.isNotBlank() }
                    Text(
                        "Advanced Options (Headers: $hdrCount, Threads: ${ui.threadCount})",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        if (showAdvanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null
                    )
                }
                if (showAdvanced) {
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = ui.headersText,
                        onValueChange = { viewModel.updateHeadersText(it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("HTTP Headers (Key: Value per line)") },
                        placeholder = { Text("Referer: https://...\nOrigin: https://...") },
                        minLines = 3,
                        maxLines = 6
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("Parallel Download Threads: ${ui.threadCount}", fontSize = 13.sp)
                    Slider(
                        value = ui.threadCount.toFloat(),
                        onValueChange = { viewModel.updateThreadCount(it.toInt()) },
                        valueRange = 1f..16f,
                        steps = 14
                    )
                    Text("Segment Retries: ${ui.retryCount}", fontSize = 13.sp)
                    Slider(
                        value = ui.retryCount.toFloat(),
                        onValueChange = { viewModel.updateRetryCount(it.toInt()) },
                        valueRange = 0f..10f,
                        steps = 9
                    )
                }
            }
        }
    }
}

@Composable
fun StreamPickerCard(
    probe: StreamProbeResult,
    ui: DownloaderUiState,
    viewModel: MainViewModel
) {
    var activeTab by remember { mutableIntStateOf(0) }
    var audioSearch by remember { mutableStateOf("") }
    var subSearch by remember { mutableStateOf("") }

    SectionCard(title = "Available Qualities, Audio & Subtitles (${probe.totalCount})") {
        val vidLabel = if (ui.selectedVideoIndex >= 0) {
            probe.videos.getOrNull(ui.selectedVideoIndex)?.displayLabel() ?: "None"
        } else "Audio Only"
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.primaryContainer
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Selected — Video: $vidLabel  |  Audio: ${ui.selectedAudioIndices.size}/${probe.audios.size}  |  Subtitles: ${ui.selectedSubIndices.size}/${probe.subtitles.size}",
                    modifier = Modifier.weight(1f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                TextButton(onClick = { viewModel.applyPresetToCurrentStreams() }) {
                    Text("Apply Preset", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        TabRow(selectedTabIndex = activeTab) {
            Tab(selected = activeTab == 0, onClick = { activeTab = 0 }, text = { Text("Video (${probe.videos.size})", fontSize = 12.sp) })
            Tab(selected = activeTab == 1, onClick = { activeTab = 1 }, text = { Text("Audio (${ui.selectedAudioIndices.size}/${probe.audios.size})", fontSize = 12.sp) })
            Tab(selected = activeTab == 2, onClick = { activeTab = 2 }, text = { Text("Subs (${ui.selectedSubIndices.size}/${probe.subtitles.size})", fontSize = 12.sp) })
        }

        Spacer(Modifier.height(8.dp))

        when (activeTab) {
            0 -> {
                if (probe.videos.isEmpty()) {
                    Text("No separate video streams.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    probe.videos.forEachIndexed { idx, track ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.selectVideo(idx) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = ui.selectedVideoIndex == idx, onClick = { viewModel.selectVideo(idx) })
                            Text(text = track.displayLabel(), fontSize = 13.sp, modifier = Modifier.weight(1f))
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.selectVideo(-1) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = ui.selectedVideoIndex == -1, onClick = { viewModel.selectVideo(-1) })
                        Text("None (Audio / Subtitles Only)", fontSize = 13.sp)
                    }
                }
            }

            1 -> {
                if (probe.audios.isEmpty()) {
                    Text("Audio included in video / none separate.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    OutlinedTextField(
                        value = audioSearch,
                        onValueChange = { audioSearch = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Filter audio tracks (language, bitrate, channels)...", fontSize = 12.sp) },
                        singleLine = true
                    )
                    val filtered = probe.audios.mapIndexedNotNull { idx, tr ->
                        val q = audioSearch.trim().lowercase()
                        if (q.isEmpty() || tr.displayLabel().lowercase().contains(q) || tr.detailSummaryLine().lowercase().contains(q)) {
                            idx to tr
                        } else null
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = { viewModel.selectBestAudioOnly() }) { Text("Best Only") }
                        TextButton(onClick = { viewModel.setAllAudios(filtered.map { it.first }, true) }) { Text("All") }
                        TextButton(onClick = { viewModel.setAllAudios(filtered.map { it.first }, false) }) { Text("None") }
                    }
                    filtered.forEach { (idx, track) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.toggleAudio(idx) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = idx in ui.selectedAudioIndices, onCheckedChange = { viewModel.toggleAudio(idx) })
                            Text(text = track.displayLabel(), fontSize = 13.sp, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }

            2 -> {
                if (probe.subtitles.isEmpty()) {
                    Text("No subtitles in this manifest.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    OutlinedTextField(
                        value = subSearch,
                        onValueChange = { subSearch = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Filter subtitles (language, role, VTT/SRT)...", fontSize = 12.sp) },
                        singleLine = true
                    )
                    val filtered = probe.subtitles.mapIndexedNotNull { idx, tr ->
                        val q = subSearch.trim().lowercase()
                        if (q.isEmpty() || tr.displayLabel().lowercase().contains(q) || tr.detailSummaryLine().lowercase().contains(q)) {
                            idx to tr
                        } else null
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = { viewModel.setAllSubtitles(filtered.map { it.first }, true) }) { Text("All") }
                        TextButton(onClick = { viewModel.setAllSubtitles(filtered.map { it.first }, false) }) { Text("None") }
                    }
                    filtered.forEach { (idx, track) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.toggleSubtitle(idx) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = idx in ui.selectedSubIndices, onCheckedChange = { viewModel.toggleSubtitle(idx) })
                            Text(text = track.displayLabel(), fontSize = 13.sp, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        ui.inspectedTrack?.let { inspected ->
            Spacer(Modifier.height(8.dp))
            Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                Column(Modifier.fillMaxWidth().padding(10.dp)) {
                    Text("Track Details", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(2.dp))
                    Text(inspected.detailSummaryLine(), fontSize = 12.sp)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QueueScreen(jobs: List<DownloadJobState>, viewModel: MainViewModel) {
    val context = LocalContext.current

    // #4 Critical-phase confirmation state (action = "pause" | "cancel")
    var criticalPrompt by remember { mutableStateOf<Pair<DownloadJobState, String>?>(null) }
    // #4 Remove confirmation on unfinished jobs
    var removePromptJob by remember { mutableStateOf<DownloadJobState?>(null) }
    // #2 Edit Tracks modal job
    var editTracksJob by remember { mutableStateOf<DownloadJobState?>(null) }
    // #1 Update Link modal job
    var updateLinkJob by remember { mutableStateOf<DownloadJobState?>(null) }
    // Quick Rename modal job
    var renameJobTarget by remember { mutableStateOf<DownloadJobState?>(null) }
    var renameJobDraft by remember { mutableStateOf("") }

    // Quick Rename Dialog
    renameJobTarget?.let { job ->
        AlertDialog(
            onDismissRequest = { renameJobTarget = null },
            title = { Text("Rename Download", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val hint = job.sourceSummaryHint()
                    if (hint.isNotBlank()) {
                        Text(
                            text = hint,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedTextField(
                        value = renameJobDraft,
                        onValueChange = { renameJobDraft = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Output Name") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val clean = renameJobDraft.trim()
                        renameJobTarget = null
                        if (clean.isNotBlank()) {
                            val ok = viewModel.repo.renameJob(job.jobId, clean)
                            Toast.makeText(
                                context,
                                if (ok) "Renamed to $clean" else "Pause the download first to rename it",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    enabled = renameJobDraft.isNotBlank()
                ) { Text("Save Name") }
            },
            dismissButton = {
                TextButton(onClick = { renameJobTarget = null }) { Text("Cancel") }
            }
        )
    }

    // #4 Critical-Phase Warning Dialog (Decrypting / Merging / Muxing)
    criticalPrompt?.let { (job, action) ->
        val actionTitle = if (action == "pause") "Pause" else "Cancel"
        val phase = job.criticalPhaseLabel.ifBlank { "Finalizing" }
        AlertDialog(
            onDismissRequest = { criticalPrompt = null },
            icon = { Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.tertiary) },
            title = { Text("$phase In Progress — Protected", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "\"${job.title}\" is currently ${phase.lowercase()}.\n\n" +
                        "All segments are already downloaded. Waiting a moment lets ${phase.lowercase()} finish cleanly. " +
                        "If you ${actionTitle.lowercase()} now, saved segments are kept, but ${phase.lowercase()} will restart from 0%."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        criticalPrompt = null
                        if (action == "pause") viewModel.repo.pause(job.jobId) else viewModel.repo.cancel(job.jobId)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("$actionTitle Anyway")
                }
            },
            dismissButton = {
                TextButton(onClick = { criticalPrompt = null }) {
                    Text("Keep Running")
                }
            }
        )
    }

    // #4 Unfinished Job Remove Guard
    removePromptJob?.let { job ->
        AlertDialog(
            onDismissRequest = { removePromptJob = null },
            title = { Text("Remove Unfinished Download?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Remove \"${job.title}\" from the queue?\n\n" +
                        "It still has saved tracks/segments on disk so you can resume later. " +
                        "Choose whether to delete its temporary files."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        removePromptJob = null
                        viewModel.repo.remove(job.jobId, deleteWorkspace = true)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Remove & Delete Temp")
                }
            },
            dismissButton = {
                TextButton(onClick = { removePromptJob = null }) { Text("Keep in Queue") }
            }
        )
    }

    // #2 Edit Tracks Mid-Job Modal
    editTracksJob?.let { job ->
        EditTracksModal(
            job = job,
            viewModel = viewModel,
            onDismiss = { editTracksJob = null }
        )
    }

    // #1 Update Link & Resume Modal
    updateLinkJob?.let { job ->
        UpdateLinkModal(
            job = job,
            viewModel = viewModel,
            onDismiss = { updateLinkJob = null }
        )
    }

    if (jobs.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("No downloads yet", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Paste a stream link or command on the Download tab to get started.",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }

    val hasActiveOrQueued = jobs.any { it.status == JobStatus.RUNNING || it.status == JobStatus.QUEUED }
    val hasPaused = jobs.any { it.status == JobStatus.PAUSED }
    val hasFailed = jobs.any { it.status == JobStatus.FAILED || it.status == JobStatus.CANCELED }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // #4 Bulk Queue Actions Bar
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(
                onClick = { viewModel.repo.pauseAll() },
                enabled = hasActiveOrQueued
            ) {
                Icon(Icons.Default.Pause, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Pause All", fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = { viewModel.repo.resumeAll() },
                enabled = hasPaused
            ) {
                Icon(Icons.Default.PlayArrow, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Resume All", fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = { viewModel.repo.retryAllFailed() },
                enabled = hasFailed
            ) {
                Icon(Icons.Default.Refresh, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Retry Failed", fontSize = 12.sp)
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(jobs, key = { it.jobId }) { job ->
                QueueJobCard(
                    job = job,
                    onMoveUp = { viewModel.repo.moveJob(job.jobId, -1) },
                    onMoveDown = { viewModel.repo.moveJob(job.jobId, 1) },
                    onRename = {
                        renameJobDraft = job.saveName.ifBlank { job.title }
                        renameJobTarget = job
                    },
                    onPause = {
                        if (job.isCriticalPhase) criticalPrompt = job to "pause"
                        else viewModel.repo.pause(job.jobId)
                    },
                    onCancel = {
                        if (job.isCriticalPhase) criticalPrompt = job to "cancel"
                        else viewModel.repo.cancel(job.jobId)
                    },
                    onResume = { viewModel.repo.resume(job.jobId) },
                    onEditTracks = { editTracksJob = job },
                    onUpdateLink = { updateLinkJob = job },
                    onRemove = { removePromptJob = job },
                    onRemoveCompleted = { viewModel.repo.remove(job.jobId, deleteWorkspace = true) },
                    onSendLog = { viewModel.openSendJobLog(job) }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QueueJobCard(
    job: DownloadJobState,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRename: () -> Unit,
    onPause: () -> Unit,
    onCancel: () -> Unit,
    onResume: () -> Unit,
    onEditTracks: () -> Unit,
    onUpdateLink: () -> Unit,
    onRemove: () -> Unit,
    onRemoveCompleted: () -> Unit,
    onSendLog: () -> Unit
) {
    val context = LocalContext.current
    var showLogs by remember(job.jobId) { mutableStateOf(false) }
    var showLinkInfo by remember(job.jobId) { mutableStateOf(false) }
    val sourceHint = remember(job.sourceUrl, job.headers) { job.sourceSummaryHint() }
    val refererUrl = remember(job.headers) { job.refererUrl() }

    fun copyToClipboard(label: String, text: String, toastMsg: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, toastMsg, Toast.LENGTH_SHORT).show()
    }

    fun openInBrowser(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            context.startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(context, "Could not open URL in browser", Toast.LENGTH_SHORT).show()
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    job.title,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    modifier = Modifier.weight(1f)
                )
                if (job.status != JobStatus.RUNNING && job.status != JobStatus.COMPLETED) {
                    IconButton(onClick = onRename, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Edit, contentDescription = "Rename", modifier = Modifier.size(16.dp))
                    }
                }
                if (job.status == JobStatus.QUEUED || job.status == JobStatus.PAUSED) {
                    IconButton(onClick = onMoveUp, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move Up", modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onMoveDown, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move Down", modifier = Modifier.size(18.dp))
                    }
                }
                StatusChip(job.status, job.activePhase)
            }

            if (sourceHint.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showLinkInfo = !showLinkInfo },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        Icons.Default.Link,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = sourceHint,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        if (showLinkInfo) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = "Toggle Link Info",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (showLinkInfo) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (refererUrl.isNotBlank()) {
                            Text(
                                "Source Page (Referer)",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = refererUrl,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Button(onClick = { openInBrowser(refererUrl) }) {
                                    Icon(Icons.Default.OpenInBrowser, null, Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Open Page", fontSize = 12.sp)
                                }
                                OutlinedButton(onClick = {
                                    copyToClipboard("Source Page", refererUrl, "Copied source page URL")
                                }) {
                                    Icon(Icons.Default.ContentCopy, null, Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Copy Page", fontSize = 12.sp)
                                }
                            }
                            HorizontalDivider()
                        }

                        Text(
                            "Stream URL",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = job.sourceUrl,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(onClick = {
                                copyToClipboard("Stream URL", job.sourceUrl, "Copied stream URL")
                            }) {
                                Icon(Icons.Default.ContentCopy, null, Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Copy URL", fontSize = 12.sp)
                            }
                            if (job.createdAt.isNotBlank()) {
                                Text(
                                    "Added: ${job.createdAt} • ${job.muxFormat.uppercase()}",
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            LinearProgressIndicator(
                progress = { (job.progress / 100f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
            )

            // #7 Live Speed • Downloaded Size • ETA
            val metrics = job.speedMetricsText()
            if (metrics.isNotBlank()) {
                Text(
                    text = metrics,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
            if (job.boostStatusLine.isNotBlank()) {
                Text(
                    text = job.boostStatusLine,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            Text(
                job.trackSummaryText(),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.primary
            )

            Text(
                job.detail,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (job.status == JobStatus.RUNNING || job.status == JobStatus.QUEUED) {
                    OutlinedButton(onClick = onPause) {
                        Icon(Icons.Default.Pause, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Pause")
                    }
                    OutlinedButton(
                        onClick = onCancel,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) {
                        Icon(Icons.Default.Stop, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Cancel")
                    }
                } else if (job.status in listOf(JobStatus.PAUSED, JobStatus.FAILED, JobStatus.CANCELED)) {
                    Button(
                        onClick = onResume,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
                    ) {
                        Icon(Icons.Default.PlayArrow, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Resume")
                    }
                    OutlinedButton(onClick = onEditTracks) {
                        Icon(Icons.Default.Edit, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Edit Tracks")
                    }
                    OutlinedButton(onClick = onUpdateLink) {
                        Icon(Icons.Default.Link, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Update Link")
                    }
                    OutlinedButton(
                        onClick = onRemove,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) {
                        Icon(Icons.Default.Delete, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Remove")
                    }
                } else if (job.status == JobStatus.COMPLETED) {
                    if (job.outputUri.isNotBlank()) {
                        Button(onClick = {
                            try {
                                val intent = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(Uri.parse(job.outputUri), "video/*")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(intent, "Play Video"))
                            } catch (_: Exception) {
                                Toast.makeText(context, "Saved at ${job.outputPath}", Toast.LENGTH_LONG).show()
                            }
                        }) {
                            Icon(Icons.Default.PlayArrow, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Play")
                        }
                    }
                    OutlinedButton(onClick = onRemoveCompleted) {
                        Icon(Icons.Default.Delete, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Remove")
                    }
                }

                TextButton(onClick = { showLinkInfo = !showLinkInfo }) {
                    Icon(Icons.Default.Link, null, Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (showLinkInfo) "Hide Link" else "Link Info")
                }
                TextButton(onClick = { showLogs = !showLogs }) {
                    Text(if (showLogs) "Hide Logs" else "Logs (${job.logs.size})")
                }
                TextButton(onClick = onSendLog) {
                    Icon(Icons.Default.Send, null, Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Send Log")
                }
            }

            if (showLogs) {
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onSendLog) {
                        Icon(Icons.Default.Send, null, Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Upload / Share", fontSize = 12.sp)
                    }
                    TextButton(onClick = {
                        copyToClipboard("MediaToolkit Log", job.logs.joinToString("\n"), "Copied job log to clipboard")
                    }) {
                        Icon(Icons.Default.ContentCopy, null, Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Copy Log", fontSize = 12.sp)
                    }
                }
                Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.background) {
                    Text(
                        text = job.logs.takeLast(40).joinToString("\n").ifBlank { "(No log lines yet)" },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }
            }
        }
    }
}

@Composable
fun EditTracksModal(
    job: DownloadJobState,
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var probed by remember(job.jobId) { mutableStateOf(viewModel.repo.loadProbedStreams(job.jobId)) }
    var loading by remember { mutableStateOf(false) }
    var errMsg by remember { mutableStateOf("") }
    var saveName by remember(job.jobId) { mutableStateOf(job.saveName) }
    var muxFmt by remember(job.jobId) { mutableStateOf(job.muxFormat) }
    var activeTab by remember { mutableIntStateOf(0) }

    val existingKeys = remember(job.tracks) { job.tracks.map { it.matchKey }.toSet() }
    val savedKeys = remember(job.tracks) { job.tracks.filter { it.hasValidSavedFile() }.map { it.matchKey }.toSet() }

    var selVidIdx by remember(probed) {
        val p = probed
        mutableIntStateOf(
            if (p == null || p.videos.isEmpty()) -1
            else p.videos.indexOfFirst { it.stableMatchKey() in existingKeys }.let { if (it >= 0) it else 0 }
        )
    }
    var selAudIndices by remember(probed) {
        val p = probed
        mutableStateOf(
            if (p == null) emptySet()
            else p.audios.mapIndexedNotNull { idx, t -> if (t.stableMatchKey() in existingKeys) idx else null }.toSet()
        )
    }
    var selSubIndices by remember(probed) {
        val p = probed
        mutableStateOf(
            if (p == null) emptySet()
            else p.subtitles.mapIndexedNotNull { idx, t -> if (t.stableMatchKey() in existingKeys) idx else null }.toSet()
        )
    }

    fun reloadStreams() {
        loading = true
        errMsg = ""
        scope.launch {
            try {
                val res = viewModel.repo.fetcher.probeStreams(job.sourceUrl, job.headers)
                viewModel.repo.saveProbedStreams(job.jobId, res)
                probed = res
            } catch (e: Exception) {
                errMsg = "Could not reload streams: ${e.message}"
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(job.jobId) {
        if (probed == null) reloadStreams()
    }

    fun commit(autoResume: Boolean) {
        val p = probed ?: return
        val vid = if (selVidIdx >= 0) p.videos.getOrNull(selVidIdx) else null
        val auds = selAudIndices.sorted().mapNotNull { p.audios.getOrNull(it) }
        val subs = selSubIndices.sorted().mapNotNull { p.subtitles.getOrNull(it) }
        if (vid == null && auds.isEmpty() && subs.isEmpty()) {
            errMsg = "Select at least one Video, Audio, or Subtitle track."
            return
        }
        try {
            viewModel.repo.updateJobTracks(
                jobId = job.jobId,
                probed = p,
                selectedVideo = vid,
                selectedAudios = auds,
                selectedSubtitles = subs,
                saveName = saveName,
                muxFormat = muxFmt,
                autoResume = autoResume
            )
            Toast.makeText(context, if (autoResume) "Tracks updated & resuming!" else "Tracks updated!", Toast.LENGTH_SHORT).show()
            onDismiss()
        } catch (e: Exception) {
            errMsg = e.message ?: "Failed to save tracks"
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit Selected Tracks", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "Tracks marked '✓ Saved' are already on disk and will NOT be re-downloaded if kept.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = saveName,
                    onValueChange = { saveName = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Output Name") },
                    singleLine = true
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(selected = muxFmt == "mp4", onClick = { muxFmt = "mp4" }, label = { Text("MP4") })
                    FilterChip(selected = muxFmt == "mkv", onClick = { muxFmt = "mkv" }, label = { Text("MKV") })
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { reloadStreams() }, enabled = !loading) {
                        Text(if (loading) "Loading..." else "Reload")
                    }
                }
                if (errMsg.isNotBlank()) {
                    Text(errMsg, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                }
                val p = probed
                if (loading && p == null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Loading available tracks...")
                    }
                } else if (p != null) {
                    TabRow(selectedTabIndex = activeTab) {
                        Tab(selected = activeTab == 0, onClick = { activeTab = 0 }, text = { Text("Video (${p.videos.size})", fontSize = 11.sp) })
                        Tab(selected = activeTab == 1, onClick = { activeTab = 1 }, text = { Text("Audio (${selAudIndices.size}/${p.audios.size})", fontSize = 11.sp) })
                        Tab(selected = activeTab == 2, onClick = { activeTab = 2 }, text = { Text("Subs (${selSubIndices.size}/${p.subtitles.size})", fontSize = 11.sp) })
                    }
                    when (activeTab) {
                        0 -> {
                            p.videos.forEachIndexed { idx, t ->
                                val saved = t.stableMatchKey() in savedKeys
                                val prefix = if (saved) "✓ Saved • " else ""
                                Row(
                                    modifier = Modifier.fillMaxWidth().clickable { selVidIdx = idx },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(selected = selVidIdx == idx, onClick = { selVidIdx = idx })
                                    Text("$prefix${t.displayLabel()}", fontSize = 12.sp)
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable { selVidIdx = -1 },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(selected = selVidIdx == -1, onClick = { selVidIdx = -1 })
                                Text("None (Audio Only)", fontSize = 12.sp)
                            }
                        }
                        1 -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = { selAudIndices = if (p.audios.isNotEmpty()) setOf(0) else emptySet() }) { Text("Best Only", fontSize = 12.sp) }
                                TextButton(onClick = { selAudIndices = p.audios.indices.toSet() }) { Text("All", fontSize = 12.sp) }
                                TextButton(onClick = { selAudIndices = emptySet() }) { Text("None", fontSize = 12.sp) }
                            }
                            p.audios.forEachIndexed { idx, t ->
                                val saved = t.stableMatchKey() in savedKeys
                                val prefix = if (saved) "✓ Saved • " else ""
                                Row(
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        selAudIndices = if (idx in selAudIndices) selAudIndices - idx else selAudIndices + idx
                                    },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = idx in selAudIndices,
                                        onCheckedChange = {
                                            selAudIndices = if (idx in selAudIndices) selAudIndices - idx else selAudIndices + idx
                                        }
                                    )
                                    Text("$prefix${t.displayLabel()}", fontSize = 12.sp)
                                }
                            }
                        }
                        2 -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = { selSubIndices = p.subtitles.indices.toSet() }) { Text("All", fontSize = 12.sp) }
                                TextButton(onClick = { selSubIndices = emptySet() }) { Text("None", fontSize = 12.sp) }
                            }
                            p.subtitles.forEachIndexed { idx, t ->
                                val saved = t.stableMatchKey() in savedKeys
                                val prefix = if (saved) "✓ Saved • " else ""
                                Row(
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        selSubIndices = if (idx in selSubIndices) selSubIndices - idx else selSubIndices + idx
                                    },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = idx in selSubIndices,
                                        onCheckedChange = {
                                            selSubIndices = if (idx in selSubIndices) selSubIndices - idx else selSubIndices + idx
                                        }
                                    )
                                    Text("$prefix${t.displayLabel()}", fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { commit(autoResume = false) }, enabled = probed != null && !loading) {
                    Text("Save")
                }
                Button(
                    onClick = { commit(autoResume = true) },
                    enabled = probed != null && !loading,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
                ) {
                    Text("Save & Resume")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UpdateLinkModal(
    job: DownloadJobState,
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var inputText by remember(job.jobId) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var errMsg by remember { mutableStateOf("") }
    val refererUrl = remember(job.headers) { job.refererUrl() }

    fun copyText(label: String, text: String, toast: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, toast, Toast.LENGTH_SHORT).show()
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Update Link & Resume", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            "Which download is this?",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = job.title,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (refererUrl.isNotBlank()) {
                            Text(
                                text = "Page: $refererUrl",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Button(onClick = {
                                    try {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(refererUrl)))
                                    } catch (_: Exception) {
                                        Toast.makeText(context, "Could not open page in browser", Toast.LENGTH_SHORT).show()
                                    }
                                }) {
                                    Icon(Icons.Default.OpenInBrowser, null, Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Open Page", fontSize = 12.sp)
                                }
                                OutlinedButton(onClick = {
                                    copyText("Source Page", refererUrl, "Copied source page URL")
                                }) {
                                    Icon(Icons.Default.ContentCopy, null, Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Copy Page", fontSize = 12.sp)
                                }
                            }
                        }
                        Text(
                            text = "Old stream: ${compactUrlForDisplay(job.sourceUrl)}",
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        TextButton(onClick = {
                            copyText("Old Stream URL", job.sourceUrl, "Copied old stream URL")
                        }) {
                            Icon(Icons.Default.ContentCopy, null, Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Copy Old Stream URL", fontSize = 11.sp)
                        }
                    }
                }

                Text(
                    "Paste a fresh stream URL or full N_m3u8DL-RE / curl command below.\n" +
                        "All already-saved tracks and downloaded segments will be kept!",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Paste fresh URL or command...") },
                    minLines = 3,
                    maxLines = 5
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                            if (clip.isNotBlank()) inputText = clip
                        }
                    ) {
                        Icon(Icons.Default.ContentPaste, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Paste From Clipboard")
                    }
                    if (inputText.isNotEmpty()) {
                        OutlinedButton(onClick = { inputText = "" }) {
                            Text("Clear")
                        }
                    }
                }
                if (busy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Refreshing stream manifest & track links...", fontSize = 12.sp)
                    }
                }
                if (errMsg.isNotBlank()) {
                    Text(errMsg, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && inputText.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary),
                onClick = {
                    busy = true
                    errMsg = ""
                    scope.launch {
                        try {
                            viewModel.repo.updateJobLink(job.jobId, inputText, autoResume = true)
                            Toast.makeText(context, "Stream link updated — resuming!", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        } catch (e: Exception) {
                            errMsg = e.message ?: "Could not update link"
                        } finally {
                            busy = false
                        }
                    }
                }
            ) {
                Text("Save & Resume")
            }
        },
        dismissButton = {
            if (!busy) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(ui: DownloaderUiState, viewModel: MainViewModel) {
    val context = LocalContext.current
    val boostSnapshot by viewModel.boostSnapshot.collectAsState()
    var confirmClearHistory by remember { mutableStateOf(false) }

    LaunchedEffect(ui.networkBoostMode) {
        if (ui.networkBoostMode != NetworkBoostMode.OFF) {
            viewModel.wakeAndTestBoostLinks()
        }
    }

    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            title = { Text("Clear Download History?", fontWeight = FontWeight.Bold) },
            text = {
                Text("Clear all ${ui.historyCount} remembered download(s) used for duplicate detection?\n\n(Your actual video files and active Queue jobs will NOT be deleted.)")
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmClearHistory = false
                        viewModel.clearDownloadHistory()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Clear History")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHistory = false }) { Text("Cancel") }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // #10 App Updates Card
        SectionCard(title = "App Updates") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text("MediaToolkit Android v${BuildConfig.VERSION_NAME}", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text("Source: ${BuildConfig.UPDATE_REPO}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Button(onClick = { viewModel.openUpdateDialog() }) {
                    Icon(Icons.Default.SystemUpdate, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Check")
                }
            }
        }

        SectionCard(title = "Bundled Native Engines (ARM64)") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Packaged inside APK — zero external Termux setup needed.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { viewModel.refreshToolStatuses() }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Recheck")
                }
            }
            ui.toolStatuses.forEach { st ->
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (st.available) Icons.Default.CheckCircle else Icons.Default.Warning,
                        contentDescription = null,
                        tint = if (st.available) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(st.name, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text(st.versionLine, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        SectionCard(title = "Downloader Safety, Queue & Network") {
            val pm = remember { context.getSystemService(Context.POWER_SERVICE) as? PowerManager }
            val isUnrestricted = remember(ui.autoReconnect, ui.wifiOnlyMode) {
                try { pm?.isIgnoringBatteryOptimizations(context.packageName) == true } catch (_: Exception) { false }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Wi-Fi Only Mode", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "Auto-pause downloads on mobile data and resume automatically on Wi-Fi",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = ui.wifiOnlyMode, onCheckedChange = { viewModel.toggleWifiOnly(it) })
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Auto-Resume on Reconnect", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "Auto-pause if Wi-Fi/mobile data drops and resume when back online",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = ui.autoReconnect, onCheckedChange = { viewModel.toggleAutoReconnect(it) })
            }
            Spacer(Modifier.height(10.dp))
            // #1 Battery Optimization Exemption Helper for Long Background Downloads
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (isUnrestricted) "Background Battery: Unrestricted ✓" else "Background Battery: Optimized",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (isUnrestricted) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        if (isUnrestricted) "Android won't throttle 1-hour+ downloads while screen is off."
                        else "Allow Unrestricted battery so Android doesn't kill long background downloads.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = {
                    try {
                        context.startActivity(
                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                        )
                    } catch (_: Exception) {
                        Toast.makeText(context, "Open App Info → Battery → Unrestricted", Toast.LENGTH_LONG).show()
                    }
                }) {
                    Icon(Icons.Default.BatteryChargingFull, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Battery")
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Dark Mode", fontSize = 14.sp)
                Switch(checked = ui.darkTheme, onCheckedChange = { viewModel.toggleDarkTheme(it) })
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Duplicate History", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "${ui.historyCount} remembered download(s)",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = { confirmClearHistory = true },
                    enabled = ui.historyCount > 0
                ) {
                    Text("Clear History")
                }
            }
            Spacer(Modifier.height(10.dp))
            Text("Default Download Folder: Downloads/MediaToolkit/", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            Text("Simultaneous Queue Downloads: ${ui.maxConcurrentJobs}", fontSize = 13.sp)
            Slider(
                value = ui.maxConcurrentJobs.toFloat(),
                onValueChange = { viewModel.updateMaxConcurrentJobs(it.toInt()) },
                valueRange = 1f..3f,
                steps = 1
            )
            Text("Parallel Segment Threads: ${ui.threadCount}", fontSize = 13.sp)
            Slider(
                value = ui.threadCount.toFloat(),
                onValueChange = { viewModel.updateThreadCount(it.toInt()) },
                valueRange = 1f..24f,
                steps = 22
            )
            Text("Segment Retry Count: ${ui.retryCount}", fontSize = 13.sp)
            Slider(
                value = ui.retryCount.toFloat(),
                onValueChange = { viewModel.updateRetryCount(it.toInt()) },
                valueRange = 0f..10f,
                steps = 9
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Multi-TCP Speed Boost (HTTP/1.1)", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "Opens a separate TCP connection per thread (matches PC N_m3u8DL-RE & stops mobile/VPN speed drops).",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = ui.multiTcpHttp1, onCheckedChange = { viewModel.toggleMultiTcpHttp1(it) })
            }
            Spacer(Modifier.height(8.dp))
            Text("DNS Resolver (IPv4-First + 5m Cache)", fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                DnsMode.entries.forEach { mode ->
                    FilterChip(
                        selected = ui.dnsMode == mode,
                        onClick = { viewModel.updateDnsMode(mode) },
                        label = { Text(mode.label, fontSize = 11.sp) }
                    )
                }
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            Text(
                "Multi-Network Speed Boost (Wi-Fi + Data / Dual Wi-Fi)",
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                "Downloads HLS/DASH segments across multiple networks at the same time (auto-falls back safely if a site locks links to 1 IP).",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                NetworkBoostMode.entries.forEach { boostMode ->
                    FilterChip(
                        selected = ui.networkBoostMode == boostMode,
                        onClick = { viewModel.updateNetworkBoostMode(boostMode) },
                        label = { Text(boostMode.shortLabel, fontSize = 11.sp) }
                    )
                }
            }
            if (ui.networkBoostMode != NetworkBoostMode.OFF) {
                Spacer(Modifier.height(6.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val bondingReady = boostSnapshot.activeLinkCount >= 2
                        Text(
                            text = if (bondingReady) "⚡ ${boostSnapshot.statusSummary()}" else boostSnapshot.statusSummary(),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (bondingReady) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface
                        )
                        if (ui.networkBoostMode.usesDualWifi) {
                            val hwText = when {
                                boostSnapshot.dualWifiSystemEnabled ->
                                    "Dual Wi-Fi Hardware: Supported & Active ✓"
                                boostSnapshot.dualWifiSupported ->
                                    "Dual Wi-Fi Hardware: Supported ✓ — open Wi-Fi Settings → Network acceleration → enable 'Dual band Wi-Fi speed boost' and connect a 2nd Wi-Fi."
                                else ->
                                    "Tip (Xiaomi / HyperOS): Open Wi-Fi Settings → Network acceleration → enable 'Dual band Wi-Fi speed boost' to connect a 2nd Wi-Fi band/router."
                            }
                            Text(
                                text = hwText,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (boostSnapshot.vpnActive) {
                            Text(
                                text = "VPN detected: Primary traffic stays inside your VPN tunnel; extra links assist directly when reachable.",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            OutlinedButton(onClick = {
                                viewModel.wakeAndTestBoostLinks()
                                Toast.makeText(context, "Waking & scanning boost network links...", Toast.LENGTH_SHORT).show()
                            }) {
                                Icon(Icons.Default.Refresh, null, Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Wake / Refresh Links", fontSize = 11.sp)
                            }
                            if (ui.networkBoostMode.usesDualWifi) {
                                OutlinedButton(onClick = {
                                    try {
                                        context.startActivity(
                                            Intent(Settings.ACTION_WIFI_SETTINGS).apply {
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                        )
                                    } catch (_: Exception) {
                                        Toast.makeText(context, "Open Settings → Wi-Fi → Network acceleration", Toast.LENGTH_LONG).show()
                                    }
                                }) {
                                    Icon(Icons.Default.Settings, null, Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Wi-Fi Acceleration", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
        }

        // #7 Default Auto-Select Track Preset Card
        SectionCard(title = "Default Auto-Select Track Preset") {
            Text(
                "Used automatically for Batch Import and whenever you tap 'Apply Preset' in the Stream Picker.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            PresetRulesEditor(
                rules = ui.presetRules,
                onChange = { viewModel.updatePresetRules(it) }
            )
        }

        // Smart Re-Encoder / Auto-Compress Settings Card
        SectionCard(title = "Auto-Compress After Download") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Auto-Compress New Downloads", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "Automatically shrink finished downloads while keeping all audio & subtitle tracks.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = ui.autoCompress, onCheckedChange = { viewModel.updateAutoCompress(it) })
            }
            Spacer(Modifier.height(10.dp))
            SmartCompressOptionsPanel(
                config = ui.autoCompressConfig,
                onConfigChange = { viewModel.updateAutoCompressConfig(it) },
                enabled = true
            )
        }
    }
}

@Composable
internal fun SectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun StatusChip(status: JobStatus, activePhase: String) {
    val label = if (status == JobStatus.RUNNING && activePhase.isNotBlank()) {
        activePhase.replaceFirstChar { it.uppercase() } + "..."
    } else status.label

    val (bg, fg) = when {
        status == JobStatus.RUNNING && activePhase in setOf("merging", "decrypting", "muxing", "compressing") ->
            MaterialTheme.colorScheme.tertiary to MaterialTheme.colorScheme.onPrimary
        status == JobStatus.COMPLETED ->
            MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        status == JobStatus.FAILED ->
            MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        status == JobStatus.RUNNING ->
            MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        else ->
            MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(shape = RoundedCornerShape(12.dp), color = bg) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = fg
        )
    }
}
