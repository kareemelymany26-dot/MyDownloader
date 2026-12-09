package com.me.downloader.data.download

import com.me.downloader.data.local.DownloadDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil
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

/**
 * Adaptive HTTP downloader for direct media URLs.
 *
 * - 128 KiB blocks are claimed lazily from the middle of the largest free gap.
 * - Workers can race on already-busy blocks near the end of a download.
 * - HTTP 206 and Content-Range are validated before any block is committed.
 * - Progress is based on useful completed bytes, not duplicated network bytes.
 * - Data is written to a private .part file and atomically renamed only at 100%.
 * - A compact sidecar bitmap allows resume without hashing multi-gigabyte files.
 */
class MultiConnectionDownloader(
    private val client: OkHttpClient,
    private val dao: DownloadDao? = null
) {
    companion object {
        private const val BLOCK_SIZE = 128 * 1024
        private const val MAX_BLOCKS_PER_REQUEST = 64 // 8 MiB per HTTP range
        private const val MAX_CONNECTIONS = 13
        private const val MIN_MULTI_CONNECTION_SIZE = 2L * 1024L * 1024L
        private const val MAX_RETRIES = 4
        private const val STATE_MAGIC = 0x46444C31 // FDL1
        private const val STATE_VERSION = 1
        private const val STATE_SAVE_INTERVAL_MS = 5_000L
        private const val REPORT_INTERVAL_MS = 500L
        private const val FREE: Byte = 0
        private const val BUSY: Byte = 1
        private const val DONE: Byte = 2
        private val CONTENT_RANGE = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)
    }

    suspend fun probeServer(url: String): ProbeResult = withContext(Dispatchers.IO) {
        var headLength = -1L
        var headType: String? = null
        runCatching {
            client.newCall(Request.Builder().url(url).head().build()).execute().use { response ->
                if (response.isSuccessful) {
                    headLength = response.header("Content-Length")?.toLongOrNull() ?: -1L
                    headType = response.header("Content-Type")
                }
            }
        }

        client.newCall(
            Request.Builder().url(url).header("Range", "bytes=0-0").get().build()
        ).execute().use { response ->
            val match = CONTENT_RANGE.matchEntire(response.header("Content-Range").orEmpty().trim())
            val start = match?.groupValues?.getOrNull(1)?.toLongOrNull()
            val end = match?.groupValues?.getOrNull(2)?.toLongOrNull()
            val total = match?.groupValues?.getOrNull(3)?.toLongOrNull() ?: -1L
            val supported = response.code == 206 && start == 0L && end == 0L && total > 0L
            ProbeResult(
                contentLength = if (supported) total else headLength,
                supportsRange = supported,
                contentType = response.header("Content-Type") ?: headType
            )
        }
    }

    suspend fun downloadFile(
        taskId: String,
        streamRole: String,
        url: String,
        destinationFile: File,
        maxDesiredConnections: Int = 13,
        baseOffsetBytes: Long = 0L,
        combinedTotalBytesHint: Long = -1L,
        aggressiveSmallFileParallelism: Boolean = false,
        onProgress: suspend (DownloadProgressSnapshot) -> Unit
    ): Long = withContext(Dispatchers.IO) {
        destinationFile.parentFile?.mkdirs()
        val probe = probeServer(url)
        val totalBytes = probe.contentLength
        val effectiveTotal = if (combinedTotalBytesHint > 0L) combinedTotalBytesHint else totalBytes
        val identity = buildIdentity(taskId, streamRole, url, totalBytes)
        val markerFile = File(destinationFile.parentFile, destinationFile.name + ".complete")

        if (isCompletedOutput(destinationFile, markerFile, identity, totalBytes)) {
            val completedLength = destinationFile.length()
            onProgress(
                DownloadProgressSnapshot(
                    downloadedBytes = baseOffsetBytes + completedLength,
                    totalBytes = effectiveTotal,
                    speedBytesPerSec = 0L,
                    etaSeconds = 0L,
                    activeConnections = 0,
                    supportsRange = probe.supportsRange
                )
            )
            return@withContext completedLength
        }

        // A legacy version wrote directly to the destination and preallocated sparse files.
        // Without our completion marker such a file is not safe to trust.
        if (destinationFile.exists()) destinationFile.delete()
        markerFile.delete()

        val workers = computeDynamicConnections(
            totalBytes,
            probe.supportsRange,
            maxDesiredConnections,
            aggressiveSmallFileParallelism
        )
        if (workers <= 1 || !probe.supportsRange || totalBytes <= 0L) {
            return@withContext downloadSingleStream(
                url = url,
                destinationFile = destinationFile,
                totalBytes = totalBytes,
                supportsRange = probe.supportsRange,
                identity = identity,
                baseOffsetBytes = baseOffsetBytes,
                effectiveTotalBytes = effectiveTotal,
                onProgress = onProgress
            )
        }

        // The new sidecar state is authoritative. Remove obsolete Room chunk rows from older builds.
        dao?.deleteChunksForRole(taskId, streamRole)
        try {
            downloadWithAdaptiveRanges(
                taskId = taskId,
                role = streamRole,
                url = url,
                destinationFile = destinationFile,
                totalBytes = totalBytes,
                workers = workers,
                identity = identity,
                markerFile = markerFile,
                baseOffsetBytes = baseOffsetBytes,
                effectiveTotalBytes = effectiveTotal,
                onProgress = onProgress
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (rangeFailure: IOException) {
            // Some CDNs pass the one-byte probe but reject or alter later Range requests.
            // Preserve the adaptive data for possible recovery, then restart as one ordinary GET.
            val adaptivePart = File(destinationFile.parentFile, destinationFile.name + ".part")
            val adaptiveState = File(destinationFile.parentFile, destinationFile.name + ".part.state")
            // Preserve already completed range data before switching to the single-stream fallback.
            // The service can publish the verified contiguous prefix if the fallback also fails.
            if (adaptivePart.exists()) {
                val preservedPart = File(destinationFile.parentFile, destinationFile.name + ".range.partial")
                if (preservedPart.exists()) preservedPart.delete()
                adaptivePart.renameTo(preservedPart)
            }
            if (adaptiveState.exists()) {
                val preservedState = File(destinationFile.parentFile, destinationFile.name + ".range.partial.state")
                if (preservedState.exists()) preservedState.delete()
                adaptiveState.renameTo(preservedState)
            }
            File(destinationFile.parentFile, destinationFile.name + ".part.state.tmp").delete()
            destinationFile.delete()
            markerFile.delete()
            dao?.deleteChunksForRole(taskId, streamRole)

            downloadSingleStream(
                url = url,
                destinationFile = destinationFile,
                totalBytes = totalBytes,
                supportsRange = false,
                identity = identity,
                baseOffsetBytes = baseOffsetBytes,
                effectiveTotalBytes = effectiveTotal,
                onProgress = onProgress
            )
        }
    }

    private suspend fun downloadWithAdaptiveRanges(
        taskId: String,
        role: String,
        url: String,
        destinationFile: File,
        totalBytes: Long,
        workers: Int,
        identity: String,
        markerFile: File,
        baseOffsetBytes: Long,
        effectiveTotalBytes: Long,
        onProgress: suspend (DownloadProgressSnapshot) -> Unit
    ): Long = coroutineScope {
        val partFile = File(destinationFile.parentFile, destinationFile.name + ".part")
        val stateFile = File(destinationFile.parentFile, destinationFile.name + ".part.state")
        val blockCount = ((totalBytes + BLOCK_SIZE - 1L) / BLOCK_SIZE).toInt()
        val states = loadState(stateFile, partFile, identity, totalBytes, blockCount)
            ?: ByteArray(blockCount) { FREE }
        val owners = IntArray(blockCount)
        val busy = HashSet<Int>()
        val lock = Any()
        var remainingBlocks = states.count { it != DONE }
        val usefulBytes = AtomicLong(sumCompletedBytes(states, totalBytes))
        val networkActive = AtomicInteger(0)
        val speedBytes = AtomicLong(0L)
        val lastTick = AtomicLong(System.currentTimeMillis())
        val smoothedSpeed = AtomicLong(0L)

        RandomAccessFile(partFile, "rw").use { raf ->
            if (raf.length() != totalBytes) raf.setLength(totalBytes)
            val channel = raf.channel

            fun pickFreeLocked(): Int? {
                var bestStart = -1
                var bestLength = 0
                var i = 0
                while (i < blockCount) {
                    if (states[i] != FREE) {
                        i++
                        continue
                    }
                    val start = i
                    while (i < blockCount && states[i] == FREE) i++
                    val length = i - start
                    if (length > bestLength) {
                        bestStart = start
                        bestLength = length
                    }
                }
                if (bestStart < 0) return null
                return bestStart + if (bestLength > 2) bestLength / 2 else 0
            }

            fun pickRaceLocked(): Int? {
                if (busy.isEmpty()) return null
                val minOwners = busy.minOfOrNull { owners[it] } ?: return null
                val candidates = busy.filter { states[it] == BUSY && owners[it] == minOwners }
                return candidates.randomOrNull()
            }

            fun claimLocked(index: Int) {
                if (states[index] == FREE) states[index] = BUSY
                owners[index]++
                busy.add(index)
            }

            fun releaseLocked(index: Int) {
                owners[index] = (owners[index] - 1).coerceAtLeast(0)
                if (owners[index] == 0) {
                    busy.remove(index)
                    if (states[index] == BUSY) states[index] = FREE
                }
            }

            fun writeBlockIfFirst(index: Int, bytes: ByteArray, length: Int): Boolean = synchronized(lock) {
                if (states[index] == DONE) return@synchronized false
                val buffer = ByteBuffer.wrap(bytes, 0, length)
                var position = index.toLong() * BLOCK_SIZE
                while (buffer.hasRemaining()) {
                    val written = channel.write(buffer, position)
                    if (written <= 0) throw IOException("Unable to write downloaded block")
                    position += written
                }
                states[index] = DONE
                remainingBlocks--
                usefulBytes.addAndGet(length.toLong())
                speedBytes.addAndGet(length.toLong())
                true
            }

            suspend fun fetchFrom(firstBlock: Int) {
                val firstByte = firstBlock.toLong() * BLOCK_SIZE
                val lastBlockExclusive = min(blockCount.toLong(), firstBlock.toLong() + MAX_BLOCKS_PER_REQUEST).toInt()
                val requestedEnd = min(totalBytes, lastBlockExclusive.toLong() * BLOCK_SIZE) - 1L
                val request = Request.Builder()
                    .url(url)
                    .header("Range", "bytes=$firstByte-$requestedEnd")
                    .get()
                    .build()

                var heldBlock = firstBlock
                networkActive.incrementAndGet()
                try {
                    client.newCall(request).execute().use { response ->
                        if (response.code != 206) {
                            throw IOException("Range request rejected: HTTP ${response.code}; expected 206")
                        }
                        val range = CONTENT_RANGE.matchEntire(response.header("Content-Range").orEmpty().trim())
                            ?: throw IOException("Missing or malformed Content-Range")
                        val rangeStart = range.groupValues[1].toLong()
                        val rangeEnd = range.groupValues[2].toLong()
                        val rangeTotal = range.groupValues[3].toLong()
                        if (rangeStart != firstByte || rangeEnd != requestedEnd || rangeTotal != totalBytes) {
                            throw IOException("Incorrect Content-Range returned by server")
                        }
                        val body = response.body ?: throw IOException("Empty range response")
                        val expectedResponseBytes = requestedEnd - firstByte + 1L
                        if (body.contentLength() >= 0L && body.contentLength() != expectedResponseBytes) {
                            throw IOException("Range Content-Length mismatch")
                        }
                        val input = BufferedInputStream(body.byteStream(), 64 * 1024)
                        var current = firstBlock
                        while (current < lastBlockExclusive) {
                            coroutineContext.ensureActive()
                            val blockStart = current.toLong() * BLOCK_SIZE
                            val blockLength = min(BLOCK_SIZE.toLong(), totalBytes - blockStart).toInt()
                            val blockBuffer = ByteArray(blockLength)
                            readExactly(input, blockBuffer)

                            // First response to finish a block commits it; racers discard their copy.
                            writeBlockIfFirst(current, blockBuffer, blockLength)
                            synchronized(lock) { releaseLocked(current) }
                            heldBlock = -1

                            val next = current + 1
                            if (next >= lastBlockExclusive) break
                            val claimed = synchronized(lock) {
                                if (states[next] == FREE) {
                                    claimLocked(next)
                                    true
                                } else false
                            }
                            if (!claimed) break
                            heldBlock = next
                            current = next
                        }
                    }
                } finally {
                    if (heldBlock >= 0) synchronized(lock) { releaseLocked(heldBlock) }
                    networkActive.decrementAndGet()
                }
            }

            val stateSaver = launch {
                while (isActive) {
                    delay(STATE_SAVE_INTERVAL_MS)
                    synchronized(lock) {
                        channel.force(false)
                        saveStateAtomically(stateFile, identity, totalBytes, states, lock)
                    }
                }
            }
            val reporter = launch {
                while (isActive) {
                    delay(REPORT_INTERVAL_MS)
                    val now = System.currentTimeMillis()
                    val elapsed = (now - lastTick.getAndSet(now)).coerceAtLeast(1L)
                    val instant = speedBytes.getAndSet(0L) * 1000L / elapsed
                    val old = smoothedSpeed.get()
                    val next = if (old == 0L) instant else (old * 72L + instant * 28L) / 100L
                    smoothedSpeed.set(next)
                    val done = usefulBytes.get()
                    val totalDone = baseOffsetBytes + done
                    val remaining = (effectiveTotalBytes - totalDone).coerceAtLeast(0L)
                    onProgress(
                        DownloadProgressSnapshot(
                            downloadedBytes = totalDone,
                            totalBytes = effectiveTotalBytes,
                            speedBytesPerSec = next,
                            etaSeconds = if (next > 0L) remaining / next else -1L,
                            activeConnections = networkActive.get(),
                            supportsRange = true
                        )
                    )
                }
            }

            try {
                val jobs = (0 until workers).map {
                    async {
                        var consecutiveFailures = 0
                        while (coroutineContext.isActive) {
                            val block = synchronized(lock) {
                                if (remainingBlocks <= 0) return@async
                                val selected = pickFreeLocked() ?: pickRaceLocked() ?: return@async
                                claimLocked(selected)
                                selected
                            }
                            try {
                                fetchFrom(block)
                                consecutiveFailures = 0
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (ioe: IOException) {
                                consecutiveFailures++
                                if (consecutiveFailures > MAX_RETRIES) throw ioe
                                delay(backoffDelayMs(consecutiveFailures))
                            }
                        }
                    }
                }
                jobs.awaitAll()
            } finally {
                reporter.cancelAndJoin()
                stateSaver.cancelAndJoin()
                synchronized(lock) {
                    channel.force(false)
                    saveStateAtomically(stateFile, identity, totalBytes, states, lock)
                }
            }
        }

        val completed = synchronized(lock) { remainingBlocks == 0 && states.all { it == DONE } }
        if (!completed || !partFile.exists() || partFile.length() != totalBytes) {
            throw IOException("Download incomplete: not all blocks reached 100%")
        }

        finalizePartFile(partFile, destinationFile, markerFile, identity, totalBytes)
        stateFile.delete()
        dao?.deleteChunksForRole(taskId, role)
        onProgress(
            DownloadProgressSnapshot(
                downloadedBytes = baseOffsetBytes + totalBytes,
                totalBytes = effectiveTotalBytes,
                speedBytesPerSec = 0L,
                etaSeconds = 0L,
                activeConnections = 0,
                supportsRange = true
            )
        )
        totalBytes
    }

    private suspend fun downloadSingleStream(
        url: String,
        destinationFile: File,
        totalBytes: Long,
        supportsRange: Boolean,
        identity: String,
        baseOffsetBytes: Long,
        effectiveTotalBytes: Long,
        onProgress: suspend (DownloadProgressSnapshot) -> Unit
    ): Long = withContext(Dispatchers.IO) {
        val partFile = File(destinationFile.parentFile, destinationFile.name + ".part")
        var attempt = 0
        var existingBytes = if (supportsRange && partFile.exists()) partFile.length() else 0L
        if (!supportsRange && partFile.exists()) partFile.delete()

        while (true) {
            try {
                val requestBuilder = Request.Builder().url(url).get()
                if (supportsRange && existingBytes > 0L) {
                    requestBuilder.header("Range", "bytes=$existingBytes-")
                }
                client.newCall(requestBuilder.build()).execute().use { response ->
                    val body = response.body ?: throw IOException("Empty response body")
                    val append: Boolean
                    if (existingBytes > 0L && response.code == 206) {
                        val range = CONTENT_RANGE.matchEntire(response.header("Content-Range").orEmpty().trim())
                            ?: throw IOException("Malformed Content-Range while resuming")
                        val rangeStart = range.groupValues[1].toLong()
                        val rangeEnd = range.groupValues[2].toLong()
                        val rangeTotal = range.groupValues[3].toLong()
                        if (rangeStart != existingBytes || (totalBytes > 0L && rangeTotal != totalBytes) ||
                            (totalBytes > 0L && rangeEnd != totalBytes - 1L)) {
                            throw IOException("Resume Content-Range does not match requested remainder")
                        }
                        append = true
                    } else if (response.code == 200) {
                        // Server ignored Range: safely restart from byte zero.
                        existingBytes = 0L
                        append = false
                    } else if (response.code == 206) {
                        val range = CONTENT_RANGE.matchEntire(response.header("Content-Range").orEmpty().trim())
                            ?: throw IOException("Malformed Content-Range")
                        if (range.groupValues[1].toLong() != 0L ||
                            (totalBytes > 0L && range.groupValues[3].toLong() != totalBytes)) {
                            throw IOException("Unexpected initial range response")
                        }
                        append = false
                    } else {
                        throw IOException("HTTP ${response.code}: ${response.message}")
                    }

                    RandomAccessFile(partFile, "rw").use { raf ->
                        if (append) raf.seek(existingBytes) else raf.setLength(0L)
                        var totalRead = if (append) existingBytes else 0L
                        val input = BufferedInputStream(body.byteStream(), 128 * 1024)
                        val buffer = ByteArray(128 * 1024)
                        var lastReport = System.currentTimeMillis()
                        var windowBytes = 0L
                        var smooth = 0.0
                        while (coroutineContext.isActive) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (totalBytes > 0L && totalRead + read > totalBytes) {
                                throw IOException("Server sent more bytes than expected")
                            }
                            raf.write(buffer, 0, read)
                            totalRead += read
                            existingBytes = totalRead
                            windowBytes += read
                            val now = System.currentTimeMillis()
                            if (now - lastReport >= REPORT_INTERVAL_MS) {
                                val instant = windowBytes * 1000L / (now - lastReport).coerceAtLeast(1L)
                                smooth = if (smooth == 0.0) instant.toDouble() else smooth * 0.72 + instant * 0.28
                                val speed = smooth.toLong().coerceAtLeast(0L)
                                val absoluteDone = baseOffsetBytes + totalRead
                                val remaining = (effectiveTotalBytes - absoluteDone).coerceAtLeast(0L)
                                onProgress(
                                    DownloadProgressSnapshot(
                                        downloadedBytes = absoluteDone,
                                        totalBytes = effectiveTotalBytes,
                                        speedBytesPerSec = speed,
                                        etaSeconds = if (speed > 0L) remaining / speed else -1L,
                                        activeConnections = 1,
                                        supportsRange = supportsRange
                                    )
                                )
                                lastReport = now
                                windowBytes = 0L
                            }
                        }
                        coroutineContext.ensureActive()
                        if (totalBytes > 0L && totalRead != totalBytes) {
                            throw EOFException("Incomplete download: expected $totalBytes bytes, received $totalRead")
                        }
                        raf.fd.sync()
                        val finalLength = raf.length()
                        if (finalLength <= 0L || (totalBytes > 0L && finalLength != totalBytes)) {
                            throw IOException("Downloaded file length does not match expected size")
                        }
                        finalizePartFile(partFile, destinationFile, File(destinationFile.parentFile, destinationFile.name + ".complete"), identity, finalLength)
                        onProgress(
                            DownloadProgressSnapshot(
                                downloadedBytes = baseOffsetBytes + finalLength,
                                totalBytes = effectiveTotalBytes,
                                speedBytesPerSec = 0L,
                                etaSeconds = 0L,
                                activeConnections = 0,
                                supportsRange = supportsRange
                            )
                        )
                        return@withContext finalLength
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (ioe: IOException) {
                attempt++
                if (attempt > MAX_RETRIES) throw ioe
                if (supportsRange && partFile.exists()) {
                    existingBytes = partFile.length()
                } else {
                    existingBytes = 0L
                    partFile.delete()
                }
                delay(backoffDelayMs(attempt))
            }
        }
        @Suppress("UNREACHABLE_CODE")
        0L
    }

    private fun loadState(
        stateFile: File,
        partFile: File,
        identity: String,
        totalBytes: Long,
        blockCount: Int
    ): ByteArray? {
        if (!stateFile.exists() || !partFile.exists() || partFile.length() != totalBytes) {
            stateFile.delete()
            partFile.delete()
            return null
        }
        return runCatching {
            DataInputStream(BufferedInputStream(FileInputStream(stateFile))).use { input ->
                if (input.readInt() != STATE_MAGIC) return@use null
                if (input.readInt() != STATE_VERSION) return@use null
                if (input.readLong() != totalBytes) return@use null
                if (input.readInt() != BLOCK_SIZE) return@use null
                if (input.readUTF() != identity) return@use null
                if (input.readInt() != blockCount) return@use null
                ByteArray(blockCount) { if (input.readBoolean()) DONE else FREE }
            }
        }.getOrNull() ?: run {
            stateFile.delete()
            partFile.delete()
            null
        }
    }

    private fun saveStateAtomically(
        stateFile: File,
        identity: String,
        totalBytes: Long,
        states: ByteArray,
        lock: Any
    ) {
        val snapshot = synchronized(lock) { states.copyOf() }
        val temp = File(stateFile.parentFile, stateFile.name + ".tmp")
        try {
            FileOutputStream(temp).use { fos ->
                DataOutputStream(BufferedOutputStream(fos)).use { output ->
                    output.writeInt(STATE_MAGIC)
                    output.writeInt(STATE_VERSION)
                    output.writeLong(totalBytes)
                    output.writeInt(BLOCK_SIZE)
                    output.writeUTF(identity)
                    output.writeInt(snapshot.size)
                    snapshot.forEach { output.writeBoolean(it == DONE) }
                    output.flush()
                    fos.fd.sync()
                }
            }
            if (stateFile.exists() && !stateFile.delete()) throw IOException("Cannot replace resume state")
            if (!temp.renameTo(stateFile)) throw IOException("Cannot commit resume state")
        } finally {
            temp.delete()
        }
    }

    private fun finalizePartFile(
        partFile: File,
        destinationFile: File,
        markerFile: File,
        identity: String,
        expectedLength: Long
    ) {
        if (!partFile.exists() || partFile.length() != expectedLength || expectedLength <= 0L) {
            throw IOException("Refusing to publish an incomplete file")
        }
        destinationFile.parentFile?.mkdirs()
        if (destinationFile.exists() && !destinationFile.delete()) {
            throw IOException("Cannot replace destination file")
        }
        // Same-directory rename is atomic on Android/Linux filesystems.
        if (!partFile.renameTo(destinationFile)) {
            throw IOException("Atomic finalization failed; completed .part file was retained")
        }
        val markerTemp = File(markerFile.parentFile, markerFile.name + ".tmp")
        FileOutputStream(markerTemp).use { stream ->
            stream.write("$identity\n$expectedLength\n".toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        if (markerFile.exists()) markerFile.delete()
        if (!markerTemp.renameTo(markerFile)) {
            markerTemp.delete()
            // The media bytes are complete, but without a marker the next run will safely re-download.
        }
    }

    private fun isCompletedOutput(file: File, marker: File, identity: String, expectedLength: Long): Boolean {
        if (!file.exists() || !marker.exists() || expectedLength <= 0L || file.length() != expectedLength) return false
        val expected = "$identity\n$expectedLength\n"
        return runCatching { marker.readText(Charsets.UTF_8) == expected }.getOrDefault(false)
    }

    private fun computeDynamicConnections(
        length: Long,
        supportsRange: Boolean,
        maxDesired: Int,
        aggressiveSmallFileParallelism: Boolean
    ): Int {
        if (!supportsRange || length <= 0L) return 1
        val cap = maxDesired.coerceIn(1, MAX_CONNECTIONS)
        if (aggressiveSmallFileParallelism) {
            // Both Lite and Full try to use all available parallel blocks, even for small files.
            // A 128 KiB block is the smallest independently schedulable unit here,
            // so files with fewer than 13 blocks can only use that many connections.
            val availableBlocks = ceil(length.toDouble() / BLOCK_SIZE.toDouble()).toInt().coerceAtLeast(1)
            return min(cap, availableBlocks)
        }
        if (length < MIN_MULTI_CONNECTION_SIZE) return 1
        val bySize = ceil(length.toDouble() / (4.0 * 1024.0 * 1024.0)).toInt().coerceIn(2, MAX_CONNECTIONS)
        return min(bySize, cap)
    }

    private fun sumCompletedBytes(states: ByteArray, totalBytes: Long): Long {
        var sum = 0L
        states.forEachIndexed { index, state ->
            if (state == DONE) sum += min(BLOCK_SIZE.toLong(), totalBytes - index.toLong() * BLOCK_SIZE)
        }
        return sum
    }

    private fun readExactly(input: BufferedInputStream, output: ByteArray) {
        var offset = 0
        while (offset < output.size) {
            val read = input.read(output, offset, output.size - offset)
            if (read < 0) throw EOFException("Premature end of HTTP range response")
            if (read == 0) continue
            offset += read
        }
    }

    private fun buildIdentity(taskId: String, role: String, url: String, totalBytes: Long): String {
        val stableUrl = runCatching {
            val uri = URI(url)
            "${uri.scheme}://${uri.authority}${uri.path}"
        }.getOrDefault(url.substringBefore('?'))
        return "$taskId|$role|$totalBytes|$stableUrl"
    }

    private fun backoffDelayMs(attempt: Int): Long = min(750L * (1L shl (attempt - 1)), 8_000L)

}
