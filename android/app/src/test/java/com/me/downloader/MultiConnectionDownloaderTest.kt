package com.me.downloader

import com.me.downloader.data.download.MultiConnectionDownloader
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.DataOutputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory

class MultiConnectionDownloaderTest {

    private lateinit var server: MockWebServer
    private lateinit var tempDir: File
    private lateinit var downloader: MultiConnectionDownloader

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        tempDir = createTempDirectory("mydownloader_test").toFile()
        downloader = MultiConnectionDownloader(OkHttpClient())
    }

    @After
    fun teardown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun downloadsUsingMultiConnectionHttpRangeRequests() = runTest {
        val payload = ByteArray(3 * 1024 * 1024) { (it % 251).toByte() } // 3 MB
        val rangeRequests = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "HEAD") {
                    return MockResponse()
                        .setResponseCode(200)
                        .addHeader("Accept-Ranges", "bytes")
                        .addHeader("Content-Length", payload.size.toString())
                }
                val range = request.getHeader("Range")
                if (range != null && range.startsWith("bytes=")) {
                    rangeRequests.incrementAndGet()
                    val parts = range.removePrefix("bytes=").split("-")
                    val start = parts[0].toInt()
                    val end = parts.getOrNull(1)?.toIntOrNull() ?: (payload.size - 1)
                    val slice = payload.copyOfRange(start, end + 1)
                    return MockResponse()
                        .setResponseCode(206)
                        .addHeader("Content-Range", "bytes $start-$end/${payload.size}")
                        .addHeader("Content-Length", slice.size.toString())
                        .setBody(Buffer().write(slice))
                }
                return MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
            }
        }

        val outFile = File(tempDir, "ranged.bin")
        val bytes = downloader.downloadFile(
            taskId = "t1",
            streamRole = "video",
            url = server.url("/video.mp4").toString(),
            destinationFile = outFile,
            maxDesiredConnections = 4
        ) { }

        assertEquals(payload.size.toLong(), bytes)
        assertTrue(rangeRequests.get() >= 2)
        assertArrayEquals(payload, outFile.readBytes())
        assertTrue(outFile.exists())
        assertFalse(File(tempDir, "ranged.bin.part").exists())
        assertTrue(File(tempDir, "ranged.bin.complete").exists())
    }

    @Test
    fun fallsBackToSingleConnectionWhenRangeUnsupported() = runTest {
        val payload = ByteArray(512 * 1024) { (it % 199).toByte() }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "HEAD") {
                    return MockResponse()
                        .setResponseCode(200)
                        .addHeader("Accept-Ranges", "bytes")
                        .addHeader("Content-Length", payload.size.toString())
                }
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Length", payload.size.toString())
                    .setBody(Buffer().write(payload))
            }
        }

        val probe = downloader.probeServer(server.url("/single.mp4").toString())
        assertFalse(probe.supportsRange)

        val outFile = File(tempDir, "single.bin")
        val bytes = downloader.downloadFile(
            taskId = "t2",
            streamRole = "video",
            url = server.url("/single.mp4").toString(),
            destinationFile = outFile,
            maxDesiredConnections = 4
        ) { }

        assertEquals(payload.size.toLong(), bytes)
        assertArrayEquals(payload, outFile.readBytes())
        assertFalse(File(tempDir, "single.bin.part").exists())
        assertTrue(File(tempDir, "single.bin.complete").exists())
    }

    @Test
    fun retriesTransientErrorsWithExponentialBackoff() = runTest {
        val payload = "MyDownloader-Retry-Payload".repeat(1024).toByteArray()
        val attempts = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "HEAD") {
                    return MockResponse().setResponseCode(200).addHeader("Content-Length", payload.size.toString())
                }
                val n = attempts.incrementAndGet()
                return if (n <= 2) {
                    MockResponse().setResponseCode(503)
                } else {
                    MockResponse().setResponseCode(200).addHeader("Content-Length", payload.size.toString())
                        .setBody(Buffer().write(payload))
                }
            }
        }

        val outFile = File(tempDir, "retry.bin")
        val bytes = downloader.downloadFile(
            taskId = "t3",
            streamRole = "video",
            url = server.url("/flaky.mp4").toString(),
            destinationFile = outFile,
            maxDesiredConnections = 1
        ) { }

        assertTrue(attempts.get() >= 3)
        assertEquals(payload.size.toLong(), bytes)
        assertArrayEquals(payload, outFile.readBytes())
    }

    @Test
    fun fallsBackToSingleConnectionWhenServerStopsHonoringRange() = runTest {
        val payload = ByteArray(3 * 1024 * 1024) { (it % 239).toByte() }
        val rangeCalls = AtomicInteger(0)
        val singleRequests = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "HEAD") {
                    return MockResponse().setResponseCode(200)
                        .addHeader("Content-Length", payload.size.toString())
                }
                val range = request.getHeader("Range")
                if (range == "bytes=0-0") {
                    return MockResponse().setResponseCode(206)
                        .addHeader("Content-Range", "bytes 0-0/${payload.size}")
                        .addHeader("Content-Length", "1")
                        .setBody(Buffer().write(byteArrayOf(payload[0])))
                }
                if (range != null) {
                    rangeCalls.incrementAndGet()
                    // Deliberately ignore Range after the successful probe.
                    return MockResponse().setResponseCode(200)
                        .addHeader("Content-Length", payload.size.toString())
                        .setBody(Buffer().write(payload))
                }
                singleRequests.incrementAndGet()
                return MockResponse().setResponseCode(200)
                    .addHeader("Content-Length", payload.size.toString())
                    .setBody(Buffer().write(payload))
            }
        }

        val outFile = File(tempDir, "range-fallback.bin")
        val bytes = downloader.downloadFile(
            taskId = "t4",
            streamRole = "video",
            url = server.url("/range-fallback.mp4").toString(),
            destinationFile = outFile,
            maxDesiredConnections = 4
        ) { }

        assertTrue("Adaptive range requests should have been attempted", rangeCalls.get() > 0)
        assertTrue("Downloader should retry with one ordinary GET", singleRequests.get() > 0)
        assertEquals(payload.size.toLong(), bytes)
        assertArrayEquals(payload, outFile.readBytes())
        assertTrue(File(tempDir, "range-fallback.bin.complete").exists())
    }


    @Test
    fun resumesOnlyBlocksMarkedCompleteInSidecarState() = runTest {
        val payload = ByteArray(3 * 1024 * 1024) { (it % 233).toByte() }
        val minRequestedStart = java.util.concurrent.atomic.AtomicInteger(Int.MAX_VALUE)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "HEAD") {
                    return MockResponse().setResponseCode(200)
                        .addHeader("Content-Length", payload.size.toString())
                }
                val range = request.getHeader("Range") ?: return MockResponse().setResponseCode(200)
                    .setBody(Buffer().write(payload))
                val parts = range.removePrefix("bytes=").split("-")
                val start = parts[0].toInt()
                val end = parts[1].toInt()
                if (start > 0) minRequestedStart.updateAndGet { old -> minOf(old, start) }
                val slice = payload.copyOfRange(start, end + 1)
                return MockResponse().setResponseCode(206)
                    .addHeader("Content-Range", "bytes $start-$end/${payload.size}")
                    .addHeader("Content-Length", slice.size.toString())
                    .setBody(Buffer().write(slice))
            }
        }

        val outFile = File(tempDir, "resume.bin")
        val partFile = File(tempDir, "resume.bin.part")
        val stateFile = File(tempDir, "resume.bin.part.state")
        val blockSize = 128 * 1024
        RandomAccessFile(partFile, "rw").use { raf ->
            raf.setLength(payload.size.toLong())
            raf.seek(0L)
            raf.write(payload, 0, blockSize)
        }
        val identity = "resume-task|video|${payload.size}|${server.url("/resume.mp4").scheme}://${server.url("/resume.mp4").host}:${server.url("/resume.mp4").port}/resume.mp4"
        val blockCount = (payload.size + blockSize - 1) / blockSize
        DataOutputStream(FileOutputStream(stateFile)).use { output ->
            output.writeInt(0x46444C31)
            output.writeInt(1)
            output.writeLong(payload.size.toLong())
            output.writeInt(blockSize)
            output.writeUTF(identity)
            output.writeInt(blockCount)
            repeat(blockCount) { output.writeBoolean(it == 0) }
        }

        val bytes = downloader.downloadFile(
            taskId = "resume-task",
            streamRole = "video",
            url = server.url("/resume.mp4").toString(),
            destinationFile = outFile,
            maxDesiredConnections = 4
        ) { }

        assertEquals(payload.size.toLong(), bytes)
        assertArrayEquals(payload, outFile.readBytes())
        assertTrue("The completed first block should not be requested again", minRequestedStart.get() >= blockSize)
    }

}
