# VoxTunnel

Android YouTube & local video dubber built with **Kotlin**, **Jetpack Compose**, **Media3 (ExoPlayer)**, **NVIDIA AI free API (NIM)**, **Google ML Kit offline translation**, and **strict single-request tunneled playback**.

---

## Download APK (GitHub Releases)

Grab the latest signed Android APK (`VoxTunnel-v*-release.apk`) from the **[Releases](../../releases)** page (Android 8.0 / API 26+).

- `VoxTunnel-v1.0.0-release.apk` — Installable signed release APK.
- `VoxTunnel-v1.0.0-debug.apk` — Debug build (`.debug` package suffix, installable side-by-side).
- `SHA256SUMS.txt` — SHA-256 checksums.

> **APK Signing Note:** By default, GitHub Actions generates an ephemeral release keystore so the APK is immediately installable. For consistent update signatures across future releases (so you can upgrade in place without uninstalling), add these repository secrets under **Settings → Secrets and variables → Actions**:
> `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.

---

## Features

- **Strict Single-Request Stream Tunnel**
  - Plays and downloads a video using **one single upstream HTTP `GET` request** (no `HEAD` probes, no `Range` chunk splitting, no duplicate request for playback vs. download, no parallel retry storms).
  - `SingleRequestTunnelSession` writes chunks straight into a growing local `.part` file and atomically renames it to `video.mp4` on completion.
  - `SingleRequestTunnelDataSource` (`voxtunnel://video/<id>`) serves Media3/ExoPlayer directly from that growing file, so atom probes and seeks never spawn extra upstream requests.
  - **Live Request Inspector**: Tap the request badge (`1v / 3` or `TUNNEL · 1 REQ`) to see exact counts (`Video`, `Meta`, `Captions`, `AI`) and a redacted request log (API keys and query strings are never recorded).
- **Auto-Load Download Mode & Offline Library**
  - Turn **Auto-Load Download Mode** ON (default) to automatically save every loaded video while streaming.
  - Once saved, videos play **100% offline** directly from device storage (`0 REQ`), including cached thumbnails, translated captions, and dubbed WAV tracks.
  - Import any local video (`.mp4`, `.mkv`, `.webm`) and `.srt` / `.vtt` / `.xml` / `.json3` subtitle file.
  - Share directly from the YouTube app (**Share → VoxTunnel**) or paste any YouTube URL, Shorts link, 11-char ID, or direct `.mp4` URL.
- **NVIDIA AI Free API (`build.nvidia.com`)**
  - API key is stored encrypted on-device with **Android Keystore (AES-256-GCM)**.
  - **Batched single-request translation** via OpenAI-compatible `POST https://integrate.api.nvidia.com/v1/chat/completions`:
    - `meta/llama-3.3-70b-instruct` (default — great for Malayalam, Tamil, Telugu, Kannada, Hindi, and 100+ languages)
    - `nvidia/nemotron-3.5-lightning-30b-a3b`
    - `nvidia/riva-translate-4b-instruct-v2` (dedicated 37-language NMT, English ↔ 36 languages; auto-falls back when unsupported)
    - `nvidia/nvidia-nemotron-nano-9b-v2`, `meta/llama-3.1-8b-instruct`, or any custom model ID / NIM base URL.
  - **NVIDIA Magpie TTS Multilingual** via NVCF HTTP REST (`12` languages: EN, HI, ES, FR, DE, ZH, VI, IT, JA, KO, AR, PT; `13` speakers + optional emotions; live voice fetch; optional compact batching).
  - **NVIDIA Parakeet ASR** for captionless videos: extracts 16 kHz mono WAV natively via Android `MediaExtractor` + `MediaCodec` (no FFmpeg needed) and transcribes in 1 POST.
- **Offline Dubbing & Captions**
  - **Offline Mode (Block All Network)** hard-blocks every HTTP call at the OkHttp interceptor layer.
  - **Google ML Kit** on-device neural translation (manage/download/delete offline language models in Settings).
  - **Android TextToSpeech** in two modes:
    - **Instant Live Speech**: speaks cues live as the video plays with zero pre-render wait.
    - **Pre-Render Offline WAV**: builds a persistent, time-aligned `dub_<lang>.wav` using `WavAudioMixer` (sparse-file streaming writer, silence trimming, click-free fades, and pitch-preserving SOLA time-fit compression).
  - Interactive **Captions** tab: tap any cue to seek, edit translated lines inline, import/export `.srt`, and toggle **Translated / Original / Dual** overlay with custom font size, opacity, and bold styling.
  - **Audio Mixer**: Original volume, Dub volume, Mute Original, Auto-Duck while speaking, and `±100ms` Dub Sync Offset.
- **Tunneling Options**
  - In-app **Single-Request Local Stream Tunnel**.
  - **ExoPlayer Hardware Tunneled Playback** (`setTunnelingEnabled(true)`) with automatic safe fallback if the device codec rejects it.
  - **Extraction Modes**: `NewPipeExtractor v0.27.1` (default, no login required), Auto (`NewPipe` → `Invidious/Piped`), or Invidious/Piped Only (1-GET, optional `local=true` video proxy), plus an optional encrypted custom YouTube cookie toggle if YouTube bot-checks your IP.
  - Optional **Custom Stream Relay URL** (`https://relay.example.com/?url={url}`) and **HTTP / SOCKS5 Proxy Tunnel** (with encrypted optional auth).
- **Everything Toggleable**
  - 1-tap quick toggle pills below the player and full switches in **Settings** for every single feature.

---

## Quick Setup (Free NVIDIA API Key)

1. Visit <https://build.nvidia.com/settings/api-keys>, sign in (free trial credits, no credit card required), and create a key starting with `nvapi-`.
2. Open **VoxTunnel → Settings → NVIDIA AI Free API**, paste the key, and tap **Test Key**.
3. Pick your target dub language on the **Watch** tab, paste/share a YouTube video, and tap **Dub with AI**.

*(No API key? Toggle **Prefer Offline Engine** or **Offline Mode** to dub completely offline using ML Kit + your device's built-in TTS voices.)*

---

## Build Locally

Requires **JDK 17** and **Android SDK (API 35)** (or Android Studio):

```bash
gradle testDebugUnitTest assembleDebug assembleRelease
```

---

## License

Licensed under **GNU GPL v3.0** (see [`LICENSE`](LICENSE)). Uses [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) (GPL-3.0).
