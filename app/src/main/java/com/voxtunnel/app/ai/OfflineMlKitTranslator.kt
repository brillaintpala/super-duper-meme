package com.voxtunnel.app.ai

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.voxtunnel.app.data.model.AppSettings
import com.voxtunnel.app.data.model.CaptionCue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * On-device offline neural translation backed by Google ML Kit (59 languages, ~30 MB/model).
 */
class OfflineMlKitTranslator {
    private val modelManager = RemoteModelManager.getInstance()

    fun resolveLanguage(code: String): String? {
        val tag = code.trim().lowercase().substringBefore("-").substringBefore("_")
        return TranslateLanguage.fromLanguageTag(tag)
    }

    suspend fun getDownloadedLanguageCodes(): Set<String> = withContext(Dispatchers.IO) {
        runCatching {
            val models = modelManager.getDownloadedModels(TranslateRemoteModel::class.java).await()
            models.map { it.language }.toSet()
        }.getOrDefault(emptySet())
    }

    suspend fun downloadModel(langCode: String, wifiOnly: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        val ml = resolveLanguage(langCode)
            ?: return@withContext Result.failure(IllegalArgumentException("ML Kit does not support '$langCode' offline."))
        runCatching {
            val model = TranslateRemoteModel.Builder(ml).build()
            val cond = DownloadConditions.Builder().apply { if (wifiOnly) requireWifi() }.build()
            modelManager.download(model, cond).await()
            Unit
        }
    }

    suspend fun deleteModel(langCode: String): Result<Unit> = withContext(Dispatchers.IO) {
        val ml = resolveLanguage(langCode)
            ?: return@withContext Result.failure(IllegalArgumentException("Unsupported language: $langCode"))
        runCatching {
            val model = TranslateRemoteModel.Builder(ml).build()
            modelManager.deleteDownloadedModel(model).await()
            Unit
        }
    }

    suspend fun translateCues(
        cues: List<CaptionCue>,
        sourceCode: String,
        targetCode: String,
        settings: AppSettings,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): List<CaptionCue> = withContext(Dispatchers.IO) {
        val src = resolveLanguage(sourceCode)
            ?: throw IOException("Offline ML Kit does not support source language '$sourceCode'.")
        val tgt = resolveLanguage(targetCode)
            ?: throw IOException("Offline ML Kit does not support target language '$targetCode'. Use NVIDIA AI or direct caption TTS.")
        if (src == tgt) return@withContext cues.map { it.copy(translatedText = it.originalText) }

        val downloaded = getDownloadedLanguageCodes()
        if (settings.offlineMode && (src !in downloaded || tgt !in downloaded)) {
            throw IOException(
                "Offline mode is ON and the ML Kit translation model (${sourceCode}→${targetCode}) is not downloaded yet. " +
                    "Download it once in Settings → Offline Translation Models."
            )
        }

        val options = TranslatorOptions.Builder()
            .setSourceLanguage(src)
            .setTargetLanguage(tgt)
            .build()
        val client = Translation.getClient(options)
        try {
            val cond = DownloadConditions.Builder().apply {
                if (settings.mlKitWifiOnly) requireWifi()
            }.build()
            client.downloadModelIfNeeded(cond).await()

            val out = ArrayList<CaptionCue>(cues.size)
            cues.forEachIndexed { idx, cue ->
                val tr = runCatching { client.translate(cue.originalText).await() }
                    .getOrDefault(cue.originalText)
                out.add(cue.copy(translatedText = tr))
                if (idx % 5 == 0 || idx == cues.lastIndex) {
                    onProgress(idx + 1, cues.size)
                }
            }
            out
        } finally {
            client.close()
        }
    }
}
