package com.me.downloader.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import android.widget.EditText
import android.text.InputType
import com.me.downloader.MyDownloaderApp
import com.me.downloader.data.extractor.UrlValidator
import com.me.downloader.domain.repository.ExtractionResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lightweight external-link/clipboard chooser. It never opens the main app screen. */
class QuickDownloadActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var handled = false
    private var progress: ProgressDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action == Intent.ACTION_VIEW || intent?.action == Intent.ACTION_SEND) handleExternalIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handled = false
        handleExternalIntent(intent)
    }

    private fun handleExternalIntent(incoming: Intent?) {
        if (handled || incoming == null) return
        val sharedText = when (incoming.action) {
            Intent.ACTION_VIEW -> incoming.dataString
            Intent.ACTION_SEND -> incoming.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            else -> null
        }
        val url = UrlValidator.extractFirstHttpUrl(sharedText)
        if (url == null || !UrlValidator.isValidSupportedUrl(url)) {
            handled = true
            Toast.makeText(this, "No supported video link was found", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        handled = true
        analyzeAndChoose(url)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || handled || intent?.action == Intent.ACTION_VIEW || intent?.action == Intent.ACTION_SEND) return
        handled = true
        checkClipboardWithRetry(attempt = 0)
    }

    /**
     * Clipboard access is attempted only after the user explicitly opens this activity
     * from the Quick Settings tile. Android may deliver focus slightly after the shade
     * collapses, so retry briefly before offering a manual paste fallback.
     */
    private fun checkClipboardWithRetry(attempt: Int) {
        if (isFinishing) return
        val url = readClipboardUrl()
        if (url != null) {
            analyzeAndChoose(url)
            return
        }
        if (attempt < 3) {
            val delays = longArrayOf(250L, 450L, 700L)
            Handler(Looper.getMainLooper()).postDelayed({
                checkClipboardWithRetry(attempt + 1)
            }, delays[attempt])
        } else {
            promptForLink()
        }
    }

    private fun readClipboardUrl(): String? {
        return try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
            val clip = clipboard.primaryClip ?: return null
            if (clip.itemCount == 0) return null
            val text = clip.getItemAt(0)?.coerceToText(this)?.toString()
            val url = UrlValidator.extractFirstHttpUrl(text) ?: return null
            url.takeIf { UrlValidator.isValidSupportedUrl(it) }
        } catch (_: SecurityException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    /** Manual fallback for devices/OEMs that do not expose the clipboard to this launch. */
    private fun promptForLink() {
        if (isFinishing) return
        val input = EditText(this).apply {
            hint = "Paste a supported video link"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("No supported link found")
            .setMessage("Copy the link first, or paste it here to choose a quality.")
            .setView(input)
            .setPositiveButton("Continue") { _, _ ->
                val url = UrlValidator.extractFirstHttpUrl(input.text?.toString())
                if (url != null && UrlValidator.isValidSupportedUrl(url)) {
                    analyzeAndChoose(url)
                } else {
                    Toast.makeText(this, "Please enter a supported video link", Toast.LENGTH_LONG).show()
                    finish()
                }
            }
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun analyzeAndChoose(url: String) {
        progress = ProgressDialog.show(this, "MyDownloader", "Checking available qualities…", true, false)
        scope.launch {
            try {
                val app = application as MyDownloaderApp
                val result = withContext(Dispatchers.IO) { app.container.extractorRepository.analyzeUrl(url, forceRefresh = true) }
                progress?.dismiss()
                when (result) {
                    is ExtractionResult.Success -> {
                        val metadata = result.metadata
                        val options = metadata.streamOptions.sortedWith(
                            compareByDescending<com.me.downloader.domain.model.StreamOption> { !it.container.isAudio }
                                .thenByDescending { it.heightPx }
                                .thenByDescending { it.bitrateBps }
                        )
                        if (options.isEmpty()) {
                            Toast.makeText(this@QuickDownloadActivity, "No downloadable qualities were found", Toast.LENGTH_LONG).show()
                            finish()
                            return@launch
                        }
                        val labels = options.map { option ->
                            val size = if (option.estimatedBytes > 0) " · ${android.text.format.Formatter.formatFileSize(this@QuickDownloadActivity, option.estimatedBytes)}" else ""
                            "${option.qualityLabel} · ${option.container.extension.uppercase()}$size"
                        }.toTypedArray()
                        AlertDialog.Builder(this@QuickDownloadActivity)
                            .setTitle(metadata.title.take(70))
                            .setMessage("Choose the quality to download")
                            .setItems(labels) { _, index ->
                                scope.launch {
                                    val queued = withContext(Dispatchers.IO) {
                                        app.container.downloadRepository.enqueueDownload(metadata, options[index])
                                    }
                                    queued.onSuccess {
                                        Toast.makeText(this@QuickDownloadActivity, "${options[index].qualityLabel} added to downloads", Toast.LENGTH_SHORT).show()
                                    }.onFailure {
                                        Toast.makeText(this@QuickDownloadActivity, it.message ?: "Could not queue download", Toast.LENGTH_LONG).show()
                                    }
                                    finish()
                                }
                            }
                            .setOnCancelListener { finish() }
                            .show()
                    }
                    is ExtractionResult.Failure -> {
                        Toast.makeText(this@QuickDownloadActivity, result.reason.take(150), Toast.LENGTH_LONG).show()
                        finish()
                    }
                }
            } catch (t: Throwable) {
                progress?.dismiss()
                Toast.makeText(this@QuickDownloadActivity, t.message ?: "Could not analyze link", Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    override fun onDestroy() {
        progress?.dismiss()
        scope.cancel()
        super.onDestroy()
    }
}
