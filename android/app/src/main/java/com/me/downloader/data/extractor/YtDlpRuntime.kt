package com.me.downloader.data.extractor

import android.content.Context
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns the yt-dlp engine lifecycle:
 *  - guarantees initialization before use (real errors are thrown, not swallowed);
 *  - keeps yt-dlp up to date (it breaks whenever Facebook/TikTok/Instagram change their sites).
 */
object YtDlpRuntime {
    private const val PREFS = "ytdlp_runtime"
    private const val KEY_LAST_UPDATE = "last_update_ms"
    private val staleAfterMs = TimeUnit.HOURS.toMillis(12)

    private val initMutex = Mutex()
    private val updateMutex = Mutex()
    private val forcedUpdateUsed = AtomicBoolean(false)

    @Volatile
    private var ready = false

    suspend fun ensureInit(context: Context) {
        if (ready) return
        initMutex.withLock {
            if (ready) return
            withContext(Dispatchers.IO) {
                YoutubeDL.getInstance().init(context.applicationContext)
            }
            ready = true
        }
    }

    /** Updates yt-dlp when the last successful update is older than 12 hours (or when [force]). */
    suspend fun updateIfStale(context: Context, force: Boolean = false): Boolean {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force && now - prefs.getLong(KEY_LAST_UPDATE, 0L) < staleAfterMs) return false
        ensureInit(app)
        return updateMutex.withLock {
            withContext(Dispatchers.IO) {
                try {
                    invokeUpdate(app)
                    prefs.edit().putLong(KEY_LAST_UPDATE, System.currentTimeMillis()).apply()
                    true
                } catch (t: Throwable) {
                    Log.w("YtDlpRuntime", "yt-dlp update failed", t)
                    false
                }
            }
        }
    }

    /** One forced update per app session, used when extraction fails (site changed -> yt-dlp outdated). */
    suspend fun forceUpdateOnce(context: Context): Boolean {
        if (!forcedUpdateUsed.compareAndSet(false, true)) return false
        return updateIfStale(context, force = true)
    }

    private fun invokeUpdate(app: Context) {
        YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel.STABLE)
    }

}
