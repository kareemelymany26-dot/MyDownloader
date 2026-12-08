package com.me.downloader.data.extractor

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Facebook "share" links (facebook.com/share/r/...) and fb.watch links are redirects.
 * Resolve them to the real video URL (best effort; falls back to the original link).
 */
class ShareLinkResolver(private val client: OkHttpClient) {

    suspend fun resolve(url: String): String {
        if (!needsResolving(url)) return url
        return withContext(Dispatchers.IO) {
            try {
                val shortClient = client.newBuilder()
                    .callTimeout(10, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .build()
                val request = Request.Builder().url(url).get().build()
                shortClient.newCall(request).execute().use { response ->
                    val finalUrl = response.request.url.toString()
                    val usable = finalUrl.contains("facebook.com", ignoreCase = true) &&
                        !finalUrl.contains("/login", ignoreCase = true) &&
                        !finalUrl.contains("/share/", ignoreCase = true)
                    if (usable) finalUrl else url
                }
            } catch (t: Throwable) {
                url
            }
        }
    }

    private fun needsResolving(url: String): Boolean {
        return try {
            val uri = URI(url.trim())
            val host = uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return false
            val path = uri.path.orEmpty()
            host == "fb.watch" ||
                ((host == "facebook.com" || host == "fb.com") && path.startsWith("/share/"))
        } catch (t: Throwable) {
            false
        }
    }
}
