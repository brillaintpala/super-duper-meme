package com.voxtunnel.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.voxtunnel.app.data.model.DownloadStatus
import com.voxtunnel.app.data.model.TunnelProgress
import com.voxtunnel.app.data.model.TunnelState
import com.voxtunnel.app.data.model.VideoLibraryItem
import com.voxtunnel.app.data.model.formatBytes
import com.voxtunnel.app.data.model.formatDuration
import com.voxtunnel.app.ui.LibraryFilter
import com.voxtunnel.app.ui.MainViewModel
import com.voxtunnel.app.ui.components.MiniTag
import com.voxtunnel.app.ui.theme.DangerRed
import com.voxtunnel.app.ui.theme.NvGreenBright
import com.voxtunnel.app.ui.theme.OfflineAmber
import com.voxtunnel.app.ui.theme.TunnelCyan
import kotlin.math.roundToInt

@Composable
fun LibraryScreen(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val items by viewModel.libraryItems.collectAsStateWithLifecycle()
    val progressMap by viewModel.tunnelProgressMap.collectAsStateWithLifecycle()
    val filter by viewModel.libraryFilter.collectAsStateWithLifecycle()
    val search by viewModel.librarySearch.collectAsStateWithLifecycle()
    var confirmClearAll by remember { mutableStateOf(false) }

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importLocalVideo(uri)
    }

    val filtered = remember(items, filter, search) {
        val q = search.trim().lowercase()
        items.filter { item ->
            val matchesFilter = when (filter) {
                LibraryFilter.ALL -> true
                LibraryFilter.DOWNLOADED -> item.isPlayableOffline && !item.isLocalImport
                LibraryFilter.DUBBED -> item.isDubbed
                LibraryFilter.LOCAL -> item.isLocalImport
            }
            val matchesSearch = q.isEmpty() ||
                item.title.lowercase().contains(q) ||
                item.author.lowercase().contains(q)
            matchesFilter && matchesSearch
        }
    }

    val totalBytes = remember(items, progressMap) { viewModel.totalLibraryBytes() }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item("header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Offline Library", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        text = "${items.size} videos · ${formatBytes(totalBytes)} on device",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (items.isNotEmpty()) {
                    IconButton(onClick = { confirmClearAll = true }) {
                        Icon(Icons.Rounded.DeleteSweep, "Delete all", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                FilledTonalButton(
                    onClick = { videoPicker.launch(arrayOf("video/*")) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Rounded.Add, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Import")
                }
            }
        }

        item("search_filters") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = search,
                    onValueChange = viewModel::setLibrarySearch,
                    placeholder = { Text("Search saved videos…") },
                    leadingIcon = { Icon(Icons.Rounded.Search, null, modifier = Modifier.size(18.dp)) },
                    trailingIcon = {
                        if (search.isNotEmpty()) {
                            IconButton(onClick = { viewModel.setLibrarySearch("") }) {
                                Icon(Icons.Rounded.Close, "Clear", modifier = Modifier.size(18.dp))
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LibraryFilter.entries.forEach { f ->
                        val active = f == filter
                        Text(
                            text = f.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (active) NvGreenBright else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (active) NvGreenBright.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant)
                                .border(1.dp, if (active) NvGreenBright else MaterialTheme.colorScheme.outline, RoundedCornerShape(999.dp))
                                .clickable { viewModel.setLibraryFilter(f) }
                                .padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item("empty") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
                        .padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.VideoLibrary, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(40.dp))
                    Text("No saved videos yet", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "Load a YouTube link with Auto-Load Download ON to save it automatically in 1 request, or tap Import to dub a local video offline.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(filtered, key = { it.videoId }) { item ->
                LibraryItemCard(
                    item = item,
                    thumbFile = viewModel.thumbnailFileFor(item),
                    tunnel = progressMap[item.videoId],
                    onPlay = { viewModel.openLibraryVideo(item) },
                    onCancel = { viewModel.cancelDownload(item.videoId) },
                    onDelete = { viewModel.deleteVideo(item) }
                )
            }
        }
    }

    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text("Delete all library items?") },
            text = { Text("This deletes all downloaded MP4 files, cached captions, and dubbed WAV tracks stored inside VoxTunnel. Original gallery videos imported by reference are kept untouched.") },
            dismissButton = { TextButton(onClick = { confirmClearAll = false }) { Text("Cancel") } },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteAllDownloads()
                    confirmClearAll = false
                }) { Text("Delete All", color = DangerRed) }
            }
        )
    }
}

@Composable
private fun LibraryItemCard(
    item: VideoLibraryItem,
    thumbFile: java.io.File?,
    tunnel: TunnelProgress?,
    onPlay: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    val isDownloading = tunnel != null && (tunnel.state == TunnelState.STREAMING || tunnel.state == TunnelState.CONNECTING)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
            .clickable(onClick = onPlay)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                modifier = Modifier
                    .width(108.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                if (thumbFile != null) {
                    AsyncImage(
                        model = thumbFile,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(Icons.Rounded.Movie, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (item.durationSeconds > 0L) {
                    Text(
                        text = formatDuration(item.durationSeconds * 1000L),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(4.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color.Black.copy(alpha = 0.72f))
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (item.author.isNotBlank()) {
                    Text(
                        text = item.author,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    when {
                        isDownloading -> MiniTag("DL · 1 REQ", TunnelCyan)
                        item.isLocalImport -> MiniTag("LOCAL", OfflineAmber)
                        item.downloadStatus == DownloadStatus.COMPLETED -> MiniTag("OFFLINE · ${formatBytes(item.totalBytes)}", OfflineAmber)
                        item.downloadStatus == DownloadStatus.FAILED -> MiniTag("FAILED", DangerRed)
                        else -> MiniTag("STREAM", MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (item.hasSourceCaptions) MiniTag("CC", TunnelCyan)
                    item.dubTracks.take(2).forEach {
                        MiniTag("${it.languageCode.uppercase()}${if (it.hasWavFile) " WAV" else ""}", NvGreenBright)
                    }
                }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                IconButton(onClick = onPlay, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Rounded.PlayArrow, "Play", tint = NvGreenBright)
                }
                if (isDownloading) {
                    IconButton(onClick = onCancel, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Rounded.Close, "Cancel", tint = DangerRed, modifier = Modifier.size(18.dp))
                    }
                } else {
                    IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Rounded.Delete, "Delete", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        if (isDownloading && tunnel != null) {
            if (tunnel.totalBytes > 0L) {
                LinearProgressIndicator(
                    progress = { tunnel.fraction },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(999.dp)),
                    color = TunnelCyan
                )
                Text(
                    text = "${(tunnel.fraction * 100f).roundToInt()}% · ${formatBytes(tunnel.downloadedBytes)} / ${formatBytes(tunnel.totalBytes)} · ${formatBytes(tunnel.bytesPerSecond)}/s · 1 req",
                    style = MaterialTheme.typography.labelSmall,
                    color = TunnelCyan
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(4.dp), color = TunnelCyan)
            }
        } else if (!item.errorMessage.isNullOrBlank() && item.downloadStatus == DownloadStatus.FAILED) {
            Text(item.errorMessage, style = MaterialTheme.typography.labelSmall, color = DangerRed, maxLines = 2)
        }
    }
}
