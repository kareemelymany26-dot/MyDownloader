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
