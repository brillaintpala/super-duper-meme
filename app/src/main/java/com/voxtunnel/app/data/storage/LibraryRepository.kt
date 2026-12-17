package com.voxtunnel.app.data.storage

import android.content.Context
import com.voxtunnel.app.data.model.CaptionCue
import com.voxtunnel.app.data.model.DownloadStatus
import com.voxtunnel.app.data.model.DubTrackMeta
import com.voxtunnel.app.data.model.VideoLibraryItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class LibraryRepository(context: Context) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    val videosRoot: File = File(context.filesDir, "videos").apply { mkdirs() }
    val tempRoot: File = File(context.cacheDir, "stream_temp").apply { mkdirs() }
    val exportsRoot: File = File(context.cacheDir, "exports").apply { mkdirs() }
    private val indexFile: File = File(context.filesDir, "library_index.json")
    private val mutex = Mutex()

    private val _items = MutableStateFlow<List<VideoLibraryItem>>(emptyList())
    val items: StateFlow<List<VideoLibraryItem>> = _items.asStateFlow()

    init {
        _items.value = loadIndexSync().map { item ->
            // Reconcile any stale in-progress state after process death
            if (item.downloadStatus == DownloadStatus.DOWNLOADING || item.downloadStatus == DownloadStatus.CONNECTING) {
                val f = videoFile(item.videoId)
                if (f.exists() && f.length() > 0L) {
                    item.copy(
                        downloadStatus = DownloadStatus.COMPLETED,
                        videoFileName = f.name,
                        downloadedBytes = f.length(),
                        totalBytes = f.length()
                    )
                } else {
                    item.copy(downloadStatus = DownloadStatus.CANCELLED)
                }
            } else {
                item
            }
        }
    }

    fun videoDir(videoId: String): File = File(videosRoot, sanitizeId(videoId)).apply { mkdirs() }
    fun videoFile(videoId: String): File = File(videoDir(videoId), "video.mp4")
    fun partFile(videoId: String): File = File(videoDir(videoId), "video.mp4.part")
    fun thumbnailFile(videoId: String): File = File(videoDir(videoId), "thumb.jpg")
    fun sourceCaptionsFile(videoId: String): File = File(videoDir(videoId), "captions_src.json")
    fun translatedCaptionsFile(videoId: String, lang: String): File =
        File(videoDir(videoId), "captions_${sanitizeId(lang)}.json")
    fun dubWavFile(videoId: String, lang: String): File =
        File(videoDir(videoId), "dub_${sanitizeId(lang)}.wav")
    fun tempVideoFile(videoId: String): File = File(tempRoot, "${sanitizeId(videoId)}.mp4")

    fun getItem(videoId: String): VideoLibraryItem? =
        _items.value.firstOrNull { it.videoId == videoId }

    suspend fun upsert(item: VideoLibraryItem) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = _items.value.toMutableList()
            val idx = current.indexOfFirst { it.videoId == item.videoId }
            val updated = item.copy(updatedAtMs = System.currentTimeMillis())
            if (idx >= 0) current[idx] = updated else current.add(0, updated)
            val sorted = current.sortedByDescending { it.updatedAtMs }
            _items.value = sorted
            saveIndexSync(sorted)
        }
    }

    suspend fun updateItem(videoId: String, transform: (VideoLibraryItem) -> VideoLibraryItem) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val current = _items.value.toMutableList()
                val idx = current.indexOfFirst { it.videoId == videoId }
                if (idx >= 0) {
                    current[idx] = transform(current[idx]).copy(updatedAtMs = System.currentTimeMillis())
                    val sorted = current.sortedByDescending { it.updatedAtMs }
                    _items.value = sorted
                    saveIndexSync(sorted)
                }
            }
        }

    suspend fun saveSourceCaptions(videoId: String, lang: String, cues: List<CaptionCue>) =
        withContext(Dispatchers.IO) {
            writeAtomic(sourceCaptionsFile(videoId), json.encodeToString(cues))
            updateItem(videoId) {
                it.copy(hasSourceCaptions = cues.isNotEmpty(), sourceCaptionLang = lang)
            }
        }

    suspend fun loadSourceCaptions(videoId: String): List<CaptionCue> = withContext(Dispatchers.IO) {
        val f = sourceCaptionsFile(videoId)
        if (!f.exists()) return@withContext emptyList()
        runCatching { json.decodeFromString<List<CaptionCue>>(f.readText()) }.getOrDefault(emptyList())
    }

    suspend fun saveTranslatedCaptions(videoId: String, lang: String, cues: List<CaptionCue>) =
        withContext(Dispatchers.IO) {
            writeAtomic(translatedCaptionsFile(videoId, lang), json.encodeToString(cues))
        }

    suspend fun loadTranslatedCaptions(videoId: String, lang: String): List<CaptionCue> =
        withContext(Dispatchers.IO) {
            val f = translatedCaptionsFile(videoId, lang)
            if (!f.exists()) return@withContext emptyList()
            runCatching { json.decodeFromString<List<CaptionCue>>(f.readText()) }.getOrDefault(emptyList())
        }

    suspend fun registerDubTrack(videoId: String, track: DubTrackMeta) {
        updateItem(videoId) { item ->
            val filtered = item.dubTracks.filterNot { it.languageCode.equals(track.languageCode, true) }
            item.copy(
                dubTracks = listOf(track) + filtered,
                activeDubLang = track.languageCode
            )
        }
    }

    suspend fun deleteDubTrack(videoId: String, lang: String) = withContext(Dispatchers.IO) {
        dubWavFile(videoId, lang).delete()
        translatedCaptionsFile(videoId, lang).delete()
        updateItem(videoId) { item ->
            val remaining = item.dubTracks.filterNot { it.languageCode.equals(lang, true) }
            item.copy(
                dubTracks = remaining,
                activeDubLang = if (item.activeDubLang == lang) remaining.firstOrNull()?.languageCode else item.activeDubLang
            )
        }
    }

    suspend fun deleteVideo(videoId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            videoDir(videoId).deleteRecursively()
            tempVideoFile(videoId).delete()
            File(tempRoot, "${sanitizeId(videoId)}.mp4.part").delete()
            val updated = _items.value.filterNot { it.videoId == videoId }
            _items.value = updated
            saveIndexSync(updated)
        }
    }

    suspend fun deleteAllVideos() = withContext(Dispatchers.IO) {
        mutex.withLock {
            videosRoot.listFiles()?.forEach { it.deleteRecursively() }
            tempRoot.listFiles()?.forEach { it.deleteRecursively() }
            _items.value = emptyList()
            saveIndexSync(emptyList())
        }
    }

    suspend fun clearTempCache(): Long = withContext(Dispatchers.IO) {
        val before = dirSize(tempRoot) + dirSize(exportsRoot)
        tempRoot.listFiles()?.forEach { it.deleteRecursively() }
        exportsRoot.listFiles()?.forEach { it.deleteRecursively() }
        before
    }

    fun totalLibraryBytes(): Long = dirSize(videosRoot)

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun loadIndexSync(): List<VideoLibraryItem> {
        if (!indexFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<VideoLibraryItem>>(indexFile.readText())
        }.getOrDefault(emptyList())
    }

    private fun saveIndexSync(items: List<VideoLibraryItem>) {
        writeAtomic(indexFile, json.encodeToString(items))
    }

    private fun writeAtomic(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(target)) {
            target.writeText(content)
            tmp.delete()
        }
    }

    companion object {
        fun sanitizeId(raw: String): String =
            raw.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80).ifBlank { "item" }
    }
}
