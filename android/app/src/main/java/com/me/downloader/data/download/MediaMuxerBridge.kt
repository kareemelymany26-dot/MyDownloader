package com.me.downloader.data.download

import java.io.File

interface MediaMuxerBridge {
    val isFfmpegAvailable: Boolean

    suspend fun mergeVideoAndAudio(
        videoFile: File,
        audioFile: File,
        outputFile: File
    ): Result<File>

    suspend fun convertAudioToMp3(
        inputFile: File,
        outputFile: File,
        bitrateKbps: Int = 192
    ): Result<File>
}
