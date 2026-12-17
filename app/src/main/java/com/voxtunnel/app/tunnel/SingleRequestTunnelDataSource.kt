package com.voxtunnel.app.tunnel

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Media3 [DataSource] for `voxtunnel://video/<videoId>` URIs.
 * Reads strictly from the growing local file produced by [SingleRequestTunnelSession]
 * (or the completed offline MP4). Never opens any network connection itself, so even when
 * ExoPlayer closes and re-opens to parse MP4 atoms or seek, the upstream server sees only
 * the single original HTTP GET request.
 */
@OptIn(UnstableApi::class)
class SingleRequestTunnelDataSource(
    private val manager: SingleRequestTunnelManager
) : BaseDataSource(/* isNetwork = */ false) {

    private var currentUri: Uri? = null
    private var session: SingleRequestTunnelSession? = null
    private var raf: RandomAccessFile? = null
    private var position: Long = 0L
    private var bytesRemaining: Long = 0L
    private var opened: Boolean = false
    @Volatile private var closed: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        closed = false
        val uri = dataSpec.uri
        currentUri = uri
        val videoId = uri.lastPathSegment
            ?: throw IOException("Invalid voxtunnel URI: $uri")

        transferInitializing(dataSpec)

        val offline = manager.resolveOfflineFile(videoId)
        val activeSession = manager.getSession(videoId)

        if (offline != null && (activeSession == null || activeSession.isTerminal())) {
            val file = RandomAccessFile(offline, "r")
            raf = file
            val len = offline.length()
            position = dataSpec.position.coerceAtLeast(0L)
            if (position > len) {
                close()
                throw IOException("Seek offset $position exceeds file length $len")
            }
            bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                dataSpec.length.coerceAtMost(len - position)
            } else {
                len - position
            }
            opened = true
            transferStarted(dataSpec)
            return bytesRemaining
        }

        val s = activeSession ?: throw IOException("No active tunnel session or offline file for $videoId")
        session = s
        s.attachReader()
        s.awaitHeaders { closed }
        if (closed) {
            close()
            throw IOException("DataSource closed during open")
        }

        val backing = s.readableFile()
        if (!backing.exists()) {
            close()
            throw IOException("Tunnel buffer file missing")
        }
        raf = RandomAccessFile(backing, "r")
        position = dataSpec.position.coerceAtLeast(0L)
        val total = s.totalBytes
        bytesRemaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            total > 0L -> (total - position).coerceAtLeast(0L)
            else -> C.LENGTH_UNSET.toLong()
        }
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (closed) return C.RESULT_END_OF_INPUT
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        val file = raf ?: return C.RESULT_END_OF_INPUT
        val s = session
        val maxRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(length.toLong(), bytesRemaining).toInt()
        }

        val toRead = if (s != null) {
            val avail = s.awaitAvailable(position) { closed }
            if (avail <= 0L || closed) return C.RESULT_END_OF_INPUT
            minOf(maxRead.toLong(), avail).toInt()
        } else {
            maxRead
        }

        file.seek(position)
        val n = file.read(buffer, offset, toRead)
        if (n <= 0) return C.RESULT_END_OF_INPUT

        position += n
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= n
        }
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        closed = true
        session?.let { s ->
            s.wakeWaiters()
            s.detachReader()
        }
        session = null
        currentUri = null
        runCatching { raf?.close() }
        raf = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    class Factory(private val manager: SingleRequestTunnelManager) : DataSource.Factory {
        override fun createDataSource(): DataSource = SingleRequestTunnelDataSource(manager)
    }
}
