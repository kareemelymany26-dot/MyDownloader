package com.me.downloader.flavor

import android.content.Context
import com.me.downloader.data.download.MediaMuxerBridge
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

object EditionModule {
    @Volatile private var ffmpegExecutable: File? = null
    @Volatile private var ffmpegLibraryDir: File? = null
    @Volatile private var initializationError: String? = null

    @Synchronized
    fun init(context: Context) {
        val app = context.applicationContext
        try {
            YoutubeDL.getInstance().init(app)
            FFmpeg.getInstance().init(app)
            val packageDir = File(app.noBackupFilesDir, "youtubedl-android/packages/ffmpeg")
            val binDir = File(packageDir, "usr/bin")
            val candidates = listOf(File(binDir, "ffmpeg"), File(packageDir, "bin/ffmpeg"))
            val executable = candidates.firstOrNull { it.isFile }
                ?: packageDir.walkTopDown().firstOrNull { it.isFile && it.name == "ffmpeg" }
                ?: error("FFmpeg executable was not found after initialization")
            if (!executable.canExecute()) executable.setExecutable(true, true)
            if (!executable.canExecute()) error("FFmpeg executable permission could not be set")
            ffmpegExecutable = executable
            ffmpegLibraryDir = File(packageDir, "usr/lib")
            initializationError = null
        } catch (t: Throwable) {
            ffmpegExecutable = null
            ffmpegLibraryDir = null
            initializationError = t.message ?: t.javaClass.simpleName
        }
    }

    fun createMuxerBridge(): MediaMuxerBridge = FfmpegMediaMuxerBridge()

    private class FfmpegMediaMuxerBridge : MediaMuxerBridge {
        override val isFfmpegAvailable: Boolean
            get() = ffmpegExecutable?.let { it.isFile && it.canExecute() } == true

        override suspend fun mergeVideoAndAudio(
            videoFile: File,
            audioFile: File,
            outputFile: File
        ): Result<File> = withContext(Dispatchers.IO) {
            runCatching {
                require(videoFile.isFile && videoFile.length() > 0L) { "Video input is missing or empty" }
                require(audioFile.isFile && audioFile.length() > 0L) { "Audio input is missing or empty" }
                outputFile.parentFile?.mkdirs()
                val executable = requireExecutable()
                val command = mutableListOf(
                    executable.absolutePath, "-hide_banner", "-nostdin", "-y",
                    "-i", videoFile.absolutePath,
                    "-i", audioFile.absolutePath,
                    "-map", "0:v:0", "-map", "1:a:0",
                    "-c", "copy"
                )
                if (outputFile.extension.equals("mp4", ignoreCase = true)) {
                    command += listOf("-movflags", "+faststart")
                }
                command += outputFile.absolutePath
                executeProcess(command)
                validateOutput(outputFile)
            }
        }

        override suspend fun convertAudioToMp3(
            inputFile: File,
            outputFile: File,
            bitrateKbps: Int
        ): Result<File> = withContext(Dispatchers.IO) {
            runCatching {
                require(inputFile.isFile && inputFile.length() > 0L) { "Audio input is missing or empty" }
                require(bitrateKbps in 64..320) { "MP3 bitrate must be between 64 and 320 kbps" }
                outputFile.parentFile?.mkdirs()
                executeProcess(listOf(
                    requireExecutable().absolutePath, "-hide_banner", "-nostdin", "-y",
                    "-i", inputFile.absolutePath, "-vn", "-c:a", "libmp3lame",
                    "-b:a", "${bitrateKbps}k", outputFile.absolutePath
                ))
                validateOutput(outputFile)
            }
        }

        private fun requireExecutable(): File = ffmpegExecutable
            ?.takeIf { it.isFile && it.canExecute() }
            ?: error("Full Edition FFmpeg is unavailable: ${initializationError ?: "not initialized"}")

        private fun executeProcess(command: List<String>) {
            val processBuilder = ProcessBuilder(command).redirectErrorStream(true)
            ffmpegLibraryDir?.takeIf { it.isDirectory }?.let { libDir ->
                processBuilder.environment()["LD_LIBRARY_PATH"] = libDir.absolutePath
            }
            val process = processBuilder.start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val exitCode = process.waitFor()
            if (exitCode != 0) throw IOException("FFmpeg exited with code $exitCode: ${output.takeLast(1200)}")
        }

        private fun validateOutput(file: File): File {
            if (!file.isFile || file.length() == 0L) error("FFmpeg did not create a valid output file")
            return file
        }
    }
}
