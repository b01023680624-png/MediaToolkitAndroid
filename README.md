# MediaToolkit Android

Native Android APK (`arm64-v8a`) built with Kotlin & Jetpack Compose for downloading HLS (`.m3u8`) and DASH (`.mpd`) streams with track-level resume, bundled ARM64 **mp4decrypt**, and bundled ARM64 **FFmpeg** lossless muxing.

## Phase 1 Features
- **Paste Link or Full Command:** Supports raw `.m3u8` / `.mpd` URLs, full `N_m3u8DL-RE` commands (`-H`, `--key`, `--save-name`, `-M format=mkv/mp4`, `--thread-count`), `curl` commands, and **Android Share Sheet** (`Share -> MediaToolkit`).
- **Full-Width Tabbed Stream Picker:** Video Quality, Audio Tracks (with search + `Best Only` / `All` / `None`), and Subtitles (with search + `All` / `None`), plus live selection summary and full untruncated Track Details.
- **Resumable Track-Aware Engine:** Per-segment atomic download & resume, Pause / Resume keeping saved tracks & segments, inline HLS AES-128 decryption, bundled ARM64 `mp4decrypt` CENC decryption, and bundled ARM64 `FFmpeg` lossless `.mp4`/`.mkv` muxing directly into `Downloads/MediaToolkit/`.
- **Foreground Service:** Keeps downloads running reliably in the background with live notification progress.

## Releases
Pre-built installable **`MediaToolkitAndroid.apk`** files are automatically built and published on [GitHub Releases](https://github.com/b01023680624-png/MediaToolkitAndroid/releases).
