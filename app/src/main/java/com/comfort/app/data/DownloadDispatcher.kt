package com.comfort.app.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.comfort.app.worker.DownloadNotifications
import com.comfort.app.worker.DownloadWorker
import com.comfort.app.worker.QueueWatchdogWorker
import com.comfort.app.worker.ScheduleAlarmReceiver
import com.comfort.app.worker.StagingCleanupWorker
import java.io.File
import java.util.Calendar
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import androidx.room.withTransaction
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** [DownloadDispatcher.enqueueDownload]'s outcome — most callers only ever want [id] (both
 * branches carry one, so `.id` works regardless), but the share sheet specifically needs to tell
 * the two apart to show its own duplicate-detected Snackbar only when [Duplicate] comes back. */
sealed class EnqueueResult(val id: String) {
    /** [startsAt]: when it will start, if not right away (the schedule window, or its own "Start
     * at…"); [paused]: Pause all is on, so it waits for Resume; [waitsFor]: what else it waits for
     * (Wi-Fi, a connection, its turn behind downloads already going), at the time it was added. */
    class Started(id: String, val startsAt: Long? = null, val paused: Boolean = false, val waitsFor: Wait? = null) : EnqueueResult(id)
    /** [inQueue]: the earlier download is still queued or going, not finished. */
    class Duplicate(id: String, val inQueue: Boolean = false) : EnqueueResult(id)
    /** Couldn't be queued (the database or WorkManager threw): nothing was started. */
    class Failed(val error: Throwable) : EnqueueResult("")
    /** [site] is blocked (Settings › Sites, a site's ⋮ › Block): nothing was started. */
    class Blocked(val site: String) : EnqueueResult("")

    enum class Wait { WIFI, CONNECTION, TURN }
}

/** Enqueue logic shared between the in-app ViewModel and the instant-share path (which runs
 * outside any Compose/ViewModel lifecycle, straight from the Activity handling a share intent). */
object DownloadDispatcher {
    // Round-robin slot for spreading downloads across N unique WorkManager queues, which is
    // how concurrency is controlled: each queue runs its jobs sequentially, so N queues == N
    // downloads in flight at once. (True process-level concurrency via WorkManager's own
    // work-multiprocess library was attempted and reverted — see conversation history: it hit a
    // reproducible "Tried to marshall a Parcel that contains objects" crash inside its own
    // internals that couldn't be resolved from app code. This N-queue split now really does mean
    // N genuinely concurrent downloads, since PythonRuntime runs each one as its own real OS
    // subprocess — gallery-dl/yt-dlp calls used to all be serialized through one shared embedded
    // interpreter (PythonEngineLock, since removed) regardless of how many queues this spread
    // them across.)

    // Serializes cancel+enqueue for a given download id. Without this, two callers racing for the
    // same id (e.g. rescheduleQueuedDownloads() firing twice from a quick double-toggle, or
    // resumeAll() overlapping a retry) can both read the same stale workRequestId, both cancel it
    // harmlessly, then both submit a brand new WorkRequest — landing in two different round-robin
    // queue slots, so neither replaces the other and gallery-dl ends up running the same download
    // twice concurrently. Confirmed happening in the wild via logcat before this fix.
    private val locks = ConcurrentHashMap<String, Mutex>()
    private suspend fun <T> withDownloadLock(id: String, block: suspend () -> T): T =
        // Kotlin's getOrPut() extension on ConcurrentHashMap is NOT atomic (separate get()+put()),
        // so two concurrent first-time calls for the same id could each create and lock their own
        // separate Mutex instance, running unsynchronized — silently defeating this whole guard.
        // computeIfAbsent() is the JDK's real atomic check-and-set.
        locks.computeIfAbsent(id) { Mutex() }.withLock { block() }

    /** [withDownloadLock] for many downloads at once — a bulk action holds all of them for its one
     * pass. Taken in sorted id order, so two bulk actions over overlapping downloads can't each
     * hold one the other is waiting for. */
    private suspend fun <T> withDownloadLocks(ids: Collection<String>, block: suspend () -> T): T {
        val mutexes = ids.distinct().sorted().map { id -> locks.computeIfAbsent(id) { Mutex() } }
        var held = 0
        try {
            mutexes.forEach { it.lock(); held++ }
            return block()
        } finally {
            for (i in held - 1 downTo 0) mutexes[i].unlock()
        }
    }

    /** Drops a download's entry from [locks] once it can no longer be enqueued/paused/cancelled
     * again — a row that's been deleted, or that reached a terminal FINISHED/ERRORED state.
     * Every download id otherwise lives in that map forever (it's only ever added to, never
     * removed), permanently retaining a String + Mutex per download the app has ever run. Called
     * outside of [withDownloadLock] itself, so there's a theoretically possible sliver of a race
     * with a call that's just about to computeIfAbsent() the same id (it would get a fresh, already
     * unlocked Mutex slightly early) — harmless here since this only ever runs once an id is truly
     * done, and the fresh Mutex still serializes whatever comes next correctly either way. */
    fun forgetLock(id: String) {
        locks.remove(id)
        stagingLocks.remove(id)
    }

    private val stagingLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()

    /** Held while a download's finished files are copied out of its staging dir into the gallery
     * (DownloadWorker's saveHeldFiles), and taken before that dir is deleted: a cancel used to
     * delete it mid-copy, leaving a cut-off file in the gallery. A cancel that comes first just
     * means nothing more is saved. Its own lock, not [withDownloadLock]: a cancel holds that one
     * while it waits for the worker's job to be cancelled. */
    suspend fun <T> withStagingLock(id: String, block: suspend () -> T): T =
        stagingLocks.computeIfAbsent(id) { Mutex() }.withLock { block() }

    /** Cancels one download's job, then has the queue checked for downloads that lost theirs.
     *
     * Downloads used to wait in WorkManager lanes (chains), where cancelling a job that other jobs
     * were chained after cancelled all of those too — then the next download added to that lane
     * found cancelled jobs, and APPEND_OR_REPLACE deleted the whole chain. Their rows stayed
     * QUEUED pointing at nothing, forever: deleting 2 queued downloads in a burst of ~200 left 121
     * stuck (found live, 2026-09-23). Each download has its own job now (see [enqueueWork]), but this
     * still waits for the cancellation to actually land, then
     * asks for [repairOrphanedQueue] — asynchronously, since callers hold [withDownloadLock] and
     * the repair re-enqueues through it, and debounced, so a burst of cancels repairs once. */
    private suspend fun cancelWorkManagerJob(context: Context, workRequestId: String?) {
        if (cancelWorkManagerJobs(context, listOf(workRequestId)) > 0) requestQueueRepair(context)
    }

    /** Cancels the given jobs and waits for the cancellations to land; returns how many there were.
     * Submitted all at once and only then waited on: WorkManager runs its operations one after
     * another in submission order, so a bulk action doesn't wait out each cancel before asking for
     * the next (that wait was most of the ~35 ms per download that made Retry All on 100 downloads
     * take seconds). */
    private suspend fun cancelWorkManagerJobs(context: Context, workRequestIds: List<String?>): Int {
        val workManager = WorkManager.getInstance(context)
        val operations = workRequestIds.mapNotNull { workRequestId ->
            workRequestId?.let { runCatching { UUID.fromString(it) }.getOrNull() }?.let { workManager.cancelWorkById(it) }
        }
        awaitOperations(operations)
        return operations.size
    }

    private suspend fun awaitOperations(operations: List<androidx.work.Operation>) {
        if (operations.isEmpty()) return
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            operations.forEach { runCatching { it.result.get(5, TimeUnit.SECONDS) } }
        }
    }

    private val repairScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private var pendingRepair: kotlinx.coroutines.Job? = null
    private var pendingDueDispatch: kotlinx.coroutines.Job? = null

    /** Triggers [dispatchDueScheduledDownloads] asynchronously (debounced) so a worker waking
     * inside a newly opened schedule window releases peer due SCHEDULED rows with fresh zero-delay
     * WorkRequests rather than flipping them to QUEUED under stale Doze-deferred jobs. */
    @Synchronized
    fun requestDueScheduledDispatch(context: Context) {
        val appContext = context.applicationContext
        if (pendingDueDispatch?.isActive == true) return
        pendingDueDispatch = repairScope.launch {
            try {
                dispatchDueScheduledDownloads(appContext)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.e("DownloadDispatcher", "Due scheduled dispatch failed", e)
            }
        }
    }

    /** [repairOrphanedQueue] shortly after the last of a burst of calls. Also called by a
     * DownloadWorker that was cancelled or stopped, so a download left QUEUED/SCHEDULED without a
     * live job is started again right away rather than at the next app start. */
    @Synchronized
    fun requestQueueRepair(context: Context) {
        val appContext = context.applicationContext
        pendingRepair?.cancel()
        pendingRepair = repairScope.launch {
            try {
                kotlinx.coroutines.delay(QUEUE_REPAIR_DEBOUNCE_MS)
                repairOrphanedQueue(appContext)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.e("DownloadDispatcher", "Queue repair failed", e)
            }
        }
    }

    private const val QUEUE_REPAIR_DEBOUNCE_MS = 600L


    /** A download that's running or waiting to: during Pause All, only one the user resumed. */
    private val ACTIVE_STATUSES = setOf(DownloadStatus.RUNNING, DownloadStatus.QUEUED, DownloadStatus.SCHEDULED)
    private val PAUSABLE_STATUSES = listOf(DownloadStatus.RUNNING, DownloadStatus.QUEUED, DownloadStatus.SCHEDULED)
    private val CANCELLABLE_STATUSES = PAUSABLE_STATUSES + DownloadStatus.PAUSED

    /** DownloadWorker's own staging area for [id] (`cacheDir/gallery-dl-staging/<id>/`) — where a
     * download's files sit while in progress before each one gets copied out to the real gallery/
     * custom folder (see MediaStoreHelper.saveMediaToGallery(), called per-item as it completes).
     * Deliberately left alone by a plain pause: it's what lets a later Resume continue an
     * in-progress file instead of restarting it, and gallery-dl/yt-dlp's own download-archive
     * tracking depends on it too. Only [cancelDownload]/[deleteDownload] — genuinely final actions,
     * not "pick this back up later" — actually clear it. */
    private fun deleteStagingDir(context: Context, id: String) {
        if (!isPathSafeId(id)) return
        File(context.cacheDir, "gallery-dl-staging/$id").deleteRecursively()
    }

    /** Whether [id] is one name, safe to put in a path: a download id is a UUID, but one restored
     * from an old or crafted backup could be "../..", and its folders were deleted recursively. */
    internal fun isPathSafeId(id: String): Boolean =
        id.isNotBlank() && id != "." && id != ".." && '/' !in id && '\\' !in id && '\u0000' !in id

    /** True if [url] (and, for SharePickerScreen's own multi-item picker, this exact [itemFilter]
     * selection — see findActiveOrFinishedByUrl's own doc comment for why that matters, not just
     * url) would currently be treated as a duplicate by [enqueueDownload] — "Prevent duplicate
     * downloads" is on AND a matching active/finished download already exists. Screens that show
     * a real "Download" button before actually enqueuing (DownloadPreviewSheet, ShareActivity's
     * LoadingSheet, SharePickerScreen) call this ahead of time to relabel it "Redownload" instead
     * of enqueuing first and finding out only via EnqueueResult.Duplicate afterward — replaces the
     * old flow where a duplicate was only discovered post-hoc, surfaced through a Snackbar with
     * its own separate "Redownload" action to confirm. Once the button itself already says
     * "Redownload," tapping it is the confirmation; callers pass forceDuplicate = true straight
     * through rather than needing a second confirmation step here. */
    suspend fun isDuplicate(context: Context, url: String, itemFilter: String? = null): Boolean {
        val trimmedUrl = url.trim()
        if (trimmedUrl.isBlank()) return false
        if (!GalleryDlPreferences.isPreventDuplicateDownloads(context)) return false
        return findExisting(context, AppDatabase.getDatabase(context).downloadDao(), trimmedUrl, itemFilter) != null
    }

    /** Whether [url] was downloaded already (finished, not just queued or running): Home's
     * Download button turns into "Redownload?". Whatever "Prevent duplicate downloads" says: it
     * only tells, and its tap downloads either way (forced past the check when that's on). */
    suspend fun isDownloaded(context: Context, url: String): Boolean {
        val trimmedUrl = url.trim()
        if (trimmedUrl.isBlank()) return false
        // A Reddit share link not followed yet: looked up online first (the button turns a moment later).
        ShareLinks.learnNow(context, trimmedUrl)
        return findExisting(context, AppDatabase.getDatabase(context).downloadDao(), trimmedUrl, null)?.status == DownloadStatus.FINISHED
    }

    /** The active or finished download of [url] — by [UrlKey], so the same link shared again with
     * a different tracking token (X's "?a=…&s=09") is still found, and a Reddit post by where its
     * share links are known to lead ([ShareLinks.known]). Never goes online: it answers at once. */
    private suspend fun findExisting(context: Context, dao: DownloadDao, url: String, itemFilter: String?, excludeId: String? = null): DownloadEntity? {
        val allowPrivate = PrivateVault.unlocked.value
        val matches: (DownloadEntity) -> Boolean = { it.id != excludeId && (allowPrivate || !it.isPrivate) }
        val key = UrlKey.of(url)
        dao.findActiveOrFinishedByUrlKey(key, itemFilter).firstOrNull(matches)?.let { return it }
        val postKey = (if (ShareLinks.isShareLink(url)) ShareLinks.known(context, url) else key) ?: return null
        if (!postKey.startsWith(ShareLinks.REDDIT_POST)) return null
        if (postKey != key) {
            // A share link: the post's own link, saved earlier.
            dao.findActiveOrFinishedByUrlKey(postKey, itemFilter)
                .firstOrNull(matches)?.let { return it }
        }
        // Another share of the same post, among those whose post is known.
        return dao.findActiveOrFinishedLike(ShareLinks.LIKE_PATTERN, itemFilter).firstOrNull { saved ->
            matches(saved) && UrlKey.of(saved.url) != key && ShareLinks.known(context, saved.url) == postKey
        }
    }

    suspend fun enqueueDownload(
        context: Context,
        url: String,
        title: String,
        itemFilter: String? = null,
        totalItems: Int = 0,
        videoQuality: VideoQuality? = null,
        clipRange: String? = null,
        extraCommands: String? = null,
        outputFormat: OutputFormat? = null,
        imageSaveFormat: ImageSaveFormat? = null,
        filenameTemplate: String? = null,
        saveThumbnail: Boolean? = null,
        // The song preview sheet's own editable title/artist (SongPreviewCard) — see
        // DownloadEntity's own doc comment on these two fields for exactly what they override.
        overrideTitle: String? = null,
        overrideArtist: String? = null,
        // The Configure sheet's engine pick — see DownloadEntity.engineOverride.
        engineOverride: DownloadEngine? = null,
        // The Configure sheet's audio format — see DownloadEntity.audioFormat.
        audioFormat: AudioFormat? = null,
        // The preview sheet's audio track — see DownloadEntity.audioLanguage.
        audioLanguage: String? = null,
        // The preview sheet's subtitle languages — see DownloadEntity.subtitleLanguages.
        subtitleLanguages: String? = null,
        // Items with settings of their own — see DownloadEntity.itemSettings.
        itemSettings: String? = null,
        // The selected items' whole size, from the sheet — see DownloadEntity.listedBytes.
        listedBytes: Long = 0,
        // Set true for the explicit "Redownload anyway" action on a duplicate's own Snackbar/
        // Library entry — skips the check below for just this one deliberate retry, same shape as
        // startNow()'s own "the user explicitly asked to skip past the usual rule" precedent.
        // The preview sheet's "Start at…" — see DownloadEntity.scheduledAt.
        scheduledAt: Long? = null,
        // The preview sheet's Incognito chip; null follows "Incognito by default".
        incognito: Boolean? = null,
        // The preview sheet's Private chip: saved into the app's own storage (PrivateVault); null
        // follows "Private by default" (Settings › Library › Private).
        isPrivate: Boolean? = null,
        forceDuplicate: Boolean = false,
    ): EnqueueResult {
        // "Clean links": what's saved and downloaded is the link without its share tracking (the
        // in-app browser, subscriptions and redownloads come here without the preview's open()).
        val trimmedUrl = LinkCleaner.cleanIfOn(context, url.trim())
        val siteProfile = SiteProfiles.forUrl(context, trimmedUrl)
        val isPrivate = isPrivate ?: siteProfile?.isPrivate ?: PrivateVault.privateByDefault(context)
        val effectiveVideoQuality = videoQuality ?: siteProfile?.resolvedVideoQuality()
        val effectiveOutputFormat = outputFormat ?: siteProfile?.resolvedOutputFormat()
        val effectiveImageSaveFormat = imageSaveFormat ?: siteProfile?.resolvedImageSaveFormat()
        val effectiveAudioFormat = audioFormat ?: siteProfile?.resolvedAudioFormat()
        val effectiveFilenameTemplate = filenameTemplate ?: siteProfile?.filenameTemplate
        VideoSiteRouter.blockedSite(context, trimmedUrl)?.let { return EnqueueResult.Blocked(it) }
        // A blocked Instagram post goes to Instaloader alone, which only fetches the original
        // file: a clip, audio only or another engine would need the blocked ones.
        val instaloaderOnly = VideoSiteRouter.instaloaderOnlySite(context, trimmedUrl)
        if (instaloaderOnly != null && (
                !clipRange.isNullOrBlank() ||
                (engineOverride != null && engineOverride != DownloadEngine.INSTALOADER) ||
                (effectiveVideoQuality ?: GalleryDlPreferences.getVideoQuality(context)) == VideoQuality.AUDIO_ONLY
            )
        ) {
            return EnqueueResult.Blocked(instaloaderOnly)
        }
        val sanitizedTitle = title.trim().ifBlank { trimmedUrl }
        val safeTotalItems = totalItems.coerceAtLeast(0)
        val dao = AppDatabase.getDatabase(context).downloadDao()
        // Imported from YTDLnis's own "Prevent duplicate downloads" setting — off by default, so
        // this only ever short-circuits when the user has actually turned it on. Records the skip
        // in duplicate_attempts (see DuplicateAttempt's own doc comment) rather than creating a
        // redundant second downloads row for the same URL.
        val preventDuplicates = !forceDuplicate && GalleryDlPreferences.isPreventDuplicateDownloads(context)
        if (preventDuplicates) {
            findExisting(context, dao, trimmedUrl, itemFilter)?.let { existing ->
                dao.insertDuplicateAttempt(
                    DuplicateAttempt(
                        id = UUID.randomUUID().toString(),
                        url = trimmedUrl,
                        title = sanitizedTitle,
                        thumbnailPath = existing.thumbnailPath,
                        originalDownloadId = existing.id,
                        dateAdded = System.currentTimeMillis(),
                    )
                )
                SavedLinks.downloaded(context, trimmedUrl)
                return EnqueueResult.Duplicate(existing.id, inQueue = existing.status != DownloadStatus.FINISHED)
            }
        }
        // Unresolved Reddit share links are resolved in DownloadWorker before fetching rather than
        // blocking enqueueDownload on the network (which made ShareActivity time out and close
        // before its confirmation Toast could post from the foreground).
        val checkShareDuplicate = preventDuplicates && ShareLinks.isShareLink(trimmedUrl) && ShareLinks.known(context, trimmedUrl) == null
        val id = UUID.randomUUID().toString()
        val globallyPaused = GalleryDlPreferences.isGloballyPaused(context)
        // Downloads already going or waiting their turn, before this one: past the concurrency
        // limit, this one waits too.
        val ahead = dao.countRunningOrQueued()
        dao.insert(
            DownloadEntity(
                id = id,
                url = trimmedUrl,
                title = sanitizedTitle,
                thumbnailPath = null,
                // A new download added while globally paused used to always insert as QUEUED
                // regardless — it never actually dispatched to WorkManager (see the check below,
                // unchanged), but the UI told the user otherwise: it sat in the "In Queue" filter
                // tab saying "Waiting to start…" right alongside genuinely-paused items sitting in
                // the "Paused" tab saying "Paused," for what was really the identical frozen state.
                // Reported live as confusing split UI. PAUSED here from the start means it's
                // grouped correctly and resumeAll()'s own `status == PAUSED` filter already picks
                // it straight up — no other change needed for it to resume normally.
                status = if (globallyPaused) DownloadStatus.PAUSED else DownloadStatus.QUEUED,
                progress = 0f,
                downloadedItems = 0,
                // Known for free when this came from the share-sheet item picker (it already
                // enumerated the gallery to render itself); left at 0 — "unknown" — otherwise, in
                // which case DownloadWorker enumerates it itself before starting the real download.
                totalItems = safeTotalItems,
                speedMbs = 0f,
                etaSeconds = 0L,
                errorMessage = null,
                dateAdded = System.currentTimeMillis(),
                itemFilter = itemFilter,
                videoQuality = effectiveVideoQuality?.name ?: if (VideoSiteRouter.isSongSource(trimmedUrl)) VideoQuality.AUDIO_ONLY.name else null,
                clipRange = clipRange,
                extraCommands = extraCommands,
                outputFormat = effectiveOutputFormat?.name ?: effectiveImageSaveFormat?.storedValue,
                filenameTemplate = effectiveFilenameTemplate,
                saveThumbnail = saveThumbnail,
                overrideTitle = overrideTitle?.trim()?.ifBlank { null },
                overrideArtist = overrideArtist?.trim()?.ifBlank { null },
                engineOverride = engineOverride?.name,
                audioFormat = effectiveAudioFormat?.name,
                audioLanguage = audioLanguage,
                subtitleLanguages = subtitleLanguages,
                itemSettings = itemSettings,
                listedBytes = listedBytes,
                // enqueueWork below waits for it (enqueueWorkMany's own start-time delay).
                scheduledAt = scheduledAt?.takeIf { it > System.currentTimeMillis() },
                // Global default only (see GalleryDlPreferences.isIncognitoDefault's own doc
                // comment) — no per-download override UI yet, same scope YTDLnis itself exposes
                // this as (a plain Settings switch, not a per-download picker).
                // Not with Private: an incognito download's row goes when it finishes, and a private
                // one's files are only reachable through it.
                incognito = !isPrivate && (incognito ?: GalleryDlPreferences.isIncognitoDefault(context)),
                isPrivate = isPrivate,
                urlKey = UrlKey.of(trimmedUrl),
            )
        )
        // While globally paused, new downloads sit undispatched — resumeAll() picks up anything
        // still PAUSED (see above) alongside whatever it un-pauses.
        if (!globallyPaused) {
            enqueueWork(context, id, trimmedUrl, checkShareDuplicate = checkShareDuplicate)
        }
        val now = System.currentTimeMillis()
        // An explicit "Start at…" replaces the schedule window (never maxOf the two), and when
        // Random Start Times assigned a start time inside enqueueWork(), report that actual instant.
        val ownStart = scheduledAt?.takeIf { it > now }
        val assignedStart = if (ownStart == null && !globallyPaused) dao.getById(id)?.scheduledAt?.takeIf { it > now } else null
        val windowStart = if (ownStart == null && assignedStart == null) nextWindowOpenMillis(context, now) else null
        val startsAt = ownStart ?: assignedStart ?: windowStart
        // A share link queued without its preview: which post it is, noted for later checks.
        ShareLinks.learnLater(context, trimmedUrl)
        // Saved for later (SavedLinks): it's on its way now.
        SavedLinks.downloaded(context, trimmedUrl)
        val waitsFor = when {
            globallyPaused -> null
            else -> when (com.comfort.app.util.downloadNetwork(context)) {
                com.comfort.app.util.DownloadNetwork.METERED_ONLY -> EnqueueResult.Wait.WIFI
                com.comfort.app.util.DownloadNetwork.NONE -> EnqueueResult.Wait.CONNECTION
                com.comfort.app.util.DownloadNetwork.OK ->
                    EnqueueResult.Wait.TURN.takeIf { ahead >= GalleryDlPreferences.getEffectiveConcurrentDownloads(context) }
            }
        }
        return EnqueueResult.Started(id, startsAt, globallyPaused, waitsFor)
    }

    /** (Re-)submits a WorkManager job for an existing download entry. gallery-dl's own download
     * archive (keyed by the download id) means a retry only fetches what's still missing.
     * [forceImmediate] skips the schedule-window delay entirely — see [startNow].
     * [userInitiated] marks an explicit tap on this one download (a card's Continue/Retry, the
     * paused notification's Resume, Start now), which starts it even while "Pause All" is on and
     * ends that global hold — see [enqueueWorkMany]. */
    /** Resolves an unseen Reddit share link in the background worker and, if it turns out to be
     * a duplicate of an earlier active/finished download, records the duplicate attempt and drops
     * the newly queued row before anything is downloaded. */
    suspend fun claimDeferredShareDuplicate(
        context: Context,
        downloadId: String,
        url: String,
        itemFilter: String?,
        title: String,
    ): Boolean {
        if (!GalleryDlPreferences.isPreventDuplicateDownloads(context)) return false
        ShareLinks.learnNow(context, url)
        val claimed = withDownloadLock(downloadId) {
            val dao = AppDatabase.getDatabase(context).downloadDao()
            val row = dao.getById(downloadId) ?: return@withDownloadLock false
            if (row.status !in ACTIVE_STATUSES) return@withDownloadLock false
            val existing = findExisting(context, dao, url, itemFilter, excludeId = downloadId) ?: return@withDownloadLock false
            dao.insertDuplicateAttempt(
                DuplicateAttempt(
                    id = UUID.randomUUID().toString(),
                    url = url,
                    title = title,
                    thumbnailPath = existing.thumbnailPath,
                    originalDownloadId = existing.id,
                    dateAdded = System.currentTimeMillis(),
                )
            )
            SavedLinks.downloaded(context, url)
            dao.delete(downloadId)
            true
        }
        if (claimed) forgetLock(downloadId)
        return claimed
    }

    suspend fun enqueueWork(
        context: Context,
        id: String,
        url: String,
        forceImmediate: Boolean = false,
        userInitiated: Boolean = false,
        // For callers working through a snapshot taken earlier: re-checked against the row's
        // *current* status, so a download that finished, failed, was cancelled/paused or deleted
        // since the snapshot isn't resurrected to QUEUED and re-run. null = no check (a single
        // explicit user action).
        expectedStatus: Set<DownloadStatus>? = null,
        checkShareDuplicate: Boolean = false,
    ) {
        enqueueWorkMany(context, listOf(Dispatch(id, url, forceImmediate, expectedStatus, checkShareDuplicate = checkShareDuplicate)), userInitiated)
    }

    /** One download for [enqueueWorkMany]. [moveToQueueEndAt] sends it to the back of the queue
     * first (a retried failure, see DownloadDao.moveToQueueEnd), as of that time — a bulk retry
     * passes times 1 ms apart so the downloads keep their order. */
    class Dispatch(
        val id: String,
        val url: String,
        val forceImmediate: Boolean = false,
        val expectedStatus: Set<DownloadStatus>? = null,
        val moveToQueueEndAt: Long? = null,
        val checkShareDuplicate: Boolean = false,
    )

    /** The status a download goes to when dispatched right now — what the Queue shows the moment a
     * Retry/Resume is tapped, before [enqueueWorkMany] has written it (DownloadsViewModel's pending
     * moves). Same three outcomes, in the same order, as [enqueueWorkMany]. */
    fun predictedDispatchStatus(
        context: Context,
        forceImmediate: Boolean = false,
        userInitiated: Boolean = false,
        scheduledAt: Long? = null,
        status: DownloadStatus? = null,
        url: String? = null,
    ): DownloadStatus {
        if (!userInitiated && GalleryDlPreferences.isGloballyPaused(context)) return DownloadStatus.PAUSED
        if (forceImmediate) return DownloadStatus.QUEUED
        val now = System.currentTimeMillis()
        val clearStartAt = status != null && status in DispatchTiming.FINISHED_STATUSES
        val activeStartAt = if (clearStartAt) null else scheduledAt
        if (activeStartAt != null) {
            return if (activeStartAt > now) DownloadStatus.SCHEDULED else DownloadStatus.QUEUED
        }
        if (scheduleDelayMillis(context, now) > 0) return DownloadStatus.SCHEDULED
        if (url != null && RandomGaps.randomStartFor(context, url)) return DownloadStatus.SCHEDULED
        return DownloadStatus.QUEUED
    }

    /** Submits WorkManager jobs for many downloads in one pass — what every dispatch goes through,
     * a single Retry as much as Retry All, Resume All or a schedule change re-timing the queue.
     *
     * Bulk actions used to call [enqueueWork] once per download: each took its download's lock,
     * cancelled its old job and waited for that, then wrote the row twice. 100 downloads took
     * seconds, and the Queue redrew them changing a few at a time. The selection bar's actions
     * also ran one coroutine per download, all at once, so a bulk retry came out in whatever order
     * they happened to finish. Here the settings and the schedule delay are read once, every row
     * is written in one transaction (one change for the lists to show), and the jobs are submitted
     * in the order given. Returns the ids actually dispatched — the rest no longer had their
     * [Dispatch.expectedStatus] or were deleted. */
    suspend fun enqueueWorkMany(
        context: Context,
        dispatches: List<Dispatch>,
        userInitiated: Boolean = false,
        graceMillis: Long = 0L,
        keepRunningJobs: Boolean = false,
    ): Set<String> {
        if (dispatches.isEmpty()) return emptySet()
        var cancelledJobs = 0
        val accepted = withDownloadLocks(dispatches.map { it.id }) {
            val db = AppDatabase.getDatabase(context)
            val dao = db.downloadDao()
            // Re-checked under the download locks so a job that transitioned to RUNNING right as
            // the schedule alarm fired isn't cancelled mid-startForeground() and immediately
            // replaced (overlapping SystemForegroundService stop/start race).
            val activeDispatches = if (!keepRunningJobs) {
                dispatches
            } else {
                val current = dispatches.associate { it.id to dao.getById(it.id) }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    dispatches.filterNot { jobRunning(context, current[it.id]?.workRequestId) }
                }
            }
            if (activeDispatches.isEmpty()) return@withDownloadLocks emptySet()

            // Every dispatch path funnels through here — retryDownload/retryAll/startNow/
            // resumeDownload used to call straight through to WorkManager regardless of this,
            // silently undoing "Pause All" the moment the user retried, started-now, or resumed an
            // already-existing row (reproduced live: only a brand-new download via enqueueDownload's
            // own separate check actually stayed paused). Gating once here, rather than adding the
            // same check to every individual caller, is what makes "nothing downloads while paused"
            // actually hold for every entry point instead of just the one enqueueDownload guards.
            // Except [userInitiated]: tapping Continue on one specific paused card after "Pause All"
            // silently wrote PAUSED straight back and did nothing (reported live). That download
            // starts, and Pause All stays on: it used to end the hold, and every link added after
            // started too (reported live). Pause All leaves no download active, so one that is
            // active while it's on is one the user started this way, and its own re-dispatches (a
            // network drop, the schedule window) keep it going; anything else waits for Resume All.
            val globallyPaused = GalleryDlPreferences.isGloballyPaused(context)

            // No network condition on the job: with one, WorkManager stopped a running download
            // the moment the connection blinked (a Wi-Fi hiccup), and it started over — extracting
            // again, and once downloading a whole song again (seen 2026-10-30). The worker itself
            // waits for a usable network before it starts (Wi-Fi only included), and while it runs
            // a short loss is ridden out; a long one, or mobile data taking over with Wi-Fi only
            // on, sends it back to wait (DownloadWorker, [waitForNetwork]).
            // Imported from YTDLnis's own "Download Delay" setting — a flat pause applied to every
            // dispatch (not just ones the schedule window above is already holding back), same
            // "Start now" bypass as the schedule delay for the same reason: jumping the queue means
            // skipping every reason this item would otherwise wait, not just one of them.
            val downloadDelay = GalleryDlPreferences.getEffectiveDownloadDelaySeconds(context) * 1000L
            val now = System.currentTimeMillis()
            val windowDelay = scheduleDelayMillis(context, now)
            val randomSites = RandomGaps.sites(context)

            val requests = mutableListOf<Pair<Dispatch, androidx.work.OneTimeWorkRequest>>()
            val pausedIds = mutableSetOf<String>()
            val oldWorkIdsToCancel = mutableListOf<String?>()
            val replacedRunningIds = mutableListOf<String>()
            db.withTransaction {
                for (dispatch in activeDispatches) {
                    // Re-read inside the transaction: a worker can still write a terminal status
                    // without taking these locks.
                    val row = dao.getById(dispatch.id) ?: continue
                    if (dispatch.expectedStatus != null && row.status !in dispatch.expectedStatus) continue
                    // Only cancel old jobs for rows that actually passed expectedStatus and still
                    // have an active status — and cancel them *after* this transaction persists the
                    // new workRequestId, so the cancelled worker's requeueIfStillRunning() sees the
                    // changed ID and cannot mutate status underneath this dispatch.
                    if (row.status == DownloadStatus.RUNNING || row.status == DownloadStatus.QUEUED || row.status == DownloadStatus.SCHEDULED) {
                        oldWorkIdsToCancel += row.workRequestId
                    }
                    if (row.status == DownloadStatus.RUNNING) {
                        dao.resetSpeed(dispatch.id)
                        replacedRunningIds += dispatch.id
                    }
                    dispatch.moveToQueueEndAt?.let { dao.moveToQueueEnd(dispatch.id, it) }
                    if (globallyPaused && !userInitiated && row.status !in ACTIVE_STATUSES) {
                        dao.updateStatus(dispatch.id, DownloadStatus.PAUSED)
                        pausedIds += dispatch.id
                        continue
                    }
                    // Random start times (RandomGaps): a scheduled download without a start time of
                    // its own gets a random one in the window (every site's with the switch on, else
                    // the chosen sites'), used like one set with "Start at…".
                    // One it already has is kept (a re-dispatch: the window's alarm, a repair), unless
                    // it belonged to a run that's over (any finished/failed/cancelled retry gets a
                    // new random time, even if the old run had a manual Start at…) OR its random
                    // time expired while the device was off and the window has since closed.
                    var startAt = row.scheduledAt
                    var status = row.status
                    if (!dispatch.forceImmediate && !row.forceStart && RandomGaps.randomStartFor(context, row.url, randomSites)) {
                        val missedWindow = startAt != null &&
                            RandomGaps.isRandomStart(context, dispatch.id) &&
                            startAt <= now + graceMillis &&
                            windowDelay > graceMillis
                        val stale = startAt != null && (status in DispatchTiming.FINISHED_STATUSES || missedWindow)
                        if (startAt == null || stale) {
                            RandomGaps.randomStartInWindow(context, now)?.let { at ->
                                dao.setScheduledAt(dispatch.id, at)
                                RandomGaps.markRandomStart(context, dispatch.id)
                                startAt = at
                                // Its new time is for the run about to start, not a finished one.
                                if (status in DispatchTiming.FINISHED_STATUSES) status = DownloadStatus.QUEUED
                            }
                        }
                    }
                    // The window, a start time of its own, Start now and the Download Delay — see
                    // DispatchTiming.timing (unit-tested).
                    val timing = DispatchTiming.timing(status, startAt, dispatch.forceImmediate, windowDelay, downloadDelay, now, graceMillis = graceMillis)
                    if (timing.clearStartAt) dao.clearScheduledAt(dispatch.id)
                    val delayMillis = timing.delayMillis
                    val workRequest = OneTimeWorkRequestBuilder<DownloadWorker>()
                        .setInputData(workDataOf(
                            "downloadId" to dispatch.id,
                            "url" to dispatch.url,
                            "checkShareDuplicate" to dispatch.checkShareDuplicate,
                        ))
                        .apply {
                            if (delayMillis > 0) {
                                setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
                            } else {
                                // Only when there's no delay — WorkManager throws if setExpedited() and
                                // setInitialDelay() are both set on the same request. Gives the OS a
                                // stronger signal to actually start this promptly (and be more reluctant
                                // to kill the process) during the real gap between WorkManager picking
                                // this up and DownloadWorker's own setForegroundSafely() call actually
                                // promoting it to a genuine foreground service —
                                // RUN_AS_NON_EXPEDITED_WORK_REQUEST means this just quietly falls back
                                // to a normal request if the app's expedited-job quota is already spent,
                                // never fails outright over it.
                                setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                            }
                        }
                        .build()
                    dao.setWorkRequestId(dispatch.id, workRequest.id.toString())
                    // SCHEDULED vs QUEUED distinguishes "waiting on the schedule window" from
                    // "waiting on a concurrency slot" in the UI — recomputed on every (re-)enqueue
                    // so a schedule change flips this correctly for anything
                    // rescheduleQueuedDownloads() re-submits. Only the schedule window makes it
                    // SCHEDULED — the generic Download Delay is a short wait that still counts as
                    // plain "In Queue", not "Waiting for the scheduled time window".
                    dao.updateStatus(dispatch.id, if (timing.scheduled) DownloadStatus.SCHEDULED else DownloadStatus.QUEUED)
                    requests += dispatch to workRequest
                }
            }
            if (oldWorkIdsToCancel.isNotEmpty()) {
                cancelledJobs = cancelWorkManagerJobs(context, oldWorkIdsToCancel)
            }
            replacedRunningIds.forEach { DownloadNotifications.cancel(context, it) }
            if (requests.isEmpty()) {
                if (pausedIds.isNotEmpty()) syncScheduleAlarmsAndWatchdog(context)
                return@withDownloadLocks pausedIds
            }

            // One job per download, not a slot in a chain. Downloads used to be appended round-robin
            // to one WorkManager chain per concurrency slot ("gallery_dl_queue_N"), which ran each
            // chain one job at a time. A download's lane was fixed when it was queued, so once lanes
            // went uneven (fast failures in one, slow downloads in the other, deletions) one sat idle
            // while the other still had a backlog: "downloading one at a time instead of 2" (found
            // live, 2026-09-23 - one lane empty, the other holding 12). Chains also cascaded:
            // cancelling a waiting job cancelled everything chained after it (see
            // cancelWorkManagerJob). DownloadWorker's DownloadConcurrencyGate already enforces both
            // the concurrency limit and queue order (including "Up next") for every worker that
            // reaches it, so every queued download now simply waits there for the next free slot.
            // One consistent unique work name per download ID so REPLACE always deduplicates
            // forced vs normal dispatches. Submitted while still holding the locks, and alarms +
            // watchdog are synced afterward so they never observe half-submitted workRequestIds.
            val workManager = WorkManager.getInstance(context)
            awaitOperations(requests.map { (dispatch, workRequest) ->
                val uniqueName = "gallery_dl_download_${dispatch.id}"
                workManager.enqueueUniqueWork(uniqueName, ExistingWorkPolicy.REPLACE, workRequest)
            })
            syncScheduleAlarmsAndWatchdog(context)
            requests.map { it.first.id }.toSet()
        }
        // Once for the whole batch: picks up any download that lost its job to the cancels above.
        if (cancelledJobs > 0) requestQueueRepair(context)
        return accepted
    }

    /** Called by a running DownloadWorker if the schedule window closes mid-download.
     *  Cancels the current job and re-submits it so it goes back to SCHEDULED with the proper
     *  delay until the window opens again, instead of staying PAUSED forever. */
    suspend fun suspendForSchedule(context: Context, id: String) {
        // NonCancellable: the caller is the download's own worker, and enqueueWork() starts by
        // cancelling that worker's job — which cancelled this very call before it had submitted the
        // new job. The download was left QUEUED with a dead job, waiting until the next app start
        // (seen live: 5 downloads stuck in "In Queue" with nothing running).
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            val activeStatuses = setOf(DownloadStatus.QUEUED, DownloadStatus.SCHEDULED, DownloadStatus.RUNNING)
            val entity = withDownloadLock(id) {
                val dao = AppDatabase.getDatabase(context).downloadDao()
                val row = dao.getById(id) ?: return@withDownloadLock null
                if (row.status !in activeStatuses) return@withDownloadLock null
                // A random start time was for this window: the next one gets a new one (kept, its
                // time now past would start it at once, outside the window).
                if (RandomGaps.isRandomStart(context, id)) {
                    dao.clearScheduledAt(id)
                    RandomGaps.unmarkRandomStart(context, id)
                }
                dao.resetSpeed(id)
                row
            } ?: return@withContext
            DownloadNotifications.cancel(context, id)
            enqueueWork(context, id, entity.url, expectedStatus = activeStatuses)
            repairOrphanedQueue(context)
        }
    }

    /** Called by a running DownloadWorker when the network is gone for too long, or Wi-Fi only is on
     * and mobile data took over: the download goes back to waiting — its job is replaced by a new
     * one, which waits for a usable network before starting and then picks up where this one left
     * off (its staging folder stays). Start now's override is kept. NonCancellable for the same
     * reason as [suspendForSchedule]: replacing the job cancels the caller. */
    suspend fun waitForNetwork(context: Context, id: String) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            val dao = AppDatabase.getDatabase(context).downloadDao()
            val entity = dao.getById(id) ?: return@withContext
            if (entity.status != DownloadStatus.RUNNING) return@withContext
            val accepted = enqueueWorkMany(
                context,
                listOf(Dispatch(id, entity.url, forceImmediate = entity.forceStart, expectedStatus = setOf(DownloadStatus.RUNNING))),
            )
            if (id in accepted) repairOrphanedQueue(context)
        }
    }

    /** Cancels the in-flight WorkManager job (if any) and marks the entry paused — distinct from
     * [cancelDownload] so a global pauseAll()/resumeAll() cycle only ever touches downloads it
     * itself held back, never ones the user explicitly cancelled. Callable from anywhere — the
     * ViewModel, or a notification action's BroadcastReceiver with no Activity.
     *
     * [notify] false skips replacing the notification with a static "Paused" one — pauseAll()
     * passes this for every item in its own loop, since leaving one behind *per download* would
     * turn a single "Pause All" tap on a large queue into a stack of individual notifications, one
     * per paused item. The single-item paths (the in-app Pause button, the notification's own
     * Pause action) still want it, so this defaults to true rather than pauseAll() needing its own
     * separate cleanup pass. */

    suspend fun pauseDownload(context: Context, id: String, notify: Boolean = true) {
        pauseDownloads(context, listOf(id), notify)
    }

    /** [pauseDownload] for many downloads in one pass — Pause All and the selection bar's Pause.
     * Same reasoning as [enqueueWorkMany]: their jobs are cancelled together and their rows
     * written in one transaction, rather than one download at a time. Returns the ids it paused. */
    suspend fun pauseDownloads(context: Context, ids: List<String>, notify: Boolean = true): Set<String> {
        if (ids.isEmpty()) return emptySet()
        val (cancelled, paused) = withDownloadLocks(ids) {
            val db = AppDatabase.getDatabase(context)
            val dao = db.downloadDao()
            val rows = ids.mapNotNull { dao.getById(it) }
            val cancelled = cancelWorkManagerJobs(context, rows.map { it.workRequestId })
            // Conditional: Pause All works from a snapshot, and a download that finished or failed
            // before its turn must stay FINISHED/ERRORED rather than being flipped to PAUSED.
            val paused = db.withTransaction {
                rows.filter { dao.updateStatusIfIn(it.id, DownloadStatus.PAUSED, PAUSABLE_STATUSES) > 0 }
                    .onEach {
                        dao.resetSpeed(it.id)
                        // "Up next" doesn't outlast a pause: resumed, a download waits for a
                        // closed schedule window again (asked for: Up next, Pause, Resume went
                        // straight on downloading). The paused card's own "Up next" skips it.
                        dao.clearForceStart(it.id)
                        RandomGaps.unmarkRandomStart(context, it.id)
                    }
            }
            paused.forEach { entity ->
                if (notify) {
                    // A static "Paused" notification with its own Resume action, not cancel() —
                    // tapping Pause right from the notification used to make it vanish outright,
                    // with no way back to the download short of opening the app and finding it in
                    // Queue by hand.
                    // Marked private first: only a run started in this process had done it, so a
                    // private download paused before running showed its real title.
                    DownloadNotifications.setPrivate(entity.id, entity.isPrivate)
                    DownloadNotifications.notifyPaused(context, entity.id, entity.title)
                } else {
                    DownloadNotifications.cancel(context, entity.id)
                }
            }
            cancelled to paused.map { it.id }.toSet()
        }
        // Once for the whole batch, so a burst of pauses consolidates into a single repair pass
        // instead of thrashing.
        if (cancelled > 0) requestQueueRepair(context)
        if (paused.isNotEmpty()) syncScheduleAlarmsAndWatchdog(context)
        return paused
    }

    /** Cancels the in-flight WorkManager job (if any) and marks the entry cancelled. Unlike
     * [pauseDownload], a cancelled entry is never swept back up by resumeAll() — the user has to
     * explicitly resume it from the Cancelled section. */
    suspend fun cancelDownload(context: Context, id: String) {
        if (id.isBlank()) return
        cancelDownloads(context, listOf(id))
    }

    /** [cancelDownload] for many downloads in one pass — the selection bar's Cancel. Returns the
     * ids it cancelled. */
    suspend fun cancelDownloads(context: Context, ids: List<String>): Set<String> {
        if (ids.isEmpty()) return emptySet()
        val (cancelled, stoppedIds) = withDownloadLocks(ids) {
            val db = AppDatabase.getDatabase(context)
            val dao = db.downloadDao()
            val rows = ids.mapNotNull { dao.getById(it) }
            val cancelled = cancelWorkManagerJobs(context, rows.map { it.workRequestId })
            // Same reasoning as pauseDownloads: don't overwrite a download that already finished
            // or failed (and don't wipe its staging dir either).
            val stopped = db.withTransaction {
                rows.filter { dao.updateStatusIfIn(it.id, DownloadStatus.CANCELLED, CANCELLABLE_STATUSES) > 0 }
                    .onEach {
                        dao.resetSpeed(it.id)
                        dao.setStoppedAt(it.id)
                        dao.clearForceStart(it.id)
                        RandomGaps.unmarkRandomStart(context, it.id)
                    }
            }
            // A playlist or gallery cancelled part-way, some of its items already saved: those go to
            // the Library (a finished download, saying it was cancelled) instead of the whole lot
            // being marked cancelled; "Download missing items" there fetches the rest (the
            // engines' archives skip what's saved). Count only actually persisted savedFiles —
            // downloadedItems can be ahead of savedFiles while DownloadWorker is still flushing
            // its buffered heldFiles in finally.
            val hasBufferedHeld = mutableSetOf<String>()
            for (entity in stopped) {
                val now = dao.getById(entity.id) ?: continue
                val saved = dao.savedFiles(entity.id).size
                if (now.downloadedItems > saved) hasBufferedHeld += entity.id
                promoteCancelledIfPartial(context, dao, entity.id, now, saved)
            }
            stopped.forEach { entity ->
                DownloadNotifications.cancel(context, entity.id)
                // If the worker still has buffered heldFiles flushing in finally, don't wipe
                // stagingDir out from under it — let saveHeldFiles() finish and StagingCleanupWorker
                // sweep any leftovers later.
                if (entity.id !in hasBufferedHeld) {
                    withStagingLock(entity.id) { deleteStagingDir(context, entity.id) }
                }
            }
            cancelled to stopped.map { it.id }.toSet()
        }
        if (cancelled > 0) requestQueueRepair(context)
        if (stoppedIds.isNotEmpty()) syncScheduleAlarmsAndWatchdog(context)
        return stoppedIds
    }

    /** If a multi-item download was cancelled after saving some items (including items flushed by
     * `DownloadWorker`'s `saveHeldFiles()` after cancellation), promote it to FINISHED with the
     * partial-save note so its saved files stay visible in the Library. */
    internal suspend fun promoteCancelledIfPartial(
        context: Context,
        dao: DownloadDao,
        id: String,
        entity: DownloadEntity? = null,
        savedCount: Int? = null,
    ): Boolean {
        val now = entity ?: dao.getById(id) ?: return false
        if (now.status != DownloadStatus.CANCELLED) return false
        val saved = savedCount ?: dao.savedFiles(id).size
        if (saved <= 0 || (now.totalItems <= 1 && saved <= 1)) return false
        val note = if (now.totalItems > saved) context.getString(com.comfort.app.R.string.cancelled_x_of_y_saved, saved, now.totalItems)
            else context.getString(com.comfort.app.R.string.cancelled_x_saved, saved)
        dao.markFinished(id, note)
        return true
    }

    /** Re-submits only the QUEUED/SCHEDULED entries whose WorkManager job is actually dead —
     * unlike [rescheduleQueuedDownloads] (which unconditionally resubmits *everything* waiting,
     * fine for a genuine one-off setting change), this must be safe to call from [pauseDownload]/
     * [cancelDownload] on every single pause or cancel, including a burst of several in a row.
     * Blindly resubmitting the whole queue every time was reproduced live to be a real regression:
     * with several genuinely-healthy queued/running downloads sharing round-robin lanes, each
     * resubmission churned all of them — cancel, restart from scratch, cancel again a few seconds
     * later — 15+ times in under two minutes, so nothing ever actually finished (this is what
     * surfaced as "concurrency is 2 but only 1 is ever really downloading"). Checking each entry's
     * live WorkInfo first means a healthy job is never touched, only ones WorkManager's chain-cancel
     * cascade actually killed out from under the DB's back.
     *
     * Also called once per cold start (MainActivity, alongside [repairOrphanedRunning]) — not
     * just reactively. Reproduced live: several QUEUED rows sat for days with "nothing running"
     * because their recorded workRequestId no longer existed in WorkManager's own database at
     * all (confirmed directly — zero matching WorkSpec rows), and every one of this function's
     * other call sites is a reaction to some *other* action (a pause/cancel/schedule change) that
     * simply never happened in between, so nothing ever re-checked them. */
    suspend fun repairOrphanedQueue(context: Context) {
        // Not skipped during Pause All: pauseAll() makes every waiting download PAUSED (and one added
        // while paused starts PAUSED), which getQueuedOnce() doesn't return, so what's left waiting
        // is one the user resumed on its own (see enqueueWorkMany). Skipping everything left that
        // one stuck "In Queue" for good once its job died (GitHub issue #1).
        repairIfJobDead(context, AppDatabase.getDatabase(context).downloadDao().getQueuedOnce())
    }

    /** Startup-only counterpart to [repairOrphanedQueue] — catches a download stuck showing
     * "Downloading..." forever because the process that owned it died (force-stopped, OS-killed
     * while backgrounded, crashed) before its worker ever got to write a terminal status.
     * Reproduced live: WorkManager's own persisted work record for a killed process's job can end
     * up CANCELLED or simply gone by the next cold start, but nothing was re-checking the DB row
     * that pointed at it, so it just sat at RUNNING indefinitely — with no live WorkManager job
     * behind it — until someone noticed and cancelled it by hand.
     *
     * Safe to re-submit rather than just mark ERRORED: gallery-dl's/yt-dlp's own download-archive
     * (keyed by this same download id, see DownloadWorker's galleryArchivePath/ytDlpArchivePath)
     * means a re-run only fetches whatever's still missing — if the original run had actually
     * finished before dying, this resubmission finds nothing new, saves nothing, and immediately
     * reaches DownloadWorker's own `savedCount > 0` check to write FINISHED, exactly as if the
     * original run's own final status write had simply landed a little late.
     *
     * Call once per cold start (MainActivity), not reactively — unlike a QUEUED/SCHEDULED row
     * going stale, a RUNNING row's job dying isn't a predictable side effect of some other action
     * in this file, so there's no "this just happened, check now" trigger to hang it off of. */
    suspend fun repairOrphanedRunning(context: Context) {
        // During Pause All too, for the same reason as [repairOrphanedQueue].
        repairIfJobDead(context, AppDatabase.getDatabase(context).downloadDao().getRunningOnce())
    }

    /** Shared by [repairOrphanedQueue] and [repairOrphanedRunning]: re-submits any of [entities]
     * whose recorded WorkManager job is no longer actually alive, leaving everything else (a job
     * still genuinely ENQUEUED/RUNNING/BLOCKED) untouched. */
    private suspend fun repairIfJobDead(context: Context, entities: List<DownloadEntity>) {
        val workManager = WorkManager.getInstance(context)
        // Off the main thread: getWorkInfoById(..).get() blocks, once per row, and this runs from
        // MainActivity's start-up and from Start now / Start at… taps (viewModelScope, Main) — a
        // long queue froze the app there.
        val dead = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { entities.filter { entity ->
            val uuid = entity.workRequestId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            // No job ever recorded, or WorkManager reports it in a terminal state (CANCELLED from
            // the chain cascade, or FAILED/SUCCEEDED with the DB row never updated to match) — any
            // of those mean this entry's own job is dead and it'll never start on its own. Still
            // ENQUEUED/RUNNING/BLOCKED means it's healthy and must not be touched.
            val info = uuid?.let { runCatching { workManager.getWorkInfoById(it).get() }.getOrNull() }
            info == null || info.state.isFinished
        } }
        // forceStart is startNow()'s own marker for "the user explicitly jumped this past the
        // schedule window" (see its doc comment) — re-submitting through the normal delayed path
        // here would silently drop that override the moment a forced download's process dies
        // mid-transfer and gets picked back up by this repair on the next cold start, sending it
        // back to waiting on a window that's since closed instead of resuming immediately like the
        // user asked.
        enqueueWorkMany(context, dead.map { Dispatch(it.id, it.url, it.forceStart, setOf(it.status)) })
    }

    /** Cancels any in-flight job, drops the row, and cleans up its download-archive file. */
    /** The files download [id] saved to the phone, for "Delete from phone": each one it recorded
     * (SavedFile, every file of a post) and its main file. A song's thumbnailPath is a copy of its
     * cover art in the app's cache, not one of them; its mediaUri is the song. */
    suspend fun savedFileUris(context: Context, id: String): Set<android.net.Uri> {
        val dao = AppDatabase.getDatabase(context).downloadDao()
        val entity = dao.getById(id) ?: return emptySet()
        val main = if (entity.isAudio) entity.mediaUri else (entity.mediaUri ?: entity.thumbnailPath)
        return (dao.savedFiles(id).map { it.uri } + listOfNotNull(main))
            .filter { it.startsWith("content://") }
            .mapTo(LinkedHashSet()) { android.net.Uri.parse(it) }
    }

    /** Batched variant of [savedFileUris] for bulk deletes (2 SQL queries per 500 ids instead of 2N). */
    suspend fun savedFileUris(context: Context, ids: Collection<String>): Set<android.net.Uri> {
        if (ids.isEmpty()) return emptySet()
        val dao = AppDatabase.getDatabase(context).downloadDao()
        val distinct = ids.distinct()
        val out = LinkedHashSet<android.net.Uri>()
        for (chunk in distinct.chunked(500)) {
            val entities = dao.getByIds(chunk)
            val saved = dao.savedFiles(chunk)
            for (s in saved) {
                if (s.uri.startsWith("content://")) out += android.net.Uri.parse(s.uri)
            }
            for (entity in entities) {
                val main = if (entity.isAudio) entity.mediaUri else (entity.mediaUri ?: entity.thumbnailPath)
                if (main != null && main.startsWith("content://")) out += android.net.Uri.parse(main)
            }
        }
        return out
    }

    suspend fun deleteDownload(context: Context, id: String) {
        if (id.isBlank()) return
        withDownloadLock(id) {
            val dao = AppDatabase.getDatabase(context).downloadDao()
            val entity = dao.getById(id)
            cancelWorkManagerJob(context, entity?.workRequestId)
            DownloadNotifications.cancel(context, id)
            if (isPathSafeId(id)) {
                File(context.filesDir, "archives/$id.sqlite3").delete()
                File(context.filesDir, "archives/$id.ytdlp.txt").delete()
                File(context.filesDir, "archives/$id.instaloader.txt").delete()
                File(context.filesDir, "comic_covers").listFiles { f -> f.name.startsWith("$id.") }?.forEach { it.delete() }
            }
            withStagingLock(id) { deleteStagingDir(context, id) }
            // A private download's files (PrivateVault) can't be reached once its entry is gone:
            // removed with it, whether or not "Delete from phone" was picked.
            if (entity?.isPrivate == true) {
                (dao.savedFiles(id).map { it.uri } + listOfNotNull(entity.mediaUri, entity.thumbnailPath))
                    .forEach { uri -> if (PrivateVault.isPrivateUri(context, uri)) PrivateVault.delete(context, android.net.Uri.parse(uri)) }
            }
            dao.clearDownloadedFileRecords(id)
            dao.clearSavedFiles(id)
            dao.delete(id)
            RandomGaps.unmarkRandomStart(context, id)
            forgetLock(id)
        }
        syncScheduleAlarmsAndWatchdog(context)
    }

    /** Re-submits every not-yet-started download's WorkManager job so it recomputes its delay
     * against the *current* schedule settings. Call this right after the schedule is toggled or
     * its time window is changed — otherwise a job that was already queued with the old delay
     * baked in via setInitialDelay() just sits there until that original delay elapses, since
     * WorkManager never re-evaluates a fixed delay on its own (only true Constraints, like
     * network type, are continuously re-checked). */
    private fun jobRunning(context: Context, workRequestId: String?): Boolean = runCatching {
        val id = UUID.fromString(workRequestId ?: return false)
        WorkManager.getInstance(context).getWorkInfoById(id).get(2, TimeUnit.SECONDS)?.state == androidx.work.WorkInfo.State.RUNNING
    }.getOrDefault(false)

    /** Random start times (RandomGaps) are dropped from the downloads still waiting: the window or
     * the setting changed, so they're picked again (or not at all) by the next dispatch. */
    suspend fun clearRandomStarts(context: Context) {
        val dao = AppDatabase.getDatabase(context).downloadDao()
        RandomGaps.allRandomStarts(context).forEach { id ->
            withDownloadLock(id) {
                val row = dao.getById(id)
                when (row?.status) {
                    null, DownloadStatus.FINISHED, DownloadStatus.SAVED, DownloadStatus.DELETED, DownloadStatus.CANCELLED -> {
                        RandomGaps.unmarkRandomStart(context, id)
                    }
                    // Its run is under way with this time: keep it marked as random, as it was.
                    DownloadStatus.RUNNING -> Unit
                    // Waiting, and paused or failed ones too: clear scheduledAt first so a process
                    // kill mid-loop can never leave an unmarked scheduledAt as a permanent manual override.
                    else -> {
                        dao.clearScheduledAt(id)
                        RandomGaps.unmarkRandomStart(context, id)
                    }
                }
            }
        }
    }

    /** Dispatches only SCHEDULED rows that are actually due now (within [graceMillis]) — or whose
     * random start time expired after the window closed (so [enqueueWorkMany] re-rolls them into
     * the next window without spinning up workers outside the window). Leaves future SCHEDULED
     * rows and healthy QUEUED rows untouched, preventing O(N²) churn on alarm/watchdog wakes. */
    suspend fun dispatchDueScheduledDownloads(
        context: Context,
        graceMillis: Long = DispatchTiming.EARLY_WAKE_GRACE_MS,
    ) {
        val dao = AppDatabase.getDatabase(context).downloadDao()
        val now = System.currentTimeMillis()
        val windowOpen = scheduleDelayMillis(context, now) <= graceMillis
        val due = dao.getQueuedOnce().filter { row ->
            if (row.status != DownloadStatus.SCHEDULED) return@filter false
            val at = row.scheduledAt
            if (at == null) windowOpen else at <= now + graceMillis
        }
        if (due.isEmpty()) return
        enqueueWorkMany(
            context,
            due.map { Dispatch(it.id, it.url, it.forceStart, setOf(DownloadStatus.SCHEDULED)) },
            graceMillis = graceMillis,
            keepRunningJobs = true,
        )
    }

    /** [keepRunningJobs]: leave alone a download whose job is already running (the Schedule's
     * alarm: it wakes at a download's own start time, when WorkManager has often just started that
     * very job, and replacing it started the download over; seen with a random start time). */
    suspend fun rescheduleQueuedDownloads(
        context: Context,
        keepRunningJobs: Boolean = false,
        graceMillis: Long = 0L,
    ) {
        // During Pause All too: pauseAll() makes every waiting download PAUSED, which isn't
        // re-submitted here, so a waiting one is one the user resumed on its own and should follow
        // the new schedule like any other. enqueueWorkMany() parks anything else that's waiting.
        val dao = AppDatabase.getDatabase(context).downloadDao()
        // enqueueWorkMany() cancels whatever job is already associated with each id itself, atomically
        // with resubmitting it — no need to duplicate that cancellation here.
        // forceStart: a download the user jumped with "Up next" must keep that override (same as
        // repairIfJobDead) instead of going back to waiting on a closed schedule window.
        val waiting = setOf(DownloadStatus.QUEUED, DownloadStatus.SCHEDULED)
        val rows = dao.getQueuedOnce()
        enqueueWorkMany(
            context,
            rows.map { Dispatch(it.id, it.url, it.forceStart, waiting) },
            graceMillis = graceMillis,
            keepRunningJobs = keepRunningJobs,
        )
    }

    /** Kills and immediately re-submits every currently RUNNING download's WorkManager job —
     * used to apply a setting (the speed limit) that's only ever read fresh when a new Python
     * subprocess is spawned, baked into its own CLI/dict args at that exact moment, with no IPC
     * channel to reach an already-running one. gallery-dl's own --download-archive and yt-dlp's
     * partial .part-file resume mean the freshly spawned replacement picks up exactly where the
     * killed one left off, not from scratch — enqueueWorkMany() itself already does the cancel-then-
     * resubmit in one atomic step (see its own doc comment), so this is just that, once per
     * running item. */
    suspend fun restartRunningDownloads(context: Context) {
        val dao = AppDatabase.getDatabase(context).downloadDao()
        val running = setOf(DownloadStatus.RUNNING)
        enqueueWorkMany(context, dao.getRunningOnce().map { Dispatch(it.id, it.url, it.forceStart, running) })
    }

    private const val STAGING_CLEANUP_WORK_NAME = "staging-cleanup-sweep"
    private const val QUEUE_WATCHDOG_WORK_NAME = "queue-schedule-watchdog"

    /** Cancels the background queue safety-net watchdog (called when no active downloads remain). */
    fun cancelQueueWatchdog(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(QUEUE_WATCHDOG_WORK_NAME)
    }

    /** Keeps the 15-minute [QueueWatchdogWorker] armed while any download is RUNNING, QUEUED, or
     * SCHEDULED, and cancels it as soon as the queue is idle so it costs zero battery otherwise. */
    suspend fun syncQueueWatchdog(context: Context) {
        val dao = AppDatabase.getDatabase(context).downloadDao()
        val hasActive = dao.getRunningOnce().isNotEmpty() || dao.getQueuedOnce().isNotEmpty()
        if (!hasActive) {
            cancelQueueWatchdog(context)
            return
        }
        val request = PeriodicWorkRequestBuilder<QueueWatchdogWorker>(15, TimeUnit.MINUTES)
            .setInitialDelay(15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            QUEUE_WATCHDOG_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    /** (Re)applies the "Clean up leftover downloads" interval (Settings > Downloads) to
     * StagingCleanupWorker's periodic schedule — called once at app startup (so a change made in
     * a previous session takes effect again) and immediately whenever the setting itself changes,
     * since a PeriodicWorkRequest's own interval is fixed at the moment it's enqueued and won't
     * otherwise notice a later change. Gated on the same master toggle as on-failure cleanup
     * ([GalleryDlPreferences.isDeleteLeftoverOnFailure]) — the stored interval itself is left
     * untouched while off, so turning the toggle back on restores whichever interval was picked
     * before, the same "off preserves the value for re-enabling" shape every other toggle+value
     * setting on this page already uses (Proxy's URL, Speed limit's number, ...). */
    fun rescheduleStagingCleanup(context: Context) {
        val workManager = WorkManager.getInstance(context)
        val intervalDays = if (!GalleryDlPreferences.isDeleteLeftoverOnFailure(context)) null else when (
            GalleryDlPreferences.getCleanupLeftoverInterval(context)
        ) {
            "daily" -> 1L
            "weekly" -> 7L
            "monthly" -> 30L
            else -> null
        }
        if (intervalDays == null) {
            workManager.cancelUniqueWork(STAGING_CLEANUP_WORK_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<StagingCleanupWorker>(intervalDays, TimeUnit.DAYS).build()
        workManager.enqueueUniquePeriodicWork(
            STAGING_CLEANUP_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    /** Plain resume for a single PAUSED download — the "Resume" action on its own static paused
     * notification (see DownloadNotifications.notifyPaused), so tapping it doesn't require opening
     * the app and finding the item in Queue first. Just re-submits the existing job; unlike
     * [startNow] this doesn't jump the queue order or skip the schedule window. */
    suspend fun resumeDownload(context: Context, id: String) {
        val dao = AppDatabase.getDatabase(context).downloadDao()
        val entity = dao.getById(id) ?: return
        if (entity.status != DownloadStatus.PAUSED) return
        // forceStart is false after a pause (see pauseDownloads); still read, for a paused row
        // whose mark predates that.
        enqueueWork(
            context, id, entity.url,
            forceImmediate = entity.forceStart,
            userInitiated = true,
            expectedStatus = setOf(DownloadStatus.PAUSED),
        )
    }

    /** The Queue card's "Start now": this download starts right away, past the schedule window's
     * delay if one was holding it. When every download slot is busy, the download that started
     * most recently steps aside for it — sent back to the front of the queue, right behind this
     * one, so it picks up where it left off as soon as a slot frees. (It used to be "Up next",
     * which only moved the download to the front of the line to wait for the next free slot.)
     * Negative seconds-since-epoch as its place: a later Start now always outranks an earlier one
     * (more negative = sorts first in getQueueFlow's `queueOrder ASC`), within Int range for
     * decades. */
    suspend fun startNow(context: Context, id: String) {
        val allowed = setOf(DownloadStatus.QUEUED, DownloadStatus.SCHEDULED, DownloadStatus.PAUSED)
        val order = -(System.currentTimeMillis() / 1000L).toInt()
        val urlToEnqueue = withDownloadLocks(listOf(id)) {
            val dao = AppDatabase.getDatabase(context).downloadDao()
            val entity = dao.getById(id) ?: return@withDownloadLocks null
            if (entity.status !in allowed) return@withDownloadLocks null
            dao.setForceStart(id, order)
            RandomGaps.unmarkRandomStart(context, id)
            entity.url
        } ?: return
        enqueueWork(
            context, id, urlToEnqueue,
            forceImmediate = true,
            userInitiated = true,
            expectedStatus = allowed,
        )
        makeRoomFor(context, id, order)
        repairOrphanedQueue(context)
    }

    /** The Queue's "Start at…": [id] starts at [at] (epoch millis) — or, with null, goes back to
     * waiting for the schedule window like any other download. A set time replaces the window and
     * Start now for this download (see [DownloadEntity.scheduledAt]); a paused one is sent back to
     * wait for it, and a running one is paused first, keeping what it has downloaded. An explicit
     * request for this download, so it ends a Pause All, like Resume. */
    suspend fun scheduleAt(context: Context, id: String, at: Long?) =
        scheduleAt(context, listOf(id), at)

    /** Batched, lock-protected [scheduleAt] for one or many downloads (avoids TOCTOU races when a
     * QUEUED item starts RUNNING mid-call, and runs a single dispatch + queue repair pass instead
     * of O(N²) repairs across bulk selections). */
    suspend fun scheduleAt(context: Context, ids: List<String>, at: Long?) {
        if (ids.isEmpty()) return
        val allowed = setOf(DownloadStatus.QUEUED, DownloadStatus.SCHEDULED, DownloadStatus.PAUSED)
        val dispatches = withDownloadLocks(ids) {
            val db = AppDatabase.getDatabase(context)
            val dao = db.downloadDao()
            val runningWorkIdsToCancel = mutableListOf<String?>()
            val result = mutableListOf<Dispatch>()
            db.withTransaction {
                for (id in ids) {
                    val live = dao.getById(id) ?: continue
                    if (live.status == DownloadStatus.RUNNING) {
                        if (dao.updateStatusIfIn(live.id, DownloadStatus.PAUSED, listOf(DownloadStatus.RUNNING)) > 0) {
                            dao.resetSpeed(live.id)
                            dao.clearForceStart(live.id)
                            DownloadNotifications.cancel(context, live.id)
                            runningWorkIdsToCancel += live.workRequestId
                        }
                    } else if (live.status !in allowed) {
                        continue
                    }
                    // The user's own time now, not a random one.
                    RandomGaps.unmarkRandomStart(context, live.id)
                    dao.setScheduledAt(live.id, at)
                    result += Dispatch(live.id, live.url, expectedStatus = allowed)
                }
            }
            if (runningWorkIdsToCancel.isNotEmpty()) {
                cancelWorkManagerJobs(context, runningWorkIdsToCancel)
            }
            result
        }
        if (dispatches.isNotEmpty()) {
            enqueueWorkMany(context, dispatches, userInitiated = true)
            repairOrphanedQueue(context)
        }
    }

    /** Frees a slot for [id] when all of them are taken — see [startNow]. Waits until its worker
     * is actually in line at the gate first: freed any earlier, the slot went to whichever worker
     * asked for it next, which could be the very download that was just sent back. */
    private suspend fun makeRoomFor(context: Context, id: String, order: Int) {
        val dao = AppDatabase.getDatabase(context).downloadDao()
        val giveUpAt = System.currentTimeMillis() + 15_000L
        while (!com.comfort.app.worker.DownloadConcurrencyGate.isWaiting(id)) {
            // Already running (a slot was free), or stopped meanwhile: nothing to make room for.
            if (dao.getById(id)?.status != DownloadStatus.QUEUED || System.currentTimeMillis() > giveUpAt) return
            kotlinx.coroutines.delay(200L)
        }
        val limit = GalleryDlPreferences.getEffectiveConcurrentDownloads(context).coerceAtLeast(1)
        val running = dao.getRunningOnce().filter { it.id != id }
        if (running.size < limit) return
        val bumped = running.maxByOrNull { it.downloadStartTime } ?: return
        val stillRunning = withDownloadLock(bumped.id) {
            val current = dao.getById(bumped.id) ?: return@withDownloadLock false
            if (current.status != DownloadStatus.RUNNING) return@withDownloadLock false
            dao.setQueueOrder(bumped.id, order + 1)
            true
        }
        if (!stillRunning) return
        // Its job is cancelled and a new one queued (still RUNNING, so only that row): the same
        // way the schedule window closing sends a running download back to wait.
        enqueueWorkMany(context, listOf(Dispatch(bumped.id, bumped.url, bumped.forceStart, setOf(DownloadStatus.RUNNING))))
    }

    /** Whether the configured schedule window (if any) currently allows downloading — the
     * complement of [scheduleDelayMillis] returning 0, pulled out under its own name for
     * DownloadWorker's own mid-download bleed-over check (see its actualCallback), which reads
     * much more clearly as "are we still inside the window" than "is the delay zero." */
    fun isWithinScheduleWindow(context: Context): Boolean = scheduleDelayMillis(context) == 0L

    /** Exact epoch millis when the configured download window next opens, or null if open right now. */
    fun nextWindowOpenMillis(context: Context, nowMs: Long = System.currentTimeMillis()): Long? {
        if (!GalleryDlPreferences.isScheduleEnabled(context)) return null
        val startMin = GalleryDlPreferences.getScheduleStartMinutes(context).coerceIn(0, 1439)
        val endMin = GalleryDlPreferences.getScheduleEndMinutes(context).coerceIn(0, 1439)
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        return DispatchTiming.nextWindowOpenMillis(startMin, endMin, cal)
    }

    /** Millis until the configured download window next opens, or 0 if downloads are allowed right now. */
    fun scheduleDelayMillis(context: Context, nowMs: Long = System.currentTimeMillis()): Long {
        val openAt = nextWindowOpenMillis(context, nowMs) ?: return 0L
        return (openAt - nowMs).coerceAtLeast(1L)
    }

    private const val SCHEDULE_ALARM_REQUEST_CODE = 1001
    private const val START_AT_ALARM_REQUEST_CODE = 1002

    /** Whether the app can schedule exact Doze-exempt alarms on this device. Always true below
     * Android 12 (API 31); on API 31+, reflects the user's "Alarms & reminders" grant. */
    fun canScheduleExactAlarms(context: Context): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return true
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return alarmManager.canScheduleExactAlarms()
    }

    /** Arms a Doze-exempt wake alarm: uses [AlarmManager.setExactAndAllowWhileIdle] when exact
     * alarms are permitted (wakes right on time instead of being batched by Doze/One UI), and
     * falls back gracefully to [AlarmManager.setAndAllowWhileIdle] otherwise. */
    private fun scheduleWakeAlarm(
        context: Context,
        alarmManager: AlarmManager,
        triggerAtMillis: Long,
        pendingIntent: PendingIntent,
    ) {
        if (canScheduleExactAlarms(context)) {
            try {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                return
            } catch (_: SecurityException) {
                // Permission was revoked right before scheduling — fall back to inexact alarm.
            }
        }
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
    }

    /** [scheduleWindowAlarm]'s backstop for the downloads' own start times ("Start at…"): an alarm
     * at the earliest one still ahead, so Doze can't hold it back past its time. Its own alarm
     * (request code), not the window's: Settings re-arms that one without knowing about these. The
     * same receiver re-submits everything waiting, which starts what's due and re-arms this for the
     * next. Under the same "Use alarm for scheduling" switch; not tied to the window being on. */
    suspend fun scheduleStartAtAlarm(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pendingIntent = PendingIntent.getBroadcast(
            context, START_AT_ALARM_REQUEST_CODE,
            Intent(context, ScheduleAlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val at = if (GalleryDlPreferences.isAlarmSchedulingEnabled(context)) {
            AppDatabase.getDatabase(context).downloadDao().earliestScheduledAt(System.currentTimeMillis())
        } else null
        if (at == null) {
            runCatching { alarmManager.cancel(pendingIntent) }
            return
        }
        runCatching {
            scheduleWakeAlarm(context, alarmManager, at, pendingIntent)
        }.onFailure { e ->
            android.util.Log.w("DownloadDispatcher", "Failed to schedule start-time alarm", e)
        }
    }

    /** Syncs both schedule wake alarms and the periodic queue watchdog with current DB state,
     * cancelling them when no waiting/active downloads remain so the phone isn't woken needlessly. */
    suspend fun syncScheduleAlarmsAndWatchdog(context: Context) {
        runCatching { scheduleWindowAlarm(context) }
        runCatching { scheduleStartAtAlarm(context) }
        runCatching { syncQueueWatchdog(context) }
    }

    /** (Re)arms — or cancels — the exact-alarm backstop for the Schedule window, ported from
     * YTDLnis's own "Use alarm for scheduling" toggle. WorkManager's setInitialDelay() is a plain
     * countdown with no concept of an absolute wake time; Doze/App Standby can defer a
     * long-delayed job well past its intended fire time, silently pushing a "start at 1am"
     * schedule to whenever the OS next lets the app wake for maintenance. Uses
     * setExactAndAllowWhileIdle() when Alarms & reminders is granted (falling back to
     * setAndAllowWhileIdle() otherwise) so ScheduleAlarmReceiver wakes the device on time. */
    suspend fun scheduleWindowAlarm(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pendingIntent = PendingIntent.getBroadcast(
            context, SCHEDULE_ALARM_REQUEST_CODE,
            Intent(context, ScheduleAlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (!GalleryDlPreferences.isScheduleEnabled(context) || !GalleryDlPreferences.isAlarmSchedulingEnabled(context)) {
            runCatching { alarmManager.cancel(pendingIntent) }
            return
        }
        val hasWaiting = runCatching { AppDatabase.getDatabase(context).downloadDao().hasWindowScheduled() }.getOrDefault(false)
        if (!hasWaiting) {
            runCatching { alarmManager.cancel(pendingIntent) }
            return
        }
        val now = System.currentTimeMillis()
        val openAt = nextWindowOpenMillis(context, now)
        if (openAt == null || openAt - now <= DispatchTiming.EARLY_WAKE_GRACE_MS) {
            // Already inside the window (or within the early-wake grace window where due items
            // were already dispatched) — don't arm a duplicate alarm seconds from now.
            runCatching { alarmManager.cancel(pendingIntent) }
            return
        }
        runCatching {
            scheduleWakeAlarm(context, alarmManager, openAt, pendingIntent)
        }.onFailure { e ->
            android.util.Log.w("DownloadDispatcher", "Failed to schedule window alarm", e)
        }
    }
}
