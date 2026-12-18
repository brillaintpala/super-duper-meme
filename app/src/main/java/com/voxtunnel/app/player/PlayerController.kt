package com.voxtunnel.app.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.voxtunnel.app.ai.OfflineTtsEngine
import com.voxtunnel.app.data.model.AppSettings
import com.voxtunnel.app.data.model.CaptionCue
import com.voxtunnel.app.data.model.LanguageCatalog
import com.voxtunnel.app.tunnel.SingleRequestTunnelDataSource
import com.voxtunnel.app.tunnel.SingleRequestTunnelManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs

data class PlayerUiState(
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val activeCue: CaptionCue? = null,
    val isHardwareTunnelActive: Boolean = false,
    val isLiveTtsSpeaking: Boolean = false,
    val hasLoadedDubWav: Boolean = false,
    val playerError: String? = null,
    val currentSourceLabel: String = ""
)

/**
 * Coordinates the main video [ExoPlayer] (playing through [SingleRequestTunnelDataSource] or
 * local file/content URI), the optional synchronized pre-rendered dub WAV [ExoPlayer],
 * instant live offline [OfflineTtsEngine] dubbing, smart auto-ducking, and hardware tunneling
 * with automatic fallback when a device codec does not support tunneled playback.
 */
@OptIn(UnstableApi::class)
class PlayerController(
    private val context: Context,
    private val tunnelManager: SingleRequestTunnelManager,
    val offlineTts: OfflineTtsEngine,
    private val onPositionPersist: (videoId: String, posMs: Long) -> Unit = { _, _ -> }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val trackSelector = DefaultTrackSelector(context)
    private val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(1_500, 30_000, 1_000, 1_500)
        .setPrioritizeTimeOverSizeThresholds(true)
        .build()

    private val audioAttrs = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .build()

    val videoPlayer: ExoPlayer = ExoPlayer.Builder(context)
        .setTrackSelector(trackSelector)
        .setLoadControl(loadControl)
        .setAudioAttributes(audioAttrs, true)
        .setHandleAudioBecomingNoisy(true)
        .build()

    private val dubPlayer: ExoPlayer = ExoPlayer.Builder(context)
        .setAudioAttributes(audioAttrs, false)
        .build()

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private var currentSettings = AppSettings()
    private var currentVideoId: String? = null
    private var currentMediaUri: Uri? = null
    private var currentDirectUserAgent: String? = null
    private var currentDirectHeaders: Map<String, String> = emptyMap()
    private var currentDubWav: File? = null
    private var cues: List<CaptionCue> = emptyList()
    private var activeDubLangCode: String? = null
    private var lastSpokenCueIndex: Int = -1
    private var liveTtsSpeaking: Boolean = false
    private var hwTunnelFallbackUsed: Boolean = false
    private var syncJob: Job? = null
    private var lastPersistMs: Long = 0L

    init {
        offlineTts.setSpeakingListener { speaking ->
            scope.launch {
                liveTtsSpeaking = speaking
                _state.value = _state.value.copy(isLiveTtsSpeaking = speaking)
                updateVolumes()
            }
        }

        videoPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.value = _state.value.copy(isPlaying = isPlaying)
                syncDubPlaybackState()
                if (!isPlaying) {
                    offlineTts.stop()
                    persistPositionNow()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val buffering = playbackState == Player.STATE_BUFFERING
                val dur = videoPlayer.duration.takeIf { it > 0L } ?: _state.value.durationMs
                _state.value = _state.value.copy(isBuffering = buffering, durationMs = dur)
                syncDubPlaybackState()
                if (playbackState == Player.STATE_ENDED) {
                    offlineTts.stop()
                    dubPlayer.pause()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                // Automatic safe fallback if MediaCodec rejects hardware tunneled playback
                if (currentSettings.hardwareTunnelingEnabled && !hwTunnelFallbackUsed && currentMediaUri != null) {
                    hwTunnelFallbackUsed = true
                    applyHardwareTunneling(false)
                    val pos = videoPlayer.currentPosition.coerceAtLeast(0L)
                    currentMediaUri?.let { uri ->
                        prepareVideoUri(uri, pos, currentSettings.autoPlayOnLoad)
                    }
                    return
                }
                _state.value = _state.value.copy(
                    playerError = error.localizedMessage ?: "Playback error (${error.errorCodeName})",
                    isBuffering = false
                )
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) {
                    lastSpokenCueIndex = -1
                    offlineTts.stop()
                    seekDubTo(newPosition.positionMs)
                }
            }
        })

        startSyncLoop()
    }

    fun applySettings(settings: AppSettings) {
        val hwChanged = settings.hardwareTunnelingEnabled != currentSettings.hardwareTunnelingEnabled
        val speedChanged = abs(settings.playbackSpeed - currentSettings.playbackSpeed) > 0.01f
        val dubToggled = settings.dubbingEnabled != currentSettings.dubbingEnabled
        val offsetChanged = settings.dubSyncOffsetMs != currentSettings.dubSyncOffsetMs
        currentSettings = settings

        if (hwChanged) {
            hwTunnelFallbackUsed = false
            applyHardwareTunneling(settings.hardwareTunnelingEnabled)
        }
        if (speedChanged) {
            videoPlayer.setPlaybackSpeed(settings.playbackSpeed.coerceIn(0.5f, 2.5f))
            dubPlayer.setPlaybackSpeed(settings.playbackSpeed.coerceIn(0.5f, 2.5f))
        }
        if (dubToggled) {
            if (!settings.dubbingEnabled) {
                offlineTts.stop()
                dubPlayer.pause()
            } else {
                lastSpokenCueIndex = -1
                seekDubTo(videoPlayer.currentPosition)
                syncDubPlaybackState()
            }
        }
        if (offsetChanged && settings.dubbingEnabled) {
            seekDubTo(videoPlayer.currentPosition)
        }
        updateVolumes()
    }

    fun loadTunnelVideo(videoId: String, startPositionMs: Long = 0L, autoPlay: Boolean = currentSettings.autoPlayOnLoad) {
        val prev = currentVideoId
        if (prev != null && prev != videoId) {
            tunnelManager.onPlayerDetached(prev)
        }
        currentVideoId = videoId
        hwTunnelFallbackUsed = false
        applyHardwareTunneling(currentSettings.hardwareTunnelingEnabled)
        val uri = Uri.parse(SingleRequestTunnelManager.uriFor(videoId))
        _state.value = _state.value.copy(playerError = null, currentSourceLabel = "Single-Req Tunnel")
        prepareVideoUri(uri, startPositionMs, autoPlay)
    }

    fun loadLocalFile(videoId: String, file: File, startPositionMs: Long = 0L, autoPlay: Boolean = currentSettings.autoPlayOnLoad) {
        currentVideoId = videoId
        hwTunnelFallbackUsed = false
        applyHardwareTunneling(currentSettings.hardwareTunnelingEnabled)
        val uri = Uri.fromFile(file)
        _state.value = _state.value.copy(playerError = null, currentSourceLabel = "Offline File")
        prepareVideoUri(uri, startPositionMs, autoPlay)
    }

    fun loadContentUri(videoId: String, uri: Uri, startPositionMs: Long = 0L, autoPlay: Boolean = currentSettings.autoPlayOnLoad) {
        currentVideoId = videoId
        hwTunnelFallbackUsed = false
        applyHardwareTunneling(currentSettings.hardwareTunnelingEnabled)
        _state.value = _state.value.copy(playerError = null, currentSourceLabel = "Local Media")
        prepareVideoUri(uri, startPositionMs, autoPlay)
    }

    fun loadDirectUrl(
        videoId: String,
        url: String,
        startPositionMs: Long = 0L,
        autoPlay: Boolean = currentSettings.autoPlayOnLoad,
        userAgent: String? = null,
        headers: Map<String, String> = emptyMap()
    ) {
        currentVideoId = videoId
        currentDirectUserAgent = userAgent
        currentDirectHeaders = headers
        hwTunnelFallbackUsed = false
        applyHardwareTunneling(currentSettings.hardwareTunnelingEnabled)
        val uri = Uri.parse(url)
        _state.value = _state.value.copy(playerError = null, currentSourceLabel = "Direct Stream")
        prepareVideoUri(uri, startPositionMs, autoPlay)
    }

    private fun prepareVideoUri(uri: Uri, startPositionMs: Long, autoPlay: Boolean) {
        currentMediaUri = uri
        lastSpokenCueIndex = -1
        offlineTts.stop()

        val dsFactory: DataSource.Factory = if (uri.scheme == SingleRequestTunnelManager.SCHEME) {
            SingleRequestTunnelDataSource.Factory(tunnelManager)
        } else if (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) {
            val httpFactory = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
            currentDirectUserAgent?.takeIf { it.isNotBlank() }?.let { httpFactory.setUserAgent(it) }
            if (currentDirectHeaders.isNotEmpty()) {
                httpFactory.setDefaultRequestProperties(currentDirectHeaders)
            }
            DefaultDataSource.Factory(context, httpFactory)
        } else {
            DefaultDataSource.Factory(context)
        }
        val mediaSource = ProgressiveMediaSource.Factory(dsFactory)
            .createMediaSource(MediaItem.fromUri(uri))

        videoPlayer.stop()
        videoPlayer.setMediaSource(mediaSource, startPositionMs.coerceAtLeast(0L))
        videoPlayer.setPlaybackSpeed(currentSettings.playbackSpeed.coerceIn(0.5f, 2.5f))
        videoPlayer.prepare()
        videoPlayer.playWhenReady = autoPlay
        updateVolumes()
    }

    fun setCaptionsAndDub(newCues: List<CaptionCue>, dubWav: File?, langCode: String?) {
        cues = newCues
        activeDubLangCode = langCode
        lastSpokenCueIndex = -1
        offlineTts.stop()

        if (dubWav != null && dubWav.exists() && dubWav.length() > 44L) {
            currentDubWav = dubWav
            dubPlayer.stop()
            dubPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(dubWav)))
            dubPlayer.setPlaybackSpeed(currentSettings.playbackSpeed.coerceIn(0.5f, 2.5f))
            dubPlayer.prepare()
            seekDubTo(videoPlayer.currentPosition)
            _state.value = _state.value.copy(hasLoadedDubWav = true)
            syncDubPlaybackState()
        } else {
            currentDubWav = null
            dubPlayer.stop()
            dubPlayer.clearMediaItems()
            _state.value = _state.value.copy(hasLoadedDubWav = false)
        }
        updateVolumes()
    }

    fun togglePlayPause() {
        if (videoPlayer.isPlaying) {
            videoPlayer.pause()
        } else {
            if (videoPlayer.playbackState == Player.STATE_ENDED) {
                videoPlayer.seekTo(0L)
            }
            videoPlayer.play()
        }
    }

    fun seekTo(ms: Long) {
        val dur = videoPlayer.duration
        val clamped = if (dur > 0L) ms.coerceIn(0L, dur) else ms.coerceAtLeast(0L)
        videoPlayer.seekTo(clamped)
        seekDubTo(clamped)
        _state.value = _state.value.copy(positionMs = clamped)
    }

    fun seekBy(deltaMs: Long) = seekTo(videoPlayer.currentPosition + deltaMs)

    fun stopAll() {
        persistPositionNow()
        offlineTts.stop()
        videoPlayer.stop()
        videoPlayer.clearMediaItems()
        dubPlayer.stop()
        dubPlayer.clearMediaItems()
        currentVideoId?.let { tunnelManager.onPlayerDetached(it) }
        currentVideoId = null
        currentMediaUri = null
        currentDubWav = null
        cues = emptyList()
        _state.value = PlayerUiState()
    }

    fun pause() {
        videoPlayer.pause()
        dubPlayer.pause()
        offlineTts.stop()
        persistPositionNow()
    }

    private fun applyHardwareTunneling(enabled: Boolean) {
        val actual = enabled && !hwTunnelFallbackUsed
        trackSelector.parameters = trackSelector.buildUponParameters()
            .setTunnelingEnabled(actual)
            .build()
        _state.value = _state.value.copy(isHardwareTunnelActive = actual)
    }

    private fun seekDubTo(videoPosMs: Long) {
        if (currentDubWav == null || !currentSettings.dubbingEnabled) return
        val target = (videoPosMs + currentSettings.dubSyncOffsetMs).coerceAtLeast(0L)
        val dur = dubPlayer.duration
        val clamped = if (dur > 0L) target.coerceAtMost(dur) else target
        runCatching { dubPlayer.seekTo(clamped) }
    }

    private fun syncDubPlaybackState() {
        if (currentDubWav == null || !currentSettings.dubbingEnabled) {
            if (dubPlayer.isPlaying) dubPlayer.pause()
            return
        }
        val shouldPlay = videoPlayer.isPlaying && videoPlayer.playbackState == Player.STATE_READY
        if (shouldPlay) {
            seekDubTo(videoPlayer.currentPosition)
            dubPlayer.play()
        } else {
            dubPlayer.pause()
        }
    }

    private fun updateVolumes() {
        val s = currentSettings
        val activeCue = _state.value.activeCue
        val isDubSpeaking = s.dubbingEnabled && (
            liveTtsSpeaking || (currentDubWav != null && activeCue != null && videoPlayer.isPlaying)
            )
        val videoVol = when {
            s.dubbingEnabled && s.muteOriginalWhileDubbing -> 0f
            isDubSpeaking && s.autoDuckOriginal -> s.duckVolume.coerceIn(0f, s.originalVolume)
            else -> s.originalVolume.coerceIn(0f, 1f)
        }
        videoPlayer.volume = videoVol
        dubPlayer.volume = if (s.dubbingEnabled) s.dubVolume.coerceIn(0f, 1f) else 0f
    }

    private fun startSyncLoop() {
        syncJob?.cancel()
        syncJob = scope.launch {
            while (isActive) {
                if (videoPlayer.mediaItemCount > 0) {
                    val pos = videoPlayer.currentPosition.coerceAtLeast(0L)
                    val dur = videoPlayer.duration.takeIf { it > 0L } ?: _state.value.durationMs
                    val adjustedPos = (pos + currentSettings.dubSyncOffsetMs).coerceAtLeast(0L)
                    val cue = findActiveCue(adjustedPos)

                    if (pos != _state.value.positionMs || cue?.index != _state.value.activeCue?.index || dur != _state.value.durationMs) {
                        _state.value = _state.value.copy(
                            positionMs = pos,
                            durationMs = dur,
                            activeCue = cue
                        )
                    }

                    // Keep pre-rendered dub WAV tightly locked to video timeline
                    if (currentSettings.dubbingEnabled && currentDubWav != null && videoPlayer.isPlaying) {
                        val dubPos = dubPlayer.currentPosition
                        val dubDur = dubPlayer.duration
                        if (dubDur <= 0L || adjustedPos < dubDur - 150L) {
                            if (abs(adjustedPos - dubPos) > 130L) {
                                runCatching { dubPlayer.seekTo(adjustedPos) }
                            }
                            if (!dubPlayer.isPlaying && dubPlayer.playbackState == Player.STATE_READY) {
                                dubPlayer.play()
                            }
                        }
                    }

                    // Trigger instant live offline TTS when no WAV is loaded
                    if (currentSettings.dubbingEnabled && currentDubWav == null && videoPlayer.isPlaying && cue != null) {
                        if (cue.index != lastSpokenCueIndex && adjustedPos - cue.startMs < 1_800L) {
                            lastSpokenCueIndex = cue.index
                            triggerLiveTts(cue)
                        }
                    }

                    updateVolumes()

                    val now = System.currentTimeMillis()
                    if (videoPlayer.isPlaying && now - lastPersistMs > 4_000L) {
                        lastPersistMs = now
                        currentVideoId?.let { onPositionPersist(it, pos) }
                    }
                }
                delay(140L)
            }
        }
    }

    private fun triggerLiveTts(cue: CaptionCue) {
        val text = cue.spokenText().trim()
        if (text.isEmpty()) return
        val s = currentSettings
        val lang = LanguageCatalog.byCode(activeDubLangCode ?: s.targetLanguage)
        var rate = s.offlineTtsRate * s.playbackSpeed
        if (s.timeFitDubAudio) {
            // Estimate ~14 chars/sec baseline speaking rate and nudge gently to fit cue window
            val estMs = (text.length / 14.0) * 1000.0
            if (estMs > cue.durationMs * 1.15) {
                val boost = (estMs / cue.durationMs).toFloat().coerceIn(1.0f, 1.45f)
                rate *= boost
            }
        }
        scope.launch {
            offlineTts.speakLive(
                text = text,
                bcp47 = lang.bcp47,
                voiceName = s.offlineTtsVoiceName,
                rate = rate,
                pitch = s.offlineTtsPitch,
                volume = s.dubVolume,
                offlineOnly = s.offlineMode
            )
        }
    }

    private fun findActiveCue(posMs: Long): CaptionCue? {
        if (cues.isEmpty()) return null
        var lo = 0
        var hi = cues.lastIndex
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = cues[mid]
            when {
                posMs < c.startMs -> hi = mid - 1
                posMs > c.endMs -> lo = mid + 1
                else -> return c
            }
        }
        return null
    }

    private fun persistPositionNow() {
        val id = currentVideoId ?: return
        val pos = videoPlayer.currentPosition.coerceAtLeast(0L)
        if (pos > 0L) onPositionPersist(id, pos)
    }

    fun release() {
        persistPositionNow()
        syncJob?.cancel()
        scope.cancel()
        offlineTts.release()
        currentVideoId?.let { tunnelManager.onPlayerDetached(it) }
        videoPlayer.release()
        dubPlayer.release()
    }
}
