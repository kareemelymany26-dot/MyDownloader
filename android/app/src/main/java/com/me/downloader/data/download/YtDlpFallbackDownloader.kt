package com.me.downloader.data.download

import android.content.Context
import com.me.downloader.data.extractor.YtDlpRuntime
import com.me.downloader.data.extractor.CookieVault
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.io.File

/**
 * Last-resort downloader: lets yt-dlp itself fetch the media from the page URL.
 * It handles what a plain HTTP download cannot: expired direct links (403/410), required headers or
 * cookies (TikTok/Instagram/Facebook), and HLS/DASH manifests.
 */
object YtDlpFallbackDownloader {
    private const val OUT_PREFIX = "engine_out"

    suspend fun download(
        context: Context,
        taskId: String,
        pageUrl: String,
        qualityLabel: String,
        audioOnly: Boolean,
        ffmpegAvailable: Boolean,
        tempDir: File
    ): File = coroutineScope {
        YtDlpRuntime.ensureInit(context)
        tempDir.mkdirs()
        tempDir.listFiles()?.filter { it.name.startsWith(OUT_PREFIX) }?.forEach { it.delete() }

        val height = Regex("""(\d{3,4})p""").find(qualityLabel)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val selector = when {
            audioOnly -> "ba[ext=m4a]/ba/b"
            ffmpegAvailable && height != null -> "bv*[height<=$height]+ba/b[height<=$height]/b"
            ffmpegAvailable -> "bv*+ba/b"
            height != null -> "b[height<=$height][ext=mp4]/b[height<=$height]/b[ext=mp4]/b"
            else -> "b[ext=mp4]/b"
        }

        val cookieFile = CookieVault.decryptedFile(context)?.takeIf { it.exists() }
        val request = YoutubeDLRequest(pageUrl).apply {
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("-f", selector)
            addOption("-o", File(tempDir, "$OUT_PREFIX.%(ext)s").absolutePath)
            addOption("--retries", "10")
            addOption("--fragment-retries", "10")
            addOption("--socket-timeout", "30")
            addOption("--concurrent-fragments", "4")
            cookieFile?.let { addOption("--cookies", it.absolutePath) }
            if (ffmpegAvailable && !audioOnly) {
                addOption("--merge-output-format", "mp4")
            }
        }

        val running = async(Dispatchers.IO) {
            YoutubeDL.getInstance().execute(request, taskId)
        }
        try {
            running.await()
        } catch (ce: CancellationException) {
            // Pause/cancel: stop the yt-dlp process too, otherwise it keeps running in the background.
            runCatching { YoutubeDL.getInstance().destroyProcessById(taskId) }
            throw ce
        } finally {
            cookieFile?.delete()
        }

        tempDir.listFiles()
            ?.filter {
                it.isFile && it.name.startsWith(OUT_PREFIX) &&
                    !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") && it.length() > 0L
            }
            ?.maxByOrNull { it.length() }
            ?: error("The fallback engine finished but produced no file")
    }

    /** HLS/DASH manifests cannot be saved as a plain file; they need the yt-dlp engine. */
    fun isManifestUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val u = url.lowercase()
        return u.contains(".m3u8") || u.contains(".mpd") || u.contains("/manifest")
    }
}
