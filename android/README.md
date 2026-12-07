# MyDownloader (`com.me.downloader`)

High-performance native Android video & audio downloader built with **Kotlin**, **Jetpack Compose + Material 3**, **MVVM + Clean Architecture**, **Room**, **OkHttp**, **NewPipeExtractor**, **youtubedl-android**, and **FFmpeg** (Full Edition).

## Editions

| Variant | Package ID | Media Merging / Conversion | Output APK |
| :--- | :--- | :--- | :--- |
| **Lite** | `com.me.downloader.lite` | Android native `MediaMuxer` (MP4/WebM); Google sign-in awaits separate Firebase app registration | `MyDownloader-Lite.apk` |
| **Full** | `com.me.downloader` | Bundled FFmpeg (`-c copy` mux + MP3 transcoding); Google sign-in enabled | `MyDownloader-Full.apk` |

## Supported Platforms

- **YouTube**: Powered by `NewPipeExtractor`
- **TikTok, Facebook, Instagram, X (Twitter)**: Powered by `youtubedl-android`

## Performance Architecture

- **Multi-Connection HTTP Range Engine (`MultiConnectionDownloader`)**:
  - Probes `Accept-Ranges` and `Content-Length` via `HEAD` and `Range: bytes=0-0`.
  - Dynamically scales 1–6 parallel connections based on payload size.
  - Verifies a real `206 Partial Content` response before enabling multi-connection mode.
  - Rejects mismatched `Content-Range` headers and unsafe `200 OK` range responses.
  - Checks persisted chunk layouts before resuming and smooths the displayed transfer speed.
  - Automatically falls back to single-connection streaming if Range is unsupported.
  - Adapts read buffer sizes (`32 KB` to `256 KB`) from live throughput without loading files into RAM.
  - Persists chunk byte offsets in Room (`ChunkEntity`) every 256 KB for instant Pause & exact Resume across app restarts.
  - Retries transient errors with exponential backoff and verifies final file byte integrity.
- **Network Optimization**: Shared `OkHttpClient` with `ConnectionPool` (16 idle sockets, 5m keep-alive) and TTL-cached `Dns`.
- **Background Execution**: `DownloadForegroundService` (`foregroundServiceType="dataSync"`) with persistent progress notifications, a partial `WakeLock` held only during active transfers, duplicate-task launch protection, and Scoped Storage `MediaStore` saving to `Movies/MyDownloader` and `Music/MyDownloader`.
- **Full Edition media processing**: initializes the bundled FFmpeg package, locates the extracted executable (not the `libffmpeg.so` shared library), validates input/output files, and reports initialization/command failures instead of claiming FFmpeg is always available.
- **Stream selection**: avoids pairing silent video-only MP4/WebM streams with obviously incompatible audio codecs/containers where format metadata permits validation.
- **Localization**: Full English (LTR) and Arabic (RTL) support with dark and light Material 3 themes.

## Building APKs Locally

### Prerequisites
- Android Studio Ladybug+ or Android SDK Platform 35 + Build-Tools 35.0.0
- JDK 17
- Gradle 8.10.2+ (or generate wrapper via `gradle wrapper`)

### Commands

```bash
cd android

# Run unit tests (including MockWebServer Range/fallback/retry tests)
gradle testLiteDebugUnitTest testFullDebugUnitTest

# Build universal APKs
gradle assembleLiteRelease assembleFullRelease
```

Generated APK paths:
- `android/app/build/outputs/apk/lite/release/MyDownloader-Lite.apk`
- `android/app/build/outputs/apk/full/release/MyDownloader-Full.apk`

## Automated CI Build (GitHub Actions)

Push this repository to `main` or `master`, or run the workflow manually. It runs Full and Lite unit tests, builds both universal Release APKs, prints the Full APK signing certificate, and uploads `MyDownloader-Lite.apk` and `MyDownloader-Full.apk` as separate artifacts.

## Firebase sign-in editions

Google sign-in is configured for Full (`com.me.downloader`) using `android/app/src/full/google-services.json`. Lite (`com.me.downloader.lite`) currently builds without Firebase sign-in because it needs a separately registered Firebase Android app and its own `android/app/src/lite/google-services.json`. The Lite settings screen explains this rather than attempting to initialize Full's Firebase identity in the Lite package.

## Important authentication limitation

This build does **not** claim to provide YouTube account sign-in for yt-dlp. Google does not allow Google sign-in inside an embedded WebView, and signing into YouTube in an external browser does not automatically provide that browser's private session cookies to this app. A Google identity sign-in token is also not a YouTube media-session cookie. Do not enter Google passwords into an in-app imitation login page or import cookies from unknown sources. Some YouTube videos may still require account access, age verification, or currently supported PO-token handling; those cases cannot be guaranteed by adding a generic login screen.

## Validation status

The source changes in this revision have been statically reviewed, but this environment did not have Gradle/Android SDK available, so no APK build or physical-device test is claimed. Use the GitHub Actions workflow to compile and run the included unit tests, then test both APK variants on the target device before relying on them. HTTP servers/CDNs may ignore Range requests or throttle concurrent connections; the app cannot force a remote server to provide a faster transfer.

## YouTube account cookies (v5.0.1-auth-alpha)

The Settings screen now supports importing a user-exported `cookies.txt` file in Netscape format. The file is validated, encrypted at rest with an AES-GCM key held by Android Keystore, and passed to yt-dlp for metadata extraction and yt-dlp fallback downloads. The decrypted temporary copy is removed after engine use and cleared again at app startup. Users can replace or remove the stored cookies at any time.

Important limitations:
- This is not Google Sign-In and does not collect Google passwords. Credential Manager Sign-In authenticates the user to *this app*; it does not grant yt-dlp access to a YouTube browser session. A proper Sign in with Google integration also requires the app owner's OAuth Web Client ID and, for production identity verification, a backend or a trusted token-verification design.
- YouTube may invalidate cookies, require additional verification, or block automated requests. Using an account with yt-dlp can carry account restriction risk. Use only content and accounts you are authorized to access.
- PO Tokens are a separate YouTube attestation mechanism. yt-dlp's current guidance recommends a provider plugin; automatic provider integration is not included in this alpha and must be validated for Android/ARM and the embedded yt-dlp runtime before enabling it.
- Never send cookies to third-party servers or share the exported file. Import only a file you exported yourself from a trusted local browser tool.
