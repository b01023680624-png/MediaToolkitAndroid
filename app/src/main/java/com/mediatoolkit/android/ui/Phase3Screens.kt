package com.mediatoolkit.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.mediatoolkit.android.core.AudioEncodeChoice
import com.mediatoolkit.android.core.BatchCommandSplitter
import com.mediatoolkit.android.core.CompressPresetCategory
import com.mediatoolkit.android.core.CompressPresetId
import com.mediatoolkit.android.core.FormatUtils
import com.mediatoolkit.android.core.LibraryMediaItem
import com.mediatoolkit.android.core.MediaLibraryManager
import com.mediatoolkit.android.core.SmartCompressConfig
import com.mediatoolkit.android.core.TrackPresetRules
import com.mediatoolkit.android.core.VideoCodecChoice
import java.io.File

// ── #8 Built-in Library / Downloads Tab ──────────────────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(
    viewModel: MainViewModel,
    onCompressItem: (LibraryMediaItem) -> Unit
) {
    val context = LocalContext.current
    val items by viewModel.libraryItems.collectAsState()
    val loading by viewModel.libraryLoading.collectAsState()
    var search by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<LibraryMediaItem?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<LibraryMediaItem?>(null) }

    LaunchedEffect(Unit) {
        viewModel.refreshLibrary()
    }

    renameTarget?.let { item ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename File", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("New name") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(onClick = {
                    val name = renameInput.trim()
                    renameTarget = null
                    if (name.isNotBlank()) {
                        viewModel.renameLibraryItem(item, name) { ok ->
                            Toast.makeText(
                                context,
                                if (ok) "Renamed successfully" else "Could not rename file",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }) { Text("Rename") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
            }
        )
    }

    deleteTarget?.let { item ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete Saved File?", fontWeight = FontWeight.Bold) },
            text = {
                Text("Permanently delete \"${item.name}\" (${FormatUtils.formatBytes(item.sizeBytes)}) from Downloads/MediaToolkit?")
            },
            confirmButton = {
                Button(
                    onClick = {
                        deleteTarget = null
                        viewModel.deleteLibraryItem(item) { ok ->
                            Toast.makeText(
                                context,
                                if (ok) "Deleted ${item.name}" else "Could not delete file",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Keep") }
            }
        )
    }

    val filtered = remember(items, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) items else items.filter {
            it.name.lowercase().contains(q) || it.extension.lowercase().contains(q)
        }
    }
    val totalBytes = remember(items) { items.sumOf { it.sizeBytes } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Search Downloads/MediaToolkit...", fontSize = 13.sp) },
                singleLine = true,
                trailingIcon = {
                    if (search.isNotEmpty()) {
                        IconButton(onClick = { search = "" }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear search")
                        }
                    }
                }
            )
            IconButton(onClick = { viewModel.refreshLibrary() }) {
                if (loading) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh Library")
                }
            }
        }

        Text(
            text = "${items.size} saved file(s)  •  ${FormatUtils.formatBytes(totalBytes)}  •  Downloads/MediaToolkit/",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (filtered.isEmpty() && !loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        if (items.isEmpty()) "No saved files yet" else "No matching files",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (items.isEmpty()) "Finished downloads and Tools exports appear here automatically."
                        else "Try a different search term.",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(filtered, key = { it.id }) { item ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (item.isAudioOnly()) MaterialTheme.colorScheme.secondaryContainer
                                    else MaterialTheme.colorScheme.primaryContainer
                                ) {
                                    Text(
                                        text = item.extension.uppercase().ifBlank { "FILE" },
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (item.isAudioOnly()) MaterialTheme.colorScheme.onSecondaryContainer
                                        else MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(item.name, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                    Text(
                                        "${FormatUtils.formatBytes(item.sizeBytes)}  •  ${item.formattedDate()}",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Button(onClick = {
                                    if (!MediaLibraryManager.openMedia(context, item)) {
                                        Toast.makeText(context, "No media player found for ${item.extension}", Toast.LENGTH_SHORT).show()
                                    }
                                }) {
                                    Icon(Icons.Default.PlayArrow, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Play")
                                }
                                if (!item.isAudioOnly()) {
                                    OutlinedButton(onClick = { onCompressItem(item) }) {
                                        Icon(Icons.Default.Tune, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Compress")
                                    }
                                }
                                OutlinedButton(onClick = {
                                    MediaLibraryManager.shareMedia(context, item)
                                }) {
                                    Icon(Icons.Default.Share, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Share")
                                }
                                OutlinedButton(onClick = {
                                    renameInput = item.name.substringBeforeLast('.')
                                    renameTarget = item
                                }) {
                                    Icon(Icons.Default.Edit, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Rename")
                                }
                                OutlinedButton(
                                    onClick = { deleteTarget = item },
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                                ) {
                                    Icon(Icons.Default.Delete, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Delete")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ── #5 Standalone FFmpeg & mp4decrypt Tools + Smart Compress Tab ─────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToolsScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    val ts by viewModel.toolsState.collectAsState()

    var selectedTool by remember { mutableIntStateOf(3) } // Default to Smart Compress!
    val toolLabels = listOf("Remux", "Trim", "Extract Audio", "Smart Compress", "mp4decrypt", "Inspect")

    // Shared file picker state
    var primaryUri by remember { mutableStateOf<Uri?>(null) }
    var primaryName by remember { mutableStateOf("") }
    var audioUri by remember { mutableStateOf<Uri?>(null) }
    var audioName by remember { mutableStateOf("") }
    var subUri by remember { mutableStateOf<Uri?>(null) }
    var subName by remember { mutableStateOf("") }

    var outputName by remember { mutableStateOf("") }
    var remuxFormat by remember { mutableStateOf("mp4") }
    var trimStart by remember { mutableStateOf("00:00:00") }
    var trimEnd by remember { mutableStateOf("") }
    var trimReencode by remember { mutableStateOf(false) }
    var audioMode by remember { mutableStateOf("m4a_aac") }
    var smartConfig by remember { mutableStateOf(SmartCompressConfig.fromPreset(CompressPresetId.HW_HEVC_HQ)) }
    var sampleStartTime by remember { mutableStateOf("") } // blank = Auto (35%), or "12:30", "0:48:37", "50%"
    var decryptKeys by remember { mutableStateOf("") }

    // Auto-fill when user taps "Compress" from the Library tab!
    LaunchedEffect(ts.preloadedLibraryItem?.id) {
        val libItem = ts.preloadedLibraryItem
        if (libItem != null) {
            val resolved = MediaLibraryManager.resolveUri(context, libItem)
            if (resolved != null) {
                selectedTool = 3
                primaryUri = resolved
                primaryName = "${libItem.name} (${FormatUtils.formatBytes(libItem.sizeBytes)})"
                outputName = "${libItem.name.substringBeforeLast('.')}_hevc"
            }
        }
    }

    val primaryPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            viewModel.clearPreloadedLibraryItem()
            primaryUri = uri
            val name = viewModel.repo.toolsRunner.getDisplayName(uri)
            primaryName = name
            val base = name.substringBeforeLast('.')
            outputName = when (selectedTool) {
                0 -> "${base}_muxed"
                1 -> "${base}_trimmed"
                2 -> "${base}_audio"
                3 -> "${base}_hevc"
                4 -> "${base}_decrypted"
                else -> base
            }
        }
    }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            audioUri = uri
            audioName = viewModel.repo.toolsRunner.getDisplayName(uri)
        }
    }
    val subPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            subUri = uri
            subName = viewModel.repo.toolsRunner.getDisplayName(uri)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionCard(title = "FFmpeg 9.1 & mp4decrypt Tools") {
            Text(
                "Run bundled ARM64 native tools directly on local files — outputs save to Downloads/MediaToolkit/.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                toolLabels.forEachIndexed { idx, label ->
                    FilterChip(
                        selected = selectedTool == idx,
                        onClick = {
                            selectedTool = idx
                            if (primaryName.isNotBlank()) {
                                val cleanBase = primaryName.substringBefore(" (").substringBeforeLast('.')
                                outputName = when (idx) {
                                    0 -> "${cleanBase}_muxed"
                                    1 -> "${cleanBase}_trimmed"
                                    2 -> "${cleanBase}_audio"
                                    3 -> "${cleanBase}_hevc"
                                    4 -> "${cleanBase}_decrypted"
                                    else -> cleanBase
                                }
                            }
                        },
                        label = { Text(label) }
                    )
                }
            }
        }

        SectionCard(title = toolLabels[selectedTool]) {
            // Primary file picker
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { primaryPicker.launch(arrayOf("*/*")) },
                    enabled = !ts.running
                ) {
                    Icon(Icons.Default.FolderOpen, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (selectedTool == 0 || selectedTool == 3) "Pick Video" else "Pick File")
                }
                Text(
                    text = primaryName.ifBlank { "No file selected (or tap Compress in Library)" },
                    fontSize = 12.sp,
                    color = if (primaryName.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
            }

            // Tool-specific options
            when (selectedTool) {
                0 -> { // Remux / Combine
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(onClick = { audioPicker.launch(arrayOf("*/*")) }, enabled = !ts.running) {
                            Text("Optional Audio")
                        }
                        Text(audioName.ifBlank { "None (keep video audio)" }, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        if (audioUri != null) {
                            IconButton(onClick = { audioUri = null; audioName = "" }) {
                                Icon(Icons.Default.Clear, null, Modifier.size(16.dp))
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(onClick = { subPicker.launch(arrayOf("*/*")) }, enabled = !ts.running) {
                            Text("Optional Subtitle")
                        }
                        Text(subName.ifBlank { "None" }, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        if (subUri != null) {
                            IconButton(onClick = { subUri = null; subName = "" }) {
                                Icon(Icons.Default.Clear, null, Modifier.size(16.dp))
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Container:", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        FilterChip(selected = remuxFormat == "mp4", onClick = { remuxFormat = "mp4" }, label = { Text("MP4") })
                        FilterChip(selected = remuxFormat == "mkv", onClick = { remuxFormat = "mkv" }, label = { Text("MKV") })
                    }
                }

                1 -> { // Trim / Cut
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = trimStart,
                            onValueChange = { trimStart = it },
                            modifier = Modifier.weight(1f),
                            label = { Text("Start (HH:MM:SS)") },
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = trimEnd,
                            onValueChange = { trimEnd = it },
                            modifier = Modifier.weight(1f),
                            label = { Text("End (optional)") },
                            placeholder = { Text("00:02:30") },
                            singleLine = true
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = trimReencode, onCheckedChange = { trimReencode = it })
                        Text("Frame-accurate re-encode (slower; leave unchecked for instant lossless cut)", fontSize = 12.sp)
                    }
                }

                2 -> { // Extract Audio
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = audioMode == "m4a_copy", onClick = { audioMode = "m4a_copy" }, label = { Text("M4A Lossless Copy") })
                        FilterChip(selected = audioMode == "m4a_aac", onClick = { audioMode = "m4a_aac" }, label = { Text("M4A (AAC 192k)") })
                        FilterChip(selected = audioMode == "mp3", onClick = { audioMode = "mp3" }, label = { Text("MP3 (192k)") })
                    }
                }

                3 -> { // Smart Compress (Sorted Categories + Clear Badges + Clean Custom Controls)
                    Spacer(Modifier.height(10.dp))
                    SmartCompressOptionsPanel(
                        config = smartConfig,
                        onConfigChange = { updated ->
                            smartConfig = updated.copy(deleteOriginalAfterVerified = smartConfig.deleteOriginalAfterVerified)
                        },
                        enabled = !ts.running
                    )

                    // Pick which 10 seconds of the video to test
                    Spacer(Modifier.height(10.dp))
                    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                "10s Sample Test Position (pick any scene to compare)",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            OutlinedTextField(
                                value = sampleStartTime,
                                onValueChange = { sampleStartTime = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("Start time (blank = Auto 35%)") },
                                placeholder = { Text("e.g. 0:45, 12:30, 1:05:00, or 50%") },
                                singleLine = true,
                                enabled = !ts.running,
                                trailingIcon = if (sampleStartTime.isNotBlank()) {
                                    {
                                        IconButton(onClick = { sampleStartTime = "" }, enabled = !ts.running) {
                                            Icon(Icons.Default.Clear, null, Modifier.size(16.dp))
                                        }
                                    }
                                } else null
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                listOf(
                                    "" to "Auto (35%)",
                                    "00:00" to "00:00",
                                    "15%" to "15%",
                                    "50%" to "50%",
                                    "75%" to "75%"
                                ).forEach { (value, label) ->
                                    FilterChip(
                                        selected = sampleStartTime.trim().equals(value, ignoreCase = true),
                                        onClick = { sampleStartTime = value },
                                        label = { Text(label, fontSize = 11.sp) },
                                        enabled = !ts.running
                                    )
                                }
                            }
                        }
                    }

                    // Safe auto-delete switch when preloaded from Library
                    ts.preloadedLibraryItem?.let { libItem ->
                        Spacer(Modifier.height(8.dp))
                        Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "Delete original (${FormatUtils.formatBytes(libItem.sizeBytes)}) after compress",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        "Safe: only deletes original AFTER the new compressed file is verified > 0 KB.",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = smartConfig.deleteOriginalAfterVerified,
                                    onCheckedChange = { smartConfig = smartConfig.copy(deleteOriginalAfterVerified = it) },
                                    enabled = !ts.running
                                )
                            }
                        }
                    }
                }

                4 -> { // mp4decrypt
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = decryptKeys,
                        onValueChange = { decryptKeys = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Decryption Keys (KID:KEY, one per line)") },
                        placeholder = { Text("1234567890abcdef...:abcdef1234567890...") },
                        maxLines = 4
                    )
                }

                5 -> { // Inspect
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Displays container, duration, video/audio/subtitle codecs, bitrate, and resolution.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (selectedTool != 5) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = outputName,
                    onValueChange = { outputName = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Output filename (saved to Downloads/MediaToolkit)") },
                    singleLine = true,
                    enabled = !ts.running
                )
            }

            Spacer(Modifier.height(10.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (selectedTool == 3) {
                    OutlinedButton(
                        onClick = {
                            val uri = primaryUri
                            if (uri == null) {
                                Toast.makeText(context, "Select a video first.", Toast.LENGTH_SHORT).show()
                                return@OutlinedButton
                            }
                            viewModel.runToolPreviewSample(uri, smartConfig, sampleStartTime)
                        },
                        enabled = !ts.running && primaryUri != null
                    ) {
                        Icon(Icons.Default.PlayArrow, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Test 10s Sample")
                    }
                }

                Button(
                    onClick = {
                        val uri = primaryUri
                        if (uri == null) {
                            Toast.makeText(context, "Select an input file first.", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        when (selectedTool) {
                            0 -> viewModel.runToolRemux(uri, audioUri, subUri, outputName, remuxFormat)
                            1 -> viewModel.runToolTrim(uri, trimStart, trimEnd, trimReencode, outputName)
                            2 -> viewModel.runToolExtractAudio(uri, audioMode, outputName)
                            3 -> viewModel.runToolSmartCompress(uri, smartConfig, outputName, ts.preloadedLibraryItem)
                            4 -> viewModel.runToolDecrypt(uri, decryptKeys, outputName)
                            5 -> viewModel.runToolInspect(uri)
                        }
                    },
                    enabled = !ts.running && primaryUri != null
                ) {
                    if (ts.running) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(6.dp))
                        Text("Running...")
                    } else {
                        Icon(Icons.Default.Build, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Run ${toolLabels[selectedTool]}")
                    }
                }

                if (ts.running) {
                    OutlinedButton(
                        onClick = { viewModel.cancelActiveTool() },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) {
                        Icon(Icons.Default.Stop, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Cancel")
                    }
                }
            }

            // Live background encoding progress bar + speed + ETA
            if (ts.running && (ts.progress > 0f || ts.progressDetail.isNotBlank())) {
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { (ts.progress / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(8.dp)
                )
                if (ts.progressDetail.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        ts.progressDetail,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }

            // 10-second Quality & Size Preview result card (with Save Sample + Save Original 10s for side-by-side comparison)
            ts.previewResult?.let { prev ->
                Spacer(Modifier.height(10.dp))
                val stampText = FormatUtils.formatEta(prev.startSec.toLong()).ifBlank { "00:00" }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                ) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "10s Preview Ready @ $stampText${if (prev.presetTag.isNotBlank()) " • ${prev.presetTag}" else ""}",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(prev.message, fontSize = 12.sp, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Button(onClick = {
                                try {
                                    val f = File(prev.previewFilePath)
                                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                                    val intent = Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(uri, "video/*")
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(Intent.createChooser(intent, "Play 10s Sample"))
                                } catch (e: Exception) {
                                    Toast.makeText(context, "Could not open sample: ${e.message}", Toast.LENGTH_SHORT).show()
                                }
                            }) {
                                Icon(Icons.Default.PlayArrow, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Play Sample")
                            }

                            OutlinedButton(
                                onClick = { viewModel.saveCurrentPreviewSample() },
                                enabled = !ts.running && prev.savedPath.isBlank()
                            ) {
                                Icon(
                                    if (prev.savedPath.isNotBlank()) Icons.Default.Check else Icons.Default.Save,
                                    null,
                                    Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(if (prev.savedPath.isNotBlank()) "Saved Sample" else "Save Sample")
                            }

                            if (primaryUri != null) {
                                OutlinedButton(
                                    onClick = { primaryUri?.let { viewModel.saveOriginalComparisonSample(it) } },
                                    enabled = !ts.running && prev.savedOriginalPath.isBlank()
                                ) {
                                    Icon(
                                        if (prev.savedOriginalPath.isNotBlank()) Icons.Default.Check else Icons.Default.Save,
                                        null,
                                        Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (prev.savedOriginalPath.isNotBlank()) "Saved Original" else "Save Original 10s")
                                }
                            }
                        }
                        Text(
                            "Saved clips go to Downloads/MediaToolkit as COMPARE_* so you can compare presets side-by-side and delete them later.",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                        )
                    }
                }
            }

            if (ts.statusMessage.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (ts.isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            ts.statusMessage,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                            color = if (ts.isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        if (!ts.isError && ts.lastOutputUri.isNotBlank()) {
                            TextButton(onClick = {
                                try {
                                    val intent = Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(Uri.parse(ts.lastOutputUri), "*/*")
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(intent, "Open Output"))
                                } catch (_: Exception) {
                                    Toast.makeText(context, "Saved at ${ts.lastOutputPath}", Toast.LENGTH_LONG).show()
                                }
                            }) { Text("Open") }
                        }
                    }
                }
            }
        }

        if (ts.logs.isNotEmpty()) {
            SectionCard(title = "Tool Output Log") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = { viewModel.openSendToolsLog() }) {
                        Icon(Icons.Default.Send, null, Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Send Log", fontSize = 12.sp)
                    }
                    TextButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Tool Log", ts.logs.joinToString("\n")))
                        Toast.makeText(context, "Copied tool log", Toast.LENGTH_SHORT).show()
                    }) {
                        Icon(Icons.Default.ContentCopy, null, Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Copy", fontSize = 12.sp)
                    }
                    TextButton(onClick = { viewModel.clearToolLogs() }) {
                        Text("Clear", fontSize = 12.sp)
                    }
                }
                Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.background) {
                    Text(
                        text = ts.logs.takeLast(60).joinToString("\n"),
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }
            }
        }
    }
}

// ── #7 Reusable Auto-Select Preset Editor & Batch Import Modal ───────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PresetRulesEditor(
    rules: TrackPresetRules,
    onChange: (TrackPresetRules) -> Unit
) {
    val subAll = rules.isAllSubs()
    val subNone = rules.isSubsDisabled()
    val subCustom = !subAll && !subNone

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Preferred Video Quality", fontSize = 13.sp, fontWeight = FontWeight.Medium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val presets = listOf(
                Triple(0, false, "Best"),
                Triple(2160, false, "4K"),
                Triple(1080, false, "1080p"),
                Triple(720, false, "720p"),
                Triple(480, false, "480p"),
                Triple(0, true, "Audio Only")
            )
            presets.forEach { (h, audioOnly, label) ->
                val selected = rules.audioOnly == audioOnly && (!audioOnly && rules.maxVideoHeight == h || audioOnly)
                FilterChip(
                    selected = selected,
                    onClick = { onChange(rules.copy(maxVideoHeight = h, audioOnly = audioOnly)) },
                    label = { Text(label, fontSize = 12.sp) }
                )
            }
        }
        OutlinedTextField(
            value = rules.preferredAudioLangs,
            onValueChange = { onChange(rules.copy(preferredAudioLangs = it)) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Preferred Audio Languages (optional)") },
            placeholder = { Text("e.g. en,ar  or  all  (blank = default best)", fontSize = 12.sp) },
            singleLine = true
        )

        Text("Subtitles", fontSize = 13.sp, fontWeight = FontWeight.Medium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(
                selected = subAll,
                onClick = { onChange(rules.copy(preferredSubLangs = "all")) },
                label = { Text("All Subs", fontSize = 12.sp) }
            )
            FilterChip(
                selected = subCustom,
                onClick = {
                    val next = if (subCustom) rules.preferredSubLangs else "ar,en"
                    onChange(rules.copy(preferredSubLangs = next))
                },
                label = { Text("Specific Langs", fontSize = 12.sp) }
            )
            FilterChip(
                selected = subNone,
                onClick = { onChange(rules.copy(preferredSubLangs = "none")) },
                label = { Text("No Subs", fontSize = 12.sp) }
            )
        }
        if (subCustom) {
            OutlinedTextField(
                value = rules.preferredSubLangs,
                onValueChange = { onChange(rules.copy(preferredSubLangs = it)) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Subtitle Languages (comma-separated)") },
                placeholder = { Text("e.g. ar,en  or  en,es", fontSize = 12.sp) },
                singleLine = true
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("ar,en", "ar", "en", "en,es").forEach { quick ->
                    FilterChip(
                        selected = rules.preferredSubLangs.trim().equals(quick, ignoreCase = true),
                        onClick = { onChange(rules.copy(preferredSubLangs = quick)) },
                        label = { Text(quick, fontSize = 11.sp) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BatchImportModal(
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
    onOpenQueue: () -> Unit
) {
    val context = LocalContext.current
    val ui by viewModel.ui.collectAsState()
    val draft by viewModel.batchDraft.collectAsState()
    val batch by viewModel.batchState.collectAsState()

    val entries = remember(draft.rawText) { BatchCommandSplitter.parseBatchEntries(draft.rawText) }
    val detectedCount = entries.size
    val startNum = draft.startNumText.toIntOrNull()?.coerceAtLeast(1) ?: 1

    AlertDialog(
        onDismissRequest = { if (!batch.running) onDismiss() },
        title = { Text("Batch / Multi-Episode Import", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(
                        "Auto-saved draft & settings • ${ui.presetRules.summary()} • ${draft.muxFormat.uppercase()}",
                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                Text(
                    "Paste multiple .m3u8 / .mpd URLs or full commands. Name each link individually below (or write \"My Title | https://...\").",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = draft.rawText,
                    onValueChange = { v -> viewModel.updateBatchDraft { it.copy(rawText = v) } },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Links or Commands ($detectedCount detected)") },
                    placeholder = { Text("Movie A | https://.../a.m3u8\nhttps://.../b.m3u8\n...", fontSize = 12.sp) },
                    minLines = 3,
                    maxLines = 6,
                    enabled = !batch.running
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                            if (clip.isNotBlank()) {
                                viewModel.updateBatchDraft { d ->
                                    val next = if (d.rawText.isBlank()) clip else "${d.rawText}\n\n$clip"
                                    d.copy(rawText = next)
                                }
                            }
                        },
                        enabled = !batch.running
                    ) {
                        Icon(Icons.Default.ContentPaste, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Paste")
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.updateBatchDraft { it.copy(rawText = "", customNames = emptyMap()) }
                        },
                        enabled = !batch.running && draft.rawText.isNotEmpty()
                    ) {
                        Text("Clear")
                    }
                }

                if (entries.isNotEmpty()) {
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "Name Each Download (${entries.size})",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (draft.customNames.values.any { it.isNotBlank() }) {
                            TextButton(
                                onClick = { viewModel.updateBatchDraft { it.copy(customNames = emptyMap()) } },
                                enabled = !batch.running
                            ) {
                                Text("Reset Names", fontSize = 11.sp)
                            }
                        }
                    }
                    Text(
                        "Leave any box blank to use the fallback prefix/numbering below.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    entries.forEachIndexed { idx, entry ->
                        val epNum = startNum + idx
                        val fallback = if (draft.titlePrefix.isNotBlank()) {
                            "${draft.titlePrefix.trim()}${String.format("%02d", epNum)}"
                        } else {
                            "Episode_${String.format("%02d", epNum)}"
                        }
                        val currentName = if (draft.customNames.containsKey(idx)) {
                            draft.customNames[idx].orEmpty()
                        } else {
                            entry.detectedName()
                        }

                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer
                                    ) {
                                        Text(
                                            text = "#${idx + 1}",
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    }
                                    OutlinedTextField(
                                        value = currentName,
                                        onValueChange = { v ->
                                            viewModel.updateBatchDraft { d ->
                                                d.copy(customNames = d.customNames + (idx to v))
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        placeholder = { Text(fallback, fontSize = 12.sp) },
                                        singleLine = true,
                                        enabled = !batch.running
                                    )
                                    IconButton(
                                        onClick = {
                                            val remaining = entries.filterIndexed { i, _ -> i != idx }
                                            val rebuiltRaw = remaining.joinToString("\n\n") { e ->
                                                if (e.inlineName.isNotBlank()) "${e.inlineName} | ${e.rawCommand}" else e.rawCommand
                                            }
                                            val shiftedNames = buildMap {
                                                for ((k, v) in draft.customNames) {
                                                    if (k < idx) put(k, v)
                                                    else if (k > idx) put(k - 1, v)
                                                }
                                            }
                                            viewModel.updateBatchDraft { d ->
                                                d.copy(rawText = rebuiltRaw, customNames = shiftedNames)
                                            }
                                        },
                                        enabled = !batch.running,
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Clear,
                                            contentDescription = "Remove link",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                if (entry.sourceHint.isNotBlank()) {
                                    Text(
                                        text = entry.sourceHint,
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider()

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = draft.titlePrefix,
                        onValueChange = { v -> viewModel.updateBatchDraft { it.copy(titlePrefix = v) } },
                        modifier = Modifier.weight(1.7f),
                        label = { Text("Fallback Prefix (optional)") },
                        placeholder = { Text("Show S01E") },
                        singleLine = true,
                        enabled = !batch.running
                    )
                    OutlinedTextField(
                        value = draft.startNumText,
                        onValueChange = { v ->
                            val clean = v.filter { ch -> ch.isDigit() }
                            viewModel.updateBatchDraft { it.copy(startNumText = clean) }
                        },
                        modifier = Modifier.weight(0.8f),
                        label = { Text("Start #") },
                        singleLine = true,
                        enabled = !batch.running
                    )
                }

                // Output container selector (MKV preserves all WebVTT/SRT/ASS subtitles losslessly)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Container:", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    FilterChip(
                        selected = draft.muxFormat.equals("mkv", ignoreCase = true),
                        onClick = { viewModel.updateBatchDraft { it.copy(muxFormat = "mkv") } },
                        label = { Text("MKV (Best for Subs)", fontSize = 12.sp) },
                        enabled = !batch.running
                    )
                    FilterChip(
                        selected = draft.muxFormat.equals("mp4", ignoreCase = true),
                        onClick = { viewModel.updateBatchDraft { it.copy(muxFormat = "mp4") } },
                        label = { Text("MP4", fontSize = 12.sp) },
                        enabled = !batch.running
                    )
                }

                HorizontalDivider()
                PresetRulesEditor(
                    rules = ui.presetRules,
                    onChange = { viewModel.updatePresetRules(it) }
                )
                HorizontalDivider()

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(
                        checked = draft.skipDuplicates,
                        onCheckedChange = { v -> viewModel.updateBatchDraft { it.copy(skipDuplicates = v) } },
                        enabled = !batch.running
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Skip already-downloaded duplicates", fontSize = 13.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(
                        checked = draft.autoStart,
                        onCheckedChange = { v -> viewModel.updateBatchDraft { it.copy(autoStart = v) } },
                        enabled = !batch.running
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Start downloading automatically", fontSize = 13.sp)
                }

                if (batch.running || batch.statusLine.isNotBlank()) {
                    if (batch.total > 0) {
                        LinearProgressIndicator(
                            progress = { (batch.processed.toFloat() / batch.total.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Text(
                        batch.statusLine,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            if (batch.summaryDone) {
                Button(onClick = {
                    viewModel.resetBatchState()
                    onDismiss()
                    onOpenQueue()
                }) { Text("Open Queue") }
            } else {
                Button(
                    onClick = {
                        viewModel.runBatchImport(
                            rawInput = draft.rawText,
                            titlePrefix = draft.titlePrefix.trim(),
                            startNumber = draft.startNumText.toIntOrNull() ?: 1,
                            muxFormat = draft.muxFormat,
                            rules = ui.presetRules,
                            skipDuplicates = draft.skipDuplicates,
                            autoStart = draft.autoStart,
                            customNames = draft.customNames
                        )
                    },
                    enabled = !batch.running && detectedCount > 0
                ) {
                    Text(if (batch.running) "Importing..." else "Import $detectedCount Item(s)")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = {
                viewModel.resetBatchState()
                onDismiss()
            }) { Text(if (batch.running) "Cancel" else "Close") }
        }
    )
}

// ── #2 One-Tap Redacted Send Log Dialog ──────────────────────────────────────────

@Composable
fun SendLogDialog(
    state: SendLogDialogState,
    onUpload: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = { if (!state.uploading) onDismiss() },
        title = { Text(state.title.ifBlank { "Send Diagnostic Log" }, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(
                        "Privacy protected: Auth headers, cookies, DRM keys, and expiring URL tokens are automatically redacted.",
                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }

                if (state.uploading) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Uploading redacted log to paste.rs...")
                    }
                }

                if (state.uploadedUrl.isNotBlank()) {
                    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Log link ready!", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text(state.uploadedUrl, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("MediaToolkit Log URL", state.uploadedUrl))
                                    Toast.makeText(context, "Copied log link!", Toast.LENGTH_SHORT).show()
                                }) {
                                    Icon(Icons.Default.ContentCopy, null, Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Copy Link")
                                }
                                OutlinedButton(onClick = {
                                    val share = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, state.uploadedUrl)
                                    }
                                    context.startActivity(Intent.createChooser(share, "Share Log Link"))
                                }) {
                                    Icon(Icons.Default.Share, null, Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Share")
                                }
                            }
                        }
                    }
                }

                if (state.error.isNotBlank()) {
                    Text(state.error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                }

                Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.background) {
                    Text(
                        text = state.reportText.take(4000),
                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        lineHeight = 14.sp
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onUpload, enabled = !state.uploading) {
                Icon(Icons.Default.Send, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (state.uploadedUrl.isBlank()) "Upload & Get Link" else "Re-Upload")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = {
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, state.reportText)
                    }
                    context.startActivity(Intent.createChooser(share, "Share Diagnostic Log"))
                }) { Text("Share Text") }
                TextButton(onClick = onDismiss, enabled = !state.uploading) { Text("Close") }
            }
        }
    )
}

// ── Sorted, Clear Smart Compress Options Panel & Reusable Dialog ─────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SmartCompressOptionsPanel(
    config: SmartCompressConfig,
    onConfigChange: (SmartCompressConfig) -> Unit,
    enabled: Boolean = true
) {
    var targetSizeInput by remember(config.presetId) {
        mutableStateOf(if (config.targetSizeMb > 0) config.targetSizeMb.toString() else "1500")
    }
    var useTargetSize by remember(config.presetId) {
        mutableStateOf(config.targetSizeMb > 0)
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Sorted preset categories
        CompressPresetCategory.entries.forEach { cat ->
            val presetsInCat = CompressPresetId.entries.filter { it.category == cat }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = cat.title,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    presetsInCat.forEach { preset ->
                        FilterChip(
                            selected = config.presetId == preset,
                            onClick = {
                                if (preset == CompressPresetId.CUSTOM) {
                                    onConfigChange(config.copy(presetId = CompressPresetId.CUSTOM))
                                } else {
                                    onConfigChange(SmartCompressConfig.fromPreset(preset))
                                }
                            },
                            label = { Text(preset.label, fontSize = 12.sp) },
                            enabled = enabled
                        )
                    }
                }
            }
        }

        // Clear Selected Preset Summary Card with Speed & Savings Badges
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                        Text(
                            text = config.presetId.speedBadge,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                        Text(
                            text = config.presetId.savingsBadge,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                    Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surface) {
                        Text(
                            text = "BT.709 Color Lock",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                Text(
                    text = config.presetId.subtitle,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Clean, Grouped Custom Settings Panel
        if (config.presetId == CompressPresetId.CUSTOM) {
            HorizontalDivider()

            // Group 1: Video Encoder & Quality
            Text("1. Video Encoder & Quality", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                VideoCodecChoice.entries.forEach { codec ->
                    FilterChip(
                        selected = config.codec == codec,
                        onClick = { onConfigChange(config.copy(codec = codec)) },
                        label = { Text(codec.label, fontSize = 11.sp) },
                        enabled = enabled
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !useTargetSize,
                    onClick = {
                        useTargetSize = false
                        onConfigChange(config.copy(targetSizeMb = 0))
                    },
                    label = { Text("Quality (CRF)", fontSize = 12.sp) },
                    enabled = enabled
                )
                FilterChip(
                    selected = useTargetSize,
                    onClick = {
                        useTargetSize = true
                        val mb = (targetSizeInput.toIntOrNull() ?: 1500).coerceIn(50, 50000)
                        onConfigChange(config.copy(targetSizeMb = mb))
                    },
                    label = { Text("Target Size (MB)", fontSize = 12.sp) },
                    enabled = enabled
                )
            }

            if (!useTargetSize) {
                Text(
                    text = "Quality Level (CRF ${config.crf}): ${when {
                        config.crf <= 20 -> "Near-Lossless (Larger)"
                        config.crf <= 23 -> "Sharp / High Quality"
                        config.crf <= 26 -> "Balanced / Compact"
                        else -> "Smallest Size"
                    }}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
                Slider(
                    value = config.crf.toFloat(),
                    onValueChange = { onConfigChange(config.copy(crf = it.toInt(), targetSizeMb = 0)) },
                    valueRange = 18f..32f,
                    steps = 13,
                    enabled = enabled
                )
            } else {
                OutlinedTextField(
                    value = targetSizeInput,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }
                        targetSizeInput = digits
                        val mb = digits.toIntOrNull() ?: 0
                        if (mb >= 50) {
                            onConfigChange(config.copy(targetSizeMb = mb.coerceAtMost(50000)))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Target Output Size in MB (e.g. 1500 = ~1.5 GB)") },
                    singleLine = true,
                    enabled = enabled
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = config.prefer10Bit,
                    onCheckedChange = { onConfigChange(config.copy(prefer10Bit = it)) },
                    enabled = enabled
                )
                Text("Prefer 10-bit (Main10) colors (auto-fallback to 8-bit)", fontSize = 12.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = config.cinemaSharpTuning,
                    onCheckedChange = { onConfigChange(config.copy(cinemaSharpTuning = it)) },
                    enabled = enabled
                )
                Text("Cinema Sharp tuning (no-SAO on x265 / B-frames on HW)", fontSize = 12.sp)
            }

            HorizontalDivider()

            // Group 2: Resolution & CPU Speed
            Text("2. Resolution${if (config.codec == VideoCodecChoice.HEVC_X265 || config.codec == VideoCodecChoice.H264_X264) " & CPU Speed" else ""}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(0 to "Keep Original", 1080 to "1080p", 720 to "720p", 480 to "480p").forEach { (h, lbl) ->
                    FilterChip(
                        selected = config.maxHeight == h,
                        onClick = { onConfigChange(config.copy(maxHeight = h)) },
                        label = { Text(lbl, fontSize = 11.sp) },
                        enabled = enabled
                    )
                }
            }
            if (config.codec == VideoCodecChoice.HEVC_X265 || config.codec == VideoCodecChoice.H264_X264) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("veryfast" to "Very Fast", "fast" to "Fast (Balanced)", "medium" to "Medium (Smallest)").forEach { (sp, lbl) ->
                        FilterChip(
                            selected = config.speedPreset == sp,
                            onClick = { onConfigChange(config.copy(speedPreset = sp)) },
                            label = { Text(lbl, fontSize = 11.sp) },
                            enabled = enabled
                        )
                    }
                }
            }

            HorizontalDivider()

            // Group 3: Audio, Container & Subtitles
            Text("3. Audio, Container & Subtitles", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AudioEncodeChoice.entries.forEach { aud ->
                    FilterChip(
                        selected = config.audioChoice == aud,
                        onClick = { onConfigChange(config.copy(audioChoice = aud)) },
                        label = { Text(aud.label, fontSize = 11.sp) },
                        enabled = enabled
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Container:", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                FilterChip(
                    selected = config.effectiveContainer() == "mkv",
                    onClick = { onConfigChange(config.copy(container = "mkv")) },
                    label = { Text("MKV (All Subs)", fontSize = 11.sp) },
                    enabled = enabled
                )
                FilterChip(
                    selected = config.effectiveContainer() == "mp4",
                    onClick = { onConfigChange(config.copy(container = "mp4")) },
                    label = { Text("MP4", fontSize = 11.sp) },
                    enabled = enabled && config.audioChoice != AudioEncodeChoice.OPUS_96
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = config.keepAllStreams,
                    onCheckedChange = { onConfigChange(config.copy(keepAllStreams = it)) },
                    enabled = enabled
                )
                Text("Preserve all audio & subtitle tracks", fontSize = 12.sp)
            }
        }
    }
}

@Composable
fun CompressOptionsDialog(
    initialConfig: SmartCompressConfig,
    onSave: (SmartCompressConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var draft by remember(initialConfig) { mutableStateOf(initialConfig) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Auto-Compress Options", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "Choose the preset or Custom settings used automatically after downloads finish:",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                SmartCompressOptionsPanel(
                    config = draft,
                    onConfigChange = { draft = it },
                    enabled = true
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSave(draft) }) {
                Text("Save Options")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
