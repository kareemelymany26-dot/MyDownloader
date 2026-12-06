package com.me.downloader.data.extractor

import com.me.downloader.domain.model.MediaContainer
import com.me.downloader.domain.model.StreamOption
import com.me.downloader.domain.model.SupportedPlatform
import com.me.downloader.domain.model.VideoMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Last-resort extractor for public Facebook/Instagram pages: reads the direct video links that the
 * page itself exposes (JSON fields and og:video tags). Used only when yt-dlp fails.
 */
class HtmlVideoScraper(private val client: OkHttpClient) {

    suspend fun extract(
        url: String,
        canonicalUrl: String,
        platform: SupportedPlatform
    ): VideoMetadata = withContext(Dispatchers.IO) {
        val html = fetch(url)

        val hd = firstJsonUrl(html, listOf("browser_native_hd_url", "playable_url_quality_hd", "hd_src"))
        val sd = firstJsonUrl(html, listOf("browser_native_sd_url", "playable_url", "sd_src"))
        val og = metaContent(html, Regex("""<meta[^>]+property=["']og:video(?::secure_url|:url)?["'][^>]*content=["']([^"']+)["']""", RegexOption.IGNORE_CASE))
            ?.let { unescape(it) }

        val options = mutableListOf<StreamOption>()
        hd?.let { options += option("html_hd", "HD", 720, it) }
        sd?.takeIf { it != hd }?.let { options += option("html_sd", "SD", 360, it) }
        if (options.isEmpty() && og != null) {
            options += option("html_og", "Best", 480, og)
        }
        if (options.isEmpty()) {
            throw IllegalStateException("No public video link found on the page (it may be private or require login)")
        }

        val title = metaContent(html, Regex("""<meta[^>]+property=["']og:title["'][^>]*content=["']([^"']*)["']""", RegexOption.IGNORE_CASE))
            ?.let { unescape(it) }
            ?.takeIf { it.isNotBlank() }
            ?: "${platform.displayName} Video"
        val thumb = metaContent(html, Regex("""<meta[^>]+property=["']og:image["'][^>]*content=["']([^"']+)["']""", RegexOption.IGNORE_CASE))
            ?.let { unescape(it) }

        VideoMetadata(
            canonicalUrl = canonicalUrl,
            originalUrl = url,
            title = title,
            uploader = "",
            thumbnailUrl = thumb,
            durationSeconds = 0L,
            platform = platform,
            streamOptions = options
        )
    }

    private fun option(id: String, label: String, height: Int, link: String) = StreamOption(
        id = id,
        qualityLabel = label,
        heightPx = height,
        container = MediaContainer.MP4,
        videoUrl = link,
        audioUrl = null,
        estimatedBytes = 0L,
        bitrateBps = 0L,
        requiresMux = false
    )

    private fun fetch(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            )
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Accept", "text/html,application/xhtml+xml")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code} while loading the page")
            return response.body?.string().orEmpty()
        }
    }

    private fun firstJsonUrl(html: String, keys: List<String>): String? {
        for (key in keys) {
            val match = Regex(""""$key"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(html) ?: continue
            val value = unescape(match.groupValues[1])
            if (value.startsWith("http")) return value
        }
        return null
    }

    private fun metaContent(html: String, regex: Regex): String? = regex.find(html)?.groupValues?.getOrNull(1)

    private fun unescape(raw: String): String {
        var out = raw.replace("\\/", "/")
        out = Regex("""\\u([0-9a-fA-F]{4})""").replace(out) { m ->
            m.groupValues[1].toInt(16).toChar().toString()
        }
        return out.replace("&amp;", "&")
    }
}
