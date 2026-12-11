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

    data class ExtractedMedia(
        val primaryUrl: String,
        val pairedAudioUrl: String? = null,
        val isVideo: Boolean = true,
        val pageTitle: String = "",
        val referer: String,
        val userAgent: String,
        val extraHeaders: Map<String, String> = emptyMap(),
    )

    private data class Candidate(
        val url: String,
        val headers: Map<String, String>,
        val isAudio: Boolean,
        val isVideo: Boolean,
        val qualityRank: Int,
        val seenAt: Long,
    )

    private const val MAX_WAIT_MS = 12_000L
    private const val SETTLE_AFTER_VIDEO_MS = 2_500L
    private const val SETTLE_AFTER_LOAD_MS = 3_000L

    private val MEDIA_HOST_SUFFIXES = listOf("cdninstagram.com", "fbcdn.net")
    private val VIDEO_EXT = Regex("""\.(mp4|webm|m4v|mov)(?:[?#]|$)""", RegexOption.IGNORE_CASE)
    private val AUDIO_EXT = Regex("""\.(m4a|mp3|aac|opus)(?:[?#]|$)""", RegexOption.IGNORE_CASE)
    private val IMAGE_EXT = Regex("""\.(jpe?g|webp|png|heic)(?:[?#]|$)""", RegexOption.IGNORE_CASE)
    private val SMALL_AVATAR_HINT = Regex("""(?:[/._]s(?:150|240|320)x\d+[/._]|t51\.2885-19|profile_pic|thumbnail)""", RegexOption.IGNORE_CASE)
    private val HEIGHT_RE = Regex("""(\d{3,4})p""", RegexOption.IGNORE_CASE)
    private val QUALITY_Q_RE = Regex("""_q(\d+)\b""", RegexOption.IGNORE_CASE)

    /**
     * Loads [pageUrl] in a standard offscreen WebView on the main thread and waits up to
     * [MAX_WAIT_MS] for media requests to be observed passively. Returns null if no usable media
     * is seen or if the site redirects to a login/challenge page.
     */
    suspend fun extractInstagram(context: Context, pageUrl: String): ExtractedMedia? {
        val mainHandler = Handler(Looper.getMainLooper())
        val done = CompletableDeferred<ExtractedMedia?>()
        val candidates = ConcurrentHashMap<String, Candidate>()
        val pageTitle = java.util.concurrent.atomic.AtomicReference("")
        val currentUserAgent = java.util.concurrent.atomic.AtomicReference("")
        val settleScheduled = java.util.concurrent.atomic.AtomicBoolean(false)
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
                // natural window to fetch the companion track, then finish.
                val hasVideo = candidates.values.any { it.isVideo }
                val hasAudio = candidates.values.any { it.isAudio }
                if (hasVideo && hasAudio) {
                    mainHandler.removeCallbacks(settleRunnable)
                    mainHandler.postDelayed(settleRunnable, 900L)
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
                                if (!done.isCompleted) done.complete(null)
                                return
                            }
                            scheduleSettle(SETTLE_AFTER_LOAD_MS)
                        }
                    }

                    loadUrl(pageUrl)
                }
            }

            return withTimeoutOrNull(MAX_WAIT_MS) { done.await() }
                ?: pickBest(candidates.values.toList(), pageTitle.get(), pageUrl, currentUserAgent.get())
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
