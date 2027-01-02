package com.comfort.app.worker

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.comfort.app.R
import com.comfort.app.data.AppDatabase
import com.comfort.app.data.CookieStore
import com.comfort.app.data.DownloadDispatcher
import com.comfort.app.data.DownloadEngine
import com.comfort.app.data.DownloadNotes
import com.comfort.app.data.DownloadStatus
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.data.VideoQuality
import com.comfort.app.data.VideoSiteRouter
import com.comfort.app.util.DownloadLog
import com.comfort.app.util.GalleryDlListing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Wraps setForeground(info) with a short settle delay and a safe catch for
 * ForegroundServiceStartNotAllowedException (a subclass of IllegalStateException on API 31+,
 * thrown when the app isn't currently allowed to start a new foreground service — e.g. already
 * backgrounded past the OS's grace period). Modeled directly on YTDLnis's own
 * setForegroundSafely() (work/WorkManagerExtensions.kt) — studied their source while chasing a
 * related foreground-notification issue this session; the delay(500) mirrors theirs verbatim
 * ("avoiding system crash" per their own comment there — a real timing issue with calling
 * Service.startForeground() and then immediately doing more work, separate from the stuck-
 * notification problem the comments below describe). Failing to become foreground this way just
 * means the download proceeds without one, rather than crashing the whole worker over it. */
private suspend fun CoroutineWorker.setForegroundSafely(info: ForegroundInfo): Boolean {
    if (isStopped) return false
    return try {
        setForeground(info)
        true
    } catch (e: IllegalStateException) {
        android.util.Log.e("DownloadWorker", "Not allowed to set foreground state", e)
        false
    } catch (e: SecurityException) {
        android.util.Log.e("DownloadWorker", "Not allowed to set foreground state", e)
        false
    }
}

class DownloadWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    /** Adds lyrics to a downloaded song (Settings › Processing › Lyrics; lyrics.py looks it up on
     * LRCLIB by its tags and embeds them). Returns the .lrc file it wrote beside [song], if any.
     * Best-effort and capped: a song with no lyrics found, or no network, saves as it is. */
    // The lyrics looked up while the song downloads (startLyricsPrefetch), and where they're left.
    internal var lyricsPrefetch: kotlinx.coroutines.Deferred<Unit>? = null
    // The song's length as the engine gave it (EngineEvent.Duration), 0 till then; and whether the
    // early lookup asked the player's lyrics sources too, so addLyrics doesn't ask them again.
    internal val songSeconds = java.util.concurrent.atomic.AtomicLong(0)
    @Volatile internal var playerLyricsEarly = false
    internal var lyricsCache: File? = null
    // The song's catalogue lookup (music_tags.py --fetch), started with the download.
    internal var musicTagsPrefetch: kotlinx.coroutines.Deferred<Unit>? = null
    internal var musicTagsCache: File? = null

    internal val prefetchScope = kotlinx.coroutines.CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob())

    /** The card's cover, fetched alongside the download rather than before it: waiting for it held
     * up even a one-second picture until the cover came (reported). If the first file is saved
     * first, its picture is the card's (it replaces a cover still on the web, see the file's save)
     * and this stops. */
    internal var coverJob: kotlinx.coroutines.Job? = null

    /** One song of an album or playlist, its details and lyrics looked up as soon as its file was
     * in (prepareSong), into these caches: saving it (addMusicTags, addLyrics) waits for [job] and
     * uses them instead of looking it up then, one song after another once the album had ended. */
    internal class SongPrep(val tagsCache: File, val lyricsCache: File, val job: kotlinx.coroutines.Deferred<Unit>)
    // By the file's path as the engine announced it.
    internal val songPreps = java.util.concurrent.ConcurrentHashMap<String, SongPrep>()
    // The songs in so far, in order: a second one makes it an album (prepareSongs).
    internal val songsArrived = mutableListOf<File>()
    // One song's lookups at a time, in the order they came: MusicBrainz takes a request a second.
    internal val songPrepLock = kotlinx.coroutines.sync.Mutex()

    /** A worker the system stopped (battery saver, a constraint going away, a job timeout) gets
     * cancelled like a user Pause, but nothing has written a new status for it: the row stays
     * RUNNING while WorkManager re-runs it later, so the Queue showed a "downloading" card with
     * nothing moving while the real attempt waited for a slot. Only RUNNING rows still owned by this
     * job are reset — a user pause/cancel (PAUSED/CANCELLED) or a re-enqueue under a new job id
     * (whose own worker may already be RUNNING) are left alone. NonCancellable: this runs from the
     * cancellation path itself. */
    private suspend fun requeueIfStillRunning(dao: com.comfort.app.data.DownloadDao, downloadId: String) {
        withContext(NonCancellable) {
            runCatching {
                if (dao.getById(downloadId)?.workRequestId == id.toString()) {
                    dao.updateStatusIfIn(downloadId, DownloadStatus.QUEUED, listOf(DownloadStatus.RUNNING))
                }
            }
        }
    }

    /** Whether [title] is still the "Downloading from X" placeholder a link is added with
     * (LinkRouterViewModel), or the bare link: then the engine's title replaces it. In the app's
     * language as well as English (the language may have changed since): only the English word
     * was checked, so in every other language a download kept "Lädt von Instagram" for good. */
    private fun isPlaceholderTitle(title: String, url: String): Boolean {
        if (title.isBlank() || title == url || title.startsWith("Downloading")) return true
        val format = applicationContext.getString(com.comfort.app.R.string.downloading_from_x)
        val parts = format.split("%1\$s")
        if (parts.size != 2) return false
        return title.startsWith(parts[0]) && title.endsWith(parts[1]) && title.length > parts[0].length + parts[1].length
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = createForegroundInfo()

    private fun createForegroundInfo(): ForegroundInfo = ForegroundInfo(
        DownloadNotifications.FOREGROUND_SERVICE_NOTIFICATION_ID,
        DownloadNotifications.foregroundServiceNotification(applicationContext),
        // Service types are Android 10+ (WorkManager ignores one before it anyway).
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        },
    )

    // An engine update put off for this download goes in once the downloads are done.
    override suspend fun doWork(): Result = try {
        val deferredDuplicate = if (inputData.getBoolean("checkShareDuplicate", false)) {
            val id = inputData.getString("downloadId")
            val u = inputData.getString("url")
            if (id != null && u != null && com.comfort.app.data.DownloadDispatcher.isPathSafeId(id)) {
                val entity = AppDatabase.getDatabase(applicationContext).downloadDao().getById(id)
                entity != null && com.comfort.app.data.DownloadDispatcher.claimDeferredShareDuplicate(
                    context = applicationContext,
                    downloadId = id,
                    url = u,
                    itemFilter = entity.itemFilter,
                    title = entity.title.ifBlank { u },
                )
            } else false
        } else false
        if (deferredDuplicate) Result.success() else runDownload()
    } finally {
        inputData.getString("downloadId")?.let { com.comfort.app.data.DownloadNotes.setSizedWhole(it, false) }
        runCatching { com.comfort.app.worker.EngineUpdateWorker.afterDownload(applicationContext) }
    }

    private suspend fun runDownload(): Result {
        // Result.success() here too (never expected to actually trigger — WorkManager's own input
        // is always set by DownloadDispatcher) — same reasoning throughout this file: failure()
        // would cascade and kill every other download sharing this WorkManager concurrency slot.
        val downloadId = inputData.getString("downloadId") ?: return Result.success()
        // The id names this run's folders (gallery-dl-staging/<id>, its archive), deleted whole on
        // failure: one that isn't a plain name ("../..", from a backup made before restores kept
        // only real ids) would delete the app's own data. Refused here, for every path at once.
        if (!com.comfort.app.data.DownloadDispatcher.isPathSafeId(downloadId)) return Result.success()
        val url = inputData.getString("url") ?: return Result.success()
        com.comfort.app.data.VideoSiteRouter.ensureLoaded(applicationContext)

        val dao = AppDatabase.getDatabase(applicationContext).downloadDao()
        val entity = dao.getById(downloadId)
        // Skip promoting dead, deleted, paused, or already-finished downloads to a foreground
        // service: starting SystemForegroundService only to exit milliseconds later can trigger
        // ForegroundServiceDidNotStartInTimeException on Android 15+.
        if (entity == null || entity.status !in listOf(DownloadStatus.QUEUED, DownloadStatus.SCHEDULED, DownloadStatus.RUNNING)) {
            return Result.success()
        }
        // This run's live bytes and speed (see LiveProgress): a run of the same download still
        // winding down from before stops counting from here.
        val liveRun = com.comfort.app.data.LiveProgress.begin(downloadId)
        val foregroundStarted = AtomicBoolean(false)
        val gateAcquired = AtomicBoolean(false)
        var browserCookieKey: String? = null
        var privateBrowserSession = false
        val gateLane = instagramAccountLane(applicationContext, url, entity.engineOverride)
        // Random start times (Settings › Downloads › Schedule, see PacingGate): downloads given a
        // random time in the window run one at a time; one whose time comes while another is still
        // running waits for it here, before the network and a download slot, so it takes no slot
        // meanwhile. Start now and a time the user picked ("Start at…") skip it.
        val pacing = PacingGate.groupFor(applicationContext, downloadId, entity.forceStart, entity.scheduledAt)
        val pacingClaimed = AtomicBoolean(false)
        val ownStartTime = entity.scheduledAt != null &&
            !com.comfort.app.data.RandomGaps.isRandomStart(applicationContext, downloadId)
        try {
            // Guard against premature WorkManager wakeups (e.g. clock jump or OS delay quirk) for
            // downloads with a specific start time ("Start at…" or random start time).
            if (!entity.forceStart && entity.scheduledAt != null) {
                val remaining = entity.scheduledAt - System.currentTimeMillis()
                if (remaining > com.comfort.app.data.DispatchTiming.EARLY_WAKE_GRACE_MS) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        DownloadDispatcher.enqueueWork(
                            applicationContext,
                            downloadId,
                            url,
                            expectedStatus = setOf(DownloadStatus.QUEUED, DownloadStatus.SCHEDULED, DownloadStatus.RUNNING),
                        )
                    }
                    return Result.success()
                } else if (remaining > 0L) {
                    kotlinx.coroutines.delay(remaining)
                }
            }
            // The Configure sheet's GIF: each video that arrives is made into a GIF (GifMaker).
            val makesGif = entity.outputFormat == com.comfort.app.data.OutputFormat.GIF.name
            // Items with settings of their own (DownloadEntity.itemSettings), by item number: run on
            // their own (ItemOverrides.passes), or on the browser route applied to their slide's file.
            val itemOwnSettings = com.comfort.app.data.ItemOverrides.decode(entity.itemSettings)
            // Whether the run going on makes GIFs: the download's own setting, or one item's.
            val passGif = AtomicBoolean(makesGif)
            // The browser route fetches a carousel's slides itself: each file's slide number.
            val slideOfFile = java.util.concurrent.ConcurrentHashMap<String, Int>()
            val displayTitle = entity.title.ifBlank { url }
            // The title the notifications show, kept to the download's own: it starts as the
            // "Downloading from X" placeholder, which the engine's name for it (or its first file's)
            // replaces — the finished notice still said "Downloading from Wikimedia" when the Library
            // card had the file's name.
            val liveTitle = java.util.concurrent.atomic.AtomicReference(displayTitle)
            suspend fun updateTitle(title: String) {
                dao.updateTitle(downloadId, title)
                liveTitle.set(title)
            }
            val incognito = entity.incognito
            // Saved into the app's private folder (PrivateVault), not the gallery.
            val isPrivate = entity.isPrivate
            DownloadNotifications.setPrivate(downloadId, isPrivate)
            DownloadLog.setIncognito(downloadId, incognito || isPrivate)
            DownloadLog.line(applicationContext, downloadId, "start $url")
            // The song preview sheet's own editable title/artist (SongPreviewCard) — see
            // DownloadEntity.overrideTitle/overrideArtist's own doc comment. Empty string (not null)
            // is this argv's own "not set" sentinel, same convention every other optional string arg
            // passed to the Python wrappers already uses. Computed here (not in EngineCommands with
            // the other wrapper arguments) since the final-file handling block, well above that point in
            // the file, also needs these to update the DB's own displayed title/artist.
            val overrideTitle = entity.overrideTitle.orEmpty()
            val overrideArtist = entity.overrideArtist.orEmpty()

            // A resumed/retried download already has real progress sitting in the DB from its last
            // run — starting the notification back at a bare indeterminate spinner (only for the first
            // real progress line or file to arrive to correct it) would visibly regress what the user
            // already saw before it paused. Same item-count-wins-over-bytes priority as
            // computeProgressPercent below (not reused directly — that closure isn't in scope yet here).
            val initialPercent = when {
                entity.totalItems > 1 -> ((entity.downloadedItems.toFloat() / entity.totalItems) * 100).toInt().coerceIn(0, 100)
                entity.expectedBytes > 0 -> (((entity.totalBytes + entity.liveBytes).toFloat() / entity.expectedBytes) * 100).toInt().coerceIn(0, 100)
                else -> null
            }
            // A single, fixed, generic notification id shared by every concurrently running download
            // — never a per-download one — is the only thing setForeground(ForegroundInfo(...)) ever
            // registers now. See FOREGROUND_SERVICE_NOTIFICATION_ID's doc comment for why: a
            // per-download id here used to leave that exact notification permanently stuck (flags
            // ONGOING_EVENT|NO_CLEAR|FOREGROUND_SERVICE, uncancellable) once this worker finished,
            // reproduced live even long after the underlying service was confirmed destroyed.
            //
            // Called *before* DownloadConcurrencyGate.acquire() below, not after — a worker that has to
            // wait its turn at the gate used to sit as an unprotected plain background task for however
            // long that wait takes (potentially indefinite — see the gate's own doc comment), which
            // Android's background execution limits can kill outright before the worker ever gets to
            // become a real foreground service. Promoting first means the wait itself happens under
            // foreground-service protection.
            // Kept inside the outer try/finally and paired before the 500ms settle delay so cancellation
            // during the delay or subsequent DB writes can never leak markForegroundStarted().
            if (setForegroundSafely(createForegroundInfo())) {
                foregroundStarted.set(true)
                DownloadNotifications.markForegroundStarted()
                delay(500)
            }
            // Woken inside the schedule window, no scheduled download is waiting for the window any
            // more, only for a slot: all of them go to QUEUED now. Each only changed when it got a
            // slot (RUNNING), and Android wakes their jobs one at a time, so with the alarm off a big
            // batch kept saying "waiting for the scheduled time window" long after it opened, then
            // went to Running one by one (seen live with 8). Start now only moves this one, and so
            // does a start time of its own ("Start at…"): its job only runs once that time has come.
            // Woken inside the schedule window: transition only this download to QUEUED and ask
            // DownloadDispatcher to dispatch any other due SCHEDULED rows with fresh zero-delay
            // WorkRequests (flipping peer rows directly to QUEUED left them sitting on stale
            // Doze-deferred jobs while hiding them from dispatchDueScheduledDownloads).
            if (DownloadDispatcher.isWithinScheduleWindow(applicationContext)) {
                dao.updateStatusIfIn(downloadId, DownloadStatus.QUEUED, listOf(DownloadStatus.SCHEDULED))
                DownloadDispatcher.requestDueScheduledDispatch(applicationContext)
            } else if (entity.forceStart || entity.scheduledAt != null) {
                dao.updateStatusIfIn(downloadId, DownloadStatus.QUEUED, listOf(DownloadStatus.SCHEDULED))
            }
            if (pacing != null) {
                val go = PacingGate.await(
                    applicationContext, downloadId, this@DownloadWorker, pacing,
                    queueOrder = entity.queueOrder,
                    dateAdded = entity.dateAdded,
                ) { note -> if (note != null) DownloadNotes.set(downloadId, note) else DownloadNotes.clear(downloadId) }
                if (!go) {
                    // Its start would come after the window closes: the next window.
                    DownloadDispatcher.suspendForSchedule(applicationContext, downloadId)
                    return Result.success()
                }
                pacingClaimed.set(true)
            }
            // Blocks here (not a hard failure) until a concurrency slot is actually free. Every
            // queued download's worker waits here in line (one job per download, see
            // DownloadDispatcher.enqueueWork) — this is what enforces the limit and the order. release() is in
            // its own try/finally right below, not this outer one — so that if acquire() itself
            // throws/gets cancelled before ever incrementing the counter, release() correctly never
            // runs for a slot this worker never actually took.
            // The job has no network condition (see DownloadDispatcher.enqueueWorkMany): it waits
            // here, before taking a slot, until the network is usable — Wi-Fi with Wi-Fi only on.
            // The Queue card says "Waiting for a network connection" meanwhile (NetworkStatus).
            // Re-check the schedule window on each poll so a Wi-Fi drop past window close suspends
            // back to SCHEDULED instead of holding the foreground service and PacingGate all day.
            while (com.comfort.app.util.downloadNetwork(applicationContext) != com.comfort.app.util.DownloadNetwork.OK) {
                if (!entity.forceStart && !ownStartTime &&
                    GalleryDlPreferences.isScheduleEnabled(applicationContext) &&
                    DownloadDispatcher.scheduleDelayMillis(applicationContext) > com.comfort.app.data.DispatchTiming.EARLY_WAKE_GRACE_MS
                ) {
                    DownloadDispatcher.suspendForSchedule(applicationContext, downloadId)
                    return Result.success()
                }
                kotlinx.coroutines.delay(NETWORK_POLL_MS)
            }
            // If the user enabled aria2c while offline, finish downloading and unpacking its
            // helper libraries first before starting this download so aria2c is ready to use.
            if (GalleryDlPreferences.isAria2Enabled(applicationContext) &&
                com.comfort.app.util.Aria2Runtime.isSupported(applicationContext) &&
                !com.comfort.app.util.Aria2Runtime.isReady(applicationContext)
            ) {
                DownloadLog.line(applicationContext, downloadId, "aria2 is on: waiting to install its libraries before starting")
                val ready = com.comfort.app.util.Aria2Runtime.ensureInstalledIfEnabled(applicationContext, forDownload = true)
                DownloadLog.line(applicationContext, downloadId, if (ready) "aria2 libraries installed" else "aria2 libraries couldn't be installed; continuing without aria2")
            }
            if (gateLane != null) DownloadLog.line(applicationContext, downloadId, "Instagram: signed in, one at a time with other Instagram downloads")
            DownloadConcurrencyGate.acquire(
                applicationContext, downloadId,
                queueOrder = entity.queueOrder,
                dateAdded = entity.dateAdded,
                lane = gateLane,
                owner = this@DownloadWorker,
            )
            gateAcquired.set(true)
            // The real, per-download notification the user actually reads - posted as a plain
            // notify() to its own id, entirely separate from the foreground-service one above, so
            // it's always freely updatable/cancellable regardless of that service's lifecycle.
            // Only once this download has a slot: every queued download's worker now waits at the
            // gate (one job per download, see DownloadDispatcher.enqueueWork), and posting before
            // it gave each waiting one its own "downloading" notification.
            // Inside the try (not before it): acquire() has already taken a slot, so anything that
            // throws between there and the finally's release() — this notification call included —
            // would otherwise leak it permanently and starve every other queued download.
            try {
                DownloadNotifications.updateProgress(applicationContext, downloadId, liveTitle.get(), entity.downloadedItems, initialPercent)
                return withContext(Dispatchers.IO) {
                    try {
                        // Re-checked fresh here, not the `entity` snapshot fetched before this worker ever
                        // waited at the concurrency gate above — a Pause/Cancel tapped while this worker
                        // was blocked there already wrote PAUSED/CANCELLED and requested this exact job's
                        // own cancellation, but per this file's other cancellation-race comments, that's
                        // only noticed at this coroutine's own next suspension point, not synchronously.
                        // An unconditional RUNNING write here would silently overwrite that already-
                        // recorded pause/cancel the instant the gate lets this worker through, before its
                        // own cancellation ever catches up — showing "Downloading..." for a download the
                        // user just explicitly stopped.
                        // One conditional write, not a read then a write: a pause/cancel landing between the
                        // two used to be overwritten with RUNNING, and the cancellation then requeued it
                        // (RUNNING -> QUEUED), bringing a paused download back. Only a download still
                        // waiting to start (or one whose earlier run was cut off, still RUNNING) starts.
                        // The window may have closed while this worker waited for a slot: only an open
                        // window was checked when it woke, so a long queue kept starting downloads after
                        // the end time until it was empty. Back to waiting for the next window instead,
                        // the way a download the window closes on mid-transfer goes (Up next excepted).
                        // A start time of its own ("Start at…") replaces the window, like Start now. A
                        // random start time (Random start times, kept in the same column) doesn't: it's
                        // the window's own, so the window still applies.
                        if (!entity.forceStart && !ownStartTime &&
                            GalleryDlPreferences.isScheduleEnabled(applicationContext)
                        ) {
                            val windowDelay = DownloadDispatcher.scheduleDelayMillis(applicationContext)
                            if (windowDelay > com.comfort.app.data.DispatchTiming.EARLY_WAKE_GRACE_MS) {
                                DownloadDispatcher.suspendForSchedule(applicationContext, downloadId)
                                return@withContext Result.success()
                            } else if (windowDelay > 0L) {
                                // Alarm woke a few seconds before the window opened: wait out the tiny
                                // remainder here instead of bouncing back to SCHEDULED.
                                kotlinx.coroutines.delay(windowDelay)
                            }
                        }
                        val started = dao.updateStatusIfIn(
                            downloadId, DownloadStatus.RUNNING,
                            listOf(DownloadStatus.QUEUED, DownloadStatus.SCHEDULED, DownloadStatus.RUNNING),
                        )
                        if (started == 0) {
                            DownloadNotifications.cancel(applicationContext, downloadId)
                            return@withContext Result.success()
                        }
                        val startTime = System.currentTimeMillis()
                        dao.setStartTime(downloadId, startTime)

                        // Sites gallery-dl can't parse at all skip the gallery-dl attempt entirely;
                        // everything else goes through gallery-dl first since that's the engine with real
                        // gallery/image support, with yt-dlp used afterward as a fallback or a same-post
                        // video supplement (see below) — including TikTok, whose "photo mode" slideshow
                        // posts are real image galleries, not video (see VideoSiteRouter's own doc comment).
                        // Instagram posts/reels start on Instaloader when that setting is on (see
                        // VideoSiteRouter.resolveEngine) — except when this download asked for something
                        // only yt-dlp can do: a trimmed clip or an audio-only extraction. Instaloader just
                        // fetches the original file, so it would silently ignore both.
                        val wantsYtDlpOnlyProcessing = !entity.clipRange.isNullOrBlank() ||
                            (entity.videoQuality ?: GalleryDlPreferences.getVideoQuality(applicationContext).name) == VideoQuality.AUDIO_ONLY.name
                        // A blocked Instagram post: Instaloader alone (DownloadDispatcher refused the rest).
                        val instaloaderOnly = VideoSiteRouter.isInstaloaderOnly(applicationContext, url)
                        val engine = VideoSiteRouter.resolveEngine(applicationContext, url).let {
                            if (it == DownloadEngine.INSTALOADER && wantsYtDlpOnlyProcessing && !instaloaderOnly) VideoSiteRouter.classify(url) else it
                        }

                        // The share-picker flow already knows the total (it enumerated the gallery to
                        // render itself) and passes it in up front; everything else — Home screen,
                        // instant share — starts with it unknown. Enumerate once here (gallery-dl sites
                        // only — yt-dlp-routed sites don't have gallery-dl item metadata to enumerate) so
                        // the progress bar can show a real percentage instead of indeterminate, and so we
                        // know up front whether the gallery contains a video worth a yt-dlp supplement
                        // pass afterward. A count exactly at MAX_ITEMS might just be where the listing got
                        // truncated, not the real total, so it's deliberately not trusted in that case.
                        // Mirrors the totalItems DB column for the notification's own progress percent (see
                        // computeProgressPercent below) — set here upfront and again just below once the
                        // gallery-dl listing pass (if any) determines the real count, same two points that
                        // already write it to the DB.
                        val totalItemsRef = AtomicInteger(entity.totalItems)
                        var hasVideoItem = false
                        // Every listed item is a video — see EnginePlan.GalleryDlFirst. Only trusted from a
                        // complete listing (under MAX_ITEMS), so a truncated one can't hide an image.
                        var onlyVideos = false
                        // The listing is only a helper (item count, video check), so it gets LISTING_CAP_MS
                        // before the download goes ahead without it. On Reddit gallery-dl's shared client ID
                        // can be rate-limited, and gallery-dl then sleeps silently until the limit resets —
                        // 6 minutes seen live (2026-10-06), with the queue card showing nothing. Cancelling
                        // kills the Python job (PythonRuntime.run).
                        var listingTimedOut = false
                        // Engines switched on, and their order (Settings › Updates and engines).
                        val engineChoice = EngineChoice.load(applicationContext)
                        // Pictures alongside videos — so a yt-dlp-first order still hands them to gallery-dl.
                        var hasImageItem = false
                        // Listing runs whenever itemFilter is null, NOT only when totalItems isn't known
                        // yet — those are two separate concerns that used to share one gate. totalItems
                        // already being known (a resumed/retried download whose first attempt already
                        // wrote it) is a reason to skip *re-writing* it, but it says nothing about
                        // whether hasVideoItem was ever actually determined; hasVideoItem itself is never
                        // persisted, so without this every resume of a paused/interrupted download
                        // silently defaulted it back to false — on a host outside
                        // VideoSiteRouter.alwaysSupplementVideoHosts (Reddit, Twitter/X, ...), that
                        // permanently dropped the yt-dlp video-supplement pass for a mixed post's video on
                        // every subsequent resume, with no error and no trace it had ever been there.
                        // The Configure sheet's engine pick, if any: that engine alone runs (see below).
                        val engineOverride = entity.engineOverride?.let { name -> DownloadEngine.entries.firstOrNull { it.name == name } }
                        val wantsListing = engine == DownloadEngine.GALLERY_DL && entity.itemFilter == null &&
                            engineChoice.isOn(DownloadEngine.GALLERY_DL) && (engineOverride == null || engineOverride == DownloadEngine.GALLERY_DL)
                        // yt-dlp set to go first (Settings › Updates and engines): the listing only decides
                        // whether gallery-dl fetches pictures after it, so it runs alongside yt-dlp rather
                        // than before — a video no longer waits for it (see EnginePlan.YtDlpFirst).
                        val listingAlongside = wantsListing && engineOverride == null &&
                            engineChoice.isOn(DownloadEngine.YT_DLP) && !VideoSiteRouter.isGalleryDlOnly(url) &&
                            !engineChoice.before(DownloadEngine.GALLERY_DL, DownloadEngine.YT_DLP)
                        // What a listing tells the card before the first file: the whole download's size
                        // when every file's is known (its bar by bytes, the count beside it, as an Instagram
                        // carousel's), and its first picture as its cover.
                        val listedWhole = AtomicLong(0)
                        // The sheet looked the selected items' sizes up (a YouTube list gives none): the
                        // whole download's size, as a listing's would be.
                        entity.listedBytes.takeIf { it > 0L }?.let { whole ->
                            com.comfort.app.data.DownloadNotes.setSizedWhole(downloadId, true)
                            dao.setExpectedBytes(downloadId, whole)
                            listedWhole.set(whole)
                        }
                        suspend fun fromListing(listed: List<com.comfort.app.util.GalleryItem>) {
                            if (listed.size in 2 until GalleryDlListing.MAX_ITEMS && listed.all { (it.sizeBytes ?: 0L) > 0L }) {
                                val whole = listed.sumOf { it.sizeBytes ?: 0L }
                                com.comfort.app.data.DownloadNotes.setSizedWhole(downloadId, true)
                                dao.setExpectedBytes(downloadId, whole)
                                listedWhole.set(whole)
                            }
                            if (entity.thumbnailPath.isNullOrBlank()) {
                                listed.firstOrNull { it.url.startsWith("http") && it.filename?.let(VideoSiteRouter::isVideoFilename) != true }?.url?.let { cover ->
                                    coverAlongside(dao, downloadId, cover)
                                }
                            }
                        }
                        if (wantsListing && !listingAlongside) {
                            val listing = withTimeoutOrNull(LISTING_CAP_MS) { GalleryDlListing.listItems(applicationContext, url) }
                            listingTimedOut = listing == null
                            val listed = listing?.items.orEmpty()
                            if (entity.totalItems <= 0 && listed.isNotEmpty() && listed.size < GalleryDlListing.MAX_ITEMS) {
                                dao.setTotalItems(downloadId, listed.size)
                                totalItemsRef.set(listed.size)
                            }
                            fromListing(listed)
                            hasVideoItem = listed.any { item -> item.filename?.let(VideoSiteRouter::isVideoFilename) == true }
                            onlyVideos = listed.isNotEmpty() && listed.size < GalleryDlListing.MAX_ITEMS &&
                                listed.all { item -> item.filename?.let(VideoSiteRouter::isVideoFilename) == true }
                            hasImageItem = listed.any { item -> item.filename?.let(VideoSiteRouter::isVideoFilename) != true }
                        }
                        // Spotify album/playlist links need the same upfront item count a gallery-dl
                        // gallery gets (a track link's own listing is always exactly 1, so this is a
                        // no-op for that case) — spotify_wrapper.py's own download() call below reports
                        // each track's real final file the same way a multi-item gallery-dl download
                        // already does, so this is the only Spotify-specific wiring the multi-item case
                        // actually needs; everything downstream (item counting, progress %) is engine-
                        // agnostic already.
                        if (engine == DownloadEngine.SPOTIFY && entity.totalItems <= 0 && entity.itemFilter == null) {
                            val listed = GalleryDlListing.listItems(applicationContext, url).items
                            if (listed.isNotEmpty() && listed.size < GalleryDlListing.MAX_ITEMS) {
                                dao.setTotalItems(downloadId, listed.size)
                                totalItemsRef.set(listed.size)
                            }
                        }
                        if (isStopped) {
                            // Result.success(), not failure() — this WorkRequest only shares a WorkManager
                            // "queue" name with unrelated downloads to cap concurrency (see
                            // DownloadDispatcher's round-robin slots), not because they depend on each
                            // other. Result.failure() propagates through enqueueUniqueWork's chain and
                            // auto-fails every OTHER download still queued behind this one in the same
                            // slot — without ever running them — permanently freezing them at "waiting to
                            // start" with no error surfaced (reproduced live). Our own DB status column is
                            // the real source of truth for this download's outcome; WorkManager's Result
                            // only needs to say "done, move on to the next queued item".
                            requeueIfStillRunning(dao, downloadId)
                            DownloadNotifications.cancel(applicationContext, downloadId)
                            return@withContext Result.success()
                        }

                        // Normalized into a private per-download temp copy — NOT rewritten in place on the
                        // real cookies.txt, which this used to do. cookies.txt is shared by every
                        // concurrently running download (see DownloadDispatcher's round-robin queues), and
                        // an in-place read-then-write with no locking around it is a genuine TOCTOU race:
                        // reproduced live as the real cookies.txt getting reduced to 0 bytes — permanently,
                        // no way to recover the content — after enough concurrent downloads hit this same
                        // line close together (one worker's writeText() truncating the file out from under
                        // another worker's concurrent readText()). A private copy per worker sidesteps the
                        // shared-mutable-file problem entirely instead of trying to lock around it.
                        val cookiesPath = CookieStore.file(applicationContext)
                        // length() > 0, not just exists() — an empty cookies.txt (reproduced live: a
                        // corrupted 0-byte file, from the very race this normalization step used to cause)
                        // still "exists" but gallery-dl/yt-dlp both hard-reject it as not looking like a
                        // real Netscape cookies file, which used to fail every download outright even
                        // though a *missing* cookies file downloads just fine anonymously. Treating "empty"
                        // the same as "absent" means a bad cookies file degrades to normal anonymous
                        // behavior instead of breaking every download regardless of whether that particular
                        // site even needs cookies.
                        val savedCookies = if (cookiesPath.exists() && cookiesPath.length() > 0) {
                            GalleryDlPreferences.filterCookiesByDisabledDomains(
                                cookiesPath.readText().replace("\r\n", "\n"),
                                GalleryDlPreferences.getDisabledCookieDomains(applicationContext),
                            )
                        } else null
                        val browserExtracted = extractInstagramBrowserMedia(dao, downloadId, url, entity, engineOverride)
                        if (browserExtracted == null && VideoSiteRouter.isBrowserOnly(applicationContext, url)) {
                            throw java.io.IOException("Background browser found no media and other engines are blocked for instagram.com")
                        }
                        browserCookieKey = browserExtracted?.primaryUrl
                        val effectiveUrl = browserExtracted?.primaryUrl ?: url
                        val effectiveEntity = applyBrowserExtractedEntity(
                            url, entity, browserExtracted,
                            canUpdateTitle = isPlaceholderTitle(entity.title, url),
                            updateTitle = ::updateTitle,
                        )

                        // A file caught in the in-app browser: the browser's cookies for it, for this
                        // download alone (BrowserCookies), never the cookie list's. Downloads queued
                        // from a private browser tab never load normal Settings cookies.
                        val resolvedCookies = com.comfort.app.data.BrowserCookies.resolveForDownload(
                            applicationContext, effectiveUrl, savedCookies,
                        )
                        privateBrowserSession = resolvedCookies.isPrivateSession
                        val normalizedCookiesPath = resolvedCookies.cookiesTxt?.let { text ->
                            // Always this download's own copy, filtered or not: the engines write their
                            // cookie jar back to the file they were given when they finish (yt-dlp with a
                            // plain truncating open), so handing every run the shared cookies.txt let one
                            // run empty it while another was reading it — the same 0-byte loss as above,
                            // only when no site was switched off (the default).
                            File(applicationContext.cacheDir, "cookies-normalized-$downloadId.txt").apply { writeText(text) }
                        }

                        // gallery-dl needs a real filesystem path to write to; stage downloads here,
                        // then move each finished file into the public gallery via MediaStore so it's
                        // actually visible in the Photos/Gallery app instead of stuck in private storage.
                        val stagingDir = File(applicationContext.cacheDir, "gallery-dl-staging/$downloadId").apply { mkdirs() }
                        // Not started on a full phone: it would fail part-way with a half-written file and
                        // an engine's I/O error instead of saying why (the error lands in the catch below).
                        StorageCheck.shortfall(stagingDir, entity.expectedBytes)?.let { free ->
                            throw java.io.IOException(applicationContext.getString(
                                R.string.not_enough_space_x_free, android.text.format.Formatter.formatShortFileSize(applicationContext, free),
                            ))
                        }

                        // Each file's place in the download (SavedFile.position), apart from savedCount:
                        // that goes down when a save fails, so a later file took the same place, and a file
                        // a retry fetched went last. Places an earlier run left empty (files it couldn't
                        // save) are filled first, in the engine's order: the retried file goes back where
                        // it was.
                        val usedPositions = dao.savedFilePositions(downloadId).toSet()
                        // The placeholder title set at enqueue time (see DownloadDispatcher) always starts
                        // this way — used below to tell "still showing the placeholder" apart from "the
                        // user already renamed this" so a real poster/caption title only ever replaces the
                        // former, never clobbers a deliberate rename.
                        val hasPlaceholderTitle = isPlaceholderTitle(entity.title, url)
                        // forceStart is startNow()'s own marker for "the user explicitly jumped
                        // this past the schedule window" (see DownloadDispatcher.startNow/repairIfJobDead).
                        // Without this, the periodic check below would pause a Start-Now'd download within
                        // its first minute anyway the instant the window happens to already be closed —
                        // silently undoing the very override the user just tapped. Snapshotted once from the
                        // entity fetched at the top of doWork(), not re-read live, so this exemption covers
                        // this entire run exactly like the initial forceImmediate skip already did.
                        // A start time the user set ("Start at…") is the same explicit override; a random
                        // start time (ownStartTime above) is not.
                        val startedViaStartNow = entity.forceStart || ownStartTime

                        val run = DownloadRunContext(
                            applicationContext = applicationContext,
                            downloadId = downloadId,
                            url = url,
                            dao = dao,
                            entity = entity,
                            stagingDir = stagingDir,
                            engine = engine,
                            isPrivate = isPrivate,
                            incognito = incognito,
                            overrideTitle = overrideTitle,
                            overrideArtist = overrideArtist,
                            startTime = startTime,
                            liveRun = liveRun,
                            liveTitle = liveTitle,
                            totalItemsRef = totalItemsRef,
                            listedWhole = listedWhole,
                            itemOwnSettings = itemOwnSettings,
                            passGif = passGif,
                            slideOfFile = slideOfFile,
                            hasPlaceholderTitle = hasPlaceholderTitle,
                            startedViaStartNow = startedViaStartNow,
                            usedPositions = usedPositions,
                        )
                        startSongLookups(run)

                        val cookiesArg = normalizedCookiesPath?.absolutePath ?: ""
                        val commands = runDownloadEngines(
                            run = run,
                            effectiveUrl = effectiveUrl,
                            effectiveEntity = effectiveEntity,
                            cookiesArg = cookiesArg,
                            browserExtracted = browserExtracted,
                            instaloaderOnly = instaloaderOnly,
                            engineOverride = engineOverride,
                            engineChoice = engineChoice,
                            hasVideoItem = hasVideoItem,
                            onlyVideos = onlyVideos,
                            listingTimedOut = listingTimedOut,
                            hasImageItem = hasImageItem,
                            listingAlongside = listingAlongside,
                            fromListing = ::fromListing,
                        )

                        if (!isStopped) {
                            sweepStagingLeftovers(run)
                        }
                        // The chapter's pages as one .cbz (the rest of what was held saved as usual).
                        if (run.comicMode && !isStopped) {
                            withContext(NonCancellable) { packComic(run) }
                        }

                        if (!isStopped) {
                            sweepSidecarFiles(run, commands)
                        }

                        // Superseded, not just stopped: some other reschedule already moved this row onto a
                        // *new* WorkManager job before this one's own cancellation was actually observed —
                        // suspendForSchedule() (called from this same actualCallback above when the
                        // schedule window closes mid-download) cancels this worker's own job and writes a
                        // fresh workRequestId + SCHEDULED status, but that cancellation is only "noticed at
                        // its own next suspension point" (see its call site's doc comment above), not
                        // synchronous. If gallery-dl/yt-dlp finishes its last file in that exact window,
                        // execution reaches here with isStopped still false, and without this check the
                        // code below would overwrite the newer job's SCHEDULED status with FINISHED/ERRORED
                        // — while that newer job is still separately armed to run this same download again
                        // later, sometimes flipping an already-finished download back to ERRORED once it
                        // finds nothing new via the download-archive. Comparing this worker's own [id]
                        // against the row's current workRequestId is a general check, not specific to the
                        // schedule case — it's true for a plain pause/cancel racing the same way too.
                        if (isStopped || dao.getById(downloadId)?.workRequestId != id.toString()) {
                            // Defensive fallback only now — a genuine Pause/Cancel mid-download normally
                            // throws CancellationException straight out of plan.execute() these
                            // days (PythonRuntime kills the subprocess the moment this coroutine's Job is
                            // cancelled, which is what isStopped flipping true actually means; see its own
                            // doc comment), caught by the outer catch block below instead of reaching here.
                            // Leave whatever status pauseDownload()/cancelDownload()/suspendForSchedule()
                            // already set instead of overwriting it either way.
                            // Result.success() — see the isStopped branch above for why.
                            // The staging dir is kept: its partial files are what the next run resumes.
                            requeueIfStillRunning(dao, downloadId)
                            DownloadNotifications.cancel(applicationContext, downloadId)
                            return@withContext Result.success()
                        }

                        // The network went away during the run and the engines gave up on what was left
                        // (gallery-dl stops retrying after ~10 s): that's the connection, not the link, so
                        // back to waiting for it rather than failed or "some couldn't be downloaded". The
                        // staging folder stays, so the next run picks up where this one stopped.
                        if (run.networkInterrupted.get() && (run.savedCount.get() == 0 || run.lastErrorLine.get() != null) &&
                            run.networkWaitRequested.compareAndSet(false, true)
                        ) {
                            DownloadLog.line(applicationContext, downloadId, "the network dropped during the download: waiting for it to try again")
                            DownloadDispatcher.waitForNetwork(applicationContext, downloadId)
                            return@withContext Result.success()
                        }

                        // Nothing saved is a failure: its partial files (a big video's .part) follow Settings'
                        // "delete leftover on failure", like the other failure path below, so with it off a
                        // Retry resumes instead of starting over. Always deleted after a success.
                        if (run.savedCount.get() > 0 || GalleryDlPreferences.isDeleteLeftoverOnFailure(applicationContext)) {
                            stagingDir.deleteRecursively()
                        }

                        if (run.savedCount.get() == 0) {
                            // Neither engine found anything to save. Previously this silently reported
                            // FINISHED with 0 items regardless — a real error now, since there's a genuine
                            // reason to show the user (unsupported link, blocked request, nothing there).
                            // Sanitized the same way GalleryDlListing's own error messages are — reproduced
                            // live a second time here: a real download attempt (not just the listing/
                            // preview step) can also surface gallery-dl's raw HTML/CSS-blob exception text
                            // verbatim as its "error", which used to show up unfiltered in this terminal
                            // failure notification and toast.
                            val errorMsg = if (run.enginesCouldntStart.get()) {
                                applicationContext.getString(R.string.engines_couldnt_start)
                            } else {
                                val explained = GalleryDlListing.sanitizeErrorMessage(run.lastErrorLine.get() ?: applicationContext.getString(R.string.no_downloadable_content_found_at_this), applicationContext.resources)
                                    ?: applicationContext.getString(R.string.no_downloadable_content_found_at_this)
                                // A site that said "too many requests" is why, over what the engines then
                                // failed on, unless that names something more specific (private, DRM…).
                                val limited = run.siteLimited.get()
                                val vague = setOf(
                                    R.string.engine_error_no_media, R.string.engine_error_network, R.string.engine_error_rate_limited,
                                    R.string.engine_error_forbidden, R.string.engine_error_unavailable, R.string.no_downloadable_content_found_at_this,
                                    R.string.no_content_found_at_this_link_2, R.string.listing_no_usable_response,
                                ).map { applicationContext.getString(it) }
                                when {
                                    limited == null || explained !in vague -> explained
                                    limited.isNotEmpty() -> applicationContext.getString(R.string.engine_error_rate_limited_until, limited)
                                    else -> applicationContext.getString(R.string.engine_error_rate_limited)
                                }
                            }
                            dao.updateError(downloadId, DownloadStatus.ERRORED, errorMsg)
                            DownloadLog.line(applicationContext, downloadId, "failed: $errorMsg")
                            dao.setErrorDetails(downloadId, run.errorDetailsJson())
                            DownloadNotifications.notifyFailed(applicationContext, downloadId, liveTitle.get(), errorMsg)
                            DownloadDispatcher.forgetLock(downloadId)
                            // Result.success(), not failure() — see the isStopped branch above for why:
                            // this download's own ERRORED status is already recorded in our DB; returning
                            // failure() here would additionally auto-kill every other download still
                            // queued behind this one in the same WorkManager concurrency slot.
                            return@withContext Result.success()
                        }

                        // Some of it saved, some of it failed: a carousel whose later items errored, a
                        // playlist with tracks that wouldn't download. It still finishes (what's saved stays
                        // in the Library), but marked: the missing count is kept as the row's errorMessage and
                        // the Library offers to fetch just those (this download's archives skip what's saved).
                        // Only with a real error: fewer files than listed items alone can be one file holding
                        // several items. A later complete run clears the mark.
                        val totalItems = totalItemsRef.get()
                        // A file that couldn't be saved is missing too, whatever the engines said. Its id
                        // is in the engines' archives (they downloaded it), which would make a retry skip
                        // it: they go, and the files already saved are kept from a second copy by
                        // downloaded_files.
                        val unsaved = run.saveFailures.size
                        if (unsaved > 0) {
                            java.io.File(applicationContext.filesDir, "archives/$downloadId.sqlite3").delete()
                            java.io.File(applicationContext.filesDir, "archives/$downloadId.ytdlp.txt").delete()
                            java.io.File(applicationContext.filesDir, "archives/$downloadId.instaloader.txt").delete()
                        }
                        val missingItems = maxOf(
                            if (run.lastErrorLine.get() != null && totalItems > run.savedCount.get()) totalItems - run.savedCount.get() else 0,
                            unsaved,
                        )
                        val incompleteMessage = if (missingItems > 0) {
                            val outOf = maxOf(totalItems, run.savedCount.get() + missingItems)
                            applicationContext.resources.getQuantityString(R.plurals.items_couldnt_be_downloaded, missingItems, missingItems, outOf)
                        } else null
                        DownloadLog.line(applicationContext, downloadId, "finished: ${run.savedCount.get()} saved" + (incompleteMessage?.let { ", $it" } ?: ""))
                        val finishedEntity = dao.getById(downloadId)
                        if (!isPrivate && !entity.incognito &&
                            finishedEntity?.overrideTitle.isNullOrBlank() &&
                            com.comfort.app.data.GalleryDlPreferences.isAutoTranslateTitles(applicationContext)
                        ) {
                            val currentTitle = liveTitle.get().ifBlank { finishedEntity?.title.orEmpty() }
                            if (currentTitle.isNotBlank() && !currentTitle.startsWith("http://") && !currentTitle.startsWith("https://")) {
                                runCatching {
                                    com.comfort.app.util.PostTranslator.translateIfForeign(currentTitle, context = applicationContext)
                                }.getOrNull()?.let { translated ->
                                    dao.setTranslatedTitle(downloadId, translated, currentTitle)
                                    liveTitle.set(translated)
                                }
                            }
                        }
                        val finalThumbnail = finishedEntity?.thumbnailPath
                        val finalMediaUri = finishedEntity?.mediaUri ?: finalThumbnail
                        DownloadNotifications.notifyFinished(
                            applicationContext, downloadId, liveTitle.get(), run.savedCount.get(), finalThumbnail, missingItems,
                            notes = synchronized(run.extraNotes) { run.extraNotes.toList() },
                            mediaUri = finalMediaUri,
                        )
                        // Never for a private download: its files are only reachable through its row.
                        if (entity.incognito && !isPrivate) {
                            // Imported from YTDLnis's own Incognito setting (see
                            // GalleryDlPreferences.isIncognitoDefault's doc comment): the real file is
                            // already saved to the gallery/Downloads folder by this point (savedCount > 0
                            // is what got here at all) — only the app's own record of the download ever
                            // having happened is removed: the row, and with it what DownloadDispatcher.
                            // deleteDownload also clears (the files' names and saved Uris, the engines'
                            // archives of item ids). Only the row went before, the rest stayed for good.
                            // (Not the shared app log: Settings › Advanced › Logs clears that.)
                            java.io.File(applicationContext.filesDir, "archives/$downloadId.sqlite3").delete()
                            java.io.File(applicationContext.filesDir, "archives/$downloadId.ytdlp.txt").delete()
                            java.io.File(applicationContext.filesDir, "archives/$downloadId.instaloader.txt").delete()
                            dao.clearDownloadedFileRecords(downloadId)
                            dao.clearSavedFiles(downloadId)
                            dao.delete(downloadId)
                        } else {
                            dao.markFinished(downloadId, incompleteMessage)
                            dao.setErrorDetails(downloadId, if (incompleteMessage != null) run.errorDetailsJson() else null)
                        }
                        DownloadDispatcher.forgetLock(downloadId)
                        Result.success()
                    } catch (e: CancellationException) {
                        // A paused/cancelled download: leave whatever status pauseDownload()/cancelDownload()
                        // already set instead of overwriting it with an error. Stopped by the system instead
                        // (battery saver, a constraint change), it's still RUNNING — put it back to waiting.
                        DownloadLog.line(applicationContext, downloadId, "stopped (paused, cancelled or by the system)")
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                            requeueIfStillRunning(dao, downloadId)
                            if (dao.getById(downloadId)?.status == DownloadStatus.CANCELLED) {
                                DownloadDispatcher.promoteCancelledIfPartial(applicationContext, dao, downloadId)
                                DownloadDispatcher.withStagingLock(downloadId) {
                                    runCatching { File(applicationContext.cacheDir, "gallery-dl-staging/$downloadId").deleteRecursively() }
                                }
                            }
                            DownloadNotifications.cancel(applicationContext, downloadId)
                        }
                        // Whatever stopped it, have the queue checked for a download left waiting without a
                        // live job (debounced, so a burst of these is one check).
                        DownloadDispatcher.requestQueueRepair(applicationContext)
                        throw e
                    } catch (e: Exception) {
                        // Result.success() in both branches below, not failure() — same reasoning as the
                        // isStopped/savedCount==0 branches above: this download's outcome is already
                        // recorded in our own DB (or intentionally left alone, for the isStopped case), and
                        // failure() would cascade to kill every other download sharing this WorkManager
                        // concurrency slot without ever running them.
                        if (isStopped) {
                            requeueIfStillRunning(dao, downloadId)
                            DownloadNotifications.cancel(applicationContext, downloadId)
                            Result.success()
                        } else {
                            val sanitized = e.localizedMessage?.let { GalleryDlListing.sanitizeErrorMessage(it, applicationContext.resources) }
                            // The whole exception here, not just its message: this is the app failing,
                            // and the stack is what says where.
                            DownloadLog.line(applicationContext, downloadId, "failed in the app: ${android.util.Log.getStackTraceString(e)}")
                            dao.updateError(downloadId, DownloadStatus.ERRORED, sanitized)
                            // Not an engine's error (the app itself failed), and the per-engine record is out
                            // of scope here: clear any older details so the sheet shows this message.
                            dao.setErrorDetails(downloadId, null)
                            DownloadNotifications.notifyFailed(applicationContext, downloadId, liveTitle.get(), sanitized)
                            // Imported from YTDLnis's own "Cleanup leftover downloads" setting — a genuine
                            // failure here (like the savedCount==0 branch above, which follows the same setting) leaves
                            // whatever partial fragments/staging files exist untouched by default, so this
                            // is the one real place leftover files actually accumulate. Deleting them is
                            // still the default (matches every prior release's behavior); off lets a user
                            // inspect or manually resume a failed download's partial files instead.
                            if (GalleryDlPreferences.isDeleteLeftoverOnFailure(applicationContext)) {
                                // stagingDir itself is out of scope here (declared inside the try block
                                // above) — reconstructed the same way DownloadDispatcher's own
                                // deleteStagingDir() does, from the one thing both always agree on: this
                                // download's id.
                                runCatching {
                                    File(applicationContext.cacheDir, "gallery-dl-staging/$downloadId").deleteRecursively()
                                }
                            }
                            DownloadDispatcher.forgetLock(downloadId)
                            Result.success()
                        }
                    }
                }
            } finally {
                if (gateAcquired.compareAndSet(true, false)) {
                    DownloadConcurrencyGate.release(downloadId, gateLane, owner = this@DownloadWorker)
                }
            }
        } finally {
            if (pacing != null && pacingClaimed.compareAndSet(true, false)) PacingGate.release(applicationContext, pacing, this@DownloadWorker)
            com.comfort.app.data.LiveProgress.end(liveRun)
            com.comfort.app.data.DownloadNotes.clear(downloadId)
            com.comfort.app.data.DownloadNotes.clearItem(downloadId)
            if (foregroundStarted.compareAndSet(true, false)) {
                DownloadNotifications.markForegroundStopped(applicationContext)
            }
            // Matches the temp file created above for the cookies-normalization fix — cleaned up
            // unconditionally here (success, failure, or cancellation) rather than only on the
            // success path, same reasoning as markForegroundStopped needing its own finally.
            prefetchScope.cancel()
            musicTagsCache?.let { f ->
                runCatching { f.delete() }
                runCatching { File(f.parentFile, "${f.name}.cover").delete() }
            }
            lyricsCache?.let { runCatching { it.delete() } }
            songPreps.values.forEach { prep ->
                runCatching { prep.tagsCache.delete() }
                runCatching { File(prep.tagsCache.parentFile, "${prep.tagsCache.name}.cover").delete() }
                runCatching { prep.lyricsCache.delete() }
            }
            songPreps.clear()
            File(applicationContext.cacheDir, "cookies-normalized-$downloadId.txt").delete()
            browserCookieKey?.takeIf { it != url }?.let { com.comfort.app.data.BrowserCookies.forget(applicationContext, it) }
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                val finalStatus = runCatching { dao.getById(downloadId)?.status }.getOrNull()
                // A random start time is used up once its download is over (finished, failed,
                // cancelled); one sent back to wait keeps the mark until suspendForSchedule clears it.
                if (pacing != null && finalStatus in com.comfort.app.data.DispatchTiming.FINISHED_STATUSES) {
                    com.comfort.app.data.RandomGaps.unmarkRandomStart(applicationContext, downloadId)
                }
                // A caught file's browser cookies: kept while it may run again, gone once it's done.
                // Private-tab cookies are deleted immediately when the download finishes, fails, or is cancelled.
                if (finalStatus == com.comfort.app.data.DownloadStatus.FINISHED) {
                    com.comfort.app.data.BrowserCookies.forget(applicationContext, url)
                } else if (privateBrowserSession && finalStatus in com.comfort.app.data.DispatchTiming.FINISHED_STATUSES) {
                    com.comfort.app.data.BrowserCookies.forgetPrivate(applicationContext, url)
                }
                DownloadDispatcher.syncScheduleAlarmsAndWatchdog(applicationContext)
            }
        }
    }
}
