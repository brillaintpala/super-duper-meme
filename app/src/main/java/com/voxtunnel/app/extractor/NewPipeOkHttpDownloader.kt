package com.voxtunnel.app.extractor

import com.voxtunnel.app.data.model.AppSettings
import com.voxtunnel.app.data.model.ProxyType
import com.voxtunnel.app.data.network.OfflineModeException
import com.voxtunnel.app.data.network.OkHttpProvider
import com.voxtunnel.app.data.network.RequestCategory
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Custom NewPipeExtractor [Downloader] modeled after upstream NewPipe's `DownloaderImpl`,
 * routing all extractor requests through [OkHttpProvider] so Offline Mode, proxy tunnels,
 * and request tracking always apply.
 */
class NewPipeOkHttpDownloader(
    private val okHttpProvider: OkHttpProvider
) : Downloader() {
    val activeSettings = AtomicReference(AppSettings())

    private data class ClientKey(
        val offlineMode: Boolean,
        val strictSingleRequest: Boolean,
        val proxyEnabled: Boolean,
        val proxyType: ProxyType,
        val proxyHost: String,
        val proxyPort: Int,
        val proxyUsername: String,
        val proxyPassword: String
    )

    private var cachedKey: ClientKey? = null
    private var cachedClient: OkHttpClient? = null

    @Synchronized
    private fun clientFor(settings: AppSettings): OkHttpClient {
        val key = ClientKey(
            offlineMode = settings.offlineMode,
            strictSingleRequest = settings.strictSingleRequest,
            proxyEnabled = settings.proxyEnabled,
            proxyType = settings.proxyType,
            proxyHost = settings.proxyHost.trim(),
            proxyPort = settings.proxyPort,
            proxyUsername = settings.proxyUsername,
            proxyPassword = settings.proxyPassword
        )
        val existing = cachedClient
        if (existing != null && cachedKey == key) return existing

        val built = okHttpProvider.buildClient(settings, forStreaming = false)
            .newBuilder()
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
        cachedKey = key
        cachedClient = built
        return built
    }

    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: Request): Response {
        val settings = activeSettings.get()
        if (settings.offlineMode) throw OfflineModeException()

        val httpMethod = request.httpMethod()
        val url = request.url()
        val data = request.dataToSend()
        val body = if (data != null) {
            data.toRequestBody(null)
        } else if (httpMethod.equals("POST", true) || httpMethod.equals("PUT", true)) {
            ByteArray(0).toRequestBody(null)
        } else {
            null
        }

        val builder = okhttp3.Request.Builder()
            .method(httpMethod, body)
            .url(url)
            .header("User-Agent", USER_AGENT)

        val requestCookies = mutableListOf<String>()
        for ((name, values) in request.headers()) {
            // Keep OkHttp's transparent gzip decompression enabled.
            if (name.equals("Accept-Encoding", ignoreCase = true)) continue
            if (name.equals("Cookie", ignoreCase = true)) {
                requestCookies.addAll(values)
                continue
            }
            builder.removeHeader(name)
            for (v in values) {
                builder.addHeader(name, v)
            }
        }

        val customCookie = if (settings.youtubeCookieEnabled) settings.youtubeCookie else null
        val mergedCookie = mergeYouTubeCookies(url, requestCookies, customCookie)
        if (!mergedCookie.isNullOrEmpty()) {
            builder.header("Cookie", mergedCookie)
        }

        val logId = okHttpProvider.tracker.record(
            category = RequestCategory.METADATA,
            method = httpMethod,
            rawUrl = url,
            note = "NewPipeExtractor"
        )

        val client = clientFor(settings)
        client.newCall(builder.build()).execute().use { resp ->
            okHttpProvider.tracker.updateStatus(logId, resp.code, "NewPipeExtractor")
            if (resp.code == 429) {
                throw ReCaptchaException("reCaptcha Challenge requested", url)
            }
            val respBody = resp.body?.string().orEmpty()
            return Response(
                resp.code,
                resp.message,
                resp.headers.toMultimap(),
                respBody,
                resp.request.url.toString()
            )
        }
    }

    companion object {
        // Matches upstream NewPipeExtractor v0.27.1 (PR #1552) / NewPipe DownloaderImpl.
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0"
        private val CONTROL_OR_NON_ASCII = Regex("[^\\u0020-\\u007e]")

        internal fun isYouTubeCookieHost(url: String): Boolean {
            val parsed = url.toHttpUrlOrNull() ?: return false
            if (!parsed.isHttps) return false
            val host = parsed.host.lowercase()
            return host == "youtube.com" ||
                host.endsWith(".youtube.com") ||
                host == "youtu.be" ||
                host == "youtubei.googleapis.com"
        }

        internal fun mergeYouTubeCookies(
            url: String,
            existingCookies: List<String>,
            customCookie: String?
        ): String? {
            val pairs = linkedMapOf<String, String>()
            fun ingest(raw: String) {
                val sanitized = raw.replace(CONTROL_OR_NON_ASCII, "")
                for (part in sanitized.split(";")) {
                    val trimmed = part.trim()
                    if (trimmed.isEmpty()) continue
                    val eq = trimmed.indexOf('=')
                    if (eq <= 0) continue
                    val k = trimmed.substring(0, eq).trim()
                    if (k.isEmpty()) continue
                    pairs[k] = trimmed
                }
            }
            existingCookies.forEach(::ingest)
            if (!customCookie.isNullOrBlank() && isYouTubeCookieHost(url)) {
                ingest(customCookie)
            }
            return if (pairs.isEmpty()) null else pairs.values.joinToString("; ")
        }
    }
}
