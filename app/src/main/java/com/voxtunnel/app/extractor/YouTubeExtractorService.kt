package com.voxtunnel.app.extractor

import com.voxtunnel.app.data.model.AppSettings
import com.voxtunnel.app.data.model.CaptionCue
import com.voxtunnel.app.data.model.CaptionTrackInfo
import com.voxtunnel.app.data.model.ExtractedVideo
import com.voxtunnel.app.data.model.ExtractionMode
import com.voxtunnel.app.data.model.StreamCandidate
import com.voxtunnel.app.data.network.OfflineModeException
import com.voxtunnel.app.data.network.OkHttpProvider
import com.voxtunnel.app.data.network.RequestCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Request
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class YouTubeExtractorService(
    private val okHttpProvider: OkHttpProvider
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val newPipeDownloader = NewPipeOkHttpDownloader(okHttpProvider)
    private val newPipeInitialized = AtomicBoolean(false)

    private fun ensureNewPipeInit() {
        if (newPipeInitialized.compareAndSet(false, true)) {
            val locale = Locale.getDefault()
            val localization = if (locale.language.isNullOrBlank()) {
                Localization.DEFAULT
            } else {
                Localization.fromLocale(locale)
            }
            val country = if (locale.country.isNullOrBlank()) {
                ContentCountry.DEFAULT
            } else {
                ContentCountry(locale.country)
            }
            NewPipe.init(newPipeDownloader, localization, country)
        }
    }

    suspend fun extract(parsed: ParsedInput, settings: AppSettings): ExtractedVideo = withContext(Dispatchers.IO) {
        if (settings.offlineMode) throw OfflineModeException()
        when (parsed) {
            is ParsedInput.DirectVideo -> ExtractedVideo(
                videoId = parsed.id,
                sourceUrl = parsed.url,
                title = parsed.suggestedTitle,
                author = "Direct Stream",
                durationSeconds = 0L,
                streams = listOf(
                    StreamCandidate(
                        id = "direct",
                        label = "Direct (1 req)",
                        url = parsed.url,
                        isMuxed = true,
                        isSingleRequestSafe = true
                    )
                ),
                extractorUsed = "Direct URL"
            )
            is ParsedInput.YouTube -> extractYouTube(parsed.videoId, parsed.canonicalUrl, settings)
            ParsedInput.Invalid -> throw IllegalArgumentException("Enter a valid YouTube link, video ID, or direct video URL.")
        }
    }

    private fun extractYouTube(videoId: String, canonicalUrl: String, settings: AppSettings): ExtractedVideo {
        val errors = mutableListOf<String>()
        val hasTunnelInstance = settings.invidiousPipedUrl.trim().isNotEmpty()

        val plan: List<ExtractionMode> = when (settings.extractionMode) {
            ExtractionMode.NEWPIPE_EXTRACTOR,
            ExtractionMode.INNERTUBE_SINGLE -> listOf(ExtractionMode.NEWPIPE_EXTRACTOR)
            ExtractionMode.INVIDIOUS_PIPED -> listOf(ExtractionMode.INVIDIOUS_PIPED)
            ExtractionMode.AUTO -> buildList {
                add(ExtractionMode.NEWPIPE_EXTRACTOR)
                if (hasTunnelInstance) add(ExtractionMode.INVIDIOUS_PIPED)
            }
        }

        for (step in plan) {
            try {
                val res = when (step) {
                    ExtractionMode.NEWPIPE_EXTRACTOR,
                    ExtractionMode.INNERTUBE_SINGLE -> extractViaNewPipe(videoId, canonicalUrl, settings)
                    ExtractionMode.INVIDIOUS_PIPED -> extractViaInvidiousOrPiped(videoId, canonicalUrl, settings)
                    ExtractionMode.AUTO -> continue
                }
                if (res.streams.isNotEmpty()) return res
                errors.add("${labelFor(step)}: no playable single-request muxed stream found")
            } catch (e: OfflineModeException) {
                throw e
            } catch (t: Throwable) {
                errors.add("${labelFor(step)}: ${formatExtractionError(t)}")
            }
        }

        val summary = if (errors.size == 1) {
            errors.first()
        } else {
            errors.joinToString("\n• ", prefix = "• ")
        }
        throw IOException("Could not extract video stream.\n$summary")
    }

    private fun labelFor(mode: ExtractionMode): String = when (mode) {
        ExtractionMode.NEWPIPE_EXTRACTOR, ExtractionMode.INNERTUBE_SINGLE -> "NewPipe"
        ExtractionMode.INVIDIOUS_PIPED -> "Invidious/Piped"
        ExtractionMode.AUTO -> "Auto"
    }

    private fun formatExtractionError(t: Throwable): String {
        val root = if (t is ContentNotAvailableException && t.cause != null) t.cause!! else t
        return when (root) {
            is SignInConfirmNotBotException ->
                "YouTube temporarily blocked anonymous access from this IP (bot check / LOGIN_REQUIRED). " +
                    "Try switching Wi-Fi/mobile data, changing or disabling VPN, using a proxy tunnel, " +
                    "or enabling a custom YouTube cookie in Settings."
            is ReCaptchaException ->
                "YouTube rate-limited this IP (HTTP 429 / reCAPTCHA). Wait briefly, switch network/proxy, " +
                    "or add a custom YouTube cookie in Settings."
            is AgeRestrictedContentException ->
                "This video is age-restricted. Enable a custom YouTube cookie in Settings to access it."
            is PrivateContentException ->
                "This video is private."
            is PaidContentException ->
                "This video is paid or members-only."
            is GeographicRestrictionException ->
                "This video is not available in your region."
            else -> t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
        }
    }

    /**
     * NewPipeExtractor v0.27.1 extraction (matches official NewPipe: device locale/country,
     * Firefox 153 User-Agent, JS n-parameter & signature deciphering, and VisionOS/Web stream headers).
     */
    private fun extractViaNewPipe(
        videoId: String,
        canonicalUrl: String,
        settings: AppSettings
    ): ExtractedVideo {
        ensureNewPipeInit()
        newPipeDownloader.activeSettings.set(settings)

        val extractor = ServiceList.YouTube.getStreamExtractor(canonicalUrl)
        val info = StreamInfo.getInfo(extractor)
        val localization = runCatching { NewPipe.getPreferredLocalization() }
            .getOrDefault(Localization.DEFAULT)

        val streams = info.videoStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .map { vs ->
                val fmt = vs.format?.suffix?.uppercase() ?: "MP4"
                val res = vs.getResolution().ifBlank { "${vs.height}p" }
                val (streamUa, streamHeaders) = buildYouTubeStreamHeaders(vs.content, localization)
                StreamCandidate(
                    id = "${vs.itag}_$res",
                    label = "$res $fmt (1 req)",
                    url = vs.content,
                    mimeType = vs.format?.mimeType ?: "video/mp4",
                    height = vs.height.takeIf { it > 0 } ?: res.filter { it.isDigit() }.toIntOrNull() ?: 360,
                    fps = vs.fps.takeIf { it > 0 } ?: 30,
                    bitrate = vs.bitrate,
                    contentLength = vs.itagItem?.contentLength ?: -1L,
                    isMuxed = true,
                    isSingleRequestSafe = true,
                    userAgent = streamUa,
                    headers = streamHeaders
                )
            }
            .sortedWith(
                compareByDescending<StreamCandidate> { it.mimeType.contains("mp4", true) }
                    .thenByDescending { it.height }
            )

        if (streams.isEmpty()) {
            val hasAdaptive = info.videoOnlyStreams.isNotEmpty() || info.audioStreams.isNotEmpty()
            val detail = if (hasAdaptive) {
                "only split adaptive (non-muxed) streams were returned; no single-request progressive MP4 stream is available for this video"
            } else {
                "no playable progressive stream returned (video may be a livestream or unavailable)"
            }
            throw IOException(detail)
        }

        // Request WebVTT tracks explicitly (StreamInfo.subtitles defaults to TTML).
        val rawSubtitles = runCatching { extractor.getSubtitles(MediaFormat.VTT) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?: info.subtitles

        val captions = rawSubtitles
            .filter { it.isUrl && it.content.isNotBlank() }
            .map { sub ->
                CaptionTrackInfo(
                    languageCode = sub.languageTag.ifBlank { "en" },
                    label = sub.name?.takeIf { it.isNotBlank() }
                        ?: sub.displayLanguageName.ifBlank { sub.languageTag },
                    url = sub.content,
                    isAutoGenerated = sub.isAutoGenerated
                )
            }

        val thumb = info.thumbnails.maxByOrNull { it.width }?.url
            ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

        return ExtractedVideo(
            videoId = videoId,
            sourceUrl = canonicalUrl,
            title = info.name.ifBlank { "YouTube Video" },
            author = info.uploaderName.orEmpty(),
            durationSeconds = info.duration.coerceAtLeast(0L),
            thumbnailUrl = thumb,
            streams = streams,
            captionTracks = captions,
            extractorUsed = "NewPipe"
        )
    }

    /**
     * Single HTTP GET against a user-configured Invidious or Piped tunnel instance.
     * Returns metadata, progressive muxed streams, and caption tracks in 1 request.
     */
    private fun extractViaInvidiousOrPiped(
        videoId: String,
        canonicalUrl: String,
        settings: AppSettings
    ): ExtractedVideo {
        val base = settings.invidiousPipedUrl.trim().trimEnd('/')
        if (base.isEmpty()) throw IOException("No Invidious/Piped tunnel URL set in Settings.")

        val isPiped = base.contains("piped", ignoreCase = true) || base.contains("/streams")
        val endpoint = if (isPiped) "$base/streams/$videoId" else "$base/api/v1/videos/$videoId"

        val logId = okHttpProvider.tracker.record(
            RequestCategory.METADATA,
            "GET",
            endpoint,
            note = if (isPiped) "Piped tunnel (1 req)" else "Invidious tunnel (1 req)"
        )
        val client = okHttpProvider.buildClient(settings)
        val req = Request.Builder().url(endpoint).get().header("Accept", "application/json").build()
        val body = client.newCall(req).execute().use { resp ->
            okHttpProvider.tracker.updateStatus(logId, resp.code)
            if (!resp.isSuccessful) throw IOException("Tunnel HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        val root = json.parseToJsonElement(body).jsonObject

        return if (root.containsKey("formatStreams") || root.containsKey("videoId")) {
            parseInvidious(videoId, canonicalUrl, base, root, settings)
        } else {
            parsePiped(videoId, canonicalUrl, base, root)
        }
    }

    private fun parseInvidious(
        videoId: String,
        canonicalUrl: String,
        base: String,
        root: JsonObject,
        settings: AppSettings
    ): ExtractedVideo {
        val title = root["title"]?.jsonPrimitive?.contentOrNull ?: "YouTube Video"
        val author = root["author"]?.jsonPrimitive?.contentOrNull ?: ""
        val dur = root["lengthSeconds"]?.jsonPrimitive?.longOrNull ?: 0L
        val thumb = (root["videoThumbnails"] as? JsonArray)
            ?.mapNotNull { it as? JsonObject }
            ?.firstOrNull { (it["width"]?.jsonPrimitive?.intOrNull ?: 0) >= 320 }
            ?.get("url")?.jsonPrimitive?.contentOrNull
            ?.let { absolutize(base, it) }

        val streams = (root["formatStreams"] as? JsonArray)?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            var url = o["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            url = absolutize(base, url)
            if (settings.invidiousProxyVideo) {
                val itag = o["itag"]?.jsonPrimitive?.contentOrNull
                url = if (url.startsWith(base)) {
                    if (url.contains("local=true")) url else "$url${if ('?' in url) '&' else '?'}local=true"
                } else if (!itag.isNullOrBlank()) {
                    "$base/latest_version?id=$videoId&itag=$itag&local=true"
                } else url
            }
            val qLabel = o["qualityLabel"]?.jsonPrimitive?.contentOrNull ?: "360p"
            val height = qLabel.filter { it.isDigit() }.toIntOrNull() ?: 360
            StreamCandidate(
                id = o["itag"]?.jsonPrimitive?.contentOrNull ?: qLabel,
                label = "$qLabel · Invidious (1 req)",
                url = url,
                mimeType = o["type"]?.jsonPrimitive?.contentOrNull?.substringBefore(';') ?: "video/mp4",
                height = height,
                fps = o["fps"]?.jsonPrimitive?.intOrNull ?: 30,
                isMuxed = true,
                isSingleRequestSafe = true,
                isProxied = settings.invidiousProxyVideo
            )
        }?.sortedByDescending { it.height }.orEmpty()

        val captions = (root["captions"] as? JsonArray)?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val url = o["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val label = o["label"]?.jsonPrimitive?.contentOrNull ?: "Captions"
            val lang = o["language_code"]?.jsonPrimitive?.contentOrNull
                ?: o["languageCode"]?.jsonPrimitive?.contentOrNull ?: "en"
            CaptionTrackInfo(
                languageCode = lang,
                label = label,
                url = absolutize(base, url),
                isAutoGenerated = label.contains("auto", ignoreCase = true)
            )
        }.orEmpty()

        return ExtractedVideo(
            videoId = videoId,
            sourceUrl = canonicalUrl,
            title = title,
            author = author,
            durationSeconds = dur,
            thumbnailUrl = thumb,
            streams = streams,
            captionTracks = captions,
            extractorUsed = "Invidious Tunnel"
        )
    }

    private fun parsePiped(
        videoId: String,
        canonicalUrl: String,
        base: String,
        root: JsonObject
    ): ExtractedVideo {
        val title = root["title"]?.jsonPrimitive?.contentOrNull ?: "YouTube Video"
        val author = root["uploader"]?.jsonPrimitive?.contentOrNull ?: ""
        val dur = root["duration"]?.jsonPrimitive?.longOrNull ?: 0L
        val thumb = root["thumbnailUrl"]?.jsonPrimitive?.contentOrNull?.let { absolutize(base, it) }

        val streams = (root["videoStreams"] as? JsonArray)?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            if (o["videoOnly"]?.jsonPrimitive?.booleanOrNull == true) return@mapNotNull null
            val url = o["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val quality = o["quality"]?.jsonPrimitive?.contentOrNull ?: "360p"
            val height = o["height"]?.jsonPrimitive?.intOrNull ?: quality.filter { it.isDigit() }.toIntOrNull() ?: 360
            StreamCandidate(
                id = "${quality}_${o["mimeType"]?.jsonPrimitive?.contentOrNull}",
                label = "$quality · Piped (1 req)",
                url = absolutize(base, url),
                mimeType = o["mimeType"]?.jsonPrimitive?.contentOrNull?.substringBefore(';') ?: "video/mp4",
                height = height,
                fps = o["fps"]?.jsonPrimitive?.intOrNull ?: 30,
                bitrate = o["bitrate"]?.jsonPrimitive?.intOrNull ?: 0,
                contentLength = o["contentLength"]?.jsonPrimitive?.longOrNull ?: -1L,
                isMuxed = true,
                isSingleRequestSafe = true,
                isProxied = true
            )
        }?.sortedByDescending { it.height }.orEmpty()

        val captions = (root["subtitles"] as? JsonArray)?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val url = o["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            CaptionTrackInfo(
                languageCode = o["code"]?.jsonPrimitive?.contentOrNull ?: "en",
                label = o["name"]?.jsonPrimitive?.contentOrNull ?: "Captions",
                url = absolutize(base, url),
                isAutoGenerated = o["autoGenerated"]?.jsonPrimitive?.booleanOrNull ?: false
            )
        }.orEmpty()

        return ExtractedVideo(
            videoId = videoId,
            sourceUrl = canonicalUrl,
            title = title,
            author = author,
            durationSeconds = dur,
            thumbnailUrl = thumb,
            streams = streams,
            captionTracks = captions,
            extractorUsed = "Piped Tunnel"
        )
    }

    suspend fun fetchCaptions(track: CaptionTrackInfo, settings: AppSettings): List<CaptionCue> =
        withContext(Dispatchers.IO) {
            if (settings.offlineMode) throw OfflineModeException()
            val url = if (track.url.contains("youtube.com/api/timedtext") && !track.url.contains("fmt=")) {
                "${track.url}&fmt=json3"
            } else {
                track.url
            }
            val logId = okHttpProvider.tracker.record(
                RequestCategory.CAPTIONS,
                "GET",
                url,
                note = "Captions (${track.languageCode})"
            )
            val client = okHttpProvider.buildClient(settings)
            val reqBuilder = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", NewPipeOkHttpDownloader.USER_AGENT)
            if (settings.youtubeCookieEnabled && settings.youtubeCookie.isNotBlank()) {
                val cookie = NewPipeOkHttpDownloader.mergeYouTubeCookies(url, emptyList(), settings.youtubeCookie)
                if (!cookie.isNullOrEmpty()) reqBuilder.header("Cookie", cookie)
            }
            val body = client.newCall(reqBuilder.build()).execute().use { resp ->
                okHttpProvider.tracker.updateStatus(logId, resp.code)
                if (!resp.isSuccessful) throw IOException("Caption download HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
            SubtitleParser.parse(body)
        }

    suspend fun downloadThumbnail(url: String, dest: File, settings: AppSettings): Boolean =
        withContext(Dispatchers.IO) {
            if (settings.offlineMode || !settings.downloadThumbnails) return@withContext false
            if (dest.exists() && dest.length() > 0L) return@withContext true
            runCatching {
                val logId = okHttpProvider.tracker.record(RequestCategory.THUMBNAIL, "GET", url, note = "Thumbnail")
                val client = okHttpProvider.buildClient(settings)
                val req = Request.Builder().url(url).get().build()
                client.newCall(req).execute().use { resp ->
                    okHttpProvider.tracker.updateStatus(logId, resp.code)
                    if (!resp.isSuccessful) return@use false
                    val bytes = resp.body?.bytes() ?: return@use false
                    dest.parentFile?.mkdirs()
                    FileOutputStream(dest).use { it.write(bytes) }
                    true
                }
            }.getOrDefault(false)
        }

    private fun absolutize(base: String, pathOrUrl: String): String {
        if (pathOrUrl.startsWith("http://", true) || pathOrUrl.startsWith("https://", true)) return pathOrUrl
        return if (pathOrUrl.startsWith("/")) "$base$pathOrUrl" else "$base/$pathOrUrl"
    }

    companion object {
        private const val YOUTUBE_BASE_URL = "https://www.youtube.com"

        /**
         * Mirrors upstream NewPipe's `YoutubeHttpDataSource` header selection so googlevideo
         * accepts the single-GET stream request without HTTP 403.
         */
        internal fun buildYouTubeStreamHeaders(
            url: String,
            localization: Localization = Localization.DEFAULT
        ): Pair<String, Map<String, String>> {
            val headers = linkedMapOf<String, String>()
            if (YoutubeParsingHelper.isWebStreamingUrl(url)) {
                headers["Origin"] = YOUTUBE_BASE_URL
                headers["Referer"] = YOUTUBE_BASE_URL
                headers["Sec-Fetch-Dest"] = "empty"
                headers["Sec-Fetch-Mode"] = "cors"
                headers["Sec-Fetch-Site"] = "cross-site"
            }
            headers["TE"] = "trailers"
            val ua = if (YoutubeParsingHelper.isVisionOsStreamingUrl(url)) {
                YoutubeParsingHelper.getVisionOsUserAgent(localization)
            } else {
                NewPipeOkHttpDownloader.USER_AGENT
            }
            return ua to headers
        }
    }
}
