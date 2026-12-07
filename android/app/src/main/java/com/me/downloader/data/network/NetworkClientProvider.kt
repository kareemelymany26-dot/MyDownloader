package com.me.downloader.data.network

import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class CachedDns(
    private val ttlMillis: Long = TimeUnit.MINUTES.toMillis(10)
) : Dns {
    private data class CacheEntry(val addresses: List<InetAddress>, val expiresAtMs: Long)

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    override fun lookup(hostname: String): List<InetAddress> {
        val now = System.currentTimeMillis()
        val cached = cache[hostname]
        if (cached != null && cached.expiresAtMs > now && cached.addresses.isNotEmpty()) {
            return cached.addresses
        }
        val resolved = Dns.SYSTEM.lookup(hostname)
        if (resolved.isNotEmpty()) {
            cache[hostname] = CacheEntry(resolved, now + ttlMillis)
        }
        return resolved
    }

    fun clear() = cache.clear()
}

object NetworkClientProvider {
    val cachedDns = CachedDns()

    val connectionPool = ConnectionPool(
        maxIdleConnections = 16,
        keepAliveDuration = 5,
        timeUnit = TimeUnit.MINUTES
    )

    val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(connectionPool)
            .dns(cachedDns)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { chain ->
                val original = chain.request()
                // Only add a default User-Agent when the caller did not set one.
                // NewPipeExtractor sets its own client-specific User-Agent; overriding it breaks YouTube.
                val request = if (original.header("User-Agent") == null) {
                    original.newBuilder()
                        .header(
                            "User-Agent",
                            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
                        )
                        .build()
                } else {
                    original
                }
                chain.proceed(request)
            }
            .build()
    }

    /**
     * Client used only for file transfers. HTTP/2 would multiplex all parallel range requests
     * over a single TCP connection; forcing HTTP/1.1 gives every worker its own connection.
     * It shares the pool, DNS cache and interceptors of [okHttpClient].
     */
    val downloadClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    }
}
