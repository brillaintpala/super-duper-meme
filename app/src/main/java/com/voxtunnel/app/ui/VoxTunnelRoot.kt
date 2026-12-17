package com.voxtunnel.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.voxtunnel.app.data.storage.SettingsRepository.K
import com.voxtunnel.app.ui.components.LanguagePickerDialog
import com.voxtunnel.app.ui.components.RequestInspectorDialog
import com.voxtunnel.app.ui.components.VideoPlayerSection
import com.voxtunnel.app.ui.screens.LibraryScreen
import com.voxtunnel.app.ui.screens.SettingsScreen
import com.voxtunnel.app.ui.screens.WatchScreen

@Composable
fun VoxTunnelRoot(viewModel: MainViewModel) {
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val watch by viewModel.watch.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val playerState by viewModel.playerController.state.collectAsStateWithLifecycle()
    val stats by viewModel.requestStats.collectAsStateWithLifecycle()
    val progressMap by viewModel.tunnelProgressMap.collectAsStateWithLifecycle()
    val showInspector by viewModel.showRequestInspector.collectAsStateWithLifecycle()
    val showLangPicker by viewModel.showLanguagePicker.collectAsStateWithLifecycle()
    val downloadedMl by viewModel.downloadedMlModels.collectAsStateWithLifecycle()
    val snackbarHost = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { msg ->
            snackbarHost.showSnackbar(msg)
        }
    }

    if (watch.isFullscreen && watch.activeVideo != null) {
        BackHandler { viewModel.setFullscreen(false) }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            VideoPlayerSection(
                playerController = viewModel.playerController,
                playerState = playerState,
                activeVideo = watch.activeVideo,
                tunnelProgress = progressMap[watch.activeVideo!!.videoId],
                settings = settings,
                isFullscreen = true,
                videoReqCount = stats.videoCount,
                onToggleFullscreen = { viewModel.setFullscreen(false) },
                onToggleDubbing = { viewModel.updateSettings { it[K.DUBBING_ENABLED] = !settings.dubbingEnabled } },
                onToggleCaptions = { viewModel.updateSettings { it[K.CAPTIONS_ENABLED] = !settings.captionsEnabled } },
                onCycleSpeed = {
                    val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
                    val next = speeds[(speeds.indexOfFirst { it >= settings.playbackSpeed }.coerceAtLeast(0) + 1) % speeds.size]
                    viewModel.updateSettings { it[K.PLAYBACK_SPEED] = next }
                },
                onOpenRequestInspector = { viewModel.setShowRequestInspector(true) }
            )
        }
    } else {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbarHost) },
            bottomBar = {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp
                ) {
                    NavigationBarItem(
                        selected = selectedTab == NavTab.WATCH,
                        onClick = { viewModel.selectTab(NavTab.WATCH) },
                        icon = { Icon(Icons.Rounded.PlayCircle, "Watch") },
                        label = { Text("Watch") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == NavTab.LIBRARY,
                        onClick = { viewModel.selectTab(NavTab.LIBRARY) },
                        icon = { Icon(Icons.Rounded.VideoLibrary, "Library") },
                        label = { Text("Library") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == NavTab.SETTINGS,
                        onClick = { viewModel.selectTab(NavTab.SETTINGS) },
                        icon = { Icon(Icons.Rounded.Settings, "Settings") },
                        label = { Text("Settings") }
                    )
                }
            }
        ) { innerPadding ->
            val mod = Modifier.padding(innerPadding)
            when (selectedTab) {
                NavTab.WATCH -> WatchScreen(
                    viewModel = viewModel,
                    onOpenSettings = { viewModel.selectTab(NavTab.SETTINGS) },
                    modifier = mod
                )
                NavTab.LIBRARY -> LibraryScreen(
                    viewModel = viewModel,
                    modifier = mod
                )
                NavTab.SETTINGS -> SettingsScreen(
                    viewModel = viewModel,
                    modifier = mod
                )
            }
        }
    }

    if (showInspector) {
        RequestInspectorDialog(
            stats = stats,
            strictEnabled = settings.strictSingleRequest,
            offlineEnabled = settings.offlineMode,
            onReset = viewModel::resetRequestStats,
            onDismiss = { viewModel.setShowRequestInspector(false) }
        )
    }

    if (showLangPicker) {
        LanguagePickerDialog(
            selectedCode = settings.targetLanguage,
            downloadedMlModels = downloadedMl,
            onSelect = viewModel::selectTargetLanguage,
            onDismiss = { viewModel.setShowLanguagePicker(false) }
        )
    }
}
