package com.voxtunnel.app

import android.app.Application
import com.voxtunnel.app.ai.DubbingOrchestrator
import com.voxtunnel.app.ai.NvidiaAiClient
import com.voxtunnel.app.ai.OfflineMlKitTranslator
import com.voxtunnel.app.ai.OfflineTtsEngine
import com.voxtunnel.app.data.network.NetworkRequestTracker
import com.voxtunnel.app.data.network.OkHttpProvider
import com.voxtunnel.app.data.storage.LibraryRepository
import com.voxtunnel.app.data.storage.SettingsRepository
import com.voxtunnel.app.extractor.YouTubeExtractorService
import com.voxtunnel.app.tunnel.SingleRequestTunnelManager

class VoxTunnelApp : Application() {
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var libraryRepository: LibraryRepository
        private set
    lateinit var requestTracker: NetworkRequestTracker
        private set
    lateinit var okHttpProvider: OkHttpProvider
        private set
    lateinit var tunnelManager: SingleRequestTunnelManager
        private set
    lateinit var extractorService: YouTubeExtractorService
        private set
    lateinit var nvidiaAiClient: NvidiaAiClient
        private set
    lateinit var mlKitTranslator: OfflineMlKitTranslator
        private set
    lateinit var offlineTtsEngine: OfflineTtsEngine
        private set
    lateinit var dubbingOrchestrator: DubbingOrchestrator
        private set

    override fun onCreate() {
        super.onCreate()
        settingsRepository = SettingsRepository(this)
        libraryRepository = LibraryRepository(this)
        requestTracker = NetworkRequestTracker()
        okHttpProvider = OkHttpProvider(this, requestTracker)
        tunnelManager = SingleRequestTunnelManager(this, libraryRepository, okHttpProvider)
        extractorService = YouTubeExtractorService(okHttpProvider)
        nvidiaAiClient = NvidiaAiClient(okHttpProvider)
        mlKitTranslator = OfflineMlKitTranslator()
        offlineTtsEngine = OfflineTtsEngine(this)
        dubbingOrchestrator = DubbingOrchestrator(
            context = this,
            library = libraryRepository,
            nvidiaAi = nvidiaAiClient,
            mlKit = mlKitTranslator,
            offlineTts = offlineTtsEngine
        )
    }
}
