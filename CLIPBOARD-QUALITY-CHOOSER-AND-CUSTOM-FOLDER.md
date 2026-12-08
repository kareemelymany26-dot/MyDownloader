# Clipboard quality chooser and custom save folder

## Clipboard / external-link workflow
- Shared URLs (`ACTION_SEND`) and opened supported links (`ACTION_VIEW`) now launch a lightweight chooser instead of the main screen.
- After the user taps the Quick Settings tile, its foreground activity checks the clipboard several times while the Quick Settings shade closes, analyzes a supported copied link, and displays available qualities with container and estimated size. If clipboard access is unavailable on a device, it offers a manual-paste field.
- Selecting a quality queues that exact stream option through the existing download repository.
- Android 10+ prevents ordinary background apps from silently reading clipboard contents. Therefore copying a link while MyDownloader is fully in the background cannot trigger a popup by itself. The user must tap the MyDownloader Quick Settings tile after copying, or use Share/Open with MyDownloader. No Accessibility Service or invasive clipboard-monitor permission is requested.

## Custom download folder
- Settings now includes a system folder picker (`ACTION_OPEN_DOCUMENT_TREE`).
- The selected folder's SAF URI permission is persisted across restarts.
- Completed downloads and recovered partial files are written into that folder through `DocumentsContract`.
- Use "Use default folders" in Settings to clear the custom destination and return to `Downloads/MyDownloader` (with incomplete files under `Downloads/MyDownloader/Incomplete`).
- If the folder is moved/deleted or its access is revoked, saving reports an error and asks the user to select a folder again.

## Permissions and privacy
- No all-files access permission is added. The Storage Access Framework grants access only to the folder explicitly selected by the user.
- Clipboard contents are read only after the user explicitly invokes the Quick Settings tile and the activity receives foreground focus. Copying alone while the app is closed does not automatically open a chooser on Android 10+.

## Verification
- Source changes and archive integrity checked. The clipboard retry and manual-paste fallback were added; the tile remains user-invoked.
- No Gradle wrapper or installed Gradle executable was present in the working project, so Kotlin compilation, APK assembly, and device tests were not run.
