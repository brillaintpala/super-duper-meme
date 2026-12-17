package com.voxtunnel.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voxtunnel.app.data.network.RequestCategory
import com.voxtunnel.app.data.network.RequestStats
import com.voxtunnel.app.ui.theme.NvGreenBright
import com.voxtunnel.app.ui.theme.OfflineAmber
import com.voxtunnel.app.ui.theme.TunnelCyan
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun RequestInspectorDialog(
    stats: RequestStats,
    strictEnabled: Boolean,
    offlineEnabled: Boolean,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("HTTP Request Inspector", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = when {
                        offlineEnabled -> "Offline Mode ON — all network requests are blocked."
                        strictEnabled -> "Strict Single-Request ON — video playback & download share 1 HTTP GET."
                        else -> "Strict Single-Request is OFF."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatBox("Video", stats.videoCount, TunnelCyan, Modifier.weight(1f))
                    StatBox("Meta", stats.metadataCount, OfflineAmber, Modifier.weight(1f))
                    StatBox("CC", stats.captionsCount, Color(0xFFA78BFA), Modifier.weight(1f))
                    StatBox("AI", stats.aiCount, NvGreenBright, Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Recent Requests (query secrets & API keys redacted)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                if (stats.logs.isEmpty()) {
                    Text(
                        text = "0 HTTP requests made in this session.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                } else {
                    val fmt = androidx.compose.runtime.remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        items(stats.logs, key = { it.id }) { entry ->
                            val catColor = when (entry.category) {
                                RequestCategory.VIDEO -> TunnelCyan
                                RequestCategory.NVIDIA_AI -> NvGreenBright
                                RequestCategory.METADATA -> OfflineAmber
                                RequestCategory.CAPTIONS -> Color(0xFFA78BFA)
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .padding(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    MiniTag(entry.category.label, catColor)
                                    Text(
                                        text = "${entry.method} ${entry.statusCode ?: "…"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace
                                    )
                                    Spacer(Modifier.weight(1f))
                                    Text(
                                        text = fmt.format(Date(entry.timestampMs)),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = entry.hostAndPath,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                if (entry.note.isNotBlank()) {
                                    Text(
                                        text = entry.note,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onReset) { Text("Clear Log") }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        }
    )
}

@Composable
private fun StatBox(label: String, count: Int, color: Color, modifier: Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(text = count.toString(), color = color, style = MaterialTheme.typography.titleMedium)
        Text(text = label, color = color.copy(alpha = 0.85f), style = MaterialTheme.typography.labelSmall)
    }
}
