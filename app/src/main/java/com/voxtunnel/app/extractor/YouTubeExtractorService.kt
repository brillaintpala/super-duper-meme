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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

class YouTubeExtractorService(
    private val okHttpProvider: OkHttpProvider
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val newPipeDownloader = NewPipeOkHttpDownloader(okHttpProvider)
    private val newPipeInitialized = AtomicBoolean(false)

    private fun ensureNewPipeInit() {
        if (newPipeInitialized.compareAndSet(false, true)) {
            NewPipe.init(newPipeDownloader)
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
            ExtractionMode.INVIDIOUS_PIPED -> listOf(ExtractionMode.INVIDIOUS_PIPED)
            ExtractionMode.INNERTUBE_SINGLE -> listOf(ExtractionMode.INNERTUBE_SINGLE)
            ExtractionMode.NEWPIPE_EXTRACTOR -> listOf(ExtractionMode.NEWPIPE_EXTRACTOR)
            ExtractionMode.AUTO -> buildList {
                if (hasTunnelInstance) add(ExtractionMode.INVIDIOUS_PIPED)
                add(ExtractionMode.INNERTUBE_SINGLE)
                add(ExtractionMode.NEWPIPE_EXTRACTOR)
            }
        }

        for (step in plan) {
            try {
                val res = when (step) {
                    ExtractionMode.INVIDIOUS_PIPED -> extractViaInvidiousOrPiped(videoId, canonicalUrl, settings)
                    ExtractionMode.INNERTUBE_SINGLE -> extractViaInnerTubeSinglePost(videoId, canonicalUrl, settings)
                    ExtractionMode.NEWPIPE_EXTRACTOR -> extractViaNewPipe(videoId, canonicalUrl, settings)
                    ExtractionMode.AUTO -> continue
                }
                if (res.streams.isNotEmpty()) return res
                errors.add("${step.name}: no playable muxed stream found")
            } catch (e: OfflineModeException) {
                throw e
            } catch (t: Throwable) {
                errors.add("${step.name}: ${t.message ?: t::class.java.simpleName}")
            }
        }

        throw IOException(
            "Could not extract a playable stream.\n" + errors.joinToString("\n• ", prefix = "• ")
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

    /**
     * Minimal 1-POST YouTube InnerTube `/player` call using the ANDROID_VR client payload.
     * Returns metadata, direct progressive muxed MP4 URLs (when available), and caption tracks
     * in a single HTTP request.
     */
    private fun extractViaInnerTubeSinglePost(
        videoId: String,
        canonicalUrl: String,
        settings: AppSettings
    ): ExtractedVideo {
        val url = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
        val vrUserAgent =
            "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
        val payload = buildJsonObject {
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "ANDROID_VR")
                    put("clientVersion", "1.60.19")
                    put("deviceMake", "Oculus")
                    put("deviceModel", "Quest 3")
                    put("osName", "Android")
                    put("osVersion", "12L")
                    put("androidSdkVersion", 32)
                    put("hl", "en")
                    put("gl", "US")
                }
            }
        }.toString()

        val logId = okHttpProvider.tracker.record(
            RequestCategory.METADATA,
            "POST",
            url,
            note = "InnerTube player (1 req)"
        )
        val client = okHttpProvider.buildClient(settings)
        val req = Request.Builder()
            .url(url)
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("User-Agent", vrUserAgent)
            .header("X-YouTube-Client-Name", "28")
            .header("X-YouTube-Client-Version", "1.60.19")
            .header("Origin", "https://www.youtube.com")
            .build()

        val body = client.newCall(req).execute().use { resp ->
            okHttpProvider.tracker.updateStatus(logId, resp.code, "InnerTube player (1 req)")
            if (!resp.isSuccessful) throw IOException("InnerTube HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }

        val root = json.parseToJsonElement(body).jsonObject
        val status = root["playabilityStatus"]?.jsonObject?.get("status")?.jsonPrimitive?.contentOrNull
        if (status != null && status != "OK") {
            val reason = root["playabilityStatus"]?.jsonObject?.get("reason")?.jsonPrimitive?.contentOrNull
            throw IOException("Playability $status${if (!reason.isNullOrBlank()) ": $reason" else ""}")
        }

        val details = root["videoDetails"]?.jsonObject
        val title = details?.get("title")?.jsonPrimitive?.contentOrNull ?: "YouTube Video"
        val author = details?.get("author")?.jsonPrimitive?.contentOrNull ?: ""
        val dur = details?.get("lengthSeconds")?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
        val thumb = details?.get("thumbnail")?.jsonObject?.get("thumbnails")
            ?.let { it as? JsonArray }
            ?.mapNotNull { it as? JsonObject }
            ?.lastOrNull()
            ?.get("url")?.jsonPrimitive?.contentOrNull
            ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

        val formats = root["streamingData"]?.jsonObject?.get("formats") as? JsonArray
        val streams = formats?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val streamUrl = o["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val mime = o["mimeType"]?.jsonPrimitive?.contentOrNull?.substringBefore(';') ?: "video/mp4"
            val height = o["height"]?.jsonPrimitive?.intOrNull ?: 360
            val label = o["qualityLabel"]?.jsonPrimitive?.contentOrNull ?: "${height}p"
            StreamCandidate(
                id = o["itag"]?.jsonPrimitive?.contentOrNull ?: label,
                label = "$label MP4 (1 req)",
                url = streamUrl,
                mimeType = mime,
                height = height,
                fps = o["fps"]?.jsonPrimitive?.intOrNull ?: 30,
                bitrate = o["bitrate"]?.jsonPrimitive?.intOrNull ?: 0,
                contentLength = o["contentLength"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: -1L,
                isMuxed = true,
                isSingleRequestSafe = true,
                userAgent = vrUserAgent
            )
        }?.sortedWith(
            compareByDescending<StreamCandidate> { it.mimeType.contains("mp4", true) }
                .thenByDescending { it.height }
        ).orEmpty()

        val captionTracks = root["captions"]?.jsonObject
            ?.get("playerCaptionsTracklistRenderer")?.jsonObject
            ?.get("captionTracks")
            ?.let { it as? JsonArray }
            ?.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val baseUrl = o["baseUrl"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val lang = o["languageCode"]?.jsonPrimitive?.contentOrNull ?: "en"
                val kind = o["kind"]?.jsonPrimitive?.contentOrNull
                val nameObj = o["name"]?.jsonObject
                val label = nameObj?.get("simpleText")?.jsonPrimitive?.contentOrNull
                    ?: (nameObj?.get("runs") as? JsonArray)?.firstOrNull()?.jsonObject
                        ?.get("text")?.jsonPrimitive?.contentOrNull
                    ?: lang
                CaptionTrackInfo(
                    languageCode = lang,
                    label = label,
                    url = baseUrl,
                    isAutoGenerated = kind.equals("asr", ignoreCase = true)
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
            captionTracks = captionTracks,
            extractorUsed = "InnerTube (1-POST)"
        )
    }

    /**
     * Full NewPipeExtractor v0.27.1 extraction (handles JS n-parameter & signature deciphering).
     */
    private fun extractViaNewPipe(
        videoId: String,
        canonicalUrl: String,
        settings: AppSettings
    ): ExtractedVideo {
        ensureNewPipeInit()
        newPipeDownloader.activeSettings.set(settings)

        val info = StreamInfo.getInfo(ServiceList.YouTube, canonicalUrl)
        val streams = info.videoStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .map { vs ->
                val fmt = vs.format?.suffix?.uppercase() ?: "MP4"
                val res = vs.getResolution().ifBlank { "${vs.height}p" }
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
                    isSingleRequestSafe = true
                )
            }
            .sortedWith(
                compareByDescending<StreamCandidate> { it.mimeType.contains("mp4", true) }
                    .thenByDescending { it.height }
            )

        val captions = info.subtitles
            .filter { it.isUrl && it.content.isNotBlank() }
            .map { sub ->
                CaptionTrackInfo(
                    languageCode = sub.languageTag.ifBlank { "en" },
                    label = sub.name?.takeIf { it.isNotBlank() } ?: sub.displayLanguageName.ifBlank { sub.languageTag },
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
            extractorUsed = "NewPipeExtractor"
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
            val req = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", OkHttpProvider.DEFAULT_USER_AGENT)
                .build()
            val body = client.newCall(req).execute().use { resp ->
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
}
