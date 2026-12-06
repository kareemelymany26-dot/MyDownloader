package com.me.downloader.domain.model

enum class SupportedPlatform(val displayName: String) {
    YOUTUBE("YouTube"),
    TIKTOK("TikTok"),
    FACEBOOK("Facebook"),
    INSTAGRAM("Instagram"),
    X_TWITTER("X (Twitter)"),
    UNSUPPORTED("Unsupported")
}

enum class MediaContainer(val extension: String, val mimeType: String, val isAudio: Boolean) {
    MP4("mp4", "video/mp4", false),
    WEBM("webm", "video/webm", false),
    M4A("m4a", "audio/mp4", true),
    MP3("mp3", "audio/mpeg", true)
}

enum class DownloadStatus {
    QUEUED,
    ANALYZING,
    DOWNLOADING,
    MERGING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELED
}

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK
}

enum class StorageLocation {
    MEDIA_STORE,
    APP_PRIVATE
}

data class StreamOption(
    val id: String,
    val qualityLabel: String,
    val heightPx: Int,
    val container: MediaContainer,
    val videoUrl: String?,
    val audioUrl: String?,
    val estimatedBytes: Long,
    val bitrateBps: Long,
    val fps: Int = 30,
    val requiresMux: Boolean = false,
    val requiresTranscodeToMp3: Boolean = false
)

data class VideoMetadata(
    val canonicalUrl: String,
    val originalUrl: String,
    val title: String,
    val uploader: String,
    val thumbnailUrl: String?,
    val durationSeconds: Long,
    val platform: SupportedPlatform,
    val streamOptions: List<StreamOption>,
    val fetchedAtEpochMs: Long = System.currentTimeMillis()
)

data class DownloadTask(
    val id: String,
    val url: String,
    val title: String,
    val thumbnailUrl: String?,
    val platform: SupportedPlatform,
    val qualityLabel: String,
    val container: MediaContainer,
    val videoUrl: String?,
    val audioUrl: String?,
    val requiresMux: Boolean,
    val requiresTranscodeToMp3: Boolean,
    val status: DownloadStatus,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val speedBytesPerSec: Long,
    val etaSeconds: Long,
    val activeConnections: Int,
    val supportsRange: Boolean,
    val outputPath: String?,
    val mediaStoreUri: String?,
    val errorMessage: String?,
    val createdAt: Long,
    val updatedAt: Long
) {
    val progressFraction: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f

    val progressPercent: Int
        get() = (progressFraction * 100f).toInt().coerceIn(0, 100)
}

data class AppSettings(
    val defaultQuality: String = "1080p",
    val maxConcurrentDownloads: Int = 3,
    val storageLocation: StorageLocation = StorageLocation.MEDIA_STORE,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val languageCode: String = "en"
)
