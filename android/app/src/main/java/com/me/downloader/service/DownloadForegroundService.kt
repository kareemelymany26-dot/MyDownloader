package com.me.downloader.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.os.PowerManager
import android.widget.Toast
import com.me.downloader.BuildConfig
import com.me.downloader.MyDownloaderApp
import com.me.downloader.R
import com.me.downloader.data.download.YtDlpFallbackDownloader
import com.me.downloader.data.local.DownloadEntity
import com.me.downloader.domain.model.DownloadStatus
import com.me.downloader.domain.model.MediaContainer
import com.me.downloader.domain.model.StreamOption
import com.me.downloader.domain.repository.ExtractionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class DownloadForegroundService : Service() {

    companion object {
        const val ACTION_PROCESS_QUEUE = "com.me.downloader.action.PROCESS_QUEUE"
        const val ACTION_PAUSE = "com.me.downloader.action.PAUSE"
        const val ACTION_RESUME = "com.me.downloader.action.RESUME"
        const val ACTION_CANCEL = "com.me.downloader.action.CANCEL"
        const val ACTION_QUICK_ADD = "com.me.downloader.action.QUICK_ADD"
        const val EXTRA_TASK_ID = "extra_task_id"
        const val EXTRA_URL = "extra_url"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private var concurrencySemaphore = Semaphore(3)
    private var wakeLock: PowerManager.WakeLock? = null
    // Number of quick-add requests still being analyzed; the service must not stop meanwhile.
    private val quickAddsInFlight = AtomicInteger(0)

    private val app by lazy { application as MyDownloaderApp }
    private val dao by lazy { app.container.downloadDao }
    private val downloader by lazy { app.container.downloader }
    private val muxerBridge by lazy { app.container.mediaMuxerBridge }
    private val mediaStoreSaver by lazy { app.container.mediaStoreSaver }
    private val settingsRepo by lazy { app.container.settingsRepository }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DownloadNotificationManager.ensureChannel(this)
        startForegroundSafely(
            DownloadNotificationManager.buildProgressNotification(
                context = this,
                taskId = "init",
                title = getString(R.string.app_name),
                statusText = getString(R.string.status_queued),
                progressPercent = 0,
                indeterminate = true
            )
        )

        // Recover interrupted downloads if process was killed while downloading
        serviceScope.launch {
            val settings = settingsRepo.settingsFlow.first()
            concurrencySemaphore = Semaphore(settings.maxConcurrentDownloads.coerceIn(1, 5))
            processPendingQueue()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val taskId = intent?.getStringExtra(EXTRA_TASK_ID)

        when (action) {
            ACTION_PAUSE -> if (taskId != null) pauseTask(taskId)
            ACTION_CANCEL -> if (taskId != null) cancelTask(taskId)
            ACTION_QUICK_ADD -> {
                val url = intent?.getStringExtra(EXTRA_URL)
                if (url != null) {
                    quickAddsInFlight.incrementAndGet()
                    serviceScope.launch {
                        try {
                            quickAdd(url)
                        } finally {
                            quickAddsInFlight.decrementAndGet()
                            if (activeJobs.isEmpty() && dao.getRecoverableOrQueued().isEmpty()) {
                                stopSelfSafely()
                            }
                        }
                    }
                }
            }
            ACTION_RESUME, ACTION_PROCESS_QUEUE, null -> {
                serviceScope.launch { processPendingQueue() }
            }
        }
        return START_STICKY
    }

    private suspend fun processPendingQueue() {
        val queued = dao.getRecoverableOrQueued()
        if (queued.isEmpty() && activeJobs.isEmpty()) {
            stopSelfSafely()
            return
        }

        queued.forEach { entity ->
            if (!activeJobs.containsKey(entity.id)) {
                launchDownloadJob(entity)
            }
        }
    }

    private fun launchDownloadJob(entity: DownloadEntity) {
        // Register before starting: two queue scans must never launch the same task twice.
        val job = serviceScope.launch(start = CoroutineStart.LAZY) {
            acquireWakeLockIfNeeded()
            try {
                concurrencySemaphore.withPermit {
                    executeTask(entity)
                }
            } finally {
                activeJobs.remove(entity.id)
                if (activeJobs.isEmpty()) {
                    releaseWakeLock()
                    val remaining = dao.getRecoverableOrQueued()
                    if (remaining.isEmpty()) stopSelfSafely()
                }
            }
        }
        val existing = activeJobs.putIfAbsent(entity.id, job)
        if (existing == null) job.start() else job.cancel()
    }

    private suspend fun executeTask(entity: DownloadEntity) {
        val taskId = entity.id
        val tempDir = File(entity.tempDirPath).apply { mkdirs() }
        val container = MediaContainer.valueOf(entity.container)

        try {
            dao.updateStatus(taskId, DownloadStatus.DOWNLOADING.name, null)

            val settings = settingsRepo.settingsFlow.first()
            // Both Lite and Full aggressively try up to 13 available range blocks,
            // including small files. The downloader still respects server Range support.
            val desiredConns = 13
            val aggressiveParallelism = true

            val finalTempFile: File = if (
                YtDlpFallbackDownloader.isManifestUrl(entity.videoUrl) ||
                YtDlpFallbackDownloader.isManifestUrl(entity.audioUrl)
            ) {
                // HLS/DASH streams cannot be saved with a plain HTTP download.
                downloadViaEngine(entity, tempDir, container)
            } else try {
              if (entity.requiresMux && entity.videoUrl != null && entity.audioUrl != null) {
                val videoProbe = downloader.probeServer(entity.videoUrl)
                val audioProbe = downloader.probeServer(entity.audioUrl)
                val combinedTotal = (videoProbe.contentLength.coerceAtLeast(0L)) +
                    (audioProbe.contentLength.coerceAtLeast(0L))

                val videoTemp = File(tempDir, "video_stream.${container.extension}")
                val audioTemp = File(tempDir, "audio_stream.m4a")

                val videoBytes = downloader.downloadFile(
                    taskId = taskId,
                    streamRole = "video",
                    url = entity.videoUrl,
                    destinationFile = videoTemp,
                    maxDesiredConnections = desiredConns,
                    aggressiveSmallFileParallelism = aggressiveParallelism,
                    baseOffsetBytes = 0L,
                    combinedTotalBytesHint = combinedTotal
                ) { snap ->
                    publishProgress(taskId, entity.title, snap.downloadedBytes, snap.totalBytes, snap.speedBytesPerSec, snap.etaSeconds, snap.activeConnections, snap.supportsRange)
                }

                downloader.downloadFile(
                    taskId = taskId,
                    streamRole = "audio",
                    url = entity.audioUrl,
                    destinationFile = audioTemp,
                    maxDesiredConnections = desiredConns,
                    aggressiveSmallFileParallelism = aggressiveParallelism,
                    baseOffsetBytes = videoBytes,
                    combinedTotalBytesHint = combinedTotal
                ) { snap ->
                    publishProgress(taskId, entity.title, snap.downloadedBytes, snap.totalBytes, snap.speedBytesPerSec, snap.etaSeconds, snap.activeConnections, snap.supportsRange)
                }

                dao.updateStatus(taskId, DownloadStatus.MERGING.name, null)
                updateNotification(taskId, entity.title, getString(R.string.status_merging), 99, true)

                val mergedTemp = File(tempDir, "merged.${container.extension}")
                val mergeResult = muxerBridge.mergeVideoAndAudio(videoTemp, audioTemp, mergedTemp)
                mergeResult.getOrThrow()
            } else {
                val sourceUrl = entity.videoUrl ?: entity.audioUrl
                    ?: error("Stream URL missing for download task")
                val rawExt = if (entity.requiresTranscodeToMp3) "m4a" else container.extension
                val rawTemp = File(tempDir, "media_stream.$rawExt")

                downloader.downloadFile(
                    taskId = taskId,
                    streamRole = if (container.isAudio) "audio" else "video",
                    url = sourceUrl,
                    destinationFile = rawTemp,
                    maxDesiredConnections = desiredConns,
                    aggressiveSmallFileParallelism = aggressiveParallelism
                ) { snap ->
                    publishProgress(taskId, entity.title, snap.downloadedBytes, snap.totalBytes, snap.speedBytesPerSec, snap.etaSeconds, snap.activeConnections, snap.supportsRange)
                }

                if (entity.requiresTranscodeToMp3) {
                    dao.updateStatus(taskId, DownloadStatus.MERGING.name, null)
                    updateNotification(taskId, entity.title, getString(R.string.status_merging), 99, true)
                    val mp3Out = File(tempDir, "converted.mp3")
                    muxerBridge.convertAudioToMp3(rawTemp, mp3Out).getOrThrow()
                } else {
                    rawTemp
                }
              }
            } catch (ce: CancellationException) {
                throw ce
            } catch (direct: Throwable) {
                // Expired link (403/410), missing headers/cookies, blocked CDN...: let yt-dlp fetch it from the page URL.
                try {
                    downloadViaEngine(entity, tempDir, container)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (engine: Throwable) {
                    throw IllegalStateException(
                        "${direct.message ?: "Download failed"} | fallback: ${engine.message ?: "failed"}"
                    )
                }
            }

            // Keep the task at 99% while the completed private file is copied/published.
            // The final 100% state is written only after the destination is fully committed.
            updateNotification(taskId, entity.title, "Saving to device…", 99, true)
            val saved = mediaStoreSaver.saveToDestination(
                sourceFile = finalTempFile,
                title = entity.title,
                container = container,
                location = com.me.downloader.domain.model.StorageLocation.MEDIA_STORE
            )

            dao.markCompleted(
                id = taskId,
                totalBytes = finalTempFile.length(),
                outputPath = saved.filePath,
                mediaStoreUri = saved.mediaStoreUri
            )
            dao.deleteChunksForTask(taskId)
            tempDir.deleteRecursively()
            DownloadNotificationManager.showCompletionNotification(this, taskId, entity.title, success = true)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val partialPaths = runCatching {
                mediaStoreSaver.saveIncompleteFiles(tempDir, entity.title)
            }.getOrDefault(emptyList())
            val baseError = t.message ?: "Download failed"
            val failureMessage = if (partialPaths.isNotEmpty()) {
                "$baseError | Incomplete data saved: ${partialPaths.joinToString()}"
            } else {
                baseError
            }
            dao.updateStatus(
                id = taskId,
                status = DownloadStatus.FAILED.name,
                errorMessage = failureMessage
            )
            DownloadNotificationManager.showCompletionNotification(this, taskId, entity.title, success = false)
        }
    }

    /** Analyzes a copied link and enqueues it with the user's default quality (no UI needed). */
    private suspend fun quickAdd(rawUrl: String) {
        updateNotification("quick", getString(R.string.app_name), "Analyzing copied link...", 0, true)
        try {
            when (val result = app.container.extractorRepository.analyzeUrl(rawUrl)) {
                is ExtractionResult.Success -> {
                    val settings = settingsRepo.settingsFlow.first()
                    val option = pickOption(result.metadata.streamOptions, settings.defaultQuality)
                    if (app.container.downloadRepository.hasActiveOrQueuedUrl(result.metadata.canonicalUrl)) {
                        showToast("This link is already being downloaded")
                    } else if (option == null) {
                        showToast("No downloadable stream was found for this link")
                        DownloadNotificationManager.showCompletionNotification(
                            this, "quick-${System.currentTimeMillis()}", "No downloadable stream found", success = false
                        )
                    } else {
                        app.container.downloadRepository.enqueueDownload(result.metadata, option)
                        showToast("Download started: ${result.metadata.title.take(50)}")
                    }
                }
                is ExtractionResult.Failure -> {
                    val reason = result.reason
                    val needsSignIn = reason.contains("sign in", ignoreCase = true) ||
                        reason.contains("bot", ignoreCase = true) ||
                        reason.contains("login", ignoreCase = true)
                    showToast(
                        "Could not analyze the link: ${reason.take(90)}" +
                            if (needsSignIn) " (sign in to YouTube from Settings)" else ""
                    )
                    DownloadNotificationManager.showCompletionNotification(
                        this, "quick-${System.currentTimeMillis()}", reason.take(80), success = false
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val message = t.message?.take(90) ?: "Quick download failed"
            showToast(message)
            DownloadNotificationManager.showCompletionNotification(
                this, "quick-${System.currentTimeMillis()}", message, success = false
            )
        }
    }

    /** Visible feedback even when notifications are disabled. */
    private fun showToast(message: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
        }
    }

    /** Best MP4 video at or below the default quality; otherwise the closest available option. */
    private fun pickOption(options: List<StreamOption>, defaultQuality: String): StreamOption? {
        val target = Regex("(\\d{3,4})").find(defaultQuality)?.value?.toIntOrNull() ?: 1080
        val video = options.filter { !it.container.isAudio }
        val preferred = video.filter { it.container == MediaContainer.MP4 }.ifEmpty { video }
        return preferred.filter { it.heightPx in 1..target }.maxByOrNull { it.heightPx }
            ?: preferred.minByOrNull { it.heightPx }
            ?: options.firstOrNull()
    }

    private suspend fun downloadViaEngine(entity: DownloadEntity, tempDir: File, container: MediaContainer): File {
        val taskId = entity.id
        dao.updateStatus(taskId, DownloadStatus.DOWNLOADING.name, null)
        updateNotification(taskId, entity.title, "Downloading with fallback engine…", 0, true)
        val raw = YtDlpFallbackDownloader.download(
            context = applicationContext,
            taskId = taskId,
            pageUrl = entity.url,
            qualityLabel = entity.qualityLabel,
            audioOnly = container.isAudio,
            ffmpegAvailable = muxerBridge.isFfmpegAvailable,
            tempDir = tempDir
        )
        return if (entity.requiresTranscodeToMp3) {
            dao.updateStatus(taskId, DownloadStatus.MERGING.name, null)
            updateNotification(taskId, entity.title, getString(R.string.status_merging), 99, true)
            muxerBridge.convertAudioToMp3(raw, File(tempDir, "converted.mp3")).getOrThrow()
        } else {
            raw
        }
    }

    private suspend fun publishProgress(
        taskId: String,
        title: String,
        downloaded: Long,
        total: Long,
        speed: Long,
        eta: Long,
        connections: Int,
        supportsRange: Boolean
    ) {
        // Do not persist/display 100% until the final destination has been published.
        val visibleDownloaded = if (total > 0L) downloaded.coerceAtMost((total - 1L).coerceAtLeast(0L)) else downloaded
        dao.updateProgress(taskId, visibleDownloaded, total, speed, eta, connections, supportsRange)
        val pct = if (total > 0L) ((visibleDownloaded * 100L) / total).toInt().coerceIn(0, 99) else 0
        val mbSpeed = String.format("%.2f MB/s", speed / (1024.0 * 1024.0))
        updateNotification(taskId, title, "$pct% · $mbSpeed", pct, total <= 0L)
    }

    private fun pauseTask(taskId: String) {
        activeJobs[taskId]?.cancel()
        activeJobs.remove(taskId)
        serviceScope.launch {
            dao.updateStatus(taskId, DownloadStatus.PAUSED.name, null)
            if (activeJobs.isEmpty()) stopSelfSafely()
        }
    }

    private fun cancelTask(taskId: String) {
        activeJobs[taskId]?.cancel()
        activeJobs.remove(taskId)
        serviceScope.launch {
            val entity = dao.getById(taskId)
            dao.updateStatus(taskId, DownloadStatus.CANCELED.name, null)
            dao.deleteChunksForTask(taskId)
            entity?.let { File(it.tempDirPath).deleteRecursively() }
            if (activeJobs.isEmpty()) stopSelfSafely()
        }
    }

    private fun updateNotification(
        taskId: String,
        title: String,
        statusText: String,
        progress: Int,
        indeterminate: Boolean
    ) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(
            DownloadNotificationManager.SUMMARY_NOTIFICATION_ID,
            DownloadNotificationManager.buildProgressNotification(
                context = this,
                taskId = taskId,
                title = title,
                statusText = statusText,
                progressPercent = progress,
                indeterminate = indeterminate
            )
        )
    }

    private fun startForegroundSafely(notification: android.app.Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                DownloadNotificationManager.SUMMARY_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(DownloadNotificationManager.SUMMARY_NOTIFICATION_ID, notification)
        }
    }

    @Synchronized
    private fun acquireWakeLockIfNeeded() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyDownloader::TransferLock").apply {
                setReferenceCounted(false)
            }
        }
        if (wakeLock?.isHeld == false) {
            wakeLock?.acquire()
        }
    }

    @Synchronized
    private fun releaseWakeLock() {
        if (wakeLock?.isHeld == true) {
            runCatching { wakeLock?.release() }
        }
    }

    private fun stopSelfSafely() {
        if (quickAddsInFlight.get() > 0) return
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }
}
