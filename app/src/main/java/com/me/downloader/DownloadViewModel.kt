package com.me.downloader

import android.app.Application
import android.content.ContentValues
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class DownloadViewModel(app: Application) : AndroidViewModel(app) {
    var url by mutableStateOf("")
    var quality by mutableStateOf("720")
    var busy by mutableStateOf(false)
    var progress by mutableStateOf(0f)
    var status by mutableStateOf("")

    fun download() {
        val link = url.trim()
        if (link.isEmpty() || busy) return
        busy = true
        progress = 0f
        status = "جاري التحميل..."
        viewModelScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { doDownload(link) }
                status = if (saved > 0) "تم! الملفات في Download/MyDownloader" else "لم يتم العثور على ملف"
            } catch (e: Throwable) {
                status = "فشل: " + (e.message ?: e.toString()).take(300)
            } finally {
                busy = false
            }
        }
    }

    private fun doDownload(link: String): Int {
        val ctx = getApplication<Application>()
        val tmp = File(ctx.cacheDir, "dl").apply { deleteRecursively(); mkdirs() }
        val req = YoutubeDLRequest(link)
        req.addOption("-o", tmp.absolutePath + "/%(title).80s.%(ext)s")
        req.addOption("--no-mtime")
        req.addOption("--no-playlist")
        if (quality == "audio") {
            req.addOption("-x")
            req.addOption("--audio-format", "mp3")
        } else {
            req.addOption("-f", "bv*[height<=${quality}]+ba/b[height<=${quality}]/b")
            req.addOption("--merge-output-format", "mp4")
        }
        YoutubeDL.getInstance().execute(req, "dl") { p, _, _ ->
            progress = (p / 100f).coerceIn(0f, 1f)
        }
        var count = 0
        tmp.listFiles()?.filter { it.isFile }?.forEach { f ->
            saveToDownloads(f)
            count++
        }
        tmp.deleteRecursively()
        return count
    }

    private fun saveToDownloads(f: File) {
        val ctx = getApplication<Application>()
        val ext = f.extension.lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, f.name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MyDownloader")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("تعذر إنشاء الملف")
            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                f.inputStream().use { it.copyTo(out) }
            }
        } else {
            val dir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "MyDownloader")
            dir.mkdirs()
            f.copyTo(File(dir, f.name), overwrite = true)
        }
    }

    fun updateEngine() {
        if (busy) return
        busy = true
        status = "جاري تحديث yt-dlp..."
        viewModelScope.launch {
            try {
                val r = withContext(Dispatchers.IO) {
                    YoutubeDL.getInstance().updateYoutubeDL(getApplication())
                }
                status = "تم التحديث: $r"
            } catch (e: Throwable) {
                status = "فشل التحديث: " + (e.message ?: "").take(200)
            } finally {
                busy = false
            }
        }
    }
}
