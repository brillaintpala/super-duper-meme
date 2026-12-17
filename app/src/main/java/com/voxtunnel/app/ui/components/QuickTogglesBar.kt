package com.voxtunnel.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.LooksOne
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VpnLock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.voxtunnel.app.data.model.AppSettings
import com.voxtunnel.app.data.model.CaptionDisplayMode
import com.voxtunnel.app.ui.theme.NvGreenBright
import com.voxtunnel.app.ui.theme.OfflineAmber
import com.voxtunnel.app.ui.theme.TunnelCyan

@Composable
fun QuickTogglesBar(
    settings: AppSettings,
    onToggleDub: () -> Unit,
    onToggleCaptions: () -> Unit,
    onCycleCaptionMode: () -> Unit,
    onToggleOffline: () -> Unit,
    onToggleAutoDownload: () -> Unit,
    onToggleSingleReq: () -> Unit,
    onToggleHwTunnel: () -> Unit,
    onToggleNvidiaAi: () -> Unit,
    onToggleMuteOrig: () -> Unit,
    onToggleProxy: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TogglePill(
            label = if (settings.dubbingEnabled) "Dub ON" else "Dub OFF",
            icon = Icons.Rounded.RecordVoiceOver,
            active = settings.dubbingEnabled,
            accent = NvGreenBright,
            onClick = onToggleDub
        )
        TogglePill(
            label = if (settings.captionsEnabled) "Captions ON" else "Captions OFF",
            icon = Icons.Rounded.ClosedCaption,
            active = settings.captionsEnabled,
            accent = TunnelCyan,
            onClick = onToggleCaptions
        )
        TogglePill(
            label = when (settings.captionDisplayMode) {
                CaptionDisplayMode.TRANSLATED -> "CC: Dub"
                CaptionDisplayMode.ORIGINAL -> "CC: Orig"
                CaptionDisplayMode.DUAL -> "CC: Dual"
            },
            icon = Icons.Rounded.Subtitles,
            active = settings.captionsEnabled && settings.captionDisplayMode == CaptionDisplayMode.DUAL,
            accent = TunnelCyan,
            onClick = onCycleCaptionMode
        )
        TogglePill(
            label = if (settings.offlineMode) "Offline ON" else "Offline",
            icon = Icons.Rounded.CloudOff,
            active = settings.offlineMode,
            accent = OfflineAmber,
            onClick = onToggleOffline
        )
        TogglePill(
            label = "Auto-DL",
            icon = Icons.Rounded.DownloadForOffline,
            active = settings.autoLoadDownloadMode,
            accent = TunnelCyan,
            onClick = onToggleAutoDownload
        )
        TogglePill(
            label = "1-Req",
            icon = Icons.Rounded.LooksOne,
            active = settings.strictSingleRequest,
            accent = TunnelCyan,
            onClick = onToggleSingleReq
        )
        TogglePill(
            label = "HW Tunnel",
            icon = Icons.Rounded.Memory,
            active = settings.hardwareTunnelingEnabled,
            accent = NvGreenBright,
            onClick = onToggleHwTunnel
        )
        TogglePill(
            label = if (settings.nvidiaAiEnabled && !settings.preferOfflineDubbing) "NVIDIA AI" else "Local AI",
            icon = Icons.Rounded.AutoAwesome,
            active = settings.canUseNvidiaAi,
            accent = NvGreenBright,
            onClick = onToggleNvidiaAi
        )
        TogglePill(
            label = "Mute Orig",
            icon = Icons.Rounded.VolumeOff,
            active = settings.muteOriginalWhileDubbing,
            accent = OfflineAmber,
            onClick = onToggleMuteOrig
        )
        TogglePill(
            label = if (settings.proxyEnabled) "Proxy ON" else "Proxy",
            icon = Icons.Rounded.VpnLock,
            active = settings.proxyEnabled,
            accent = TunnelCyan,
            onClick = onToggleProxy
        )
    }
}

@Composable
private fun TogglePill(
    label: String,
    icon: ImageVector,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    val bg = if (active) accent.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant
    val border = if (active) accent.copy(alpha = 0.65f) else MaterialTheme.colorScheme.outline
    val fg = if (active) accent else MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(15.dp))
        Text(text = label, color = fg, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}
