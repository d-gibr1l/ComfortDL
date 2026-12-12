package com.comfort.app.util

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.View
import android.webkit.CookieManager
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Passively resolves Instagram post/reel CDN media URLs using a standard offscreen Android WebView
 * and the user's real browser cookies — with zero JavaScript injection, zero JavascriptInterface
 * globals, and zero DOM/prototype tampering.
 *
 * All media URLs are observed strictly at the native [WebViewClient.shouldInterceptRequest] layer
 * (plus [ServiceWorkerController]) as Instagram's own web player fetches them. If Instagram
 * redirects to a login wall or challenge page, extraction stops immediately and returns null so
 * DownloadWorker can fall back cleanly to its normal engines.
 */
object BackgroundBrowserExtractor {

    data class Slide(
        val url: String,
        val isVideo: Boolean,
    )

    data class ExtractedMedia(
        val primaryUrl: String,
        val pairedAudioUrl: String? = null,
        val isVideo: Boolean = true,
        val pageTitle: String = "",
        val uploader: String = "",
        val referer: String,
        val userAgent: String,
        val extraHeaders: Map<String, String> = emptyMap(),
        val carouselSlides: List<Slide> = emptyList(),
        val qualityNote: String = "",
    )

    private data class Candidate(
        val url: String,
        val headers: Map<String, String>,
        val isAudio: Boolean,
        val isVideo: Boolean,
        val qualityRank: Int,
        val seenAt: Long,
    )

    private const val MAX_WAIT_MS = 20_000L
    private const val SETTLE_AFTER_VIDEO_MS = 2_500L
    private const val SETTLE_AFTER_LOAD_MS = 3_000L
    private const val MAX_ATTEMPTS = 2
    private const val RETRY_DELAY_MS = 1_200L

    private val MEDIA_HOST_SUFFIXES = listOf("cdninstagram.com", "fbcdn.net")
    private val VIDEO_EXT = Regex("""\.(mp4|webm|m4v|mov)(?:[?#]|$)""", RegexOption.IGNORE_CASE)
    private val AUDIO_EXT = Regex("""\.(m4a|mp3|aac|opus)(?:[?#]|$)""", RegexOption.IGNORE_CASE)
    private val IMAGE_EXT = Regex("""\.(jpe?g|webp|png|heic)(?:[?#]|$)""", RegexOption.IGNORE_CASE)
    private val SMALL_AVATAR_HINT = Regex("""(?:[/._]s(?:150|240|320)x\d+[/._]|t51\.2885-19|profile_pic|thumbnail)""", RegexOption.IGNORE_CASE)
    private val HEIGHT_RE = Regex("""(\d{3,4})p""", RegexOption.IGNORE_CASE)
    private val QUALITY_Q_RE = Regex("""_q(\d+)\b""", RegexOption.IGNORE_CASE)

    /**
     * Loads [pageUrl] in a standard offscreen WebView on the main thread and waits up to
     * [MAX_WAIT_MS] for media requests to be observed passively, retrying once on a slow-network
     * timeout (never retrying if Instagram redirected to a login/challenge wall).
     */
    suspend fun extractInstagram(
        context: Context,
        pageUrl: String,
        quality: com.comfort.app.data.VideoQuality = com.comfort.app.data.VideoQuality.BEST,
    ): ExtractedMedia? {
        for (attempt in 1..MAX_ATTEMPTS) {
            val (media, authWall) = extractInstagramOnce(context, pageUrl, quality)
            if (media != null || authWall) return media
            if (attempt < MAX_ATTEMPTS) {
                kotlinx.coroutines.delay(RETRY_DELAY_MS)
            }
        }
        return null
    }

    private suspend fun extractInstagramOnce(
        context: Context,
        pageUrl: String,
        quality: com.comfort.app.data.VideoQuality,
    ): Pair<ExtractedMedia?, Boolean> {
        val mainHandler = Handler(Looper.getMainLooper())
        val done = CompletableDeferred<ExtractedMedia?>()
        val candidates = ConcurrentHashMap<String, Candidate>()
        val pageTitle = java.util.concurrent.atomic.AtomicReference("")
        val currentUserAgent = java.util.concurrent.atomic.AtomicReference("")
        val settleScheduled = java.util.concurrent.atomic.AtomicBoolean(false)
        val authWallHit = java.util.concurrent.atomic.AtomicBoolean(false)
        var webView: WebView? = null
        val settleRunnable = Runnable {
            if (!done.isCompleted) {
                done.complete(pickBest(candidates.values.toList(), pageTitle.get(), pageUrl, currentUserAgent.get()))
            }
        }

        fun scheduleSettle(delayMs: Long) {
            if (settleScheduled.compareAndSet(false, true)) {
                mainHandler.postDelayed(settleRunnable, delayMs)
            }
        }

        fun inspectRequest(rawUrl: String, headers: Map<String, String>) {
            val host = runCatching { Uri.parse(rawUrl).host?.lowercase() }.getOrNull() ?: return
            if (MEDIA_HOST_SUFFIXES.none { host == it || host.endsWith(".$it") }) return

            val cleanUrl = MediaSniffer.wholeFile(rawUrl)
            val keptHeaders = headers.filterKeys { !it.equals("cookie", ignoreCase = true) }
            val efg = decodeEfg(cleanUrl)
            val efgTag = efg?.first
            val efgBitrate = efg?.second ?: 0

            if (IMAGE_EXT.containsMatchIn(cleanUrl)) {
                if (!SMALL_AVATAR_HINT.containsMatchIn(cleanUrl) &&
                    efgTag?.contains("thumbnail", ignoreCase = true) != true
                ) {
                    candidates.putIfAbsent(
                        cleanUrl,
                        Candidate(
                            url = cleanUrl,
                            headers = keptHeaders,
                            isAudio = false,
                            isVideo = false,
                            qualityRank = 0,
                            seenAt = System.currentTimeMillis(),
                        ),
                    )
                }
                return
            }

            val isVideoOrAudio = VIDEO_EXT.containsMatchIn(cleanUrl) || AUDIO_EXT.containsMatchIn(cleanUrl)
            if (isVideoOrAudio) {
                val isAudio = AUDIO_EXT.containsMatchIn(cleanUrl) ||
                    (efgTag != null && efgTag.contains("audio", ignoreCase = true))
                val isVideo = !isAudio
                val rank = qualityRank(efgTag, efgBitrate, cleanUrl)
                candidates.putIfAbsent(
                    cleanUrl,
                    Candidate(
                        url = cleanUrl,
                        headers = keptHeaders,
                        isAudio = isAudio,
                        isVideo = isVideo,
                        qualityRank = rank,
                        seenAt = System.currentTimeMillis(),
                    ),
                )
                // Once we have a video track (and ideally an audio track), give the player a brief
                // natural window to fetch the companion track (and step up ABR if it started low).
                val bestVideoRank = candidates.values.filter { it.isVideo }.maxOfOrNull { it.qualityRank } ?: -1
                val hasVideo = bestVideoRank >= 0
                val hasAudio = candidates.values.any { it.isAudio }
                if (hasVideo && hasAudio) {
                    val highTier = bestVideoRank >= 1_000_000 || (bestVideoRank in 80_000..999_999)
                    mainHandler.removeCallbacks(settleRunnable)
                    mainHandler.postDelayed(settleRunnable, if (highTier) 900L else 2_200L)
                } else if (hasVideo) {
                    scheduleSettle(SETTLE_AFTER_VIDEO_MS)
                }
                return
            }
        }

        val serviceWorkers = runCatching { ServiceWorkerController.getInstance() }.getOrNull()
        try {
            withContext(Dispatchers.Main) {
                runCatching {
                    serviceWorkers?.setServiceWorkerClient(object : ServiceWorkerClient() {
                        override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
                            inspectRequest(request.url.toString(), request.requestHeaders.orEmpty())
                            return null
                        }
                    })
                }

                webView = WebView(context.applicationContext).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    // Instagram's mobile site gates reels behind an app-install splash; desktop
                    // Chrome (at the phone's own Chrome version) loads the real web video player.
                    val desktopUa = com.comfort.app.data.GalleryDlPreferences.browserDesktopUserAgent(context)
                    settings.userAgentString = desktopUa
                    currentUserAgent.set(desktopUa)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                    // Give the offscreen WebView realistic desktop viewport dimensions and resume
                    // Chromium timers so the player initializes and fetches streams naturally.
                    measure(
                        View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
                    )
                    layout(0, 0, 1280, 900)
                    onResume()

                    webChromeClient = object : WebChromeClient() {
                        override fun onReceivedTitle(view: WebView, title: String?) {
                            val trimmed = title?.trim().orEmpty()
                            if (trimmed.isNotBlank() && !trimmed.equals("Instagram", ignoreCase = true)) {
                                pageTitle.set(trimmed)
                            }
                        }
                    }

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val u = request.url
                            val scheme = u.scheme?.lowercase()
                            if (scheme != "http" && scheme != "https") {
                                // Prevent intent:// redirects to the Instagram app from blanking WebView.
                                return true
                            }
                            if (isAuthOrChallenge(u.path)) {
                                authWallHit.set(true)
                                if (!done.isCompleted) done.complete(null)
                                return true
                            }
                            return false
                        }

                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            inspectRequest(request.url.toString(), request.requestHeaders.orEmpty())
                            return null
                        }

                        override fun onPageFinished(view: WebView, url: String?) {
                            val path = url?.let { runCatching { Uri.parse(it).path }.getOrNull() }
                            if (isAuthOrChallenge(path)) {
                                authWallHit.set(true)
                                if (!done.isCompleted) done.complete(null)
                                return
                            }
                            scheduleSettle(SETTLE_AFTER_LOAD_MS)
                        }
                    }

                    loadUrl(pageUrl)
                }
            }

            val base = withTimeoutOrNull(MAX_WAIT_MS) { done.await() }
                ?: pickBest(candidates.values.toList(), pageTitle.get(), pageUrl, currentUserAgent.get())
            if (authWallHit.get()) return null to true
            val activeView = webView ?: return base to false
            val finalUrl = withContext(Dispatchers.Main) { runCatching { activeView.url }.getOrNull() } ?: pageUrl
            val shortcode = runCatching {
                Uri.parse(finalUrl).pathSegments.lastOrNull { it.isNotBlank() && it != "p" && it != "reel" && it != "reels" && it != "tv" && it != "share" }
            }.getOrNull().orEmpty()
            val meta = withTimeoutOrNull(2_000L) { readPageMetadata(activeView, pageTitle.get(), shortcode) }
            if (meta != null && meta.slides.size > 1) {
                val first = meta.slides.first()
                return ExtractedMedia(
                    primaryUrl = first.url,
                    pairedAudioUrl = null,
                    isVideo = first.isVideo,
                    pageTitle = meta.title.ifBlank { base?.pageTitle.orEmpty() },
                    uploader = meta.uploader.ifBlank { base?.uploader.orEmpty() },
                    referer = finalUrl,
                    userAgent = currentUserAgent.get(),
                    carouselSlides = meta.slides,
                ) to false
            }
            // If the page's embedded JSON contains the full DASH MPD manifest, pick directly from
            // all available rungs according to [quality] — immune to slow-connection ABR downshifts.
            val dashPick = meta?.dashManifest?.takeIf { it.isNotBlank() }?.let { parseDashManifest(it, quality) }
            if (dashPick != null) {
                return ExtractedMedia(
                    primaryUrl = dashPick.videoUrl,
                    pairedAudioUrl = dashPick.audioUrl ?: base?.pairedAudioUrl,
                    isVideo = true,
                    pageTitle = meta.title.ifBlank { base?.pageTitle.orEmpty() },
                    uploader = meta.uploader.ifBlank { base?.uploader.orEmpty() },
                    referer = base?.referer ?: finalUrl,
                    userAgent = currentUserAgent.get(),
                    extraHeaders = base?.extraHeaders.orEmpty(),
                    qualityNote = dashPick.note,
                ) to false
            }
            if (base == null) {
                if (meta != null && meta.slides.size == 1) {
                    val only = meta.slides.first()
                    return ExtractedMedia(
                        primaryUrl = only.url,
                        pairedAudioUrl = null,
                        isVideo = only.isVideo,
                        pageTitle = meta.title,
                        uploader = meta.uploader,
                        referer = finalUrl,
                        userAgent = currentUserAgent.get(),
                        carouselSlides = meta.slides,
                    ) to false
                }
                return null to false
            }
            return (if (meta != null) {
                base.copy(
                    pageTitle = meta.title.ifBlank { base.pageTitle },
                    uploader = meta.uploader.ifBlank { base.uploader },
                )
            } else {
                base
            }) to false
        } finally {
            mainHandler.removeCallbacks(settleRunnable)
            withContext(Dispatchers.Main) {
                runCatching { serviceWorkers?.setServiceWorkerClient(null) }
                runCatching {
                    webView?.apply {
                        stopLoading()
                        destroy()
                    }
                }
                webView = null
            }
        }
    }

    private fun isAuthOrChallenge(path: String?): Boolean {
        val p = path?.lowercase() ?: return false
        return p.startsWith("/accounts/login") || p.startsWith("/challenge") || p.startsWith("/consent")
    }

    private data class PageMeta(
        val title: String,
        val uploader: String,
        val slides: List<Slide>,
        val dashManifest: String = "",
    )

    private data class DashTrack(
        val url: String,
        val isVideo: Boolean,
        val shortSide: Int,
        val bandwidth: Long,
    )

    private data class DashPick(
        val videoUrl: String,
        val audioUrl: String?,
        val note: String,
    )

    /**
     * Parses Instagram's embedded DASH MPD XML (`video_dash_manifest`) and selects the best video
     * track matching [quality] (using short-side resolution just like yt-dlp's `res:N`) plus the
     * highest-bitrate paired audio track.
     */
    private fun parseDashManifest(xml: String, quality: com.comfort.app.data.VideoQuality): DashPick? {
        val tracks = mutableListOf<DashTrack>()
        runCatching {
            val parser = android.util.Xml.newPullParser()
            parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(java.io.StringReader(xml))
            var adaptMime = ""
            var repMime = ""
            var repWidth = 0
            var repHeight = 0
            var repBandwidth = 0L
            var inBaseUrl = false
            val baseUrlBuf = StringBuilder()
            var event = parser.eventType
            while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                when (event) {
                    org.xmlpull.v1.XmlPullParser.START_TAG -> when (parser.name.lowercase()) {
                        "adaptationset" -> {
                            adaptMime = parser.getAttributeValue(null, "mimeType")
                                ?: parser.getAttributeValue(null, "contentType")
                                ?: ""
                        }
                        "representation" -> {
                            repMime = parser.getAttributeValue(null, "mimeType") ?: adaptMime
                            repWidth = parser.getAttributeValue(null, "width")?.toIntOrNull() ?: 0
                            repHeight = parser.getAttributeValue(null, "height")?.toIntOrNull() ?: 0
                            repBandwidth = parser.getAttributeValue(null, "bandwidth")?.toLongOrNull() ?: 0L
                        }
                        "baseurl" -> {
                            inBaseUrl = true
                            baseUrlBuf.setLength(0)
                        }
                    }
                    org.xmlpull.v1.XmlPullParser.TEXT -> if (inBaseUrl) baseUrlBuf.append(parser.text)
                    org.xmlpull.v1.XmlPullParser.END_TAG -> when (parser.name.lowercase()) {
                        "baseurl" -> {
                            inBaseUrl = false
                            val u = baseUrlBuf.toString().trim()
                            if (u.startsWith("http")) {
                                val lowerMime = repMime.lowercase()
                                val isVideo = lowerMime.startsWith("video") || (repWidth > 0 && repHeight > 0 && !lowerMime.startsWith("audio"))
                                val isAudio = lowerMime.startsWith("audio")
                                if (isVideo || isAudio) {
                                    val shortSide = if (repWidth > 0 && repHeight > 0) minOf(repWidth, repHeight) else maxOf(repWidth, repHeight)
                                    tracks += DashTrack(u, isVideo, shortSide, repBandwidth)
                                }
                            }
                        }
                        "representation" -> {
                            repMime = ""
                            repWidth = 0
                            repHeight = 0
                            repBandwidth = 0L
                        }
                        "adaptationset" -> adaptMime = ""
                    }
                }
                event = parser.next()
            }
        }
        val videos = tracks.filter { it.isVideo }
        if (videos.isEmpty()) return null
        val chosenVideo = when {
            quality == com.comfort.app.data.VideoQuality.LOWEST ->
                videos.minWithOrNull(compareBy<DashTrack> { if (it.shortSide > 0) it.shortSide else Int.MAX_VALUE }.thenBy { it.bandwidth })
            quality.resolutionCap() != null -> {
                val cap = quality.resolutionCap()!!
                videos.filter { it.shortSide in 1..cap }
                    .maxWithOrNull(compareBy<DashTrack> { it.shortSide }.thenBy { it.bandwidth })
                    ?: videos.minWithOrNull(compareBy<DashTrack> { if (it.shortSide > 0) it.shortSide else Int.MAX_VALUE }.thenBy { it.bandwidth })
            }
            else ->
                videos.maxWithOrNull(compareBy<DashTrack> { it.shortSide }.thenBy { it.bandwidth })
        } ?: return null
        val chosenAudio = tracks.filter { !it.isVideo }.maxByOrNull { it.bandwidth }
        val kbps = chosenVideo.bandwidth / 1000
        val note = "dash ${chosenVideo.shortSide}p ${kbps}kbps (${videos.size} rungs)"
        return DashPick(chosenVideo.url, chosenAudio?.url, note)
    }

    /**
     * One-shot, read-only DOM metadata & embedded-JSON read executed right before the WebView is
     * destroyed. Creates no window globals, touches no prototypes, makes no network requests, and
     * mutates nothing in the DOM.
     */
    private suspend fun readPageMetadata(view: WebView, fallbackTitle: String, shortcode: String): PageMeta? {
        val deferred = CompletableDeferred<String?>()
        val safeCode = shortcode.replace("\\", "").replace("'", "")
        val js = """
            (function(){
              try {
                var targetCode = '$safeCode';
                var m = function(s){ var e = document.querySelector(s); return e ? (e.getAttribute('content') || '').trim() : ''; };
                var h1El = document.querySelector('h1');
                var h1 = (h1El && h1El.innerText) ? h1El.innerText.trim() : '';
                var authorEl = document.querySelector('article header a[href^="/"], main header a[href^="/"], header a[href^="/"]');
                var author = (authorEl && authorEl.innerText) ? authorEl.innerText.trim() : '';
                var slides = [];
                var jsonCaption = '';
                var jsonAuthor = '';
                var dashManifest = '';
                var bestCand = function(arr){
                  if (!Array.isArray(arr) || !arr.length) return '';
                  var best = arr[0];
                  var bestArea = (best.width || 0) * (best.height || 0);
                  for (var i = 1; i < arr.length; i++) {
                    var area = (arr[i].width || 0) * (arr[i].height || 0);
                    if (area > bestArea) { best = arr[i]; bestArea = area; }
                  }
                  return best && best.url ? best.url : '';
                };
                var extractItem = function(item){
                  if (!item || typeof item !== 'object') return null;
                  if (Array.isArray(item.video_versions) && item.video_versions.length) {
                    var vu = bestCand(item.video_versions);
                    if (vu) return { url: vu, isVideo: true };
                  }
                  if (item.video_url) return { url: item.video_url, isVideo: true };
                  if (item.image_versions2 && Array.isArray(item.image_versions2.candidates)) {
                    var iu = bestCand(item.image_versions2.candidates);
                    if (iu) return { url: iu, isVideo: false };
                  }
                  if (item.display_url) return { url: item.display_url, isVideo: false };
                  return null;
                };
                var visit = function(node, depth){
                  if (!node || typeof node !== 'object' || depth > 18 || slides.length > 0) return;
                  if (Array.isArray(node)) {
                    for (var i = 0; i < node.length; i++) { visit(node[i], depth + 1); if (slides.length > 0) return; }
                    return;
                  }
                  var code = node.code || node.shortcode || '';
                  var matchesCode = !targetCode || code === targetCode;
                  if (matchesCode && Array.isArray(node.carousel_media) && node.carousel_media.length > 0) {
                    for (var j = 0; j < node.carousel_media.length; j++) {
                      var s = extractItem(node.carousel_media[j]);
                      if (s) slides.push(s);
                    }
                    if (node.caption && node.caption.text) jsonCaption = node.caption.text;
                    if (node.user && node.user.username) jsonAuthor = node.user.username;
                    return;
                  }
                  if (matchesCode && node.edge_sidecar_to_children && Array.isArray(node.edge_sidecar_to_children.edges)) {
                    var edges = node.edge_sidecar_to_children.edges;
                    for (var k = 0; k < edges.length; k++) {
                      var s2 = extractItem(edges[k] && edges[k].node);
                      if (s2) slides.push(s2);
                    }
                    if (node.owner && node.owner.username) jsonAuthor = node.owner.username;
                    return;
                  }
                  if (targetCode && code === targetCode && (node.image_versions2 || node.video_versions || node.display_url || node.video_url || node.video_dash_manifest || (node.dash_info && node.dash_info.video_dash_manifest))) {
                    var single = extractItem(node);
                    if (single) slides.push(single);
                    var dm = node.video_dash_manifest || (node.dash_info && node.dash_info.video_dash_manifest) || '';
                    if (typeof dm === 'string' && dm.indexOf('<MPD') !== -1) dashManifest = dm;
                    if (node.caption && node.caption.text) jsonCaption = node.caption.text;
                    if (node.user && node.user.username) jsonAuthor = node.user.username;
                    if (!jsonAuthor && node.owner && node.owner.username) jsonAuthor = node.owner.username;
                    return;
                  }
                  var keys = Object.keys(node);
                  for (var idx = 0; idx < keys.length; idx++) {
                    var v = node[keys[idx]];
                    if (v && typeof v === 'object') { visit(v, depth + 1); if (slides.length > 0) return; }
                  }
                };
                var scripts = document.querySelectorAll('script[type="application/json"]');
                for (var si = 0; si < scripts.length && slides.length === 0; si++) {
                  var txt = scripts[si].textContent || '';
                  if (txt.indexOf('carousel_media') === -1 && txt.indexOf('edge_sidecar_to_children') === -1 && (!targetCode || txt.indexOf(targetCode) === -1)) continue;
                  try { visit(JSON.parse(txt), 0); } catch (e) {}
                }
                return JSON.stringify({
                  title: (document.title || '').trim(),
                  ogTitle: m('meta[property="og:title"]'),
                  ogDesc: m('meta[property="og:description"]') || m('meta[name="description"]'),
                  h1: h1,
                  author: author,
                  jsonCaption: jsonCaption,
                  jsonAuthor: jsonAuthor,
                  dashManifest: dashManifest,
                  slides: slides
                });
              } catch (e) { return '{}'; }
            })()
        """.trimIndent()
        withContext(Dispatchers.Main) {
            runCatching {
                view.evaluateJavascript(js) { raw ->
                    if (!deferred.isCompleted) deferred.complete(raw)
                }
            }.onFailure {
                if (!deferred.isCompleted) deferred.complete(null)
            }
        }
        val raw = deferred.await() ?: return null
        return parseInstagramMetadata(raw, fallbackTitle)
    }

    private val ON_INSTAGRAM_RE = Regex("""^(.+?)\s+on\s+Instagram(?::\s*["“]?(.+?)["”]?)?$""", RegexOption.IGNORE_CASE)
    private val DESC_AUTHOR_RE = Regex("""-\s*([A-Za-z0-9._]+)\s+on\s+[A-Z][a-z]+\s+\d+,\s+\d{4}:\s*["“]?(.+?)["”]?$""")
    private val GENERIC_TITLE_RE = Regex("""^(?:\(\d+\)\s*)?Instagram(?:\s*[-•|]\s*.*)?$""", RegexOption.IGNORE_CASE)

    private fun parseInstagramMetadata(rawJsResult: String, fallbackTitle: String): PageMeta? {
        val obj = runCatching {
            val unwrapped = org.json.JSONTokener(rawJsResult).nextValue() as? String ?: return null
            JSONObject(unwrapped)
        }.getOrNull() ?: return null

        val docTitle = obj.optString("title").trim()
        val ogTitle = obj.optString("ogTitle").trim()
        val ogDesc = obj.optString("ogDesc").trim()
        val h1 = obj.optString("h1").trim()
        val domAuthor = obj.optString("author").trim().removePrefix("@")
        val jsonCaption = obj.optString("jsonCaption").trim()
        val jsonAuthor = obj.optString("jsonAuthor").trim().removePrefix("@")
        val dashManifest = obj.optString("dashManifest").trim()

        val slides = buildList {
            val arr = obj.optJSONArray("slides")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val u = item.optString("url").trim()
                    if (u.startsWith("http")) {
                        add(Slide(url = u, isVideo = item.optBoolean("isVideo", false)))
                    }
                }
            }
        }

        var uploader = jsonAuthor.ifBlank {
            domAuthor.takeIf { it.isNotBlank() && !it.equals("Instagram", ignoreCase = true) }.orEmpty()
        }
        var caption = jsonCaption

        // 1. Parse "Author on Instagram: \"caption\"" from ogTitle or docTitle.
        for (candidate in listOf(ogTitle, docTitle)) {
            val m = ON_INSTAGRAM_RE.find(candidate) ?: continue
            if (uploader.isBlank()) uploader = m.groupValues[1].trim().removePrefix("@")
            val c = m.groupValues[2].trim()
            if (c.isNotBlank() && caption.isBlank()) caption = c
        }

        // 2. Parse "12K likes, 4 comments - username on May 1, 2026: \"caption\"" from ogDesc.
        DESC_AUTHOR_RE.find(ogDesc)?.let { m ->
            if (uploader.isBlank()) uploader = m.groupValues[1].trim()
            val c = m.groupValues[2].trim()
            if (c.isNotBlank() && caption.isBlank()) caption = c
        }

        // 3. Rendered <h1> caption is often the most complete caption on logged-in desktop reels.
        if (h1.isNotBlank() && !GENERIC_TITLE_RE.matches(h1)) {
            if (caption.isBlank() || h1.length > caption.length) caption = h1
        }

        // 4. Non-generic ogTitle / docTitle / fallbackTitle.
        val rawTitle = caption.ifBlank {
            listOf(ogTitle, docTitle, fallbackTitle)
                .firstOrNull { it.isNotBlank() && !GENERIC_TITLE_RE.matches(it) }
                .orEmpty()
        }

        val cleanTitle = rawTitle
            .replace(Regex("""\s+"""), " ")
            .trim(' ', '"', '“', '”', '\'')
            .let { if (it.length > 120) it.take(119).trimEnd() + "…" else it }

        val cleanUploader = uploader
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(60)

        return PageMeta(title = cleanTitle, uploader = cleanUploader, slides = slides, dashManifest = dashManifest)
    }

    /** Extracts `(vencode_tag, bitrate)` from Instagram's base64-encoded JSON `efg` query param. */
    private fun decodeEfg(url: String): Pair<String?, Int>? {
        val efg = runCatching { Uri.parse(url).getQueryParameter("efg") }.getOrNull() ?: return null
        val jsonText = runCatching {
            val padded = efg.replace('-', '+').replace('_', '/')
            String(Base64.decode(padded, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrNull() ?: return null
        return runCatching {
            val obj = JSONObject(jsonText)
            obj.optString("vencode_tag").ifBlank { null } to obj.optInt("bitrate", 0)
        }.getOrNull()
    }

    private fun qualityRank(efgTag: String?, bitrate: Int, url: String): Int {
        if (bitrate > 0) return bitrate
        if (efgTag == null) return 100
        val lower = efgTag.lowercase()
        val qTier = QUALITY_Q_RE.find(lower)?.groupValues?.get(1)?.toIntOrNull()
        if (qTier != null) return qTier * 1000
        val height = HEIGHT_RE.find(lower)?.groupValues?.get(1)?.toIntOrNull()
        val base = when {
            height != null -> height * 100
            "progressive" in lower -> 72_000
            "vp9" in lower -> 70_000
            "h264" in lower -> 60_000
            else -> 20_000
        }
        return base + if ("bytestart=" !in url) 10 else 0
    }

    private fun pickBest(
        items: List<Candidate>,
        pageTitle: String,
        pageUrl: String,
        userAgent: String,
    ): ExtractedMedia? {
        val videos = items.filter { it.isVideo }.sortedWith(
            compareByDescending<Candidate> { it.qualityRank }.thenBy { it.seenAt },
        )
        if (videos.isNotEmpty()) {
            val bestVideo = videos.first()
            val audio = items.filter { it.isAudio }.minByOrNull { it.seenAt }
            val referer = bestVideo.headers.entries
                .firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value ?: pageUrl
            return ExtractedMedia(
                primaryUrl = bestVideo.url,
                pairedAudioUrl = audio?.url,
                isVideo = true,
                pageTitle = pageTitle,
                referer = referer,
                userAgent = userAgent,
                extraHeaders = bestVideo.headers,
            )
        }
        // Only return a single-image post; multi-image carousels only load the first slide passively,
        // so returning null lets Instaloader/gallery-dl fetch all slides cleanly.
        val images = items.filter { !it.isVideo && !it.isAudio }
        if (images.size == 1) {
            val img = images.first()
            val referer = img.headers.entries
                .firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value ?: pageUrl
            return ExtractedMedia(
                primaryUrl = img.url,
                pairedAudioUrl = null,
                isVideo = false,
                pageTitle = pageTitle,
                referer = referer,
                userAgent = userAgent,
                extraHeaders = img.headers,
            )
        }
        return null
    }
}
