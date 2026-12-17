package com.voxtunnel.app.extractor

import com.voxtunnel.app.data.model.AppSettings
import com.voxtunnel.app.data.network.OfflineModeException
import com.voxtunnel.app.data.network.OkHttpProvider
import com.voxtunnel.app.data.network.RequestCategory
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

/**
 * Custom NewPipeExtractor [Downloader] that routes all extractor requests through
 * [OkHttpProvider] (so Offline Mode, proxy tunnel, and request tracking always apply).
 */
class NewPipeOkHttpDownloader(
    private val okHttpProvider: OkHttpProvider
) : Downloader() {
    val activeSettings = AtomicReference(AppSettings())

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

        for ((name, values) in request.headers()) {
            builder.removeHeader(name)
            for (v in values) {
                builder.addHeader(name, v)
            }
        }

        val logId = okHttpProvider.tracker.record(
            category = RequestCategory.METADATA,
            method = httpMethod,
            rawUrl = url,
            note = "NewPipeExtractor"
        )

        val client = okHttpProvider.buildClient(settings, forStreaming = false)
        client.newCall(builder.build()).execute().use { resp ->
            okHttpProvider.tracker.updateStatus(logId, resp.code, "NewPipeExtractor")
            if (resp.code == 429) {
                throw ReCaptchaException("Rate limited (HTTP 429)", url)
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
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; rv:128.0) Gecko/20100101 Firefox/128.0"
    }
}
