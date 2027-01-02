package com.comfort.app.util

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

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
        fun withQuality(quality: com.comfort.app.data.VideoQuality): ExtractedMedia {
            if (dashManifest.isBlank()) return this
            val pick = parseDashManifest(dashManifest, quality) ?: return this
            return copy(
                primaryUrl = pick.videoUrl,
                pairedAudioUrl = pick.audioUrl ?: pairedAudioUrl,
                qualityNote = pick.note,
            )
        }
    }

    private data class Candidate(
        val url: String,
        val headers: Map<String, String>,
        val isAudio: Boolean,
        val isVideo: Boolean,
        val qualityRank: Int,
        val seenAt: Long,
        /** Which video it's a track of (the efg's xpv_asset_id: a video's picture and its sound
         * share it); null if the link doesn't say. */
        val assetId: String? = null,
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

    /**
     * Loads [pageUrl] in a standard offscreen WebView on the main thread and waits up to
     * [MAX_WAIT_MS] for its media, retrying once on a slow-network timeout (not after a login or
     * challenge page). Throws [PostUnavailable] for a post that isn't there.
     */
    private const val PACING_PREFS = "ig_extractor_pacing"
    private const val KEY_LOAD_TIMES = "load_times"
    private const val HOUR_MS = 60L * 60L * 1000L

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
     * waiting would exceed [capMs].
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

    suspend fun extractInstagram(
        context: Context,
        pageUrl: String,
        quality: com.comfort.app.data.VideoQuality = com.comfort.app.data.VideoQuality.BEST,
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
        quality: com.comfort.app.data.VideoQuality,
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

    internal data class StoryTarget(
        val username: String?,
        val itemPk: String?,
        val highlightId: String?,
    )

    private val REELS_FEED_PATH = Regex("""^/(?:(?!share/)[A-Za-z0-9_.]+/)?(reels?|tv)/(?!audio(?:/|$))([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
    private val STORY_HIGHLIGHT_PATH = Regex("""^/stories/highlights/(\d+)(?:/(\d+))?/?$""", RegexOption.IGNORE_CASE)
    private val STORY_USER_PATH = Regex("""^/stories/([A-Za-z0-9_.]+)(?:/(\d+))?/?$""", RegexOption.IGNORE_CASE)
    private val RESERVED_STORY_USERS = setOf(
        "highlights", "p", "reel", "reels", "tv", "stories", "explore", "accounts", "direct",
        "about", "legal", "developer", "developers", "challenge", "consent", "session", "api",
        "graphql", "static", "web", "share", "privacy", "terms", "help", "nametag",
    )
    private val SESSION_ID_COOKIE_RE = Regex("""(?:^|;\s*)sessionid=[^;\s]""")

    /**
     * The post's own page for [link]. "/reels/CODE" opens the scrolling Reels feed on the desktop
     * site, which loads the next reels too, so another's video could be taken for this one's;
     * "/reel/CODE" is the post alone. A profile's "/name/reel/CODE" likewise. Others as given (a
     * "/share/..." link has to be followed to find its post).
     */
    private val POST_CODE_PATH = Regex("""^/(?:(?!share/)[A-Za-z0-9_.]+/)?(?:p/([A-Za-z0-9_-]+)|(?:reels?|tv)/(?!audio(?:/|$))([A-Za-z0-9_-]+))""", RegexOption.IGNORE_CASE)

    private fun pathOf(link: String): String =
        runCatching { java.net.URI(link).path }.getOrNull()
            ?: runCatching { Uri.parse(link).path }.getOrNull().orEmpty()

    /** A post's code from its link ("/p/CODE", "/reel/CODE", ...); null for any other page. */
    internal fun postCode(link: String): String? =
        POST_CODE_PATH.find(pathOf(link))
            ?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }

    /** Story or highlight coordinates from [link], or null if [link] is not an Instagram story/highlight URL. */
    internal fun storyTarget(link: String): StoryTarget? {
        if (!com.comfort.app.data.VideoSiteRouter.isInstagramHost(link)) return null
        val path = pathOf(link)
        STORY_HIGHLIGHT_PATH.matchEntire(path)?.let { m ->
            return StoryTarget(
                username = null,
                itemPk = m.groupValues[2].ifBlank { null },
                highlightId = m.groupValues[1],
            )
        }
        STORY_USER_PATH.matchEntire(path)?.let { m ->
            val user = m.groupValues[1]
            if (user.lowercase() in RESERVED_STORY_USERS) return null
            return StoryTarget(
                username = user,
                itemPk = m.groupValues[2].ifBlank { null },
                highlightId = null,
            )
        }
        return null
    }

    internal fun hasSessionCookie(cookies: String?): Boolean =
        !cookies.isNullOrBlank() && SESSION_ID_COOKIE_RE.containsMatchIn(cookies)

    internal fun browserInstagramCookies(): String =
        runCatching { CookieManager.getInstance().getCookie("https://www.instagram.com/") }.getOrNull().orEmpty()

    private fun hasBrowserSessionCookie(): Boolean =
        hasSessionCookie(browserInstagramCookies())

    /** True when [url] can be attempted via the background browser extractor: posts/reels work
     * signed-in or signed-out, while stories and highlights require an active Instagram browser
     * session cookie so logged-out downloads skip directly to engines. */
    fun canExtractUrl(context: Context, url: String): Boolean {
        if (com.comfort.app.data.VideoSiteRouter.isInstagramPost(url)) return true
        if (!com.comfort.app.data.VideoSiteRouter.isInstagramStory(url)) return false
        return hasBrowserSessionCookie()
    }

    internal fun isVideoOnlyUrl(link: String): Boolean =
        REELS_FEED_PATH.containsMatchIn(pathOf(link))

    internal fun postPage(link: String): String {
        val m = REELS_FEED_PATH.find(pathOf(link))
        if (m != null) {
            val kind = if (m.groupValues[1].equals("tv", ignoreCase = true)) "tv" else "reel"
            return "https://www.instagram.com/$kind/${m.groupValues[2]}/"
        }
        val trimmed = link.trim()
        val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return ""
        val host = uri.host?.lowercase().orEmpty()
        if (!com.comfort.app.data.VideoSiteRouter.isInstagramHostName(host)) return ""
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return ""
        val authority = uri.rawAuthority?.takeIf { it.isNotBlank() } ?: return ""
        val path = uri.rawPath.orEmpty()
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        return "https://$authority$path$query"
    }

    // One page at a time: its service workers' requests come through the app's one client
    // (ServiceWorkerRequests) with nothing to tell which page they're for, so two at once (two
    // signed-out downloads, or the preview and a download) took each other's videos.
    private val oneAtATime = kotlinx.coroutines.sync.Mutex()

    // How long the single post-load metadata read may take.
    private const val META_READ_TIMEOUT_MS = 2_000L
    // Instagram's title for a post that isn't there ("Page not found • Instagram", and the like).
    // From the start only: a post's own title is its caption, which may say anything.
    // A missing post's page loads like any other (200) with "Post isn't available • Instagram".
    private val UNAVAILABLE_TITLE = Regex("""^(?:page not found|post isn.t available|(?:sorry, )?this page isn.t available|content (?:isn.t|not) available)""", RegexOption.IGNORE_CASE)

    private suspend fun extractInstagramOnce(
        context: Context,
        pageUrl: String,
        quality: com.comfort.app.data.VideoQuality,
        cfg: InstagramExtractorConfig.Config,
    ): Pair<ExtractedMedia?, Stop> {
        val story = storyTarget(pageUrl)
        val isStory = story != null
        val mainHandler = Handler(Looper.getMainLooper())
        val done = CompletableDeferred<ExtractedMedia?>()
        val candidates = ConcurrentHashMap<String, Candidate>()
        val pageTitle = java.util.concurrent.atomic.AtomicReference("")
        val currentUserAgent = java.util.concurrent.atomic.AtomicReference("")
        val settleScheduled = java.util.concurrent.atomic.AtomicBoolean(false)
        val stop = java.util.concurrent.atomic.AtomicReference(Stop.NONE)
        val pageLoaded = java.util.concurrent.atomic.AtomicBoolean(false)
        val pageFinished = CompletableDeferred<Unit>()
        var webView: WebView? = null
        val settleRunnable = Runnable {
            if (!done.isCompleted) {
                done.complete(pickBest(candidates.values.toList(), pageTitle.get(), pageUrl, currentUserAgent.get()))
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

        val bestVideoRankRef = java.util.concurrent.atomic.AtomicInteger(-1)
        val hasHighTierVideoRef = java.util.concurrent.atomic.AtomicBoolean(false)
        val hasAudioRef = java.util.concurrent.atomic.AtomicBoolean(false)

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
            val efg = decodeEfg(cleanUrl)
            val efgTag = efg?.tag
            val efgBitrate = efg?.bitrate ?: 0

            if (IMAGE_EXT.containsMatchIn(cleanUrl)) {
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

            val isVideoOrAudio = VIDEO_EXT.containsMatchIn(cleanUrl) || AUDIO_EXT.containsMatchIn(cleanUrl)
            if (isVideoOrAudio) {
                val isAudio = AUDIO_EXT.containsMatchIn(cleanUrl) ||
                    (efgTag != null && efgTag.contains("audio", ignoreCase = true))
                val isVideo = !isAudio
                val rank = qualityRank(efgTag, efgBitrate, cleanUrl)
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
                            val allowedHost = com.comfort.app.data.VideoSiteRouter.isInstagramHostName(host) ||
                                host == "facebook.com" || host.endsWith(".facebook.com") ||
                                cfg.mediaHostSuffixes.any { host == it || host.endsWith(".$it") }
                            if (!allowedHost) return true
                            if (isAuthOrChallenge(u.path, cfg)) {
                                stopWith(Stop.AUTH_WALL)
                                return true
                            }
                            if (isStory && request.isForMainFrame &&
                                com.comfort.app.data.VideoSiteRouter.isInstagramHostName(host) &&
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
                            if (!isAuthOrChallenge(url?.let { runCatching { Uri.parse(it).path }.getOrNull() }, cfg)) pageLoaded.set(true)
                        }

                        override fun onPageFinished(view: WebView, url: String?) {
                            val path = url?.let { runCatching { Uri.parse(it).path }.getOrNull() }
                            if (isAuthOrChallenge(path, cfg)) {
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
                    readPageMetadata(activeView, pageTitle.get(), shortcodeNow(nowUrl), story, quality, cfg)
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
                else -> pickBest(candidates.values.toList(), pageTitle.get(), pageUrl, currentUserAgent.get())
            }
            val finalUrl = currentUrl()
            if (!metaRead && (done.isCompleted || pageLoaded.get())) {
                meta = withTimeoutOrNull(META_READ_TIMEOUT_MS) {
                    readPageMetadata(activeView, pageTitle.get(), shortcodeNow(finalUrl), story, quality, cfg)
                }
            }
            return build(meta, base, finalUrl, pageUrl, currentUserAgent.get(), quality) to Stop.NONE
        } finally {
            withContext(Dispatchers.Main + kotlinx.coroutines.NonCancellable) {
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

    /** What the page's data alone settles: a carousel, the post's quality list, a story/highlight
     * item from `reels_media`, or a photo on a non-video-only URL. A reel/TV link never settles on
     * a cover photo, and a single non-story video without a quality list waits on what the player fetches. */
    private fun PageMeta.isDecisive(videoOnly: Boolean, isStory: Boolean = false): Boolean =
        slides.size > 1 || dashManifest.isNotBlank() ||
            (isStory && slides.size == 1) ||
            (!videoOnly && slides.size == 1 && !slides[0].isVideo)

    /** The result from the page's data ([meta]) and what the player fetched ([base]), with the
     * post's date and whole caption when the page had them. */
    private fun build(
        meta: PageMeta?,
        base: ExtractedMedia?,
        finalUrl: String,
        pageUrl: String,
        userAgent: String,
        quality: com.comfort.app.data.VideoQuality,
    ): ExtractedMedia? = buildMedia(meta, base, finalUrl, pageUrl, userAgent, quality)?.let { got ->
        if (meta == null) got else got.copy(
            uploadedAt = meta.takenAt ?: got.uploadedAt,
            description = meta.description.ifBlank { got.description },
            coverUrl = meta.cover.ifBlank { null } ?: got.coverUrl,
            dashManifest = meta.dashManifest.ifBlank { got.dashManifest },
        )
    }

    private fun buildMedia(
        meta: PageMeta?,
        base: ExtractedMedia?,
        finalUrl: String,
        pageUrl: String,
        userAgent: String,
        quality: com.comfort.app.data.VideoQuality,
    ): ExtractedMedia? {
        val videoOnly = isVideoOnlyUrl(finalUrl) || isVideoOnlyUrl(pageUrl)
        if (meta != null && meta.slides.size > 1) {
            val first = meta.slides.first()
            return ExtractedMedia(
                primaryUrl = first.url,
                pairedAudioUrl = null,
                isVideo = first.isVideo,
                pageTitle = meta.title.ifBlank { base?.pageTitle.orEmpty() },
                uploader = meta.uploader.ifBlank { base?.uploader.orEmpty() },
                referer = finalUrl,
                userAgent = userAgent,
                carouselSlides = meta.slides,
            )
        }
        // If the page's embedded JSON contains the full DASH MPD manifest, pick directly from
        // all available rungs according to [quality] — immune to slow-connection ABR downshifts.
        val dashPick = meta?.dashManifest?.takeIf { it.isNotBlank() }?.let { parseDashManifest(it, quality) }
        if (dashPick != null) {
            return ExtractedMedia(
                durationMs = meta.slides.singleOrNull()?.durationMs,
                primaryUrl = dashPick.videoUrl,
                pairedAudioUrl = dashPick.audioUrl ?: base?.pairedAudioUrl,
                isVideo = true,
                pageTitle = meta.title.ifBlank { base?.pageTitle.orEmpty() },
                uploader = meta.uploader.ifBlank { base?.uploader.orEmpty() },
                referer = base?.referer ?: finalUrl,
                userAgent = userAgent,
                extraHeaders = base?.extraHeaders.orEmpty(),
                qualityNote = dashPick.note,
            )
        }
        val only = meta?.slides?.singleOrNull()
        // A photo: the page data's, its largest size. What the player fetched may have been a
        // smaller copy, for the size it was shown at. A video: the version picked by the quality
        // setting, not the rung the player happened to start on (360p on a slow network, set to
        // Best). Not a "photo" over a video the player fetched (or on a /reel/ or /tv/ link): the
        // page's data says photo for a reel it has only the cover of.
        if (only != null && (!videoOnly || only.isVideo) &&
            (base == null || (!only.isVideo && !base.isVideo) || (only.isVideo && only.picked))
        ) {
            return ExtractedMedia(
                durationMs = only.durationMs,
                primaryUrl = only.url,
                pairedAudioUrl = null,
                isVideo = only.isVideo,
                pageTitle = meta.title.ifBlank { base?.pageTitle.orEmpty() },
                uploader = meta.uploader.ifBlank { base?.uploader.orEmpty() },
                referer = finalUrl,
                userAgent = userAgent,
                extraHeaders = base?.extraHeaders.orEmpty(),
                carouselSlides = meta.slides,
            )
        }
        if (base == null || (videoOnly && !base.isVideo)) return null
        return if (meta != null) {
            base.copy(
                durationMs = meta.slides.singleOrNull()?.takeIf { base.isVideo }?.durationMs,
                pageTitle = meta.title.ifBlank { base.pageTitle },
                uploader = meta.uploader.ifBlank { base.uploader },
            )
        } else {
            base
        }
    }

    private fun isAuthOrChallenge(path: String?, cfg: InstagramExtractorConfig.Config): Boolean {
        val p = path?.lowercase() ?: return false
        return cfg.authPathPrefixes.any { p.startsWith(it.lowercase()) }
    }

    private data class PageMeta(
        val title: String,
        val uploader: String,
        val takenAt: Long?,
        val description: String,
        val cover: String,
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

    private fun isAllowedMediaUrl(url: String, cfg: InstagramExtractorConfig.Config? = null): Boolean {
        val parsed = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        if (!parsed.scheme.equals("https", ignoreCase = true)) return false
        val host = parsed.host?.lowercase().orEmpty()
        if (com.comfort.app.data.VideoSiteRouter.isInstagramHostName(host)) return true
        val suffixes = cfg?.mediaHostSuffixes?.takeIf { it.isNotEmpty() }
            ?: return com.comfort.app.data.VideoSiteRouter.isInstagramCdnHostName(host)
        return suffixes.any { s ->
            val clean = s.lowercase().removePrefix(".")
            host == clean || host.endsWith(".$clean")
        }
    }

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
                            if (isAllowedMediaUrl(u)) {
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
            quality == com.comfort.app.data.VideoQuality.LOWEST || quality == com.comfort.app.data.VideoQuality.AUDIO_ONLY ->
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
     * One-shot, read-only DOM metadata & embedded-JSON read executed after the page finishes
     * loading. Creates no window globals, touches no prototypes, makes no network requests, and
     * mutates nothing in the DOM.
     */
    private suspend fun readPageMetadata(
        view: WebView,
        fallbackTitle: String,
        shortcode: String,
        story: StoryTarget?,
        quality: com.comfort.app.data.VideoQuality,
        cfg: InstagramExtractorConfig.Config,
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
        return parseInstagramMetadata(raw, fallbackTitle, quality, story)
    }

    internal fun buildMetadataReadScript(shortcode: String, story: StoryTarget?): String {
        val safeCode = shortcode.replace("\\", "").replace("'", "")
        val safeStoryUser = (story?.username ?: "").lowercase().replace("\\", "").replace("'", "")
        val safeStoryPk = (story?.itemPk ?: "").replace("\\", "").replace("'", "")
        val safeHighlightId = (story?.highlightId ?: "").replace("\\", "").replace("'", "")
        val isStoryFlag = if (story != null) "true" else "false"
        return """
            (function(){
              try {
                var targetCode = '$safeCode';
                var isStory = $isStoryFlag;
                var targetStoryUser = '$safeStoryUser';
                var targetStoryPk = '$safeStoryPk';
                var targetHighlightId = '$safeHighlightId';
                var m = function(s){ var e = document.querySelector(s); return e ? (e.getAttribute('content') || '').trim() : ''; };
                var h1El = document.querySelector('h1');
                var h1 = (h1El && h1El.innerText) ? h1El.innerText.trim() : '';
                var authorEl = document.querySelector('article header a[href^="/"], main header a[href^="/"], header a[href^="/"]');
                var author = (authorEl && authorEl.innerText) ? authorEl.innerText.trim() : '';
                var slides = [];
                var jsonCaption = '';
                var jsonAuthor = '';
                var dashManifest = '';
                var takenAt = 0;
                var cover = '';
                // A small version (the card is small, and on a slow network the largest,
                // megabytes, didn't show before the download was done): from the sizes listed,
                // else the 640 px square, only then the full picture.
                var smallRes = function(arr){
                  if (!Array.isArray(arr)) return '';
                  var pick = null;
                  for (var i = 0; i < arr.length; i++) {
                    var w = arr[i].config_width || 0;
                    if (!arr[i].src || w < 320) continue;
                    if (!pick || w < pick.config_width) pick = arr[i];
                  }
                  return pick ? pick.src : '';
                };
                var smallOf = function(n){
                  if (!n) return '';
                  return (n.image_versions2 && smallCand(n.image_versions2.candidates)) ||
                    smallRes(n.thumbnail_resources) || smallRes(n.display_resources) || n.thumbnail_src || '';
                };
                // The page's own pictures list each in a few sizes (srcset), each its own signed
                // link (a size can't be asked for in the link): the cover's smallest there, of 320
                // px or more. The post's data can have only the full one (2.3 MB, recorded).
                var smallShown = function(url){
                  if (!url) return '';
                  var name = (url.split('?')[0].split('/').pop() || '');
                  if (!name) return '';
                  var pick = '', pickW = 0;
                  var imgs = document.querySelectorAll('img[srcset]');
                  for (var i = 0; i < imgs.length; i++) {
                    var parts = (imgs[i].getAttribute('srcset') || '').split(',');
                    for (var j = 0; j < parts.length; j++) {
                      var bits = parts[j].trim().split(/\s+/);
                      var u = bits[0] || '';
                      var w = parseInt((bits[1] || '').replace('w', ''), 10) || 0;
                      if (u.indexOf(name) < 0 || w < 320) continue;
                      if (!pick || w < pickW) { pick = u; pickW = w; }
                    }
                  }
                  return pick.replace(/&amp;/g, '&');
                };
                var coverOf = function(n){
                  if (cover || !n) return;
                  cover = smallOf(n) || n.display_url || '';
                };
                var when = function(n){ var t = n && (n.taken_at || n.taken_at_timestamp); if (typeof t === 'number' && t > 0) takenAt = t; };
                // A version's width: as listed, else from its link ("..._s640x640_..." or
                // "p750x750" in its stp; a logged-out page lists the versions without widths, and
                // the full picture was taken as the cover, 2.3 MB).
                var candWidth = function(c){
                  if (c.width) return c.width;
                  var m2 = /[?&]stp=[^&]*?[_.-]?[spc](\d{2,4})x(\d{2,4})/.exec(c.url || '');
                  return m2 ? Math.max(parseInt(m2[1], 10), parseInt(m2[2], 10)) : 0;
                };
                var smallCand = function(arr){
                  if (!Array.isArray(arr) || !arr.length) return '';
                  var pick = null, pickW = 0;
                  for (var i = 0; i < arr.length; i++) {
                    var w = candWidth(arr[i]);
                    if (!arr[i].url || w < 320) continue;
                    if (!pick || w < pickW) { pick = arr[i]; pickW = w; }
                  }
                  return pick ? pick.url : bestCand(arr);
                };
                // A version's size: as listed, else from its link's stp ("p1080x1080"); a link
                // with an stp naming no size is the original, larger than any sized one. Signed
                // out the sizes aren't listed, and the first was taken: the original only because
                // it's listed first.
                var candArea = function(c){
                  if (c.width && c.height) return c.width * c.height;
                  var w = candWidth(c);
                  if (w) return w * w;
                  return /[?&]stp=/.test(c.url || '') ? 1e9 : 0;
                };
                var bestCand = function(arr){
                  if (!Array.isArray(arr) || !arr.length) return '';
                  var best = arr[0];
                  var bestArea = candArea(best);
                  for (var i = 1; i < arr.length; i++) {
                    var area = candArea(arr[i]);
                    if (area > bestArea) { best = arr[i]; bestArea = area; }
                  }
                  return best && best.url ? best.url : '';
                };
                // Each slide with a small picture of it (a video's: its cover), for the preview's
                // picker: it showed the full files, downloaded again when Download was tapped.
                var extractItem = function(item){
                  var got = extractItemFull(item);
                  if (got) { var th = smallOf(item); if (th) got.thumb = th; }
                  return got;
                };
                var extractItemFull = function(item){
                  if (!item || typeof item !== 'object') return null;
                  if (Array.isArray(item.video_versions) && item.video_versions.length) {
                    var vu = bestCand(item.video_versions);
                    var vs = [];
                    for (var vi = 0; vi < item.video_versions.length; vi++) {
                      var v = item.video_versions[vi];
                      if (v && v.url) vs.push({ url: v.url, w: v.width || 0, h: v.height || 0 });
                    }
                    if (vu) return { url: vu, isVideo: true, versions: vs, dur: item.video_duration || 0 };
                  }
                  if (item.video_url) return { url: item.video_url, isVideo: true, dur: item.video_duration || 0 };
                  if (item.image_versions2 && Array.isArray(item.image_versions2.candidates)) {
                    var iu = bestCand(item.image_versions2.candidates);
                    if (iu) return { url: iu, isVideo: false };
                  }
                  if (item.display_url) return { url: item.display_url, isVideo: false };
                  return null;
                };
                var captionOf = function(n){
                  if (!n) return '';
                  if (n.caption && n.caption.text) return n.caption.text;
                  var e = n.edge_media_to_caption && n.edge_media_to_caption.edges;
                  if (Array.isArray(e) && e.length && e[0] && e[0].node && e[0].node.text) return e[0].node.text;
                  return '';
                };
                var isVideoStub = function(n){
                  return !!(n && (n.is_video || n.media_type === 2 || n.product_type === 'clips' || /video/i.test(n.__typename || '')));
                };
                var isCarouselStub = function(n){
                  return !!(n && (n.media_type === 8 || /sidecar/i.test(n.__typename || '')));
                };
                var itemMatchesPk = function(it, want){
                  if (!it || typeof it !== 'object' || !want) return false;
                  if (it.id !== undefined && it.id !== null && String(it.id).split('_')[0] === want) return true;
                  if (it.pk !== undefined && it.pk !== null && String(it.pk) === want) return true;
                  return false;
                };
                var reelUserOf = function(r){
                  return ((r && r.user && r.user.username) || (r && r.owner && r.owner.username) || '').toLowerCase();
                };
                var extractStoryReels = function(reelList){
                  if (!Array.isArray(reelList) || !reelList.length) return;
                  var pickedReel = null;
                  for (var ri = 0; ri < reelList.length; ri++) {
                    var r = reelList[ri];
                    if (!r || !Array.isArray(r.items) || !r.items.length) continue;
                    if (targetHighlightId) {
                      var rid = String(r.id || '');
                      if (rid === 'highlight:' + targetHighlightId || rid === targetHighlightId) { pickedReel = r; break; }
                    } else if (targetStoryPk) {
                      for (var ii = 0; ii < r.items.length; ii++) {
                        if (itemMatchesPk(r.items[ii], targetStoryPk)) { pickedReel = r; break; }
                      }
                      if (pickedReel) break;
                    } else if (targetStoryUser) {
                      if (reelUserOf(r) === targetStoryUser) { pickedReel = r; break; }
                    }
                  }
                  if (!pickedReel && targetHighlightId && reelList.length === 1 && Array.isArray(reelList[0].items) && reelList[0].items.length) {
                    if (String(reelList[0].id || '').indexOf(targetHighlightId) !== -1) pickedReel = reelList[0];
                  }
                  if (!pickedReel) return;
                  var items = pickedReel.items;
                  if (targetStoryPk) {
                    var matched = [];
                    for (var mi = 0; mi < items.length; mi++) {
                      if (itemMatchesPk(items[mi], targetStoryPk)) matched.push(items[mi]);
                    }
                    items = matched;
                  }
                  if (!items.length) return;
                  var extracted = [];
                  for (var si2 = 0; si2 < items.length; si2++) {
                    var st = extractItem(items[si2]);
                    if (st) extracted.push(st);
                  }
                  if (!extracted.length) return;
                  slides = extracted;
                  if (!cover) cover = smallOf(items[0]) || '';
                  coverOf(items[0]);
                  when(items[0]);
                  if (items.length === 1) {
                    var sdm = items[0].video_dash_manifest || (items[0].dash_info && items[0].dash_info.video_dash_manifest) || '';
                    if (typeof sdm === 'string' && sdm.indexOf('<MPD') !== -1) dashManifest = sdm;
                    var scap = captionOf(items[0]);
                    if (scap) jsonCaption = scap;
                  }
                  if (targetHighlightId && pickedReel.title) jsonCaption = String(pickedReel.title);
                  var rUser = (pickedReel.user && pickedReel.user.username) || (pickedReel.owner && pickedReel.owner.username) || (items[0].user && items[0].user.username) || '';
                  if (rUser) jsonAuthor = rUser;
                };
                var hasDecisive = function(){
                  if (isStory) return slides.length > 0;
                  return slides.length > 1 || !!dashManifest || (slides.length === 1 && slides[0].isVideo);
                };
                var visit = function(node, depth){
                  if (!node || typeof node !== 'object' || depth > 26 || hasDecisive()) return;
                  if (Array.isArray(node)) {
                    for (var i = 0; i < node.length; i++) { visit(node[i], depth + 1); if (hasDecisive()) return; }
                    return;
                  }
                  if (isStory) {
                    var reelList = null;
                    if (Array.isArray(node.reels_media)) {
                      reelList = node.reels_media;
                    } else if (node.xdt_api__v1__feed__reels_media && Array.isArray(node.xdt_api__v1__feed__reels_media.reels_media)) {
                      reelList = node.xdt_api__v1__feed__reels_media.reels_media;
                    } else if (Array.isArray(node.edges) && node.edges.length) {
                      var edgeReels = [];
                      for (var ei = 0; ei < node.edges.length; ei++) {
                        var en = node.edges[ei] && node.edges[ei].node;
                        if (en && Array.isArray(en.items)) edgeReels.push(en);
                      }
                      if (edgeReels.length) reelList = edgeReels;
                    } else if (node.reels && typeof node.reels === 'object' && !Array.isArray(node.reels)) {
                      var rk = Object.keys(node.reels);
                      var rVals = [];
                      for (var rki = 0; rki < rk.length; rki++) {
                        var rv = node.reels[rk[rki]];
                        if (rv && Array.isArray(rv.items)) rVals.push(rv);
                      }
                      if (rVals.length) reelList = rVals;
                    }
                    if (reelList) {
                      extractStoryReels(reelList);
                      if (hasDecisive()) return;
                    }
                    var skeys = Object.keys(node);
                    for (var sidx = 0; sidx < skeys.length; sidx++) {
                      var sv = node[skeys[sidx]];
                      if (sv && typeof sv === 'object') { visit(sv, depth + 1); if (hasDecisive()) return; }
                    }
                    return;
                  }
                  var code = node.code || node.shortcode || '';
                  var matchesCode = !targetCode || code === targetCode;
                  if (matchesCode && Array.isArray(node.carousel_media) && node.carousel_media.length > 0) {
                    if (!cover) cover = smallOf(node.carousel_media[0]) || smallOf(node);
                    coverOf(node.carousel_media[0]);
                    slides = [];
                    for (var j = 0; j < node.carousel_media.length; j++) {
                      var s = extractItem(node.carousel_media[j]);
                      if (s) slides.push(s);
                    }
                    var cap1 = captionOf(node);
                    if (cap1) jsonCaption = cap1;
                    if (node.user && node.user.username) jsonAuthor = node.user.username;
                    when(node);
                    return;
                  }
                  if (matchesCode && node.edge_sidecar_to_children && Array.isArray(node.edge_sidecar_to_children.edges)) {
                    var firstEdge = node.edge_sidecar_to_children.edges[0];
                    if (!cover) cover = smallOf(firstEdge && firstEdge.node) || smallOf(node);
                    coverOf(node);
                    slides = [];
                    var edges = node.edge_sidecar_to_children.edges;
                    for (var k = 0; k < edges.length; k++) {
                      var s2 = extractItem(edges[k] && edges[k].node);
                      if (s2) slides.push(s2);
                    }
                    var cap2 = captionOf(node);
                    if (cap2) jsonCaption = cap2;
                    if (node.owner && node.owner.username) jsonAuthor = node.owner.username;
                    when(node);
                    return;
                  }
                  if (targetCode && code === targetCode && (node.image_versions2 || node.video_versions || node.display_url || node.video_url || node.video_dash_manifest || (node.dash_info && node.dash_info.video_dash_manifest))) {
                    coverOf(node);
                    var single = extractItem(node);
                    if (single && single.isVideo) {
                      slides = [single];
                    } else if (single && !isVideoStub(node) && !isCarouselStub(node) && slides.length === 0) {
                      slides = [single];
                    }
                    var dm = node.video_dash_manifest || (node.dash_info && node.dash_info.video_dash_manifest) || '';
                    if (typeof dm === 'string' && dm.indexOf('<MPD') !== -1) dashManifest = dm;
                    var cap3 = captionOf(node);
                    if (cap3 && cap3.length > jsonCaption.length) jsonCaption = cap3;
                    if (node.user && node.user.username) jsonAuthor = node.user.username;
                    if (!jsonAuthor && node.owner && node.owner.username) jsonAuthor = node.owner.username;
                    when(node);
                    return;
                  }
                  var keys = Object.keys(node);
                  for (var idx = 0; idx < keys.length; idx++) {
                    var v = node[keys[idx]];
                    if (v && typeof v === 'object') { visit(v, depth + 1); if (hasDecisive()) return; }
                  }
                };
                var scripts = document.querySelectorAll('script[type="application/json"]');
                for (var si = 0; si < scripts.length && !hasDecisive(); si++) {
                  var txt = scripts[si].textContent || '';
                  if (isStory) {
                    if (txt.indexOf('reels_media') === -1 && txt.indexOf('PolarisStories') === -1) continue;
                  } else {
                    if (txt.indexOf('carousel_media') === -1 && txt.indexOf('edge_sidecar_to_children') === -1 && (!targetCode || txt.indexOf(targetCode) === -1)) continue;
                  }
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
                  takenAt: takenAt,
                  cover: smallShown(cover) || cover || m('meta[property="og:image"]'),
                  slides: slides
                });
              } catch (e) { return '{}'; }
            })()
        """.trimIndent()
    }

    private val ON_INSTAGRAM_RE = Regex("""^(.+?)\s+on\s+Instagram(?::\s*["“]?(.+?)["”]?)?$""", RegexOption.IGNORE_CASE)
    private val DESC_AUTHOR_RE = Regex("""-\s*([A-Za-z0-9._]+)\s+on\s+[A-Z][a-z]+\s+\d+,\s+\d{4}:\s*["“]?(.+?)["”]?$""")
    private val GENERIC_TITLE_RE = Regex("""^(?:\(\d+\)\s*)?Instagram(?:\s*[-•|]\s*.*)?$""", RegexOption.IGNORE_CASE)
    private val WHITESPACE_RE = Regex("""\s+""")
    private val BLANK_LINES_RE = Regex("""\n{3,}""")

    private fun parseInstagramMetadata(
        rawJsResult: String,
        fallbackTitle: String,
        quality: com.comfort.app.data.VideoQuality,
        story: StoryTarget? = null,
    ): PageMeta? {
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
                    val isVideo = item.optBoolean("isVideo", false)
                    // A video: the version the quality setting asks for, of those the post has
                    // (they're whole files with their sound), not always the largest.
                    val version = if (isVideo) pickVersion(item.optJSONArray("versions"), quality) else null
                    val u = version ?: item.optString("url").trim()
                    if (isAllowedMediaUrl(u)) {
                        add(
                            Slide(
                                url = u, isVideo = isVideo, thumb = item.optString("thumb").trim().takeIf { isAllowedMediaUrl(it) }, picked = version != null,
                                durationMs = item.optDouble("dur", 0.0).takeIf { isVideo && it > 0.0 }?.let { (it * 1000).toLong() },
                            ),
                        )
                    }
                }
            }
        }

        var uploader: String
        var caption: String
        val rawTitle: String
        if (story != null) {
            // Story/highlight pages show a "View as <you>" interstitial and generic "Stories • Instagram"
            // title, so ignore DOM h1/ogTitle/author scraping and trust only the reels_media JSON + URL.
            uploader = jsonAuthor.ifBlank { story.username.orEmpty() }
            caption = jsonCaption
            rawTitle = caption.ifBlank {
                when {
                    story.highlightId != null -> "Highlight ${story.highlightId}"
                    story.itemPk != null -> "Story ${story.itemPk}"
                    else -> "Stories"
                }
            }
        } else {
            uploader = jsonAuthor.ifBlank {
                domAuthor.takeIf { it.isNotBlank() && !it.equals("Instagram", ignoreCase = true) }.orEmpty()
            }
            caption = jsonCaption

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
            rawTitle = caption.ifBlank {
                listOf(ogTitle, docTitle, fallbackTitle)
                    .firstOrNull { it.isNotBlank() && !GENERIC_TITLE_RE.matches(it) }
                    .orEmpty()
            }
        }

        val cleanTitle = rawTitle
            .replace(WHITESPACE_RE, " ")
            .trim(' ', '"', '“', '”', '\'')
            .let { if (it.length > 120) it.take(119).trimEnd() + "…" else it }

        val cleanUploader = uploader
            .replace(WHITESPACE_RE, " ")
            .trim()
            .take(60)

        val takenAt = obj.optLong("takenAt", 0L).takeIf { it > 0 }
        // Whole, its line breaks kept (trailing spaces and blank runs aside).
        val description = caption.lines().joinToString("\n") { it.trimEnd() }.replace(BLANK_LINES_RE, "\n\n").trim()
        return PageMeta(
            title = cleanTitle, uploader = cleanUploader, takenAt = takenAt, description = description,
            cover = obj.optString("cover").trim().takeIf { isAllowedMediaUrl(it) }.orEmpty(),
            slides = slides, dashManifest = dashManifest,
        )
    }

    /** One of a video's versions in the page's data: a whole file with its sound. */
    internal data class Version(val url: String, val width: Int, val height: Int) {
        val shortSide: Int get() = if (width > 0 && height > 0) minOf(width, height) else maxOf(width, height)
    }

    private fun pickVersion(versions: org.json.JSONArray?, quality: com.comfort.app.data.VideoQuality): String? {
        if (versions == null) return null
        val all = (0 until versions.length()).mapNotNull { i ->
            val o = versions.optJSONObject(i) ?: return@mapNotNull null
            val url = o.optString("url").trim().takeIf { it.startsWith("http") } ?: return@mapNotNull null
            Version(url, o.optInt("w", 0), o.optInt("h", 0))
        }
        return pickVersion(all, quality)?.url
    }

    /** The version [quality] asks for: by the short side, as yt-dlp's res:N (the largest under
     * the cap, else the smallest there is), the largest for Best, the smallest for Lowest/Audio-only. */
    internal fun pickVersion(all: List<Version>, quality: com.comfort.app.data.VideoQuality): Version? {
        if (all.isEmpty()) return null
        val smallest = { all.minByOrNull { if (it.shortSide > 0) it.shortSide else Int.MAX_VALUE } }
        val cap = quality.resolutionCap()
        return when {
            quality == com.comfort.app.data.VideoQuality.LOWEST ||
                quality == com.comfort.app.data.VideoQuality.AUDIO_ONLY -> smallest()
            cap != null -> all.filter { it.shortSide in 1..cap }.maxByOrNull { it.shortSide } ?: smallest()
            else -> all.maxByOrNull { it.shortSide }
        }
    }

    private data class Efg(val tag: String?, val bitrate: Int, val assetId: String?)
    private val ASSET_ID_RE = Regex(""""xpv_asset_id"\s*:\s*"?(\d+)""")

    /** `vencode_tag`, bitrate and `xpv_asset_id` from Instagram's base64-encoded JSON `efg` query
     * param. The id read as text: it can be longer than a double holds exactly. */
    private fun decodeEfg(url: String): Efg? {
        val efg = runCatching { Uri.parse(url).getQueryParameter("efg") }.getOrNull() ?: return null
        val jsonText = runCatching {
            val padded = efg.replace('-', '+').replace('_', '/')
            String(Base64.decode(padded, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrNull() ?: return null
        return runCatching {
            val obj = JSONObject(jsonText)
            Efg(obj.optString("vencode_tag").ifBlank { null }, obj.optInt("bitrate", 0), ASSET_ID_RE.find(jsonText)?.groupValues?.get(1))
        }.getOrNull()
    }

    internal fun isHighTierVideo(efgBitrate: Int, rank: Int): Boolean =
        if (efgBitrate > 0) efgBitrate >= 1_000_000 else rank >= 80_000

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
        // Only the video the page started on, the post's own: the page can load others' as well
        // (a feed's next reels, a carousel's other videos), and the best of them all was taken,
        // another reel's at times, with this one's sound. Tracks of one video share an asset id;
        // the first video seen is the post's. Links that don't say are kept as before.
        val firstAsset = items.filter { it.isVideo && it.assetId != null }.minByOrNull { it.seenAt }?.assetId
        val own = if (firstAsset == null) items else items.filter { it.assetId == null || it.assetId == firstAsset }
        val videos = own.filter { it.isVideo }.sortedWith(
            compareByDescending<Candidate> { it.qualityRank }.thenBy { it.seenAt },
        )
        // A post ("/p/") whose page loaded more than one video is a carousel (a reel's page loads
        // others' too, but a post's doesn't): one of its videos, whichever the player loaded best,
        // isn't the post. The engines download it whole instead.
        val isPost = runCatching { Uri.parse(pageUrl).pathSegments }.getOrNull().orEmpty().any { it.equals("p", ignoreCase = true) }
        if (isPost && items.filter { it.isVideo }.mapNotNull { it.assetId }.distinct().size > 1) return null
        if (videos.isNotEmpty()) {
            val bestVideo = videos.first()
            val audio = own.filter { it.isAudio }.let { a -> a.filter { it.assetId == firstAsset && firstAsset != null }.ifEmpty { a } }.minByOrNull { it.seenAt }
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
