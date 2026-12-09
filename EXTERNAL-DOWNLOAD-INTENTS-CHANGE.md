# External link handling and edition labels

- Added a transparent external-link activity for supported video URLs shared from other apps or opened from a browser.
- External links are handed to `DownloadForegroundService.ACTION_QUICK_ADD`; the service analyzes the page and queues the best stream at the user's configured default quality without showing the main app screen.
- The Quick Settings clipboard tile behavior remains available when the activity is launched without an external URL.
- Added Lite and Full launcher labels (`MyDownloader Lite` / `MyDownloader Full`) in English and Arabic resources.
- Minimum Android version remains API 24 (Android 7.0). This change does not claim compatibility with Android versions below the project's existing minimum.
- Android may still show a chooser or require the user to select a default app. It does not allow an app to silently intercept every download in every other app.
