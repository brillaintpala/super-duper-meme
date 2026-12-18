package com.voxtunnel.app.tunnel

import com.voxtunnel.app.data.model.AppSettings
import com.voxtunnel.app.data.model.TunnelProgress
import com.voxtunnel.app.data.model.TunnelState
import com.voxtunnel.app.data.network.OkHttpProvider
import com.voxtunnel.app.data.network.RequestCategory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Guarantees strictly ONE upstream HTTP GET request for a video stream.
 * Writes bytes directly into [partFile] (unbuffered OS write syscall so concurrent
 * RandomAccessFile readers see every byte immediately via the kernel page cache)
 * and atomically renames [partFile] -> [targetFile] on completion.
 *
 * Player DataSources and the offline download pipeline share this single session,
 * eliminating duplicate downloads, HEAD probes, and multi-range chunk requests.
 */
class SingleRequestTunnelSession(
    val videoId: String,
    val title: String,
    val streamUrl: String,
    val targetFile: File,
    val keepOnDisk: Boolean,
    val userAgent: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val expectedLengthHint: Long = -1L,
    private val okHttpProvider: OkHttpProvider,
    private val settings: AppSettings,
    private val onCompleted: ((File, Long) -> Unit)? = null,
    private val onFailed: ((String) -> Unit)? = null
) {
    val partFile: File = File(targetFile.parentFile ?: File("."), "${targetFile.name}.part")

    private val lock = ReentrantLock()
    private val dataAvailable = lock.newCondition()
    private val started = AtomicBoolean(false)
    private val requestCounter = AtomicInteger(0)
    private val activeReaders = AtomicInteger(0)

    @Volatile private var currentCall: Call? = null
    @Volatile private var job: Job? = null
    @Volatile var state: TunnelState = TunnelState.IDLE
        private set
    @Volatile var downloadedBytes: Long = 0L
        private set
    @Volatile var totalBytes: Long = expectedLengthHint
        private set
    @Volatile var headersReceived: Boolean = false
        private set
    @Volatile var errorMessage: String? = null
        private set
    @Volatile var waitingForByte: Long? = null
        private set

    private val _progress = MutableStateFlow(TunnelProgress(videoId = videoId, totalBytes = expectedLengthHint))
    val progress: StateFlow<TunnelProgress> = _progress.asStateFlow()

    val httpRequestCount: Int get() = requestCounter.get()

    fun readableFile(): File = if (state == TunnelState.COMPLETED && targetFile.exists()) targetFile else partFile

    fun attachReader() {
        activeReaders.incrementAndGet()
    }

    fun detachReader(): Int = activeReaders.decrementAndGet().coerceAtLeast(0)

    fun hasActiveReaders(): Boolean = activeReaders.get() > 0

    fun isTerminal(): Boolean =
        state == TunnelState.COMPLETED || state == TunnelState.FAILED || state == TunnelState.CANCELLED

    fun start(scope: CoroutineScope) {
        if (!started.compareAndSet(false, true)) return

        // Reuse already downloaded file with 0 HTTP requests.
        if (targetFile.exists() && targetFile.length() > 0L) {
            val len = targetFile.length()
            lock.withLock {
                totalBytes = len
                downloadedBytes = len
                headersReceived = true
                state = TunnelState.COMPLETED
                dataAvailable.signalAll()
            }
            emitProgress(0L)
            onCompleted?.invoke(targetFile, len)
            return
        }

        lock.withLock {
            state = TunnelState.CONNECTING
            errorMessage = null
            dataAvailable.signalAll()
        }
        emitProgress(0L)

        job = scope.launch(Dispatchers.IO) {
            runSingleGet()
        }
    }

    private fun runSingleGet() {
        var logId = -1
        try {
            okHttpProvider.checkDownloadAllowed(settings)
            targetFile.parentFile?.mkdirs()
            if (partFile.exists()) partFile.delete()
            partFile.createNewFile()

            val effectiveUrl = okHttpProvider.applyStreamRelay(streamUrl, settings)
            val reqBuilder = Request.Builder()
                .url(effectiveUrl)
                .get()
                // Identity prevents transparent gzip from altering byte length/seek offsets.
                .header("Accept-Encoding", "identity")
                .header("Accept", "*/*")
                .header("User-Agent", userAgent?.takeIf { it.isNotBlank() } ?: OkHttpProvider.DEFAULT_USER_AGENT)

            for ((name, value) in headers) {
                if (name.equals("Accept-Encoding", ignoreCase = true) ||
                    name.equals("Range", ignoreCase = true) ||
                    name.equals("User-Agent", ignoreCase = true)
                ) {
                    continue
                }
                reqBuilder.header(name, value)
            }

            val request = reqBuilder.build()
            val client = okHttpProvider.buildClient(settings, forStreaming = true)

            val reqNum = requestCounter.incrementAndGet()
            check(reqNum == 1) { "SingleRequestTunnelSession attempted request #$reqNum" }

            val note = buildString {
                append("Single-GET tunnel")
                if (settings.customStreamRelayEnabled && settings.customStreamRelayTemplate.isNotBlank()) {
                    append(" via relay")
                }
                if (settings.proxyEnabled && settings.proxyHost.isNotBlank()) {
                    append(" via ${settings.proxyType.name}")
                }
            }
            logId = okHttpProvider.tracker.record(
                category = RequestCategory.VIDEO,
                method = "GET",
                rawUrl = effectiveUrl,
                note = note
            )

            val call = client.newCall(request)
            currentCall = call

            call.execute().use { response ->
                okHttpProvider.tracker.updateStatus(logId, response.code, note)
                if (!response.isSuccessful) {
                    throw IOException("Upstream server returned HTTP ${response.code} ${response.message}")
                }

                val body = response.body ?: throw IOException("Empty response body from stream")
                val headerLen = response.header("Content-Length")?.toLongOrNull() ?: body.contentLength()
                val resolvedTotal = when {
                    headerLen > 0L -> headerLen
                    expectedLengthHint > 0L -> expectedLengthHint
                    else -> -1L
                }

                lock.withLock {
                    totalBytes = resolvedTotal
                    headersReceived = true
                    state = TunnelState.STREAMING
                    dataAvailable.signalAll()
                }
                emitProgress(0L)

                val buffer = ByteArray(BUFFER_SIZE)
                var written = 0L
                var lastEmitTime = System.nanoTime()
                var lastEmitBytes = 0L

                FileOutputStream(partFile, false).use { fos ->
                    body.byteStream().use { input ->
                        while (true) {
                            if (state == TunnelState.CANCELLED || !jobIsActive()) {
                                throw CancellationException("Tunnel download cancelled")
                            }
                            val read = input.read(buffer)
                            if (read == -1) break
                            if (read > 0) {
                                fos.write(buffer, 0, read)
                                written += read
                                lock.withLock {
                                    downloadedBytes = written
                                    if (waitingForByte != null && written > waitingForByte!!) {
                                        waitingForByte = null
                                    }
                                    dataAvailable.signalAll()
                                }
                                val now = System.nanoTime()
                                val elapsedNs = now - lastEmitTime
                                if (elapsedNs >= EMIT_INTERVAL_NS) {
                                    val bps = ((written - lastEmitBytes) * 1_000_000_000L) / elapsedNs.coerceAtLeast(1L)
                                    lastEmitTime = now
                                    lastEmitBytes = written
                                    emitProgress(bps)
                                }
                            }
                        }
                    }
                    fos.fd.sync()
                }

                if (written == 0L) {
                    throw IOException("Stream returned 0 bytes")
                }
                if (resolvedTotal > 0L && written < resolvedTotal) {
                    throw IOException("Stream ended early ($written / $resolvedTotal bytes)")
                }

                val finalFile = if (targetFile.exists()) {
                    targetFile.delete()
                    targetFile
                } else {
                    targetFile
                }
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }

                lock.withLock {
                    downloadedBytes = written
                    totalBytes = written
                    waitingForByte = null
                    state = TunnelState.COMPLETED
                    dataAvailable.signalAll()
                }
                okHttpProvider.tracker.updateStatus(logId, response.code, "Completed ($written B, 1 req)")
                emitProgress(0L)
                onCompleted?.invoke(finalFile, written)
            }
        } catch (ce: CancellationException) {
            markCancelled()
        } catch (t: Throwable) {
            val msg = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
            if (logId > 0) {
                okHttpProvider.tracker.updateStatus(logId, null, "Error: $msg")
            }
            lock.withLock {
                if (state != TunnelState.CANCELLED) {
                    state = TunnelState.FAILED
                    errorMessage = msg
                    waitingForByte = null
                    dataAvailable.signalAll()
                }
            }
            partFile.delete()
            emitProgress(0L)
            if (state == TunnelState.FAILED) {
                onFailed?.invoke(msg)
            }
        } finally {
            currentCall = null
        }
    }

    private fun jobIsActive(): Boolean = job?.isActive ?: true

    private fun markCancelled() {
        lock.withLock {
            state = TunnelState.CANCELLED
            waitingForByte = null
            dataAvailable.signalAll()
        }
        partFile.delete()
        if (!keepOnDisk) targetFile.delete()
        emitProgress(0L)
    }

    fun cancel(deleteCompletedIfTemp: Boolean = true) {
        lock.withLock {
            if (state == TunnelState.COMPLETED) {
                if (deleteCompletedIfTemp && !keepOnDisk) {
                    targetFile.delete()
                }
                return
            }
            state = TunnelState.CANCELLED
            dataAvailable.signalAll()
        }
        currentCall?.cancel()
        job?.cancel()
        partFile.delete()
        emitProgress(0L)
    }

    /**
     * Blocks a reader thread until HTTP headers arrive (or [isClosed] / terminal state).
     * Never opens a second network request.
     */
    @Throws(IOException::class)
    fun awaitHeaders(isClosed: () -> Boolean) {
        lock.withLock {
            while (!isClosed() && !headersReceived && downloadedBytes == 0L) {
                when (state) {
                    TunnelState.COMPLETED -> return
                    TunnelState.FAILED -> throw IOException(errorMessage ?: "Stream connection failed")
                    TunnelState.CANCELLED -> throw IOException("Stream cancelled")
                    else -> {
                        try {
                            dataAvailable.await(120, TimeUnit.MILLISECONDS)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            throw IOException("Interrupted waiting for stream headers")
                        }
                    }
                }
            }
        }
    }

    /**
     * Blocks a reader thread until at least 1 byte strictly beyond [position] is on disk,
     * returning the number of available contiguous bytes from [position], or -1 for EOF.
     */
    @Throws(IOException::class)
    fun awaitAvailable(position: Long, isClosed: () -> Boolean): Long {
        lock.withLock {
            while (!isClosed()) {
                val avail = downloadedBytes - position
                if (avail > 0L) {
                    if (waitingForByte == position) waitingForByte = null
                    return avail
                }
                when (state) {
                    TunnelState.COMPLETED -> return -1L
                    TunnelState.FAILED -> throw IOException(errorMessage ?: "Stream failed")
                    TunnelState.CANCELLED -> return -1L
                    else -> {
                        if (waitingForByte != position) {
                            waitingForByte = position
                            emitProgress(_progress.value.bytesPerSecond)
                        }
                        try {
                            dataAvailable.await(120, TimeUnit.MILLISECONDS)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            return -1L
                        }
                    }
                }
            }
            return -1L
        }
    }

    fun wakeWaiters() {
        lock.withLock {
            dataAvailable.signalAll()
        }
    }

    private fun emitProgress(bps: Long) {
        _progress.value = TunnelProgress(
            videoId = videoId,
            state = state,
            downloadedBytes = downloadedBytes,
            totalBytes = totalBytes,
            bytesPerSecond = bps,
            httpRequestCount = requestCounter.get(),
            waitingForByte = waitingForByte,
            errorMessage = errorMessage
        )
    }

    companion object {
        private const val BUFFER_SIZE = 64 * 1024
        private const val EMIT_INTERVAL_NS = 200_000_000L
    }
}
