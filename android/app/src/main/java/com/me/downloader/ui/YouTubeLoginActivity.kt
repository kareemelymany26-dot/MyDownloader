package com.me.downloader.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.me.downloader.data.extractor.CookieVault

/**
 * One-time YouTube / Google sign-in inside the app. The session cookies are read from the
 * WebView, converted to Netscape format, stored encrypted by [CookieVault] and then wiped
 * from the WebView. yt-dlp uses them afterwards, so the user never has to sign in again.
 */
class YouTubeLoginActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val cookies = CookieManager.getInstance()
        if (savedInstanceState == null) {
            // Start clean so the user can pick any Google account.
            cookies.removeAllCookies(null)
        }
        cookies.setAcceptCookie(true)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        val hint = TextView(this).apply {
            text = "Sign in below. When the YouTube home page appears, tap \"Save sign-in\"."
            setTextColor(Color.BLACK)
            setPadding(32, 24, 32, 24)
        }
        webView = WebView(this)
        val save = Button(this).apply {
            text = "Save sign-in"
            setOnClickListener { saveSession() }
        }
        root.addView(
            hint,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        root.addView(webView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(
            save,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            userAgentString = USER_AGENT
        }
        cookies.setAcceptThirdPartyCookies(webView, true)
        webView.webViewClient = WebViewClient()

        onBackPressedDispatcher.addCallback(this) {
            if (webView.canGoBack()) webView.goBack() else finish()
        }

        if (savedInstanceState == null) {
            webView.loadUrl(LOGIN_URL)
        } else {
            webView.restoreState(savedInstanceState)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }

    private fun saveSession() {
        val netscape = buildNetscapeCookies()
        if (netscape == null) {
            Toast.makeText(
                this,
                "Sign-in not detected yet. Finish signing in until YouTube opens, then try again.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        runCatching { CookieVault.importCookieText(this, netscape) }
            .onSuccess {
                val cookies = CookieManager.getInstance()
                cookies.removeAllCookies(null)
                cookies.flush()
                Toast.makeText(this, "Signed in. Session saved encrypted on this device.", Toast.LENGTH_LONG).show()
                setResult(RESULT_OK)
                finish()
            }
            .onFailure {
                Toast.makeText(this, it.message ?: "Could not save the sign-in", Toast.LENGTH_LONG).show()
            }
    }

    private fun buildNetscapeCookies(): String? {
        val manager = CookieManager.getInstance()
        manager.flush()
        val youtube = manager.getCookie("https://www.youtube.com").orEmpty()
        val google = manager.getCookie("https://accounts.google.com").orEmpty()
        val combined = "$youtube;$google"
        if (!combined.contains("SAPISID") && !combined.contains("__Secure-3PSID")) return null

        val expiry = System.currentTimeMillis() / 1000L + 365L * 24L * 3600L
        val out = StringBuilder("# Netscape HTTP Cookie File\n")
        fun append(domain: String, raw: String) {
            raw.split(";")
                .map { it.trim() }
                .filter { it.contains("=") }
                .forEach { pair ->
                    val name = pair.substringBefore("=")
                    val value = pair.substringAfter("=")
                    out.append(domain).append('\t').append("TRUE").append('\t').append('/').append('\t')
                        .append("TRUE").append('\t').append(expiry).append('\t')
                        .append(name).append('\t').append(value).append('\n')
                }
        }
        append(".youtube.com", youtube)
        append(".google.com", google)
        return out.toString()
    }

    private companion object {
        const val LOGIN_URL =
            "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2F"
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
