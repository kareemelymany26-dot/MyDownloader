package com.me.downloader.data.storage

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.DocumentsContract
import com.me.downloader.domain.model.MediaContainer
import com.me.downloader.domain.model.StorageLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.core.content.ContextCompat
import java.io.File
import java.io.IOException
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.FileInputStream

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

        // A user-selected SAF folder takes precedence over the default public folders.
        val selectedTree = context.getSharedPreferences("mydownloader_storage", Context.MODE_PRIVATE)
            .getString("tree_uri", null)?.let(Uri::parse)
        if (selectedTree != null) {
            return@withContext saveViaSelectedTree(sourceFile, safeName, container.mimeType, selectedTree)
        }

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


    /**
     * Publishes recoverable bytes from failed transfers in Downloads/MyDownloader/Incomplete.
     * For range downloads, every verified block is copied compactly; unreceived sparse
     * regions are excluded so the saved partial contains only bytes actually received.
     */
    suspend fun saveIncompleteFiles(tempDir: File, title: String): List<String> = withContext(Dispatchers.IO) {
        if (!tempDir.exists()) return@withContext emptyList()
        val candidates = tempDir.walkTopDown().filter { file ->
            file.isFile && (file.name.endsWith(".part") || file.name.endsWith(".range.partial"))
        }.toList()
        val saved = mutableListOf<String>()
        candidates.forEachIndexed { index, source ->
            runCatching {
                val state = when {
                    source.name.endsWith(".range.partial") -> File(source.parentFile, source.name + ".state")
                    else -> File(source.parentFile, source.name + ".state")
                }
                val verifiedRanges = if (state.exists()) readVerifiedRanges(state, source.length()) else emptyList()
                val usefulBytes = if (state.exists()) verifiedRanges.sumOf { it.second } else source.length()
                if (usefulBytes <= 0L) return@runCatching
                val suffix = if (candidates.size > 1) "_stream${index + 1}" else ""
                val base = sanitizePartialBase(title)
                val fileName = "${base}${suffix}_${System.currentTimeMillis()}.partial"
                val path = savePartialBytes(source, usefulBytes, fileName, verifiedRanges.takeIf { state.exists() })
                saved += path
            }
        }
        saved
    }

    private fun sanitizePartialBase(raw: String): String = raw
        .replace(Regex("""[\\/:*?"<>|\r\n\t]+"""), "_")
        .replace(Regex("\\s+"), " ")
        .trim().take(70).ifBlank { "MyDownloader" }

    private fun readVerifiedRanges(stateFile: File, sourceLength: Long): List<Pair<Long, Long>> {
        return runCatching {
            DataInputStream(BufferedInputStream(FileInputStream(stateFile))).use { input ->
                if (input.readInt() != 0x46444C31 || input.readInt() != 1) return@use emptyList()
                val total = input.readLong()
                val blockSize = input.readInt()
                input.readUTF() // download identity
                val count = input.readInt()
                if (total <= 0L || blockSize <= 0 || count <= 0 || count > 2_000_000) return@use emptyList()
                val ranges = mutableListOf<Pair<Long, Long>>()
                repeat(count) { index ->
                    val done = input.readBoolean()
                    val offset = index.toLong() * blockSize
                    if (done && offset < minOf(total, sourceLength)) {
                        val length = minOf(blockSize.toLong(), total - offset, sourceLength - offset)
                        if (length > 0L) ranges += offset to length
                    }
                }
                ranges
            }
        }.getOrDefault(emptyList())
    }

    private fun savePartialBytes(
        source: File,
        length: Long,
        fileName: String,
        verifiedRanges: List<Pair<Long, Long>>?
    ): String {
        val selectedTree = context.getSharedPreferences("mydownloader_storage", Context.MODE_PRIVATE)
            .getString("tree_uri", null)?.let(Uri::parse)
        if (selectedTree != null) {
            val rootId = DocumentsContract.getTreeDocumentId(selectedTree)
            val parent = DocumentsContract.buildDocumentUriUsingTree(selectedTree, rootId)
            val uri = DocumentsContract.createDocument(context.contentResolver, parent, "application/octet-stream", fileName)
                ?: throw IOException("Could not create partial file in selected folder")
            try {
                context.contentResolver.openOutputStream(uri, "w")?.use { output ->
                    copyPartialContent(source, output, length, verifiedRanges)
                } ?: throw IOException("Could not write partial file in selected folder")
                return uri.toString()
            } catch (t: Throwable) {
                context.contentResolver.delete(uri, null, null)
                throw t
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/MyDownloader/Incomplete")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Could not create incomplete-download file")
            try {
                context.contentResolver.openOutputStream(uri)?.use { output ->
                    copyPartialContent(source, output, length, verifiedRanges)
                } ?: throw IOException("Could not write incomplete-download file")
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                context.contentResolver.update(uri, done, null, null)
                return "Downloads/MyDownloader/Incomplete/$fileName"
            } catch (t: Throwable) {
                context.contentResolver.delete(uri, null, null)
                throw t
            }
        }

        val hasLegacyWrite = ContextCompat.checkSelfPermission(
            context, Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
        val dir = if (hasLegacyWrite) {
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "MyDownloader/Incomplete")
        } else {
            File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "MyDownloader/Incomplete")
        }
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Cannot create incomplete-download folder")
        val destination = File(dir, fileName)
        destination.outputStream().use { output -> copyPartialContent(source, output, length, verifiedRanges) }
        return destination.absolutePath
    }

    private fun copyPartialContent(
        source: File,
        output: java.io.OutputStream,
        expectedBytes: Long,
        verifiedRanges: List<Pair<Long, Long>>?
    ) {
        if (verifiedRanges == null) {
            source.inputStream().use { input -> copyExactly(input, output, expectedBytes) }
            return
        }
        java.io.RandomAccessFile(source, "r").use { input ->
            val buffer = ByteArray(128 * 1024)
            var copied = 0L
            verifiedRanges.forEach { (offset, rangeLength) ->
                input.seek(offset)
                var remaining = rangeLength
                while (remaining > 0L) {
                    val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (read < 0) throw IOException("Verified range ended unexpectedly")
                    output.write(buffer, 0, read)
                    remaining -= read
                    copied += read
                }
            }
            if (copied != expectedBytes) throw IOException("Verified partial byte count mismatch")
            output.flush()
        }
    }

    private fun copyExactly(input: java.io.InputStream, output: java.io.OutputStream, length: Long) {
        val buffer = ByteArray(128 * 1024)
        var remaining = length
        while (remaining > 0L) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) throw IOException("Partial file ended before the verified prefix")
            output.write(buffer, 0, read)
            remaining -= read
        }
        output.flush()
    }

    private fun saveViaSelectedTree(
        sourceFile: File,
        fileName: String,
        mimeType: String,
        treeUri: Uri
    ): SavedFileResult {
        val resolver = context.contentResolver
        val treeId = DocumentsContract.getTreeDocumentId(treeUri)
        val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeId)
        val uri = DocumentsContract.createDocument(resolver, parent, mimeType, fileName)
            ?: throw IOException("Could not create file in the selected folder. Please choose the folder again.")
        try {
            val copied = resolver.openOutputStream(uri, "w")?.use { output ->
                sourceFile.inputStream().use { input -> input.copyTo(output, 128 * 1024) }
            } ?: throw IOException("Could not write to the selected folder")
            if (copied != sourceFile.length()) throw IOException("Selected-folder copy incomplete")
            return SavedFileResult(filePath = uri.toString(), mediaStoreUri = uri.toString())
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
    }

    private fun saveViaMediaStoreApi29Plus(
        sourceFile: File,
        fileName: String,
        container: MediaContainer
    ): SavedFileResult {
        val resolver = context.contentResolver
        // Keep the default destination easy to find for every media type.
        // MediaStore.Downloads supports arbitrary MIME types under Downloads/MyDownloader.
        val relativeDir = "${Environment.DIRECTORY_DOWNLOADS}/MyDownloader"
        val collection: Uri = MediaStore.Downloads.EXTERNAL_CONTENT_URI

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
        val rootType = Environment.DIRECTORY_DOWNLOADS
        val hasLegacyWrite = ContextCompat.checkSelfPermission(
            context, Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
        val dir = if (hasLegacyWrite) {
            File(Environment.getExternalStoragePublicDirectory(rootType), "MyDownloader")
        } else {
            File(context.getExternalFilesDir(rootType) ?: context.filesDir, "MyDownloader")
        }
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Cannot create destination folder")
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
