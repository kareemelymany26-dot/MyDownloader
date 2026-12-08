package com.me.downloader.data.extractor

import android.util.LruCache
import com.me.downloader.domain.model.VideoMetadata
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class MetadataCache(
    maxEntries: Int = 64,
    private val ttlMillis: Long = TimeUnit.MINUTES.toMillis(20)
) {
    private val cache = LruCache<String, VideoMetadata>(maxEntries)
    private val inflight = ConcurrentHashMap<String, Deferred<VideoMetadata?>>()

    fun get(canonicalUrl: String): VideoMetadata? {
        val entry = cache.get(canonicalUrl) ?: return null
        if (System.currentTimeMillis() - entry.fetchedAtEpochMs > ttlMillis) {
            cache.remove(canonicalUrl)
            return null
        }
        return entry
    }

    fun put(metadata: VideoMetadata) {
        cache.put(metadata.canonicalUrl, metadata)
    }

    suspend fun getOrCoalesce(
        canonicalUrl: String,
        forceRefresh: Boolean,
        fetcher: suspend () -> VideoMetadata
    ): VideoMetadata = coroutineScope {
        if (!forceRefresh) {
            get(canonicalUrl)?.let { return@coroutineScope it }
        }
        val existing = inflight[canonicalUrl]
        if (existing != null) {
            existing.await()?.let { return@coroutineScope it }
        }
        val deferred = async {
            try {
                val result = fetcher()
                put(result)
                result
            } finally {
                inflight.remove(canonicalUrl)
            }
        }
        inflight[canonicalUrl] = deferred
        deferred.await()!!
    }

    fun clear() {
        cache.evictAll()
    }
}
