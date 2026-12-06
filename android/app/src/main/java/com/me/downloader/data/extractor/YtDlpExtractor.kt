package com.me.downloader.data.extractor

import com.me.downloader.domain.model.MediaContainer
import com.me.downloader.domain.model.StreamOption
import com.me.downloader.domain.model.SupportedPlatform
import com.me.downloader.domain.model.VideoMetadata
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class YtDlpExtractor(
    private val ensureReady: suspend () -> Unit = {},
    private val refreshEngine: suspend () -> Boolean = { false },
    private val cookiesFile: () -> java.io.File? = { null }
) {

    suspend fun extract(
        rawUrl: String,
        canonicalUrl: String,
        platform: SupportedPlatform
    ): VideoMetadata = withContext(Dispatchers.IO) {
        ensureReady()
        val info = try {
            fetchInfo(rawUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (first: Throwable) {
            // Most failures on these sites mean yt-dlp is outdated: update it once and retry.
            if (refreshEngine()) fetchInfo(rawUrl) else throw first
        }
        val options = mutableListOf<StreamOption>()

        val formats = info.formats.orEmpty()
        val audioOnlyFormats = formats
            .filter { it.vcodec == "none" && !it.url.isNullOrBlank() }
        val bestAudio = audioOnlyFormats.maxByOrNull { it.abr }

        formats.forEachIndexed { idx, fmt ->
            val fmtUrl = fmt.url ?: return@forEachIndexed
            if (fmt.vcodec == "none") return@forEachIndexed
            val height = fmt.height
            if (height <= 0) return@forEachIndexed

            val container = when (fmt.ext?.lowercase()) {
                "webm" -> MediaContainer.WEBM
                else -> MediaContainer.MP4
            }
            val compatibleAudio = when (container) {
                MediaContainer.MP4 -> audioOnlyFormats
                    .filter { it.acodec.orEmpty().startsWith("mp4a", ignoreCase = true) || it.ext.equals("m4a", true) }
                    .maxByOrNull { it.abr }
                MediaContainer.WEBM -> audioOnlyFormats
                    .filter { it.acodec.orEmpty().contains("opus", true) || it.acodec.orEmpty().contains("vorbis", true) || it.ext.equals("webm", true) }
                    .maxByOrNull { it.abr }
                else -> bestAudio
            }
            val needsMux = fmt.acodec == "none" && compatibleAudio != null
            if (fmt.acodec == "none" && !needsMux) return@forEachIndexed
            val videoSize = fmt.fileSize.takeIf { it > 0L } ?: fmt.fileSizeApproximate
            val audioSize = if (needsMux) (compatibleAudio?.fileSize?.takeIf { it > 0L } ?: compatibleAudio?.fileSizeApproximate ?: 0L) else 0L
            val estSize = (videoSize.coerceAtLeast(0L) + audioSize.coerceAtLeast(0L))

            options += StreamOption(
                id = "ytdlp_${idx}_${height}p_${container.extension}",
                qualityLabel = "${height}p",
                heightPx = height,
                container = container,
                videoUrl = fmtUrl,
                audioUrl = if (needsMux) compatibleAudio?.url else null,
                estimatedBytes = estSize.coerceAtLeast(0L),
                bitrateBps = ((fmt.tbr) * 1000).toLong(),
                fps = fmt.fps.takeIf { it > 0 } ?: 30,
                requiresMux = needsMux
            )
        }

        // Fallback if platform returned a single combined direct URL without height metadata
        if (options.isEmpty() && !info.url.isNullOrBlank()) {
            options += StreamOption(
                id = "ytdlp_direct_default",
                qualityLabel = "Best",
                heightPx = 720,
                container = MediaContainer.MP4,
                videoUrl = info.url,
                audioUrl = null,
                estimatedBytes = 0L,
                bitrateBps = 0L,
                requiresMux = false
            )
        }

        val audioSourceUrl = bestAudio?.url ?: options.firstOrNull()?.videoUrl
        if (!audioSourceUrl.isNullOrBlank()) {
            options += StreamOption(
                id = "ytdlp_audio_m4a",
                qualityLabel = "${bestAudio?.abr ?: 128} kbps",
                heightPx = 0,
                container = MediaContainer.M4A,
                videoUrl = null,
                audioUrl = audioSourceUrl,
                estimatedBytes = bestAudio?.fileSize?.coerceAtLeast(0L) ?: 0L,
                bitrateBps = ((bestAudio?.abr ?: 128) * 1000).toLong(),
                requiresMux = false
            )
            options += StreamOption(
                id = "ytdlp_audio_mp3",
                qualityLabel = "192 kbps MP3",
                heightPx = 0,
                container = MediaContainer.MP3,
                videoUrl = null,
                audioUrl = audioSourceUrl,
                estimatedBytes = 0L,
                bitrateBps = 192_000L,
                requiresMux = false,
                requiresTranscodeToMp3 = true
            )
        }

        val deduplicated = options
            .sortedWith(compareByDescending<StreamOption> { !it.container.isAudio }.thenByDescending { it.heightPx }.thenBy { it.requiresMux })
            .distinctBy { "${it.qualityLabel}_${it.container.extension}" }

        VideoMetadata(
            canonicalUrl = canonicalUrl,
            originalUrl = rawUrl,
            title = info.title?.takeIf { it.isNotBlank() } ?: "${platform.displayName} Video",
            uploader = info.uploader.orEmpty(),
            thumbnailUrl = info.thumbnail,
            durationSeconds = info.duration.toLong().coerceAtLeast(0L),
            platform = platform,
            streamOptions = deduplicated
        )
    }

    private fun fetchInfo(rawUrl: String): com.yausername.youtubedl_android.mapper.VideoInfo {
        val cookieFile = cookiesFile()?.takeIf { it.exists() }
        return try {
            YoutubeDL.getInstance().getInfo(YoutubeDLRequest(rawUrl).apply {
                addOption("--no-playlist")
                addOption("--no-warnings")
                addOption("--skip-download")
                addOption("--socket-timeout", "30")
                addOption("--retries", "3")
                cookieFile?.let { addOption("--cookies", it.absolutePath) }
            })
        } finally {
            cookieFile?.delete()
        }
    }
}


