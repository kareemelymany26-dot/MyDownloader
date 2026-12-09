package com.me.downloader.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.os.Bundle
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import android.widget.EditText
import android.text.InputType
import com.me.downloader.MyDownloaderApp
import com.me.downloader.data.extractor.UrlValidator
import com.me.downloader.domain.repository.ExtractionResult
import com.me.downloader.service.FloatingLinkService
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
    private var permissionFlowStarted = false
    private var askedNotificationPermission = false
    private var askedLegacyStoragePermission = false
    private var pendingAfterPermissions: (() -> Unit)? = null

    companion object {
        private const val REQUEST_NOTIFICATION_PERMISSION = 4101
        private const val REQUEST_LEGACY_STORAGE_PERMISSION = 4102
        private const val REQUEST_OVERLAY_PERMISSION = 4103
        const val EXTRA_OPEN_QUALITY_CHOOSER = "com.me.downloader.OPEN_QUALITY_CHOOSER"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isExternalLinkIntent(intent)) {
            runAfterRequiredPermissions { handleExternalIntent(intent) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handled = false
        permissionFlowStarted = false
        if (isExternalLinkIntent(intent)) {
            runAfterRequiredPermissions { handleExternalIntent(intent) }
        }
    }

    /**
     * Ask only for runtime permissions that are genuinely relevant to this download flow.
     * Denial never blocks link analysis or queueing; Android may simply hide notifications
     * or prevent legacy public-folder writes on older Android releases.
     */
    private fun runAfterRequiredPermissions(action: () -> Unit) {
        if (permissionFlowStarted) return
        permissionFlowStarted = true
        pendingAfterPermissions = action
        requestNextRequiredPermission()
    }

    private fun requestNextRequiredPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !askedNotificationPermission
        ) {
            askedNotificationPermission = true
            requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQUEST_NOTIFICATION_PERMISSION
            )
            return
        }

        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED &&
            !askedLegacyStoragePermission
        ) {
            askedLegacyStoragePermission = true
            requestPermissions(
                arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
                REQUEST_LEGACY_STORAGE_PERMISSION
            )
            return
        }

        val action = pendingAfterPermissions
        pendingAfterPermissions = null
        action?.invoke()
    }

    @Deprecated("Deprecated in Android API; retained for compatibility with the Activity base class")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_NOTIFICATION_PERMISSION ||
            requestCode == REQUEST_LEGACY_STORAGE_PERMISSION
        ) {
            // Continue even if denied. The app must not trap the user in a permission loop.
            requestNextRequiredPermission()
        }
    }

    private fun isExternalLinkIntent(candidate: Intent?): Boolean {
        return when (candidate?.action) {
            Intent.ACTION_VIEW,
            Intent.ACTION_SEND,
            Intent.ACTION_SEND_MULTIPLE,
            Intent.ACTION_PROCESS_TEXT -> true
            else -> false
        }
    }

    private fun handleExternalIntent(incoming: Intent?) {
        if (handled || incoming == null) return
        val url = extractSupportedUrl(incoming)
        if (url == null) {
            handled = true
            Toast.makeText(this, "No supported video link was found. Try Share → MyDownloader or paste the link.", Toast.LENGTH_LONG).show()
            promptForLink()
            return
        }
        handled = true
        if (incoming.getBooleanExtra(EXTRA_OPEN_QUALITY_CHOOSER, false)) {
            analyzeAndChoose(url)
        } else {
            showFloatingButton(url)
        }
    }

    /** Show an explicit, dismissible overlay only after a user shares a valid video URL. */
    private fun showFloatingButton(url: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            try {
                val permissionIntent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivityForResult(permissionIntent, REQUEST_OVERLAY_PERMISSION)
            } catch (_: Exception) {
                // If this device does not expose the overlay settings screen, keep the
                // normal, visible quality chooser as a safe fallback.
                analyzeAndChoose(url)
            }
            return
        }
        startFloatingService(url)
    }

    private fun startFloatingService(url: String) {
        val serviceIntent = Intent(this, FloatingLinkService::class.java)
            .putExtra(FloatingLinkService.EXTRA_URL, url)
        try {
            // The activity is visible because the user just shared the URL; a regular
            // started service is sufficient for this short-lived overlay controller.
            startService(serviceIntent)
            Toast.makeText(this, "Floating download button is ready", Toast.LENGTH_SHORT).show()
            finish()
        } catch (_: Exception) {
            // Do not lose the shared URL if the OS blocks service startup.
            analyzeAndChoose(url)
        }
    }

    @Deprecated("Deprecated by Android; retained for compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_OVERLAY_PERMISSION) {
            val url = extractSupportedUrl(intent)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)) {
                if (url != null) startFloatingService(url) else finish()
            } else if (url != null) {
                analyzeAndChoose(url)
            } else {
                finish()
            }
        }
    }

    /**
     * Different apps put shared URLs in different places. Read only text/URL payloads
     * explicitly delivered to this exported share target; never inspect other apps' UI.
     */
    private fun extractSupportedUrl(incoming: Intent): String? {
        val candidates = linkedSetOf<String>()

        incoming.dataString?.let(candidates::add)
        incoming.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.let(candidates::add)
        incoming.getStringExtra(Intent.EXTRA_HTML_TEXT)?.let(candidates::add)
        incoming.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.let(candidates::add)

        // Some share providers populate ClipData instead of EXTRA_TEXT.
        incoming.clipData?.let { clip ->
            for (index in 0 until clip.itemCount) {
                val item = clip.getItemAt(index)
                item.text?.toString()?.let(candidates::add)
                item.htmlText?.let(candidates::add)
                item.uri?.toString()?.let(candidates::add)
            }
        }

        // ACTION_SEND_MULTIPLE providers may also place text values in the extras list.
        @Suppress("DEPRECATION")
        val multiple = incoming.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT)
        multiple?.forEach { it?.toString()?.let(candidates::add) }

        return candidates.asSequence()
            .mapNotNull { UrlValidator.extractFirstSupportedUrl(it) }
            .firstOrNull()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || handled || isExternalLinkIntent(intent) || permissionFlowStarted) return
        runAfterRequiredPermissions {
            if (!handled && !isFinishing) {
                handled = true
                checkClipboardWithRetry(attempt = 0)
            }
        }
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
            UrlValidator.extractFirstSupportedUrl(text)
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
                val url = UrlValidator.extractFirstSupportedUrl(input.text?.toString())
                if (url != null) {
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
