package com.mediatoolkit.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mediatoolkit.android.BuildConfig
import com.mediatoolkit.android.core.DownloadJobState
import com.mediatoolkit.android.core.JobStatus
import com.mediatoolkit.android.core.StreamProbeResult

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaToolkitApp(viewModel: MainViewModel) {
    val ui by viewModel.ui.collectAsState()
    val jobs by viewModel.jobs.collectAsState()
    var currentTab by remember { mutableIntStateOf(0) }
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
                        label = { Text("Download") }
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
                        label = { Text("Queue") }
                    )
                    NavigationBarItem(
                        selected = currentTab == 2,
                        onClick = { currentTab = 2 },
                        icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                        label = { Text("Settings") }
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
                        onOpenQueue = { currentTab = 1 }
                    )
                    1 -> QueueScreen(jobs = jobs, viewModel = viewModel)
                    2 -> SettingsScreen(ui = ui, viewModel = viewModel)
                }
            }
        }
    }
}

@Composable
fun DownloadScreen(
    ui: DownloaderUiState,
    viewModel: MainViewModel,
    onOpenQueue: () -> Unit
) {
    val context = LocalContext.current
    var showAdvanced by remember { mutableStateOf(false) }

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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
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
                Spacer(Modifier.weight(1f))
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

        // Card 4: Expandable Advanced Options (Headers, Threads, Retries)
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
        // Live selection summary across all 3 tabs
        val vidLabel = if (ui.selectedVideoIndex >= 0) {
            probe.videos.getOrNull(ui.selectedVideoIndex)?.displayLabel() ?: "None"
        } else "Audio Only"
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.primaryContainer
        ) {
            Text(
                text = "Selected — Video: $vidLabel  |  Audio: ${ui.selectedAudioIndices.size}/${probe.audios.size}  |  Subtitles: ${ui.selectedSubIndices.size}/${probe.subtitles.size}",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }

        Spacer(Modifier.height(8.dp))

        TabRow(selectedTabIndex = activeTab) {
            Tab(
                selected = activeTab == 0,
                onClick = { activeTab = 0 },
                text = { Text("Video (${probe.videos.size})", fontSize = 12.sp) }
            )
            Tab(
                selected = activeTab == 1,
                onClick = { activeTab = 1 },
                text = { Text("Audio (${ui.selectedAudioIndices.size}/${probe.audios.size})", fontSize = 12.sp) }
            )
            Tab(
                selected = activeTab == 2,
                onClick = { activeTab = 2 },
                text = { Text("Subs (${ui.selectedSubIndices.size}/${probe.subtitles.size})", fontSize = 12.sp) }
            )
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
                            RadioButton(
                                selected = ui.selectedVideoIndex == idx,
                                onClick = { viewModel.selectVideo(idx) }
                            )
                            Text(
                                text = track.displayLabel(),
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.selectVideo(-1) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = ui.selectedVideoIndex == -1,
                            onClick = { viewModel.selectVideo(-1) }
                        )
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
                            Checkbox(
                                checked = idx in ui.selectedAudioIndices,
                                onCheckedChange = { viewModel.toggleAudio(idx) }
                            )
                            Text(
                                text = track.displayLabel(),
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f)
                            )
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
                            Checkbox(
                                checked = idx in ui.selectedSubIndices,
                                onCheckedChange = { viewModel.toggleSubtitle(idx) }
                            )
                            Text(
                                text = track.displayLabel(),
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }

        // Full untruncated Track Details inspector bar
        ui.inspectedTrack?.let { inspected ->
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp)
                ) {
                    Text("Track Details", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(2.dp))
                    Text(inspected.detailSummaryLine(), fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
fun QueueScreen(jobs: List<DownloadJobState>, viewModel: MainViewModel) {
    val context = LocalContext.current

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

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(jobs, key = { it.jobId }) { job ->
            var showLogs by remember(job.jobId) { mutableStateOf(false) }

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
                        StatusChip(job.status, job.activePhase)
                    }

                    LinearProgressIndicator(
                        progress = { (job.progress / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                    )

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

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (job.status == JobStatus.RUNNING || job.status == JobStatus.QUEUED) {
                            OutlinedButton(onClick = { viewModel.repo.pause(job.jobId) }) {
                                Icon(Icons.Default.Pause, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Pause")
                            }
                            OutlinedButton(
                                onClick = { viewModel.repo.cancel(job.jobId) },
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                            ) {
                                Icon(Icons.Default.Stop, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Cancel")
                            }
                        } else if (job.status in listOf(JobStatus.PAUSED, JobStatus.FAILED, JobStatus.CANCELED)) {
                            Button(
                                onClick = { viewModel.repo.resume(job.jobId) },
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
                            ) {
                                Icon(Icons.Default.PlayArrow, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Resume")
                            }
                            OutlinedButton(
                                onClick = { viewModel.repo.remove(job.jobId) },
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
                            OutlinedButton(onClick = { viewModel.repo.remove(job.jobId) }) {
                                Icon(Icons.Default.Delete, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Remove")
                            }
                        }

                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { showLogs = !showLogs }) {
                            Text(if (showLogs) "Hide Logs" else "Logs (${job.logs.size})")
                        }
                    }

                    if (showLogs) {
                        HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("MediaToolkit Log", job.logs.joinToString("\n")))
                                Toast.makeText(context, "Copied job log to clipboard", Toast.LENGTH_SHORT).show()
                            }) {
                                Icon(Icons.Default.ContentCopy, null, Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Copy Log", fontSize = 12.sp)
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.background
                        ) {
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
    }
}

@Composable
fun SettingsScreen(ui: DownloaderUiState, viewModel: MainViewModel) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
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

        SectionCard(title = "Preferences") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Dark Mode", fontSize = 14.sp)
                Switch(checked = ui.darkTheme, onCheckedChange = { viewModel.toggleDarkTheme(it) })
            }
            Spacer(Modifier.height(8.dp))
            Text("Default Download Folder: Downloads/MediaToolkit/", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            Text("Parallel Download Threads: ${ui.threadCount}", fontSize = 13.sp)
            Slider(
                value = ui.threadCount.toFloat(),
                onValueChange = { viewModel.updateThreadCount(it.toInt()) },
                valueRange = 1f..16f,
                steps = 14
            )
            Text("Segment Retry Count: ${ui.retryCount}", fontSize = 13.sp)
            Slider(
                value = ui.retryCount.toFloat(),
                onValueChange = { viewModel.updateRetryCount(it.toInt()) },
                valueRange = 0f..10f,
                steps = 9
            )
        }

        SectionCard(title = "About") {
            Text("MediaToolkit Android v${BuildConfig.VERSION_NAME}", fontWeight = FontWeight.Bold)
            Text(
                "Phase 1: Native HLS/DASH concurrent resumable downloader + bundled ARM64 mp4decrypt & FFmpeg lossless muxer.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SectionCard(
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

    val (bg, fg) = when (status) {
        JobStatus.COMPLETED -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        JobStatus.FAILED -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        JobStatus.RUNNING -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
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
