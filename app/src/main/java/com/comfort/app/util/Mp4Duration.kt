package com.comfort.app.util

import java.net.HttpURLConnection
import java.net.URL

/**
 * An MP4's length from its movie header ("mvhd"), for the Configure sheet's GIF when the site
 * doesn't give one. Android's MediaMetadataRetriever returns nothing for some files that have it
 * (X's GIFs, `video.twimg.com/tweet_video/…`). Only the first 64 KB are fetched, and the last
 * 64 KB when the header is at the end of the file.
 */
object Mp4Duration {
    private const val CHUNK = 64 * 1024

    /** Blocking; null when the file can't be fetched or has no movie header in either end. */
    fun fromUrl(url: String): Long? {
        val (head, total) = fetch(url, "bytes=0-${CHUNK - 1}") ?: return null
        parse(head)?.let { return it }
        if (total == null || total <= CHUNK) return null
        return fetch(url, "bytes=${total - CHUNK}-")?.first?.let(::parse)
    }

    /** The movie header's length in [bytes] (any part of a file), in milliseconds. */
    internal fun parse(bytes: ByteArray): Long? {
        var from = 0
        while (true) {
            val at = indexOf(bytes, MVHD, from).takeIf { it >= 0 } ?: return null
            from = at + 1
            val version = bytes.getOrNull(at + 4)?.toInt() ?: return null
            val (timescale, duration) = when (version) {
                0 -> int(bytes, at + 16) to int(bytes, at + 20)
                1 -> int(bytes, at + 24) to long(bytes, at + 28)
                else -> continue
            }
            if (timescale == null || duration == null || timescale <= 0L || duration <= 0L) continue
            return duration * 1000 / timescale
        }
    }

    private val MVHD = "mvhd".toByteArray()

    private fun fetch(url: String, range: String): Pair<ByteArray, Long?>? = runCatching {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 6_000
            connection.readTimeout = 6_000
            connection.setRequestProperty("Range", range)
            val code = connection.responseCode
            if (code != 200 && code != 206) return@runCatching null
            // "bytes 0-65535/57329": the size after the slash.
            val total = connection.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                ?: connection.contentLengthLong.takeIf { code == 200 && it > 0 }
            val bytes = connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                // A server ignoring the range sends the whole file: only the first chunk is read.
                while (out.size() < CHUNK) {
                    val n = input.read(buffer, 0, minOf(buffer.size, CHUNK - out.size()))
                    if (n < 0) break
                    out.write(buffer, 0, n)
                }
                out.toByteArray()
            }
            bytes to total
        } finally {
            connection.disconnect()
        }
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
