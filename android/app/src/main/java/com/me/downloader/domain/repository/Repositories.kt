package com.me.downloader.domain.repository

import com.me.downloader.domain.model.AppSettings
import com.me.downloader.domain.model.DownloadTask
import com.me.downloader.domain.model.StorageLocation
import com.me.downloader.domain.model.StreamOption
import com.me.downloader.domain.model.ThemeMode
import com.me.downloader.domain.model.VideoMetadata
import kotlinx.coroutines.flow.Flow

sealed class ExtractionResult {
    data class Success(val metadata: VideoMetadata) : ExtractionResult()
    data class Failure(val reason: String, val isUnsupportedUrl: Boolean = false) : ExtractionResult()
}

interface ExtractorRepository {
    suspend fun analyzeUrl(rawUrl: String, forceRefresh: Boolean = false): ExtractionResult
    suspend fun clearCache()
}

interface DownloadRepository {
    fun observeAllDownloads(): Flow<List<DownloadTask>>
    fun observeRecentDownloads(limit: Int = 5): Flow<List<DownloadTask>>
    suspend fun enqueueDownload(metadata: VideoMetadata, option: StreamOption): Result<String>
    suspend fun pauseDownload(taskId: String)
    suspend fun resumeDownload(taskId: String)
    suspend fun cancelDownload(taskId: String)
    suspend fun retryDownload(taskId: String)
    suspend fun removeDownload(taskId: String)
    suspend fun hasActiveOrQueuedUrl(canonicalUrl: String): Boolean
}

interface SettingsRepository {
    val settingsFlow: Flow<AppSettings>
    suspend fun setDefaultQuality(quality: String)
    suspend fun setMaxConcurrentDownloads(count: Int)
    suspend fun setStorageLocation(location: StorageLocation)
    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setLanguageCode(code: String)
}
