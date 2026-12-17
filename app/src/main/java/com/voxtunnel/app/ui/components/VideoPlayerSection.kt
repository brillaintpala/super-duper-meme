package com.voxtunnel.app.ui.components

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.ClosedCaptionDisabled
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.VoiceOverOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.voxtunnel.app.data.model.AppSettings
import com.voxtunnel.app.data.model.TunnelProgress
import com.voxtunnel.app.data.model.TunnelState
import com.voxtunnel.app.data.model.VideoLibraryItem
import com.voxtunnel.app.data.model.formatBytes
import com.voxtunnel.app.data.model.formatDuration
import com.voxtunnel.app.player.PlayerController
import com.voxtunnel.app.player.PlayerUiState
import com.voxtunnel.app.ui.theme.DangerRed
import com.voxtunnel.app.ui.theme.NvGreenBright
import com.voxtunnel.app.ui.theme.OfflineAmber
import com.voxtunnel.app.ui.theme.TunnelCyan
import kotlinx.coroutines.delay

@OptIn(UnstableApi::class)
@Composable
fun VideoPlayerSection(
    playerController: PlayerController,
    playerState: PlayerUiState,
    activeVideo: VideoLibraryItem?,
    tunnelProgress: TunnelProgress?,
    settings: AppSettings,
    isFullscreen: Boolean,
    videoReqCount: Int,
    onToggleFullscreen: () -> Unit,
    onToggleDubbing: () -> Unit,
    onToggleCaptions: () -> Unit,
    onCycleSpeed: () -> Unit,
    onOpenRequestInspector: () -> Unit,
    modifier: Modifier = Modifier
) {
    var controlsVisible by remember { mutableStateOf(true) }
    var resizeMode by remember { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var seekFlashText by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(controlsVisible, playerState.isPlaying) {
        if (controlsVisible && playerState.isPlaying) {
            delay(3600L)
            controlsVisible = false
        }
    }

    LaunchedEffect(seekFlashText) {
        if (seekFlashText != null) {
            delay(650L)
            seekFlashText = null
        }
    }

    val containerMod = if (isFullscreen) {
        modifier
            .fillMaxSize()
            .background(Color.Black)
    } else {
        modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.Black)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
    }

    Box(modifier = containerMod) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = playerController.videoPlayer
                    useController = false
                    this.resizeMode = resizeMode
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
            },
            update = { view ->
                if (view.player !== playerController.videoPlayer) {
                    view.player = playerController.videoPlayer
                }
                if (view.resizeMode != resizeMode) {
                    view.resizeMode = resizeMode
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // Tap / double-tap gesture layer
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { controlsVisible = !controlsVisible },
                        onDoubleTap = { offset ->
                            val isLeft = offset.x < size.width / 2f
                            if (isLeft) {
                                playerController.seekBy(-10_000L)
                                seekFlashText = "−10s"
                            } else {
                                playerController.seekBy(10_000L)
                                seekFlashText = "+10s"
                            }
                        }
                    )
                }
        )

        // Caption Overlay
        if (settings.captionsEnabled) {
            val cueText = playerState.activeCue?.textFor(settings.captionDisplayMode)
            if (!cueText.isNullOrBlank()) {
                val extraBottom = if (controlsVisible) 58.dp else 0.dp
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(
                            start = 16.dp,
                            end = 16.dp,
                            bottom = settings.captionBottomPaddingDp.dp + extraBottom
                        )
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = settings.captionBgOpacity.coerceIn(0f, 1f)))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = cueText,
                        color = Color.White,
                        fontSize = settings.captionFontSizeSp.coerceIn(11f, 30f).sp,
                        fontWeight = if (settings.captionBold) FontWeight.SemiBold else FontWeight.Normal,
                        lineHeight = (settings.captionFontSizeSp * 1.32f).sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        // Top live tunnel / request badge (always visible when enabled and not distracting, or with controls)
        if (settings.showRequestBadge) {
            val isOffline = activeVideo?.isPlayableOffline == true && (tunnelProgress == null || tunnelProgress.state == TunnelState.COMPLETED)
            val badgeText = when {
                isOffline -> "OFFLINE · 0 REQ"
                tunnelProgress != null && tunnelProgress.state == TunnelState.STREAMING -> {
                    val bytes = if (tunnelProgress.totalBytes > 0L) {
                        "${formatBytes(tunnelProgress.downloadedBytes)}/${formatBytes(tunnelProgress.totalBytes)}"
                    } else formatBytes(tunnelProgress.downloadedBytes)
                    "TUNNEL · ${tunnelProgress.httpRequestCount} REQ · $bytes"
                }
                tunnelProgress != null && tunnelProgress.state == TunnelState.CONNECTING -> "TUNNEL · 1 REQ · CONNECTING"
                else -> "${playerState.currentSourceLabel.uppercase().ifBlank { "READY" }} · $videoReqCount REQ"
            }
            val badgeColor = when {
                isOffline -> OfflineAmber
                tunnelProgress?.state == TunnelState.STREAMING || tunnelProgress?.state == TunnelState.CONNECTING -> TunnelCyan
                else -> NvGreenBright
            }

            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.Black.copy(alpha = 0.68f))
                        .border(1.dp, badgeColor.copy(alpha = 0.6f), RoundedCornerShape(999.dp))
                        .clickable(onClick = onOpenRequestInspector)
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = badgeText,
                        color = badgeColor,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1
                    )
                }
                if (playerState.isHardwareTunnelActive) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.Black.copy(alpha = 0.62f))
                            .padding(horizontal = 7.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "HW",
                            color = NvGreenBright,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
                if (settings.dubbingEnabled && (playerState.hasLoadedDubWav || playerState.isLiveTtsSpeaking)) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(NvGreenBright.copy(alpha = 0.22f))
                            .border(1.dp, NvGreenBright.copy(alpha = 0.65f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 7.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = if (playerState.hasLoadedDubWav) "DUB WAV" else "LIVE TTS",
                            color = NvGreenBright,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }
        }

        // Seek flash indicator
        if (seekFlashText != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 18.dp, vertical = 10.dp)
            ) {
                Text(
                    text = seekFlashText!!,
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Buffering / waiting for single-request seek catch-up
        val waitingByte = tunnelProgress?.waitingForByte
        if (playerState.isBuffering || (tunnelProgress?.state == TunnelState.CONNECTING)) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    strokeWidth = 2.5.dp,
                    color = TunnelCyan
                )
                if (waitingByte != null && tunnelProgress.totalBytes > 0L) {
                    val targetPct = ((waitingByte * 100L) / tunnelProgress.totalBytes).coerceIn(0, 100)
                    val curPct = (tunnelProgress.fraction * 100f).toInt().coerceIn(0, 100)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Single-req buffering: $curPct% → $targetPct%",
                        color = TunnelCyan,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }

        // Error overlay
        val err = playerState.playerError ?: tunnelProgress?.takeIf { it.state == TunnelState.FAILED }?.errorMessage
        if (!err.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(16.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.85f))
                    .border(1.dp, DangerRed, RoundedCornerShape(12.dp))
                    .padding(14.dp)
            ) {
                Text(
                    text = err,
                    color = Color(0xFFFCA5A5),
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center
                )
            }
        }

        // Controls Overlay
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.55f),
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.78f)
                            )
                        )
                    )
            ) {
                // Top-right quick icon buttons
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isFullscreen && activeVideo != null) {
                        Text(
                            text = activeVideo.title,
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .padding(end = 12.dp)
                                .weight(1f, fill = false)
                        )
                    }
                    IconButton(onClick = onToggleDubbing, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = if (settings.dubbingEnabled) Icons.Rounded.RecordVoiceOver else Icons.Rounded.VoiceOverOff,
                            contentDescription = "Toggle Dubbing",
                            tint = if (settings.dubbingEnabled) NvGreenBright else Color.White.copy(alpha = 0.7f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(onClick = onToggleCaptions, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = if (settings.captionsEnabled) Icons.Rounded.ClosedCaption else Icons.Rounded.ClosedCaptionDisabled,
                            contentDescription = "Toggle Captions",
                            tint = if (settings.captionsEnabled) TunnelCyan else Color.White.copy(alpha = 0.7f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.White.copy(alpha = 0.14f))
                            .clickable(onClick = onCycleSpeed)
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = "${settings.playbackSpeed}x",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    IconButton(
                        onClick = {
                            resizeMode = if (resizeMode == AspectRatioFrameLayout.RESIZE_MODE_FIT) {
                                AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                            } else AspectRatioFrameLayout.RESIZE_MODE_FIT
                        },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AspectRatio,
                            contentDescription = "Resize",
                            tint = Color.White,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }

                // Center transport controls
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { playerController.seekBy(-10_000L) },
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f))
                    ) {
                        Icon(Icons.Rounded.Replay10, contentDescription = "Back 10s", tint = Color.White)
                    }
                    IconButton(
                        onClick = { playerController.togglePlayPause() },
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(NvGreenBright)
                    ) {
                        Icon(
                            imageVector = if (playerState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (playerState.isPlaying) "Pause" else "Play",
                            tint = Color(0xFF0A1400),
                            modifier = Modifier.size(34.dp)
                        )
                    }
                    IconButton(
                        onClick = { playerController.seekBy(10_000L) },
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f))
                    ) {
                        Icon(Icons.Rounded.Forward10, contentDescription = "Forward 10s", tint = Color.White)
                    }
                }

                // Bottom seekbar + time + fullscreen
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    val dur = playerState.durationMs.coerceAtLeast(1L)
                    val playFrac = (playerState.positionMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                    val bufFrac = when {
                        activeVideo?.isPlayableOffline == true -> 1f
                        tunnelProgress != null && tunnelProgress.totalBytes > 0L -> tunnelProgress.fraction
                        else -> 0f
                    }
                    TunnelSeekBar(
                        progress = playFrac,
                        buffered = bufFrac,
                        onSeek = { frac -> playerController.seekTo((frac * dur).toLong()) }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${formatDuration(playerState.positionMs)} / ${formatDuration(playerState.durationMs)}",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall
                        )
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = onToggleFullscreen, modifier = Modifier.size(32.dp)) {
                            Icon(
                                imageVector = if (isFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                                contentDescription = "Fullscreen",
                                tint = Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TunnelSeekBar(
    progress: Float,
    buffered: Float,
    onSeek: (Float) -> Unit
) {
    var dragging by remember { mutableStateOf(false) }
    var dragFrac by remember { mutableFloatStateOf(progress) }
    val shown = if (dragging) dragFrac else progress

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(22.dp)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val f = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onSeek(f)
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        dragging = true
                        dragFrac = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        dragFrac = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    },
                    onDragEnd = {
                        dragging = false
                        onSeek(dragFrac)
                    },
                    onDragCancel = { dragging = false }
                )
            }
    ) {
        val trackH = 4.dp.toPx()
        val cy = size.height / 2f
        val r = CornerRadius(trackH / 2f, trackH / 2f)
        // Base track
        drawRoundRect(
            color = Color.White.copy(alpha = 0.24f),
            topLeft = Offset(0f, cy - trackH / 2f),
            size = Size(size.width, trackH),
            cornerRadius = r
        )
        // Single-request buffered fraction (cyan)
        if (buffered > 0f) {
            drawRoundRect(
                color = TunnelCyan.copy(alpha = 0.55f),
                topLeft = Offset(0f, cy - trackH / 2f),
                size = Size(size.width * buffered.coerceIn(0f, 1f), trackH),
                cornerRadius = r
            )
        }
        // Played fraction (NVIDIA green)
        val playW = size.width * shown.coerceIn(0f, 1f)
        drawRoundRect(
            color = NvGreenBright,
            topLeft = Offset(0f, cy - trackH / 2f),
            size = Size(playW, trackH),
            cornerRadius = r
        )
        // Thumb
        drawCircle(
            color = NvGreenBright,
            radius = if (dragging) 7.5.dp.toPx() else 5.5.dp.toPx(),
            center = Offset(playW, cy)
        )
    }
}
