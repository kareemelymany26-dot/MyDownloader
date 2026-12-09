package com.me.downloader

import com.me.downloader.data.extractor.UrlValidator
import com.me.downloader.domain.model.SupportedPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlValidatorTest {

    @Test
    fun detectsAllFiveSupportedPlatforms() {
        assertEquals(SupportedPlatform.YOUTUBE, UrlValidator.detectPlatform("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals(SupportedPlatform.YOUTUBE, UrlValidator.detectPlatform("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals(SupportedPlatform.TIKTOK, UrlValidator.detectPlatform("https://www.tiktok.com/@creator/video/1234567890"))
        assertEquals(SupportedPlatform.FACEBOOK, UrlValidator.detectPlatform("https://fb.watch/abc123/"))
        assertEquals(SupportedPlatform.INSTAGRAM, UrlValidator.detectPlatform("https://www.instagram.com/reel/Cxyz123/"))
        assertEquals(SupportedPlatform.X_TWITTER, UrlValidator.detectPlatform("https://x.com/user/status/1800000000"))
    }

    @Test
    fun rejectsUnsupportedAndNonHttpUrls() {
        assertEquals(SupportedPlatform.UNSUPPORTED, UrlValidator.detectPlatform("https://example.com/video.mp4"))
        assertEquals(SupportedPlatform.UNSUPPORTED, UrlValidator.detectPlatform("ftp://youtube.com/watch?v=123"))
        assertFalse(UrlValidator.isValidSupportedUrl("not a url"))
        assertTrue(UrlValidator.isValidSupportedUrl("https://x.com/i/status/123"))
    }

    @Test
    fun extractsSupportedUrlFromMixedSharedText() {
        val text = "Check this page https://example.com and video https://youtu.be/abc123"
        assertEquals("https://youtu.be/abc123", UrlValidator.extractFirstSupportedUrl(text))
    }

    @Test
    fun returnsNullWhenSharedTextHasNoSupportedUrl() {
        assertEquals(null, UrlValidator.extractFirstSupportedUrl("https://example.com/article"))
    }

    @Test
    fun canonicalizesTrackingParametersForDuplicateDetection() {
        val a = UrlValidator.canonicalize("https://www.youtube.com/watch?v=abc&si=xyz123&utm_source=share")
        val b = UrlValidator.canonicalize("https://m.youtube.com/watch?v=abc")
        assertEquals(a, b)
    }
}
