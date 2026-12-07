package com.me.downloader.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.me.downloader.domain.model.DownloadStatus
import com.me.downloader.domain.model.DownloadTask
import com.me.downloader.domain.model.MediaContainer
import com.me.downloader.domain.model.SupportedPlatform

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey val id: String,
    val url: String,
    val canonicalUrl: String,
    val title: String,
    val thumbnailUrl: String?,
    val platform: String,
    val qualityLabel: String,
    val container: String,
    val videoUrl: String?,
    val audioUrl: String?,
    val requiresMux: Boolean,
    val requiresTranscodeToMp3: Boolean,
    val status: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val speedBytesPerSec: Long,
    val etaSeconds: Long,
    val activeConnections: Int,
    val supportsRange: Boolean,
    val tempDirPath: String,
    val outputPath: String?,
    val mediaStoreUri: String?,
    val errorMessage: String?,
    val createdAt: Long,
    val updatedAt: Long
) {
    fun toDomain(): DownloadTask = DownloadTask(
        id = id,
        url = url,
        title = title,
        thumbnailUrl = thumbnailUrl,
        platform = SupportedPlatform.valueOf(platform),
        qualityLabel = qualityLabel,
        container = MediaContainer.valueOf(container),
        videoUrl = videoUrl,
        audioUrl = audioUrl,
        requiresMux = requiresMux,
        requiresTranscodeToMp3 = requiresTranscodeToMp3,
        status = DownloadStatus.valueOf(status),
        totalBytes = totalBytes,
        downloadedBytes = downloadedBytes,
        speedBytesPerSec = speedBytesPerSec,
        etaSeconds = etaSeconds,
        activeConnections = activeConnections,
        supportsRange = supportsRange,
        outputPath = outputPath,
        mediaStoreUri = mediaStoreUri,
        errorMessage = errorMessage,
        createdAt = createdAt,
        updatedAt = updatedAt
    )
}

@Entity(
    tableName = "download_chunks",
    primaryKeys = ["taskId", "streamRole", "chunkIndex"]
)
data class ChunkEntity(
    val taskId: String,
    val streamRole: String, // "video" or "audio"
    val chunkIndex: Int,
    val startByte: Long,
    val endByte: Long,
    val downloadedBytes: Long,
    val completed: Boolean
)
