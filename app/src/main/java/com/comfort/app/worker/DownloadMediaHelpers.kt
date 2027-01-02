package com.comfort.app.worker

import com.comfort.app.util.DownloadLog
import kotlinx.coroutines.launch
import java.io.File

/** Extensions this app's own yt-dlp wrapper can actually produce for an audio-only download (see
 * yt_dlp_wrapper.py's own ACODECS-driven preferredcodec="best" comment) plus the handful of other
 * common audio containers gallery-dl/yt-dlp might hand back unmodified — used to decide whether a
 * saved file's *own* content Uri is worth trying MediaMetadataRetriever's embedded-artwork
 * extraction on at all, rather than wasting a MediaMetadataRetriever pass on every video/image. */
internal val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "opus", "ogg", "flac", "wav", "alac", "wma", "mka")

// Containers that hold video or only audio: which one a file is takes a look inside it.
internal val AUDIO_OR_VIDEO_EXTENSIONS = setOf("webm", "mkv")
/** The videos a GIF download (OutputFormat.GIF) makes into a GIF. */
internal val GIF_SOURCE_EXTENSIONS = setOf("mkv", "mp4", "webm", "mov", "m4v")

/** Whether [file] (a .webm or .mkv) holds audio and no video: a song saved in a video container
 * (a site's own audio-only .webm, one caught in the browser). Read with the platform's
 * MediaExtractor; a file it can't open counts as video, as before. */
internal fun isAudioOnlyContainer(file: File): Boolean = runCatching {
    val extractor = android.media.MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        val mimes = (0 until extractor.trackCount).map { extractor.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME).orEmpty() }
        mimes.any { it.startsWith("audio/") } && mimes.none { it.startsWith("video/") } &&
            // Android only lists the tracks it can decode: Android 9 left out an AV1 video track,
            // and a YouTube video was saved as a song. The container's own track list says.
            !hasMatroskaVideoTrack(file)
    } finally {
        extractor.release()
    }
}.getOrDefault(false)

/** Whether a Matroska/WebM file declares a video track: its track entries (near the start) carry
 * the codec ID as text, "V_AV1", "V_VP9", "V_MPEG4/ISO/AVC" and so on. */
private fun hasMatroskaVideoTrack(file: File): Boolean = runCatching {
    val cap = minOf(file.length(), 256L * 1024).toInt()
    if (cap <= 0) return@runCatching false
    val head = ByteArray(cap)
    var read = 0
    file.inputStream().use { input ->
        while (read < cap) {
            val n = input.read(head, read, cap - read)
            if (n <= 0) break
            read += n
        }
    }
    MATROSKA_VIDEO_CODEC_BYTES.any { needle -> containsBytes(head, read, needle) }
}.getOrDefault(false)

private fun containsBytes(haystack: ByteArray, length: Int, needle: ByteArray): Boolean {
    val nLen = needle.size
    if (nLen == 0 || nLen > length) return false
    val first = needle[0]
    val maxStart = length - nLen
    var i = 0
    while (i <= maxStart) {
        if (haystack[i] == first) {
            var j = 1
            while (j < nLen && haystack[i + j] == needle[j]) j++
            if (j == nLen) return true
        }
        i++
    }
    return false
}

private val MATROSKA_VIDEO_CODEC_BYTES = listOf(
    "V_AV1", "V_VP9", "V_VP8", "V_MPEG4/", "V_MPEGH/", "V_THEORA", "V_MPEG1", "V_MPEG2",
).map { it.toByteArray(Charsets.US_ASCII) }

/** Whether [dir] holds a file still being downloaded (yt-dlp's .part / .ytdl / fragment files,
 * aria2c's .aria2). */
internal fun hasPartialFiles(dir: File): Boolean = runCatching {
    dir.walkTopDown().any { f ->
        f.isFile && (f.name.endsWith(".part") || f.name.endsWith(".ytdl") || f.name.endsWith(".aria2") || ".part-Frag" in f.name)
    }
}.getOrDefault(false)

/** Both gallery_dl_wrapper.py's and yt_dlp_wrapper.py's default filename formats are shaped
 * "poster - caption [unique-id].ext" specifically so this can recover a real display title from
 * whatever they actually saved to disk, without needing a separate metadata channel from either
 * engine — stripping the bracketed id/hash and the extension leaves exactly the poster/caption
 * text. Returns null for a name that doesn't look like that shape (e.g. the user configured a
 * custom filename format), leaving the placeholder title in place rather than showing something
 * worse. */
internal fun derivePosterCaptionTitle(filename: String): String? {
    val withoutExtension = filename.substringBeforeLast('.', "").ifBlank { return null }
    // Every trailing "[...]": the id, and the site after it ("... [abc123] [instagram]").
    val stripped = withoutExtension.replace(Regex("(\\s*\\[[^\\[\\]]*])+\\s*$"), "").trim()
    return stripped.take(255).trim().ifBlank { null }
}

/** An engine saying only that the link isn't its kind — yt-dlp's "No video could be found in
 * this tweet" on a picture post — rather than why it failed. With yt-dlp set to run first, that
 * used to become a failed download's summary even when gallery-dl, after it, had the real reason
 * (a private account, a login needed). */
internal fun isNotItsKind(message: String): Boolean {
    val m = message.lowercase()
    return "no video could be found" in m || "there's no video in this" in m || "no video formats found" in m ||
        "unsupported url" in m
}

/** No data for this long counts as stalled; see the stall watchdog in doWork(). */
internal const val STALL_AFTER_MS = 6_000L

/** How often a download waiting for the network looks again. */
internal const val NETWORK_POLL_MS = 2_000L

/** How long a running download rides out having no network at all before it goes back to waiting
 * for it. About what yt-dlp's retries now cover (yt_dlp_wrapper.py's retry_sleep_functions). */
internal const val NETWORK_GRACE_MS = 180_000L

/** How long the pre-download listing may take before the download goes ahead without it. 30 s, not
 * less: a real listing on a slow connection (600 ms round trips seen) takes several seconds. */
internal const val LISTING_CAP_MS = 30_000L

/** What the end-of-run staging sweep saves: media, never sidecars or partial files. */
/** gallery-dl's "Rate limit will reset at 21:54:06" (Tumblr's daily limit): the hour and minute. */
internal val LIMIT_RESETS_AT = Regex("""[Rr]ate limit will reset at (\d{1,2}:\d{2})""")

/** Whether [file], named as a picture, video or song, is really a web page (an HTML document). */
internal fun isWebPageNamedAsMedia(file: File): Boolean {
    if (file.extension.lowercase() in setOf("html", "htm", "xml", "txt", "json", "md", "description", "lrc", "srt", "vtt", "ass")) return false
    val head = runCatching { file.inputStream().use { input -> ByteArray(256).let { b -> b.copyOf(input.read(b).coerceAtLeast(0)) } } }.getOrNull() ?: return false
    val text = String(head, Charsets.ISO_8859_1).trimStart('\uFEFF', '\u00EF', '\u00BB', '\u00BF', ' ', '\t', '\r', '\n').lowercase()
    return text.startsWith("<!doctype html") || text.startsWith("<html")
}

internal val SWEEP_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "heic")
internal val SWEEP_MEDIA_EXTENSIONS = SWEEP_IMAGE_EXTENSIONS + setOf("mp4", "mkv", "webm", "mov", "m4v", "mp3", "m4a", "opus", "ogg", "flac", "wav", "aac")
// yt-dlp's separate streams before merging: "Title [id].f137.mp4", "….f251.webm".
internal val YTDLP_PART_STREAM = Regex("""\.f[\w-]+\.(mp4|webm|m4a|mkv|mp3|opus|ogg|flac|wav|aac|mov|m4v)$""")

/** How many finished files a download holds back before saving them (see saveHeldFiles), and
 * how many bytes: a carousel saves at once, a whole profile in batches. */
internal const val HOLD_MAX_FILES = 30
internal const val HOLD_MAX_BYTES = 300L * 1024 * 1024

// lyrics.py makes at most two LRCLIB requests (10s timeout each); past this the song saves without.
internal const val LYRICS_CAP_MS = 25_000L

/** The longest a song's catalogue lookup (music_tags.py) may hold up its save. */
internal const val MUSIC_TAGS_CAP_MS = 25_000L

/** What the system prints when a program can't be started at all: the dynamic linker refusing it
 * or one of its libraries (the wrong architecture, a missing or broken file), or the kernel
 * refusing the program itself. */
internal val ENGINE_START_FAILURE = Regex("CANNOT LINK EXECUTABLE|Exec format error|cannot execute binary file|has unexpected e_machine")

/** Carousel slides downloading at once, all downloads together (Instagram's, fetched directly). */
internal val CAROUSEL_SLOTS = kotlinx.coroutines.sync.Semaphore(4)

/** The post's cover, fetched here before its files start (a few seconds at most), into the app's
 * cache: the card shows it at once. Left to the card, it was fetched alongside the slides on a
 * busy network and showed late (recorded). Null if it couldn't be had in time: the card fetches
 * it then. Covers over a day old are cleared out. */
internal suspend fun DownloadWorker.fetchCover(id: String, url: String): String? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    val parsedUrl = runCatching { java.net.URL(url) }.getOrNull() ?: return@withContext null
    if (!parsedUrl.protocol.equals("https", ignoreCase = true) && !parsedUrl.protocol.equals("http", ignoreCase = true)) {
        return@withContext null
    }
    val proxy = com.comfort.app.util.EngineProbe.proxyFor(
        com.comfort.app.data.GalleryDlPreferences.getEffectiveProxyUrl(applicationContext),
    ) ?: return@withContext null
    val started = android.os.SystemClock.elapsedRealtime()
    val dir = File(applicationContext.cacheDir, "covers").apply { mkdirs() }
    runCatching {
        val old = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        dir.listFiles()?.forEach { if (it.lastModified() < old) it.delete() }
    }
    val out = File(dir, "$id.jpg")
    val maxCoverBytes = 10L * 1024L * 1024L
    // Twenty seconds in all (nothing waits for it now: coverAlongside), kept by cutting the
    // connection via coroutine timeout so cancellation aborts promptly without spawning raw threads.
    val conn = runCatching {
        (parsedUrl.openConnection(proxy) as java.net.HttpURLConnection).apply {
            connectTimeout = 4_000; readTimeout = 4_000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36")
        }
    }.getOrNull() ?: return@withContext null
    val cutAt = System.currentTimeMillis() + 20_000L
    val got = kotlinx.coroutines.coroutineScope {
        val timeoutJob = launch {
            kotlinx.coroutines.delay(20_000L)
            runCatching { conn.disconnect() }
        }
        try {
            runCatching {
                if (conn.responseCode !in 200..299) return@runCatching false
                var written = 0L
                conn.inputStream.use { input ->
                    out.outputStream().use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            if (System.currentTimeMillis() > cutAt) return@runCatching false
                            val n = input.read(buf)
                            if (n < 0) break
                            written += n
                            if (written > maxCoverBytes) return@runCatching false
                            output.write(buf, 0, n)
                        }
                    }
                }
                out.length() > 0L
            }.getOrDefault(false)
        } finally {
            timeoutJob.cancel()
            runCatching { conn.disconnect() }
        }
    }
    DownloadLog.line(applicationContext, id, "Cover ${if (got) "fetched (${out.length() / 1024} KB)" else "not fetched"} in ${android.os.SystemClock.elapsedRealtime() - started} ms")
    if (got) android.net.Uri.fromFile(out).toString() else { out.delete(); null }
}

/** The slides picked in a preview's picker, from its filter ("num in {1, 3}"); null for all of
 * them, or a filter that isn't a plain pick. */
internal fun pickedSlides(filter: String?): Set<Int>? {
    val inner = Regex("""^\s*num\s+in\s*\{([\d\s,]*)\}\s*$""").find(filter ?: return null)?.groupValues?.get(1) ?: return null
    return inner.split(',').mapNotNull { it.trim().toIntOrNull() }.toSet().ifEmpty { null }
}

/** Natural filename comparison so numbered pages/slides (e.g. `_2` vs `_10`) sort in numeric order. */
internal fun naturalFilenameCompare(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val ca = a[i]
        val cb = b[j]
        if (ca.isDigit() && cb.isDigit()) {
            var ei = i
            while (ei < a.length && a[ei].isDigit()) ei++
            var ej = j
            while (ej < b.length && b[ej].isDigit()) ej++
            val na = a.substring(i, ei).trimStart('0')
            val nb = b.substring(j, ej).trimStart('0')
            if (na.length != nb.length) return na.length.compareTo(nb.length)
            val cmp = na.compareTo(nb)
            if (cmp != 0) return cmp
            i = ei
            j = ej
        } else {
            val cmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
            if (cmp != 0) return cmp
            i++
            j++
        }
    }
    return a.length.compareTo(b.length)
}
