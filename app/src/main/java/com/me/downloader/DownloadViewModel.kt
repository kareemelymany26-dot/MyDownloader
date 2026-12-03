package com.me.downloader

import android.app.Application
import android.content.ContentValues
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class Quality(val key: String, val label: String, val size: Long)

private data class Fi(val h: Int, val v: String?, val a: String?, val s: Long)

fun fmtSize(b: Long): String = when {
    b <= 0 -> "الحجم غير معروف"
    b >= 1L shl 30 -> String.format(Locale.US, "~%.2f GB", b / 1073741824.0)
    else -> String.format(Locale.US, "~%d MB", b / 1048576)
}

class DownloadViewModel(app: Application) : AndroidViewModel(app) {
    var url by mutableStateOf("")
    var title by mutableStateOf("")
    var qualities by mutableStateOf(listOf<Quality>())
    var selected by mutableStateOf<String?>(null)
    var fast by mutableStateOf(true)
    var fetching by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var progress by mutableStateOf(0f)
    var status by mutableStateOf("")
    var live by mutableStateOf("")
    private var cancelled = false

    fun fetchInfo() {
        val link = url.trim()
        if (link.isEmpty() || fetching || busy) return
        fetching = true
        qualities = emptyList(); selected = null; title = ""
        status = "جاري جلب الجودات المتاحة..."
        viewModelScope.launch {
            try {
                val r = withContext(Dispatchers.IO) {
                    val req = YoutubeDLRequest(link)
                    req.addOption("--no-playlist")
                    val info = YoutubeDL.getInstance().getInfo(req)
                    val fl = (info.formats ?: emptyList()).map { f ->
                        Fi(
                            f.height.toInt(), f.vcodec, f.acodec,
                            (if (f.fileSize > 0) f.fileSize else f.fileSizeApproximate).toLong()
                        )
                    }
                    Triple(info.title ?: "", info.duration.toInt(), fl)
                }
                val (t, dur, fl) = r
                val audioSize = fl.filter { it.a != null && it.a != "none" && (it.v == null || it.v == "none") }
                    .maxOfOrNull { it.s } ?: 0L
                val vids = fl.filter { it.v != null && it.v != "none" && it.h > 0 }
                val list = vids.groupBy { it.h }.toSortedMap(compareByDescending { it }).map { (h, g) ->
                    val vOnly = g.filter { it.a == null || it.a == "none" }
                    val size = if (vOnly.isNotEmpty()) (vOnly.maxOf { it.s } + audioSize) else g.maxOf { it.s }
                    Quality("h:$h", "${h}p", size)
                }.toMutableList()
                list.add(Quality("audio", "صوت فقط (MP3)", audioSize))
                qualities = list
                selected = list.first().key
                val m = dur / 60
                title = t + if (dur > 0) String.format(Locale.US, "  (%d:%02d:%02d)", m / 60, m % 60, dur % 60) else ""
                status = "اختر الجودة واضغط تحميل"
            } catch (e: Throwable) {
                status = "فشل جلب المعلومات: " + (e.message ?: e.toString()).take(300)
            } finally {
                fetching = false
            }
        }
    }

    fun download() {
        val link = url.trim()
        val q = selected ?: return
        if (link.isEmpty() || busy) return
        busy = true
        cancelled = false
        progress = 0f
        live = ""
        status = "جاري التحميل..."
        val ctx = getApplication<Application>()
        ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java))
        viewModelScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { doDownload(link, q) }
                status = if (saved > 0) "تم! الملفات في Download/MyDownloader" else "لم يتم العثور على ملف"
                live = ""
            } catch (e: Throwable) {
                status = if (cancelled) "تم الإلغاء" else "فشل: " + (e.message ?: e.toString()).take(300)
            } finally {
                busy = false
                ctx.stopService(Intent(ctx, DownloadService::class.java))
            }
        }
    }

    fun cancel() {
        cancelled = true
        YoutubeDL.getInstance().destroyProcessById("dl")
    }

    private fun buildReq(link: String, q: String, tmp: File, useFast: Boolean): YoutubeDLRequest {
        val req = YoutubeDLRequest(link)
        req.addOption("-o", tmp.absolutePath + "/%(title).80s.%(ext)s")
        req.addOption("--no-mtime")
        req.addOption("--no-playlist")
        req.addOption("--retries", "10")
        req.addOption("--fragment-retries", "10")
        req.addOption("--socket-timeout", "30")
        if (useFast) {
            req.addOption("--downloader", "libaria2c.so")
            req.addOption("--external-downloader-args", "aria2c:-x 16 -s 16 -k 1M")
        } else {
            req.addOption("-N", "4")
        }
        if (q == "audio") {
            req.addOption("-x")
            req.addOption("--audio-format", "mp3")
        } else {
            val h = q.removePrefix("h:")
            req.addOption("-f", "bv*[height<=$h]+ba/b[height<=$h]/b")
            req.addOption("--merge-output-format", "mp4")
        }
        return req
    }

    private fun doDownload(link: String, q: String): Int {
        val ctx = getApplication<Application>()
        val tmp = File(ctx.getExternalFilesDir("tmp") ?: ctx.filesDir, "dl").apply { deleteRecursively(); mkdirs() }
        var speed = ""
        val cb = { p: Float, eta: Long, line: String ->
            val s = Regex("at\\s+([\\d.]+\\s?\\S*/s)").find(line)?.groupValues?.get(1)
                ?: Regex("DL:(\\S+)").find(line)?.groupValues?.get(1)?.let { "$it/s" }
            if (s != null) speed = s
            if (p >= 0) progress = (p / 100f).coerceIn(0f, 1f)
            val etaTxt = if (eta > 0) String.format(Locale.US, "%d:%02d", eta / 60, eta % 60) else "--"
            live = String.format(Locale.US, "%.1f%%", progress * 100) +
                "  •  السرعة: " + (if (speed.isEmpty()) "--" else speed) + "  •  المتبقي: " + etaTxt
        }
        try {
            YoutubeDL.getInstance().execute(buildReq(link, q, tmp, fast), "dl", cb)
        } catch (e: Throwable) {
            if (cancelled || !fast) throw e
            status = "التحميل السريع فشل، أعيد المحاولة بالطريقة العادية..."
            tmp.deleteRecursively(); tmp.mkdirs()
            YoutubeDL.getInstance().execute(buildReq(link, q, tmp, false), "dl", cb)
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
        if (busy || fetching) return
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
