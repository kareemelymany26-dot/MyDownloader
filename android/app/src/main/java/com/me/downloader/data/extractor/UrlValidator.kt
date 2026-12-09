package com.me.downloader.data.extractor

import com.me.downloader.domain.model.SupportedPlatform
import java.net.URI

object UrlValidator {

    private val urlRegex = Regex(
        """https?://[^\s/$.?#].[^\s]*""",
        RegexOption.IGNORE_CASE
    )

    fun extractFirstHttpUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return urlRegex.find(text.trim())?.value?.trimEnd('.', ',', ')', ']', '"', '\'')
    }

    /** Returns the first supported URL, skipping unrelated URLs in shared text. */
    fun extractFirstSupportedUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return urlRegex.findAll(text).asSequence()
            .map { it.value.trimEnd('.', ',', ')', ']', '"', '\'') }
            .firstOrNull(::isValidSupportedUrl)
    }

    fun detectPlatform(rawUrl: String): SupportedPlatform {
        val host = parseNormalizedHost(rawUrl) ?: return SupportedPlatform.UNSUPPORTED
        return when {
            host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be" || host == "youtube-nocookie.com" ->
                SupportedPlatform.YOUTUBE
            host == "tiktok.com" || host.endsWith(".tiktok.com") ->
                SupportedPlatform.TIKTOK
            host == "facebook.com" || host.endsWith(".facebook.com") || host == "fb.watch" || host == "fb.com" ->
                SupportedPlatform.FACEBOOK
            host == "instagram.com" || host.endsWith(".instagram.com") || host == "instagr.am" ->
                SupportedPlatform.INSTAGRAM
            host == "x.com" || host.endsWith(".x.com") || host == "twitter.com" || host.endsWith(".twitter.com") || host == "t.co" ->
                SupportedPlatform.X_TWITTER
            else -> SupportedPlatform.UNSUPPORTED
        }
    }

    fun canonicalize(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        return runCatching {
            val uri = URI(trimmed)
            val scheme = (uri.scheme ?: "https").lowercase()
            val host = (uri.host ?: "").lowercase().removePrefix("www.").removePrefix("m.")
            val path = uri.path.orEmpty().trimEnd('/')
            val query = uri.query
                ?.split("&")
                ?.filterNot { param ->
                    val key = param.substringBefore("=").lowercase()
                    key.startsWith("utm_") || key in setOf("si", "igsh", "fbclid", "s", "t")
                }
                ?.sorted()
                ?.joinToString("&")
                ?.takeIf { it.isNotBlank() }
            buildString {
                append(scheme).append("://").append(host).append(path)
                if (query != null) append("?").append(query)
            }
        }.getOrDefault(trimmed)
    }

    fun isValidSupportedUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return false
        return detectPlatform(trimmed) != SupportedPlatform.UNSUPPORTED
    }

    private fun parseNormalizedHost(rawUrl: String): String? {
        return runCatching {
            val uri = URI(rawUrl.trim())
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return null
            uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.")
        }.getOrNull()
    }
}
