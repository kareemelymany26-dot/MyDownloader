package com.me.downloader.ui

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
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

        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = clipboard?.primaryClip
        val text = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0)?.coerceToText(this)?.toString()
        } else {
            null
        }
        val url = UrlValidator.extractFirstHttpUrl(text)

        if (url == null || !UrlValidator.isValidSupportedUrl(url)) {
            Toast.makeText(this, "No supported video link found in the clipboard", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val intent = Intent(this, DownloadForegroundService::class.java).apply {
            action = DownloadForegroundService.ACTION_QUICK_ADD
            putExtra(DownloadForegroundService.EXTRA_URL, url)
        }
        ContextCompat.startForegroundService(this, intent)
        Toast.makeText(this, "Link detected. Download is starting...", Toast.LENGTH_SHORT).show()
        finish()
    }
}
