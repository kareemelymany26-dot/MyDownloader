package com.me.downloader.data.extractor

import com.me.downloader.domain.model.MediaContainer
import com.me.downloader.domain.model.StreamOption
import com.me.downloader.domain.model.SupportedPlatform
import com.me.downloader.domain.model.VideoMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo

class YouTubeExtractor {

    suspend fun extract(rawUrl: String, canonicalUrl: String): VideoMetadata = withContext(Dispatchers.IO) {
        val info = StreamInfo.getInfo(ServiceList.YouTube, rawUrl)
        val options = mutableListOf<StreamOption>()

        val audioStreams = info.audioStreams

        // AAC (mp4a) audio: the only audio that can be muxed into MP4 by every Android version.
        val bestAudioM4a = audioStreams
            .filter { codecOf(it).startsWith("mp4a") || (codecOf(it).isBlank() && it.format == MediaFormat.M4A) }
            .maxByOrNull { it.averageBitrate }
            ?: audioStreams.maxByOrNull { it.averageBitrate }

        // Opus audio: required for WEBM (VP9/AV1) output.
        val bestAudioWebm = audioStreams
            .filter { codecOf(it).startsWith("opus") || (codecOf(it).isBlank() && isWebmMime(it)) }
            .maxByOrNull { it.averageBitrate }

        // Muxed streams (video + audio together)
        info.videoStreams.forEachIndexed { idx, stream ->
            val container = when (stream.format) {
                MediaFormat.WEBM -> MediaContainer.WEBM
                else -> MediaContainer.MP4
            }
            val height = parseHeight(stream.resolution)
            options += StreamOption(
                id = "yt_mux_${idx}_${stream.resolution}_${container.extension}",
                qualityLabel = stream.resolution.ifBlank { "${height}p" },
                heightPx = height,
                container = container,
                videoUrl = stream.content,
                audioUrl = null,
                estimatedBytes = estimateBytes(stream.bitrate.toLong(), info.duration),
                bitrateBps = stream.bitrate.toLong(),
                fps = stream.fps,
                requiresMux = false
            )
        }

        // Video-only adaptive streams, paired ONLY with an audio track the muxer can accept:
        //  - H.264 video  -> MP4  + AAC audio   (works with Android's MediaMuxer and with FFmpeg)
        //  - VP9/AV1 video -> WEBM + Opus audio (needs FFmpeg, so only offered in the Full edition)
        info.videoOnlyStreams.forEachIndexed { idx, stream ->
            val codec = codecOf(stream)
            val isH264 = codec.startsWith("avc") || (codec.isBlank() && stream.format == MediaFormat.MPEG_4)
            val container: MediaContainer
            val pairedAudio: org.schabi.newpipe.extractor.stream.AudioStream?
            if (isH264) {
                container = MediaContainer.MP4
                pairedAudio = bestAudioM4a
            } else {
                if (!com.me.downloader.BuildConfig.IS_FULL_EDITION) return@forEachIndexed
                container = MediaContainer.WEBM
                pairedAudio = bestAudioWebm
            }
            if (pairedAudio != null) {
                val height = parseHeight(stream.resolution)
                val combinedBitrate = stream.bitrate.toLong() + pairedAudio.averageBitrate.toLong()
                options += StreamOption(
                    id = "yt_adap_${idx}_${stream.resolution}_${container.extension}",
                    qualityLabel = stream.resolution.ifBlank { "${height}p" },
                    heightPx = height,
                    container = container,
                    videoUrl = stream.content,
                    audioUrl = pairedAudio.content,
                    estimatedBytes = estimateBytes(combinedBitrate, info.duration),
                    bitrateBps = combinedBitrate,
                    fps = stream.fps,
                    requiresMux = true
                )
            }
        }

        // Audio-only M4A
        bestAudioM4a?.let { audio ->
            options += StreamOption(
                id = "yt_audio_m4a",
                qualityLabel = "${audio.averageBitrate} kbps",
                heightPx = 0,
                container = MediaContainer.M4A,
                videoUrl = null,
                audioUrl = audio.content,
                estimatedBytes = estimateBytes(audio.averageBitrate.toLong() * 1000L, info.duration),
                bitrateBps = audio.averageBitrate.toLong() * 1000L,
                requiresMux = false
            )
            // MP3 option (converted via FFmpeg in Full Edition)
            options += StreamOption(
                id = "yt_audio_mp3",
                qualityLabel = "192 kbps MP3",
                heightPx = 0,
                container = MediaContainer.MP3,
                videoUrl = null,
                audioUrl = audio.content,
                estimatedBytes = estimateBytes(192_000L, info.duration),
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
            title = info.name.ifBlank { "YouTube Video" },
            uploader = info.uploaderName.orEmpty(),
            thumbnailUrl = info.thumbnails.maxByOrNull { it.width }?.url,
            durationSeconds = info.duration.coerceAtLeast(0L),
            platform = SupportedPlatform.YOUTUBE,
            streamOptions = deduplicated
        )
    }

    /** Codec string of a NewPipe stream (e.g. "avc1.640028", "vp09...", "av01...", "mp4a.40.2", "opus"). */
    private fun codecOf(stream: Any): String = try {
        (stream.javaClass.getMethod("getCodec").invoke(stream) as? String).orEmpty().lowercase()
    } catch (t: Throwable) {
        ""
    }

    private fun isWebmMime(stream: org.schabi.newpipe.extractor.stream.AudioStream): Boolean =
        stream.format?.mimeType?.contains("webm", ignoreCase = true) == true

    private fun parseHeight(resolution: String): Int {
        val digits = Regex("""(\d{3,4})p""").find(resolution)?.groupValues?.getOrNull(1)
        return digits?.toIntOrNull() ?: 0
    }

    private fun estimateBytes(bitsPerSec: Long, durationSec: Long): Long {
        if (bitsPerSec <= 0L || durationSec <= 0L) return 0L
        return (bitsPerSec / 8L) * durationSec
    }
}
