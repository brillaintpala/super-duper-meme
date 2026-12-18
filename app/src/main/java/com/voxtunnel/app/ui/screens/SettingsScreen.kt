package com.voxtunnel.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.voxtunnel.app.BuildConfig
import com.voxtunnel.app.data.model.AppThemeMode
import com.voxtunnel.app.data.model.CaptionDisplayMode
import com.voxtunnel.app.data.model.ExtractionMode
import com.voxtunnel.app.data.model.LanguageCatalog
import com.voxtunnel.app.data.model.NvidiaModels
import com.voxtunnel.app.data.model.OfflineTtsMode
import com.voxtunnel.app.data.model.ProxyType
import com.voxtunnel.app.data.storage.SettingsRepository.K
import com.voxtunnel.app.ui.MainViewModel
import com.voxtunnel.app.ui.components.MiniTag
import com.voxtunnel.app.ui.theme.DangerRed
import com.voxtunnel.app.ui.theme.NvGreenBright
import com.voxtunnel.app.ui.theme.OfflineAmber
import com.voxtunnel.app.ui.theme.TunnelCyan
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val uriHandler = LocalUriHandler.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val apiTest by viewModel.apiTestResult.collectAsStateWithLifecycle()
    val isTesting by viewModel.isTestingApi.collectAsStateWithLifecycle()
    val downloadedMl by viewModel.downloadedMlModels.collectAsStateWithLifecycle()
    val busyMl by viewModel.busyMlModel.collectAsStateWithLifecycle()
    val deviceVoices by viewModel.deviceVoices.collectAsStateWithLifecycle()
    val magpieSpeakers by viewModel.magpieSpeakers.collectAsStateWithLifecycle()

    var apiKeyDraft by remember { mutableStateOf(settings.nvidiaApiKey) }
    androidx.compose.runtime.LaunchedEffect(settings.nvidiaApiKey) {
        if (settings.nvidiaApiKey.isEmpty() && apiKeyDraft.isNotEmpty()) apiKeyDraft = ""
        else if (apiKeyDraft.isEmpty() && settings.nvidiaApiKey.isNotEmpty()) apiKeyDraft = settings.nvidiaApiKey
    }
    var showApiKey by remember { mutableStateOf(false) }
    var showProxyPass by remember { mutableStateOf(false) }
    var showMlManager by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item("title") {
            Column {
                Text("Settings", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Every feature can be toggled ON or OFF independently.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 1. NVIDIA AI FREE API
        item("nvidia") {
            SettingsCard("NVIDIA AI Free API (build.nvidia.com)", NvGreenBright) {
                ToggleRow(
                    title = "Enable NVIDIA AI",
                    subtitle = "Use NVIDIA NIM hosted free endpoints for translation, Magpie TTS, and Parakeet ASR",
                    checked = settings.nvidiaAiEnabled
                ) { v -> viewModel.updateSettings { it[K.NVIDIA_ENABLED] = v } }

                OutlinedTextField(
                    value = apiKeyDraft,
                    onValueChange = {
                        apiKeyDraft = it
                        viewModel.setNvidiaApiKey(it)
                    },
                    label = { Text("NVIDIA API Key (nvapi-…)") },
                    placeholder = { Text("nvapi-xxxxxxxxxxxxxxxx") },
                    singleLine = true,
                    visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showApiKey = !showApiKey }) {
                            Icon(if (showApiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, "Toggle visibility")
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "Stored encrypted using Android Keystore (AES-256-GCM).",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = viewModel::testNvidiaApiKey,
                        enabled = !isTesting && apiKeyDraft.isNotBlank(),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (isTesting) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                            Spacer(Modifier.width(6.dp))
                        } else {
                            Icon(Icons.Rounded.AutoAwesome, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                        }
                        Text("Test Key")
                    }
                    OutlinedButton(
                        onClick = { runCatching { uriHandler.openUri("https://build.nvidia.com/settings/api-keys") } },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.OpenInNew, null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Get Free Key")
                    }
                }

                apiTest?.let { res ->
                    Text(
                        text = res.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (res.ok) NvGreenBright else DangerRed,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background((if (res.ok) NvGreenBright else DangerRed).copy(alpha = 0.12f))
                            .padding(8.dp)
                    )
                }

                HorizontalDivider()
                Text("Translation Model", style = MaterialTheme.typography.labelMedium)
                NvidiaModels.translationPresets.forEach { preset ->
                    val sel = settings.nvidiaTranslationModel.equals(preset.id, ignoreCase = true)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (sel) NvGreenBright.copy(alpha = 0.13f) else MaterialTheme.colorScheme.surfaceVariant)
                            .border(1.dp, if (sel) NvGreenBright else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                            .clickable { viewModel.updateSettings { it[K.NVIDIA_MODEL] = preset.id } }
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(preset.label, style = MaterialTheme.typography.titleSmall, color = if (sel) NvGreenBright else MaterialTheme.colorScheme.onSurface)
                            Text(preset.id, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = TunnelCyan)
                            Text(preset.note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                var customModel by remember(settings.nvidiaTranslationModel) { mutableStateOf(settings.nvidiaTranslationModel) }
                OutlinedTextField(
                    value = customModel,
                    onValueChange = {
                        customModel = it
                        viewModel.updateSettings { p -> p[K.NVIDIA_MODEL] = it.trim() }
                    },
                    label = { Text("Custom Model ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                var baseUrl by remember(settings.nvidiaBaseUrl) { mutableStateOf(settings.nvidiaBaseUrl) }
                val isCleartextBaseUrl = baseUrl.trim().startsWith("http://", ignoreCase = true)
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = {
                        baseUrl = it
                        viewModel.updateSettings { p -> p[K.NVIDIA_BASE_URL] = it.trim() }
                    },
                    label = { Text("NIM Base URL") },
                    singleLine = true,
                    isError = isCleartextBaseUrl && settings.hasNvidiaKey,
                    modifier = Modifier.fillMaxWidth()
                )
                if (isCleartextBaseUrl) {
                    Text(
                        text = if (settings.hasNvidiaKey) {
                            "Warning: plain http:// sends your NVIDIA API key unencrypted. Use https:// except on a trusted local network."
                        } else {
                            "Using plain http:// — switch to https:// before sending an API key."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (settings.hasNvidiaKey) DangerRed else OfflineAmber
                    )
                }

                ToggleRow(
                    title = "Single-Request Batch Translation",
                    subtitle = "Translate all captions in 1 batched API call (splits only on very long videos)",
                    checked = settings.singleRequestBatchTranslation
                ) { v -> viewModel.updateSettings { it[K.SINGLE_BATCH_TRANS] = v } }

                HorizontalDivider()
                ToggleRow(
                    title = "NVIDIA Magpie TTS Multilingual",
                    subtitle = "Expressive AI voices for 12 languages (EN, HI, ES, FR, DE, ZH, VI, IT, JA, KO, AR, PT). Others auto-use offline TTS.",
                    checked = settings.nvidiaMagpieTtsEnabled
                ) { v -> viewModel.updateSettings { it[K.MAGPIE_ENABLED] = v } }

                if (settings.nvidiaMagpieTtsEnabled) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Speaker Voice", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = viewModel::fetchMagpieVoices) {
                            Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Fetch Live")
                        }
                    }
                    ChipRow(
                        options = magpieSpeakers,
                        selected = settings.nvidiaMagpieSpeaker,
                        accent = NvGreenBright
                    ) { sp -> viewModel.updateSettings { it[K.MAGPIE_SPEAKER] = sp } }

                    Text("Emotion Style (optional)", style = MaterialTheme.typography.labelMedium)
                    ChipRow(
                        options = LanguageCatalog.magpieEmotions,
                        selected = settings.nvidiaMagpieEmotion,
                        accent = TunnelCyan
                    ) { em -> viewModel.updateSettings { it[K.MAGPIE_EMOTION] = em } }

                    ToggleRow(
                        title = "Compact TTS Batching (Ultra-Few Requests)",
                        subtitle = "Pack up to 1,750 chars per Magpie call (1 call for short videos; slightly looser per-line timing)",
                        checked = settings.compactTtsBatching
                    ) { v -> viewModel.updateSettings { it[K.COMPACT_TTS_BATCH] = v } }

                    var fnId by remember(settings.nvidiaMagpieFnId) { mutableStateOf(settings.nvidiaMagpieFnId) }
                    OutlinedTextField(
                        value = fnId,
                        onValueChange = {
                            fnId = it
                            viewModel.updateSettings { p -> p[K.MAGPIE_FN_ID] = it.trim() }
                        },
                        label = { Text("Magpie NVCF Function ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                HorizontalDivider()
                ToggleRow(
                    title = "NVIDIA Parakeet ASR (No-Caption Videos)",
                    subtitle = "Automatically extracts 16 kHz mono WAV locally and transcribes via 1 NVIDIA ASR POST",
                    checked = settings.nvidiaAsrEnabled
                ) { v -> viewModel.updateSettings { it[K.ASR_ENABLED] = v } }

                if (settings.nvidiaAsrEnabled) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = { viewModel.updateSettings { it[K.ASR_FN_ID] = NvidiaModels.DEFAULT_PARAKEET_EN_FN_ID } },
                            modifier = Modifier.weight(1f)
                        ) { Text("Parakeet 1.1B EN", style = MaterialTheme.typography.labelSmall) }
                        OutlinedButton(
                            onClick = { viewModel.updateSettings { it[K.ASR_FN_ID] = NvidiaModels.DEFAULT_PARAKEET_MULTI_FN_ID } },
                            modifier = Modifier.weight(1f)
                        ) { Text("Parakeet 0.6B Multi", style = MaterialTheme.typography.labelSmall) }
                    }
                    var asrLang by remember(settings.nvidiaAsrLanguage) { mutableStateOf(settings.nvidiaAsrLanguage) }
                    OutlinedTextField(
                        value = asrLang,
                        onValueChange = {
                            asrLang = it
                            viewModel.updateSettings { p -> p[K.ASR_LANG] = it.trim() }
                        },
                        label = { Text("ASR Language (BCP-47, e.g. en-US)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // 2. TUNNELING & SINGLE-REQUEST PLAYBACK
        item("tunnel") {
            SettingsCard("Tunneling & Single-Request Playback", TunnelCyan) {
                ToggleRow(
                    title = "Strict Single-Request Mode",
                    subtitle = "Plays & saves each video from strictly 1 upstream HTTP GET (no HEAD, no range splits, no retries)",
                    checked = settings.strictSingleRequest
                ) { v -> viewModel.updateSettings { it[K.STRICT_SINGLE_REQ] = v } }

                ToggleRow(
                    title = "Local Stream Tunnel",
                    subtitle = "Routes ExoPlayer through the in-app growing-file tunnel so seeks never trigger extra upstream requests",
                    checked = settings.localStreamTunnelEnabled
                ) { v -> viewModel.updateSettings { it[K.LOCAL_TUNNEL] = v } }

                ToggleRow(
                    title = "Hardware Tunneled Playback (ExoPlayer)",
                    subtitle = "Uses Android MediaCodec tunneled playback when supported, with automatic safe fallback",
                    checked = settings.hardwareTunnelingEnabled
                ) { v -> viewModel.updateSettings { it[K.HW_TUNNEL] = v } }

                ToggleRow(
                    title = "Show Live Request Counter Badge",
                    subtitle = "Displays exact video/total HTTP request count; tap to inspect redacted request log",
                    checked = settings.showRequestBadge
                ) { v -> viewModel.updateSettings { it[K.SHOW_REQ_BADGE] = v } }

                HorizontalDivider()
                Text("YouTube Extraction Mode", style = MaterialTheme.typography.labelMedium)
                val modes = listOf(
                    ExtractionMode.NEWPIPE_EXTRACTOR to "NewPipeExtractor v0.27.1 (Default · No Login)",
                    ExtractionMode.AUTO to "Auto (NewPipe → Invidious / Piped)",
                    ExtractionMode.INVIDIOUS_PIPED to "Invidious / Piped Only (1-GET)"
                )
                modes.forEach { (mode, label) ->
                    val sel = settings.extractionMode == mode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (sel) TunnelCyan.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant)
                            .clickable { viewModel.updateSettings { it[K.EXTRACTION_MODE] = mode.name } }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(label, style = MaterialTheme.typography.bodySmall, color = if (sel) TunnelCyan else MaterialTheme.colorScheme.onSurface)
                    }
                }

                ToggleRow(
                    title = "Send Custom YouTube Cookie (Optional)",
                    subtitle = "Only needed if YouTube blocks your IP with a bot/login check. Stored encrypted; sent over HTTPS only to YouTube.",
                    checked = settings.youtubeCookieEnabled
                ) { v -> viewModel.updateSettings { it[K.YT_COOKIE_ENABLED] = v } }
                if (settings.youtubeCookieEnabled) {
                    var cookieDraft by remember { mutableStateOf(settings.youtubeCookie) }
                    var showCookie by remember { mutableStateOf(false) }
                    androidx.compose.runtime.LaunchedEffect(settings.youtubeCookie) {
                        if (settings.youtubeCookie != cookieDraft) cookieDraft = settings.youtubeCookie
                    }
                    OutlinedTextField(
                        value = cookieDraft,
                        onValueChange = {
                            cookieDraft = it
                            viewModel.setYouTubeCookie(it)
                        },
                        label = { Text("YouTube Cookie Header") },
                        placeholder = { Text("SOCS=...; VISITOR_INFO1_LIVE=...") },
                        singleLine = true,
                        visualTransformation = if (showCookie) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showCookie = !showCookie }) {
                                Icon(
                                    if (showCookie) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = if (showCookie) "Hide cookie" else "Show cookie"
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (cookieDraft.isNotBlank()) {
                        TextButton(onClick = {
                            cookieDraft = ""
                            viewModel.setYouTubeCookie("")
                        }) {
                            Text("Clear Cookie", color = DangerRed)
                        }
                    }
                }

                var invUrl by remember(settings.invidiousPipedUrl) { mutableStateOf(settings.invidiousPipedUrl) }
                OutlinedTextField(
                    value = invUrl,
                    onValueChange = {
                        invUrl = it
                        viewModel.updateSettings { p -> p[K.INVIDIOUS_URL] = it.trim() }
                    },
                    label = { Text("Invidious / Piped Tunnel Instance URL") },
                    placeholder = { Text("https://your-invidious-or-piped.example") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (invUrl.isNotBlank()) {
                    ToggleRow(
                        title = "Proxy Video Through Invidious (local=true)",
                        subtitle = "Streams the single GET through your instance instead of direct googlevideo",
                        checked = settings.invidiousProxyVideo
                    ) { v -> viewModel.updateSettings { it[K.INVIDIOUS_PROXY_VIDEO] = v } }
                }

                HorizontalDivider()
                ToggleRow(
                    title = "Custom Stream Relay URL",
                    subtitle = "Route the single video GET through your own worker/reverse proxy",
                    checked = settings.customStreamRelayEnabled
                ) { v -> viewModel.updateSettings { it[K.RELAY_ENABLED] = v } }
                if (settings.customStreamRelayEnabled) {
                    var relay by remember(settings.customStreamRelayTemplate) { mutableStateOf(settings.customStreamRelayTemplate) }
                    OutlinedTextField(
                        value = relay,
                        onValueChange = {
                            relay = it
                            viewModel.updateSettings { p -> p[K.RELAY_TEMPLATE] = it.trim() }
                        },
                        label = { Text("Relay Template ({url} placeholder)") },
                        placeholder = { Text("https://relay.example.com/?url={url}") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                HorizontalDivider()
                ToggleRow(
                    title = "Upstream Proxy Tunnel (HTTP / SOCKS5)",
                    subtitle = "Send all app traffic (stream, extractor, NVIDIA AI) through a proxy",
                    checked = settings.proxyEnabled
                ) { v -> viewModel.updateSettings { it[K.PROXY_ENABLED] = v } }
                if (settings.proxyEnabled) {
                    ChipRow(
                        options = ProxyType.entries.map { it.name },
                        selected = settings.proxyType.name,
                        accent = TunnelCyan
                    ) { t -> viewModel.updateSettings { it[K.PROXY_TYPE] = t } }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        var host by remember(settings.proxyHost) { mutableStateOf(settings.proxyHost) }
                        var port by remember(settings.proxyPort) { mutableStateOf(settings.proxyPort.toString()) }
                        OutlinedTextField(
                            value = host,
                            onValueChange = {
                                host = it
                                viewModel.updateSettings { p -> p[K.PROXY_HOST] = it.trim() }
                            },
                            label = { Text("Host") },
                            singleLine = true,
                            modifier = Modifier.weight(2f)
                        )
                        OutlinedTextField(
                            value = port,
                            onValueChange = {
                                port = it.filter { ch -> ch.isDigit() }
                                val num = port.toIntOrNull()
                                if (num != null) viewModel.updateSettings { p -> p[K.PROXY_PORT] = num }
                            },
                            label = { Text("Port") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    var pUser by remember(settings.proxyUsername) { mutableStateOf(settings.proxyUsername) }
                    var pPass by remember(settings.proxyPassword) { mutableStateOf(settings.proxyPassword) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = pUser,
                            onValueChange = {
                                pUser = it
                                viewModel.setProxyCredentials(it, pPass)
                            },
                            label = { Text("User (opt)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = pPass,
                            onValueChange = {
                                pPass = it
                                viewModel.setProxyCredentials(pUser, it)
                            },
                            label = { Text("Pass (opt)") },
                            singleLine = true,
                            visualTransformation = if (showProxyPass) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showProxyPass = !showProxyPass }) {
                                    Icon(if (showProxyPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, null, modifier = Modifier.size(18.dp))
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // 3. OFFLINE MODE & DUBBING
        item("offline") {
            SettingsCard("Offline Mode & On-Device Dubbing", OfflineAmber) {
                ToggleRow(
                    title = "Offline Mode (Block All Network)",
                    subtitle = "Hard-blocks every HTTP call. Play & dub saved/local videos only.",
                    checked = settings.offlineMode
                ) { v -> viewModel.updateSettings { it[K.OFFLINE_MODE] = v } }

                ToggleRow(
                    title = "Prefer Offline Dubbing Engine",
                    subtitle = "Use on-device ML Kit + Android TTS even when online",
                    checked = settings.preferOfflineDubbing
                ) { v -> viewModel.updateSettings { it[K.PREFER_OFFLINE_DUB] = v } }

                ToggleRow(
                    title = "Offline Translation (Google ML Kit)",
                    subtitle = "On-device neural translation (~30 MB model per language, downloaded once)",
                    checked = settings.offlineMlKitTranslationEnabled
                ) { v -> viewModel.updateSettings { it[K.MLKIT_ENABLED] = v } }

                ToggleRow(
                    title = "Wi-Fi Only for ML Kit Models",
                    subtitle = "Download offline translation packs only over Wi-Fi",
                    checked = settings.mlKitWifiOnly
                ) { v -> viewModel.updateSettings { it[K.MLKIT_WIFI_ONLY] = v } }

                OutlinedButton(
                    onClick = {
                        showMlManager = !showMlManager
                        if (showMlManager) viewModel.refreshMlKitModels()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.CloudOff, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (showMlManager) "Hide Offline Models (${downloadedMl.size})" else "Manage Offline Models (${downloadedMl.size} installed)")
                }

                if (showMlManager) {
                    LanguageCatalog.all.filter { it.supportsMlKitOffline }.forEach { lang ->
                        val installed = lang.mlKitCode in downloadedMl
                        val busy = busyMl == lang.code
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${lang.name} (${lang.nativeName})", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            if (busy) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else if (installed) {
                                MiniTag("Installed", NvGreenBright)
                                IconButton(onClick = { viewModel.deleteMlKitModel(lang.code) }, modifier = Modifier.size(30.dp)) {
                                    Icon(Icons.Rounded.Delete, "Remove", modifier = Modifier.size(16.dp), tint = DangerRed)
                                }
                            } else {
                                IconButton(onClick = { viewModel.downloadMlKitModel(lang.code) }, modifier = Modifier.size(30.dp)) {
                                    Icon(Icons.Rounded.Download, "Download", modifier = Modifier.size(16.dp), tint = TunnelCyan)
                                }
                            }
                        }
                    }
                }

                HorizontalDivider()
                Text("Offline TTS Mode", style = MaterialTheme.typography.labelMedium)
                ChipRow(
                    options = listOf("Instant Live Speech", "Pre-Render Offline WAV"),
                    selected = if (settings.offlineTtsMode == OfflineTtsMode.LIVE_SPEECH) "Instant Live Speech" else "Pre-Render Offline WAV",
                    accent = OfflineAmber
                ) { chosen ->
                    val mode = if (chosen.startsWith("Instant")) OfflineTtsMode.LIVE_SPEECH else OfflineTtsMode.PRERENDER_WAV
                    viewModel.updateSettings { it[K.OFFLINE_TTS_MODE] = mode.name }
                }

                if (deviceVoices.isNotEmpty()) {
                    Text("Installed Device Voices (${settings.targetLanguage.uppercase()})", style = MaterialTheme.typography.labelMedium)
                    ChipRow(
                        options = listOf("Default") + deviceVoices.take(8).map {
                            val tag = if (it.isOffline) "offline" else "net"
                            "${it.name.substringAfterLast('-')} ($tag)"
                        },
                        selected = if (settings.offlineTtsVoiceName.isBlank()) "Default"
                        else deviceVoices.firstOrNull { it.name == settings.offlineTtsVoiceName }?.let {
                            "${it.name.substringAfterLast('-')} (${if (it.isOffline) "offline" else "net"})"
                        } ?: "Default",
                        accent = OfflineAmber
                    ) { label ->
                        if (label == "Default") {
                            viewModel.updateSettings { it[K.OFFLINE_TTS_VOICE] = "" }
                        } else {
                            val idx = deviceVoices.indexOfFirst {
                                "${it.name.substringAfterLast('-')} (${if (it.isOffline) "offline" else "net"})" == label
                            }
                            if (idx >= 0) viewModel.updateSettings { it[K.OFFLINE_TTS_VOICE] = deviceVoices[idx].name }
                        }
                    }
                }

                SettingSlider("TTS Speech Rate", "${String.format("%.2f", settings.offlineTtsRate)}x", settings.offlineTtsRate, 0.5f..1.8f) { v ->
                    viewModel.updateSettings { it[K.OFFLINE_TTS_RATE] = v }
                }
                SettingSlider("TTS Pitch", "${String.format("%.2f", settings.offlineTtsPitch)}x", settings.offlineTtsPitch, 0.6f..1.5f) { v ->
                    viewModel.updateSettings { it[K.OFFLINE_TTS_PITCH] = v }
                }
                FilledTonalButton(onClick = viewModel::testOfflineTts, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Test Offline Voice (${LanguageCatalog.byCode(settings.targetLanguage).name})")
                }

                HorizontalDivider()
                ToggleRow("Auto-Translate Captions on Load", "Translate immediately when captions finish loading", settings.autoTranslateOnLoad) { v ->
                    viewModel.updateSettings { it[K.AUTO_TRANSLATE] = v }
                }
                ToggleRow("Auto-Dub Video on Load", "Start full dubbing automatically after loading a video", settings.autoDubOnLoad) { v ->
                    viewModel.updateSettings { it[K.AUTO_DUB] = v }
                }
                ToggleRow("Merge Short Captions", "Combines choppy fragments into natural sentences (fewer API calls)", settings.mergeShortCaptions) { v ->
                    viewModel.updateSettings { it[K.MERGE_CAPTIONS] = v }
                }
                ToggleRow("Time-Fit Dub Audio", "Gently trims silence & speeds up slightly if a line exceeds its slot", settings.timeFitDubAudio) { v ->
                    viewModel.updateSettings { it[K.TIME_FIT_DUB] = v }
                }
                ToggleRow("Cache Rendered Dub WAV", "Save synthesized WAV tracks on disk for instant offline replay", settings.cacheRenderedDubWav) { v ->
                    viewModel.updateSettings { it[K.CACHE_WAV] = v }
                }
            }
        }

        // 4. DOWNLOADS & PLAYER
        item("downloads") {
            SettingsCard("Auto-Load Download & Player", TunnelCyan) {
                ToggleRow("Auto-Load Download Mode", "Immediately starts saving each loaded video offline using the player's single stream", settings.autoLoadDownloadMode) { v ->
                    viewModel.updateSettings { it[K.AUTO_LOAD_DOWNLOAD] = v }
                }
                ToggleRow("Save Stream While Playing", "Keep tunneled MP4 in Library when done (off = temp cache deleted after playback)", settings.saveStreamWhilePlaying) { v ->
                    viewModel.updateSettings { it[K.SAVE_WHILE_PLAYING] = v }
                }
                ToggleRow("Auto-Play on Load", "Start video playback as soon as the initial tunnel buffer arrives", settings.autoPlayOnLoad) { v ->
                    viewModel.updateSettings { it[K.AUTO_PLAY] = v }
                }
                ToggleRow("Wi-Fi Only Downloads", "Block video downloads on cellular/metered networks", settings.wifiOnlyDownloads) { v ->
                    viewModel.updateSettings { it[K.WIFI_ONLY] = v }
                }
                ToggleRow("Download Thumbnails", "Caches thumbnail offline for Library cards (uses 1 extra image GET)", settings.downloadThumbnails) { v ->
                    viewModel.updateSettings { it[K.DOWNLOAD_THUMBS] = v }
                }
                ToggleRow("Background Download Notification", "Runs a foreground service so active downloads keep going in the background", settings.backgroundDownloadNotification) { v ->
                    viewModel.updateSettings { it[K.BG_DOWNLOAD_NOTIF] = v }
                }
                ToggleRow("Allow Auto-Generated Captions", "Include YouTube ASR caption tracks when human captions aren't available", settings.allowAutoGeneratedCaptions) { v ->
                    viewModel.updateSettings { it[K.ALLOW_AUTO_CAPTIONS] = v }
                }
                ToggleRow("Keep Screen On While Playing", "Prevent display sleep during video playback", settings.keepScreenOn) { v ->
                    viewModel.updateSettings { it[K.KEEP_SCREEN_ON] = v }
                }
            }
        }

        // 5. CAPTIONS STYLING
        item("captions") {
            SettingsCard("Captions Style", NvGreenBright) {
                ToggleRow("Show Captions Overlay", "Display live synced captions over the video", settings.captionsEnabled) { v ->
                    viewModel.updateSettings { it[K.CAPTIONS_ENABLED] = v }
                }
                ChipRow(
                    options = listOf("Translated", "Original", "Dual"),
                    selected = when (settings.captionDisplayMode) {
                        CaptionDisplayMode.TRANSLATED -> "Translated"
                        CaptionDisplayMode.ORIGINAL -> "Original"
                        CaptionDisplayMode.DUAL -> "Dual"
                    },
                    accent = NvGreenBright
                ) { chosen ->
                    val m = when (chosen) {
                        "Original" -> CaptionDisplayMode.ORIGINAL
                        "Dual" -> CaptionDisplayMode.DUAL
                        else -> CaptionDisplayMode.TRANSLATED
                    }
                    viewModel.updateSettings { it[K.CAPTION_MODE] = m.name }
                }
                ToggleRow("Bold Caption Text", "Easier to read over bright scenes", settings.captionBold) { v ->
                    viewModel.updateSettings { it[K.CAP_BOLD] = v }
                }
                SettingSlider("Font Size", "${settings.captionFontSizeSp.roundToInt()} sp", settings.captionFontSizeSp, 12f..28f) { v ->
                    viewModel.updateSettings { it[K.CAP_FONT_SIZE] = v }
                }
                SettingSlider("Background Opacity", "${(settings.captionBgOpacity * 100).roundToInt()}%", settings.captionBgOpacity, 0f..1f) { v ->
                    viewModel.updateSettings { it[K.CAP_BG_OPACITY] = v }
                }
                // Live preview
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF1E293B)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (settings.captionDisplayMode == CaptionDisplayMode.DUAL)
                            "Translated caption preview\nOriginal subtitle line"
                        else "Live caption preview on video",
                        color = Color.White,
                        fontSize = settings.captionFontSizeSp.sp,
                        fontWeight = if (settings.captionBold) FontWeight.SemiBold else FontWeight.Normal,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = settings.captionBgOpacity))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }

        // 6. APPEARANCE & DATA
        item("appearance") {
            SettingsCard("Appearance & Maintenance", MaterialTheme.colorScheme.onSurfaceVariant) {
                ChipRow(
                    options = AppThemeMode.entries.map { it.name },
                    selected = settings.themeMode.name,
                    accent = NvGreenBright
                ) { t -> viewModel.updateSettings { it[K.THEME_MODE] = t } }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = viewModel::clearTempCache, modifier = Modifier.weight(1f)) {
                        Text("Clear Cache")
                    }
                    OutlinedButton(onClick = viewModel::resetAllSettings, modifier = Modifier.weight(1f)) {
                        Text("Reset All", color = DangerRed)
                    }
                }
                Text(
                    text = "VoxTunnel v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · GPL-3.0 · Media3 + NewPipeExtractor + NVIDIA NIM + ML Kit",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item("spacer") { Spacer(Modifier.height(20.dp)) }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    accent: Color,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = accent, fontWeight = FontWeight.Bold)
        content()
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodySmall)
            Text(valueText, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = TunnelCyan)
        }
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun ChipRow(
    options: List<String>,
    selected: String,
    accent: Color,
    onSelect: (String) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        options.forEach { opt ->
            val sel = opt == selected
            Text(
                text = opt,
                style = MaterialTheme.typography.labelSmall,
                color = if (sel) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (sel) accent.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant)
                    .border(1.dp, if (sel) accent else MaterialTheme.colorScheme.outline, RoundedCornerShape(999.dp))
                    .clickable { onSelect(opt) }
                    .padding(horizontal = 11.dp, vertical = 6.dp)
            )
        }
    }
}
