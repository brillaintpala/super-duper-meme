package com.voxtunnel.app

import com.voxtunnel.app.data.model.AppSettings
import com.voxtunnel.app.data.model.ExtractionMode
import com.voxtunnel.app.data.model.TunnelState
import com.voxtunnel.app.data.network.NetworkRequestTracker
import com.voxtunnel.app.data.network.OfflineModeException
import com.voxtunnel.app.data.network.OkHttpProvider
import com.voxtunnel.app.extractor.NewPipeOkHttpDownloader
import com.voxtunnel.app.extractor.YouTubeExtractorService
import com.voxtunnel.app.tunnel.SingleRequestTunnelSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.Localization
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class NewPipeDownloaderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun defaultsToNewPipeExtractor() {
        val defaults = AppSettings()
        assertEquals(ExtractionMode.NEWPIPE_EXTRACTOR, defaults.extractionMode)
        assertFalse(defaults.youtubeCookieEnabled)
        assertEquals("", defaults.youtubeCookie)
    }

    @Test
    fun restrictsCustomCookiesToHttpsYouTubeHosts() {
        assertTrue(NewPipeOkHttpDownloader.isYouTubeCookieHost("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(NewPipeOkHttpDownloader.isYouTubeCookieHost("https://m.youtube.com/api/timedtext"))
        assertTrue(NewPipeOkHttpDownloader.isYouTubeCookieHost("https://youtube.com/"))
        assertTrue(NewPipeOkHttpDownloader.isYouTubeCookieHost("https://youtu.be/dQw4w9WgXcQ"))
        assertTrue(NewPipeOkHttpDownloader.isYouTubeCookieHost("https://youtubei.googleapis.com/youtubei/v1/player"))

        assertFalse(NewPipeOkHttpDownloader.isYouTubeCookieHost("http://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertFalse(NewPipeOkHttpDownloader.isYouTubeCookieHost("https://notyoutube.com/watch"))
        assertFalse(NewPipeOkHttpDownloader.isYouTubeCookieHost("https://rr1---sn.googlevideo.com/videoplayback"))
        assertFalse(NewPipeOkHttpDownloader.isYouTubeCookieHost("https://integrate.api.nvidia.com/v1/chat/completions"))
        assertFalse(NewPipeOkHttpDownloader.isYouTubeCookieHost("not a url"))
    }

    @Test
    fun mergesAndSanitizesYouTubeCookiesWithoutLeakingOffHost() {
        val ytUrl = "https://www.youtube.com/youtubei/v1/player"
        assertNull(NewPipeOkHttpDownloader.mergeYouTubeCookies(ytUrl, emptyList(), null))

        assertEquals(
            "SOCS=abc",
            NewPipeOkHttpDownloader.mergeYouTubeCookies(ytUrl, listOf("SOCS=abc"), "")
        )

        val merged = NewPipeOkHttpDownloader.mergeYouTubeCookies(
            ytUrl,
            listOf("SOCS=old; PREF=tz=UTC"),
            "SOCS=new; VISITOR_INFO1_LIVE=xyz\r\nX-Evil: 1"
        )
        assertEquals("SOCS=new; PREF=tz=UTC; VISITOR_INFO1_LIVE=xyzX-Evil: 1", merged)

        // Non-YouTube host must never receive custom cookies
        val offHost = NewPipeOkHttpDownloader.mergeYouTubeCookies(
            "https://example.com/api",
            listOf("LOCAL=1"),
            "SID=secret"
        )
        assertEquals("LOCAL=1", offHost)
    }

    @Test
    fun downloaderSendsFirefox153AllowsOverrideHandles429AndOffline() {
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val callCount = AtomicInteger(0)
        val receivedUa = ConcurrentHashMap<Int, String>()
        val running = java.util.concurrent.atomic.AtomicBoolean(true)

        val t = thread(isDaemon = true) {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                val idx = callCount.incrementAndGet()
                thread(isDaemon = true) {
                    sock.use { s ->
                        val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                        reader.readLine()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("User-Agent:", ignoreCase = true)) {
                                receivedUa[idx] = line.substringAfter(":").trim()
                            }
                        }
                        val out = s.getOutputStream()
                        val resp = if (idx == 3) {
                            "HTTP/1.1 429 Too Many Requests\r\nContent-Length: 4\r\nConnection: close\r\n\r\nslow"
                        } else {
                            "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"
                        }
                        out.write(resp.toByteArray(Charsets.US_ASCII))
                        out.flush()
                    }
                }
            }
        }

        try {
            val tracker = NetworkRequestTracker()
            val downloader = NewPipeOkHttpDownloader(OkHttpProvider(null, tracker))
            val url = "http://127.0.0.1:${server.localPort}/test"

            // 1. Default UA matches Firefox 153
            val r1 = downloader.execute(Request.newBuilder().get(url).build())
            assertEquals(200, r1.responseCode())
            assertEquals("ok", r1.responseBody())
            assertEquals(NewPipeOkHttpDownloader.USER_AGENT, receivedUa[1])

            // 2. Explicit request UA (e.g. VISIONOS) overrides default
            val customUa = "com.google.visionos.youtube/1.04"
            val r2 = downloader.execute(
                Request.newBuilder()
                    .get(url)
                    .headers(mapOf("User-Agent" to listOf(customUa)))
                    .build()
            )
            assertEquals(200, r2.responseCode())
            assertEquals(customUa, receivedUa[2])

            // 3. HTTP 429 maps to ReCaptchaException
            try {
                downloader.execute(Request.newBuilder().get(url).build())
                fail("Expected ReCaptchaException on HTTP 429")
            } catch (_: ReCaptchaException) {
                // expected
            }

            // 4. Offline mode throws without hitting the server
            downloader.activeSettings.set(AppSettings(offlineMode = true))
            try {
                downloader.execute(Request.newBuilder().get(url).build())
                fail("Expected OfflineModeException")
            } catch (_: OfflineModeException) {
                // expected
            }
            assertEquals(3, callCount.get())
        } finally {
            running.set(false)
            runCatching { server.close() }
            t.join(1000)
        }
    }

    @Test
    fun buildsNewPipeStreamHeadersAndForwardsThemWithoutBreakingIdentityOrRange() {
        val visionUrl = "https://rr1---sn.googlevideo.com/videoplayback?itag=18&c=VISIONOS"
        val (visionUa, visionHeaders) = YouTubeExtractorService.buildYouTubeStreamHeaders(
            visionUrl,
            Localization("en", "IN")
        )
        assertTrue("Expected visionOS UA, got $visionUa", visionUa.contains("visionos", ignoreCase = true))
        assertEquals("trailers", visionHeaders["TE"])

        val webUrl = "https://rr1---sn.googlevideo.com/videoplayback?itag=18&c=WEB"
        val (webUa, webHeaders) = YouTubeExtractorService.buildYouTubeStreamHeaders(
            webUrl,
            Localization("en", "US")
        )
        assertEquals(NewPipeOkHttpDownloader.USER_AGENT, webUa)
        assertEquals("https://www.youtube.com", webHeaders["Origin"])
        assertEquals("https://www.youtube.com", webHeaders["Referer"])

        // Verify SingleRequestTunnelSession forwards custom headers while keeping identity & no Range
        val seenHeaders = ConcurrentHashMap<String, String>()
        val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val t = thread(isDaemon = true) {
            runCatching {
                server.accept().use { s ->
                    val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                    reader.readLine()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        val k = line.substringBefore(":").trim().lowercase()
                        val v = line.substringAfter(":").trim()
                        seenHeaders[k] = v
                    }
                    s.getOutputStream().write(
                        "HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\ndata".toByteArray()
                    )
                }
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val target = File(tmp.root, "hdr.mp4")
            val session = SingleRequestTunnelSession(
                videoId = "hdr1",
                title = "Headers",
                streamUrl = "http://127.0.0.1:${server.localPort}/videoplayback",
                targetFile = target,
                keepOnDisk = true,
                userAgent = visionUa,
                headers = mapOf(
                    "Origin" to "https://www.youtube.com",
                    "TE" to "trailers",
                    "Accept-Encoding" to "gzip",
                    "Range" to "bytes=0-10"
                ),
                okHttpProvider = OkHttpProvider(null, NetworkRequestTracker()),
                settings = AppSettings(strictSingleRequest = true)
            )
            session.start(scope)
            val deadline = System.currentTimeMillis() + 5000L
            while (!session.isTerminal() && System.currentTimeMillis() < deadline) Thread.sleep(15)
            assertEquals(TunnelState.COMPLETED, session.state)
            assertEquals(visionUa, seenHeaders["user-agent"])
            assertEquals("https://www.youtube.com", seenHeaders["origin"])
            assertEquals("trailers", seenHeaders["te"])
            assertEquals("identity", seenHeaders["accept-encoding"])
            assertNull("Must not send Range header", seenHeaders["range"])
        } finally {
            runCatching { server.close() }
            t.join(1000)
            scope.cancel()
        }
    }
}
