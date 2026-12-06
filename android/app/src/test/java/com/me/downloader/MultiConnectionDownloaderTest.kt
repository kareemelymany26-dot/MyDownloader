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
    }


    @Test
    fun fallsBackWhenServerStopsHonoringRangesDuringChunkDownload() = runTest {
        val payload = ByteArray(5 * 1024 * 1024) { (it % 223).toByte() }
        val rangedChunkRequests = AtomicInteger(0)
        val fullBodyRequests = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "HEAD") {
                    return MockResponse().setResponseCode(200)
                        .addHeader("Content-Length", payload.size.toString())
                        .addHeader("Accept-Ranges", "bytes")
                }
                val range = request.getHeader("Range")
                if (range == "bytes=0-0") {
                    return MockResponse().setResponseCode(206)
                        .addHeader("Content-Range", "bytes 0-0/${payload.size}")
                        .setBody(Buffer().write(byteArrayOf(payload[0])))
                }
                if (range != null) {
                    rangedChunkRequests.incrementAndGet()
                    // Simulate a CDN that advertised ranges but returns a full 200 body for chunks.
                    return MockResponse().setResponseCode(200)
                        .addHeader("Content-Length", payload.size.toString())
                        .setBody(Buffer().write(payload))
                }
                fullBodyRequests.incrementAndGet()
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
            maxDesiredConnections = 2
        ) { }

        assertTrue(rangedChunkRequests.get() >= 1)
        assertTrue(fullBodyRequests.get() >= 1)
        assertEquals(payload.size.toLong(), bytes)
        assertArrayEquals(payload, outFile.readBytes())
    }

    @Test
    fun restartsFromZeroWhenResumeRangeIsIgnored() = runTest {
        val payload = ByteArray(256 * 1024) { (it % 197).toByte() }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "HEAD") {
                    return MockResponse().setResponseCode(200)
                        .addHeader("Content-Length", payload.size.toString())
                        .addHeader("Accept-Ranges", "bytes")
                }
                if (request.getHeader("Range") == "bytes=0-0") {
                    return MockResponse().setResponseCode(206)
                        .addHeader("Content-Range", "bytes 0-0/${payload.size}")
                        .setBody(Buffer().write(byteArrayOf(payload[0])))
                }
                // Ignore the resume Range and return the complete resource.
                return MockResponse().setResponseCode(200)
                    .addHeader("Content-Length", payload.size.toString())
                    .setBody(Buffer().write(payload))
            }
        }

        val outFile = File(tempDir, "resume-ignored-range.bin")
        outFile.writeBytes("stale".toByteArray())
        val bytes = downloader.downloadFile(
            taskId = "t5",
            streamRole = "video",
            url = server.url("/resume.mp4").toString(),
            destinationFile = outFile,
            maxDesiredConnections = 1
        ) { }

        assertEquals(payload.size.toLong(), bytes)
        assertArrayEquals(payload, outFile.readBytes())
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
                if (request.getHeader("Range") == "bytes=0-0") {
                    return MockResponse().setResponseCode(206)
                        .addHeader("Content-Range", "bytes 0-0/${payload.size}")
                        .setBody(Buffer().write(byteArrayOf(payload[0])))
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
}
