# Device storage and partial-download recovery

## Completed files
- Completed video/audio files are published to shared device storage: `Downloads/MyDownloader`.
- The service explicitly uses shared Downloads storage via MediaStore even if an older settings record selected app-private storage.
- On Android 10 and newer, MediaStore handles publication without broad storage permission.
- On Android 6–9, the app requests `WRITE_EXTERNAL_STORAGE` at runtime. If declined, completed files fall back to app-specific external storage rather than private internal app data.

## Failed downloads
- When a transfer fails after receiving bytes, the service attempts to export the recoverable bytes to `Downloads/MyDownloader/Incomplete`.
- Single-stream transfers preserve the bytes received in their `.part` file.
- Multi-connection transfers preserve their range state when switching to the single-stream fallback. On failure, only verified blocks are copied, compactly, into a `.partial` file; missing ranges are excluded.
- A `.partial` file is intentionally marked incomplete and may not be playable as a video/audio file. For separate video/audio streams, more than one partial file may be saved.
- A failed partial export does not delete the original working data in the app's recovery folder.

## Permissions
- Uses network, network-state, foreground-service/data-sync, wake-lock, and notification permissions required by the app's existing functions.
- Requests legacy write-storage permission only on Android 6–9.
- Does not request `MANAGE_EXTERNAL_STORAGE` (all-files access), media-library read permissions, contacts, location, microphone, or camera: none are needed for these download/save operations.

## Verification limits
- Manifest and resource XML were parsed successfully.
- This environment has no Gradle executable/wrapper available for a full Android build, and no device/emulator runtime test was performed.
