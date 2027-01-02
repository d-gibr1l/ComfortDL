package com.comfort.app.util

import android.content.Context
import android.content.res.Resources
import android.util.Log
import com.comfort.app.R
import com.comfort.app.data.DownloadEngine
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.data.ShareLinks
import com.comfort.app.data.VideoQuality
import com.comfort.app.data.VideoSiteRouter
import com.comfort.app.worker.EngineEvent
import com.comfort.app.worker.EngineEventParser
import com.comfort.app.worker.EnginePlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Listing & preview orchestration across [BackgroundBrowserExtractor], Instaloader, gallery-dl,
 * yt-dlp, and Spotify, with short-lived in-memory caches so previewing a link and immediately
 * starting a download avoid duplicate network/Python round trips.
 *
 * Data models & extensions live in `ListingModels.kt`; disk cache/cookie management lives in
 * [PreviewCacheStore]; pure JSON/error/media parsing lives in [ListingParsers].
 */
object GalleryDlListing {
    // Exposed so callers can tell a genuinely small gallery apart from one that got truncated —
    // a result exactly at this size might just be the cap kicking in, not the real total.
    const val MAX_ITEMS = 200

    // Matches gallery_dl_wrapper.py's list_items() — everything after this marker is a warning
    // gallery-dl logged while still successfully listing everything it *could* find.
    private const val WARNINGS_MARKER = "\n---GALLERY_DL_WARNINGS---\n"

    private const val LISTING_CACHE_MS = 20 * 60 * 1000L
    private const val YTDLP_INFO_CACHE_MS = 2 * 60 * 1000L
    private const val BROWSER_CACHE_MS = 20 * 60 * 1000L
    private const val SHEET_LISTING_CAP_MS = 20_000L
    private const val BROWSER_LISTING_CAP_MS = 16_000L
    private const val CHANNEL_ROUTING_PAGE = 50

    private data class CachedListing(val result: ListingResult, val atMs: Long)
    private data class CachedYtDlpInfo(val info: JSONObject, val atMs: Long)
    private data class CachedBrowser(val media: BackgroundBrowserExtractor.ExtractedMedia, val quality: VideoQuality, val atMs: Long)

    // The last successful listing per URL, for a short while. Only non-empty results are kept; failures always retry.
    private val listingCache = ConcurrentHashMap<String, CachedListing>()

    // The picker first enumerates items and then asks for the preview card. Both need the same
    // yt-dlp/Spotify extraction; keeping its parsed JSON briefly avoids a second network round trip.
    private val ytDlpInfoCache = ConcurrentHashMap<String, CachedYtDlpInfo>()
    private val spotifyInfoCache = ConcurrentHashMap<String, CachedYtDlpInfo>()

    // An Instagram post/story as the app's own browser saw it, reused by the download that follows.
    private val browserCache = ConcurrentHashMap<String, CachedBrowser>()

    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Disk cache paths, filtered cookie copies, and sweeps — delegated to PreviewCacheStore.
    internal fun effectiveCookiesPath(context: Context): Pair<String, File?> = PreviewCacheStore.effectiveCookiesPath(context)
    suspend fun sweepStaleCookieCopies(context: Context) = PreviewCacheStore.sweepStaleCookieCopies(context)
    suspend fun sweepStaleCache(context: Context) = PreviewCacheStore.sweepStaleCache(context)
    fun ytDlpInfoCacheFile(context: Context, url: String): File = PreviewCacheStore.ytDlpInfoCacheFile(context, url)
    fun instaloaderInfoCacheFile(context: Context, url: String): File = PreviewCacheStore.instaloaderInfoCacheFile(context, url)

    // Error message sanitization — delegated to ListingParsers.
    fun sanitizeErrorMessage(raw: String, resources: Resources? = null): String? =
        ListingParsers.sanitizeErrorMessage(raw, resources)

    /** [listItems] for a sheet the user is waiting on: gives up after [SHEET_LISTING_CAP_MS] with an
     * error the picker shows next to "Try downloading anyway". Cancelling kills the Python job. */
    suspend fun listItemsForSheet(context: Context, url: String): ListingResult =
        withTimeoutOrNull(SHEET_LISTING_CAP_MS) { listItems(context, url) }
            ?: ListingResult(
                emptyList(),
                errorMessage = context.getString(R.string.site_taking_too_long, VideoSiteRouter.siteName(url, context.getString(R.string.this_link))),
                timedOut = true,
            )

    private fun ytDlpOn(context: Context) = GalleryDlPreferences.isEngineEnabled(context, DownloadEngine.YT_DLP)

    suspend fun listItems(context: Context, url: String): ListingResult = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        listingCache[url]?.let { cached ->
            if (now - cached.atMs < LISTING_CACHE_MS) return@withContext cached.result
            listingCache.remove(url, cached)
        }
        listItemsUncached(context, url).also { result ->
            if (result.items.isNotEmpty()) {
                val ts = System.currentTimeMillis()
                if (listingCache.size >= 32) {
                    listingCache.entries.removeIf { ts - it.value.atMs >= LISTING_CACHE_MS }
                    if (listingCache.size >= 32) {
                        listingCache.entries.minByOrNull { it.value.atMs }?.key?.let { listingCache.remove(it) }
                    }
                }
                listingCache[url] = CachedListing(result, ts)
            }
        }
    }

    /** The post the preview's browser found for [url] in the last minutes, re-selecting [quality]
     * from its cached DASH manifest when available so changing quality in Configure never loads
     * the Instagram page a second time. */
    fun recentBrowserExtraction(url: String, quality: VideoQuality): BackgroundBrowserExtractor.ExtractedMedia? {
        val hit = browserCache[url]?.takeIf { System.currentTimeMillis() - it.atMs < BROWSER_CACHE_MS } ?: return null
        if (hit.quality == quality) return hit.media
        if (hit.media.dashManifest.isNotBlank() || (!hit.media.isVideo && hit.media.carouselSlides.none { it.isVideo })) {
            return hit.media.withQuality(quality)
        }
        return null
    }

    private suspend fun browserExtraction(context: Context, url: String): BackgroundBrowserExtractor.ExtractedMedia? {
        if (!BackgroundBrowserExtractor.canExtractUrl(context, url) || !GalleryDlPreferences.isBrowserRouteInstagram(context)) return null
        val quality = GalleryDlPreferences.getVideoQuality(context)
        recentBrowserExtraction(url, quality)?.let { return it }
        val got = runCatching {
            BackgroundBrowserExtractor.extractInstagram(context, url, quality, capMs = BROWSER_LISTING_CAP_MS)
        }.onFailure {
            if (it is CancellationException || it is BackgroundBrowserExtractor.PostUnavailable) throw it
        }.getOrNull() ?: return null
        val ts = System.currentTimeMillis()
        if (browserCache.size >= 32) {
            browserCache.entries.removeIf { ts - it.value.atMs >= BROWSER_CACHE_MS }
            if (browserCache.size >= 32) {
                browserCache.entries.minByOrNull { it.value.atMs }?.key?.let { browserCache.remove(it) }
            }
        }
        browserCache[url] = CachedBrowser(got, quality, ts)
        return got
    }

    private suspend fun listItemsUncached(context: Context, url: String): ListingResult {
        try {
            browserExtraction(context, url)?.let { return ListingParsers.browserListing(it) }
        } catch (e: BackgroundBrowserExtractor.PostUnavailable) {
            return ListingResult(emptyList(), errorMessage = e.message)
        }
        if (VideoSiteRouter.resolveEngine(context, url) == DownloadEngine.INSTALOADER) {
            val result = listViaInstaloader(context, url)
            // A blocked site: yt-dlp and gallery-dl don't run for it (VideoSiteRouter.isInstaloaderOnly).
            if (result.items.isNotEmpty() || VideoSiteRouter.isInstaloaderOnly(context, url)) return result
            // Same fallback the real download makes (DownloadWorker): Instaloader coming back
            // empty hands the link to the classic engines. Its own error is kept only if they
            // fail too — it's usually the clearer explanation for an Instagram post.
            val classic = listClassic(context, url)
            return if (classic.items.isEmpty() && result.errorMessage != null) result else classic
        }
        return listClassic(context, url)
    }

    private suspend fun listClassic(context: Context, url: String): ListingResult =
        when (VideoSiteRouter.classify(url)) {
            DownloadEngine.YT_DLP -> if (ytDlpOn(context)) listViaYtDlp(context, url) else ListingResult(emptyList(), context.getString(EnginePlan.OFF_YT_DLP))
            DownloadEngine.SPOTIFY -> if (ytDlpOn(context)) listViaSpotify(context, url) else ListingResult(emptyList(), context.getString(EnginePlan.OFF_SPOTIFY))
            DownloadEngine.GALLERY_DL -> if (!GalleryDlPreferences.isEngineEnabled(context, DownloadEngine.GALLERY_DL)) {
                ListingResult(emptyList(), errorMessage = context.getString(R.string.gallery_dl_off_no_preview), timedOut = true)
            } else {
                coroutineScope {
                    // Start yt-dlp metadata extraction alongside gallery-dl's listing so mixed
                    // carousels don't pay two sequential Python/network round trips.
                    val videoInfo = if (!VideoSiteRouter.isGalleryDlOnly(url) && ytDlpOn(context)) {
                        async { runYtDlpListInfo(context, url) }
                    } else null
                    val result = listViaGalleryDl(context, url)
                    if (result.items.isNotEmpty()) {
                        if (videoInfo != null && result.items.any { it.filename?.let(VideoSiteRouter::isVideoFilename) == true }) {
                            result.copy(items = ListingParsers.enrichVideoThumbnails(result.items, videoInfo.await()))
                        } else {
                            videoInfo?.cancel()
                            result
                        }
                    } else {
                        // Reuse the in-flight yt-dlp extraction instead of killing and restarting it.
                        val fallback = if (videoInfo != null) {
                            ListingParsers.parseYtDlpListing(context, videoInfo.await())
                        } else {
                            listViaYtDlp(context, url)
                        }
                        if (fallback.items.isNotEmpty()) fallback
                        else if (result.errorMessage != null) result else fallback
                    }
                }
            }
            // Never produced by classify() — only by resolveEngine(), handled in listItems().
            DownloadEngine.INSTALOADER -> ListingResult(emptyList())
        }

    /** instaloader_wrapper.py's `list` prints one line of JSON in gallery-dl's own --dump-json
     * shape (see that file's doc comment), so the existing gallery-dl parser reads it unchanged. */
    private suspend fun listViaInstaloader(context: Context, url: String): ListingResult {
        val (cookiesArg, tempCookieFile) = effectiveCookiesPath(context)
        try {
            val lines = mutableListOf<String>()
            val lastLine = runCatching {
                PythonRuntime.run(
                    context, "instaloader_wrapper.py",
                    listOf(
                        "list", url, cookiesArg,
                        GalleryDlPreferences.getEffectiveProxyUrl(context),
                        GalleryDlPreferences.getEffectiveSocketTimeoutSeconds(context),
                        instaloaderInfoCacheFile(context, url).absolutePath,
                        GalleryDlPreferences.instagramUserAgent(context),
                        if (GalleryDlPreferences.isImpersonateEnabled(context)) "1" else "0",
                    ),
                ) { line -> lines.add(line) }
                lines.lastOrNull { it.isNotBlank() }
            }.onFailure { if (it is CancellationException) throw it }.getOrNull() ?: return ListingResult(emptyList())
            return ListingParsers.parseGalleryDlItems(lastLine, url, context.resources)
        } finally {
            tempCookieFile?.delete()
        }
    }

    private suspend fun listViaGalleryDl(context: Context, url: String, followRedirect: Boolean = true): ListingResult {
        val extraArgs = GalleryDlPreferences.getOwnExtraArgs(context, DownloadEngine.GALLERY_DL, url)
        val sharedExtraArgs = ""

        val (cookiesArg, tempCookieFile) = effectiveCookiesPath(context)
        try {
            val lines = mutableListOf<String>()
            val rawText = runCatching {
                PythonRuntime.run(
                    context, "gallery_dl_wrapper.py",
                    listOf(
                        "list_items", url, cookiesArg, extraArgs, sharedExtraArgs,
                        if (GalleryDlPreferences.isImpersonateEnabled(context)) "1" else "0",
                    ),
                ) { line -> lines.add(line) }
                lines.joinToString("\n")
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: return ListingResult(emptyList())

            if (rawText.startsWith("ERR:")) {
                val message = rawText.removePrefix("ERR:").trim()
                Log.w("GalleryDlListing", "gallery-dl ERR: fallback while listing $url:\n$message")
                return ListingResult(emptyList(), errorMessage = sanitizeErrorMessage(message, context.resources))
            }

            val markerIndex = rawText.indexOf(WARNINGS_MARKER)
            val jsonText: String
            if (markerIndex >= 0) {
                jsonText = rawText.substring(0, markerIndex)
                val warnings = rawText.substring(markerIndex + WARNINGS_MARKER.length).trim()
                if (warnings.isNotBlank()) {
                    Log.w("GalleryDlListing", "gallery-dl reported warnings while listing $url:\n$warnings")
                }
            } else {
                jsonText = rawText
            }

            val parsed = ListingParsers.parseGalleryDlItems(jsonText, url, context.resources)
            // A share link (Reddit's /s/<code>, ...) lists nothing itself: gallery-dl answers with
            // a redirect to the real post (a Message.Queue entry) and only follows it when actually
            // downloading. Follow once here so the listing is the real post's.
            if (followRedirect && parsed.items.isEmpty() && parsed.errorMessage == null) {
                ListingParsers.redirectTarget(jsonText)?.let { target ->
                    ShareLinks.remember(context, url, target)
                    return listViaGalleryDl(context, target, followRedirect = false)
                }
            }
            return parsed
        } finally {
            tempCookieFile?.delete()
        }
    }

    private suspend fun listViaYtDlp(context: Context, url: String): ListingResult {
        val info = runYtDlpListInfo(context, url, limit = if (VideoSiteRouter.isYouTubeChannel(url)) CHANNEL_ROUTING_PAGE else null)
        return ListingParsers.parseYtDlpListing(context, info)
    }

    private suspend fun listViaSpotify(context: Context, url: String): ListingResult {
        val info = runSpotifyListInfo(context, url)
            ?: return ListingResult(emptyList(), errorMessage = context.getString(R.string.listing_couldnt_check_spotify))
        val entries = info.optJSONArray("entries")
        if (entries != null) {
            val items = mutableListOf<GalleryItem>()
            for (i in 0 until entries.length()) {
                if (items.size >= MAX_ITEMS) break
                val entry = entries.optJSONObject(i) ?: continue
                items.add(ListingParsers.spotifyEntryToGalleryItem(entry, items.size + 1, listIndex = items.size))
            }
            return ListingResult(items)
        }
        val error = info.optString("error", "").takeIf { it.isNotBlank() }
        if (error != null) return ListingResult(emptyList(), errorMessage = sanitizeErrorMessage(error, context.resources))
        prefetchSpotifyMatch(context, url)
        return ListingResult(listOf(ListingParsers.spotifyEntryToGalleryItem(info, 1, listIndex = 0)))
    }

    /** A single Spotify track's preview is up: look up its YouTube match now, in the background,
     * while the sheet is open — spotify_wrapper.py caches it, and the download skips that ~3.5 s
     * search. Never awaited. */
    private fun prefetchSpotifyMatch(context: Context, url: String) {
        val appContext = context.applicationContext
        prefetchScope.launch {
            runCatching {
                PythonRuntime.run(
                    appContext, "spotify_wrapper.py",
                    listOf("prefetch", url, QuickJsRuntime.getExecutablePath(appContext).orEmpty()),
                ) { }
            }
        }
    }

    private suspend fun runSpotifyListInfo(context: Context, url: String, onStatus: ((String) -> Unit)? = null): JSONObject? {
        spotifyInfoCache[url]?.let { cached ->
            if (System.currentTimeMillis() - cached.atMs < YTDLP_INFO_CACHE_MS) return cached.info
            spotifyInfoCache.remove(url, cached)
        }
        val extraArgs = GalleryDlPreferences.getOwnExtraArgs(context, DownloadEngine.YT_DLP, url)
        val jsRuntimeArg = QuickJsRuntime.getExecutablePath(context).orEmpty()

        // spotify_wrapper.py list_info() scrapes public Spotify pages and never reads cookies_path.
        val lines = mutableListOf<String>()
        val lastLine = runCatching {
            PythonRuntime.run(context, "spotify_wrapper.py", listOf("list", url, "", extraArgs, jsRuntimeArg)) { line ->
                lines.add(line)
                (EngineEventParser.parse(line) as? EngineEvent.Status)?.let { onStatus?.invoke(it.message) }
            }
            lines.lastOrNull { it.isNotBlank() }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull() ?: return null

        val parsed = runCatching { JSONObject(lastLine.trim()) }.getOrElse {
            Log.w("GalleryDlListing", "Failed to parse Spotify JSON while listing $url (all ${lines.size} lines):\n${lines.joinToString("\n")}", it)
            null
        }
        if (parsed != null && !parsed.has("error")) {
            if (spotifyInfoCache.size >= 32) {
                val oldest = spotifyInfoCache.entries.minByOrNull { it.value.atMs }?.key
                if (oldest != null) spotifyInfoCache.remove(oldest)
            }
            spotifyInfoCache[url] = CachedYtDlpInfo(parsed, System.currentTimeMillis())
        }
        return parsed
    }

    /** [ytDlpOnly] skips gallery-dl even where it normally answers — for when it's stuck waiting
     * out a rate limit (LinkRouterViewModel), since yt-dlp reaches the site its own way. */
    suspend fun fetchPreviewInfo(
        context: Context,
        url: String,
        onStatus: ((String) -> Unit)? = null,
        ytDlpOnly: Boolean = false,
        /** List only a playlist's first this-many entries (see [PreviewInfo.hasMore]); null for all. */
        limit: Int? = null,
    ): PreviewInfo? = withContext(Dispatchers.IO) {
        try {
            withTimeout(SHEET_LISTING_CAP_MS) {
                // An Instagram post/story: from the app's browser, as its listing (a single item's sheet).
                if (BackgroundBrowserExtractor.canExtractUrl(context, url) && GalleryDlPreferences.isBrowserRouteInstagram(context)) {
                    val media = try {
                        browserExtraction(context, url)
                    } catch (_: BackgroundBrowserExtractor.PostUnavailable) {
                        return@withTimeout null
                    }
                    media?.let {
                        if (it.carouselSlides.size <= 1) return@withTimeout PreviewInfo(
                            title = it.pageTitle.ifBlank { null },
                            uploader = it.uploader.ifBlank { null },
                            thumbnail = it.coverUrl,
                            filesizeBytes = null,
                            durationMs = (it.carouselSlides.singleOrNull()?.durationMs ?: it.durationMs).takeIf { _ -> it.isVideo },
                            streamUrls = listOfNotNull(it.primaryUrl.takeIf { _ -> it.isVideo }),
                        )
                        return@withTimeout fetchGalleryDlPreviewInfo(context, url)
                    }
                }
                val galleryDlRoute = VideoSiteRouter.classify(url) == DownloadEngine.GALLERY_DL ||
                    VideoSiteRouter.resolveEngine(context, url) == DownloadEngine.INSTALOADER
                val instaloaderOnly = VideoSiteRouter.isInstaloaderOnly(context, url)
                if (instaloaderOnly && ytDlpOnly) return@withTimeout null
                if (instaloaderOnly || (!ytDlpOnly && galleryDlRoute && GalleryDlPreferences.isEngineEnabled(context, DownloadEngine.GALLERY_DL))) {
                    return@withTimeout fetchGalleryDlPreviewInfo(context, url)
                }
                if (!ytDlpOn(context) || VideoSiteRouter.isGalleryDlOnly(url)) return@withTimeout null
                val classified = VideoSiteRouter.classify(url)
                val json = when (classified) {
                    DownloadEngine.SPOTIFY -> runSpotifyListInfo(context, url, onStatus)
                    else -> runYtDlpListInfo(context, url, onStatus, limit)
                } ?: return@withTimeout PreviewInfo.error(
                    context.getString(
                        if (classified == DownloadEngine.SPOTIFY) R.string.listing_couldnt_check_spotify
                        else R.string.listing_couldnt_check,
                    ),
                )
                val entriesArray = json.optJSONArray("entries")
                if (classified == DownloadEngine.SPOTIFY && entriesArray == null && !json.has("error")) {
                    prefetchSpotifyMatch(context, url)
                }
                ListingParsers.parsePreviewInfo(json, context.resources)
            }
        } catch (_: TimeoutCancellationException) {
            PreviewInfo.error(
                context.getString(
                    R.string.site_taking_too_long,
                    VideoSiteRouter.siteName(url, context.getString(R.string.this_link)),
                ),
                timedOut = true,
            )
        }
    }

    private suspend fun fetchGalleryDlPreviewInfo(context: Context, url: String): PreviewInfo? =
        listItems(context, url).toPreviewInfo()

    private suspend fun runYtDlpListInfo(context: Context, url: String, onStatus: ((String) -> Unit)? = null, limit: Int? = null): JSONObject? {
        val cacheKey = url + "|" + (limit ?: 0)
        ytDlpInfoCache[cacheKey]?.let { cached ->
            if (System.currentTimeMillis() - cached.atMs < YTDLP_INFO_CACHE_MS) return cached.info
            ytDlpInfoCache.remove(cacheKey, cached)
        }
        val extraArgs = GalleryDlPreferences.getOwnExtraArgs(context, DownloadEngine.YT_DLP, url)
        val jsRuntimeArg = QuickJsRuntime.getExecutablePath(context).orEmpty()
        val impersonateArg = if (GalleryDlPreferences.isImpersonateEnabled(context)) "1" else "0"

        val (cookiesArg, tempCookieFile) = effectiveCookiesPath(context)
        return try {
            val lines = mutableListOf<String>()
            val lastLine = runCatching {
                PythonRuntime.run(
                    context, "yt_dlp_wrapper.py",
                    listOf("list", url, cookiesArg, extraArgs, jsRuntimeArg, impersonateArg, ytDlpInfoCacheFile(context, url).absolutePath, limit?.toString() ?: ""),
                ) { line ->
                    lines.add(line)
                    (EngineEventParser.parse(line) as? EngineEvent.Status)?.let { onStatus?.invoke(it.message) }
                }
                lines.lastOrNull { it.isNotBlank() }
            }.onFailure { if (it is CancellationException) throw it }.getOrNull() ?: return null

            val parsed = runCatching { JSONObject(lastLine.trim()) }.getOrElse {
                Log.w("GalleryDlListing", "Failed to parse yt-dlp JSON while listing $url (all ${lines.size} lines):\n${lines.joinToString("\n")}", it)
                null
            }
            if (parsed != null && !parsed.has("error")) {
                if (ytDlpInfoCache.size >= 32) {
                    val oldest = ytDlpInfoCache.entries.minByOrNull { it.value.atMs }?.key
                    if (oldest != null) ytDlpInfoCache.remove(oldest)
                }
                ytDlpInfoCache[cacheKey] = CachedYtDlpInfo(parsed, System.currentTimeMillis())
            }
            parsed
        } finally {
            tempCookieFile?.delete()
        }
    }
}
