package com.comfort.app.util

import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Collects the media a page in the in-app browser loads, for downloading what the engines can't
 * reach. Three sources, the way the cat-catch browser extension (GPLv3) finds media:
 * - every request the page and its service workers make (WebBrowser's shouldInterceptRequest,
 *   which only reports here and never changes a request): by the URL's extension, and for a
 *   request that looks like media but has none (a media element's Range request, a video/audio
 *   Accept) by its real Content-Type, read with one tiny request ([probe]) — WebView shows
 *   requests, never their responses;
 * - [PAGE_SCRIPT], run in every frame from the start of each page: the page's own fetch/XHR
 *   responses, caught by Content-Type or by what's in them (an HLS playlist, a DASH manifest, JSON
 *   carrying media links), and its <video>/<audio>/<img> elements, inside web components too, with
 *   their real sizes and whether they're playing;
 * - the same script's MediaSource hook, for players that build the video from pieces (a blob:
 *   source) with no link to catch: [recorder] records those pieces while the video plays.
 * Each video, audio file and playlist is then checked once in the background ([check]): a file's
 * size, and whether a playlist is a stream's master or one of its quality variants.
 * [ranked] turns all of it into the list worth showing. Thread-safe: requests arrive on WebView's
 * IO threads, page reports on its JavaBridge thread.
 */
class MediaSniffer(
    val recorder: MseRecorder,
    // Its tab's cookies as they are now: a private tab's own (it can turn private from its start
    // page), so checking what a private tab's page plays didn't send the normal tabs' sign-ins.
    // Null: none to send.
    private val cookieStore: () -> CookieManager? = { CookieManager.getInstance() },
) {
    enum class Kind { VIDEO, STREAM, AUDIO, IMAGE, SEGMENT }

    data class Caught(
        val url: String,
        val kind: Kind,
        val width: Int = 0,
        val height: Int = 0,
        val playing: Boolean = false,
        // The headers the page sent with it (Referer, Origin, ...): some hosts refuse the file
        // without them. Cookies aren't in these; they come from CookieManager when downloading.
        val headers: Map<String, String> = emptyMap(),
        /** From the check: the file's size, -1 until known (or if the server doesn't say). */
        val bytes: Long = -1,
        /** From the check, for a playlist: a master (lists qualities) or not; null until known. */
        val isMaster: Boolean? = null,
        /** The response's Content-Type when it's known (page script, probe). */
        val contentType: String? = null,
        /** The poster image of the <video> element playing it, when it has one. */
        val poster: String? = null,
        /** When an element last reported it playing (ms), 0 if never: the one playing now wins
         * the ranking, then the one played most recently. */
        val playedAt: Long = 0,
        /** The file the same player takes this video's sound from, when that's a file of its own:
         * downloading the video merges it in (yt_dlp_wrapper's --comfort-merge-audio). */
        val pairedAudio: String? = null,
        /** From the check, for an HLS master playlist: its qualities, best first. */
        val variants: List<HlsVariant> = emptyList(),
        /** From the check, for an HLS master: the video's length in seconds (one quality's segments
         * added up), null for a live stream or until known. Sizes are estimated from it. */
        val durationSec: Double? = null,
    )

    /** One quality an HLS master playlist lists (#EXT-X-STREAM-INF). */
    data class HlsVariant(val url: String, val width: Int, val height: Int, val bandwidth: Long) {
        /** Roughly how big it is: its bitrate over the video's length. */
        fun estimatedBytes(durationSec: Double?): Long? =
            if (durationSec != null && durationSec > 0 && bandwidth > 0) (bandwidth * durationSec / 8).toLong() else null
    }

    private val _items = MutableStateFlow<List<Caught>>(emptyList())
    val items: StateFlow<List<Caught>> = _items

    /** The page plays something built from pieces (MediaSource): only recording can save it. */
    private val _pieceBuilt = MutableStateFlow(false)
    val pieceBuilt: StateFlow<Boolean> = _pieceBuilt

    /** The page asked for DRM (Encrypted Media Extensions): a recording would be unplayable. */
    private val _protected = MutableStateFlow(false)
    val protected: StateFlow<Boolean> = _protected

    /** The page's own preview picture (og:image / twitter:image), the stand-in for a stream. */
    private val _pagePicture = MutableStateFlow<String?>(null)
    val pagePicture: StateFlow<String?> = _pagePicture

    /** The poster of the page's piece-built (blob:) player: that's the stream's own picture. */
    private val _playerPoster = MutableStateFlow<String?>(null)
    val playerPoster: StateFlow<String?> = _playerPoster

    private val rootJob = SupervisorJob()
    private val scope = CoroutineScope(rootJob + Dispatchers.IO)
    @Volatile private var pageJob = SupervisorJob(rootJob)
    @Volatile private var pageGeneration = 0L
    @Volatile private var pageDomain: String? = null
    internal val bridgeNonce: String = java.util.UUID.randomUUID().toString()
    val pageScript: String = buildPageScript(bridgeNonce)
    private val checks = Semaphore(3)
    private val checked = java.util.Collections.synchronizedSet(HashSet<String>())
    private val probed = java.util.Collections.synchronizedSet(HashSet<String>())
    private val frameSlots = Semaphore(2)
    private val frames = android.util.LruCache<String, android.graphics.Bitmap>(48)
    private val noFrame = java.util.Collections.synchronizedSet(HashSet<String>())

    /** A new page: what the last one loaded no longer applies. */
    fun reset(pageUrl: String? = null) {
        pageGeneration++
        pageJob.cancel()
        pageJob = SupervisorJob(rootJob)
        pageDomain = pageUrl?.let(::registrableDomainOf)
        _items.update { emptyList() }
        _pieceBuilt.value = false
        _protected.value = false
        _pagePicture.value = null
        _playerPoster.value = null
        checked.clear()
        probed.clear()
        frames.evictAll()
        noFrame.clear()
    }

    /**
     * A small frame from a caught video file, for its row in the media sheet: MediaMetadataRetriever
     * reads just what it needs (the index and one keyframe, by Range requests) with the page's
     * headers and cookies. Kept per URL; null for a file it can't read (then not tried again).
     */
    suspend fun frameOf(item: Caught): android.graphics.Bitmap? {
        frames.get(item.url)?.let { return it }
        if (item.url in noFrame) return null
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            frameSlots.withPermit {
                frames.get(item.url)?.let { return@withPermit it }
                val retriever = android.media.MediaMetadataRetriever()
                val frame = runCatching {
                    // Where the file really is first (openOkHttp follows redirects safely): the
                    // retriever follows them itself, with whatever headers it was given, so it
                    // only gets the final address and same-origin headers / same-site cookies.
                    val headers = item.headers.filterKeys { it.lowercase() in FORWARDED_HEADERS }
                    val initial = URL(item.url)
                    val final = openOkHttp(item.url, "HEAD", headers).use { it.request.url.toUrl() }
                    val sameOrigin = final.protocol.equals(initial.protocol, ignoreCase = true) &&
                        final.host.equals(initial.host, ignoreCase = true) &&
                        effectivePort(final) == effectivePort(initial)
                    val finalCookies = if (canSendCookiesFor(final.toString())) cookiesFor(final.toString()) else emptyMap()
                    retriever.setDataSource(
                        final.toString(),
                        headers.filterKeys { sameOrigin || !it.equals("authorization", ignoreCase = true) } + finalCookies,
                    )
                    val at = 1_000_000L
                    val option = android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    if (android.os.Build.VERSION.SDK_INT >= 27) {
                        retriever.getScaledFrameAtTime(at, option, FRAME_SIZE, FRAME_SIZE)
                            ?: retriever.getScaledFrameAtTime(0, option, FRAME_SIZE, FRAME_SIZE)
                    } else {
                        retriever.getFrameAtTime(at, option) ?: retriever.getFrameAtTime(0, option)
                    }
                }.getOrNull()
                runCatching { retriever.release() }
                if (frame != null) frames.put(item.url, frame) else noFrame.add(item.url)
                frame
            }
        }
    }

    /** The browser closed: stops the checks still running. */
    fun close() {
        pageJob.cancel()
        scope.cancel()
        frames.evictAll()
    }

    fun onRequest(rawUrl: String, headers: Map<String, String>) {
        val url = wholeFile(rawUrl)
        val kind = kindOf(url)
        if (kind != null) {
            val kept = headers.filterKeys { !it.equals("cookie", ignoreCase = true) }
            merge(Caught(url, kind, headers = kept))
        } else if (looksLikeMedia(url, headers) && probed.size < MAX_PROBES && probed.add(url.substringBefore('#'))) {
            val kept = headers.filterKeys { !it.equals("cookie", ignoreCase = true) }
            val job = pageJob
            val gen = pageGeneration
            scope.launch(job) { checks.withPermit { probe(url, kept, gen) } }
        }
    }

    private fun isPublicReportedUrl(raw: String): Boolean {
        val parsed = runCatching { URL(raw) }.getOrNull() ?: return false
        if (!parsed.protocol.equals("http", ignoreCase = true) && !parsed.protocol.equals("https", ignoreCase = true)) {
            return false
        }
        val host = parsed.host?.lowercase()?.trimEnd('.')?.removePrefix("[")?.removeSuffix("]") ?: return false
        if (host.isBlank() || host == "localhost" || host.endsWith(".localhost") ||
            host.endsWith(".local") || host.endsWith(".internal")
        ) return false
        // Fast literal IP check on the JavaBridge thread (full DNS check runs on IO inside openOkHttp).
        if (host.all { it.isDigit() || it == '.' || it == ':' || it in 'a'..'f' }) {
            val literal = runCatching { InetAddress.getByName(host) }.getOrNull()
            if (literal != null && isNonPublicAddress(literal)) return false
        }
        return true
    }

    /** The page script's reports, through addJavascriptInterface(this, JS_NAME). */
    @JavascriptInterface
    fun report(nonce: String, json: String) {
        if (nonce != bridgeNonce) return
        val array = runCatching { JSONArray(json) }.getOrNull() ?: return
        val count = minOf(array.length(), 200)
        if (count == 0) return
        val nowMs = System.currentTimeMillis()
        val parsed = ArrayList<Pair<Caught, Boolean>>(count)
        for (i in 0 until count) {
            val o = array.optJSONObject(i) ?: continue
            val poster = o.optString("po").takeIf { it.startsWith("http") && isPublicReportedUrl(it) }
            when (o.optString("t")) {
                "mse" -> {
                    _pieceBuilt.value = true
                    if (poster != null) _playerPoster.compareAndSet(null, poster)
                    continue
                }
                "drm" -> { _protected.value = true; continue }
                "og" -> { o.optString("u").takeIf { it.startsWith("http") && isPublicReportedUrl(it) }?.let { _pagePicture.compareAndSet(null, it) }; continue }
            }
            val url = o.optString("u").takeIf { it.startsWith("http") && isPublicReportedUrl(it) }?.let(::wholeFile) ?: continue
            val contentType = o.optString("ct").ifBlank { null }
            val kind = when (o.optString("t")) {
                "img" -> Kind.IMAGE
                "audio" -> Kind.AUDIO
                "stream" -> Kind.STREAM
                // A link found in a response: what its extension or Content-Type says, if media.
                "net" -> kindOf(url)?.takeIf { it != Kind.SEGMENT && it != Kind.IMAGE } ?: continue
                // A <video>'s .ogg is video (Ogg holds either; the extension alone says sound).
                "video" -> kindOf(url)?.takeIf {
                    it != Kind.IMAGE && !(it == Kind.AUDIO && url.substringBefore('?').endsWith(".ogg", ignoreCase = true))
                } ?: Kind.VIDEO
                else -> kindOf(url)?.takeIf { it != Kind.IMAGE } ?: Kind.VIDEO
            }
            val playing = o.optBoolean("p")
            parsed.add(
                Caught(
                    url, kind, o.optInt("w"), o.optInt("h"), playing,
                    contentType = contentType, poster = poster,
                    playedAt = if (playing) nowMs else 0L,
                    pairedAudio = o.optString("pa").takeIf { it.startsWith("http") && isPublicReportedUrl(it) }?.let(::wholeFile),
                ) to o.has("p"),
            )
        }
        if (parsed.isNotEmpty()) mergeBatch(parsed)
    }

    /** Whether the MediaSource hook should pass on what's appended (a recording is running). */
    @JavascriptInterface
    fun recording(nonce: String): Boolean = nonce == bridgeNonce && recorder.isActive

    /** One appended piece of a recording: [id] the page's SourceBuffer, [mime] its type. */
    @JavascriptInterface
    fun chunk(nonce: String, id: String, mime: String, base64: String) {
        if (nonce != bridgeNonce || !recorder.isActive) return
        if (id.length > 128 || mime.length > 128 || base64.length > MseRecorder.MAX_BASE64_CHUNK_CHARS) return
        val bytes = runCatching { android.util.Base64.decode(base64, android.util.Base64.DEFAULT) }.getOrNull() ?: return
        recorder.append(id, mime, bytes)
    }

    /** The page's MediaSource said its stream is complete (endOfStream). */
    @JavascriptInterface
    fun ended(nonce: String) {
        if (nonce != bridgeNonce) return
        recorder.markEnded()
    }

    private fun merge(new: Caught, fromElement: Boolean = false) {
        mergeBatch(listOf(new to fromElement))
    }

    private fun mergeBatch(batch: List<Pair<Caught, Boolean>>) {
        var addedList: MutableList<Caught>? = null
        _items.update { list ->
            var mutable: MutableList<Caught>? = null
            val indexByUrl = HashMap<String, Int>(list.size + batch.size)
            for (idx in list.indices) indexByUrl[list[idx].url] = idx
            var imageCount = list.count { it.kind == Kind.IMAGE }
            var mediaCount = list.size - imageCount
            val batchAdded = ArrayList<Caught>()

            for ((new, fromElement) in batch) {
                val i = indexByUrl[new.url]
                if (i != null) {
                    val cur = (mutable ?: list)[i]
                    val nextKind = if (
                        cur.kind == Kind.SEGMENT || (cur.kind == Kind.VIDEO && new.kind == Kind.STREAM) ||
                        (fromElement && cur.kind == Kind.VIDEO && new.kind == Kind.AUDIO) ||
                        // ...and one it shows a picture for is video (an .ogg is either).
                        (fromElement && cur.kind == Kind.AUDIO && new.kind == Kind.VIDEO && new.width > 0)
                    ) new.kind else cur.kind
                    val nextPlaying = if (fromElement) new.playing else cur.playing
                    // Only bump playedAt when transitioning to playing (or first time seen playing) so
                    // periodic reports while playing don't churn StateFlow emissions every 2 s.
                    val nextPlayedAt = when {
                        nextPlaying && (!cur.playing || cur.playedAt == 0L) -> maxOf(cur.playedAt, new.playedAt)
                        else -> cur.playedAt
                    }
                    val updated = cur.copy(
                        kind = nextKind,
                        pairedAudio = cur.pairedAudio ?: new.pairedAudio,
                        width = if (new.width > 0) new.width else cur.width,
                        height = if (new.height > 0) new.height else cur.height,
                        playing = nextPlaying,
                        playedAt = nextPlayedAt,
                        headers = cur.headers.ifEmpty { new.headers },
                        contentType = cur.contentType ?: new.contentType,
                        poster = cur.poster ?: new.poster,
                    )
                    if (updated != cur) {
                        if (mutable == null) mutable = list.toMutableList()
                        mutable[i] = updated
                    }
                } else {
                    if (new.kind == Kind.IMAGE) {
                        if (imageCount >= MAX_IMAGES) continue
                        imageCount++
                    } else {
                        if (mediaCount >= MAX_MEDIA) continue
                        mediaCount++
                    }
                    if (mutable == null) mutable = list.toMutableList()
                    indexByUrl[new.url] = mutable.size
                    mutable.add(new)
                    batchAdded.add(new)
                }
            }
            addedList = batchAdded
            mutable ?: list
        }
        val toCheck = addedList
        if (!toCheck.isNullOrEmpty()) {
            val job = pageJob
            val gen = pageGeneration
            for (item in toCheck) {
                if ((item.kind == Kind.VIDEO || item.kind == Kind.AUDIO || item.kind == Kind.STREAM) && checked.add(item.url)) {
                    scope.launch(job) { checks.withPermit { check(item, gen) } }
                }
            }
        }
    }

    private suspend fun probe(url: String, headers: Map<String, String>, gen: Long) {
        if (gen != pageGeneration || !coroutineContext.isActive) return
        val resp = runCatching {
            openOkHttp(url, "GET", headers.filterKeys { it.lowercase() in FORWARDED_HEADERS } + ("Range" to "bytes=0-1023"))
        }.getOrNull() ?: return
        resp.use { r ->
            if (gen != pageGeneration || !coroutineContext.isActive) return
            if (r.code !in 200..299) return
            val type = r.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            val disposition = r.header("Content-Disposition").orEmpty()
            val total = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                ?: r.body?.contentLength()?.takeIf { r.code == 200 && it > 0 } ?: -1L
            val kind = kindOfType(type)
                ?: FILENAME_PARAM.find(disposition)?.groupValues?.get(1)
                    ?.let { kindOf("http://x/$it") }?.takeIf { it != Kind.IMAGE && it != Kind.SEGMENT }
                ?: firstBytes(r)?.let { (bytes, n) -> kindOfBytes(bytes, n) }
                ?: return
            if (gen != pageGeneration || !coroutineContext.isActive) return
            merge(Caught(url, kind, headers = headers, bytes = total, contentType = type.ifBlank { null }))
        }
    }

    /** Up to the first 1 KB of [r]'s body; a server that ignored the Range is cut off there. */
    private fun firstBytes(r: Response): Pair<ByteArray, Int>? = runCatching {
        val buf = ByteArray(1024)
        var n = 0
        r.body?.byteStream()?.use { input ->
            while (n < buf.size) {
                val read = input.read(buf, n, buf.size - n)
                if (read < 0) break
                n += read
            }
        }
        buf to n
    }.getOrNull()

    /** One small request per file: its size (HEAD), or for a playlist, its first lines (master
     * playlists list their qualities with #EXT-X-STREAM-INF; a DASH .mpd is always the whole). */
    private suspend fun check(item: Caught, gen: Long) {
        if (gen != pageGeneration || !coroutineContext.isActive) return
        val result = runCatching {
            val headers = item.headers.filterKeys { it.lowercase() in FORWARDED_HEADERS }
            if (item.kind == Kind.STREAM) {
                if (item.url.substringBefore('?').lowercase().endsWith(".mpd") || item.contentType?.contains("dash") == true) {
                    return@runCatching -1L to true
                }
                // Only the start: #EXT-X-STREAM-INF lines come first in a master.
                val (text, base) = readText(item.url, headers, 64 * 1024)
                if (gen != pageGeneration || !coroutineContext.isActive) return
                val isMaster = text.contains("#EXT-X-STREAM-INF")
                if (isMaster) {
                    val variants = hlsVariants(text, base)
                    // The length, from one quality's own playlist (each lists the same segments):
                    // the lowest, the shortest to read. Long videos have long playlists.
                    val duration = variants.minByOrNull { it.bandwidth }?.let { v ->
                        runCatching { hlsDuration(readText(v.url, headers, 2 * 1024 * 1024).first) }.getOrNull()
                    }
                    if (gen != pageGeneration || !coroutineContext.isActive) return
                    _items.update { list ->
                        list.map { if (it.url == item.url) it.copy(variants = variants, durationSec = duration) else it }
                    }
                }
                -1L to isMaster
            } else {
                if (item.bytes >= 0) return@runCatching item.bytes to null
                val length = openOkHttp(item.url, "HEAD", headers).use { r ->
                    r.header("Content-Length")?.toLongOrNull() ?: -1L
                }
                length to null
            }
        }.getOrNull() ?: return
        if (gen != pageGeneration || !coroutineContext.isActive) return
        _items.update { list ->
            list.map { if (it.url == item.url) it.copy(bytes = result.first, isMaster = result.second) else it }
        }
    }

    /** Up to [max] bytes of [url] as text, and the address it came from in the end (a playlist's
     * relative links are relative to that, after any redirect). */
    private suspend fun readText(url: String, headers: Map<String, String>, max: Int): Pair<String, String> {
        return openOkHttp(url, "GET", headers).use { r ->
            val buf = ByteArray(max)
            var n = 0
            r.body?.byteStream()?.use { input ->
                while (n < buf.size) {
                    val read = input.read(buf, n, buf.size - n)
                    if (read < 0) break
                    n += read
                }
            }
            String(buf, 0, n) to r.request.url.toString()
        }
    }

    private fun cookiesFor(url: String): Map<String, String> =
        runCatching { cookieStore()?.getCookie(url) }.getOrNull()
            ?.takeIf { it.isNotBlank() }?.let { mapOf("Cookie" to it) }.orEmpty()

    private fun canSendCookiesFor(url: String): Boolean {
        val currentSite = pageDomain ?: return false
        return registrableDomainOf(url) == currentSite
    }

    /** [url] with [headers] and the browser's cookies (strictly per-hop same-site with [pageDomain]).
     * Uses OkHttp with a DNS-validating resolver (preventing DNS rebinding) and cancels the socket
     * immediately when the enclosing coroutine cancels. */
    private suspend fun openOkHttp(url: String, method: String, headers: Map<String, String>): Response {
        var current = URL(url)
        if (!isPublicHttpHost(current)) throw IOException("Blocked URL")
        val firstProtocol = current.protocol
        val firstHost = current.host
        val firstPort = effectivePort(current)
        repeat(MAX_REDIRECTS + 1) {
            val sameOrigin = current.protocol.equals(firstProtocol, ignoreCase = true) &&
                current.host.equals(firstHost, ignoreCase = true) &&
                effectivePort(current) == firstPort
            val reqBuilder = Request.Builder().url(current)
            if (method == "HEAD") reqBuilder.head() else reqBuilder.get()
            headers.forEach { (k, v) ->
                if (k.equals("authorization", ignoreCase = true) && !sameOrigin) return@forEach
                reqBuilder.header(k, v)
            }
            if (canSendCookiesFor(current.toString())) {
                cookiesFor(current.toString()).forEach { (k, v) -> reqBuilder.header(k, v) }
            }
            val resp = executeCancellable(publicHttpClient.newCall(reqBuilder.build()))
            if (resp.code !in 300..399) return resp
            val location = resp.header("Location")
            resp.close()
            val next = location?.let { runCatching { URL(current, it) }.getOrNull() }
                ?.takeIf { (it.protocol == "https" || it.protocol == "http") && isPublicHttpHost(it) }
                ?: throw IOException("Bad redirect")
            current = next
        }
        throw IOException("Too many redirects")
    }

    private suspend fun executeCancellable(call: Call): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else response.close()
            }
        })
    }

    companion object {
        const val JS_NAME = "ComfortSniffer"
        private const val MAX_REDIRECTS = 5

        private val publicHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .callTimeout(16, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        val addresses = Dns.SYSTEM.lookup(hostname)
                        if (addresses.isEmpty() || addresses.any(::isNonPublicAddress)) {
                            throw IOException("Blocked non-public address for $hostname")
                        }
                        return addresses
                    }
                })
                .build()
        }

        private fun effectivePort(u: URL): Int =
            if (u.port != -1) u.port else if (u.protocol.equals("https", ignoreCase = true)) 443 else 80

        internal fun registrableDomainOf(url: String): String? =
            runCatching { URL(url).host?.lowercase()?.removePrefix("www.") }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { com.comfort.app.data.CookieStore.registrableDomain(it) }

        internal fun isNonPublicAddress(addr: InetAddress): Boolean {
            if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress || addr.isMulticastAddress
            ) return true
            val raw = addr.address
            // IPv6 ULA (fc00::/7)
            if (raw.size == 16 && (raw[0].toInt() and 0xfe) == 0xfc) return true
            if (raw.size == 4) {
                val b0 = raw[0].toInt() and 0xff
                val b1 = raw[1].toInt() and 0xff
                // 0.0.0.0/8 ("this network")
                if (b0 == 0) return true
                // Carrier-grade NAT 100.64.0.0/10
                if (b0 == 100 && (b1 and 0xc0) == 64) return true
                // Benchmarking 198.18.0.0/15
                if (b0 == 198 && (b1 and 0xfe) == 18) return true
                // Reserved / Class E 240.0.0.0/4
                if (b0 >= 240) return true
            }
            return false
        }

        private fun isPublicHttpHost(url: URL): Boolean {
            if (!url.protocol.equals("http", ignoreCase = true) && !url.protocol.equals("https", ignoreCase = true)) {
                return false
            }
            val host = url.host?.lowercase()?.trimEnd('.')?.removePrefix("[")?.removeSuffix("]") ?: return false
            return !(host.isBlank() || host == "localhost" || host.endsWith(".localhost") ||
                host.endsWith(".local") || host.endsWith(".internal"))
        }

        internal fun isPublicHttpUrl(url: URL): Boolean {
            if (!isPublicHttpHost(url)) return false
            val host = url.host.lowercase().trimEnd('.').removePrefix("[").removeSuffix("]")
            val addresses = runCatching { InetAddress.getAllByName(host) }.getOrNull() ?: return false
            return addresses.isNotEmpty() && addresses.none(::isNonPublicAddress)
        }

        /** [open]'s requests, with [cookiesFor] giving each hop's cookies (the browser's, in the app). */
        internal fun openFollowingRedirects(
            url: String,
            method: String,
            headers: Map<String, String>,
            cookiesFor: (String) -> Map<String, String>,
            urlAllowed: (URL) -> Boolean = { true },
        ): HttpURLConnection {
            var current = URL(url)
            if (!urlAllowed(current)) throw java.io.IOException("Blocked URL")
            val firstProtocol = current.protocol
            val firstHost = current.host
            val firstPort = effectivePort(current)
            repeat(MAX_REDIRECTS + 1) {
                val sameOrigin = current.protocol.equals(firstProtocol, ignoreCase = true) &&
                    current.host.equals(firstHost, ignoreCase = true) &&
                    effectivePort(current) == firstPort
                val c = (current.openConnection() as HttpURLConnection).apply {
                    requestMethod = method
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    instanceFollowRedirects = false
                    headers.forEach { (k, v) ->
                        if (k.equals("authorization", ignoreCase = true) && !sameOrigin) return@forEach
                        setRequestProperty(k, v)
                    }
                    cookiesFor(current.toString()).forEach { (k, v) -> setRequestProperty(k, v) }
                }
                if (c.responseCode !in 300..399) return c
                val location = c.getHeaderField("Location")
                c.disconnect()
                val next = location?.let { runCatching { URL(current, it) }.getOrNull() }
                    ?.takeIf { (it.protocol == "https" || it.protocol == "http") && urlAllowed(it) }
                    ?: throw java.io.IOException("Bad redirect")
                current = next
            }
            throw java.io.IOException("Too many redirects")
        }

        private const val MAX_MEDIA = 400
        private const val MAX_IMAGES = 200
        // Extensionless requests checked per page, at most: a page can make thousands.
        private const val MAX_PROBES = 80
        // A row's thumbnail frame, at most this many pixels on its longer side.
        private const val FRAME_SIZE = 192
        // Smaller than this is a site's own sound or a placeholder clip, not what you came for.
        private const val MIN_MEDIA_BYTES = 150_000L
        // A picture needs one side this long and neither side shorter than MIN_IMAGE_SHORT_SIDE:
        // a 568×53 logo strip is long but no picture.
        private const val MIN_IMAGE_SIDE = 300
        private const val MIN_IMAGE_SHORT_SIDE = 150
        private val FORWARDED_HEADERS = setOf("referer", "origin", "user-agent", "authorization")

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
        private val FILENAME_PARAM = Regex("""filename\*?=(?:UTF-8'')?"?([^";]+)""")
        private val HLS_RES = Regex("""RESOLUTION=(\d+)x(\d+)""")
        private val HLS_AVG_BW = Regex("""AVERAGE-BANDWIDTH=(\d+)""")
        private val HLS_BW = Regex("""(?<![-A-Z])BANDWIDTH=(\d+)""")

        /** The whole file for a URL that asks for one piece of it: Instagram's and Facebook's
         * players fetch a video as …mp4?…&bytestart=0&byteend=812345, a new URL per piece — each
         * would be listed (and downloaded) as a file of its own, and only that piece. */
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
         * sends (a Range request, a video/audio Accept, a mime= query), never a known non-media
         * file. Every other request stays unchecked — a page makes too many to check them all. */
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

        /** What a file is from its first bytes, when its Content-Type doesn't say: an HLS
         * playlist (#EXTM3U), a DASH manifest (<MPD), an MP4/MOV ("ftyp"; an M4A brand is
         * sound), WebM/Matroska (EBML), Ogg, MP3 (ID3 or a frame sync), FLV. Null for anything
         * else, an image or a web page included. */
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

        /** The qualities an HLS master playlist lists, best first: each #EXT-X-STREAM-INF line's
         * RESOLUTION and bitrate (AVERAGE-BANDWIDTH when given, closer to the real size than the
         * peak BANDWIDTH), and the address on the next line, resolved against [base]. A quality
         * listed twice (the same playlist) is kept once. */
        fun hlsVariants(text: String, base: String): List<HlsVariant> {
            val lines = text.lines().map { it.trim() }
            val out = mutableListOf<HlsVariant>()
            for ((i, line) in lines.withIndex()) {
                if (!line.startsWith("#EXT-X-STREAM-INF:")) continue
                val attrs = line.substringAfter(':')
                val next = lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: continue
                val url = runCatching { java.net.URI(base).resolve(next.replace(" ", "%20")).toString() }.getOrNull() ?: continue
                val (w, h) = HLS_RES.find(attrs)?.destructured?.let { (a, b) ->
                    (a.toIntOrNull() ?: 0) to (b.toIntOrNull() ?: 0)
                } ?: (0 to 0)
                val bandwidth = (HLS_AVG_BW.find(attrs) ?: HLS_BW.find(attrs))
                    ?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                out += HlsVariant(url, w, h, bandwidth)
            }
            return out.distinctBy { it.url }
                .sortedWith(compareByDescending<HlsVariant> { minOf(it.width, it.height).takeIf { s -> s > 0 } ?: maxOf(it.width, it.height) }.thenByDescending { it.bandwidth })
        }

        /** The quality a stream downloads at with nothing picked: what Settings' video quality
         * ([cap], its resolution cap; null for Best) gives — the best at or under the cap (by the
         * shorter side, as the cap is), else the lowest. */
        fun defaultVariant(variants: List<HlsVariant>, cap: Int?): HlsVariant? {
            if (cap == null) return variants.firstOrNull()
            return variants.firstOrNull { v -> minOf(v.width, v.height).let { it in 1..cap } } ?: variants.lastOrNull()
        }

        /** A media playlist's length in seconds (its #EXTINF durations added up); null for a live
         * stream (no #EXT-X-ENDLIST: it has no end yet) or a playlist with no segments. */
        fun hlsDuration(text: String): Double? {
            if (!text.contains("#EXT-X-ENDLIST")) return null
            var total = 0.0
            for (line in text.lineSequence()) {
                if (line.startsWith("#EXTINF:")) total += line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
            }
            return total.takeIf { it > 0 }
        }

        /** Width × height: the element's real size when the page script saw it, else a size in
         * the file name ("1440_2560", "1080p" taken as 16:9); null when neither says. */
        fun sizeOf(item: Caught): Pair<Int, Int>? {
            if (item.width > 0 && item.height > 0) return item.width to item.height
            val name = item.url.substringBefore('?').substringAfterLast('/')
            SIZE_IN_NAME.find(name)?.let { m -> return m.groupValues[1].toInt() to m.groupValues[2].toInt() }
            HEIGHT_IN_NAME.find(name)?.let { m -> val h = m.groupValues[1].toInt(); return h * 16 / 9 to h }
            return null
        }

        fun pixelsOf(item: Caught): Long = sizeOf(item)?.let { (w, h) -> w.toLong() * h } ?: 0

        private fun hostOf(url: String) = runCatching { java.net.URI(url).host }.getOrNull().orEmpty().trim().lowercase()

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

        /**
         * What's worth listing for the page at [pageUrl], best first. Left out: a stream's pieces,
         * a stream's quality variants once its master is caught, images under 300 px, or under
         * 150 px on their short side (or never seen on the page), files the check found under 150 KB, anything from an ad host.
         * Order: videos and streams, then audio, then images; within that what's playing now, then
         * what played last, then the largest (pixels, then bytes), then the page's own site.
         */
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

        /**
         * Runs in every frame of the page from its very start (WebViewCompat's document-start
         * script; after each load as well where that isn't supported — it guards itself):
         * - wraps fetch and XMLHttpRequest to look at each response: media by its Content-Type,
         *   an HLS playlist or DASH manifest by its first line, and media links inside JSON or text
         *   (a player's config). Small text responses only; a video's own bytes are never read.
         * - reports the frame's <video>/<audio>/<img> elements every 2 s and when one starts
         *   playing, searching web components' shadow roots too. Images under 200 px are left out.
         * - wraps MediaSource.addSourceBuffer, so a player that builds its video from pieces (a
         *   blob: source) is reported, and, while a recording runs, every piece it appends is
         *   copied (in order, per buffer) to the app; endOfStream says the stream is complete.
         * - notes a request for DRM (requestMediaKeySystemAccess): such a recording can't play.
         * Reports are batched to one bridge call every 400 ms.
         */
        fun buildPageScript(nonce: String): String = """
            (function () {
              if (window.__comfortSniff) return;
              window.__comfortSniff = true;
              var B = window.$JS_NAME;
              if (!B) return;
              var N = '$nonce';
              var stringify = JSON.stringify;
              var queue = [], timer = null;
              function send(item) {
                queue.push(item);
                if (!timer) timer = setTimeout(function () {
                  timer = null;
                  var q = queue; queue = [];
                  try { B.report(N, stringify(q)); } catch (e) {}
                }, 400);
              }
              function abs(u) { try { return new URL(u, location.href).href; } catch (e) { return null; } }
              function kindOfType(ct) {
                ct = (ct || '').toLowerCase();
                if (/mpegurl|dash\+xml/.test(ct)) return 'stream';
                if (/^audio\//.test(ct)) return 'audio';
                if (/^video\/|^application\/ogg/.test(ct)) return 'video';
                return null;
              }
              function manifest(text) {
                if (!text) return false;
                var t = text.slice(0, 4096).replace(/^\s+/, '');
                return t.indexOf('#EXTM3U') === 0 || /<MPD[\s>]/.test(t);
              }
              var LINK = /https?:\/\/[^\s"'<>\\]+?\.(?:m3u8|mpd|mp4|webm|m4v|mov|m4a|mp3)(?:\?[^\s"'<>\\]*)?(?=["'\s<>\\,\]\}]|$)/gi;
              function links(text, most) {
                if (!text || text.length > 4000000) return;
                text = text.replace(/\\\//g, '/').replace(/\\u0026/gi, '&');
                var m, n = 0;
                LINK.lastIndex = 0;
                while ((m = LINK.exec(text)) && n++ < (most || 50)) send({ u: m[0], t: 'net' });
              }
              // Which file each player's pieces come from, so the playing video's own file can be
              // told apart from others the page preloads (Instagram fetches the next reels too).
              // Matched by content: the first 64 bytes of every response, and of every chunk a
              // page streams one in by (Instagram reads response.body and copies the chunks into
              // new buffers, so the buffer objects themselves can't be followed), are noted with
              // the response's URL; appendBuffer looks its data's first 64 bytes up. No match, no
              // claim. Pieces of a segmented stream (.ts, .m4s) aren't files worth naming.
              var seen = new Map();
              var PIECE = /\.(?:ts|m4s|cmf[va]|aac)(?:[?#]|$)/i;
              function print(bytes) {
                if (!bytes || bytes.byteLength < 16) return null;
                return String.fromCharCode.apply(null, bytes.subarray(0, 64));
              }
              function note(bytes, url) {
                if (!url || PIECE.test(url)) return;
                var f = print(bytes);
                if (!f) return;
                if (seen.size > 3000) seen.clear();
                seen.set(f, url);
              }
              function inspect(url, ct, readText, small) {
                if (!url) return;
                var k = kindOfType(ct);
                if (k) { send({ u: url, t: k, ct: (ct || '').split(';')[0] }); return; }
                // A playlist served as binary (application/octet-stream): read only when it's small,
                // so a video's own bytes are never read.
                if (!/json|text|mpegurl|xml|javascript/i.test(ct || 'text/plain') && !(small && /octet-stream|binary/i.test(ct))) return;
                readText(function (text) {
                  if (manifest(text)) send({ u: url, t: 'stream' });
                  else links(text);
                });
              }

              var XO = XMLHttpRequest.prototype.open, XS = XMLHttpRequest.prototype.send;
              XMLHttpRequest.prototype.open = function (m, u) { this.__cu = u; return XO.apply(this, arguments); };
              XMLHttpRequest.prototype.send = function () {
                var x = this;
                x.addEventListener('load', function () {
                  try {
                    var ab = x.responseType === 'arraybuffer' && x.response ? new Uint8Array(x.response) : null;
                    if (ab) note(ab, x.responseURL || abs(x.__cu));
                    inspect(x.responseURL || abs(x.__cu), x.getResponseHeader('content-type'), function (cb) {
                      if (x.responseType === '' || x.responseType === 'text') cb(x.responseText);
                      else if (x.responseType === 'json' && x.response) cb(JSON.stringify(x.response));
                      else if (ab) cb(String.fromCharCode.apply(null, ab.subarray(0, 1024)));
                    }, !ab || ab.byteLength < 262144);
                  } catch (e) {}
                });
                return XS.apply(this, arguments);
              };

              function readCappedText(resp, maxBytes, cb) {
                try {
                  var cloned = resp.clone();
                  var body = cloned.body;
                  if (!body || !body.getReader) { cloned.text().then(cb, function () {}); return; }
                  var reader = body.getReader();
                  var dec = new TextDecoder();
                  var out = '', total = 0;
                  function pump() {
                    reader.read().then(function (r) {
                      if (r.done) { cb(out); return; }
                      if (r.value) {
                        total += r.value.byteLength;
                        if (total > maxBytes) { try { reader.cancel(); } catch (e) {} return; }
                        out += dec.decode(r.value, { stream: true });
                      }
                      pump();
                    }, function () {});
                  }
                  pump();
                } catch (e) {}
              }

              var F = window.fetch;
              if (F) window.fetch = function () {
                var p = F.apply(this, arguments);
                p.then(function (r) {
                  try {
                    if (r.type === 'opaque') return;
                    var len = +(r.headers.get('content-length') || 0);
                    inspect(r.url, r.headers.get('content-type'), function (cb) {
                      if (len > 4000000) return;
                      if (len > 0) r.clone().text().then(cb, function () {});
                      else readCappedText(r, 4000000, cb);
                    }, len > 0 && len < 262144);
                  } catch (e) {}
                }, function () {});
                return p;
              };

              try {
                var RP = Response.prototype, RAB = RP.arrayBuffer;
                RP.arrayBuffer = function () {
                  var u = this.url;
                  return RAB.apply(this, arguments).then(function (b) { note(new Uint8Array(b), u); return b; });
                };
                // A streamed media body: each chunk it gives, however it's consumed — through a
                // reader, or piped on (Instagram pipes it through its own transform and on into a
                // sink, so no reader ever sees it; a pass-through tap goes in front there, at the
                // point the page locks the stream anyway). Only bodies served as media.
                var streamUrl = new WeakMap(), readerUrl = new WeakMap();
                var BODY = Object.getOwnPropertyDescriptor(RP, 'body');
                if (BODY && BODY.get) Object.defineProperty(RP, 'body', {
                  configurable: true, enumerable: BODY.enumerable,
                  get: function () {
                    var b = BODY.get.call(this);
                    try {
                      if (b && this.url && /^(?:video|audio)\/|octet-stream/i.test(this.headers.get('content-type') || '')) streamUrl.set(b, this.url);
                    } catch (e) {}
                    return b;
                  },
                });
                function tap(u) {
                  return new TransformStream({ transform: function (c, ctl) { if (c instanceof Uint8Array) note(c, u); ctl.enqueue(c); } });
                }
                var RS = ReadableStream.prototype, PT = RS.pipeThrough, PTO = RS.pipeTo, GR = RS.getReader;
                RS.pipeThrough = function (t, o) {
                  var u = streamUrl.get(this);
                  return u ? PT.call(PT.call(this, tap(u)), t, o) : PT.apply(this, arguments);
                };
                RS.pipeTo = function (d, o) {
                  var u = streamUrl.get(this);
                  return u ? PTO.call(PT.call(this, tap(u)), d, o) : PTO.apply(this, arguments);
                };
                RS.getReader = function () {
                  var r = GR.apply(this, arguments), u = streamUrl.get(this);
                  if (u) readerUrl.set(r, u);
                  return r;
                };
                var RD = ReadableStreamDefaultReader.prototype.read;
                ReadableStreamDefaultReader.prototype.read = function () {
                  var p = RD.apply(this, arguments), u = readerUrl.get(this);
                  if (u) p.then(function (c) { if (c && !c.done && c.value instanceof Uint8Array) note(c.value, u); }, function () {});
                  return p;
                };
              } catch (e) {}

              try {
                var RK = navigator.requestMediaKeySystemAccess;
                if (RK) navigator.requestMediaKeySystemAccess = function () { send({ t: 'drm' }); return RK.apply(this, arguments); };
              } catch (e) {}

              var MS = window.MediaSource || window.ManagedMediaSource;
              if (MS && MS.prototype.addSourceBuffer) {
                var ASB = MS.prototype.addSourceBuffer, EOS = MS.prototype.endOfStream;
                var frameId = Math.random().toString(36).slice(2, 8), next = 0;
                // blob: URL -> its MediaSource, to find the one behind a <video>.
                var sources = {};
                var sourceKeys = [];
                try {
                  var COU = URL.createObjectURL;
                  URL.createObjectURL = function (o) {
                    var u = COU.apply(this, arguments);
                    try {
                      if (o instanceof MS) {
                        sources[u] = o;
                        sourceKeys.push(u);
                        if (sourceKeys.length > 32) { delete sources[sourceKeys.shift()]; }
                      }
                    } catch (e) {}
                    return u;
                  };
                  var ROU = URL.revokeObjectURL;
                  if (ROU) URL.revokeObjectURL = function (u) {
                    try { delete sources[u]; } catch (e) {}
                    return ROU.apply(this, arguments);
                  };
                } catch (e) {}
                MS.prototype.addSourceBuffer = function (mime) {
                  var sb = ASB.apply(this, arguments), ms = this;
                  var audio = /^audio\//i.test(String(mime));
                  var id = frameId + '-' + (next++), chain = Promise.resolve(), queued = 0;
                  send({ t: 'mse' });
                  var AB = sb.appendBuffer;
                  sb.appendBuffer = function (data) {
                    try {
                      var src = seen.get(print(data instanceof ArrayBuffer ? new Uint8Array(data) : new Uint8Array(data.buffer, data.byteOffset, data.byteLength)));
                      if (src) {
                        var fed = ms.__comfortFed || (ms.__comfortFed = {});
                        if (!(src in fed) && Object.keys(fed).length < 8) fed[src] = audio ? 'audio' : 'video';
                      }
                    } catch (e) {}
                    try {
                      if (B.recording(N) && queued < 32) {
                        var view = data instanceof ArrayBuffer ? new Uint8Array(data) : new Uint8Array(data.buffer, data.byteOffset, data.byteLength);
                        var copy = new Blob([view.slice(0)]);
                        queued++;
                        chain = chain.then(function () {
                          queued--;
                          if (!B.recording(N)) return;
                          return new Promise(function (done) {
                            var fr = new FileReader();
                            fr.onload = function () {
                              try { if (B.recording(N)) B.chunk(N, id, String(mime), String(fr.result).split(',')[1] || ''); } catch (e) {}
                              done();
                            };
                            fr.onerror = function () { done(); };
                            fr.readAsDataURL(copy);
                          });
                        });
                      }
                    } catch (e) {}
                    return AB.apply(this, arguments);
                  };
                  return sb;
                };
                if (EOS) MS.prototype.endOfStream = function () {
                  try { if (B.recording(N)) B.ended(N); } catch (e) {}
                  return EOS.apply(this, arguments);
                };
              }

              // Track shadow roots via attachShadow instead of scanning every DOM element with querySelectorAll('*').
              var shadowRefs = [];
              var hasWeakRef = typeof WeakRef === 'function';
              try {
                var AS = Element.prototype.attachShadow;
                if (AS) Element.prototype.attachShadow = function () {
                  var sr = AS.apply(this, arguments);
                  if (sr) shadowRefs.push(hasWeakRef ? new WeakRef(sr) : sr);
                  return sr;
                };
              } catch (e) {}
              function each(selector, fn) {
                document.querySelectorAll(selector).forEach(fn);
                if (!shadowRefs.length) return;
                var live = [];
                for (var i = 0; i < shadowRefs.length; i++) {
                  var sr = hasWeakRef ? shadowRefs[i].deref() : shadowRefs[i];
                  if (sr && sr.isConnected !== false) {
                    live.push(shadowRefs[i]);
                    try { sr.querySelectorAll(selector).forEach(fn); } catch (e) {}
                  }
                }
                shadowRefs = live;
              }
              var lastScanJson = '';
              function scan() {
                if (!document.documentElement) return;
                var out = [];
                each('video, audio', function (v) {
                  var urls = [v.currentSrc || v.src], po = v.poster ? abs(v.poster) : '';
                  v.querySelectorAll('source').forEach(function (s) { urls.push(s.src); });
                  urls.forEach(function (u) {
                    if (!u) return;
                    if (u.indexOf('blob:') === 0) {
                      out.push({ t: 'mse', po: po });
                      // The files this player is built from, as this element: playing or not.
                      var fed = (sources[u] || {}).__comfortFed || {};
                      // A video file with its sound in a file of its own (Instagram's): paired.
                      var pa = Object.keys(fed).filter(function (f) { return fed[f] === 'audio'; })[0] || '';
                      Object.keys(fed).forEach(function (f) {
                        var a = fed[f] === 'audio';
                        out.push({ u: f, t: a ? 'audio' : 'video', w: a ? 0 : v.videoWidth || 0, h: a ? 0 : v.videoHeight || 0, p: !v.paused, po: a ? '' : po, pa: a ? '' : pa });
                      });
                      return;
                    }
                    out.push({ u: u, t: v.tagName.toLowerCase(), w: v.videoWidth || 0, h: v.videoHeight || 0, p: !v.paused, po: po });
                  });
                });
                each('img', function (i) {
                  if (i.currentSrc && i.naturalWidth >= 200) out.push({ u: i.currentSrc, t: 'img', w: i.naturalWidth, h: i.naturalHeight, p: false });
                });
                if (window === window.top) {
                  var og = document.querySelector('meta[property="og:image"], meta[name="twitter:image"]');
                  if (og && og.content) out.push({ u: abs(og.content), t: 'og' });
                }
                // Before anything plays: the page's own video tag (og:video; a player page, not a
                // file, is dropped by its extension) and the links in players' inline settings
                // (JW Player, Video.js, a file host's <script>), each script read once.
                document.querySelectorAll('meta[property="og:video"], meta[property="og:video:url"], meta[property="og:video:secure_url"], meta[name="twitter:player:stream"]').forEach(function (m) {
                  var u = m.content && abs(m.content);
                  if (u) out.push({ u: u, t: 'net' });
                });
                document.querySelectorAll('script:not([src])').forEach(function (sc) {
                  if (read.has(sc)) return;
                  read.add(sc);
                  var t = sc.textContent;
                  if (t && t.length < 500000) links(t, 8);
                });
                if (out.length) {
                  var payload = JSON.stringify(out);
                  if (payload !== lastScanJson) {
                    lastScanJson = payload;
                    try { B.report(payload); } catch (e) {}
                  }
                }
              }
              var read = new WeakSet();
              setInterval(scan, 2000);
              document.addEventListener('DOMContentLoaded', scan);
              document.addEventListener('play', function () { setTimeout(scan, 300); }, true);
            })();
        """.trimIndent()
    }
}
