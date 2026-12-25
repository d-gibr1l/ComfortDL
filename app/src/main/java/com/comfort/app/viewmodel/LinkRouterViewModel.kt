package com.comfort.app.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.comfort.app.data.DownloadDispatcher
import com.comfort.app.data.EnqueueResult
import com.comfort.app.data.VideoQuality
import com.comfort.app.data.VideoSiteRouter
import com.comfort.app.ui.main.DownloadOptions
import com.comfort.app.util.GalleryDlListing
import com.comfort.app.util.ListingResult
import com.comfort.app.util.PreviewInfo
import com.comfort.app.util.isMixedPhotoVideo
import com.comfort.app.util.shouldUsePreviewSheet
import com.comfort.app.util.toPreviewInfo
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Which sheet a link gets: [Listing] while the listing pass decides, then [Preview] (a single
 * video, a song, a playlist — see ListingResult.shouldUsePreviewSheet) or [Picker] (a real
 * multi-item gallery, carrying the listing so the picker doesn't fetch it again). */
sealed interface LinkRoute {
    val url: String
    data class Listing(override val url: String) : LinkRoute
    /** [preloaded]: the preview, when the router already had to fetch it (yt-dlp, after the
     * gallery-dl listing timed out) or converted it synchronously from [listing] during a sheet
     * switch — the sheet shows it instead of fetching again. [listing] is retained on mixed
     * photo+video posts so switching back to [Picker] needs no reload. */
    data class Preview(override val url: String, val preloaded: PreviewInfo? = null, val listing: ListingResult? = null) : LinkRoute
    data class Picker(override val url: String, val listing: ListingResult) : LinkRoute
    data class Browse(override val url: String) : LinkRoute
    /** [site] is blocked: nothing is looked up or downloaded (MainScreen and the share sheet say so). */
    data class Blocked(override val url: String, val site: String) : LinkRoute
}

/** Opening a link and starting its download — shared by Home's paste flow (one per activity) and
 * the share sheet (one per share, so a second share starts fresh).
 *
 * Every enqueue here runs in enqueueScope, so it isn't cancelled when the sheet, or the share
 * screen, that asked for it closes; [onDone] runs on the main thread once the row is in the queue. */
class LinkRouterViewModel(application: Application) : AndroidViewModel(application) {
    private val context get() = getApplication<Application>()

    private val _route = MutableStateFlow<LinkRoute?>(null)
    val route: StateFlow<LinkRoute?> = _route.asStateFlow()

    /** Whether [route]'s link (as a whole) was already downloaded — checked off the url alone, so
     * the loading sheet's "Download now" can say "Redownload" before the listing resolves. */
    private val _isDuplicate = MutableStateFlow(false)
    val isDuplicate: StateFlow<Boolean> = _isDuplicate.asStateFlow()

    private var listing: Job? = null

    /** Lists [url] to decide between the preview sheet and the item picker — so a pasted or shared
     * multi-image gallery gets a picker instead of a single-video card with nothing to pick. */
    fun open(url: String) {
        // "Clean links": the preview shows, and downloads, the link without its share tracking.
        val trimmed = com.comfort.app.data.LinkCleaner.cleanIfOn(context, url.trim())
        if (trimmed.isEmpty()) return
        listing?.cancel()
        com.comfort.app.data.VideoSiteRouter.blockedSite(getApplication(), trimmed)?.let { site ->
            _route.value = LinkRoute.Blocked(trimmed, site)
            return
        }
        val resolved = VideoSiteRouter.resolveEngine(context, trimmed)
        val directPreview = shouldDirectPreview(
            resolvedEngine = resolved,
            url = trimmed,
            ytDlpEnabled = com.comfort.app.data.GalleryDlPreferences.isEngineEnabled(context, com.comfort.app.data.DownloadEngine.YT_DLP),
        )
        if (directPreview) {
            _isDuplicate.value = false
            _route.value = LinkRoute.Preview(trimmed)
            return
        }
        _route.value = LinkRoute.Listing(trimmed)
        _isDuplicate.value = false
        listing = viewModelScope.launch {
            try {
                launch {
                    try {
                        _isDuplicate.value = DownloadDispatcher.isDuplicate(context, trimmed)
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        _isDuplicate.value = false
                    }
                }
                val result = GalleryDlListing.listItemsForSheet(context, trimmed)
                // A Reddit share link's post is known once it's listed: checked again for it.
                if (com.comfort.app.data.ShareLinks.isShareLink(trimmed) && !_isDuplicate.value) {
                    _isDuplicate.value = runCatching { DownloadDispatcher.isDuplicate(context, trimmed) }.getOrDefault(false)
                }
                if (result.timedOut && !com.comfort.app.data.VideoSiteRouter.isGalleryDlOnly(trimmed)) {
                    // gallery-dl is stuck (a rate limit, typically), but yt-dlp reaches the site its own
                    // way — a video link still gets its normal preview. Only if yt-dlp can't show
                    // anything either (an image post, or the site really is down) does the picker's
                    // "taking too long" screen come up.
                    val preview = withTimeoutOrNull(YT_DLP_PREVIEW_CAP_MS) { GalleryDlListing.fetchPreviewInfo(context, trimmed, ytDlpOnly = true) }
                    _route.value = if (preview?.hasContent() == true) LinkRoute.Preview(trimmed, preview) else LinkRoute.Picker(trimmed, result)
                    return@launch
                }
                _route.value = if (result.shouldUsePreviewSheet(trimmed)) {
                    LinkRoute.Preview(trimmed, listing = result.takeIf { it.isMixedPhotoVideo() })
                } else {
                    LinkRoute.Picker(trimmed, result)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _route.value = LinkRoute.Picker(trimmed, ListingResult(items = emptyList(), errorMessage = e.message ?: getApplication<Application>().getString(com.comfort.app.R.string.failed_to_load_link), timedOut = false))
            }
        }
    }

    /** Flips a mixed photo+video post between the photo grid ([LinkRoute.Picker]) and the video
     * configure sheet ([LinkRoute.Preview]) without re-listing the link. */
    fun switchSheet() {
        when (val current = _route.value) {
            is LinkRoute.Picker -> if (current.listing.isMixedPhotoVideo()) {
                _route.value = LinkRoute.Preview(
                    url = current.url,
                    preloaded = current.listing.toPreviewInfo(),
                    listing = current.listing,
                )
            }
            is LinkRoute.Preview -> {
                val listing = current.listing
                if (listing != null && listing.isMixedPhotoVideo()) {
                    _route.value = LinkRoute.Picker(current.url, listing)
                }
            }
            else -> {}
        }
    }

    /** Falls back from [LinkRoute.Preview] to [LinkRoute.Picker]'s error card when preview
     * extraction fails or times out on the direct-preview path. */
    fun fallbackToError(url: String, errorMessage: String, timedOut: Boolean = false) {
        val current = _route.value
        if (current is LinkRoute.Preview && current.url == url) {
            _route.value = LinkRoute.Picker(
                url = url,
                listing = ListingResult(items = emptyList(), errorMessage = errorMessage, timedOut = timedOut),
            )
        }
    }

    /** Closes whichever sheet is up, cancelling a listing still in flight. */
    fun close() {
        listing?.cancel()
        _route.value = null
    }

    /** The preview sheet's Download. forceDuplicate: its button already said "Redownload" if this
     * was one, so tapping it is the confirmation. */
    fun download(url: String, options: DownloadOptions, onDone: (List<EnqueueResult>) -> Unit = {}): Job = track(enqueueScope.launch {
        // A channel's checked videos: each its own download, by its own link (see itemUrls).
        val links = options.itemUrls
        onDone(
            if (links != null) links.map { link -> runEnqueue { enqueueWith(link, options.copy(itemFilter = null, totalItems = 0, itemUrls = null)) } }
            else listOf(runEnqueue { enqueueWith(url, options) }),
        )
    })

    private suspend fun enqueueWith(url: String, options: DownloadOptions): EnqueueResult =
        DownloadDispatcher.enqueueDownload(
            context = context,
            url = url,
            title = titleFor(url),
            itemFilter = options.itemFilter,
            totalItems = options.totalItems,
            videoQuality = options.quality,
            clipRange = options.clipRange,
            extraCommands = options.extraCommands,
            outputFormat = options.outputFormat,
            filenameTemplate = options.filenameTemplate,
            saveThumbnail = options.saveThumbnail,
            overrideTitle = options.overrideTitle,
            overrideArtist = options.overrideArtist,
            engineOverride = options.engine,
            audioFormat = options.audioFormat,
            audioLanguage = options.audioLanguage,
            subtitleLanguages = options.subtitleLanguages,
            itemSettings = options.itemSettings,
            listedBytes = options.listedBytes,
            scheduledAt = options.scheduledAt,
            incognito = options.incognito,
            isPrivate = options.privateDownload,
            forceDuplicate = true,
        )

    /** The item picker's Download, or a plain whole-link download (the Download/Instant buttons,
     * the loading sheet's "Download now") with the defaults from Settings. */
    fun download(
        url: String,
        itemFilter: String? = null,
        totalItems: Int = 0,
        videoQuality: VideoQuality? = null,
        forceDuplicate: Boolean = false,
        // The picker's "Start at…": added now, started at that time.
        scheduledAt: Long? = null,
        extraCommands: String? = null,
        filenameTemplate: String? = null,
        imageSaveFormat: com.comfort.app.data.ImageSaveFormat? = null,
        incognito: Boolean = false,
        isPrivate: Boolean = false,
        onDone: (EnqueueResult) -> Unit = {},
    ): Job = enqueue(onDone) {
        DownloadDispatcher.enqueueDownload(
            context = context,
            url = url,
            title = titleFor(url),
            itemFilter = itemFilter,
            totalItems = totalItems,
            videoQuality = videoQuality,
            extraCommands = extraCommands,
            filenameTemplate = filenameTemplate,
            imageSaveFormat = imageSaveFormat,
            incognito = incognito,
            isPrivate = isPrivate,
            forceDuplicate = forceDuplicate,
            scheduledAt = scheduledAt,
        )
    }

    /** Several shared links at once — each enqueued with the defaults; [onDone] gets each one's
     * result. */
    fun downloadAll(urls: List<String>, onDone: (List<EnqueueResult>) -> Unit): Job = track(enqueueScope.launch {
        onDone(urls.map { url -> runEnqueue { DownloadDispatcher.enqueueDownload(context, url, titleFor(url)) } })
    })

    private fun enqueue(onDone: (EnqueueResult) -> Unit, block: suspend () -> EnqueueResult): Job =
        track(enqueueScope.launch { onDone(runEnqueue(block)) })

    // The enqueues still running, so the share screen can wait for their onDone (its Toast)
    // before it closes: see [awaitEnqueues].
    private val pending = java.util.Collections.synchronizedSet(mutableSetOf<Job>())

    private fun track(job: Job): Job {
        pending += job
        job.invokeOnCompletion { pending -= job }
        return job
    }

    /** Waits for every enqueue started here to finish, its onDone included. The share screen
     * closes after this so the "started" Toast is posted while Comfort is still on screen:
     * posted from the background, Android lets an app only ~3 Toasts in 20 s and drops the rest
     * ("above allowed toast quota", seen live — a run of shares lost their Toasts). */
    suspend fun awaitEnqueues() {
        pending.toList().forEach { it.join() }
    }

    /** [block], with a failure as [EnqueueResult.Failed] instead of an exception: thrown out of
     * the scope, it crashed the app, and its caller (the share sheet) never heard back. */
    private suspend fun runEnqueue(block: suspend () -> EnqueueResult): EnqueueResult = try {
        block()
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        android.util.Log.e("LinkRouter", "Couldn't queue the download", e)
        EnqueueResult.Failed(e)
    }

    private fun PreviewInfo.hasContent() = errorMessage == null && (title != null || thumbnail != null || streamUrls.isNotEmpty())

    private companion object {
        const val YT_DLP_PREVIEW_CAP_MS = 30_000L

        /** Where downloads are enqueued: not viewModelScope, so the share screen can close the
         * moment one is handed off. Enqueueing used to take seconds (a Reddit share link was looked
         * up online to check for a duplicate), and the share screen waited it out, a dimmed window
         * over the app it was shared from that took no taps. */
        val enqueueScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
    }

    private fun titleFor(url: String) = getApplication<Application>().getString(com.comfort.app.R.string.downloading_from_x, VideoSiteRouter.siteName(url, getApplication<Application>().getString(com.comfort.app.R.string.this_link)))
}

/** Returns true when [url] can skip the gallery-dl listing pass and open [LinkRoute.Preview]
 * directly. Excludes Instagram hosts so Reels stay on the listing/Instaloader error path. */
internal fun shouldDirectPreview(
    resolvedEngine: com.comfort.app.data.DownloadEngine,
    url: String,
    ytDlpEnabled: Boolean,
): Boolean =
    (resolvedEngine == com.comfort.app.data.DownloadEngine.YT_DLP ||
        resolvedEngine == com.comfort.app.data.DownloadEngine.SPOTIFY) &&
        !VideoSiteRouter.isInstagramHost(url) &&
        ytDlpEnabled &&
        !VideoSiteRouter.isGalleryDlOnly(url)

/** The Toast after a one-tap download: duplicates are skipped and recorded under Library >
 * Duplicates (DownloadDispatcher's "Prevent duplicate downloads"). One that waits — Pause all, the
 * schedule window, its own "Start at…" — says so: "Download started" read as if it had. */
fun startedMessage(context: android.content.Context, result: EnqueueResult): String {
    if (result is EnqueueResult.Started) {
        if (result.paused) return context.getString(com.comfort.app.R.string.download_added_paused)
        result.startsAt?.let { at ->
            val sameDay = android.text.format.DateUtils.isToday(at) ||
                at - System.currentTimeMillis() < 12 * android.text.format.DateUtils.HOUR_IN_MILLIS
            val flags = android.text.format.DateUtils.FORMAT_SHOW_TIME or
                (if (sameDay) 0 else android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_WEEKDAY or android.text.format.DateUtils.FORMAT_ABBREV_ALL)
            return context.getString(com.comfort.app.R.string.download_starts_at_x, android.text.format.DateUtils.formatDateTime(context, at, flags))
        }
        when (result.waitsFor) {
            EnqueueResult.Wait.WIFI -> return context.getString(com.comfort.app.R.string.download_added_waits_wifi)
            EnqueueResult.Wait.CONNECTION -> return context.getString(com.comfort.app.R.string.download_added_waits_connection)
            EnqueueResult.Wait.TURN -> return context.getString(com.comfort.app.R.string.download_added_waits_turn)
            null -> {}
        }
    }
    if (result is EnqueueResult.Duplicate && result.inQueue) return context.getString(com.comfort.app.R.string.already_in_queue)
    if (result is EnqueueResult.Blocked) return context.getString(com.comfort.app.R.string.site_x_is_blocked, result.site)
    return context.getString(startedMessageRes(result))
}

/** The message after one or several downloads were added at once (several shared links, a
 * channel's checked videos): how many started — or what they wait for, as the first waiting one's
 * [startedMessage] — then how many were already downloaded and how many couldn't be added. */
fun addedMessage(context: android.content.Context, results: List<EnqueueResult>): String {
    results.singleOrNull()?.let { return startedMessage(context, it) }
    val added = results.filterIsInstance<EnqueueResult.Started>()
    val duplicates = results.filterIsInstance<EnqueueResult.Duplicate>()
    val failed = results.count { it is EnqueueResult.Failed || it is EnqueueResult.Blocked }
    if (added.isEmpty() && failed == 0) {
        return if (duplicates.all { it.inQueue }) context.getString(com.comfort.app.R.string.already_in_queue)
        else context.getString(com.comfort.app.R.string.already_downloaded_see_duplicates)
    }
    if (added.size == 1 && duplicates.isEmpty() && failed == 0) return startedMessage(context, added[0])
    val waiting = added.firstOrNull { it.paused || it.startsAt != null || it.waitsFor != null }
    val parts = buildList {
        when {
            added.isEmpty() -> {}
            waiting != null -> add(startedMessage(context, waiting))
            else -> add(context.resources.getQuantityString(com.comfort.app.R.plurals.downloads_started, added.size, added.size))
        }
        if (duplicates.isNotEmpty()) add(context.getString(com.comfort.app.R.string.x_already_downloaded, duplicates.size))
        if (failed > 0) add(context.getString(com.comfort.app.R.string.x_couldnt_be_added, failed))
    }
    return parts.joinToString(" · ")
}

/** Whether [addedMessage] reports a problem (nothing added: it failed or was blocked). */
fun addedNothing(results: List<EnqueueResult>): Boolean =
    results.none { it is EnqueueResult.Started || it is EnqueueResult.Duplicate }

/** Which message [startedMessage] shows, as a string resource. */
@androidx.annotation.StringRes
fun startedMessageRes(result: EnqueueResult): Int = when (result) {
    is EnqueueResult.Duplicate -> com.comfort.app.R.string.already_downloaded_see_duplicates
    is EnqueueResult.Failed -> com.comfort.app.R.string.couldnt_start_download
    else -> com.comfort.app.R.string.download_started
}
