package com.me.downloader.data.download

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.me.downloader.data.local.DownloadDao
import com.me.downloader.data.local.DownloadEntity
import com.me.downloader.domain.model.DownloadStatus
import com.me.downloader.domain.model.DownloadTask
import com.me.downloader.domain.model.StreamOption
import com.me.downloader.domain.model.VideoMetadata
import com.me.downloader.domain.repository.DownloadRepository
import com.me.downloader.service.DownloadForegroundService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.File
import java.util.UUID

class DownloadRepositoryImpl(
    private val context: Context,
    private val dao: DownloadDao
) : DownloadRepository {

    override fun observeAllDownloads(): Flow<List<DownloadTask>> =
        dao.observeAll().map { list -> list.map { it.toDomain() } }

    override fun observeRecentDownloads(limit: Int): Flow<List<DownloadTask>> =
        dao.observeRecent(limit).map { list -> list.map { it.toDomain() } }

    override suspend fun enqueueDownload(metadata: VideoMetadata, option: StreamOption): Result<String> {
        val taskId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val tempDir = File(context.filesDir, "active_downloads/$taskId").apply { mkdirs() }

        val entity = DownloadEntity(
            id = taskId,
            url = metadata.originalUrl,
            canonicalUrl = metadata.canonicalUrl,
            title = metadata.title,
            thumbnailUrl = metadata.thumbnailUrl,
            platform = metadata.platform.name,
            qualityLabel = option.qualityLabel,
            container = option.container.name,
            videoUrl = option.videoUrl,
            audioUrl = option.audioUrl,
            requiresMux = option.requiresMux,
            requiresTranscodeToMp3 = option.requiresTranscodeToMp3,
            status = DownloadStatus.QUEUED.name,
            totalBytes = option.estimatedBytes,
            downloadedBytes = 0L,
            speedBytesPerSec = 0L,
            etaSeconds = -1L,
            activeConnections = 0,
            supportsRange = false,
            tempDirPath = tempDir.absolutePath,
            outputPath = null,
            mediaStoreUri = null,
            errorMessage = null,
            createdAt = now,
            updatedAt = now
        )

        dao.upsert(entity)
        startOrSyncService(DownloadForegroundService.ACTION_PROCESS_QUEUE, taskId)
        return Result.success(taskId)
    }

    override suspend fun pauseDownload(taskId: String) {
        startOrSyncService(DownloadForegroundService.ACTION_PAUSE, taskId)
    }

    override suspend fun resumeDownload(taskId: String) {
        dao.updateStatus(taskId, DownloadStatus.QUEUED.name, null)
        startOrSyncService(DownloadForegroundService.ACTION_RESUME, taskId)
    }

    override suspend fun cancelDownload(taskId: String) {
        startOrSyncService(DownloadForegroundService.ACTION_CANCEL, taskId)
    }

    override suspend fun retryDownload(taskId: String) {
        dao.updateStatus(taskId, DownloadStatus.QUEUED.name, null)
        startOrSyncService(DownloadForegroundService.ACTION_PROCESS_QUEUE, taskId)
    }

    override suspend fun removeDownload(taskId: String) {
        val entity = dao.getById(taskId)
        dao.deleteChunksForTask(taskId)
        dao.deleteById(taskId)
        entity?.let { File(it.tempDirPath).deleteRecursively() }
    }

    override suspend fun hasActiveOrQueuedUrl(canonicalUrl: String): Boolean {
        return dao.countActiveByCanonicalUrl(canonicalUrl) > 0
    }

    private fun startOrSyncService(action: String, taskId: String) {
        val intent = Intent(context, DownloadForegroundService::class.java).apply {
            this.action = action
            putExtra(DownloadForegroundService.EXTRA_TASK_ID, taskId)
        }
        ContextCompat.startForegroundService(context, intent)
    }
}
