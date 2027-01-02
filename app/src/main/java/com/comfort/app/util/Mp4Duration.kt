package com.comfort.app.util

import android.content.Context
import com.comfort.app.data.GalleryDlPreferences
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * An MP4's length from its movie header ("mvhd"), for the Configure sheet's GIF when the site
 * doesn't give one. Android's MediaMetadataRetriever returns nothing for some files that have it
 * (X's GIFs, `video.twimg.com/tweet_video/…`). Only the first 64 KB are fetched, and the last
 * 64 KB when the header is at the end of the file.
 */
object Mp4Duration {
    private const val CHUNK = 64 * 1024

    private val baseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    @Volatile private var cachedProxy: Pair<String, OkHttpClient>? = null

    private fun clientFor(context: Context?): OkHttpClient? {
        val proxyUrl = context?.let { GalleryDlPreferences.getEffectiveProxyUrl(it) }.orEmpty().trim()
        if (proxyUrl.isEmpty()) return baseClient
        cachedProxy?.let { (k, c) -> if (k == proxyUrl) return c }
        val cfg = PostTranslator.proxyConfigFor(proxyUrl) ?: return null
        val built = baseClient.newBuilder()
            .proxy(cfg.proxy)
            .apply {
                if (cfg.username != null) {
                    proxyAuthenticator { _, response ->
                        if (response.request.header("Proxy-Authorization") != null) return@proxyAuthenticator null
                        val cred = Credentials.basic(cfg.username, cfg.password.orEmpty())
                        response.request.newBuilder().header("Proxy-Authorization", cred).build()
                    }
                }
            }
            .build()
        cachedProxy = proxyUrl to built
        return built
    }

    /** Blocking; null when the file can't be fetched or has no movie header in either end. */
    fun fromUrl(context: Context?, url: String): Long? {
        val client = clientFor(context) ?: return null
        val (head, total) = fetch(client, url, "bytes=0-${CHUNK - 1}", requirePartial = false) ?: return null
        parse(head)?.let { return it }
        if (total == null || total <= CHUNK) return null
        return fetch(client, url, "bytes=${total - CHUNK}-", requirePartial = true)?.first?.let(::parse)
    }

    /** The movie header's length in [bytes] (any part of a file), in milliseconds. */
    internal fun parse(bytes: ByteArray): Long? {
        var from = 0
        while (true) {
            val at = indexOf(bytes, MVHD, from).takeIf { it >= 0 } ?: return null
            from = at + 1
            val version = bytes.getOrNull(at + 4)?.toInt() ?: return null
            val minBoxSize = when (version) {
                0 -> 108L
                1 -> 120L
                else -> continue
            }
            // Validate 4-byte box size before "mvhd" (0 = to EOF, 1 = 64-bit largesize, else >= minBoxSize)
            // and the 3-byte flags field (must be 0 for mvhd) to reject accidental matches in mdat.
            val boxSize = int(bytes, at - 4) ?: continue
            if (boxSize != 0L && boxSize != 1L && boxSize < minBoxSize) continue
            if (at + 7 >= bytes.size || bytes[at + 5].toInt() != 0 || bytes[at + 6].toInt() != 0 || bytes[at + 7].toInt() != 0) continue

            val (timescale, duration) = when (version) {
                0 -> int(bytes, at + 16) to int(bytes, at + 20)
                1 -> int(bytes, at + 24) to long(bytes, at + 28)
                else -> continue
            }
            if (timescale == null || duration == null || timescale <= 0L || duration <= 0L) continue
            // ISO/IEC 14496-12 §8.2.2.2 indeterminate-duration sentinels.
            if (version == 0 && duration == 0xFFFFFFFFL) continue
            if (version == 1 && duration == -1L) continue
            val wholeSec = duration / timescale
            val rem = duration % timescale
            if (wholeSec > Long.MAX_VALUE / 1000L) continue
            return wholeSec * 1000L + (rem * 1000L) / timescale
        }
    }

    private val MVHD = "mvhd".toByteArray()

    private fun fetch(client: OkHttpClient, url: String, range: String, requirePartial: Boolean): Pair<ByteArray, Long?>? = runCatching {
        var current = URL(url)
        repeat(4) {
            if (!current.protocol.equals("http", ignoreCase = true) && !current.protocol.equals("https", ignoreCase = true)) {
                return@runCatching null
            }
            val req = Request.Builder()
                .url(current)
                .header("Range", range)
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.code in 300..399) {
                    val loc = resp.header("Location") ?: return@runCatching null
                    current = URL(current, loc)
                    return@use
                }
                val code = resp.code
                if (requirePartial) {
                    if (code != 206) return@runCatching null
                } else if (code != 200 && code != 206) {
                    return@runCatching null
                }
                val total = resp.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                    ?: resp.body?.contentLength()?.takeIf { code == 200 && it > 0 }
                val bytes = resp.body?.byteStream()?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (out.size() < CHUNK) {
                        val n = input.read(buffer, 0, minOf(buffer.size, CHUNK - out.size()))
                        if (n < 0) break
                        out.write(buffer, 0, n)
                    }
                    out.toByteArray()
                } ?: return@runCatching null
                return@runCatching bytes to total
            }
        }
        null
    }.getOrNull()

    private fun indexOf(bytes: ByteArray, target: ByteArray, from: Int): Int {
        outer@ for (i in from..bytes.size - target.size) {
            for (j in target.indices) if (bytes[i + j] != target[j]) continue@outer
            return i
        }
        return -1
    }

    private fun int(bytes: ByteArray, at: Int): Long? {
        if (at < 0 || at + 4 > bytes.size) return null
        var value = 0L
        for (i in 0 until 4) value = (value shl 8) or (bytes[at + i].toLong() and 0xFF)
        return value
    }

    private fun long(bytes: ByteArray, at: Int): Long? {
        val high = int(bytes, at) ?: return null
        val low = int(bytes, at + 4) ?: return null
        return (high shl 32) or low
    }
}
