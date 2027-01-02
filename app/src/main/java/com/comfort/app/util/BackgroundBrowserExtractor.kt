package com.comfort.app.util

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.comfort.app.data.VideoQuality
import com.comfort.app.data.VideoSiteRouter
import com.comfort.app.util.InstagramMediaParser.Candidate
import com.comfort.app.util.InstagramMediaParser.PageMeta
import com.comfort.app.util.InstagramMediaParser.isDecisive
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Passively resolves Instagram post/reel/story CDN media URLs using a standard offscreen Android
 * WebView and the user's real browser cookies — with no JavascriptInterface globals and no
 * DOM/prototype tampering. One read-only script runs at most once per page (readPageMetadata, after
 * the page finishes loading) to read the post's or story's data from the page's embedded JSON
 * without changing anything.
 *
 * For posts/reels, media URLs are also observed at the native [WebViewClient.shouldInterceptRequest]
 * layer (plus [ServiceWorkerController]) as Instagram's own web player fetches them. Stories and
 * highlights are extracted strictly from preloaded `reels_media` JSON (requiring a signed-in
 * browser session) without clicking the "View story" interstitial. If Instagram redirects to a
 * login wall or challenge page, extraction stops immediately and returns null so DownloadWorker
 * can fall back cleanly to its normal engines.
 *
 * Pure URL/DASH/efg/metadata parsing lives in [InstagramMediaParser], and the one-shot read-only
 * metadata JS walker lives in [InstagramMetadataScript].
 */
object BackgroundBrowserExtractor {

    data class Slide(
        val url: String,
        val isVideo: Boolean,
        /** A small picture of it (a video's cover), for the preview's picker; null if none. */
        val thumb: String? = null,
        /** A video's url is one of its versions, picked by the quality setting (a whole file with
         * its sound), rather than whatever the page gave. */
        val picked: Boolean = false,
        /** A video's length, when the page's data has it (the Configure sheet's GIF needs it). */
        val durationMs: Long? = null,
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
        /** When the post was published (epoch seconds), from the page's data; null if unknown. */
        val uploadedAt: Long? = null,
        /** A single video's length, when the page's data has it (see [Slide.durationMs]). */
        val durationMs: Long? = null,
        /** The post's whole caption (the title is its first 120 characters). */
        val description: String = "",
        /** A picture of the post (a video's cover frame, a carousel's first), for its card while
         * it downloads; null if the page had none. */
        val coverUrl: String? = null,
        /** Raw DASH MPD XML from the page's JSON when present, so changing quality in Configure
         * re-selects from the cached rungs without loading the Instagram page a second time. */
        val dashManifest: String = "",
    ) {
        fun withQuality(quality: VideoQuality): ExtractedMedia {
            if (dashManifest.isBlank()) return this
            val pick = InstagramMediaParser.parseDashManifest(dashManifest, quality) ?: return this
            return copy(
                primaryUrl = pick.videoUrl,
                pairedAudioUrl = pick.audioUrl ?: pairedAudioUrl,
                qualityNote = pick.note,
            )
        }
    }

    internal data class StoryTarget(
        val username: String?,
        val itemPk: String?,
        val highlightId: String?,
    )

    /** One of a video's versions in the page's data: a whole file with its sound. */
    internal data class Version(val url: String, val width: Int, val height: Int) {
        val shortSide: Int get() = if (width > 0 && height > 0) minOf(width, height) else maxOf(width, height)
    }

    /** How one look at the page ended, besides media found or not. */
    private enum class Stop {
        /** Nothing seen in time: worth another try (a slow network). */
        NONE,
        /** A login, challenge or consent page: the engines' turn. */
        AUTH_WALL,
        /** The page finished cleanly without embedded media (e.g. a story with no SSR payload or
         * redirected away from /stories/): hand off to the engines without retrying. */
        NO_RETRY,
        /** The post isn't there (deleted, or the link's wrong): no use trying again. */
        UNAVAILABLE,
    }

    /** The post isn't there (deleted, or the link's wrong): the download fails with this, the
     * engines having nothing to fetch either. Its wording is EngineErrors' "isn't available". */
    class PostUnavailable : java.io.IOException("Instagram: this post could not be found. It may have been removed.")

    private const val PACING_PREFS = "ig_extractor_pacing"
    private const val KEY_LOAD_TIMES = "load_times"
    private const val HOUR_MS = 60L * 60L * 1000L

    // How long the single post-load metadata read may take.
    private const val META_READ_TIMEOUT_MS = 2_000L

    // Instagram's title for a post that isn't there ("Page not found • Instagram", and the like).
    // From the start only: a post's own title is its caption, which may say anything.
    // A missing post's page loads like any other (200) with "Post isn't available • Instagram".
    private val UNAVAILABLE_TITLE = Regex(
        """^(?:page not found|post isn.t available|(?:sorry, )?this page isn.t available|content (?:isn.t|not) available)""",
        RegexOption.IGNORE_CASE,
    )

    // One page at a time: its service workers' requests come through the app's one client
    // (ServiceWorkerRequests) with nothing to tell which page they're for, so two at once (two
    // signed-out downloads, or the preview and a download) took each other's videos.
    private val oneAtATime = Mutex()

    @Volatile private var lastLoadFinishedAt: Long = 0L

    private fun readRecentLoads(context: Context, now: Long): MutableList<Long> {
        val raw = runCatching {
            context.getSharedPreferences(PACING_PREFS, Context.MODE_PRIVATE).getString(KEY_LOAD_TIMES, null)
        }.getOrNull().orEmpty()
        if (raw.isBlank()) return mutableListOf()
        return raw.split(',')
            .mapNotNull { it.toLongOrNull() }
            .filter { now - it in 0L until HOUR_MS }
            .toMutableList()
    }

    private fun saveRecentLoads(context: Context, times: List<Long>) {
        runCatching {
            context.getSharedPreferences(PACING_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LOAD_TIMES, times.joinToString(","))
                .apply()
        }
    }

    /**
     * Enforces [InstagramExtractorConfig.Config.maxLoadsPerHour] and a random gap between
     * consecutive background loads ([minGapMs]..[maxGapMs]) so batch downloads don't hit
     * Instagram back-to-back like a script. Returns false if the hourly cap is reached or if
     * waiting would exceed [deadlineMs].
     */
    private suspend fun paceBeforeLoad(
        context: Context,
        cfg: InstagramExtractorConfig.Config,
        deadlineMs: Long?,
    ): Boolean {
        val now = System.currentTimeMillis()
        if (deadlineMs != null && deadlineMs - now < 2_000L) return false
        val recent = readRecentLoads(context, now)
        if (cfg.maxLoadsPerHour > 0 && recent.size >= cfg.maxLoadsPerHour) {
            android.util.Log.i("BackgroundBrowserExtractor", "Hourly cap reached (${recent.size}/${cfg.maxLoadsPerHour}); falling back to engines")
            return false
        }
        val prev = lastLoadFinishedAt
        if (prev > 0L && cfg.maxGapMs > 0L) {
            val gap = if (cfg.maxGapMs > cfg.minGapMs) {
                kotlin.random.Random.nextLong(cfg.minGapMs, cfg.maxGapMs + 1L)
            } else {
                cfg.minGapMs
            }
            val remaining = (prev + gap) - System.currentTimeMillis()
            if (remaining > 0L) {
                if (deadlineMs != null && remaining >= (deadlineMs - System.currentTimeMillis()) - 2_000L) return false
                kotlinx.coroutines.delay(remaining)
            }
        }
        val ts = System.currentTimeMillis()
        val updated = readRecentLoads(context, ts).apply { add(ts) }
        saveRecentLoads(context, updated)
        return true
    }

    /**
     * Loads [pageUrl] in a standard offscreen WebView on the main thread and waits up to
     * `cfg.maxWaitMs` for its media, retrying once on a slow-network timeout (not after a login or
     * challenge page). Throws [PostUnavailable] for a post that isn't there.
     */
    suspend fun extractInstagram(
        context: Context,
        pageUrl: String,
        quality: VideoQuality = VideoQuality.BEST,
        // At most this long once its turn comes (the preview's cap): waiting for another page
        // to finish took up all of it, the preview giving up without trying.
        capMs: Long? = null,
    ): ExtractedMedia? = oneAtATime.withLock {
        if (capMs == null) attempts(context, pageUrl, quality, null)
        else withTimeoutOrNull(capMs) { attempts(context, pageUrl, quality, capMs) }
    }

    private suspend fun attempts(
        context: Context,
        link: String,
        quality: VideoQuality,
        capMs: Long?,
    ): ExtractedMedia? {
        val pageUrl = postPage(link)
        if (pageUrl.isBlank()) return null
        // Stories/highlights are never served to logged-out visitors; skip before pacing or WebView init.
        if (storyTarget(pageUrl) != null && !hasBrowserSessionCookie()) return null
        // In the background: a slow or unreachable host held the download up (see refreshInBackground).
        InstagramExtractorConfig.refreshInBackground(context)
        val cfg = InstagramExtractorConfig.current(context)
        val deadlineMs = capMs?.let { System.currentTimeMillis() + it }
        for (attempt in 1..cfg.maxAttempts) {
            if (!paceBeforeLoad(context, cfg, deadlineMs)) return null
            val (media, stop) = try {
                extractInstagramOnce(context, pageUrl, quality, cfg)
            } finally {
                lastLoadFinishedAt = System.currentTimeMillis()
            }
            if (stop == Stop.UNAVAILABLE) throw PostUnavailable()
            if (media != null || stop != Stop.NONE) return media
            if (attempt < cfg.maxAttempts) {
                kotlinx.coroutines.delay(cfg.retryDelayMs)
            }
        }
        return null
    }

    internal fun browserInstagramCookies(): String =
        runCatching { CookieManager.getInstance().getCookie("https://www.instagram.com/") }.getOrNull().orEmpty()

    private fun hasBrowserSessionCookie(): Boolean =
        hasSessionCookie(browserInstagramCookies())

    /** True when [url] can be attempted via the background browser extractor: posts/reels work
     * signed-in or signed-out, while stories and highlights require an active Instagram browser
     * session cookie so logged-out downloads skip directly to engines. */
    fun canExtractUrl(context: Context, url: String): Boolean {
        if (VideoSiteRouter.isInstagramPost(url)) return true
        if (!VideoSiteRouter.isInstagramStory(url)) return false
        return hasBrowserSessionCookie()
    }

    // Pure URL / parsing / script helpers — delegated to InstagramMediaParser and InstagramMetadataScript.
    internal fun postCode(link: String): String? = InstagramMediaParser.postCode(link)
    internal fun storyTarget(link: String): StoryTarget? = InstagramMediaParser.storyTarget(link)
    internal fun hasSessionCookie(cookies: String?): Boolean = InstagramMediaParser.hasSessionCookie(cookies)
    internal fun isVideoOnlyUrl(link: String): Boolean = InstagramMediaParser.isVideoOnlyUrl(link)
    internal fun postPage(link: String): String = InstagramMediaParser.postPage(link)
    internal fun pickVersion(all: List<Version>, quality: VideoQuality): Version? = InstagramMediaParser.pickVersion(all, quality)
    internal fun isHighTierVideo(efgBitrate: Int, rank: Int): Boolean = InstagramMediaParser.isHighTierVideo(efgBitrate, rank)
    internal fun buildMetadataReadScript(shortcode: String, story: StoryTarget?): String = InstagramMetadataScript.build(shortcode, story)

    private suspend fun extractInstagramOnce(
        context: Context,
        pageUrl: String,
        quality: VideoQuality,
        cfg: InstagramExtractorConfig.Config,
    ): Pair<ExtractedMedia?, Stop> {
        val story = storyTarget(pageUrl)
        val isStory = story != null
        val mainHandler = Handler(Looper.getMainLooper())
        val done = CompletableDeferred<ExtractedMedia?>()
        val candidates = ConcurrentHashMap<String, Candidate>()
        val pageTitle = AtomicReference("")
        val currentUserAgent = AtomicReference("")
        val settleScheduled = AtomicBoolean(false)
        val stop = AtomicReference(Stop.NONE)
        val pageLoaded = AtomicBoolean(false)
        val pageFinished = CompletableDeferred<Unit>()
        var webView: WebView? = null
        val settleRunnable = Runnable {
            if (!done.isCompleted) {
                done.complete(InstagramMediaParser.pickBest(candidates.values.toList(), pageTitle.get(), pageUrl, currentUserAgent.get()))
            }
        }

        fun stopWith(why: Stop) {
            stop.compareAndSet(Stop.NONE, why)
            if (!done.isCompleted) done.complete(null)
        }

        fun scheduleSettle(delayMs: Long) {
            if (settleScheduled.compareAndSet(false, true)) {
                mainHandler.postDelayed(settleRunnable, delayMs)
            }
        }

        val bestVideoRankRef = AtomicInteger(-1)
        val hasHighTierVideoRef = AtomicBoolean(false)
        val hasAudioRef = AtomicBoolean(false)

        fun inspectRequest(rawUrl: String, headers: Map<String, String>) {
            // Stories/highlights come strictly from verified reels_media JSON (never unattributed
            // CDN traffic, which could belong to an adjacent user's preloaded story or a redirect).
            if (isStory) return
            val host = runCatching { Uri.parse(rawUrl).host?.lowercase() }.getOrNull() ?: return
            if (cfg.mediaHostSuffixes.none { host == it || host.endsWith(".$it") }) return
            // Instagram's own interface (icons, its pictures for "Post isn't available"), never a
            // post's media: one was saved as the post of a missing one.
            if (host.startsWith("static.") || "/rsrc.php/" in rawUrl) return

            val cleanUrl = MediaSniffer.wholeFile(rawUrl)
            // Short-circuit duplicate byte-range chunks before base64/JSON efg decoding or header copying.
            if (candidates.containsKey(cleanUrl)) return

            val keptHeaders = headers.filterKeys { !it.equals("cookie", ignoreCase = true) }
            val efg = InstagramMediaParser.decodeEfg(cleanUrl)
            val efgTag = efg?.tag
            val efgBitrate = efg?.bitrate ?: 0

            if (InstagramMediaParser.IMAGE_EXT.containsMatchIn(cleanUrl)) {
                if (!cfg.smallAvatarRegex.containsMatchIn(cleanUrl) &&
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

            val isVideoOrAudio = InstagramMediaParser.VIDEO_EXT.containsMatchIn(cleanUrl) ||
                InstagramMediaParser.AUDIO_EXT.containsMatchIn(cleanUrl)
            if (isVideoOrAudio) {
                val isAudio = InstagramMediaParser.AUDIO_EXT.containsMatchIn(cleanUrl) ||
                    (efgTag != null && efgTag.contains("audio", ignoreCase = true))
                val isVideo = !isAudio
                val rank = InstagramMediaParser.qualityRank(efgTag, efgBitrate, cleanUrl)
                val inserted = candidates.putIfAbsent(
                    cleanUrl,
                    Candidate(
                        url = cleanUrl,
                        headers = keptHeaders,
                        isAudio = isAudio,
                        isVideo = isVideo,
                        qualityRank = rank,
                        seenAt = System.currentTimeMillis(),
                        assetId = efg?.assetId,
                    ),
                ) == null
                if (!inserted) return
                val improvedVideo = isVideo && rank > bestVideoRankRef.getAndUpdate { prev -> maxOf(prev, rank) }
                if (isVideo && isHighTierVideo(efgBitrate, rank)) hasHighTierVideoRef.set(true)
                val firstAudio = isAudio && hasAudioRef.compareAndSet(false, true)
                // Once we have a video track (and ideally an audio track), give the player a brief
                // natural window to fetch the companion track (and step up ABR if it started low).
                val bestVideoRank = bestVideoRankRef.get()
                val hasVideo = bestVideoRank >= 0
                val hasAudio = hasAudioRef.get()
                if (hasVideo && hasAudio && (improvedVideo || firstAudio)) {
                    val highTier = hasHighTierVideoRef.get()
                    settleScheduled.set(true)
                    mainHandler.removeCallbacks(settleRunnable)
                    mainHandler.postDelayed(settleRunnable, if (highTier) cfg.settleHighTierMs else cfg.settleLowTierMs)
                } else if (hasVideo) {
                    scheduleSettle(cfg.settleAfterVideoMs)
                }
                return
            }
        }

        // Service workers' requests too, through the app's one client (shared with the in-app
        // browser's tab: taking it over broke the browser's, see ServiceWorkerRequests).
        // Not while the browser's tab is on screen: they may be its page's (a reel playing there).
        // Nor one that names another post as its page (the browser's tab, off the screen, still
        // playing a reel): only the one shared client sees these, for every page.
        val ownCode = postCode(pageUrl)
        val swWatcher: (WebResourceRequest) -> Unit = { request ->
            val headers = request.requestHeaders.orEmpty()
            val referer = headers.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value
            val otherPost = ownCode != null && referer != null && postCode(referer)?.let { it != ownCode } == true
            if (!ServiceWorkerRequests.browserOnScreen && !otherPost) inspectRequest(request.url.toString(), headers)
        }
        try {
            withContext(Dispatchers.Main) {
                if (!isStory) ServiceWorkerRequests.watch(swWatcher)

                webView = WebView(context.applicationContext).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    @Suppress("DEPRECATION")
                    settings.allowFileAccessFromFileURLs = false
                    @Suppress("DEPRECATION")
                    settings.allowUniversalAccessFromFileURLs = false
                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    // Instagram's mobile site gates reels behind an app-install splash; desktop
                    // Chrome (at the phone's own Chrome version) loads the real web video player.
                    val desktopUa = com.comfort.app.data.GalleryDlPreferences.browserDesktopUserAgent(context)
                    settings.userAgentString = desktopUa
                    // And the rest of what it says it is, to match (client hints, userAgentData),
                    // without naming the app (X-Requested-With).
                    DesktopIdentity.apply(settings, desktop = true)
                    DesktopIdentity.hideAppName(settings)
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
                            if (UNAVAILABLE_TITLE.containsMatchIn(trimmed)) {
                                // For stories, fall back to engines rather than throwing PostUnavailable
                                // (e.g. cookies.txt may belong to an account that follows a private user).
                                stopWith(if (isStory) Stop.NO_RETRY else Stop.UNAVAILABLE)
                                return
                            }
                            if (trimmed.isNotBlank() && !trimmed.equals("Instagram", ignoreCase = true)) {
                                pageTitle.set(trimmed)
                            }
                        }
                    }

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val u = request.url
                            val scheme = u.scheme?.lowercase()
                            if (scheme != "https") {
                                // Prevent intent:// or cleartext redirects from leaving HTTPS Instagram pages.
                                return true
                            }
                            val host = u.host?.lowercase().orEmpty()
                            val allowedHost = VideoSiteRouter.isInstagramHostName(host) ||
                                host == "facebook.com" || host.endsWith(".facebook.com") ||
                                cfg.mediaHostSuffixes.any { host == it || host.endsWith(".$it") }
                            if (!allowedHost) return true
                            if (InstagramMediaParser.isAuthOrChallenge(u.path, cfg)) {
                                stopWith(Stop.AUTH_WALL)
                                return true
                            }
                            if (isStory && request.isForMainFrame &&
                                VideoSiteRouter.isInstagramHostName(host) &&
                                u.path?.lowercase()?.startsWith("/stories/") != true
                            ) {
                                stopWith(Stop.NO_RETRY)
                                return true
                            }
                            return false
                        }

                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            inspectRequest(request.url.toString(), request.requestHeaders.orEmpty())
                            return null
                        }

                        // The post itself answered 404/410: it's gone (or the link's wrong).
                        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                            if (request.isForMainFrame && errorResponse.statusCode in setOf(404, 410)) {
                                stopWith(if (isStory) Stop.NO_RETRY else Stop.UNAVAILABLE)
                            }
                        }

                        // The page is showing (well before it has finished loading: 3-5 s later on
                        // Instagram, logged): its data can be looked at from here.
                        override fun onPageCommitVisible(view: WebView, url: String?) {
                            if (!InstagramMediaParser.isAuthOrChallenge(url?.let { runCatching { Uri.parse(it).path }.getOrNull() }, cfg)) {
                                pageLoaded.set(true)
                            }
                        }

                        override fun onPageFinished(view: WebView, url: String?) {
                            val path = url?.let { runCatching { Uri.parse(it).path }.getOrNull() }
                            if (InstagramMediaParser.isAuthOrChallenge(path, cfg)) {
                                stopWith(Stop.AUTH_WALL)
                                return
                            }
                            if (isStory && path != null && !path.lowercase().startsWith("/stories/")) {
                                stopWith(Stop.NO_RETRY)
                                return
                            }
                            pageLoaded.set(true)
                            pageFinished.complete(Unit)
                            if (!isStory) scheduleSettle(cfg.settleAfterLoadMs)
                        }
                    }

                    loadUrl(pageUrl)
                }
            }

            val activeView = webView ?: return null to Stop.NONE
            suspend fun currentUrl(): String =
                withContext(Dispatchers.Main) { runCatching { activeView.url }.getOrNull() } ?: pageUrl
            suspend fun shortcodeNow(url: String): String =
                postCode(url) ?: postCode(pageUrl).orEmpty()

            // Wait passively (no JS polling) until either the page finishes loading, the player
            // settles, or a stop condition (auth wall / 404) fires. Then run readPageMetadata at
            // most once to read the embedded JSON (carousels, DASH rungs, stories, caption, cover).
            val deadline = System.currentTimeMillis() + cfg.maxWaitMs
            val firstEvent = CompletableDeferred<Unit>()
            done.invokeOnCompletion { firstEvent.complete(Unit) }
            pageFinished.invokeOnCompletion { firstEvent.complete(Unit) }
            withTimeoutOrNull(cfg.maxWaitMs) { firstEvent.await() }
            if (stop.get() != Stop.NONE) return null to stop.get()

            var meta: PageMeta? = null
            var metaRead = false
            if (pageFinished.isCompleted && !done.isCompleted) {
                val nowUrl = currentUrl()
                meta = withTimeoutOrNull(META_READ_TIMEOUT_MS) {
                    readPageMetadata(activeView, pageTitle.get(), shortcodeNow(nowUrl), story, quality)
                }
                metaRead = true
                val videoOnly = isVideoOnlyUrl(nowUrl) || isVideoOnlyUrl(pageUrl)
                if (meta != null && meta.isDecisive(videoOnly, isStory)) {
                    // Brief human-like dwell after initial page load finishes.
                    val dwellMs = kotlin.random.Random.nextLong(500L, 1_501L)
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining > dwellMs) kotlinx.coroutines.delay(dwellMs)
                } else if (isStory) {
                    // Story page loaded without matching SSR reels_media JSON; hand off cleanly.
                    return null to Stop.NO_RETRY
                } else {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining > 0L) withTimeoutOrNull(remaining) { done.await() }
                }
            }
            if (stop.get() != Stop.NONE) return null to stop.get()
            val base = when {
                isStory -> null
                done.isCompleted -> done.await()
                else -> InstagramMediaParser.pickBest(candidates.values.toList(), pageTitle.get(), pageUrl, currentUserAgent.get())
            }
            val finalUrl = currentUrl()
            if (!metaRead && (done.isCompleted || pageLoaded.get())) {
                meta = withTimeoutOrNull(META_READ_TIMEOUT_MS) {
                    readPageMetadata(activeView, pageTitle.get(), shortcodeNow(finalUrl), story, quality)
                }
            }
            return InstagramMediaParser.build(meta, base, finalUrl, pageUrl, currentUserAgent.get(), quality) to Stop.NONE
        } finally {
            withContext(Dispatchers.Main + NonCancellable) {
                if (!isStory) ServiceWorkerRequests.unwatch(swWatcher)
                runCatching {
                    webView?.apply {
                        stopLoading()
                        onPause()
                        destroy()
                    }
                }
                webView = null
                mainHandler.removeCallbacks(settleRunnable)
            }
        }
    }

    /**
     * One-shot, read-only DOM metadata & embedded-JSON read executed after the page finishes
     * loading. Creates no window globals, touches no prototypes, makes no network requests, and
     * mutates nothing in the DOM.
     */
    private suspend fun readPageMetadata(
        view: WebView,
        fallbackTitle: String,
        shortcode: String,
        story: StoryTarget?,
        quality: VideoQuality,
    ): PageMeta? {
        val deferred = CompletableDeferred<String?>()
        val js = buildMetadataReadScript(shortcode, story)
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
        return InstagramMediaParser.parseInstagramMetadata(raw, fallbackTitle, quality, story)
    }
}
