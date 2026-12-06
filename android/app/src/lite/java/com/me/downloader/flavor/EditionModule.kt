package com.me.downloader.flavor

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.me.downloader.data.download.MediaMuxerBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

object EditionModule {
    fun init(context: Context) {
        // Lite edition requires no FFmpeg binary initialization
    }

    fun createMuxerBridge(): MediaMuxerBridge = AndroidNativeMuxerBridge()
}

private class AndroidNativeMuxerBridge : MediaMuxerBridge {
    override val isFfmpegAvailable: Boolean = false

    override suspend fun mergeVideoAndAudio(
        videoFile: File,
        audioFile: File,
        outputFile: File
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val videoExtractor = MediaExtractor()
            val audioExtractor = MediaExtractor()
            var muxer: MediaMuxer? = null

            try {
                videoExtractor.setDataSource(videoFile.absolutePath)
                audioExtractor.setDataSource(audioFile.absolutePath)

                val videoTrackIndex = findFirstTrack(videoExtractor, "video/")
                    ?: error("No video track found in stream")
                val audioTrackIndex = findFirstTrack(audioExtractor, "audio/")
                    ?: error("No audio track found in stream")

                videoExtractor.selectTrack(videoTrackIndex)
                audioExtractor.selectTrack(audioTrackIndex)

                val videoFormat = videoExtractor.getTrackFormat(videoTrackIndex)
                val audioFormat = audioExtractor.getTrackFormat(audioTrackIndex)

                val outputFormat = if (outputFile.extension.equals("webm", ignoreCase = true)) {
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                } else {
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                }

                muxer = MediaMuxer(outputFile.absolutePath, outputFormat)
                val outVideoTrack = muxer.addTrack(videoFormat)
                val outAudioTrack = muxer.addTrack(audioFormat)
                muxer.start()

                copyTrack(videoExtractor, muxer, outVideoTrack)
                copyTrack(audioExtractor, muxer, outAudioTrack)

                muxer.stop()
                outputFile
            } finally {
                runCatching { videoExtractor.release() }
                runCatching { audioExtractor.release() }
                runCatching { muxer?.release() }
            }
        }
    }

    override suspend fun convertAudioToMp3(
        inputFile: File,
        outputFile: File,
        bitrateKbps: Int
    ): Result<File> {
        return Result.failure(
            UnsupportedOperationException("MP3 transcoding requires MyDownloader Full Edition (FFmpeg).")
        )
    }

    private fun findFirstTrack(extractor: MediaExtractor, mimePrefix: String): Int? {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(mimePrefix)) return i
        }
        return null
    }

    private fun copyTrack(extractor: MediaExtractor, muxer: MediaMuxer, outputTrack: Int) {
        val buffer = ByteBuffer.allocate(512 * 1024)
        val info = MediaCodec.BufferInfo()
        while (true) {
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            info.offset = 0
            info.size = size
            info.presentationTimeUs = extractor.sampleTime
            info.flags = extractor.sampleFlags
            muxer.writeSampleData(outputTrack, buffer, info)
            extractor.advance()
        }
    }
}
