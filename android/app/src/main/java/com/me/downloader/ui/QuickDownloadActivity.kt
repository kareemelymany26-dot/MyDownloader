package com.me.downloader.ui

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.me.downloader.data.extractor.UrlValidator
import com.me.downloader.service.DownloadForegroundService

/**
 * Invisible activity started from the Quick Settings tile. Android only lets the app in the
 * foreground read the clipboard, so this activity gets focus for a moment, reads the copied
 * link, hands it to the download service and closes itself.
 */
class QuickDownloadActivity : Activity() {

    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || handled) return
        handled = true

        val url = readClipboardUrl()
        if (url != null) {
            startDownload(url)
            return
        }
        // The notification shade may still be closing and holding focus: try once more shortly.
        Handler(Looper.getMainLooper()).postDelayed({
            val retry = readClipboardUrl()
            if (retry != null) {
                startDownload(retry)
            } else {
                Toast.makeText(this, "No supported video link found in the clipboard", Toast.LENGTH_LONG).show()
                finish()
            }
        }, 450L)
    }

    private fun readClipboardUrl(): String? {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = clipboard.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        val text = clip.getItemAt(0)?.coerceToText(this)?.toString()
        val url = UrlValidator.extractFirstHttpUrl(text) ?: return null
        return if (UrlValidator.isValidSupportedUrl(url)) url else null
    }

    private fun startDownload(url: String) {
        val intent = Intent(this, DownloadForegroundService::class.java).apply {
            action = DownloadForegroundService.ACTION_QUICK_ADD
            putExtra(DownloadForegroundService.EXTRA_URL, url)
        }
        ContextCompat.startForegroundService(this, intent)
        Toast.makeText(this, "Link detected. Download is starting...", Toast.LENGTH_SHORT).show()
        finish()
    }
}
