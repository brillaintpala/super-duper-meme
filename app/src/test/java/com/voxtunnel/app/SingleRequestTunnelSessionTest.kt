package com.voxtunnel.app

import com.voxtunnel.app.data.model.AppSettings
import com.voxtunnel.app.data.model.TunnelState
import com.voxtunnel.app.data.network.NetworkRequestTracker
import com.voxtunnel.app.data.network.OkHttpProvider
import com.voxtunnel.app.tunnel.SingleRequestTunnelSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.random.Random

class SingleRequestTunnelSessionTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun issuesExactlyOneGetRequestWithNoRangeOrHeadAndServesConcurrentReads() {
        val payload = Random(42).nextBytes(200_000)
        val requestCount = AtomicInteger(0)
        val methods = CopyOnWriteArrayList<String>()
        val sawRangeHeader = AtomicBoolean(false)
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val running = AtomicBoolean(true)

        val serverThread = thread(isDaemon = true) {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { s ->
                        val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                        val reqLine = reader.readLine().orEmpty()
                        methods.add(reqLine.substringBefore(" "))
                        requestCount.incrementAndGet()
                        while (true) {
                            val h = reader.readLine() ?: break
                            if (h.isEmpty()) break
                            if (h.startsWith("Range:", ignoreCase = true)) sawRangeHeader.set(true)
                        }
                        val out = s.getOutputStream()
                        val header = "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: video/mp4\r\n" +
                            "Content-Length: ${payload.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        out.write(header.toByteArray(Charsets.US_ASCII))
                        var offset = 0
                        while (offset < payload.size) {
                            val chunk = minOf(16_384, payload.size - offset)
                            out.write(payload, offset, chunk)
                            out.flush()
                            offset += chunk
                            Thread.sleep(10)
                        }
                    }
                }
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val tracker = NetworkRequestTracker()
            val provider = OkHttpProvider(context = null, tracker = tracker)
            val target = File(tmp.root, "video.mp4")
            val url = "http://127.0.0.1:${server.localPort}/video.mp4"
            val session = SingleRequestTunnelSession(
                videoId = "test123",
                title = "Test",
                streamUrl = url,
                targetFile = target,
                keepOnDisk = true,
                okHttpProvider = provider,
                settings = AppSettings(strictSingleRequest = true)
            )

            // Call start multiple times (simulating player + auto-download)
            session.start(scope)
            session.start(scope)
            session.start(scope)

            session.awaitHeaders { false }
            // Read from start, middle, and end (simulating ExoPlayer atom probes & seeks)
            val offsets = listOf(0L, 65_536L, 190_000L, 128L)
            for (pos in offsets) {
                val avail = session.awaitAvailable(pos) { false }
                assertTrue("Expected bytes at offset $pos", avail > 0L)
                RandomAccessFile(session.readableFile(), "r").use { raf ->
                    raf.seek(pos)
                    val len = minOf(1024, avail.toInt(), payload.size - pos.toInt())
                    val buf = ByteArray(len)
                    raf.readFully(buf)
                    assertArrayEquals(payload.copyOfRange(pos.toInt(), pos.toInt() + len), buf)
                }
            }

            // Wait for completion
            val deadline = System.currentTimeMillis() + 10_000L
            while (!session.isTerminal() && System.currentTimeMillis() < deadline) {
                Thread.sleep(20)
            }

            assertEquals(TunnelState.COMPLETED, session.state)
            assertTrue(target.exists())
            assertArrayEquals(payload, target.readBytes())
            assertEquals("Must issue strictly 1 HTTP request", 1, requestCount.get())
            assertEquals(1, session.httpRequestCount)
            assertEquals(listOf("GET"), methods.toList())
            assertFalse("Must not send Range header", sawRangeHeader.get())
            assertEquals(1, tracker.stats.value.videoCount)

            // Second session on already-downloaded file must issue 0 requests
            val reuse = SingleRequestTunnelSession(
                videoId = "test123",
                title = "Test",
                streamUrl = url,
                targetFile = target,
                keepOnDisk = true,
                okHttpProvider = provider,
                settings = AppSettings(strictSingleRequest = true)
            )
            reuse.start(scope)
            assertEquals(TunnelState.COMPLETED, reuse.state)
            assertEquals(0, reuse.httpRequestCount)
            assertEquals(1, requestCount.get())
        } finally {
            running.set(false)
            runCatching { server.close() }
            serverThread.join(1000)
            scope.cancel()
        }
    }

    @Test
    fun offlineModeBlocksNetworkCompletely() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val tracker = NetworkRequestTracker()
            val provider = OkHttpProvider(context = null, tracker = tracker)
            val target = File(tmp.root, "offline.mp4")
            val session = SingleRequestTunnelSession(
                videoId = "off1",
                title = "Offline",
                streamUrl = "http://127.0.0.1:9/video.mp4",
                targetFile = target,
                keepOnDisk = true,
                okHttpProvider = provider,
                settings = AppSettings(offlineMode = true)
            )
            session.start(scope)
            val deadline = System.currentTimeMillis() + 5_000L
            while (!session.isTerminal() && System.currentTimeMillis() < deadline) {
                Thread.sleep(15)
            }
            assertEquals(TunnelState.FAILED, session.state)
            assertEquals(0, session.httpRequestCount)
            assertEquals(0, tracker.stats.value.totalCount)
        } finally {
            scope.cancel()
        }
    }
}
