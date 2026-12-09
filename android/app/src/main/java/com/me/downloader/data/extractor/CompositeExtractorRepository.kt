package com.me.downloader.data.extractor

import com.me.downloader.domain.model.SupportedPlatform
import com.me.downloader.domain.model.VideoMetadata
import com.me.downloader.domain.repository.ExtractionResult
import com.me.downloader.domain.repository.ExtractorRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

class CompositeExtractorRepository(
    private val youTubeExtractor: YouTubeExtractor,
    private val ytDlpExtractor: YtDlpExtractor,
    private val metadataCache: MetadataCache,
    private val linkResolver: ShareLinkResolver? = null,
    private val htmlScraper: HtmlVideoScraper? = null
) : ExtractorRepository {

    override suspend fun analyzeUrl(rawUrl: String, forceRefresh: Boolean): ExtractionResult {
        val firstUrl = UrlValidator.extractFirstHttpUrl(rawUrl) ?: rawUrl.trim()
        val platform = UrlValidator.detectPlatform(firstUrl)
        if (platform == SupportedPlatform.UNSUPPORTED) {
            return ExtractionResult.Failure(
                reason = "Unsupported or invalid URL. Supported platforms: YouTube, TikTok, Facebook, Instagram, X.",
                isUnsupportedUrl = true
            )
        }

        // Facebook share/short links are redirects; resolve to the real video link first (best effort).
        val extracted = linkResolver?.resolve(firstUrl) ?: firstUrl
        val canonical = UrlValidator.canonicalize(extracted)

        return try {
            val metadata = retryOnceIfTransient {
                metadataCache.getOrCoalesce(canonical, forceRefresh) {
                    when (platform) {
                        SupportedPlatform.YOUTUBE -> firstSuccess(
                            primary = {
                                youTubeExtractor.extract(extracted, canonical).also {
                                    check(it.streamOptions.isNotEmpty()) { "NewPipe returned no streams" }
                                }
                            },
                            fallback = { ytDlpExtractor.extract(extracted, canonical, SupportedPlatform.YOUTUBE) }
                        )
                        SupportedPlatform.FACEBOOK,
                        SupportedPlatform.INSTAGRAM -> firstSuccess(
                            primary = { ytDlpExtractor.extract(extracted, canonical, platform) },
                            fallback = {
                                val scraper = htmlScraper ?: error("Page scraper unavailable")
                                scraper.extract(extracted, canonical, platform)
                            }
                        )
                        SupportedPlatform.TIKTOK,
                        SupportedPlatform.X_TWITTER -> ytDlpExtractor.extract(extracted, canonical, platform)
                        SupportedPlatform.UNSUPPORTED -> error("Unsupported platform")
                    }
                }
            }
            if (metadata.streamOptions.isEmpty()) {
                ExtractionResult.Failure("No downloadable media streams were found (the video may be private, DRM-protected, or unavailable).")
            } else {
                ExtractionResult.Success(metadata)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val base = friendlyMessage(t)
            // Keep a short technical detail so the real cause can be diagnosed from a screenshot.
            val detail = if (base.startsWith("Extraction failed")) "" else "\n[${describe(t).take(140)}]"
            ExtractionResult.Failure(base + detail)
        }
    }

    /** Runs [primary]; if it fails, runs [fallback]. If both fail, reports both reasons. */
    private suspend fun <T> firstSuccess(primary: suspend () -> T, fallback: suspend () -> T): T {
        var firstError: Throwable? = null
        try {
            return primary()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            firstError = t
        }
        try {
            return fallback()
        } catch (e: CancellationException) {
            throw e
        } catch (second: Throwable) {
            throw BothEnginesFailed(firstError ?: second, second)
        }
    }

    /** Network hiccups are common on mobile: retry once before reporting a failure. */
    private suspend fun <T> retryOnceIfTransient(block: suspend () -> T): T {
        try {
            return block()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            if (!isTransient(t)) throw t
        }
        delay(1500)
        return block()
    }

    private fun isTransient(t: Throwable): Boolean {
        val m = describe(t).lowercase()
        return m.contains("timeout") || m.contains("timed out") || m.contains("connection reset") ||
            m.contains("unexpected end of stream") || m.contains("connection closed") ||
            m.contains("unable to resolve host")
    }

    override suspend fun clearCache() {
        metadataCache.clear()
    }

    private fun friendlyMessage(t: Throwable): String {
        val full = describe(t)
        val m = full.lowercase()
        return when {
            m.contains("not initialized") || m.contains("youtubedlexception") && m.contains("init") ->
                "The download engine failed to start. Fully close the app, reopen it, and try again."
            m.contains("sign in to confirm") || m.contains("not a bot") ->
                "YouTube is asking for a bot check on this network. Switch between Wi-Fi and mobile data (or try later) and retry."
            m.contains("age-restricted") || m.contains("age restricted") || m.contains("confirm your age") ->
                "This video is age-restricted and requires signing in."
            m.contains("private") || m.contains("login") || m.contains("log in") ||
                m.contains("cookies") || m.contains("members-only") || m.contains("members only") ->
                "Access denied: this video requires authentication or is private."
            m.contains("geo") || m.contains("country") || m.contains("not available in your") ->
                "This video is region-restricted and unavailable from your current network."
            m.contains("unsupported url") ->
                "This link type is not supported. Open the video in your browser and copy the link from the address bar."
            m.contains("unknownhost") || m.contains("unable to resolve host") || m.contains("timeout") ||
                m.contains("timed out") || m.contains("network is unreachable") || m.contains("connectexception") ->
                "No internet connection, or the server took too long to respond. Check your connection and try again."
            m.contains("404") || m.contains("unavailable") || m.contains("removed") || m.contains("deleted") ->
                "Video unavailable or removed by the source platform."
            else -> "Extraction failed: ${full.take(220).ifBlank { t::class.java.simpleName }}"
        }
    }
}

/** Thrown when both YouTube engines (NewPipe and yt-dlp) failed; keeps both messages for diagnosis. */
private class BothEnginesFailed(primary: Throwable, secondary: Throwable) :
    Exception("${describe(primary)} | ${describe(secondary)}")

/** Message of the throwable plus its causes (the real reason is often in a cause). */
private fun describe(t: Throwable): String {
    val parts = mutableListOf<String>()
    var cur: Throwable? = t
    var depth = 0
    while (cur != null && depth < 4) {
        val msg = cur.message?.trim().orEmpty()
        if (msg.isNotEmpty() && msg !in parts) parts += msg
        cur = cur.cause
        depth++
    }
    return parts.joinToString(" | ").ifBlank { t::class.java.simpleName }
}
