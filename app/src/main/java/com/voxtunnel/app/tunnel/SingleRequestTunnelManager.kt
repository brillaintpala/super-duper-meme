package com.voxtunnel.app.tunnel

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.voxtunnel.app.data.model.AppSettings
import com.voxtunnel.app.data.model.DownloadStatus
import com.voxtunnel.app.data.model.StreamCandidate
import com.voxtunnel.app.data.model.TunnelProgress
import com.voxtunnel.app.data.model.TunnelState
import com.voxtunnel.app.data.network.OkHttpProvider
import com.voxtunnel.app.data.storage.LibraryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared registry of active and recently finished [SingleRequestTunnelSession] instances.
 * Guarantees playback and downloading of the same video share ONE upstream HTTP GET request.
 */
class SingleRequestTunnelManager(
    private val context: Context,
    private val library: LibraryRepository,
    private val okHttpProvider: OkHttpProvider
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessions = ConcurrentHashMap<String, SingleRequestTunnelSession>()

    private val _progressMap = MutableStateFlow<Map<String, TunnelProgress>>(emptyMap())
    val progressMap: StateFlow<Map<String, TunnelProgress>> = _progressMap.asStateFlow()

    fun getSession(videoId: String): SingleRequestTunnelSession? = sessions[videoId]

    fun resolveOfflineFile(videoId: String): File? {
        val permanent = library.videoFile(videoId)
        if (permanent.exists() && permanent.length() > 0L) return permanent
        val session = sessions[videoId]
        if (session != null && session.state == TunnelState.COMPLETED && session.targetFile.exists()) {
            return session.targetFile
        }
        return null
    }

    @Synchronized
    fun getOrStartSession(
        videoId: String,
        title: String,
        stream: StreamCandidate,
        settings: AppSettings,
        forceKeepOnDisk: Boolean = false
    ): SingleRequestTunnelSession {
        val existing = sessions[videoId]
        if (existing != null && !existing.isTerminal()) {
            return existing
        }
        if (existing != null && existing.state == TunnelState.COMPLETED && existing.targetFile.exists()) {
            if (!forceKeepOnDisk || existing.keepOnDisk) return existing
        }

        val keep = forceKeepOnDisk || settings.saveStreamWhilePlaying || settings.autoLoadDownloadMode
        val target = if (keep) library.videoFile(videoId) else library.tempVideoFile(videoId)

        // If already cached in permanent library, wrap it cleanly with 0 network requests.
        val existingPermanent = library.videoFile(videoId)
        val actualTarget = if (existingPermanent.exists() && existingPermanent.length() > 0L) existingPermanent else target

        val session = SingleRequestTunnelSession(
            videoId = videoId,
            title = title,
            streamUrl = stream.url,
            targetFile = actualTarget,
            keepOnDisk = keep || actualTarget == existingPermanent,
            userAgent = stream.userAgent,
            headers = stream.headers,
            expectedLengthHint = stream.contentLength,
            okHttpProvider = okHttpProvider,
            settings = settings,
            onCompleted = { file, bytes ->
                scope.launch {
                    if (keep || file == existingPermanent) {
                        library.updateItem(videoId) {
                            it.copy(
                                downloadStatus = DownloadStatus.COMPLETED,
                                videoFileName = file.name,
                                downloadedBytes = bytes,
                                totalBytes = bytes,
                                qualityLabel = stream.label,
                                errorMessage = null
                            )
                        }
                    }
                    syncForegroundService(settings)
                }
            },
            onFailed = { err ->
                scope.launch {
                    library.updateItem(videoId) {
                        it.copy(
                            downloadStatus = DownloadStatus.FAILED,
                            errorMessage = err
                        )
                    }
                    syncForegroundService(settings)
                }
            }
        )

        sessions[videoId] = session
        observeSession(session)

        if (!actualTarget.exists() || actualTarget.length() == 0L) {
            scope.launch {
                library.updateItem(videoId) {
                    it.copy(
                        downloadStatus = DownloadStatus.CONNECTING,
                        qualityLabel = stream.label,
                        totalBytes = stream.contentLength,
                        errorMessage = null
                    )
                }
            }
        }

        session.start(scope)
        syncForegroundService(settings)
        return session
    }

    private fun observeSession(session: SingleRequestTunnelSession) {
        scope.launch {
            var lastDbUpdate = 0L
            session.progress.collect { p ->
                val current = _progressMap.value.toMutableMap()
                current[session.videoId] = p
                _progressMap.value = current

                val now = System.currentTimeMillis()
                if (p.state == TunnelState.STREAMING && session.keepOnDisk && now - lastDbUpdate > 1500L) {
                    lastDbUpdate = now
                    library.updateItem(session.videoId) {
                        it.copy(
                            downloadStatus = DownloadStatus.DOWNLOADING,
                            downloadedBytes = p.downloadedBytes,
                            totalBytes = p.totalBytes
                        )
                    }
                }
            }
        }
    }

    fun cancelSession(videoId: String) {
        val session = sessions.remove(videoId) ?: return
        session.cancel(deleteCompletedIfTemp = true)
        val current = _progressMap.value.toMutableMap()
        current.remove(videoId)
        _progressMap.value = current
        scope.launch {
            library.updateItem(videoId) {
                if (it.downloadStatus != DownloadStatus.COMPLETED && it.downloadStatus != DownloadStatus.LOCAL_IMPORT) {
                    it.copy(downloadStatus = DownloadStatus.CANCELLED)
                } else it
            }
        }
        stopServiceIfIdle()
    }

    fun onPlayerDetached(videoId: String) {
        val session = sessions[videoId] ?: return
        if (!session.keepOnDisk && !session.hasActiveReaders()) {
            cancelSession(videoId)
        }
    }

    fun activeSessions(): List<SingleRequestTunnelSession> =
        sessions.values.filter { !it.isTerminal() }

    private fun syncForegroundService(settings: AppSettings) {
        if (!settings.backgroundDownloadNotification) return
        val hasActive = activeSessions().any { it.keepOnDisk }
        if (hasActive) {
            runCatching {
                val intent = Intent(context, TunnelDownloadService::class.java)
                ContextCompat.startForegroundService(context, intent)
            }
        } else {
            stopServiceIfIdle()
        }
    }

    private fun stopServiceIfIdle() {
        if (activeSessions().none { it.keepOnDisk }) {
            runCatching {
                context.stopService(Intent(context, TunnelDownloadService::class.java))
            }
        }
    }

    companion object {
        const val SCHEME = "voxtunnel"
        fun uriFor(videoId: String): String = "$SCHEME://video/$videoId"
    }
}
