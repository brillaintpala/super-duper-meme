package com.voxtunnel.app.tunnel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.voxtunnel.app.MainActivity
import com.voxtunnel.app.R
import com.voxtunnel.app.VoxTunnelApp
import com.voxtunnel.app.data.model.TunnelProgress
import com.voxtunnel.app.data.model.TunnelState
import com.voxtunnel.app.data.model.formatBytes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps active single-request tunnel downloads alive when the user backgrounds the app.
 */
class TunnelDownloadService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL_ALL) {
            val mgr = (application as VoxTunnelApp).tunnelManager
            mgr.activeSessions().forEach { mgr.cancelSession(it.videoId) }
            stopSelf()
            return START_NOT_STICKY
        }

        val initial = buildNotification("VoxTunnel Download", "Single-request tunnel starting…", null, 1)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, initial)
        }

        if (monitorJob == null) {
            monitorJob = serviceScope.launch {
                val mgr = (application as VoxTunnelApp).tunnelManager
                val nm = getSystemService(NotificationManager::class.java)
                while (isActive) {
                    val active = mgr.activeSessions().filter { it.keepOnDisk }
                    if (active.isEmpty()) {
                        stopSelf()
                        break
                    }
                    val primary = active.first()
                    val p: TunnelProgress = primary.progress.value
                    val title = if (active.size == 1) primary.title.ifBlank { "Downloading video" }
                    else "${active.size} single-request downloads"
                    val pct = if (p.totalBytes > 0L) (p.fraction * 100f).toInt().coerceIn(0, 100) else null
                    val detail = when (p.state) {
                        TunnelState.CONNECTING -> "Connecting (1 req)…"
                        TunnelState.STREAMING -> {
                            val size = if (p.totalBytes > 0L) "${formatBytes(p.downloadedBytes)} / ${formatBytes(p.totalBytes)}"
                            else formatBytes(p.downloadedBytes)
                            val speed = if (p.bytesPerSecond > 0L) " · ${formatBytes(p.bytesPerSecond)}/s" else ""
                            "$size$speed · 1 req"
                        }
                        else -> "Preparing…"
                    }
                    nm.notify(NOTIF_ID, buildNotification(title, detail, pct, p.httpRequestCount.coerceAtLeast(1)))
                    delay(700L)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(title: String, text: String, percent: Int?, reqCount: Int): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val cancelIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, TunnelDownloadService::class.java).setAction(ACTION_CANCEL_ALL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tunnel)
            .setContentTitle(title)
            .setContentText(text)
            .setSubText("Tunnel · $reqCount req")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(100, percent ?: 0, percent == null)
            .addAction(0, "Cancel", cancelIntent)
            .build()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Single-Request Video Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows progress for active single-request tunneled video downloads."
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "voxtunnel_downloads"
        private const val NOTIF_ID = 4102
        private const val ACTION_CANCEL_ALL = "com.voxtunnel.app.CANCEL_ALL_DOWNLOADS"
    }
}
