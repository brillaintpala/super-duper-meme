package com.voxtunnel.app.ai

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class DeviceTtsVoice(
    val name: String,
    val localeTag: String,
    val isOffline: Boolean,
    val quality: Int
)

/**
 * Safe wrapper around Android's built-in on-device [TextToSpeech] for both:
 * 1. Instant live synchronized dubbing (zero render wait, offline).
 * 2. Offline pre-rendering via [synthesizeToFile] into cached WAV tracks.
 */
class OfflineTtsEngine(private val context: Context) {
    private val initMutex = Mutex()
    private val synthMutex = Mutex()
    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var onSpeakingChanged: ((Boolean) -> Unit)? = null
    private val pendingSynth = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    fun setSpeakingListener(listener: (Boolean) -> Unit) {
        onSpeakingChanged = listener
    }

    suspend fun ensureReady(): TextToSpeech = initMutex.withLock {
        tts?.let { return it }
        val deferred = CompletableDeferred<TextToSpeech>()
        withContext(Dispatchers.Main) {
            var engineRef: TextToSpeech? = null
            engineRef = TextToSpeech(context.applicationContext) { status ->
                val instance = engineRef
                if (status == TextToSpeech.SUCCESS && instance != null) {
                    instance.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            if (utteranceId != null && !pendingSynth.containsKey(utteranceId)) {
                                onSpeakingChanged?.invoke(true)
                            }
                        }

                        override fun onDone(utteranceId: String?) {
                            if (utteranceId != null) {
                                val d = pendingSynth.remove(utteranceId)
                                if (d != null) d.complete(Unit) else onSpeakingChanged?.invoke(false)
                            }
                        }

                        @Deprecated("Deprecated in Android API")
                        override fun onError(utteranceId: String?) {
                            handleError(utteranceId, "TTS error")
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            handleError(utteranceId, "TTS error code $errorCode")
                        }

                        private fun handleError(utteranceId: String?, msg: String) {
                            if (utteranceId != null) {
                                val d = pendingSynth.remove(utteranceId)
                                if (d != null) d.completeExceptionally(IOException(msg))
                                else onSpeakingChanged?.invoke(false)
                            }
                        }
                    })
                    tts = instance
                    deferred.complete(instance)
                } else {
                    deferred.completeExceptionally(
                        IOException("Android Text-to-Speech failed to initialize. Install/enable a TTS engine in Android Settings.")
                    )
                }
            }
        }
        deferred.await()
    }

    suspend fun listVoicesForLanguage(langCode: String): List<DeviceTtsVoice> = withContext(Dispatchers.IO) {
        val engine = runCatching { ensureReady() }.getOrNull() ?: return@withContext emptyList()
        val norm = langCode.lowercase().substringBefore("-").substringBefore("_")
        runCatching {
            engine.voices.orEmpty()
                .filter { it.locale?.language.equals(norm, ignoreCase = true) }
                .sortedWith(
                    compareByDescending<Voice> { !it.isNetworkConnectionRequired }
                        .thenByDescending { it.quality }
                        .thenBy { it.name }
                )
                .map {
                    DeviceTtsVoice(
                        name = it.name,
                        localeTag = it.locale.toLanguageTag(),
                        isOffline = !it.isNetworkConnectionRequired,
                        quality = it.quality
                    )
                }
        }.getOrDefault(emptyList())
    }

    private fun applyLocaleAndVoice(engine: TextToSpeech, bcp47: String, voiceName: String, offlineOnly: Boolean) {
        val locale = Locale.forLanguageTag(bcp47)
        if (voiceName.isNotBlank()) {
            val match = runCatching { engine.voices?.firstOrNull { it.name == voiceName } }.getOrNull()
            if (match != null && (!offlineOnly || !match.isNetworkConnectionRequired)) {
                engine.voice = match
                return
            }
        }
        if (offlineOnly) {
            val offlineVoice = runCatching {
                engine.voices
                    ?.filter { it.locale?.language.equals(locale.language, true) && !it.isNetworkConnectionRequired }
                    ?.maxByOrNull { it.quality }
            }.getOrNull()
            if (offlineVoice != null) {
                engine.voice = offlineVoice
                return
            }
        }
        engine.language = locale
    }

    suspend fun speakLive(
        text: String,
        bcp47: String,
        voiceName: String,
        rate: Float,
        pitch: Float,
        volume: Float,
        offlineOnly: Boolean
    ) {
        if (text.isBlank()) return
        val engine = runCatching { ensureReady() }.getOrNull() ?: return
        withContext(Dispatchers.Main) {
            applyLocaleAndVoice(engine, bcp47, voiceName, offlineOnly)
            engine.setSpeechRate(rate.coerceIn(0.4f, 2.2f))
            engine.setPitch(pitch.coerceIn(0.5f, 1.8f))
            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0f, 1f))
            }
            engine.speak(text.trim(), TextToSpeech.QUEUE_FLUSH, params, "live_${UUID.randomUUID()}")
        }
    }

    suspend fun synthesizeToFile(
        text: String,
        bcp47: String,
        voiceName: String,
        rate: Float,
        pitch: Float,
        offlineOnly: Boolean,
        outputFile: File
    ): File = synthMutex.withLock {
        val engine = ensureReady()
        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()
        val id = "synth_${UUID.randomUUID()}"
        val deferred = CompletableDeferred<Unit>()
        pendingSynth[id] = deferred

        applyLocaleAndVoice(engine, bcp47, voiceName, offlineOnly)
        engine.setSpeechRate(rate.coerceIn(0.5f, 2.0f))
        engine.setPitch(pitch.coerceIn(0.5f, 1.8f))

        val res = engine.synthesizeToFile(text.trim().take(3500), Bundle(), outputFile, id)
        if (res != TextToSpeech.SUCCESS) {
            pendingSynth.remove(id)
            throw IOException("Android TTS synthesizeToFile rejected utterance (code $res)")
        }

        suspendCancellableCoroutine<Unit> { cont ->
            cont.invokeOnCancellation {
                pendingSynth.remove(id)
                runCatching { engine.stop() }
            }
            deferred.invokeOnCompletion { cause ->
                if (!cont.isActive) return@invokeOnCompletion
                if (cause != null) cont.resumeWithException(cause) else cont.resume(Unit)
            }
        }
        if (!outputFile.exists() || outputFile.length() <= 44L) {
            throw IOException("Android TTS produced empty audio for '$bcp47'. Ensure its voice pack is installed.")
        }
        outputFile
    }

    fun stop() {
        runCatching { tts?.stop() }
        onSpeakingChanged?.invoke(false)
    }

    fun release() {
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        pendingSynth.clear()
    }
}
