package com.voxtunnel.app.ui

import android.app.Application
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.datastore.preferences.core.MutablePreferences
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.voxtunnel.app.VoxTunnelApp
import com.voxtunnel.app.ai.DeviceTtsVoice
import com.voxtunnel.app.ai.NvidiaAiClient
import com.voxtunnel.app.data.model.AppSettings
import com.voxtunnel.app.data.model.CaptionCue
import com.voxtunnel.app.data.model.CaptionTrackInfo
import com.voxtunnel.app.data.model.DownloadStatus
import com.voxtunnel.app.data.model.DubbingProgress
import com.voxtunnel.app.data.model.ExtractedVideo
import com.voxtunnel.app.data.model.LanguageCatalog
import com.voxtunnel.app.data.model.StreamCandidate
import com.voxtunnel.app.data.model.TunnelProgress
import com.voxtunnel.app.data.model.VideoLibraryItem
import com.voxtunnel.app.data.model.formatBytes
import com.voxtunnel.app.data.storage.SettingsRepository.K
import com.voxtunnel.app.extractor.ParsedInput
import com.voxtunnel.app.extractor.SubtitleParser
import com.voxtunnel.app.extractor.YouTubeUrlParser
import com.voxtunnel.app.player.PlayerController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

enum class NavTab { WATCH, LIBRARY, SETTINGS }
enum class LibraryFilter(val label: String) {
    ALL("All"),
    DOWNLOADED("Offline"),
    DUBBED("Dubbed"),
    LOCAL("Local")
}

data class WatchUiState(
    val urlInput: String = "",
    val isLoading: Boolean = false,
    val loadError: String? = null,
    val activeVideo: VideoLibraryItem? = null,
    val extracted: ExtractedVideo? = null,
    val selectedStream: StreamCandidate? = null,
    val availableCaptionTracks: List<CaptionTrackInfo> = emptyList(),
    val selectedCaptionTrack: CaptionTrackInfo? = null,
    val captions: List<CaptionCue> = emptyList(),
    val isFetchingCaptions: Boolean = false,
    val isFullscreen: Boolean = false,
    val playbackRequestBadge: String = ""
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as VoxTunnelApp
    private val settingsRepo = app.settingsRepository
    private val libraryRepo = app.libraryRepository
    private val tunnelManager = app.tunnelManager
    private val extractor = app.extractorService
    private val nvidiaAi = app.nvidiaAiClient
    private val mlKit = app.mlKitTranslator
    private val orchestrator = app.dubbingOrchestrator

    val requestStats = app.requestTracker.stats
    val tunnelProgressMap: StateFlow<Map<String, TunnelProgress>> = tunnelManager.progressMap

    val settings: StateFlow<AppSettings> = settingsRepo.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    val libraryItems: StateFlow<List<VideoLibraryItem>> = libraryRepo.items

    val playerController = PlayerController(
        context = app,
        tunnelManager = tunnelManager,
        offlineTts = app.offlineTtsEngine,
        onPositionPersist = { videoId, posMs ->
            viewModelScope.launch {
                libraryRepo.updateItem(videoId) { it.copy(lastPositionMs = posMs) }
            }
        }
    )

    private val _selectedTab = MutableStateFlow(NavTab.WATCH)
    val selectedTab: StateFlow<NavTab> = _selectedTab.asStateFlow()

    private val _watch = MutableStateFlow(WatchUiState())
    val watch: StateFlow<WatchUiState> = _watch.asStateFlow()

    private val _dubProgress = MutableStateFlow(DubbingProgress())
    val dubProgress: StateFlow<DubbingProgress> = _dubProgress.asStateFlow()

    private val _apiTestResult = MutableStateFlow<NvidiaAiClient.TestResult?>(null)
    val apiTestResult: StateFlow<NvidiaAiClient.TestResult?> = _apiTestResult.asStateFlow()

    private val _isTestingApi = MutableStateFlow(false)
    val isTestingApi: StateFlow<Boolean> = _isTestingApi.asStateFlow()

    private val _downloadedMlModels = MutableStateFlow<Set<String>>(emptySet())
    val downloadedMlModels: StateFlow<Set<String>> = _downloadedMlModels.asStateFlow()

    private val _busyMlModel = MutableStateFlow<String?>(null)
    val busyMlModel: StateFlow<String?> = _busyMlModel.asStateFlow()

    private val _deviceVoices = MutableStateFlow<List<DeviceTtsVoice>>(emptyList())
    val deviceVoices: StateFlow<List<DeviceTtsVoice>> = _deviceVoices.asStateFlow()

    private val _magpieSpeakers = MutableStateFlow(LanguageCatalog.magpieSpeakers)
    val magpieSpeakers: StateFlow<List<String>> = _magpieSpeakers.asStateFlow()

    private val _showRequestInspector = MutableStateFlow(false)
    val showRequestInspector: StateFlow<Boolean> = _showRequestInspector.asStateFlow()

    private val _showLanguagePicker = MutableStateFlow(false)
    val showLanguagePicker: StateFlow<Boolean> = _showLanguagePicker.asStateFlow()

    private val _libraryFilter = MutableStateFlow(LibraryFilter.ALL)
    val libraryFilter: StateFlow<LibraryFilter> = _libraryFilter.asStateFlow()

    private val _librarySearch = MutableStateFlow("")
    val librarySearch: StateFlow<String> = _librarySearch.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var loadJob: Job? = null
    private var dubJob: Job? = null

    init {
        viewModelScope.launch {
            settings.collect { s ->
                playerController.applySettings(s)
                refreshDeviceVoices(s.targetLanguage)
            }
        }
        viewModelScope.launch {
            libraryItems.collect { list ->
                val curId = _watch.value.activeVideo?.videoId ?: return@collect
                val updated = list.firstOrNull { it.videoId == curId }
                if (updated != null && updated != _watch.value.activeVideo) {
                    _watch.value = _watch.value.copy(activeVideo = updated)
                }
            }
        }
        refreshMlKitModels()
    }

    fun selectTab(tab: NavTab) {
        _selectedTab.value = tab
    }

    fun setUrlInput(text: String) {
        _watch.value = _watch.value.copy(urlInput = text, loadError = null)
    }

    fun setFullscreen(fs: Boolean) {
        _watch.value = _watch.value.copy(isFullscreen = fs)
    }

    fun setShowRequestInspector(show: Boolean) {
        _showRequestInspector.value = show
    }

    fun setShowLanguagePicker(show: Boolean) {
        _showLanguagePicker.value = show
    }

    fun setLibraryFilter(filter: LibraryFilter) {
        _libraryFilter.value = filter
    }

    fun setLibrarySearch(query: String) {
        _librarySearch.value = query
    }

    fun resetRequestStats() {
        app.requestTracker.resetSession()
        toast("Request counter cleared")
    }

    fun updateSettings(block: (MutablePreferences) -> Unit) {
        viewModelScope.launch { settingsRepo.update(block) }
    }

    fun setNvidiaApiKey(key: String) {
        settingsRepo.setNvidiaApiKey(key)
        _apiTestResult.value = null
    }

    fun setProxyCredentials(user: String, pass: String) {
        settingsRepo.setProxyCredentials(user, pass)
    }

    fun setYouTubeCookie(cookie: String) {
        settingsRepo.setYouTubeCookie(cookie)
    }

    fun selectTargetLanguage(code: String) {
        updateSettings { it[K.TARGET_LANG] = code }
        _showLanguagePicker.value = false
        // If current video already has translated captions/dub WAV for this language, activate immediately!
        val cur = _watch.value.activeVideo ?: return
        viewModelScope.launch {
            val cachedTr = libraryRepo.loadTranslatedCaptions(cur.videoId, code)
            val wav = libraryRepo.dubWavFile(cur.videoId, code).takeIf { it.exists() && it.length() > 44L }
            if (cachedTr.isNotEmpty() || wav != null) {
                val cues = cachedTr.ifEmpty { _watch.value.captions }
                _watch.value = _watch.value.copy(captions = cues)
                playerController.setCaptionsAndDub(cues, wav, code)
                libraryRepo.updateItem(cur.videoId) { it.copy(activeDubLang = code) }
                toast("Loaded cached ${LanguageCatalog.byCode(code).name} track (offline)")
            }
        }
    }

    fun handleIncomingTextOrUrl(raw: String) {
        val parsed = YouTubeUrlParser.parse(raw)
        if (parsed != ParsedInput.Invalid) {
            _selectedTab.value = NavTab.WATCH
            _watch.value = _watch.value.copy(urlInput = raw.trim())
            loadVideoFromInput(raw.trim())
        }
    }

    fun loadVideoFromInput(rawOverride: String? = null) {
        val raw = (rawOverride ?: _watch.value.urlInput).trim()
        val parsed = YouTubeUrlParser.parse(raw)
        if (parsed == ParsedInput.Invalid) {
            _watch.value = _watch.value.copy(loadError = "Paste a valid YouTube link, Shorts link, 11-char ID, or direct MP4 URL.")
            return
        }

        val parsedId = when (parsed) {
            is ParsedInput.YouTube -> parsed.videoId
            is ParsedInput.DirectVideo -> parsed.id
            ParsedInput.Invalid -> return
        }

        // Check if already downloaded locally -> play offline instantly with 0 requests!
        val existing = libraryRepo.getItem(parsedId)
        if (existing != null && existing.isPlayableOffline) {
            openLibraryVideo(existing)
            toast("Already downloaded — playing offline (0 req)")
            return
        }

        val s = settings.value
        if (s.offlineMode) {
            _watch.value = _watch.value.copy(
                loadError = "Offline Mode is ON and this video isn't downloaded yet. Pick a saved video from Library or turn Offline Mode off."
            )
            return
        }

        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _watch.value = _watch.value.copy(
                isLoading = true,
                loadError = null,
                availableCaptionTracks = emptyList(),
                selectedCaptionTrack = null
            )
            app.requestTracker.resetSession()

            try {
                val extracted = extractor.extract(parsed, s)
                val chosenStream = extracted.streams.first()

                val baseItem = VideoLibraryItem(
                    videoId = extracted.videoId,
                    title = extracted.title,
                    author = extracted.author,
                    sourceUrl = extracted.sourceUrl,
                    durationSeconds = extracted.durationSeconds,
                    qualityLabel = chosenStream.label,
                    downloadStatus = if (s.autoLoadDownloadMode) DownloadStatus.CONNECTING else DownloadStatus.NONE,
                    totalBytes = chosenStream.contentLength,
                    hasSourceCaptions = existing?.hasSourceCaptions ?: false,
                    sourceCaptionLang = existing?.sourceCaptionLang ?: "en",
                    dubTracks = existing?.dubTracks ?: emptyList(),
                    activeDubLang = existing?.activeDubLang,
                    lastPositionMs = existing?.lastPositionMs ?: 0L
                )
                libraryRepo.upsert(baseItem)

                // Optional thumbnail (1 extra GET if enabled)
                if (s.downloadThumbnails && !extracted.thumbnailUrl.isNullOrBlank()) {
                    launch {
                        val dest = libraryRepo.thumbnailFile(extracted.videoId)
                        if (extractor.downloadThumbnail(extracted.thumbnailUrl, dest, s)) {
                            libraryRepo.updateItem(extracted.videoId) { it.copy(thumbnailFileName = dest.name) }
                        }
                    }
                }

                val filteredTracks = if (s.allowAutoGeneratedCaptions) {
                    extracted.captionTracks
                } else {
                    extracted.captionTracks.filterNot { it.isAutoGenerated }
                }

                _watch.value = _watch.value.copy(
                    isLoading = false,
                    activeVideo = baseItem,
                    extracted = extracted,
                    selectedStream = chosenStream,
                    availableCaptionTracks = filteredTracks,
                    captions = emptyList()
                )

                // Start playback + auto-load download using the SINGLE shared request tunnel!
                startStreamPlayback(baseItem, chosenStream, forceDownload = s.autoLoadDownloadMode)

                // Pick best default caption track (prefer human English or matching source)
                val defaultTrack = pickDefaultCaptionTrack(filteredTracks)
                if (defaultTrack != null && (s.captionsEnabled || s.autoTranslateOnLoad || s.autoDubOnLoad)) {
                    loadCaptionTrack(baseItem, defaultTrack, triggerAutoPipeline = true)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _watch.value = _watch.value.copy(
                    isLoading = false,
                    loadError = t.message ?: "Failed to load video."
                )
            }
        }
    }

    private fun pickDefaultCaptionTrack(tracks: List<CaptionTrackInfo>): CaptionTrackInfo? {
        if (tracks.isEmpty()) return null
        return tracks.firstOrNull { !it.isAutoGenerated && it.languageCode.startsWith("en", true) }
            ?: tracks.firstOrNull { !it.isAutoGenerated }
            ?: tracks.firstOrNull { it.languageCode.startsWith("en", true) }
            ?: tracks.first()
    }

    fun selectStream(stream: StreamCandidate) {
        val item = _watch.value.activeVideo ?: return
        if (item.isPlayableOffline) {
            toast("Playing saved offline copy (${item.qualityLabel})")
            return
        }
        tunnelManager.cancelSession(item.videoId)
        _watch.value = _watch.value.copy(selectedStream = stream)
        startStreamPlayback(item, stream, forceDownload = settings.value.autoLoadDownloadMode)
    }

    fun startOrSaveDownload() {
        val item = _watch.value.activeVideo ?: return
        if (item.isPlayableOffline) {
            toast("Already saved offline!")
            return
        }
        val stream = _watch.value.selectedStream
        if (stream == null) {
            toast("Reload the video while online to download.")
            return
        }
        val s = settings.value
        val existing = tunnelManager.getSession(item.videoId)
        if (existing != null && !existing.isTerminal() && existing.keepOnDisk) {
            toast("Already downloading via the active single-request tunnel!")
            return
        }
        tunnelManager.getOrStartSession(
            videoId = item.videoId,
            title = item.title,
            stream = stream,
            settings = s,
            forceKeepOnDisk = true
        )
        toast("Downloading via single-request tunnel (1 req)")
    }

    fun cancelDownload(videoId: String) {
        tunnelManager.cancelSession(videoId)
        toast("Download cancelled")
    }

    private fun startStreamPlayback(item: VideoLibraryItem, stream: StreamCandidate, forceDownload: Boolean) {
        val s = settings.value
        val useTunnel = s.localStreamTunnelEnabled || s.strictSingleRequest || forceDownload
        if (useTunnel) {
            tunnelManager.getOrStartSession(
                videoId = item.videoId,
                title = item.title,
                stream = stream,
                settings = s,
                forceKeepOnDisk = forceDownload
            )
            playerController.loadTunnelVideo(item.videoId, item.lastPositionMs, s.autoPlayOnLoad)
        } else {
            val relayed = app.okHttpProvider.applyStreamRelay(stream.url, s)
            playerController.loadDirectUrl(
                videoId = item.videoId,
                url = relayed,
                startPositionMs = item.lastPositionMs,
                autoPlay = s.autoPlayOnLoad,
                userAgent = stream.userAgent,
                headers = stream.headers
            )
        }
    }

    fun loadCaptionTrack(
        item: VideoLibraryItem,
        track: CaptionTrackInfo,
        triggerAutoPipeline: Boolean = false
    ) {
        viewModelScope.launch {
            _watch.value = _watch.value.copy(isFetchingCaptions = true, selectedCaptionTrack = track)
            try {
                val cues = extractor.fetchCaptions(track, settings.value)
                libraryRepo.saveSourceCaptions(item.videoId, track.languageCode.substringBefore("-"), cues)
                _watch.value = _watch.value.copy(captions = cues, isFetchingCaptions = false)
                playerController.setCaptionsAndDub(cues, null, track.languageCode.substringBefore("-"))

                val s = settings.value
                if (triggerAutoPipeline && cues.isNotEmpty()) {
                    when {
                        s.autoDubOnLoad -> startDubbing(translateOnly = false)
                        s.autoTranslateOnLoad -> startDubbing(translateOnly = true)
                    }
                }
            } catch (t: Throwable) {
                _watch.value = _watch.value.copy(isFetchingCaptions = false)
                toast("Captions unavailable: ${t.message?.take(80)}")
            }
        }
    }

    fun openLibraryVideo(item: VideoLibraryItem) {
        _selectedTab.value = NavTab.WATCH
        loadJob?.cancel()
        viewModelScope.launch {
            val activeLang = item.activeDubLang ?: settings.value.targetLanguage
            val translated = libraryRepo.loadTranslatedCaptions(item.videoId, activeLang)
            val source = libraryRepo.loadSourceCaptions(item.videoId)
            val cues = translated.ifEmpty { source }
            val spokenLang = if (translated.isNotEmpty()) activeLang else item.sourceCaptionLang
            val wav = libraryRepo.dubWavFile(item.videoId, activeLang).takeIf { it.exists() && it.length() > 44L }

            _watch.value = WatchUiState(
                urlInput = item.sourceUrl,
                activeVideo = item,
                captions = cues
            )

            val localFile = libraryRepo.videoFile(item.videoId)
            val activeSession = tunnelManager.getSession(item.videoId)
            when {
                localFile.exists() && localFile.length() > 0L ->
                    playerController.loadLocalFile(item.videoId, localFile, item.lastPositionMs, settings.value.autoPlayOnLoad)
                !item.localContentUri.isNullOrBlank() ->
                    playerController.loadContentUri(item.videoId, Uri.parse(item.localContentUri), item.lastPositionMs, settings.value.autoPlayOnLoad)
                activeSession != null && !activeSession.isTerminal() ->
                    playerController.loadTunnelVideo(item.videoId, item.lastPositionMs, settings.value.autoPlayOnLoad)
                item.sourceUrl.isNotBlank() && !settings.value.offlineMode -> {
                    loadVideoFromInput(item.sourceUrl)
                    return@launch
                }
                else -> {
                    _watch.value = _watch.value.copy(loadError = "Video file not found locally. Re-download while online.")
                    return@launch
                }
            }
            playerController.setCaptionsAndDub(cues, wav, spokenLang)
        }
    }

    fun activateDubTrack(langCode: String?) {
        val item = _watch.value.activeVideo ?: return
        viewModelScope.launch {
            if (langCode == null) {
                val src = libraryRepo.loadSourceCaptions(item.videoId)
                _watch.value = _watch.value.copy(captions = src)
                playerController.setCaptionsAndDub(src, null, item.sourceCaptionLang)
                libraryRepo.updateItem(item.videoId) { it.copy(activeDubLang = null) }
                toast("Switched to original captions")
                return@launch
            }
            val tr = libraryRepo.loadTranslatedCaptions(item.videoId, langCode)
            val src = libraryRepo.loadSourceCaptions(item.videoId)
            val cues = tr.ifEmpty { src }
            val wav = libraryRepo.dubWavFile(item.videoId, langCode).takeIf { it.exists() && it.length() > 44L }
            _watch.value = _watch.value.copy(captions = cues)
            playerController.setCaptionsAndDub(cues, wav, langCode)
            libraryRepo.updateItem(item.videoId) { it.copy(activeDubLang = langCode) }
            updateSettings { it[K.TARGET_LANG] = langCode }
        }
    }

    fun startDubbing(translateOnly: Boolean = false) {
        val item = _watch.value.activeVideo ?: run {
            toast("Load or open a video first")
            return
        }
        val s = settings.value
        dubJob?.cancel()
        dubJob = viewModelScope.launch {
            _dubProgress.value = DubbingProgress(
                isRunning = true,
                stage = "Preparing…",
                videoId = item.videoId,
                targetLang = s.targetLanguage
            )
            try {
                // Ensure source captions are loaded from disk or freshly fetched if we have a track
                var src = libraryRepo.loadSourceCaptions(item.videoId)
                if (src.isEmpty() && _watch.value.captions.isNotEmpty()) {
                    src = _watch.value.captions
                }
                val result = orchestrator.dubVideo(
                    item = item,
                    sourceCuesInput = src,
                    settings = s,
                    translateOnly = translateOnly
                ) { prog ->
                    _dubProgress.value = prog
                }
                _watch.value = _watch.value.copy(captions = result.cues)
                val wav = if (result.track.hasWavFile) {
                    libraryRepo.dubWavFile(item.videoId, result.track.languageCode)
                } else null
                playerController.setCaptionsAndDub(result.cues, wav, result.track.languageCode)
                if (!translateOnly && !s.dubbingEnabled) {
                    updateSettings { it[K.DUBBING_ENABLED] = true }
                }
                _dubProgress.value = DubbingProgress(isRunning = false)
                toast(result.summary)
            } catch (ce: CancellationException) {
                _dubProgress.value = DubbingProgress(isRunning = false)
                toast("Dubbing cancelled")
            } catch (t: Throwable) {
                val msg = t.message ?: "Dubbing failed"
                _dubProgress.value = DubbingProgress(isRunning = false, error = msg)
                toast(msg)
            }
        }
    }

    fun cancelDubbing() {
        dubJob?.cancel()
    }

    fun importLocalVideo(uri: Uri) {
        viewModelScope.launch {
            try {
                runCatching {
                    app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val (displayName, sizeBytes) = queryUriMeta(uri)
                val title = displayName.substringBeforeLast('.').ifBlank { "Local Video" }
                val durSec = withContext(Dispatchers.IO) {
                    runCatching {
                        val mmr = MediaMetadataRetriever()
                        mmr.setDataSource(app, uri)
                        val ms = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                        mmr.release()
                        ms / 1000L
                    }.getOrDefault(0L)
                }
                val id = "local_" + UUID.randomUUID().toString().take(10)
                val item = VideoLibraryItem(
                    videoId = id,
                    title = title,
                    author = "Local Device",
                    durationSeconds = durSec,
                    localContentUri = uri.toString(),
                    qualityLabel = "Local",
                    downloadStatus = DownloadStatus.LOCAL_IMPORT,
                    downloadedBytes = sizeBytes,
                    totalBytes = sizeBytes,
                    isLocalImport = true
                )
                libraryRepo.upsert(item)
                openLibraryVideo(item)
                toast("Imported \"$title\" — import SRT/VTT or run NVIDIA ASR to dub!")
            } catch (t: Throwable) {
                toast("Import failed: ${t.message}")
            }
        }
    }

    fun importSubtitleFile(uri: Uri) {
        val item = _watch.value.activeVideo ?: run {
            toast("Open a video first before importing subtitles")
            return
        }
        viewModelScope.launch {
            try {
                val raw = withContext(Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                } ?: throw IllegalStateException("Could not read subtitle file")
                val cues = SubtitleParser.parse(raw)
                if (cues.isEmpty()) throw IllegalStateException("No valid SRT/VTT/XML/JSON3 cues found in file")
                libraryRepo.saveSourceCaptions(item.videoId, item.sourceCaptionLang.ifBlank { "en" }, cues)
                _watch.value = _watch.value.copy(captions = cues)
                playerController.setCaptionsAndDub(cues, null, item.sourceCaptionLang.ifBlank { "en" })
                updateSettings { it[K.CAPTIONS_ENABLED] = true }
                toast("Imported ${cues.size} caption cues (offline ready!)")
            } catch (t: Throwable) {
                toast("Subtitle import failed: ${t.message}")
            }
        }
    }

    fun updateCueText(index: Int, newTranslated: String) {
        val item = _watch.value.activeVideo ?: return
        val updated = _watch.value.captions.map {
            if (it.index == index) it.copy(translatedText = newTranslated.trim()) else it
        }
        _watch.value = _watch.value.copy(captions = updated)
        viewModelScope.launch {
            val lang = item.activeDubLang ?: settings.value.targetLanguage
            libraryRepo.saveTranslatedCaptions(item.videoId, lang, updated)
            val wav = libraryRepo.dubWavFile(item.videoId, lang).takeIf { it.exists() }
            playerController.setCaptionsAndDub(updated, wav, lang)
        }
    }

    fun createExportSrtIntent(): Intent? {
        val item = _watch.value.activeVideo ?: return null
        val cues = _watch.value.captions
        if (cues.isEmpty()) {
            toast("No captions to export")
            return null
        }
        val srt = SubtitleParser.toSrt(cues, preferTranslated = true)
        val out = File(libraryRepo.exportsRoot, "${item.title.take(40).replace(Regex("[^A-Za-z0-9._-]"), "_")}.srt")
        out.writeText(srt)
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", out)
        return Intent(Intent.ACTION_SEND).apply {
            type = "application/x-subrip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "${item.title} captions")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun deleteVideo(item: VideoLibraryItem) {
        viewModelScope.launch {
            tunnelManager.cancelSession(item.videoId)
            if (_watch.value.activeVideo?.videoId == item.videoId) {
                playerController.stopAll()
                _watch.value = _watch.value.copy(activeVideo = null, extracted = null, captions = emptyList())
            }
            libraryRepo.deleteVideo(item.videoId)
            toast("Deleted \"${item.title}\"")
        }
    }

    fun deleteDubTrack(videoId: String, lang: String) {
        viewModelScope.launch {
            libraryRepo.deleteDubTrack(videoId, lang)
            if (_watch.value.activeVideo?.videoId == videoId) {
                activateDubTrack(null)
            }
            toast("Removed $lang dub track")
        }
    }

    fun deleteAllDownloads() {
        viewModelScope.launch {
            tunnelManager.activeSessions().forEach { tunnelManager.cancelSession(it.videoId) }
            playerController.stopAll()
            _watch.value = WatchUiState()
            libraryRepo.deleteAllVideos()
            toast("Cleared all library items")
        }
    }

    fun clearTempCache() {
        viewModelScope.launch {
            val freed = libraryRepo.clearTempCache()
            toast("Cleared ${formatBytes(freed)} temp cache")
        }
    }

    fun resetAllSettings() {
        viewModelScope.launch {
            settingsRepo.resetAll()
            _apiTestResult.value = null
            toast("All settings reset to defaults")
        }
    }

    fun testNvidiaApiKey() {
        viewModelScope.launch {
            _isTestingApi.value = true
            _apiTestResult.value = nvidiaAi.testApiKey(settings.value)
            _isTestingApi.value = false
        }
    }

    fun fetchMagpieVoices() {
        viewModelScope.launch {
            try {
                val list = nvidiaAi.listMagpieVoices(settings.value)
                _magpieSpeakers.value = list
                toast("Loaded ${list.size} Magpie voices from NVIDIA")
            } catch (t: Throwable) {
                toast("Could not load voices: ${t.message?.take(90)}")
            }
        }
    }

    fun refreshMlKitModels() {
        viewModelScope.launch {
            _downloadedMlModels.value = mlKit.getDownloadedLanguageCodes()
        }
    }

    fun downloadMlKitModel(code: String) {
        viewModelScope.launch {
            _busyMlModel.value = code
            val res = mlKit.downloadModel(code, settings.value.mlKitWifiOnly)
            _busyMlModel.value = null
            refreshMlKitModels()
            res.onSuccess { toast("Downloaded offline ${LanguageCatalog.byCode(code).name} model") }
                .onFailure { toast("Model download failed: ${it.message}") }
        }
    }

    fun deleteMlKitModel(code: String) {
        viewModelScope.launch {
            _busyMlModel.value = code
            mlKit.deleteModel(code)
            _busyMlModel.value = null
            refreshMlKitModels()
            toast("Removed offline ${LanguageCatalog.byCode(code).name} model")
        }
    }

    fun refreshDeviceVoices(langCode: String) {
        viewModelScope.launch {
            _deviceVoices.value = app.offlineTtsEngine.listVoicesForLanguage(langCode)
        }
    }

    fun testOfflineTts() {
        val s = settings.value
        val lang = LanguageCatalog.byCode(s.targetLanguage)
        viewModelScope.launch {
            val sample = when (lang.code) {
                "hi" -> "नमस्ते, यह वॉक्स टनल ऑफ़लाइन डबिंग टेस्ट है।"
                "ml" -> "നമസ്കാരം, ഇത് വോക്സ് ടണൽ ഓഫ്‌ലൈൻ ഡബ്ബിംഗ് പരിശോധനയാണ്."
                "ta" -> "வணக்கம், இது வோக்ஸ் டனல் ஆஃப்லைன் டப்பிங் சோதனை."
                "es" -> "Hola, esta es una prueba de doblaje sin conexión de VoxTunnel."
                "fr" -> "Bonjour, ceci est un test de doublage hors ligne."
                "ja" -> "こんにちは、これはオフライン吹き替えのテストです。"
                else -> "Hello, this is a VoxTunnel offline voice test in ${lang.name}."
            }
            app.offlineTtsEngine.speakLive(sample, lang.bcp47, s.offlineTtsVoiceName, s.offlineTtsRate, s.offlineTtsPitch, s.dubVolume, s.offlineMode)
        }
    }

    fun thumbnailFileFor(item: VideoLibraryItem): File? {
        val name = item.thumbnailFileName ?: return null
        return File(libraryRepo.videoDir(item.videoId), name).takeIf { it.exists() }
    }

    fun totalLibraryBytes(): Long = libraryRepo.totalLibraryBytes()

    private fun queryUriMeta(uri: Uri): Pair<String, Long> {
        var name = "video.mp4"
        var size = -1L
        app.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (nIdx >= 0) name = c.getString(nIdx) ?: name
                if (sIdx >= 0) size = c.getLong(sIdx)
            }
        }
        return name to size
    }

    private fun toast(msg: String) {
        _messages.tryEmit(msg)
    }

    override fun onCleared() {
        playerController.release()
        super.onCleared()
    }
}
