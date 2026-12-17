package com.voxtunnel.app.ai

import android.content.Context
import android.net.Uri
import com.voxtunnel.app.data.model.AppSettings
import com.voxtunnel.app.data.model.CaptionCue
import com.voxtunnel.app.data.model.DubTrackMeta
import com.voxtunnel.app.data.model.DubbingProgress
import com.voxtunnel.app.data.model.LanguageCatalog
import com.voxtunnel.app.data.model.OfflineTtsMode
import com.voxtunnel.app.data.model.VideoLibraryItem
import com.voxtunnel.app.data.storage.LibraryRepository
import com.voxtunnel.app.extractor.SubtitleParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class DubbingOrchestrator(
    private val context: Context,
    private val library: LibraryRepository,
    private val nvidiaAi: NvidiaAiClient,
    private val mlKit: OfflineMlKitTranslator,
    private val offlineTts: OfflineTtsEngine
) {
    data class DubResult(
        val cues: List<CaptionCue>,
        val track: DubTrackMeta,
        val summary: String
    )

    suspend fun dubVideo(
        item: VideoLibraryItem,
        sourceCuesInput: List<CaptionCue>,
        settings: AppSettings,
        translateOnly: Boolean = false,
        onProgress: (DubbingProgress) -> Unit
    ): DubResult = withContext(Dispatchers.IO) {
        val targetLang = LanguageCatalog.byCode(settings.targetLanguage)
        val srcLang = LanguageCatalog.byCode(item.sourceCaptionLang)
        var reqCount = 0

        fun emit(stage: String, detail: String, fraction: Float) {
            onProgress(
                DubbingProgress(
                    isRunning = true,
                    stage = stage,
                    detail = detail,
                    fraction = fraction.coerceIn(0f, 1f),
                    videoId = item.videoId,
                    targetLang = targetLang.code,
                    requestsMade = reqCount
                )
            )
        }

        val tmpWorkDir = File(library.tempRoot, "dub_${LibraryRepository.sanitizeId(item.videoId)}_${System.currentTimeMillis()}")
            .apply { mkdirs() }

        try {
            var cues = sourceCuesInput.ifEmpty { library.loadSourceCaptions(item.videoId) }

            // 1. Optional NVIDIA Parakeet ASR when video has no captions
            if (cues.isEmpty()) {
                if (settings.canUseNvidiaAi && settings.nvidiaAsrEnabled) {
                    val mediaUri = resolveLocalMediaUri(item)
                        ?: throw IOException(
                            "No captions found. Wait for the single-request download to finish (so audio can be transcribed with NVIDIA Parakeet), or import an SRT/VTT file."
                        )
                    emit("Extracting Audio", "Decoding audio track locally for ASR…", 0.06f)
                    val asrWav = File(tmpWorkDir, "source_16k.wav")
                    val durMs = AudioExtractor.extractToMono16kWav(context, mediaUri, asrWav) { p ->
                        emit("Extracting Audio", "${(p * 100).toInt()}% decoded", 0.06f + p * 0.10f)
                    }
                    ensureActive()
                    emit("Transcribing (NVIDIA Parakeet)", "Sending 1 audio request to NVIDIA ASR…", 0.18f)
                    cues = nvidiaAi.transcribeWav(asrWav, durMs, settings)
                    reqCount += 1
                    asrWav.delete()
                    if (cues.isEmpty()) throw IOException("NVIDIA Parakeet returned an empty transcript.")
                    library.saveSourceCaptions(item.videoId, settings.nvidiaAsrLanguage.substringBefore("-"), cues)
                } else {
                    throw IOException(
                        "No captions available for this video. Import an SRT/VTT file, pick a YouTube video with captions, " +
                            "or enable NVIDIA AI + Parakeet ASR in Settings."
                    )
                }
            }

            // 2. Merge choppy fragments into smooth sentences for natural dubbing
            if (settings.mergeShortCaptions) {
                cues = SubtitleParser.mergeCuesForDubbing(cues)
            }

            // 3. Translate captions (unless same language or already translated offline)
            val needsTranslation = !srcLang.code.equals(targetLang.code, ignoreCase = true)
            val translatedCues: List<CaptionCue>
            var translationEngineLabel = "Original"

            if (!needsTranslation) {
                translatedCues = cues.map { it.copy(translatedText = it.originalText) }
            } else {
                val existingTranslated = library.loadTranslatedCaptions(item.videoId, targetLang.code)
                if (existingTranslated.size == cues.size && existingTranslated.all { !it.translatedText.isNullOrBlank() } && settings.offlineMode) {
                    translatedCues = existingTranslated
                    translationEngineLabel = "Cached Offline"
                } else if (settings.canUseNvidiaAi) {
                    emit(
                        "Translating (NVIDIA AI)",
                        "${srcLang.name} → ${targetLang.name} (${cues.size} cues, batched)…",
                        0.28f
                    )
                    val (tr, usedReqs) = nvidiaAi.translateCues(cues, srcLang, targetLang, settings) { done, total, r ->
                        emit("Translating (NVIDIA AI)", "$done / $total cues ($r req)", 0.28f + (done.toFloat() / total.coerceAtLeast(1)) * 0.20f)
                    }
                    reqCount += usedReqs
                    translatedCues = tr
                    translationEngineLabel = "NVIDIA NIM"
                } else if (settings.offlineMlKitTranslationEnabled && targetLang.supportsMlKitOffline && srcLang.supportsMlKitOffline) {
                    emit(
                        "Translating Offline (ML Kit)",
                        "${srcLang.name} → ${targetLang.name} (${cues.size} cues, 0 cloud calls)…",
                        0.28f
                    )
                    translatedCues = mlKit.translateCues(cues, srcLang.code, targetLang.code, settings) { done, total ->
                        emit("Translating Offline (ML Kit)", "$done / $total cues", 0.28f + (done.toFloat() / total.coerceAtLeast(1)) * 0.20f)
                    }
                    translationEngineLabel = "ML Kit Offline"
                } else if (settings.offlineMode || settings.preferOfflineDubbing || !settings.hasNvidiaKey) {
                    // Graceful offline fallback: keep source captions readable/speakable directly
                    if (translateOnly) {
                        throw IOException(
                            "Offline translation for ${srcLang.name} → ${targetLang.name} isn't available in ML Kit. " +
                                "Add a free NVIDIA API key in Settings for ${targetLang.name}, or choose a supported ML Kit language (e.g. Hindi, Tamil, Telugu, Spanish)."
                        )
                    }
                    translatedCues = cues.map { it.copy(translatedText = it.translatedText ?: it.originalText) }
                    translationEngineLabel = "Direct Captions (Offline)"
                } else {
                    translatedCues = cues.map { it.copy(translatedText = it.originalText) }
                }
            }

            ensureActive()
            library.saveTranslatedCaptions(item.videoId, targetLang.code, translatedCues)

            if (translateOnly || !settings.dubbingEnabled) {
                val track = DubTrackMeta(
                    languageCode = targetLang.code,
                    languageName = targetLang.name,
                    engine = "$translationEngineLabel · Captions",
                    hasWavFile = false,
                    cueCount = translatedCues.size
                )
                library.registerDubTrack(item.videoId, track)
                return@withContext DubResult(
                    translatedCues,
                    track,
                    "Translated ${translatedCues.size} cues to ${targetLang.name} ($translationEngineLabel, $reqCount AI req)"
                )
            }

            // 4. Voice Synthesis
            val useMagpie = settings.canUseNvidiaAi &&
                settings.nvidiaMagpieTtsEnabled &&
                targetLang.supportsMagpieTts

            val renderOfflineWav = !useMagpie &&
                (settings.offlineTtsMode == OfflineTtsMode.PRERENDER_WAV && settings.cacheRenderedDubWav)

            val spokenLangBcp47 = if (translationEngineLabel == "Direct Captions (Offline)") srcLang.bcp47 else targetLang.bcp47

            if (!useMagpie && !renderOfflineWav) {
                // Instant Live Offline TTS — no waiting to pre-render a WAV file!
                val track = DubTrackMeta(
                    languageCode = targetLang.code,
                    languageName = targetLang.name,
                    engine = "$translationEngineLabel · Live Offline TTS",
                    voiceName = settings.offlineTtsVoiceName.ifBlank { "System default ($spokenLangBcp47)" },
                    hasWavFile = false,
                    cueCount = translatedCues.size
                )
                library.registerDubTrack(item.videoId, track)
                return@withContext DubResult(
                    translatedCues,
                    track,
                    "Ready for instant offline live dubbing (${targetLang.name}, ${translatedCues.size} cues, $reqCount AI req)"
                )
            }

            val totalDurMs = maxOf(
                item.durationSeconds * 1000L,
                translatedCues.maxOfOrNull { it.endMs } ?: 0L
            ) + 1500L

            val clips = mutableListOf<TimedAudioClip>()
            val ttsGroups = if (useMagpie && settings.compactTtsBatching) {
                packCuesForCompactTts(translatedCues, maxChars = 1750)
            } else {
                translatedCues.map { listOf(it) }
            }

            var actualVoiceEngine = if (useMagpie) "NVIDIA Magpie TTS" else "Offline TTS (WAV)"
            var actualVoiceLabel = if (useMagpie) settings.nvidiaMagpieSpeaker else settings.offlineTtsVoiceName.ifBlank { "Device TTS" }
            var fallbackTriggered = false

            for ((gIdx, group) in ttsGroups.withIndex()) {
                ensureActive()
                val text = group.joinToString(" ") { it.spokenText() }.trim()
                if (text.isEmpty()) continue
                val startMs = group.first().startMs
                val endMs = group.last().endMs
                val clipFile = File(tmpWorkDir, "clip_$gIdx.wav")
                val frac = 0.50f + (gIdx.toFloat() / ttsGroups.size.coerceAtLeast(1)) * 0.40f

                if (useMagpie && !fallbackTriggered) {
                    emit(
                        "Synthesizing (NVIDIA Magpie)",
                        "Clip ${gIdx + 1}/${ttsGroups.size} · ${settings.nvidiaMagpieSpeaker} (${targetLang.magpieLanguage})",
                        frac
                    )
                    try {
                        nvidiaAi.synthesizeMagpieWav(text, targetLang, clipFile, settings)
                        reqCount += 1
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        // Graceful fallback to offline Android TTS on quota/404/network hiccup
                        fallbackTriggered = true
                        actualVoiceEngine = "Offline TTS (Magpie fallback)"
                        actualVoiceLabel = "Device TTS"
                        emit("Switching to Offline TTS", e.message?.take(80) ?: "Using device voice", frac)
                        offlineTts.synthesizeToFile(
                            text = text,
                            bcp47 = spokenLangBcp47,
                            voiceName = settings.offlineTtsVoiceName,
                            rate = settings.offlineTtsRate,
                            pitch = settings.offlineTtsPitch,
                            offlineOnly = settings.offlineMode,
                            outputFile = clipFile
                        )
                    }
                } else {
                    emit(
                        "Rendering Offline Voice",
                        "Clip ${gIdx + 1}/${ttsGroups.size} (Android TTS, 0 network calls)",
                        frac
                    )
                    offlineTts.synthesizeToFile(
                        text = text,
                        bcp47 = spokenLangBcp47,
                        voiceName = settings.offlineTtsVoiceName,
                        rate = settings.offlineTtsRate,
                        pitch = settings.offlineTtsPitch,
                        offlineOnly = settings.offlineMode,
                        outputFile = clipFile
                    )
                }
                clips.add(TimedAudioClip(startMs, (endMs - startMs).coerceAtLeast(500L), clipFile))
            }

            if (clips.isEmpty()) throw IOException("No spoken audio clips were generated.")

            emit("Mixing Offline Dub Track", "Time-aligning ${clips.size} clips into WAV…", 0.93f)
            val finalWav = library.dubWavFile(item.videoId, targetLang.code)
            val sampleRate = if (useMagpie && !fallbackTriggered) settings.nvidiaMagpieSampleRate else 22_050
            WavAudioMixer.mixTimeline(
                clips = clips,
                totalDurationMs = totalDurMs,
                outputFile = finalWav,
                targetSampleRate = sampleRate,
                timeFit = settings.timeFitDubAudio
            )

            val track = DubTrackMeta(
                languageCode = targetLang.code,
                languageName = targetLang.name,
                engine = "$translationEngineLabel · $actualVoiceEngine",
                voiceName = actualVoiceLabel,
                hasWavFile = true,
                wavFileName = finalWav.name,
                cueCount = translatedCues.size
            )
            library.registerDubTrack(item.videoId, track)
            emit("Done", "Saved offline dub track (${targetLang.name})", 1f)

            DubResult(
                translatedCues,
                track,
                "Dubbed to ${targetLang.name} via $actualVoiceEngine ($reqCount AI req) — ready offline!"
            )
        } finally {
            tmpWorkDir.deleteRecursively()
        }
    }

    private fun packCuesForCompactTts(cues: List<CaptionCue>, maxChars: Int): List<List<CaptionCue>> {
        val groups = mutableListOf<List<CaptionCue>>()
        var cur = mutableListOf<CaptionCue>()
        var len = 0
        for (c in cues) {
            val tLen = c.spokenText().length + 1
            if (cur.isNotEmpty() && len + tLen > maxChars) {
                groups.add(cur)
                cur = mutableListOf()
                len = 0
            }
            cur.add(c)
            len += tLen
        }
        if (cur.isNotEmpty()) groups.add(cur)
        return groups
    }

    private fun resolveLocalMediaUri(item: VideoLibraryItem): Uri? {
        val f = library.videoFile(item.videoId)
        if (f.exists() && f.length() > 0L) return Uri.fromFile(f)
        val tmp = library.tempVideoFile(item.videoId)
        if (tmp.exists() && tmp.length() > 0L) return Uri.fromFile(tmp)
        item.localContentUri?.takeIf { it.isNotBlank() }?.let { return Uri.parse(it) }
        return null
    }
}
