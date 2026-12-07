package com.me.downloader.data.download

import com.me.downloader.data.local.ChunkEntity
import com.me.downloader.data.local.DownloadDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.math.min

data class ProbeResult(
    val contentLength: Long,
    val supportsRange: Boolean,
    val contentType: String?
)

data class DownloadProgressSnapshot(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val etaSeconds: Long,
    val activeConnections: Int,
    val supportsRange: Boolean
)

class MultiConnectionDownloader(
    private val client: OkHttpClient,
    private val dao: DownloadDao? = null
) {

    companion object {
        private const val MIN_CHUNK_SIZE_BYTES = 1L * 1024L * 1024L // 1 MB
        private const val MAX_CONNECTIONS = 8
        private const val TAIL_BYTES_PER_CONNECTION = 2L * 1024L * 1024L
        private const val MIN_RANGE_CHUNK_BYTES = 512L * 1024L // 512 KB, keeps the tail of a download short
        private const val MAX_CHUNK_SIZE_BYTES = 8L * 1024L * 1024L // 8 MB
        private const val INITIAL_BUFFER_BYTES = 64 * 1024
        private const val MAX_BUFFER_BYTES = 256 * 1024
        private const val MIN_BUFFER_BYTES = 32 * 1024
        private const val MAX_RETRIES = 4
    }

    suspend fun probeServer(url: String): ProbeResult = withContext(Dispatchers.IO) {
        var headLength = -1L
        var contentType: String? = null
        runCatching {
            val headReq = Request.Builder().url(url).head().build()
            client.newCall(headReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    headLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    contentType = resp.header("Content-Type")
                }
            }
        }

        // Verify Range support with a real one-byte request; Accept-Ranges alone is not proof.
        val rangeProbe = Request.Builder()
            .url(url)
            .header("Range", "bytes=0-0")
            .get()
            .build()
        client.newCall(rangeProbe).execute().use { resp ->
            val header = resp.header("Content-Range")
            val match = Regex("bytes\\s+0-0/(\\d+)", RegexOption.IGNORE_CASE).matchEntire(header.orEmpty().trim())
            val total = match?.groupValues?.getOrNull(1)?.toLongOrNull() ?: -1L
            val validRange = resp.code == 206 && total > 0L
            ProbeResult(
                contentLength = if (total > 0L) total else headLength,
                supportsRange = validRange,
                contentType = resp.header("Content-Type") ?: contentType
            )
        }
    }

    suspend fun downloadFile(
        taskId: String,
        streamRole: String,
        url: String,
        destinationFile: File,
        maxDesiredConnections: Int = 4,
        baseOffsetBytes: Long = 0L,
        combinedTotalBytesHint: Long = -1L,
        onProgress: suspend (DownloadProgressSnapshot) -> Unit
    ): Long = withContext(Dispatchers.IO) {
        destinationFile.parentFile?.mkdirs()

        val probe = probeServer(url)
        val totalStreamBytes = probe.contentLength
        val effectiveTotal = if (combinedTotalBytesHint > 0L) combinedTotalBytesHint else totalStreamBytes

        val connectionCount = computeDynamicConnections(
            contentLength = totalStreamBytes,
            supportsRange = probe.supportsRange,
            maxDesired = maxDesiredConnections
        )

        if (connectionCount <= 1 || !probe.supportsRange || totalStreamBytes <= 0L) {
            return@withContext downloadSingleStream(
                url = url,
                destinationFile = destinationFile,
                streamTotalBytes = totalStreamBytes,
                supportsRange = probe.supportsRange,
                baseOffsetBytes = baseOffsetBytes,
                effectiveTotalBytes = effectiveTotal,
                onProgress = onProgress
            )
        }

        // Multi-connection HTTP Range download with persisted chunk resume
        val chunks = loadOrInitializeChunks(
            taskId = taskId,
            role = streamRole,
            totalBytes = totalStreamBytes,
            connections = connectionCount,
            destinationFile = destinationFile
        )

        // Pre-allocate file size safely if new
        RandomAccessFile(destinationFile, "rw").use { raf ->
            if (raf.length() != totalStreamBytes) {
                raf.setLength(totalStreamBytes)
            }
        }

        val streamDownloaded = AtomicLong(chunks.sumOf { it.downloadedBytes })
        val speedTrackerStartMs = AtomicLong(System.currentTimeMillis())
        val bytesSinceLastTick = AtomicLong(0L)
        var smoothedSpeed = 0.0
        val pendingChunks = chunks.filter { !it.completed }
        val workerCount = min(connectionCount, pendingChunks.size)
        val activeWorkers = AtomicLong(workerCount.toLong())

        val progressScope = CoroutineScope(coroutineContext + SupervisorJob())
        val progressTicker = progressScope.launch {
            while (isActive) {
                delay(350L)
                val now = System.currentTimeMillis()
                val elapsedMs = (now - speedTrackerStartMs.get()).coerceAtLeast(1L)
                val windowBytes = bytesSinceLastTick.getAndSet(0L)
                speedTrackerStartMs.set(now)

                val instantSpeed = (windowBytes * 1000L) / elapsedMs
                smoothedSpeed = if (smoothedSpeed == 0.0) instantSpeed.toDouble()
                    else (smoothedSpeed * 0.72) + (instantSpeed * 0.28)
                val speed = smoothedSpeed.toLong().coerceAtLeast(0L)
                val currentStreamDone = streamDownloaded.get()
                val totalDone = baseOffsetBytes + currentStreamDone
                val remaining = if (effectiveTotal > totalDone) effectiveTotal - totalDone else 0L
                val eta = if (speed > 0L) remaining / speed else -1L

                onProgress(
                    DownloadProgressSnapshot(
                        downloadedBytes = totalDone,
                        totalBytes = effectiveTotal,
                        speedBytesPerSec = speed,
                        etaSeconds = eta,
                        activeConnections = activeWorkers.get().toInt().coerceAtLeast(1),
                        supportsRange = true
                    )
                )
            }
        }

        var rangeDownloadFailed = false
        try {
            // A failing async child must not cancel this download scope before we can
            // deliberately discard the sparse file and fall back to a single stream.
            supervisorScope {
                // Small chunks are pulled from a shared queue, so every connection stays busy
                // until the very end instead of finishing one by one.
                val queue = java.util.concurrent.ConcurrentLinkedQueue(pendingChunks)
                val jobs = (1..workerCount).map {
                    async {
                        try {
                            while (true) {
                                val chunk = queue.poll() ?: break
                                downloadChunkWithRetry(
                                    taskId = taskId,
                                    role = streamRole,
                                    url = url,
                                    destinationFile = destinationFile,
                                    initialChunk = chunk,
                                    expectedTotalBytes = totalStreamBytes,
                                    onBytesWritten = { delta ->
                                        streamDownloaded.addAndGet(delta)
                                        bytesSinceLastTick.addAndGet(delta)
                                    }
                                )
                            }
                        } finally {
                            activeWorkers.decrementAndGet()
                        }
                    }
                }
                try {
                    jobs.awaitAll()
                } catch (ce: CancellationException) {
                    jobs.forEach { it.cancel() }
                    throw ce
                } catch (ioe: IOException) {
                    jobs.forEach { it.cancel() }
                    // Some CDNs advertise byte ranges but stop honoring them mid-transfer.
                    // Never keep a sparse/partially assembled file: restart as one safe stream.
                    rangeDownloadFailed = true
                } catch (t: Throwable) {
                    jobs.forEach { it.cancel() }
                    throw t
                }
            }
        } finally {
            progressTicker.cancel()
        }

        if (rangeDownloadFailed) {
            dao?.deleteChunksForRole(taskId, streamRole)
            destinationFile.delete()
            return@withContext downloadSingleStream(
                url = url,
                destinationFile = destinationFile,
                streamTotalBytes = totalStreamBytes,
                supportsRange = false,
                baseOffsetBytes = baseOffsetBytes,
                effectiveTotalBytes = effectiveTotal,
                onProgress = onProgress
            )
        }

        verifyDownloadedFile(destinationFile, totalStreamBytes)
        totalStreamBytes
    }

    private suspend fun downloadSingleStream(
        url: String,
        destinationFile: File,
        streamTotalBytes: Long,
        supportsRange: Boolean,
        baseOffsetBytes: Long,
        effectiveTotalBytes: Long,
        onProgress: suspend (DownloadProgressSnapshot) -> Unit
    ): Long = withContext(Dispatchers.IO) {
        var existingBytes = if (supportsRange && destinationFile.exists()) destinationFile.length() else 0L
        if (streamTotalBytes > 0L && existingBytes >= streamTotalBytes && destinationFile.exists()) {
            verifyDownloadedFile(destinationFile, streamTotalBytes)
            return@withContext streamTotalBytes
        }

        var attempt = 0
        while (true) {
            try {
                val requestBuilder = Request.Builder().url(url)
                if (supportsRange && existingBytes > 0L) {
                    requestBuilder.header("Range", "bytes=$existingBytes-")
                } else {
                    existingBytes = 0L
                }

                client.newCall(requestBuilder.build()).execute().use { resp ->
                    if (resp.code != 200 && resp.code != 206) {
                        throw IOException("HTTP ${resp.code}: ${resp.message}")
                    }
                    val body = resp.body ?: throw IOException("Empty response body")
                    val append = resp.code == 206 && existingBytes > 0L
                    if (append) {
                        val contentRange = resp.header("Content-Range").orEmpty()
                        val expectedPrefix = "bytes $existingBytes-"
                        if (!contentRange.startsWith(expectedPrefix)) {
                            throw IOException("Invalid Content-Range for resume: $contentRange")
                        }
                        val responseTotal = parseTotalFromContentRange(contentRange)
                        if (streamTotalBytes > 0L && responseTotal != streamTotalBytes) {
                            throw IOException("Remote file size changed while resuming")
                        }
                    } else if (resp.code == 200) {
                        // The server ignored Range. Restart from byte zero; never append a full body.
                        existingBytes = 0L
                    }

                    RandomAccessFile(destinationFile, "rw").use { raf ->
                        if (append) raf.seek(existingBytes) else raf.setLength(0L)

                        val input = body.byteStream()
                        var bufferSize = INITIAL_BUFFER_BYTES
                        var buffer = ByteArray(bufferSize)
                        var totalRead = existingBytes
                        var lastTickMs = System.currentTimeMillis()
                        var windowBytes = 0L
                        var smoothedSpeed = 0.0

                        while (coroutineContext.isActive) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            raf.write(buffer, 0, read)
                            totalRead += read
                            existingBytes = totalRead
                            windowBytes += read

                            val now = System.currentTimeMillis()
                            val elapsed = now - lastTickMs
                            if (elapsed >= 350L) {
                                val instantSpeed = (windowBytes * 1000L) / elapsed.coerceAtLeast(1L)
                                smoothedSpeed = if (smoothedSpeed == 0.0) instantSpeed.toDouble()
                                    else (smoothedSpeed * 0.75) + (instantSpeed * 0.25)
                                val speed = smoothedSpeed.toLong().coerceAtLeast(0L)
                                val adapted = adaptBufferSize(speed, bufferSize)
                                if (adapted != bufferSize) {
                                    bufferSize = adapted
                                    buffer = ByteArray(bufferSize)
                                }
                                lastTickMs = now
                                windowBytes = 0L
                                val totalDone = baseOffsetBytes + totalRead
                                val remaining = if (effectiveTotalBytes > totalDone) effectiveTotalBytes - totalDone else 0L
                                val eta = if (speed > 0L) remaining / speed else -1L
                                onProgress(
                                    DownloadProgressSnapshot(
                                        downloadedBytes = totalDone,
                                        totalBytes = effectiveTotalBytes,
                                        speedBytesPerSec = speed,
                                        etaSeconds = eta,
                                        activeConnections = 1,
                                        supportsRange = supportsRange
                                    )
                                )
                            }
                        }

                        if (!coroutineContext.isActive) throw CancellationException("Download paused or canceled")
                        verifyDownloadedFile(destinationFile, streamTotalBytes)
                        return@withContext totalRead
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (ioe: IOException) {
                attempt++
                if (attempt > MAX_RETRIES) throw ioe
                delay(backoffDelayMs(attempt))
            }
        }
        @Suppress("UNREACHABLE_CODE")
        0L
    }

    private suspend fun downloadChunkWithRetry(
        taskId: String,
        role: String,
        url: String,
        destinationFile: File,
        initialChunk: ChunkEntity,
        expectedTotalBytes: Long,
        onBytesWritten: (Long) -> Unit
    ) {
        var chunk = initialChunk
        var attempt = 0

        while (coroutineContext.isActive) {
            val currentStart = chunk.startByte + chunk.downloadedBytes
            if (currentStart > chunk.endByte) {
                dao?.updateChunkProgress(taskId, role, chunk.chunkIndex, chunk.downloadedBytes, true)
                return
            }

            try {
                val request = Request.Builder()
                    .url(url)
                    .header("Range", "bytes=$currentStart-${chunk.endByte}")
                    .build()

                client.newCall(request).execute().use { resp ->
                    if (resp.code != 206) {
                        throw IOException("Server did not honor Range request (HTTP ${resp.code}); refusing unsafe chunk write")
                    }
                    val expectedRange = "bytes $currentStart-${chunk.endByte}/"
                    val actualRange = resp.header("Content-Range") ?: ""
                    if (!actualRange.startsWith(expectedRange)) {
                        throw IOException("Invalid Content-Range: expected $expectedRange but received $actualRange")
                    }
                    val responseTotal = parseTotalFromContentRange(actualRange)
                    if (responseTotal == null || responseTotal != expectedTotalBytes) {
                        throw IOException("Remote file size changed or Content-Range is invalid: $actualRange")
                    }
                    val body = resp.body ?: throw IOException("Empty chunk body")
                    val expectedBodyBytes = chunk.endByte - currentStart + 1L
                    if (body.contentLength() >= 0L && body.contentLength() != expectedBodyBytes) {
                        throw IOException("Invalid range body length: expected $expectedBodyBytes bytes")
                    }
                    val input = body.byteStream()

                    RandomAccessFile(destinationFile, "rw").use { raf ->
                        raf.seek(currentStart)
                        var bufferSize = INITIAL_BUFFER_BYTES
                        var buffer = ByteArray(bufferSize)
                        var chunkWritten = chunk.downloadedBytes
                        var lastPersistBytes = chunkWritten
                        var lastAdaptMs = System.currentTimeMillis()
                        var bytesInWindow = 0L

                        while (coroutineContext.isActive) {
                            val expectedRemaining = (chunk.endByte - (chunk.startByte + chunkWritten)) + 1L
                            if (expectedRemaining <= 0L) break

                            val toRead = min(buffer.size.toLong(), expectedRemaining).toInt()
                            val read = input.read(buffer, 0, toRead)
                            if (read == -1) break

                            raf.write(buffer, 0, read)
                            chunkWritten += read
                            bytesInWindow += read
                            onBytesWritten(read.toLong())

                            // Persist chunk progress every 256 KB so resume survives abrupt kills
                            if (chunkWritten - lastPersistBytes >= 262_144L) {
                                lastPersistBytes = chunkWritten
                                chunk = chunk.copy(downloadedBytes = chunkWritten)
                                dao?.updateChunkProgress(taskId, role, chunk.chunkIndex, chunkWritten, false)

                                val now = System.currentTimeMillis()
                                val dt = (now - lastAdaptMs).coerceAtLeast(1L)
                                val rate = (bytesInWindow * 1000L) / dt
                                val nextBuffer = adaptBufferSize(rate, bufferSize)
                                if (nextBuffer != bufferSize) {
                                    bufferSize = nextBuffer
                                    buffer = ByteArray(bufferSize)
                                }
                                lastAdaptMs = now
                                bytesInWindow = 0L
                            }
                        }

                        val isDone = (chunk.startByte + chunkWritten) > chunk.endByte
                        chunk = chunk.copy(downloadedBytes = chunkWritten, completed = isDone)
                        dao?.updateChunkProgress(taskId, role, chunk.chunkIndex, chunkWritten, isDone)

                        if (!coroutineContext.isActive) throw CancellationException("Chunk paused/canceled")
                        if (!isDone) throw IOException("Premature EOF on chunk ${chunk.chunkIndex}")
                        return
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (ioe: IOException) {
                attempt++
                if (attempt > MAX_RETRIES) throw ioe
                delay(backoffDelayMs(attempt))
            }
        }
    }

    private suspend fun loadOrInitializeChunks(
        taskId: String,
        role: String,
        totalBytes: Long,
        connections: Int,
        destinationFile: File
    ): List<ChunkEntity> {
        val existing = dao?.getChunks(taskId, role).orEmpty()
        val layout = buildChunkLayout(totalBytes, connections)
        val layoutMatches = existing.size == layout.size && existing.sortedBy { it.chunkIndex }.all { chunk ->
            val expected = layout.getOrNull(chunk.chunkIndex)
            expected != null && chunk.startByte == expected.first && chunk.endByte == expected.second &&
                chunk.downloadedBytes in 0L..(chunk.endByte - chunk.startByte + 1L)
        }
        if (layoutMatches && destinationFile.exists() && destinationFile.length() == totalBytes) {
            return existing.sortedBy { it.chunkIndex }
        }

        dao?.deleteChunksForRole(taskId, role)
        val created = layout.mapIndexed { index, range ->
            ChunkEntity(
                taskId = taskId,
                streamRole = role,
                chunkIndex = index,
                startByte = range.first,
                endByte = range.second,
                downloadedBytes = 0L,
                completed = false
            )
        }
        dao?.upsertChunks(created)
        return created
    }

    /**
     * Large ranges first (fewer requests, less per-request latency), then small ranges at the end
     * so all connections keep working until the last moment. Every range stays below the ~10 MB
     * size above which googlevideo throttles a request.
     */
    private fun buildChunkLayout(totalBytes: Long, connections: Int): List<Pair<Long, Long>> {
        val tailBytes = min(totalBytes / 2, connections * TAIL_BYTES_PER_CONNECTION)
        val headBytes = totalBytes - tailBytes
        val headChunk = (totalBytes / (connections * 3L)).coerceIn(MIN_CHUNK_SIZE_BYTES, MAX_CHUNK_SIZE_BYTES)
        val layout = ArrayList<Pair<Long, Long>>()
        var start = 0L
        while (start < totalBytes) {
            val size = if (start < headBytes) headChunk else MIN_RANGE_CHUNK_BYTES
            val end = min(start + size, totalBytes) - 1L
            layout.add(start to end)
            start = end + 1L
        }
        return layout
    }

    private fun computeDynamicConnections(
        contentLength: Long,
        supportsRange: Boolean,
        maxDesired: Int
    ): Int {
        if (!supportsRange || contentLength < MIN_CHUNK_SIZE_BYTES * 2) return 1
        val bySize = (contentLength / (1L * 1024L * 1024L)).toInt().coerceIn(2, MAX_CONNECTIONS)
        return min(bySize, maxDesired.coerceIn(1, MAX_CONNECTIONS))
    }

    private fun adaptBufferSize(bytesPerSec: Long, currentSize: Int): Int {
        return when {
            bytesPerSec > 8L * 1024L * 1024L -> MAX_BUFFER_BYTES
            bytesPerSec > 2L * 1024L * 1024L -> 128 * 1024
            bytesPerSec in 1L..(250L * 1024L) -> MIN_BUFFER_BYTES
            else -> currentSize
        }
    }

    private fun backoffDelayMs(attempt: Int): Long {
        val base = 750L * (1L shl (attempt - 1))
        return min(base, 8_000L)
    }

    private fun verifyDownloadedFile(file: File, expectedLength: Long) {
        if (!file.exists() || file.length() == 0L) {
            throw IOException("Integrity check failed: output file missing or empty")
        }
        if (expectedLength > 0L && file.length() != expectedLength) {
            throw IOException(
                "Integrity check failed: expected $expectedLength bytes but got ${file.length()} bytes"
            )
        }
    }

    private fun parseTotalFromContentRange(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val totalPart = header.substringAfter("/", "").trim()
        return totalPart.toLongOrNull()
    }
}
