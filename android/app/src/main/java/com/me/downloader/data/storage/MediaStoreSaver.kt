package com.me.downloader.data.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.me.downloader.domain.model.MediaContainer
import com.me.downloader.domain.model.StorageLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

data class SavedFileResult(
    val filePath: String?,
    val mediaStoreUri: String?
)

class MediaStoreSaver(private val context: Context) {

    fun sanitizeFileName(rawTitle: String, container: MediaContainer): String {
        val cleaned = rawTitle
            .replace(Regex("""[\\/:*?"<>|\r\n\t]+"""), "_")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(90)
            .ifBlank { "MyDownloader_${System.currentTimeMillis()}" }
        return "$cleaned.${container.extension}"
    }

    suspend fun saveToDestination(
        sourceFile: File,
        title: String,
        container: MediaContainer,
        location: StorageLocation
    ): SavedFileResult = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            throw IOException("Cannot save missing or empty media file")
        }

        val safeName = sanitizeFileName(title, container)

        if (location == StorageLocation.APP_PRIVATE) {
            val subDir = if (container.isAudio) "Music" else "Videos"
            val targetDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "MyDownloader/$subDir")
            targetDir.mkdirs()
            val targetFile = deduplicateFile(File(targetDir, safeName))
            copyThenPublish(sourceFile, targetFile)
            return@withContext SavedFileResult(filePath = targetFile.absolutePath, mediaStoreUri = null)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStoreApi29Plus(sourceFile, safeName, container)
        } else {
            saveLegacyPublicStorage(sourceFile, safeName, container)
        }
    }

    private fun saveViaMediaStoreApi29Plus(
        sourceFile: File,
        fileName: String,
        container: MediaContainer
    ): SavedFileResult {
        val resolver = context.contentResolver
        val relativeDir = if (container.isAudio) {
            "${Environment.DIRECTORY_MUSIC}/MyDownloader"
        } else {
            "${Environment.DIRECTORY_MOVIES}/MyDownloader"
        }
        val collection: Uri = if (container.isAudio) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, container.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val uri = resolver.insert(collection, values)
            ?: throw IOException("Failed to create MediaStore record")

        try {
            val copiedBytes = resolver.openOutputStream(uri)?.use { out ->
                sourceFile.inputStream().use { input ->
                    input.copyTo(out, bufferSize = 128 * 1024)
                }
            } ?: throw IOException("Unable to open MediaStore output stream")
            if (copiedBytes != sourceFile.length()) {
                throw IOException("MediaStore copy incomplete: expected ${sourceFile.length()} bytes, copied $copiedBytes")
            }

            val doneValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(uri, doneValues, null, null)
            return SavedFileResult(filePath = "$relativeDir/$fileName", mediaStoreUri = uri.toString())
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacyPublicStorage(
        sourceFile: File,
        fileName: String,
        container: MediaContainer
    ): SavedFileResult {
        val rootType = if (container.isAudio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
        val dir = File(Environment.getExternalStoragePublicDirectory(rootType), "MyDownloader")
        dir.mkdirs()
        val dest = deduplicateFile(File(dir, fileName))
        copyThenPublish(sourceFile, dest)
        return SavedFileResult(filePath = dest.absolutePath, mediaStoreUri = null)
    }

    /** Copy under a hidden temporary name, then expose the final filename atomically. */
    private fun copyThenPublish(sourceFile: File, destination: File) {
        val temp = File(destination.parentFile, ".${destination.name}.part")
        try {
            val copied = sourceFile.inputStream().use { input ->
                temp.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 128 * 1024)
                }
            }
            if (copied != sourceFile.length() || temp.length() != sourceFile.length()) {
                throw IOException("Destination copy incomplete: expected ${sourceFile.length()} bytes, copied $copied")
            }
            if (destination.exists() && !destination.delete()) {
                throw IOException("Cannot replace destination file")
            }
            if (!temp.renameTo(destination)) {
                throw IOException("Could not publish completed file atomically")
            }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    private fun deduplicateFile(target: File): File {
        val pending = File(target.parentFile, ".${target.name}.part")
        if (!target.exists() && !pending.exists()) return target
        val base = target.nameWithoutExtension
        val ext = target.extension
        var counter = 1
        while (true) {
            val candidate = File(target.parentFile, "${base}_($counter).$ext")
            val candidatePending = File(candidate.parentFile, ".${candidate.name}.part")
            if (!candidate.exists() && !candidatePending.exists()) return candidate
            counter++
        }
    }
}
