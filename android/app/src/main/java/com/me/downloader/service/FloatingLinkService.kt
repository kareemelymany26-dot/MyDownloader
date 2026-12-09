package com.me.downloader.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.widget.Toast
import com.me.downloader.ui.QuickDownloadActivity

/**
 * User-visible floating shortcut. It is created only after the user shares a supported
 * URL with MyDownloader; it does not watch the clipboard or inspect other apps.
 */
class FloatingLinkService : Service() {
    companion object {
        const val EXTRA_URL = "com.me.downloader.FLOATING_URL"
    }

    private var windowManager: WindowManager? = null
    private var floatingView: View? = null
    private var currentUrl: String? = null
    private var params: WindowManager.LayoutParams? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val url = intent?.getStringExtra(EXTRA_URL)
        if (url.isNullOrBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }
        currentUrl = url
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow display over other apps to use the floating button", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }
        showOverlay()
        return START_NOT_STICKY
    }

    private fun showOverlay() {
        if (floatingView != null) removeOverlay()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(8), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.rgb(28, 38, 54))
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), Color.rgb(100, 160, 255))
            }
            elevation = dp(8).toFloat()
        }
        val action = TextView(this).apply {
            text = "⬇  MyDownloader"
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(4), dp(4), dp(10), dp(4))
            setOnClickListener {
                val link = currentUrl ?: return@setOnClickListener
                val launch = Intent(this@FloatingLinkService, QuickDownloadActivity::class.java)
                    .setAction(Intent.ACTION_VIEW)
                    .setData(android.net.Uri.parse(link))
                    .putExtra(QuickDownloadActivity.EXTRA_OPEN_QUALITY_CHOOSER, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                removeOverlay()
                stopSelf()
                startActivity(launch)
            }
        }
        val close = TextView(this).apply {
            text = "✕"
            setTextColor(Color.LTGRAY)
            textSize = 16f
            setPadding(dp(8), dp(2), dp(4), dp(2))
            contentDescription = "Dismiss floating button"
            setOnClickListener { stopSelf() }
        }
        container.addView(action)
        container.addView(close)

        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(16)
            y = dp(150)
        }
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragged = false
        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = lp.x; startY = lp.y; dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (kotlin.math.abs(dx) > dp(5) || kotlin.math.abs(dy) > dp(5)) dragged = true
                    if (dragged) {
                        lp.x = (startX - dx).coerceAtLeast(0)
                        lp.y = (startY + dy).coerceAtLeast(0)
                        windowManager?.updateViewLayout(container, lp)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> dragged
                else -> false
            }
        }
        try {
            windowManager?.addView(container, lp)
            floatingView = container
            params = lp
        } catch (_: Exception) {
            stopSelf()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun removeOverlay() {
        val view = floatingView ?: return
        try { windowManager?.removeView(view) } catch (_: Exception) { }
        floatingView = null
        params = null
    }

    override fun onDestroy() {
        removeOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
