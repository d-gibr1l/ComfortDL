package com.comfort.app.util

import com.comfort.app.util.MediaSniffer.Caught
import com.comfort.app.util.MediaSniffer.HlsVariant
import com.comfort.app.util.MediaSniffer.Kind
import java.net.URI

/**
 * Pure URL, Content-Type, magic-byte, HLS master/media playlist, resolution, and candidate-ranking
 * classifiers delegated from [MediaSniffer.Companion].
 */
internal object MediaSnifferClassifier {

    // Smaller than this is a site's own sound or a placeholder clip, not what you came for.
    private const val MIN_MEDIA_BYTES = 150_000L
    // A picture needs one side this long and neither side shorter than MIN_IMAGE_SHORT_SIDE:
    // a 568×53 logo strip is long but no picture.
    private const val MIN_IMAGE_SIDE = 300
    private const val MIN_IMAGE_SHORT_SIDE = 150

    private val STREAM = Regex("""\.(m3u8|m3u|mpd)$""")
    private val SEGMENT = Regex("""\.(ts|m4s|cmfv|cmfa|aac)$""")
    private val VIDEO = Regex("""\.(mp4|webm|mov|mkv|m4v|3gp|flv|f4v|ogv|avi|wmv|mpeg)$""")
    private val AUDIO = Regex("""\.(mp3|m4a|ogg|opus|oga|wav|flac|weba|wma)$""")
    private val IMAGE = Regex("""\.(jpe?g|png|gif|webp|avif)$""")
    // Clearly not media, whatever its headers say: never worth a probe.
    private val NOT_MEDIA = Regex("""\.(js|mjs|css|json|html?|svg|ico|woff2?|ttf|otf|wasm|map|txt|xml|vtt|srt)$""")
    // "1440_2560", "1920x1080" in a file name; digits on either side mean it's part of an id.
    private val SIZE_IN_NAME = Regex("""(?<!\d)(\d{3,4})[x_×](\d{3,4})(?!\d)""")
    private val HEIGHT_IN_NAME = Regex("""(?<!\d)(\d{3,4})p(?![a-z])""")

    /** Ad and tracking hosts whose media is never what a page is about. */
    private val AD_HOSTS = listOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google",
        "imasdk.googleapis.com", "amazon-adsystem.com", "adnxs.com", "criteo.", "taboola.com",
        "outbrain.com", "pubmatic.com", "rubiconproject.com", "moatads.com", "scorecardresearch.com",
        "adsrvr.org", "teads.tv", "spotxchange.com", "springserve.com", "innovid.com",
        // Cookie-consent banners' own logos and pictures.
        "onetrust.com", "cookielaw.org", "cookiebot.com", "trustarc.com", "quantcast.com", "usercentrics.eu",
    )

    private val PIECE_PARAMS = Regex("""(?<=[?&])(?:bytestart|byteend)=\d*&?""")
    private val MIME_PARAM = Regex("""[?&]mime=(video|audio)""", RegexOption.IGNORE_CASE)
    private val HLS_RES = Regex("""RESOLUTION=(\d+)x(\d+)""")
    private val HLS_AVG_BW = Regex("""AVERAGE-BANDWIDTH=(\d+)""")
    private val HLS_BW = Regex("""(?<![-A-Z])BANDWIDTH=(\d+)""")

    /** The whole file for a URL that asks for one piece of it: Instagram's and Facebook's
     * players fetch a video as …mp4?…&bytestart=0&byteend=812345, a new URL per piece. */
    fun wholeFile(url: String): String {
        if (!url.contains("bytestart=") && !url.contains("byteend=")) return url
        return PIECE_PARAMS.replace(url, "").removeSuffix("&").removeSuffix("?")
    }

    /** What a URL is, from its path's extension; null for anything that isn't media. */
    fun kindOf(url: String): Kind? {
        if (!url.startsWith("http")) return null
        val path = url.substringBefore('#').substringBefore('?').lowercase()
        return when {
            STREAM.containsMatchIn(path) -> Kind.STREAM
            SEGMENT.containsMatchIn(path) -> Kind.SEGMENT
            VIDEO.containsMatchIn(path) -> Kind.VIDEO
            AUDIO.containsMatchIn(path) -> Kind.AUDIO
            IMAGE.containsMatchIn(path) -> Kind.IMAGE
            else -> null
        }
    }

    /** What a response's Content-Type says it is; null for anything that isn't media. */
    fun kindOfType(type: String): Kind? = when {
        "mpegurl" in type || "dash+xml" in type -> Kind.STREAM
        type.startsWith("video/") || type == "application/ogg" -> Kind.VIDEO
        type.startsWith("audio/") -> Kind.AUDIO
        else -> null
    }

    /** A request without a media extension that's still worth a probe: what a media element
     * sends (a Range request, a video/audio Accept, a mime= query), never a known non-media file. */
    fun looksLikeMedia(url: String, headers: Map<String, String>): Boolean {
        if (!url.startsWith("http")) return false
        val path = url.substringBefore('#').substringBefore('?').lowercase()
        if (NOT_MEDIA.containsMatchIn(path) || IMAGE.containsMatchIn(path)) return false
        for ((k, v) in headers) {
            if (k.equals("range", ignoreCase = true) && v.startsWith("bytes=")) return true
            if (k.equals("accept", ignoreCase = true) && (v.contains("video/", ignoreCase = true) || v.contains("audio/", ignoreCase = true))) return true
        }
        return MIME_PARAM.containsMatchIn(url)
    }

    /** What a file is from its first bytes, when its Content-Type doesn't say. */
    fun kindOfBytes(bytes: ByteArray, n: Int): Kind? {
        if (n < 4) return null
        fun at(i: Int) = bytes[i].toInt() and 0xFF
        val text = String(bytes, 0, minOf(n, 1024), Charsets.ISO_8859_1).removePrefix("\u00EF\u00BB\u00BF").trimStart(' ', '\t', '\r', '\n')
        if (text.startsWith("#EXTM3U")) return Kind.STREAM
        if (text.startsWith("<MPD") || (text.startsWith("<?xml") && text.contains("<MPD"))) return Kind.STREAM
        if (n >= 12 && String(bytes, 4, 4, Charsets.ISO_8859_1) == "ftyp") {
            val brand = String(bytes, 8, 4, Charsets.ISO_8859_1).lowercase()
            return if (brand.startsWith("m4a") || brand.startsWith("m4b")) Kind.AUDIO else Kind.VIDEO
        }
        if (at(0) == 0x1A && at(1) == 0x45 && at(2) == 0xDF && at(3) == 0xA3) return Kind.VIDEO
        if (text.startsWith("OggS")) return Kind.VIDEO
        if (text.startsWith("FLV")) return Kind.VIDEO
        if (text.startsWith("ID3") || (at(0) == 0xFF && (at(1) and 0xE0) == 0xE0 && (at(1) and 0x06) != 0)) return Kind.AUDIO
        return null
    }

    /** The qualities an HLS master playlist lists, best first. */
    fun hlsVariants(text: String, base: String): List<HlsVariant> {
        val lines = text.lines().map { it.trim() }
        val out = mutableListOf<HlsVariant>()
        for ((i, line) in lines.withIndex()) {
            if (!line.startsWith("#EXT-X-STREAM-INF:")) continue
            val attrs = line.substringAfter(':')
            val next = lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: continue
            val url = runCatching { URI(base).resolve(next.replace(" ", "%20")).toString() }.getOrNull() ?: continue
            val (w, h) = HLS_RES.find(attrs)?.destructured?.let { (a, b) ->
                (a.toIntOrNull() ?: 0) to (b.toIntOrNull() ?: 0)
            } ?: (0 to 0)
            val bandwidth = (HLS_AVG_BW.find(attrs) ?: HLS_BW.find(attrs))
                ?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            out += HlsVariant(url, w, h, bandwidth)
        }
        return out.distinctBy { it.url }
            .sortedWith(
                compareByDescending<HlsVariant> { minOf(it.width, it.height).takeIf { s -> s > 0 } ?: maxOf(it.width, it.height) }
                    .thenByDescending { it.bandwidth },
            )
    }

    fun defaultVariant(variants: List<HlsVariant>, cap: Int?): HlsVariant? {
        if (cap == null) return variants.firstOrNull()
        return variants.firstOrNull { v -> minOf(v.width, v.height).let { it in 1..cap } } ?: variants.lastOrNull()
    }

    fun hlsDuration(text: String): Double? {
        if (!text.contains("#EXT-X-ENDLIST")) return null
        var total = 0.0
        for (line in text.lineSequence()) {
            if (line.startsWith("#EXTINF:")) total += line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
        }
        return total.takeIf { it > 0 }
    }

    fun sizeOf(item: Caught): Pair<Int, Int>? {
        if (item.width > 0 && item.height > 0) return item.width to item.height
        val name = item.url.substringBefore('?').substringAfterLast('/')
        SIZE_IN_NAME.find(name)?.let { m -> return m.groupValues[1].toInt() to m.groupValues[2].toInt() }
        HEIGHT_IN_NAME.find(name)?.let { m -> val h = m.groupValues[1].toInt(); return h * 16 / 9 to h }
        return null
    }

    fun pixelsOf(item: Caught): Long = sizeOf(item)?.let { (w, h) -> w.toLong() * h } ?: 0

    private fun hostOf(url: String) = runCatching { URI(url).host }.getOrNull().orEmpty().trim().lowercase()

    /** "videos.pexels.com" → "pexels.com" (good enough for "same site"; no public-suffix list). */
    private fun siteOf(host: String): String {
        val parts = host.split('.').filter { it.isNotBlank() }
        return if (parts.size < 2) host else parts.takeLast(2).joinToString(".")
    }

    private class RankedKey(
        val item: Caught,
        val group: Int,
        val pixels: Long,
        val sizeOrMaster: Long,
        val sameSite: Boolean,
    )

    fun ranked(items: List<Caught>, pageUrl: String): List<Caught> {
        val pageSite = siteOf(hostOf(pageUrl))
        val hasMaster = items.any { it.kind == Kind.STREAM && it.isMaster == true }
        val keyed = ArrayList<RankedKey>(items.size)
        for (c in items) {
            val host = hostOf(c.url)
            if (AD_HOSTS.any { host.contains(it) }) continue
            val keep = when (c.kind) {
                Kind.SEGMENT -> false
                Kind.IMAGE -> maxOf(c.width, c.height) >= MIN_IMAGE_SIDE && minOf(c.width, c.height) >= MIN_IMAGE_SHORT_SIDE
                Kind.STREAM -> !(hasMaster && c.isMaster == false)
                Kind.VIDEO, Kind.AUDIO -> c.bytes < 0 || c.bytes >= MIN_MEDIA_BYTES
            }
            if (!keep) continue
            val group = if (c.kind == Kind.VIDEO || c.kind == Kind.STREAM) 0 else if (c.kind == Kind.AUDIO) 1 else 2
            val sizeOrMaster = if (c.kind == Kind.STREAM) (if (c.isMaster == true) 1L else 0L) else c.bytes
            keyed.add(RankedKey(c, group, pixelsOf(c), sizeOrMaster, siteOf(host) == pageSite))
        }
        keyed.sortWith(
            compareBy<RankedKey> { it.group }
                // What's on screen beats what the page only preloaded, however big that is.
                .thenByDescending { it.item.playing }
                .thenByDescending { it.item.playedAt }
                .thenByDescending { it.pixels }
                .thenByDescending { it.sizeOrMaster }
                .thenByDescending { it.sameSite },
        )
        return keyed.map { it.item }
    }
}
