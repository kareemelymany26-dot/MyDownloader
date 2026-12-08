# Patch notes — Adaptive downloader Range fallback

## Fix
- Restored the safe single-connection fallback when an adaptive HTTP Range transfer fails after a successful one-byte Range probe.
- Clears the adaptive `.part`, sidecar state, completion marker, and stale chunk rows before restarting with a normal GET.
- Keeps the adaptive multi-connection path (up to the configured 13-connection cap) when the server consistently honors validated Range requests.
- Cancellation is propagated and never converted into a fallback retry.
- Added a regression test for a CDN that answers the probe with HTTP 206 but ignores subsequent Range requests; the test verifies the final file is complete and published only after the single-GET retry.

## Scope
- No changes to YouTube extraction, yt-dlp format selection, Full/Lite flavor dependencies, or muxing behavior.
- Full and Lite continue to use their existing flavor-specific media pipeline.

# MyDownloader v5.0.2-prep

## Changes in this preparation build
- Multi-connection downloads now fall back to a clean single-stream download if a server/CDN stops honoring HTTP Range requests after the probe.
- A failed multi-range attempt clears its chunk records and partial sparse output before the fallback, avoiding an invalid merged file.
- Single-stream speed display now uses exponential smoothing to reduce rapid visual fluctuations.

## Not yet completed / requires validation
- Google/Firebase sign-in is not wired into the app UI yet. The supplied Firebase config has no OAuth client entries. Add the SHA-1 certificate fingerprint for the exact signing key used by GitHub Actions in Firebase, then download the refreshed config. Lite uses applicationId `com.me.downloader.lite` and needs its own Firebase Android app registration if Google sign-in is required in Lite.
- Full Edition FFmpeg still needs an on-device test and a supported executable invocation. Do not treat this build as fixing the reported `ffmpeg: error=2` failure.
- No APK was built in this environment because Android SDK/Gradle are not installed here.
- The reported slowdown near the final 20% can be caused by the source/CDN; it cannot be guaranteed fixed by smoothing the progress display.


## v5.1.0-auth-integration (2026-12-06)
- Integrated Firebase Authentication with Google Credential Manager in Settings.
- Added signed-in account state, Google account chooser, and sign-out flow.
- Added Firebase Google Services Gradle plugin and Firebase/Credential Manager dependencies.
- Added Full flavor Firebase configuration and GitHub Actions certificate SHA-1 reporting.
- GitHub Actions temporarily builds Full only; Lite needs its own Firebase Android app configuration (`com.me.downloader.lite`).
- Android SDK/Gradle were unavailable in the editing environment, so APK compilation and device login remain unverified.


## v5.1.0-integrated-repair (2026-12-06)
- Replaced Full Firebase configuration with the user-provided OAuth configuration; its Android OAuth SHA-1 matches the CI APK certificate reported by the user.
- Moved Kotlin JVM target configuration outside the Android DSL block.
- Added safe Lite build support without reusing Full's Firebase identity; Google sign-in remains explicitly Full-only until a separate Lite Firebase app is registered.
- Updated GitHub Actions to run Full and Lite unit tests, build both Release APKs, and upload separate artifacts.
- Isolated parallel range workers with `supervisorScope` so a CDN range failure can trigger the intended clean single-stream fallback.
- Hardened resumed single-stream downloads: validate `Content-Range`, reject unexpected status codes, and restart from byte zero if the server ignores Range and returns HTTP 200.
- Added MockWebServer regression tests for mid-transfer Range rejection and ignored resume Range responses.
- Static validation only: Android SDK/Gradle were unavailable in the editing environment; CI compilation and on-device tests are still required.


## v1.4.0-login-quick (2026-12-06)
- One-time YouTube/Google sign-in inside the app (Settings > Sign in to YouTube). Session cookies are read from an in-app WebView, stored encrypted with the Android Keystore, then wiped from the WebView. cookies.txt import is still available.
- Quick download from outside the app: Quick Settings tile "Download copied link". Copy a link, pull down the shade, tap the tile; the link is analyzed and downloaded at the default quality without opening the app. (Android 10+ blocks background clipboard reading, so a tap is required.)
- Download service keeps itself alive while a quick-add link is being analyzed.
- Static validation only: not compiled here. Google may refuse sign-in in embedded browsers on some devices; use cookies.txt import in that case.

## v1.4.1 (2026-12-06)
- Full edition: ffmpeg binary is now looked up in the native library dir (libffmpeg.so) and run with the right LD_LIBRARY_PATH. If FFmpeg is missing or fails, video+audio are joined with the built-in Android muxer (same as Lite), so Full no longer fails at 99%.
- Downloader: files are split into many small 1-8 MB ranges served from a shared queue to 8 workers, so the connection count stays high until the end instead of dropping 4 -> 1. Default connections raised from 4 to 8.

## v1.4.2
- New launcher icon (adaptive + themed monochrome + legacy PNG fallback).
- Connections stay higher: 512 KB-8 MB range chunks, up to 8 connections even for small files (>= 2 MB).
- In-app logo on the home screen header; theme colors now match the icon (blue/cyan/navy). Version shown from BuildConfig.

## v1.4.4
- Download client forced to HTTP/1.1 so each worker uses its own TCP connection (HTTP/2 would multiplex all range requests on one connection).
- Chunk layout: big ranges (up to 8 MB, below googlevideo's ~10 MB throttle limit) first, 512 KB ranges at the tail.

## v1.4.5
- Clipboard banner: also checked when the window gains focus (Android 10+ blocks clipboard reads before focus), and a dismissed link is offered again when copied again.
- Quick tile: retries the clipboard read once if the shade was still closing.

## v1.4.6
- Quick tile: visible toasts for every outcome (started / already queued / no stream / failed with sign-in hint) and duplicate-queue guard, so failures are no longer silent.


## Device storage and failed-download recovery

- Completed downloads are always published to shared device storage (Movies/MyDownloader or Music/MyDownloader), rather than the app-private setting.
- On Android 10+, incomplete verified data is published under Downloads/MyDownloader/Incomplete using MediaStore.
- On Android 6–9, request WRITE_EXTERNAL_STORAGE at runtime; if denied, use app-specific external storage as a fallback instead of failing the download.
- Failed range transfers preserve their state and export only the contiguous verified prefix, avoiding sparse zero-filled gaps being mistaken for downloaded bytes.
- No MANAGE_EXTERNAL_STORAGE / all-files permission is requested; it is not required for these save locations.
