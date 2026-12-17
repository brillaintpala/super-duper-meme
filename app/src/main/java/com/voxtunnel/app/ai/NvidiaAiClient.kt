package com.voxtunnel.app.ai

import com.voxtunnel.app.data.model.AppSettings
import com.voxtunnel.app.data.model.CaptionCue
import com.voxtunnel.app.data.model.LanguageCatalog
import com.voxtunnel.app.data.model.LanguageOption
import com.voxtunnel.app.data.model.NvidiaModels
import com.voxtunnel.app.data.network.OfflineModeException
import com.voxtunnel.app.data.network.OkHttpProvider
import com.voxtunnel.app.data.network.RequestCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException

/**
 * Pure Kotlin parsers for NVIDIA NIM responses (unit-tested without Android runtime).
 */
object NvidiaResponseParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val THINK_BLOCK = Regex("<think>.*?</think>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val NUMBERED_LINE = Regex("""^\s*\[(\d+)\]\s*(.+?)\s*$""")
    private val CODE_FENCE = Regex("""^```[a-zA-Z]*\n?|\n?```$""")

    fun stripReasoning(raw: String): String {
        var s = THINK_BLOCK.replace(raw, "").trim()
        // Handle unclosed <think> tag if max_tokens cut it off
        val openIdx = s.indexOf("<think>", ignoreCase = true)
        if (openIdx >= 0) s = s.substring(0, openIdx).trim()
        s = CODE_FENCE.replace(s, "").trim()
        return s
    }

    fun parseNumberedTranslations(raw: String, batch: List<CaptionCue>): Map<Int, String> {
        val cleaned = stripReasoning(raw)
        val result = mutableMapOf<Int, String>()
        val validIndices = batch.map { it.index }.toSet()

        val lines = cleaned.lines().map { it.trim() }.filter { it.isNotEmpty() }
        for (line in lines) {
            val m = NUMBERED_LINE.find(line)
            if (m != null) {
                val idx = m.groupValues[1].toIntOrNull()
                val text = m.groupValues[2].trim().trim('"')
                if (idx != null && idx in validIndices && text.isNotEmpty()) {
                    result[idx] = text
                }
            }
        }

        // Fallback: if model returned exact line count without [index] brackets
        if (result.isEmpty() && lines.size == batch.size) {
            batch.forEachIndexed { pos, cue ->
                result[cue.index] = lines[pos].removePrefix("${pos + 1}.").removePrefix("${cue.index}:").trim()
            }
        }
        return result
    }

    fun parseRivaLineTranslations(raw: String, batch: List<CaptionCue>): Map<Int, String> {
        val lines = stripReasoning(raw).lines().map { it.trim() }.filter { it.isNotEmpty() }
        val result = mutableMapOf<Int, String>()
        if (lines.size == batch.size) {
            batch.forEachIndexed { pos, cue ->
                val cleaned = lines[pos].replace(Regex("""^\[\d+\]\s*"""), "").trim()
                if (cleaned.isNotEmpty()) result[cue.index] = cleaned
            }
            return result
        }
        // Try splitting by explicit marker if newlines collapsed
        val split = stripReasoning(raw).split(" ||| ").map { it.trim() }
        if (split.size == batch.size) {
            batch.forEachIndexed { pos, cue ->
                if (split[pos].isNotEmpty()) result[cue.index] = split[pos]
            }
        } else {
            return parseNumberedTranslations(raw, batch)
        }
        return result
    }

    fun parseAsrResponse(body: String, fallbackDurationMs: Long = 30_000L): List<CaptionCue> {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return if (body.isNotBlank()) listOf(CaptionCue(0, 0L, fallbackDurationMs, body.trim())) else emptyList()

        // 1. OpenAI-style segments
        val segments = root["segments"] as? JsonArray
        if (!segments.isNullOrEmpty()) {
            val cues = segments.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val start = ((o["start"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null) * 1000.0).toLong()
                val end = ((o["end"]?.jsonPrimitive?.doubleOrNull ?: (start / 1000.0 + 2.5)) * 1000.0).toLong()
                val text = o["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (text.isEmpty()) null else Triple(start, maxOf(end, start + 300L), text)
            }
            if (cues.isNotEmpty()) {
                return cues.mapIndexed { i, t -> CaptionCue(i, t.first, t.second, t.third) }
            }
        }

        // 2. Riva / Parakeet HTTP word-level timestamps (`words` or `word_time_offsets` or `results[].alternatives[].words`)
        data class TimedWord(val word: String, val startMs: Long, val endMs: Long)
        val words = mutableListOf<TimedWord>()

        fun collectWords(arr: JsonArray?) {
            if (arr == null) return
            for (el in arr) {
                val o = el as? JsonObject ?: continue
                val w = o["word"]?.jsonPrimitive?.contentOrNull
                    ?: o["text"]?.jsonPrimitive?.contentOrNull ?: continue
                val startMs = parseTimeField(o["start_time"] ?: o["startTime"] ?: o["start"])
                val endMs = parseTimeField(o["end_time"] ?: o["endTime"] ?: o["end"]) ?: (startMs?.plus(250L))
                if (startMs != null && endMs != null && w.isNotBlank()) {
                    words.add(TimedWord(w.trim(), startMs, maxOf(endMs, startMs + 50L)))
                }
            }
        }

        collectWords(root["words"] as? JsonArray)
        collectWords(root["word_time_offsets"] as? JsonArray)
        (root["results"] as? JsonArray)?.forEach { r ->
            val alts = (r as? JsonObject)?.get("alternatives") as? JsonArray
            val firstAlt = alts?.firstOrNull() as? JsonObject
            collectWords(firstAlt?.get("words") as? JsonArray)
        }

        if (words.isNotEmpty()) {
            val cues = mutableListOf<CaptionCue>()
            val buf = mutableListOf<TimedWord>()
            for (w in words) {
                val prev = buf.lastOrNull()
                val pause = if (prev != null) w.startMs - prev.endMs else 0L
                val bufDur = if (buf.isNotEmpty()) w.endMs - buf.first().startMs else 0L
                val prevEndsSentence = prev?.word?.lastOrNull() in charArrayOf('.', '?', '!')
                if (buf.isNotEmpty() && (prevEndsSentence || pause > 700L || buf.size >= 14 || bufDur > 6500L)) {
                    cues.add(
                        CaptionCue(
                            index = cues.size,
                            startMs = buf.first().startMs,
                            endMs = buf.last().endMs,
                            originalText = buf.joinToString(" ") { it.word }
                        )
                    )
                    buf.clear()
                }
                buf.add(w)
            }
            if (buf.isNotEmpty()) {
                cues.add(
                    CaptionCue(
                        index = cues.size,
                        startMs = buf.first().startMs,
                        endMs = buf.last().endMs,
                        originalText = buf.joinToString(" ") { it.word }
                    )
                )
            }
            return cues
        }

        // 3. Plain transcript fallback: distribute sentences evenly across duration
        val fullText = root["text"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: (root["results"] as? JsonArray)?.mapNotNull {
                ((it as? JsonObject)?.get("alternatives") as? JsonArray)
                    ?.firstOrNull()?.jsonObject?.get("transcript")?.jsonPrimitive?.contentOrNull
            }?.joinToString(" ")?.trim()
            ?: ""
        if (fullText.isEmpty()) return emptyList()
        val sentences = fullText.split(Regex("(?<=[.!?।。])\\s+")).filter { it.isNotBlank() }
        val totalChars = sentences.sumOf { it.length }.coerceAtLeast(1)
        var cursor = 0L
        return sentences.mapIndexed { i, sentence ->
            val slice = ((sentence.length.toDouble() / totalChars) * fallbackDurationMs).toLong().coerceAtLeast(800L)
            val cue = CaptionCue(i, cursor, cursor + slice, sentence.trim())
            cursor += slice
            cue
        }
    }

    private fun parseTimeField(el: kotlinx.serialization.json.JsonElement?): Long? {
        if (el == null) return null
        val prim = runCatching { el.jsonPrimitive }.getOrNull() ?: return null
        if (prim.isString) {
            val s = prim.content.trim().lowercase()
            if (s.endsWith("ms")) return s.removeSuffix("ms").toDoubleOrNull()?.toLong()
            if (s.endsWith("s")) return s.removeSuffix("s").toDoubleOrNull()?.let { (it * 1000.0).toLong() }
            return s.toDoubleOrNull()?.let { (it * 1000.0).toLong() }
        }
        val d = prim.doubleOrNull ?: return null
        // Parakeet HTTP returns seconds as floats (e.g. 1.24) or integer milliseconds when large (> 10000 and whole)
        return (d * 1000.0).toLong()
    }
}

class NvidiaAiClient(
    private val okHttpProvider: OkHttpProvider
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val fnIdRegex = Regex("^[A-Za-z0-9-]+$")

    data class TestResult(val ok: Boolean, val message: String, val latencyMs: Long)

    suspend fun testApiKey(settings: AppSettings): TestResult = withContext(Dispatchers.IO) {
        if (settings.offlineMode) return@withContext TestResult(false, "Offline Mode is ON.", 0L)
        val key = settings.nvidiaApiKey.trim()
        if (key.isEmpty()) return@withContext TestResult(false, "Enter an NVIDIA API key (nvapi-…) first.", 0L)

        val base = settings.nvidiaBaseUrl.trim().trimEnd('/').ifEmpty { NvidiaModels.DEFAULT_BASE_URL }
        val url = "$base/chat/completions"
        val model = settings.nvidiaTranslationModel.trim().ifEmpty { NvidiaModels.translationPresets.first().id }
        val isRiva = model.contains("riva-translate", ignoreCase = true)

        val payload = buildJsonObject {
            put("model", model)
            putJsonArray("messages") {
                if (isRiva) {
                    addJsonObject { put("role", "system"); put("content", "en-es-us") }
                    addJsonObject { put("role", "user"); put("content", "Hello") }
                } else {
                    addJsonObject { put("role", "user"); put("content", "Reply OK") }
                }
            }
            put("max_tokens", 8)
            put("temperature", 0)
            put("stream", false)
        }.toString()

        val logId = okHttpProvider.tracker.record(RequestCategory.NVIDIA_AI, "POST", url, note = "Test API key ($model)")
        val t0 = System.currentTimeMillis()
        runCatching {
            val req = Request.Builder()
                .url(url)
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("Authorization", "Bearer $key")
                .header("Accept", "application/json")
                .build()
            okHttpProvider.buildClient(settings).newCall(req).execute().use { resp ->
                val dt = System.currentTimeMillis() - t0
                val body = resp.body?.string().orEmpty()
                okHttpProvider.tracker.updateStatus(logId, resp.code, "Test key (${dt}ms)")
                if (resp.isSuccessful) {
                    val reply = extractAssistantContent(body).take(40)
                    TestResult(true, "Connected to $model in ${dt}ms${if (reply.isNotBlank()) " (“$reply”)" else ""}", dt)
                } else {
                    val hint = when (resp.code) {
                        401, 403 -> "Invalid or expired NVIDIA API key."
                        404 -> "Model not found: $model"
                        429 -> "Rate limited. Wait a moment and retry."
                        else -> body.take(180)
                    }
                    TestResult(false, "HTTP ${resp.code}: $hint", dt)
                }
            }
        }.getOrElse { e ->
            val dt = System.currentTimeMillis() - t0
            okHttpProvider.tracker.updateStatus(logId, null, "Error: ${e.message}")
            TestResult(false, e.message ?: "Connection error", dt)
        }
    }

    /**
     * Translates all [cues] into [target]. When [AppSettings.singleRequestBatchTranslation] is ON,
     * sends all cues in a SINGLE HTTP POST up to ~11,000 characters (~2,800 tokens), splitting
     * sequentially only for very long videos.
     */
    suspend fun translateCues(
        cues: List<CaptionCue>,
        sourceLang: LanguageOption,
        target: LanguageOption,
        settings: AppSettings,
        onBatchProgress: (done: Int, total: Int, requests: Int) -> Unit = { _, _, _ -> }
    ): Pair<List<CaptionCue>, Int> = withContext(Dispatchers.IO) {
        if (settings.offlineMode) throw OfflineModeException()
        val key = settings.nvidiaApiKey.trim()
        if (key.isEmpty()) throw IOException("NVIDIA API key is empty.")
        if (cues.isEmpty()) return@withContext emptyList<CaptionCue>() to 0

        val requestedModel = settings.nvidiaTranslationModel.trim().ifEmpty { NvidiaModels.translationPresets.first().id }
        val wantsRiva = requestedModel.contains("riva-translate", ignoreCase = true)
        val rivaPair = if (wantsRiva) buildRivaPair(sourceLang, target) else null
        val effectiveModel = if (wantsRiva && rivaPair == null) {
            // Riva Translate v2 supports English <-> 36 languages; gracefully use Llama 3.3 70B otherwise (e.g. Malayalam/Tamil).
            "meta/llama-3.3-70b-instruct"
        } else {
            requestedModel
        }
        val useRivaProtocol = wantsRiva && rivaPair != null

        val maxBatchChars = when {
            useRivaProtocol -> 4_500
            settings.singleRequestBatchTranslation -> 11_500
            else -> 2_200
        }
        val batches = chunkCues(cues, maxBatchChars)
        val translatedMap = mutableMapOf<Int, String>()
        var requests = 0

        for ((bIdx, batch) in batches.withIndex()) {
            onBatchProgress(translatedMap.size, cues.size, requests)
            val content = if (useRivaProtocol) {
                callChatCompletion(
                    baseUrl = settings.nvidiaBaseUrl,
                    apiKey = key,
                    model = effectiveModel,
                    systemPrompt = rivaPair!!,
                    userPrompt = batch.joinToString("\n") { it.originalText.replace("\n", " ") },
                    maxTokens = 4096,
                    settings = settings,
                    note = "Riva translate ${bIdx + 1}/${batches.size} (${batch.size} cues)"
                )
            } else {
                val sys = "You are an expert video dubbing translator. Translate every numbered subtitle line from " +
                    "${sourceLang.name} to natural, spoken ${target.name} (${target.nativeName}) suitable for voice-over dubbing. " +
                    "Keep each translation roughly similar in spoken duration. Preserve names and brand terms. " +
                    "Return ONLY the translated lines in exact format `[index] translation` — one per line, same indices, no commentary, no extra text."
                val usr = batch.joinToString("\n") { "[${it.index}] ${it.originalText.replace("\n", " ")}" }
                callChatCompletion(
                    baseUrl = settings.nvidiaBaseUrl,
                    apiKey = key,
                    model = effectiveModel,
                    systemPrompt = sys,
                    userPrompt = usr,
                    maxTokens = 8192,
                    settings = settings,
                    note = "NIM translate ${bIdx + 1}/${batches.size} (${batch.size} cues)"
                )
            }
            requests++
            val parsed = if (useRivaProtocol) {
                NvidiaResponseParser.parseRivaLineTranslations(content, batch)
            } else {
                NvidiaResponseParser.parseNumberedTranslations(content, batch)
            }
            translatedMap.putAll(parsed)
        }
        onBatchProgress(cues.size, cues.size, requests)

        val updated = cues.map { cue ->
            val tr = translatedMap[cue.index]
            if (!tr.isNullOrBlank()) cue.copy(translatedText = tr) else cue
        }
        updated to requests
    }

    private fun callChatCompletion(
        baseUrl: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
        settings: AppSettings,
        note: String
    ): String {
        val base = baseUrl.trim().trimEnd('/').ifEmpty { NvidiaModels.DEFAULT_BASE_URL }
        val url = "$base/chat/completions"
        val payload = buildJsonObject {
            put("model", model)
            putJsonArray("messages") {
                addJsonObject { put("role", "system"); put("content", systemPrompt) }
                addJsonObject { put("role", "user"); put("content", userPrompt) }
            }
            put("temperature", 0.2)
            put("top_p", 0.9)
            put("max_tokens", maxTokens)
            put("stream", false)
        }.toString()

        val logId = okHttpProvider.tracker.record(RequestCategory.NVIDIA_AI, "POST", url, note = note)
        val req = Request.Builder()
            .url(url)
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .build()

        okHttpProvider.buildClient(settings).newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            okHttpProvider.tracker.updateStatus(logId, resp.code, note)
            if (!resp.isSuccessful) {
                throw IOException("NVIDIA translation HTTP ${resp.code}: ${extractErrorMessage(body)}")
            }
            return extractAssistantContent(body)
        }
    }

    /**
     * Synthesizes WAV audio (LINEAR_PCM) via NVIDIA Magpie TTS Multilingual NVCF HTTP REST API.
     */
    suspend fun synthesizeMagpieWav(
        text: String,
        target: LanguageOption,
        outputFile: File,
        settings: AppSettings
    ): File = withContext(Dispatchers.IO) {
        if (settings.offlineMode) throw OfflineModeException()
        val key = settings.nvidiaApiKey.trim()
        if (key.isEmpty()) throw IOException("NVIDIA API key is empty.")
        val magpieLang = target.magpieLanguage ?: throw IOException("Magpie TTS does not support ${target.name}.")
        val magpieLocale = target.magpieLocale ?: throw IOException("Magpie TTS does not support ${target.name}.")

        val fnId = settings.nvidiaMagpieFnId.trim().ifEmpty { NvidiaModels.DEFAULT_MAGPIE_TTS_FN_ID }
        require(fnIdRegex.matches(fnId)) { "Invalid Magpie NVCF Function ID." }

        val speaker = settings.nvidiaMagpieSpeaker.trim().ifEmpty { "Aria" }
        val emotion = settings.nvidiaMagpieEmotion.trim()
        val primaryVoice = if (emotion.isNotEmpty() && !emotion.equals("Default", true)) {
            "Magpie-Multilingual.$magpieLocale.$speaker.$emotion"
        } else {
            "Magpie-Multilingual.$magpieLocale.$speaker"
        }
        val neutralVoice = "Magpie-Multilingual.$magpieLocale.$speaker"
        val cleanText = text.trim().take(1950)
        val url = "https://$fnId.invocation.api.nvcf.nvidia.com/v1/audio/synthesize"

        try {
            requestMagpie(url, key, cleanText, magpieLang, primaryVoice, settings.nvidiaMagpieSampleRate, outputFile, settings)
        } catch (e: IOException) {
            if (primaryVoice != neutralVoice && (e.message?.contains("400") == true || e.message?.contains("422") == true)) {
                requestMagpie(url, key, cleanText, magpieLang, neutralVoice, settings.nvidiaMagpieSampleRate, outputFile, settings)
            } else {
                throw e
            }
        }
    }

    private fun requestMagpie(
        url: String,
        apiKey: String,
        text: String,
        language: String,
        voice: String,
        sampleRate: Int,
        outputFile: File,
        settings: AppSettings
    ): File {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("text", text)
            .addFormDataPart("language", language)
            .addFormDataPart("voice", voice)
            .addFormDataPart("encoding", "LINEAR_PCM")
            .addFormDataPart("sample_rate_hz", sampleRate.coerceIn(16000, 44100).toString())
            .build()

        val logId = okHttpProvider.tracker.record(
            RequestCategory.NVIDIA_AI,
            "POST",
            url,
            note = "Magpie TTS ($language, ${text.length} chars)"
        )
        val req = Request.Builder()
            .url(url)
            .post(body)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "audio/wav, application/octet-stream, application/json")
            .build()

        okHttpProvider.buildClient(settings).newCall(req).execute().use { resp ->
            val bytes = resp.body?.bytes() ?: ByteArray(0)
            okHttpProvider.tracker.updateStatus(logId, resp.code, "Magpie TTS (${bytes.size / 1024} KB)")
            if (!resp.isSuccessful) {
                val msg = String(bytes, Charsets.UTF_8).take(220)
                throw IOException("NVIDIA Magpie TTS HTTP ${resp.code}: $msg")
            }
            if (bytes.size < 44) {
                throw IOException("NVIDIA Magpie TTS returned empty audio (${bytes.size} bytes)")
            }
            outputFile.parentFile?.mkdirs()
            outputFile.writeBytes(bytes)
            return outputFile
        }
    }

    suspend fun listMagpieVoices(settings: AppSettings): List<String> = withContext(Dispatchers.IO) {
        if (settings.offlineMode) throw OfflineModeException()
        val key = settings.nvidiaApiKey.trim()
        if (key.isEmpty()) throw IOException("Enter an NVIDIA API key first.")
        val fnId = settings.nvidiaMagpieFnId.trim().ifEmpty { NvidiaModels.DEFAULT_MAGPIE_TTS_FN_ID }
        require(fnIdRegex.matches(fnId)) { "Invalid Magpie NVCF Function ID." }
        val url = "https://$fnId.invocation.api.nvcf.nvidia.com/v1/audio/list_voices"
        val logId = okHttpProvider.tracker.record(RequestCategory.NVIDIA_AI, "GET", url, note = "List Magpie voices")
        val req = Request.Builder().url(url).get().header("Authorization", "Bearer $key").build()
        okHttpProvider.buildClient(settings).newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            okHttpProvider.tracker.updateStatus(logId, resp.code)
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}: ${body.take(180)}")
            val speakers = linkedSetOf<String>()
            Regex("""Magpie-Multilingual\.[A-Z-]+\.([A-Za-z]+)""").findAll(body).forEach {
                speakers.add(it.groupValues[1])
            }
            if (speakers.isEmpty()) LanguageCatalog.magpieSpeakers else speakers.toList()
        }
    }

    /**
     * Transcribes a 16-bit mono WAV file in a single POST via NVIDIA Parakeet ASR NVCF HTTP API.
     */
    suspend fun transcribeWav(
        wavFile: File,
        durationMs: Long,
        settings: AppSettings
    ): List<CaptionCue> = withContext(Dispatchers.IO) {
        if (settings.offlineMode) throw OfflineModeException()
        val key = settings.nvidiaApiKey.trim()
        if (key.isEmpty()) throw IOException("NVIDIA API key is empty.")
        val fnId = settings.nvidiaAsrFnId.trim().ifEmpty { NvidiaModels.DEFAULT_PARAKEET_EN_FN_ID }
        require(fnIdRegex.matches(fnId)) { "Invalid Parakeet ASR NVCF Function ID." }
        val url = "https://$fnId.invocation.api.nvcf.nvidia.com/v1/audio/transcriptions"

        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("language", settings.nvidiaAsrLanguage.ifBlank { "en-US" })
            .addFormDataPart("word_time_offsets", "True")
            .addFormDataPart("file", wavFile.name, wavFile.asRequestBody("audio/wav".toMediaType()))
            .build()

        val logId = okHttpProvider.tracker.record(
            RequestCategory.NVIDIA_AI,
            "POST",
            url,
            note = "Parakeet ASR (${wavFile.length() / 1024} KB)"
        )
        val req = Request.Builder()
            .url(url)
            .post(body)
            .header("Authorization", "Bearer $key")
            .build()

        okHttpProvider.buildClient(settings).newCall(req).execute().use { resp ->
            val respBody = resp.body?.string().orEmpty()
            okHttpProvider.tracker.updateStatus(logId, resp.code, "Parakeet ASR")
            if (!resp.isSuccessful) {
                throw IOException("NVIDIA Parakeet ASR HTTP ${resp.code}: ${extractErrorMessage(respBody)}")
            }
            NvidiaResponseParser.parseAsrResponse(respBody, durationMs)
        }
    }

    private fun buildRivaPair(source: LanguageOption, target: LanguageOption): String? {
        val s = source.rivaCode ?: return null
        val t = target.rivaCode ?: return null
        if (s != "en" && t != "en") return null
        return "$s-$t"
    }

    private fun chunkCues(cues: List<CaptionCue>, maxChars: Int): List<List<CaptionCue>> {
        val out = mutableListOf<List<CaptionCue>>()
        var cur = mutableListOf<CaptionCue>()
        var len = 0
        for (cue in cues) {
            val itemLen = cue.originalText.length + 10
            if (cur.isNotEmpty() && len + itemLen > maxChars) {
                out.add(cur)
                cur = mutableListOf()
                len = 0
            }
            cur.add(cue)
            len += itemLen
        }
        if (cur.isNotEmpty()) out.add(cur)
        return out
    }

    private fun extractAssistantContent(body: String): String {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return body
        val choices = root["choices"] as? JsonArray ?: return ""
        val first = choices.firstOrNull() as? JsonObject ?: return ""
        val msg = first["message"] as? JsonObject ?: return ""
        return msg["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
    }

    private fun extractErrorMessage(body: String): String {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
        val detail = root?.get("detail")?.jsonPrimitive?.contentOrNull
            ?: (root?.get("error") as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull
            ?: root?.get("message")?.jsonPrimitive?.contentOrNull
        return (detail ?: body).take(220)
    }
}
