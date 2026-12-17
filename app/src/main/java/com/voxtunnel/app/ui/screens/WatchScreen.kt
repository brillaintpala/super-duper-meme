package com.voxtunnel.app.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.voxtunnel.app.data.model.AppSettings
import com.voxtunnel.app.data.model.CaptionCue
import com.voxtunnel.app.data.model.CaptionDisplayMode
import com.voxtunnel.app.data.model.DownloadStatus
import com.voxtunnel.app.data.model.DubbingProgress
import com.voxtunnel.app.data.model.LanguageCatalog
import com.voxtunnel.app.data.model.OfflineTtsMode
import com.voxtunnel.app.data.model.TunnelProgress
import com.voxtunnel.app.data.model.TunnelState
import com.voxtunnel.app.data.model.VideoLibraryItem
import com.voxtunnel.app.data.model.formatBytes
import com.voxtunnel.app.data.model.formatDuration
import com.voxtunnel.app.data.storage.SettingsRepository.K
import com.voxtunnel.app.ui.MainViewModel
import com.voxtunnel.app.ui.components.MiniTag
import com.voxtunnel.app.ui.components.QuickTogglesBar
import com.voxtunnel.app.ui.components.VideoPlayerSection
import com.voxtunnel.app.ui.theme.DangerRed
import com.voxtunnel.app.ui.theme.NvGreenBright
import com.voxtunnel.app.ui.theme.OfflineAmber
import com.voxtunnel.app.ui.theme.TunnelCyan
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WatchScreen(
    viewModel: MainViewModel,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val watch by viewModel.watch.collectAsStateWithLifecycle()
    val playerState by viewModel.playerController.state.collectAsStateWithLifecycle()
    val dubProgress by viewModel.dubProgress.collectAsStateWithLifecycle()
    val stats by viewModel.requestStats.collectAsStateWithLifecycle()
    val progressMap by viewModel.tunnelProgressMap.collectAsStateWithLifecycle()
    val library by viewModel.libraryItems.collectAsStateWithLifecycle()

    val activeVideo = watch.activeVideo
    val activeTunnel = activeVideo?.let { progressMap[it.videoId] }
    var studioTab by remember { mutableIntStateOf(0) } // 0 = Dub, 1 = Mixer, 2 = Captions
    var editingCue by remember { mutableStateOf<CaptionCue?>(null) }

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importLocalVideo(uri)
    }
    val subPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importSubtitleFile(uri)
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Brand Header
        item("header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            Brush.linearGradient(listOf(NvGreenBright, TunnelCyan))
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = Color(0xFF061006), modifier = Modifier.size(21.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("VoxTunnel", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        text = if (settings.offlineMode) "Offline Mode · Zero Network"
                        else if (settings.canUseNvidiaAi) "NVIDIA AI · Single-Request Tunnel"
                        else "Offline TTS · Single-Request Tunnel",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (settings.offlineMode) OfflineAmber else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (settings.showRequestBadge) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(999.dp))
                            .clickable { viewModel.setShowRequestInspector(true) }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Rounded.Lan, null, tint = TunnelCyan, modifier = Modifier.size(14.dp))
                        Text(
                            text = "${stats.videoCount}v / ${stats.totalCount}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = TunnelCyan
                        )
                    }
                }
            }
        }

        // URL Input Bar
        item("url_bar") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = watch.urlInput,
                        onValueChange = viewModel::setUrlInput,
                        placeholder = { Text("Paste YouTube link, ID, or MP4 URL…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = { Icon(Icons.Rounded.Link, null, modifier = Modifier.size(19.dp)) },
                        trailingIcon = {
                            if (watch.urlInput.isNotEmpty()) {
                                IconButton(onClick = { viewModel.setUrlInput("") }) {
                                    Icon(Icons.Rounded.Close, "Clear", modifier = Modifier.size(18.dp))
                                }
                            } else {
                                IconButton(onClick = {
                                    val txt = clipboard.getText()?.text.orEmpty()
                                    if (txt.isNotBlank()) viewModel.setUrlInput(txt)
                                }) {
                                    Icon(Icons.Rounded.ContentPaste, "Paste", modifier = Modifier.size(18.dp))
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { viewModel.loadVideoFromInput() }),
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { viewModel.loadVideoFromInput() },
                        enabled = !watch.isLoading,
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        modifier = Modifier.height(54.dp)
                    ) {
                        if (watch.isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Text("Load", fontWeight = FontWeight.Bold)
                        }
                    }
                }
                if (!watch.loadError.isNullOrBlank()) {
                    Text(
                        text = watch.loadError!!,
                        color = DangerRed,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(DangerRed.copy(alpha = 0.12f))
                            .padding(10.dp)
                    )
                }
            }
        }

        // Video Player or Starter Hero
        item("player") {
            if (activeVideo != null) {
                VideoPlayerSection(
                    playerController = viewModel.playerController,
                    playerState = playerState,
                    activeVideo = activeVideo,
                    tunnelProgress = activeTunnel,
                    settings = settings,
                    isFullscreen = false,
                    videoReqCount = stats.videoCount,
                    onToggleFullscreen = { viewModel.setFullscreen(true) },
                    onToggleDubbing = { viewModel.updateSettings { it[K.DUBBING_ENABLED] = !settings.dubbingEnabled } },
                    onToggleCaptions = { viewModel.updateSettings { it[K.CAPTIONS_ENABLED] = !settings.captionsEnabled } },
                    onCycleSpeed = {
                        val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
                        val next = speeds[(speeds.indexOfFirst { it >= settings.playbackSpeed }.coerceAtLeast(0) + 1) % speeds.size]
                        viewModel.updateSettings { it[K.PLAYBACK_SPEED] = next }
                    },
                    onOpenRequestInspector = { viewModel.setShowRequestInspector(true) }
                )
            } else {
                StarterCard(
                    hasNvidiaKey = settings.hasNvidiaKey,
                    onImportLocal = { videoPicker.launch(arrayOf("video/*")) },
                    onPasteAndLoad = {
                        val txt = clipboard.getText()?.text.orEmpty()
                        if (txt.isNotBlank()) viewModel.loadVideoFromInput(txt)
                    },
                    onOpenSettings = onOpenSettings
                )
            }
        }

        // 1-Tap Quick Toggles Bar (everything toggleable ON/OFF!)
        item("quick_toggles") {
            QuickTogglesBar(
                settings = settings,
                onToggleDub = { viewModel.updateSettings { it[K.DUBBING_ENABLED] = !settings.dubbingEnabled } },
                onToggleCaptions = { viewModel.updateSettings { it[K.CAPTIONS_ENABLED] = !settings.captionsEnabled } },
                onCycleCaptionMode = {
                    val modes = CaptionDisplayMode.entries
                    val next = modes[(modes.indexOf(settings.captionDisplayMode) + 1) % modes.size]
                    viewModel.updateSettings { it[K.CAPTION_MODE] = next.name }
                },
                onToggleOffline = { viewModel.updateSettings { it[K.OFFLINE_MODE] = !settings.offlineMode } },
                onToggleAutoDownload = { viewModel.updateSettings { it[K.AUTO_LOAD_DOWNLOAD] = !settings.autoLoadDownloadMode } },
                onToggleSingleReq = { viewModel.updateSettings { it[K.STRICT_SINGLE_REQ] = !settings.strictSingleRequest } },
                onToggleHwTunnel = { viewModel.updateSettings { it[K.HW_TUNNEL] = !settings.hardwareTunnelingEnabled } },
                onToggleNvidiaAi = {
                    if (settings.preferOfflineDubbing) {
                        viewModel.updateSettings {
                            it[K.PREFER_OFFLINE_DUB] = false
                            it[K.NVIDIA_ENABLED] = true
                        }
                    } else {
                        viewModel.updateSettings { it[K.NVIDIA_ENABLED] = !settings.nvidiaAiEnabled }
                    }
                },
                onToggleMuteOrig = { viewModel.updateSettings { it[K.MUTE_ORIG] = !settings.muteOriginalWhileDubbing } },
                onToggleProxy = { viewModel.updateSettings { it[K.PROXY_ENABLED] = !settings.proxyEnabled } }
            )
        }

        // Active video details + Download bar + Studio tabs
        if (activeVideo != null) {
            item("video_info") {
                VideoInfoAndDownloadCard(
                    video = activeVideo,
                    tunnel = activeTunnel,
                    extractorUsed = watch.extracted?.extractorUsed,
                    streams = watch.extracted?.streams.orEmpty(),
                    selectedStreamId = watch.selectedStream?.id,
                    onSelectStream = viewModel::selectStream,
                    onDownload = viewModel::startOrSaveDownload,
                    onCancelDownload = { viewModel.cancelDownload(activeVideo.videoId) }
                )
            }

            // Studio segmented switcher
            item("studio_tabs") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    StudioTabButton("AI Dub", Icons.Rounded.RecordVoiceOver, studioTab == 0, Modifier.weight(1f)) { studioTab = 0 }
                    StudioTabButton("Mixer", Icons.Rounded.Tune, studioTab == 1, Modifier.weight(1f)) { studioTab = 1 }
                    StudioTabButton("Captions (${watch.captions.size})", Icons.Rounded.ClosedCaption, studioTab == 2, Modifier.weight(1f)) { studioTab = 2 }
                }
            }

            when (studioTab) {
                0 -> item("tab_dub") {
                    DubStudioCard(
                        video = activeVideo,
                        settings = settings,
                        dubProgress = dubProgress,
                        captionCount = watch.captions.size,
                        onPickLanguage = { viewModel.setShowLanguagePicker(true) },
                        onStartDub = { viewModel.startDubbing(translateOnly = false) },
                        onTranslateOnly = { viewModel.startDubbing(translateOnly = true) },
                        onCancelDub = viewModel::cancelDubbing,
                        onActivateTrack = viewModel::activateDubTrack,
                        onDeleteTrack = { viewModel.deleteDubTrack(activeVideo.videoId, it) },
                        onToggleOfflineMode = { viewModel.updateSettings { it[K.PREFER_OFFLINE_DUB] = !settings.preferOfflineDubbing } },
                        onOpenSettings = onOpenSettings
                    )
                }

                1 -> item("tab_mixer") {
                    MixerCard(
                        settings = settings,
                        onUpdate = viewModel::updateSettings,
                        onImportSub = { subPicker.launch(arrayOf("*/*")) },
                        onExportSub = {
                            viewModel.createExportSrtIntent()?.let {
                                context.startActivity(Intent.createChooser(it, "Export Captions (SRT)"))
                            }
                        }
                    )
                }

                2 -> {
                    item("captions_toolbar") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surface)
                                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = { subPicker.launch(arrayOf("*/*")) },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                                ) {
                                    Icon(Icons.Rounded.UploadFile, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text("Import SRT/VTT", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                                }
                                OutlinedButton(
                                    onClick = {
                                        viewModel.createExportSrtIntent()?.let {
                                            context.startActivity(Intent.createChooser(it, "Export SRT"))
                                        }
                                    },
                                    enabled = watch.captions.isNotEmpty(),
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                                ) {
                                    Icon(Icons.Rounded.Share, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text("Export SRT", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                                }
                            }

                            if (watch.availableCaptionTracks.isNotEmpty()) {
                                Text("YouTube Caption Tracks (1 GET each):", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    watch.availableCaptionTracks.forEach { track ->
                                        val selected = watch.selectedCaptionTrack?.url == track.url
                                        val label = track.label + if (track.isAutoGenerated) " (auto)" else ""
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (selected) TunnelCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (selected) TunnelCyan.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant)
                                                .border(1.dp, if (selected) TunnelCyan else MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
                                                .clickable { viewModel.loadCaptionTrack(activeVideo, track) }
                                                .padding(horizontal = 9.dp, vertical = 6.dp)
                                        )
                                    }
                                }
                            }
                            if (watch.isFetchingCaptions) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }

                    if (watch.captions.isEmpty()) {
                        item("captions_empty") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.surface)
                                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "No captions loaded yet. Pick a YouTube track above, import an SRT/VTT file, or tap Dub Video to transcribe with NVIDIA Parakeet ASR.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        items(watch.captions, key = { it.index }) { cue ->
                            val isActive = playerState.activeCue?.index == cue.index
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (isActive) NvGreenBright.copy(alpha = 0.13f)
                                        else MaterialTheme.colorScheme.surface
                                    )
                                    .border(
                                        1.dp,
                                        if (isActive) NvGreenBright.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outlineVariant,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable { viewModel.playerController.seekTo(cue.startMs) }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Text(
                                    text = formatDuration(cue.startMs),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = if (isActive) NvGreenBright else TunnelCyan,
                                    modifier = Modifier.width(46.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    if (!cue.translatedText.isNullOrBlank()) {
                                        Text(cue.translatedText, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                        Text(
                                            cue.originalText,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    } else {
                                        Text(cue.originalText, style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                                IconButton(onClick = { editingCue = cue }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Rounded.Edit, "Edit cue", modifier = Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        } else if (library.isNotEmpty()) {
            // Quick resume recent offline videos right from Watch tab
            item("recent_header") {
                Text("Recent Offline & Saved", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(library.take(4), key = { it.videoId }) { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                        .clickable { viewModel.openLibraryVideo(item) }
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, tint = MaterialTheme.colorScheme.primary)
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            if (item.isPlayableOffline) MiniTag("OFFLINE", OfflineAmber)
                            item.dubTracks.take(2).forEach { MiniTag(it.languageCode.uppercase(), NvGreenBright) }
                            if (item.hasSourceCaptions) MiniTag("CC", TunnelCyan)
                        }
                    }
                }
            }
        }

        item("bottom_pad") { Spacer(Modifier.height(16.dp)) }
    }

    editingCue?.let { cue ->
        var text by remember(cue) { mutableStateOf(cue.translatedText ?: cue.originalText) }
        AlertDialog(
            onDismissRequest = { editingCue = null },
            title = { Text("Edit Cue (${formatDuration(cue.startMs)})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(cue.originalText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        label = { Text("Translated / Spoken text") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            dismissButton = { TextButton(onClick = { editingCue = null }) { Text("Cancel") } },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.updateCueText(cue.index, text)
                    editingCue = null
                }) { Text("Save") }
            }
        )
    }
}

@Composable
private fun StarterCard(
    hasNvidiaKey: Boolean,
    onImportLocal: () -> Unit,
    onPasteAndLoad: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(
                Brush.verticalGradient(
                    listOf(
                        MaterialTheme.colorScheme.surface,
                        MaterialTheme.colorScheme.surfaceVariant
                    )
                )
            )
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MiniTag("1-REQ TUNNEL", TunnelCyan)
            MiniTag("NVIDIA AI FREE", NvGreenBright)
            MiniTag("OFFLINE READY", OfflineAmber)
        }
        Text("Watch, Download & Dub in One Stream", style = MaterialTheme.typography.headlineSmall)
        Text(
            text = "Paste or share any YouTube link. VoxTunnel opens a single HTTP GET tunnel shared by both the player and offline download, then dubs with NVIDIA NIM (Llama / Riva / Magpie TTS) or 100% offline ML Kit + device TTS.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onPasteAndLoad, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                Icon(Icons.Rounded.ContentPaste, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Paste & Load")
            }
            FilledTonalButton(onClick = onImportLocal, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                Icon(Icons.Rounded.FolderOpen, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Local Video")
            }
        }
        if (!hasNvidiaKey) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(NvGreenBright.copy(alpha = 0.1f))
                    .border(1.dp, NvGreenBright.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                    .clickable(onClick = onOpenSettings)
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.AutoAwesome, null, tint = NvGreenBright, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Add your free NVIDIA API key (build.nvidia.com) in Settings for AI dubbing — or dub offline right away!",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun VideoInfoAndDownloadCard(
    video: VideoLibraryItem,
    tunnel: TunnelProgress?,
    extractorUsed: String?,
    streams: List<com.voxtunnel.app.data.model.StreamCandidate>,
    selectedStreamId: String?,
    onSelectStream: (com.voxtunnel.app.data.model.StreamCandidate) -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(video.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (video.author.isNotBlank()) {
                Text(
                    text = video.author,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
            if (video.durationSeconds > 0L) MiniTag(formatDuration(video.durationSeconds * 1000L), MaterialTheme.colorScheme.onSurfaceVariant)
            if (!extractorUsed.isNullOrBlank()) MiniTag(extractorUsed, TunnelCyan)
            Spacer(Modifier.weight(1f))
            if (video.isPlayableOffline) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Rounded.CheckCircle, null, tint = NvGreenBright, modifier = Modifier.size(16.dp))
                    Text("Saved", style = MaterialTheme.typography.labelSmall, color = NvGreenBright)
                }
            } else if (tunnel != null && (tunnel.state == TunnelState.STREAMING || tunnel.state == TunnelState.CONNECTING)) {
                TextButton(onClick = onCancelDownload, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                    Text("Cancel", color = DangerRed, style = MaterialTheme.typography.labelSmall)
                }
            } else {
                FilledTonalButton(
                    onClick = onDownload,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(30.dp)
                ) {
                    Icon(Icons.Rounded.Download, null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Save", style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        // Single-request download progress bar (shared with player)
        if (tunnel != null && (tunnel.state == TunnelState.STREAMING || tunnel.state == TunnelState.CONNECTING)) {
            if (tunnel.totalBytes > 0L) {
                LinearProgressIndicator(
                    progress = { tunnel.fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = TunnelCyan
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(5.dp), color = TunnelCyan)
            }
            val pct = if (tunnel.totalBytes > 0L) "${(tunnel.fraction * 100f).roundToInt()}%" else "…"
            val speed = if (tunnel.bytesPerSecond > 0L) " · ${formatBytes(tunnel.bytesPerSecond)}/s" else ""
            Text(
                text = "Auto-download sharing player stream: $pct (${formatBytes(tunnel.downloadedBytes)} / ${formatBytes(tunnel.totalBytes)})$speed · ${tunnel.httpRequestCount} req",
                style = MaterialTheme.typography.labelSmall,
                color = TunnelCyan
            )
        } else if (video.downloadStatus == DownloadStatus.COMPLETED && video.totalBytes > 0L) {
            Text(
                text = "Playing from offline storage (${formatBytes(video.totalBytes)}) · 0 network requests",
                style = MaterialTheme.typography.labelSmall,
                color = OfflineAmber
            )
        }

        // Quality selector (only when multiple single-request muxed formats exist & not yet offline)
        if (streams.size > 1 && !video.isPlayableOffline) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                streams.forEach { st ->
                    val sel = st.id == selectedStreamId
                    Text(
                        text = st.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (sel) NvGreenBright else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (sel) NvGreenBright.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant)
                            .clickable { onSelectStream(st) }
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun StudioTabButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) MaterialTheme.colorScheme.surface else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon,
            null,
            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DubStudioCard(
    video: VideoLibraryItem,
    settings: AppSettings,
    dubProgress: DubbingProgress,
    captionCount: Int,
    onPickLanguage: () -> Unit,
    onStartDub: () -> Unit,
    onTranslateOnly: () -> Unit,
    onCancelDub: () -> Unit,
    onActivateTrack: (String?) -> Unit,
    onDeleteTrack: (String) -> Unit,
    onToggleOfflineMode: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val target = LanguageCatalog.byCode(settings.targetLanguage)
    val engineSummary = buildString {
        if (settings.canUseNvidiaAi) {
            append("NVIDIA NIM (${settings.nvidiaTranslationModel.substringAfterLast('/')})")
            append(" + ")
            if (settings.nvidiaMagpieTtsEnabled && target.supportsMagpieTts) {
                append("Magpie TTS (${settings.nvidiaMagpieSpeaker})")
            } else {
                append(if (settings.offlineTtsMode == OfflineTtsMode.PRERENDER_WAV) "Offline TTS WAV" else "Live Device TTS")
            }
        } else {
            append(if (settings.offlineMlKitTranslationEnabled && target.supportsMlKitOffline) "ML Kit Offline" else "Direct Captions")
            append(" + ")
            append(if (settings.offlineTtsMode == OfflineTtsMode.PRERENDER_WAV) "Offline TTS WAV" else "Live Device TTS")
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Target Language Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .clickable(onClick = onPickLanguage)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.Translate, null, tint = NvGreenBright)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Target Language", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${target.name} (${target.nativeName})", style = MaterialTheme.typography.titleSmall)
                Text(engineSummary, style = MaterialTheme.typography.labelSmall, color = TunnelCyan, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text("Change", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }

        // Action Buttons
        if (dubProgress.isRunning) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(NvGreenBright.copy(alpha = 0.08f))
                    .border(1.dp, NvGreenBright.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(dubProgress.stage, style = MaterialTheme.typography.titleSmall, color = NvGreenBright, modifier = Modifier.weight(1f))
                    Text("${(dubProgress.fraction * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                }
                LinearProgressIndicator(
                    progress = { dubProgress.fraction },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(999.dp)),
                    color = NvGreenBright
                )
                Text(dubProgress.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = onCancelDub, modifier = Modifier.align(Alignment.End)) {
                    Text("Cancel", color = DangerRed)
                }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onStartDub,
                    modifier = Modifier.weight(1.3f),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (settings.canUseNvidiaAi) NvGreenBright else OfflineAmber,
                        contentColor = Color(0xFF0A1400)
                    )
                ) {
                    Icon(if (settings.canUseNvidiaAi) Icons.Rounded.AutoAwesome else Icons.Rounded.CloudOff, null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (settings.canUseNvidiaAi) "Dub with AI" else "Dub Offline", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onTranslateOnly,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Captions Only", maxLines = 1)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Prefer Offline Engine ($captionCount cues)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onOpenSettings) { Text("API & Voice", style = MaterialTheme.typography.labelSmall) }
                Switch(checked = settings.preferOfflineDubbing, onCheckedChange = { onToggleOfflineMode() })
            }
        }

        // Saved Dub Tracks for this video
        if (video.dubTracks.isNotEmpty()) {
            HorizontalDivider()
            Text("Saved Tracks (Offline Ready)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val origSel = video.activeDubLang == null
                TrackChip(
                    label = "Original",
                    selected = origSel,
                    onClick = { onActivateTrack(null) },
                    onDelete = null
                )
                video.dubTracks.forEach { t ->
                    val sel = video.activeDubLang.equals(t.languageCode, true)
                    TrackChip(
                        label = "${t.languageName}${if (t.hasWavFile) " · WAV" else " · Live"}",
                        selected = sel,
                        onClick = { onActivateTrack(t.languageCode) },
                        onDelete = { onDeleteTrack(t.languageCode) }
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackChip(label: String, selected: Boolean, onClick: () -> Unit, onDelete: (() -> Unit)?) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) NvGreenBright.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, if (selected) NvGreenBright else MaterialTheme.colorScheme.outline, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(start = 10.dp, end = if (onDelete != null) 4.dp else 10.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = if (selected) NvGreenBright else MaterialTheme.colorScheme.onSurface)
        if (onDelete != null) {
            IconButton(onClick = onDelete, modifier = Modifier.size(20.dp)) {
                Icon(Icons.Rounded.Delete, "Delete track", modifier = Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun MixerCard(
    settings: AppSettings,
    onUpdate: ((androidx.datastore.preferences.core.MutablePreferences) -> Unit) -> Unit,
    onImportSub: () -> Unit,
    onExportSub: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SliderRow("Original Video Volume", "${(settings.originalVolume * 100).roundToInt()}%", settings.originalVolume, 0f..1f) { v ->
            onUpdate { it[K.ORIG_VOL] = v }
        }
        SliderRow("Dubbed Voice Volume", "${(settings.dubVolume * 100).roundToInt()}%", settings.dubVolume, 0f..1f) { v ->
            onUpdate { it[K.DUB_VOL] = v }
        }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Auto-Duck Original Audio", style = MaterialTheme.typography.bodyMedium)
                Text("Lower original volume while dub voice speaks", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = settings.autoDuckOriginal, onCheckedChange = { v -> onUpdate { it[K.AUTO_DUCK] = v } })
        }
        if (settings.autoDuckOriginal) {
            SliderRow("Ducked Level", "${(settings.duckVolume * 100).roundToInt()}%", settings.duckVolume, 0f..0.6f) { v ->
                onUpdate { it[K.DUCK_VOL] = v }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Dub Sync Offset", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { onUpdate { it[K.DUB_OFFSET] = (settings.dubSyncOffsetMs - 100L).coerceAtLeast(-5000L) } }) { Text("−100ms") }
            Text("${settings.dubSyncOffsetMs}ms", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelMedium)
            TextButton(onClick = { onUpdate { it[K.DUB_OFFSET] = (settings.dubSyncOffsetMs + 100L).coerceAtMost(5000L) } }) { Text("+100ms") }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = onImportSub, modifier = Modifier.weight(1f)) {
                Text("Import SRT/VTT")
            }
            OutlinedButton(onClick = onExportSub, modifier = Modifier.weight(1f)) {
                Text("Export SRT")
            }
        }
    }
}

@Composable
private fun SliderRow(label: String, valueText: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodySmall)
            Text(valueText, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = TunnelCyan)
        }
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
    }
}
