package com.comfort.app.viewmodel

import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.transform

import android.app.Application
import android.net.Uri
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.comfort.app.data.AppDatabase
import com.comfort.app.data.DownloadDispatcher
import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.util.MediaShape
import com.comfort.app.util.MediaShapes
import com.comfort.app.util.MediaStoreHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class DownloadsViewModel(application: Application) : AndroidViewModel(application) {
    private val dao = AppDatabase.getDatabase(application).downloadDao()
    private val shapeCache = ConcurrentHashMap<String, MediaShape>()
    private val isScanning = AtomicBoolean(false)
    private val rescanRequested = AtomicBoolean(false)

    // Both lists at most every LIST_UPDATE_MS (the first change at once): a batch — 200 scheduled
    // downloads let go when their window opens, a Retry All, many finishing together — is one
    // status write per download, and each used to rebuild the Queue/Library and recount its tabs.
    // Progress lines only arrive about once a second anyway.
    private val rawHistoryFlow: StateFlow<List<DownloadEntity>> = dao.getHistoryFlow()
        .throttleLatest(LIST_UPDATE_MS)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val rawDeletedFlow: StateFlow<List<DownloadEntity>> = dao.getDeletedFlow()
        .throttleLatest(LIST_UPDATE_MS) // a deleted-files scan or bulk delete is a burst too
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val rawQueueFlow: StateFlow<List<DownloadEntity>> = dao.getQueueFlow()
        .throttleLatest(LIST_UPDATE_MS)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // Optimistic-hide set shared by every screen's undoable delete (see hideForDeletion() below)
    // — an id sits here for the window between the user tapping delete and either the Undo
    // Snackbar timing out (confirmDelete() actually removes it) or the user tapping Undo
    // (cancelDeletion() un-hides it), *and* for the brief window bulk deletes need between
    // tapping and each sequential disk I/O finishing. Every list below filters through it, not
    // just the queue — the Library screen's better-interface review found the exact same
    // no-confirmation/no-undo HIGH finding already fixed here for the Queue screen.
    private val _deletingIds = MutableStateFlow<Set<String>>(emptySet())

    // Private downloads (PrivateVault) are in it only while unlocked: then the Library's Private
    // filter, the viewer and Share reach them; locked, nothing in the app shows them.
    val historyFlow: StateFlow<List<DownloadEntity>> = combine(rawHistoryFlow, _deletingIds, com.comfort.app.data.PrivateVault.unlocked) { history, deleting, unlocked ->
        history.filter { (unlocked || !it.isPrivate) && it.id !in deleting }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** How many private downloads there are (the Library shows its Private filter when there are
     * any), known while they're locked too. Directly from Room (unthrottled) so the Private chip
     * appears immediately after moving the first item to Private. */
    val privateCount: StateFlow<Int> = dao.getPrivateCountFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** Each Library item's shape and length (MediaShapes), by download id — what the grid sizes
     * its tiles and duration badges from. Read from MediaStore off the main thread; an audio
     * download's cover art gives the shape and its real file (mediaUri) the length. Cached to
     * avoid re-parsing MediaStore for existing items across emissions.
     *
     * Throttled: rawHistoryFlow and rawDeletedFlow are each throttled individually, but combine()
     * still fires on every upstream emission — both can fire within the same throttle window and
     * produce two back-to-back Map emissions. A single .throttleLatest() after combine() collapses
     * those bursts before the expensive IO block runs and before the UI recomputes grid layout. */
    val mediaShapes: StateFlow<Map<String, MediaShape>> = combine(rawHistoryFlow, rawDeletedFlow) { history, deleted -> history + deleted }
        .throttleLatest(LIST_UPDATE_MS)
        .map { items ->
            withContext(Dispatchers.IO) {
                val currentIds = items.map { it.id }.toSet()
                shapeCache.keys.retainAll(currentIds)
                val uncached = items.filter { !shapeCache.containsKey(it.id) }
                if (uncached.isNotEmpty()) {
                    val urisToWarm = uncached.flatMap { listOfNotNull(it.thumbnailPath, it.mediaUri) }
                    MediaShapes.warm(getApplication(), urisToWarm)
                }
                items.mapNotNull { item ->
                    val cached = shapeCache[item.id]
                    if (cached != null) return@mapNotNull item.id to cached
                    val shape = item.thumbnailPath?.let { MediaShapes.of(getApplication(), it) } ?: return@mapNotNull null
                    val duration = item.mediaUri?.let { MediaShapes.of(getApplication(), it)?.durationMs } ?: shape.durationMs
                    val resolved = shape.copy(durationMs = duration)
                    shapeCache[item.id] = resolved
                    item.id to resolved
                }.toMap()
            }
        }
        // Start warming tile dimensions on Dispatchers.IO as soon as Room emits history on launch,
        // so Library's grid already has every tile's shape on frame 0 instead of re-laying out after open.
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    // Private ones only while private downloads are unlocked, as in historyFlow: a private download
    // deleted from the phone showed its title and picture under Deleted with them locked.
    val deletedFlow: StateFlow<List<DownloadEntity>> = combine(rawDeletedFlow, _deletingIds, com.comfort.app.data.PrivateVault.unlocked) { deleted, deleting, unlocked ->
        deleted.filter { (unlocked || !it.isPrivate) && it.id !in deleting }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // What a bulk action looks like from the moment it's tapped. Even in one pass, Retry All on 100
    // downloads takes WorkManager a moment, and the Queue used to show it as it happened: cards
    // leaving a few at a time, the list shuffling under them, the tab counts ticking over. With
    // these, every card moves at once, in one animation, and the database catching up changes
    // nothing on screen. An entry ends once its row has left [PendingMove.from] (see init) — the
    // database has it now, or something else happened to the download — or when its action didn't
    // apply to it, or after PENDING_MOVE_TIMEOUT_MS whatever happened.
    private val _pendingMoves = MutableStateFlow<Map<String, PendingMove>>(emptyMap())

    // With the running downloads' bytes and speed from memory (LiveProgress), not the database —
    // throttled like the lists: a few downloads report several times a second between them.
    private val liveProgress = com.comfort.app.data.LiveProgress.live.throttleLatest(LIST_UPDATE_MS)

    val queueFlow: StateFlow<List<DownloadEntity>> = combine(rawQueueFlow, _deletingIds, _pendingMoves, liveProgress) { queue, deleting, pending, live ->
        queueRows(queue, deleting, pending, live)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** [queueFlow] as the screens show it: with private downloads locked, a private one is
     * "Private download", without its link, picture or names, as its notification is. It stays in
     * the Queue (a running download that vanished would look lost), and its buttons work: they act
     * by id. The actions here use [queueFlow], which keeps what they need (Retry All re-queues each
     * link). Before, a private download's title and cover showed in the Queue with them locked. */
    // The running downloads' ids in the order they started (runningInStartOrder).
    private var runningOrder: List<String> = emptyList()

    val queueShownFlow: StateFlow<List<DownloadEntity>> = combine(queueFlow, com.comfort.app.data.PrivateVault.unlocked) { rows, unlocked ->
        val queue = runningInStartOrder(rows, runningOrder).also { runningOrder = it.second }.first
        if (unlocked || queue.none { it.isPrivate }) queue
        else {
            val label = getApplication<Application>().getString(com.comfort.app.R.string.private_download)
            queue.map { if (it.isPrivate) maskedPrivate(it, label) else it }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        // Ends each pending move once its row has left the status(es) it bridges. Only watches
        // the queue while there are any.
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        viewModelScope.launch {
            _pendingMoves
                .flatMapLatest { pending -> if (pending.isEmpty()) emptyFlow() else rawQueueFlow }
                .collect { queue ->
                    val status = queue.associate { it.id to it.status }
                    _pendingMoves.update { pending -> pending.filter { (id, move) -> move.matches(status[id]) } }
                }
        }
    }

    /** Puts [ids] on hold, and only those: selected in the In Queue tab, they don't start until
     * they're no longer selected (DownloadConcurrencyGate.hold). */
    fun holdQueued(ids: Set<String>) = com.comfort.app.worker.DownloadConcurrencyGate.hold(ids)

    /** Shows [moves] on the Queue from now on, until they end (see [_pendingMoves]). */
    private fun showPendingMoves(moves: Map<String, PendingMove>) {
        if (moves.isEmpty()) return
        _pendingMoves.update { it + moves }
        val bridged = moves.filterValues { it.bridge != null }
        val plain = moves.filterValues { it.bridge == null }
        if (bridged.isNotEmpty()) {
            viewModelScope.launch {
                kotlinx.coroutines.delay(BRIDGE_RUNNING_TIMEOUT_MS)
                endPendingMoves(bridged)
            }
        }
        if (plain.isNotEmpty()) {
            viewModelScope.launch {
                kotlinx.coroutines.delay(PENDING_MOVE_TIMEOUT_MS)
                endPendingMoves(plain)
            }
        }
    }

    /** Which of [candidates] (already known to dispatch immediately rather than pause/schedule)
     * will acquire a concurrency slot right away and jump straight to RUNNING. */
    private fun immediateRunIds(
        candidates: List<DownloadEntity>,
        excludeIds: Set<String>,
        canBumpRunning: Boolean = false,
        forced: (DownloadEntity) -> Boolean = { it.forceStart },
    ): Set<String> {
        if (candidates.isEmpty()) return emptySet()
        val context = getApplication<Application>()
        val networkOk = com.comfort.app.util.downloadNetwork(context) == com.comfort.app.util.DownloadNetwork.OK
        val snapshot = queueFlow.value
        val running = snapshot.filter { it.status == DownloadStatus.RUNNING }
        val existingQueued = snapshot.count { it.status == DownloadStatus.QUEUED && it.id !in excludeIds }
        val limit = GalleryDlPreferences.getEffectiveConcurrentDownloads(context).coerceAtLeast(1)
        return predictImmediateRunIds(
            candidates = candidates,
            running = running,
            existingQueuedCount = existingQueued,
            concurrencyLimit = limit,
            networkOk = networkOk,
            canBumpRunning = canBumpRunning,
            isPaced = { entity ->
                com.comfort.app.worker.PacingGate.groupFor(
                    context, entity.id, forced(entity), entity.scheduledAt,
                ) != null
            },
            laneOf = { entity ->
                com.comfort.app.worker.instagramAccountLane(context, entity.url, entity.engineOverride)
            },
        )
    }

    /** Runs the bulk [action] behind [moves]; it returns the ids it changed, and the moves for the
     * rest end there (all of them if it fails). The changed ones end once the Queue shows them. */
    private suspend fun settlePendingMoves(moves: Map<String, PendingMove>, action: suspend () -> Set<String>) {
        val changed = try {
            action()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            android.util.Log.e("DownloadsViewModel", "Bulk action failed", e)
            emptySet()
        }
        endPendingMoves(moves.filterKeys { it !in changed })
    }

    /** Ends these moves, unless a later action has already replaced one. */
    private fun endPendingMoves(moves: Map<String, PendingMove>) {
        if (moves.isEmpty()) return
        _pendingMoves.update { pending -> pending.filterNot { (id, move) -> moves[id] === move } }
    }

    /** The downloads [ids] as the Queue shows them, in its order. */
    private fun queuedRows(ids: Collection<String>): List<DownloadEntity> {
        val wanted = ids.toSet()
        return queueFlow.value.filter { it.id in wanted }
    }

    private val globalPauseMutex = kotlinx.coroutines.sync.Mutex()

    private val _isGloballyPaused = MutableStateFlow(GalleryDlPreferences.isGloballyPaused(application))
    val isGloballyPaused: StateFlow<Boolean> = _isGloballyPaused.asStateFlow()

    // Keeps _isGloballyPaused in step with the stored flag when something other than
    // pauseAll()/resumeAll() changes it — DownloadDispatcher.enqueueWork() clears it when the
    // user starts a single download (a card's Continue, or the paused notification's Resume with
    // no Activity around). Held in a field: SharedPreferences only keeps listeners weakly.
    private val globalPauseListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        _isGloballyPaused.value = GalleryDlPreferences.isGloballyPaused(application)
    }
    private val globalPausePrefs = application.getSharedPreferences(GalleryDlPreferences.PREFS_NAME, android.content.Context.MODE_PRIVATE)
        .also { it.registerOnSharedPreferenceChangeListener(globalPauseListener) }

    override fun onCleared() {
        globalPausePrefs.unregisterOnSharedPreferenceChangeListener(globalPauseListener)
        super.onCleared()
    }

    /** Drives the "ongoing download" badge on the Library tab and the Queue icon. */
    val hasActiveDownloads: StateFlow<Boolean> = queueFlow
        .map { list -> list.any { it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val activeDownloadsCount: StateFlow<Int> = queueFlow
        .map { list -> list.count { it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** Library's own "Duplicates" filter — see DuplicateAttempt's doc comment for what these
     * actually are (a link that "Prevent duplicate downloads" recognized as already queued/
     * running/finished, so nothing was actually re-downloaded). */
    val duplicateAttemptsFlow: StateFlow<List<com.comfort.app.data.DuplicateAttempt>> = combine(
        dao.getDuplicateAttemptsFlow(),
        dao.getPrivateIdsFlow(),
        com.comfort.app.data.PrivateVault.unlocked,
    ) { attempts, privateIds, unlocked ->
        if (unlocked) attempts
        else {
            val privateSet = privateIds.toHashSet()
            val ctx = getApplication<Application>()
            attempts.filter { attempt ->
                attempt.originalDownloadId !in privateSet &&
                    attempt.thumbnailPath?.let { com.comfort.app.data.PrivateVault.isPrivateUri(ctx, it) } != true
            }
        }
    }
        .throttleLatest(LIST_UPDATE_MS) // a deleted-files scan or bulk delete is a burst too
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The "Redownload" action on a Duplicates entry — same forceDuplicate escape hatch the share
     * sheet's own Snackbar action uses, then clears this specific log entry since it's been acted
     * on (a fresh, real download now exists for this URL; there's nothing left to "resolve"). */
    fun redownloadDuplicate(attempt: com.comfort.app.data.DuplicateAttempt) {
        viewModelScope.launch {
            DownloadDispatcher.enqueueDownload(getApplication(), attempt.url, attempt.title, forceDuplicate = true)
            dao.deleteDuplicateAttempt(attempt.id)
        }
    }

    /** Bulk "Redownload" from the Duplicates multi-select bar — enqueues each selected attempt
     * past the duplicate check and clears their audit entries in batches. */
    fun redownloadDuplicates(attempts: Collection<com.comfort.app.data.DuplicateAttempt>) {
        if (attempts.isEmpty()) return
        val snapshot = attempts.toList()
        viewModelScope.launch {
            val context = getApplication<Application>()
            snapshot.forEach { attempt ->
                DownloadDispatcher.enqueueDownload(context, attempt.url, attempt.title, forceDuplicate = true)
            }
            snapshot.map { it.id }.chunked(500).forEach { chunk ->
                dao.deleteDuplicateAttempts(chunk)
            }
        }
    }

    /** "Download again" on a download whose file was deleted from the phone: a fresh download of
     * the same link (past the duplicate check, which would otherwise stop it), replacing the old
     * entry. */
    fun redownloadDeleted(id: String) {
        viewModelScope.launch {
            val context = getApplication<Application>()
            val entity = dao.getById(id) ?: return@launch
            // A private one stays private.
            DownloadDispatcher.enqueueDownload(context, entity.url, entity.title, forceDuplicate = true, isPrivate = entity.isPrivate)
            DownloadDispatcher.deleteDownload(context, id)
        }
    }

    fun dismissDuplicateAttempt(id: String) {
        viewModelScope.launch { dao.deleteDuplicateAttempt(id) }
    }

    /** Bulk "Remove" from the Duplicates multi-select bar. */
    fun dismissDuplicateAttempts(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val snapshot = ids.toList()
        viewModelScope.launch {
            snapshot.chunked(500).forEach { chunk ->
                dao.deleteDuplicateAttempts(chunk)
            }
        }
    }

    /** Pauses every currently running/queued download and holds any added afterwards until resumed. */
    fun pauseAll() {
        // pauseAllLocked's frozen order too, so nothing moves again once the database has it.
        val active = queueFlow.value.filter { it.status in PAUSABLE }
        val frozen = frozenFront(active)
        val front = frozen.withIndex().associate { (index, entity) -> entity.id to index - frozen.size }
        showPendingMoves(pauseMoves(active).mapValues { (id, move) ->
            val order = front[id] ?: return@mapValues move
            PendingMove(move.from) { move.apply(it).copy(queueOrder = order) }
        })
        viewModelScope.launch {
            // One at a time with resumeAll(): the FAB flips the instant the flag changes, so a quick
            // Pause→Resume used to run both loops interleaved — Resume re-enqueued the rows Pause
            // had already handled while Pause went on to pause the rest, leaving a mix of running
            // and paused rows with the button saying "Pause".
            globalPauseMutex.withLock { pauseAllLocked() }
        }
    }

    /** The block of [active] (in queue order) that Pause All renumbers to the front: what's
     * running, then the "Up next" ones — see pauseAllLocked. */
    private fun frozenFront(active: List<DownloadEntity>): List<DownloadEntity> =
        active.filter { it.status == DownloadStatus.RUNNING } +
            active.filter { it.status != DownloadStatus.RUNNING && it.queueOrder < 0 }

    private suspend fun pauseAllLocked() {
        val context = getApplication<Application>()
        // Set *before* the loop below, not after — pauseDownload() calls repairOrphanedQueue()
        // internally, which only fast-exits once GalleryDlPreferences.isGloballyPaused(context)
        // is already true. Setting the flag after the loop meant every single pauseDownload()
        // call in a large selection ran repairOrphanedQueue()'s full DB+WorkManager inspection
        // instead of skipping it — real thrashing reproduced against a 50-item queue.
        _isGloballyPaused.value = true
        GalleryDlPreferences.setGloballyPaused(context, true)
        val active = dao.getActiveInQueueOrderOnce()
            .filter { it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.SCHEDULED }
        // Freeze the current order so Resume All brings everything back exactly like this: the
        // download(s) running right now first, then the "Up next" ones, then everything else.
        // Only that front block needs renumbering (into -n..-1, ahead of every plain queued
        // download's 0); the rest is already ordered by dateAdded and is left untouched. This
        // only fixes the *order* — whether a row bypasses the schedule window is its separate
        // forceStart flag, which Pause All leaves alone, so a download that was running before the
        // pause still waits for the window on resume if it's closed by then.
        val front = frozenFront(active)
        front.forEachIndexed { index, entity -> dao.setQueueOrder(entity.id, index - front.size) }
        // notify = false — a per-item "Paused" notification for every download in a large
        // queue would turn one "Pause All" tap into a stack of individual notifications.
        DownloadDispatcher.pauseDownloads(context, active.map { it.id }, notify = false)
    }

    /** Resumes everything held by pauseAll(), including downloads added while paused. */
    fun resumeAll() {
        viewModelScope.launch {
            globalPauseMutex.withLock {
                val context = getApplication<Application>()
                _isGloballyPaused.value = false
                GalleryDlPreferences.setGloballyPaused(context, false)
                val held = dao.getActiveInQueueOrderOnce()
                    .filter { it.status == DownloadStatus.PAUSED || (it.status == DownloadStatus.QUEUED && it.workRequestId == null) }
                // In queue order (see pauseAll's frozen order) — these used to be launched
                // concurrently, which appended them to WorkManager's per-slot chains in whatever
                // order the coroutines happened to finish, so downloads came back in a shuffled
                // order (reported live). enqueueWorkMany() sets the actual QUEUED/SCHEDULED status
                // once it knows the delay. Only an explicit "Up next" (forceStart) skips the schedule
                // window, same as DownloadDispatcher.repairIfJobDead treats it.
                val paused = held.filter { it.status == DownloadStatus.PAUSED }
                val predicted = paused.associate { entity ->
                    entity.id to DownloadDispatcher.predictedDispatchStatus(
                        context,
                        forceImmediate = entity.forceStart,
                        scheduledAt = entity.scheduledAt,
                        status = entity.status,
                        url = entity.url,
                    )
                }
                val directRun = immediateRunIds(
                    candidates = paused.filter { predicted[it.id] == DownloadStatus.QUEUED },
                    excludeIds = held.mapTo(HashSet()) { it.id },
                )
                val moves = paused.associate { entity ->
                    val runNow = entity.id in directRun
                    val status = if (runNow) DownloadStatus.RUNNING else predicted.getValue(entity.id)
                    entity.id to PendingMove(
                        from = entity.status,
                        bridge = if (runNow) DownloadStatus.QUEUED else null,
                    ) { it.copy(status = status) }
                }
                showPendingMoves(moves)
                settlePendingMoves(moves) {
                    DownloadDispatcher.enqueueWorkMany(context, held.map { entity ->
                        DownloadDispatcher.Dispatch(
                            entity.id, entity.url,
                            forceImmediate = entity.forceStart,
                            expectedStatus = setOf(DownloadStatus.PAUSED, DownloadStatus.QUEUED),
                        )
                    })
                }
            }
        }
    }

    fun pauseDownload(id: String) = pauseDownloads(listOf(id))

    /** A card's Pause, or the selection bar's for every selected download. */
    fun pauseDownloads(ids: Collection<String>) {
        val rows = queuedRows(ids)
        val moves = pauseMoves(rows)
        showPendingMoves(moves)
        viewModelScope.launch {
            settlePendingMoves(moves) { DownloadDispatcher.pauseDownloads(getApplication(), rows.map { it.id }) }
        }
    }

    private fun pauseMoves(rows: List<DownloadEntity>): Map<String, PendingMove> {
        val dbStatus = rawQueueFlow.value.associate { it.id to it.status }
        return rows.filter { it.status in PAUSABLE }.associate { entity ->
            val actual = dbStatus[entity.id]
            entity.id to PendingMove(
                from = entity.status,
                bridge = actual?.takeIf { it != entity.status && it in PAUSABLE },
            ) { it.copy(status = DownloadStatus.PAUSED, speedMbs = 0f) }
        }
    }

    fun cancelDownload(id: String) {
        // A comic chapter downloading: the first Cancel stops it and packs the pages already here
        // into its .cbz (ComicFinish); a second, while that runs, cancels for real.
        val row = queuedRows(listOf(id)).firstOrNull()
        if (row != null && row.status == DownloadStatus.RUNNING && !com.comfort.app.data.ComicFinish.isRequested(id) &&
            com.comfort.app.data.ComicSites.packs(getApplication(), row.url)
        ) {
            com.comfort.app.data.ComicFinish.request(id)
            return
        }
        com.comfort.app.data.ComicFinish.clear(id)
        cancelDownloads(listOf(id))
    }

    /** A card's Cancel, or the selection bar's for every selected download. */
    fun cancelDownloads(ids: Collection<String>) {
        val rows = queuedRows(ids)
        val dbStatus = rawQueueFlow.value.associate { it.id to it.status }
        val moves = rows.filter { it.status in PAUSABLE || it.status == DownloadStatus.PAUSED }
            .associate { entity ->
                val actual = dbStatus[entity.id]
                entity.id to PendingMove(
                    from = entity.status,
                    bridge = actual?.takeIf { it != entity.status && (it in PAUSABLE || it == DownloadStatus.PAUSED) },
                ) { it.copy(status = DownloadStatus.CANCELLED, speedMbs = 0f, erroredAt = System.currentTimeMillis()) }
            }
        showPendingMoves(moves)
        viewModelScope.launch {
            settlePendingMoves(moves) { DownloadDispatcher.cancelDownloads(getApplication(), rows.map { it.id }) }
        }
    }

    /** A card's Retry/Continue, or "Download the missing items" on a finished one. */
    fun retryDownload(id: String) = retryDownloads(listOf(id))

    /** How many of each multi-item download's files have been deleted from the phone since they
     * were saved, by download id (only the ones with any): the Library counts what's left and
     * offers "Download missing items". See [refreshDeleted]. */
    private val _deletedCounts = com.comfort.app.data.DeletedFiles.counts
    private val deletedCheck = kotlinx.coroutines.sync.Mutex()

    /** Checks the Library's multi-item downloads for deleted files: when the Library shows (files
     * get deleted elsewhere, meanwhile) and when its downloads change. */
    fun refreshDeleted() {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val due = com.comfort.app.data.LibrarySettings.dueForClearing(context, dao.getDeletedOnce().map { it.id })
            due.forEach { DownloadDispatcher.deleteDownload(context, it) }
        }
        viewModelScope.launch(Dispatchers.IO) {
            deletedCheck.withLock {
                val historySnapshot = dao.getHistoryOnce()
                val multi = historySnapshot.filter { it.status == DownloadStatus.FINISHED && it.downloadedItems > 1 }.map { it.id }
                if (multi.isEmpty()) { _deletedCounts.value = emptyMap(); return@withLock }
                var files = multi.chunked(500).flatMap { dao.savedFiles(it) }
                // Names for older saves first (once each), so a thumbnail deleted later is known.
                if (files.any { it.path == null }) {
                    com.comfort.app.data.DeletedFiles.fillNames(getApplication(), files)
                    files = multi.chunked(500).flatMap { dao.savedFiles(it) }
                }
                val byDownload = files.groupBy { it.downloadId }
                // Lyrics, subtitles and a song's saved thumbnail aren't items: taken off a count that
                // included them (only where the count is still every saved file, so it's done once;
                // a new download's song cover is counted as it arrives and comes off here).
                val historyById = historySnapshot.associateBy { it.id }
                for ((id, saved) in byDownload) {
                    val sidecars = saved.count {
                        com.comfort.app.data.DeletedFiles.isSidecarName(it.path) || com.comfort.app.data.DeletedFiles.isSongCover(it, saved)
                    }
                    if (sidecars == 0) continue
                    val entity = historyById[id] ?: continue
                    if (entity.downloadedItems == saved.size) dao.setDownloadedItems(id, saved.size - sidecars)
                }
                val gone = com.comfort.app.data.DeletedFiles.missing(getApplication(), files)
                // A video's saved thumbnail, lyrics or subtitles deleted: not a missing item.
                _deletedCounts.value = gone
                    .filterNot { com.comfort.app.data.DeletedFiles.isCompanion(it, byDownload[it.downloadId].orEmpty()) }
                    .groupingBy { it.downloadId }.eachCount()
                // A card whose picture was a deleted file shows the first of its files that's
                // left (it went blank, and opened on the Library's first item).
                val goneUris = gone.mapTo(HashSet(gone.size * 2)) { it.uri }
                for (entity in historySnapshot) {
                    val thumb = entity.thumbnailPath ?: continue
                    if (entity.isAudio || thumb !in goneUris) continue
                    val left = byDownload[entity.id].orEmpty().sortedBy { it.position }.firstOrNull { it.uri !in goneUris } ?: continue
                    dao.setThumbnail(entity.id, left.uri)
                    if (entity.mediaUri == thumb) dao.setMediaUri(entity.id, left.uri)
                }
            }
        }
    }

    /** "Download missing items": the files deleted from the phone are fetched again, and only
     * those (DeletedFiles.prepareRedownload); a download whose items failed runs again as before. */
    fun downloadMissing(id: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val gone = com.comfort.app.data.DeletedFiles.missing(getApplication(), dao.savedFiles(id))
                com.comfort.app.data.DeletedFiles.prepareRedownload(getApplication(), id, gone)
            }
            _deletedCounts.update { it - id }
            retryDownloads(listOf(id))
        }
    }

    /** The selection bar's Retry/Resume: each selected card's own, as one dispatch in the order
     * they're listed. A tap on these cards — starts them even while "Pause All" holds everything
     * else. */
    fun retryDownloads(ids: Collection<String>) {
        val listed = queuedRows(ids)
        val missing = ids.toSet() - listed.map { it.id }.toSet()
        if (missing.isEmpty()) {
            dispatchRetries(listed, userInitiated = true)
            return
        }
        // A finished download ("Download the missing items") isn't on the Queue.
        viewModelScope.launch {
            val fetched = missing.toList().chunked(500).flatMap { dao.getByIds(it) }
            dispatchRetries(listed + fetched, userInitiated = true)
        }
    }

    /** Jumps a QUEUED/SCHEDULED download to the front of the line and past any schedule-window
     * wait — the "Start now" button on a waiting download. */
    fun startNow(id: String) = startNow(listOf(id))

    /** One setting the Queue's bulk edit changes: [value] an enum's name, or null to follow
     * Settings. A setting left as it is has no Change. */
    data class Change(val value: String?)

    /** The Queue's bulk edit: the changed settings, on every one of [ids] that hasn't started
     * (running ones are left alone, their engine already has its options). Each takes them when it
     * next starts. */
    fun editDownloads(ids: Collection<String>, quality: Change?, outputFormat: Change?, audioFormat: Change?) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val waiting = ids.distinct().chunked(500)
                .flatMap { dao.getByIds(it) }
                .filter { it.status != DownloadStatus.RUNNING }
                .map { it.id }
            if (waiting.isEmpty()) return@launch
            quality?.let { dao.setVideoQuality(waiting, it.value) }
            outputFormat?.let { dao.setOutputFormat(waiting, it.value) }
            audioFormat?.let { dao.setAudioFormat(waiting, it.value) }
        }
    }

    /** Start now for each of [ids] (the Scheduled tab's selection bar), in the order given. */
    fun startNow(ids: Collection<String>) {
        // Shown in their new place at once: the database gets the "up next" order first and the
        // status after it, so a card at the bottom of a long Scheduled list slid up to the top of
        // it before leaving for In Queue (reported live).
        val order = -(System.currentTimeMillis() / 1000L).toInt()
        val waiting = setOf(DownloadStatus.SCHEDULED, DownloadStatus.PAUSED, DownloadStatus.QUEUED)
        val byId = queueFlow.value.filter { it.id in ids && it.status in waiting }.associateBy { it.id }
        val targets = ids.mapNotNull { byId[it] }
        val directRun = immediateRunIds(
            candidates = targets,
            excludeIds = targets.mapTo(HashSet()) { it.id },
            canBumpRunning = true,
            forced = { true },
        )
        showPendingMoves(targets.associate { entity ->
            val runNow = entity.id in directRun
            val targetStatus = if (runNow) DownloadStatus.RUNNING else DownloadStatus.QUEUED
            entity.id to PendingMove(
                from = entity.status,
                bridge = if (runNow) DownloadStatus.QUEUED else null,
            ) {
                it.copy(status = targetStatus, queueOrder = order, forceStart = true)
            }
        })
        viewModelScope.launch {
            ids.forEach { DownloadDispatcher.startNow(getApplication(), it) }
        }
    }

    /** The Queue's "Start at…": [id] starts at [at] (epoch millis), or with null waits for the
     * schedule window again — see DownloadDispatcher.scheduleAt. */
    fun scheduleAt(id: String, at: Long?) = scheduleAt(listOf(id), at)

    /** [scheduleAt] for several at once (a selection in the Queue), in the order they're listed:
     * all at [at], or none timed (null). */
    fun scheduleAt(ids: Collection<String>, at: Long?) {
        val rows = queuedRows(ids)
        val futureAt = at?.takeIf { it > System.currentTimeMillis() }
        if (futureAt != null) {
            // A running download stops through PAUSED before becoming SCHEDULED
            // (DownloadDispatcher.scheduleAt); bridge PAUSED so it moves straight to Scheduled.
            val moving = setOf(DownloadStatus.RUNNING, DownloadStatus.QUEUED, DownloadStatus.PAUSED)
            val dbStatus = rawQueueFlow.value.associate { it.id to it.status }
            showPendingMoves(rows.filter { it.status in moving }.associate { entity ->
                val actual = dbStatus[entity.id]
                val bridge = when {
                    entity.status == DownloadStatus.RUNNING || actual == DownloadStatus.RUNNING -> DownloadStatus.PAUSED
                    actual != null && actual != entity.status && actual in moving -> actual
                    else -> null
                }
                entity.id to PendingMove(
                    from = entity.status,
                    bridge = bridge,
                ) { it.copy(status = DownloadStatus.SCHEDULED, scheduledAt = futureAt, speedMbs = 0f) }
            })
        }
        val order = rows.map { it.id }
        viewModelScope.launch {
            DownloadDispatcher.scheduleAt(getApplication(), order + (ids - order.toSet()), at)
        }
    }

    /** The "Retry All" FAB on the Queue screen's Errored/Cancelled filter tabs. */
    fun retryAll(status: DownloadStatus) {
        dispatchRetries(queueFlow.value.filter { it.status == status }, userInitiated = false)
    }

    /** Retries/resumes [rows] as one dispatch, in this order. A retried failure goes to the back of
     * the queue — listed last and run last (see DownloadDao.moveToQueueEnd) — keeping the order
     * they're listed in relative to each other (1 ms apart). A paused/cancelled card's resume keeps
     * its place. */
    private fun dispatchRetries(rows: List<DownloadEntity>, userInitiated: Boolean) {
        if (rows.isEmpty()) return
        val context = getApplication<Application>()
        val now = System.currentTimeMillis()
        // A retried failure loses any "Up next" mark (moveToQueueEnd clears it), and so does a
        // pause (DownloadDispatcher.pauseDownloads): resumed, it waits for a closed window again.
        fun forced(entity: DownloadEntity) = entity.forceStart && entity.status != DownloadStatus.ERRORED
        val dispatches = rows.mapIndexed { index, entity ->
            DownloadDispatcher.Dispatch(
                entity.id, entity.url,
                forceImmediate = forced(entity),
                // Each as it was listed: one that has changed since (finished, failed again,
                // deleted) is left as it is.
                expectedStatus = setOf(entity.status),
                moveToQueueEndAt = if (entity.status == DownloadStatus.ERRORED) now + index else null,
            )
        }
        val predicted = rows.zip(dispatches).associate { (entity, dispatch) ->
            entity.id to DownloadDispatcher.predictedDispatchStatus(
                context,
                forceImmediate = dispatch.forceImmediate,
                userInitiated = userInitiated,
                scheduledAt = entity.scheduledAt,
                status = entity.status,
                url = entity.url,
            )
        }
        val directRun = immediateRunIds(
            candidates = rows.filter { predicted[it.id] == DownloadStatus.QUEUED },
            excludeIds = rows.mapTo(HashSet()) { it.id },
            forced = ::forced,
        )
        val moves = rows.zip(dispatches).associate { (entity, dispatch) ->
            val queueEnd = dispatch.moveToQueueEndAt
            val runNow = entity.id in directRun
            val status = if (runNow) DownloadStatus.RUNNING else predicted.getValue(entity.id)
            entity.id to PendingMove(
                from = entity.status,
                bridge = if (runNow) DownloadStatus.QUEUED else null,
            ) { row ->
                if (queueEnd == null) row.copy(status = status)
                else row.copy(status = status, queueOrder = 0, forceStart = false, dateAdded = queueEnd)
            }
        }
        showPendingMoves(moves)
        viewModelScope.launch {
            settlePendingMoves(moves) { DownloadDispatcher.enqueueWorkMany(context, dispatches, userInitiated) }
        }
    }

    /** First half of an undoable delete, shared by every screen with a delete action (Queue,
     * Library) (code review: a destructive delete with no confirmation or undo anywhere was a
     * HIGH finding on both). Hides the given ids from [queueFlow]/[historyFlow]/[deletedFlow]
     * immediately via [_deletingIds], but — unlike [confirmDelete]/[deleteDownloads] — touches
     * nothing in the database. The caller (a Snackbar's own "Undo" window) decides afterward
     * whether to actually go through with [confirmDelete] or reverse this with [cancelDeletion];
     * nothing here is irreversible on its own. */
    fun hideForDeletion(ids: Set<String>) {
        if (ids.isEmpty()) return
        // Marked leaving first, so their cards fade out and the rest close up (as for files deleted
        // outside the app, scanForDeletedMedia); hidden a moment later, once the lists have seen it.
        com.comfort.app.data.DeletedFiles.leaving.update { it + ids }
        // 120 ms: also the viewer's page fading out (MediaViewerScreen) before it's dropped.
        hiding[ids] = viewModelScope.launch {
            kotlinx.coroutines.delay(120)
            _deletingIds.update { it + ids }
        }
        viewModelScope.launch {
            kotlinx.coroutines.delay(1500)
            com.comfort.app.data.DeletedFiles.leaving.update { it - ids }
        }
    }

    /** [hideForDeletion]'s hiding of [ids], still to come: waited for before they're shown again
     * or deleted, or a delete done sooner left them hidden for good. */
    private val hiding = java.util.concurrent.ConcurrentHashMap<Set<String>, kotlinx.coroutines.Job>()

    private suspend fun hidden(ids: Set<String>) {
        hiding.remove(ids)?.join()
    }

    /** Shows [ids] again once a delete is done: after the lists have caught up with the database
     * (they're throttled, LIST_UPDATE_MS), so a deleted card isn't drawn again for a moment and
     * then dropped — the flicker seen when the Undo snackbar's ✕ committed a delete. */
    private suspend fun unhideWhenGone(ids: Set<String>) = withContext(kotlinx.coroutines.NonCancellable) {
        kotlinx.coroutines.withTimeoutOrNull(3_000) {
            combine(rawHistoryFlow, rawQueueFlow, rawDeletedFlow) { history, queue, deleted ->
                history.none { it.id in ids } && queue.none { it.id in ids } && deleted.none { it.id in ids }
            }.first { it }
        }
        _deletingIds.update { it - ids }
    }

    /** Second half of an undoable delete: performs the real, irreversible
     * [DownloadDispatcher.deleteDownload] for every id, concurrently since they're independent
     * per-id work (separate rows, separate files) — also what keeps a bulk selection's real
     * deletes from running one at a time and stuttering/reflowing the list over a second or two,
     * the way a naive sequential loop did before this existed. Call only once the Undo window has
     * genuinely passed; [hideForDeletion] must have already hidden these ids or they never
     * visually leave their list in the first place. */
    fun confirmDelete(ids: Set<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val context = getApplication<Application>()
            hidden(ids)
            try {
                ids.map { id -> async { DownloadDispatcher.deleteDownload(context, id) } }.awaitAll()
            } finally {
                unhideWhenGone(ids)
            }
        }
    }

    /** Gallery files Android wants the user's OK to delete (see confirmDeleteFromPhone): MainScreen
     * shows the system's own dialog for them. */
    private val _deleteConsent = kotlinx.coroutines.flow.MutableSharedFlow<android.content.IntentSender>(extraBufferCapacity = 1)
    val deleteConsent: kotlinx.coroutines.flow.SharedFlow<android.content.IntentSender> = _deleteConsent

    /** "Delete from phone": the downloads' files deleted from the phone once the Undo window has
     * passed. A finished download's entry goes to the Library's Deleted section, as one whose
     * files were deleted outside the app (to download again, or remove from there); anything else
     * (one in the Queue, or already under Deleted) is removed as with [confirmDelete]. Files the
     * app may not delete on its own are asked about in the system's dialog (Android 11+); turned
     * down, they stay, and the next scan (scanForDeletedMedia) brings the entry back. */
    fun confirmDeleteFromPhone(ids: Set<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val context = getApplication<Application>()
            hidden(ids)
            try {
                val needConsent = withContext(Dispatchers.IO) {
                    val uris = DownloadDispatcher.savedFileUris(context, ids)
                    MediaStoreHelper.deleteSavedFiles(context, uris)
                }
                val idList = ids.toList()
                val entities = idList.chunked(500).flatMap { dao.getByIds(it) }
                val finishedIds = entities.filter { it.status == DownloadStatus.FINISHED }.map { it.id }
                val finishedSet = finishedIds.toHashSet()
                if (finishedIds.isNotEmpty()) {
                    finishedIds.chunked(500).forEach { dao.updateStatuses(it, DownloadStatus.DELETED) }
                }
                val otherIds = idList.filter { it !in finishedSet }
                otherIds.map { id ->
                    async { DownloadDispatcher.deleteDownload(context, id) }
                }.awaitAll()
                if (needConsent.isNotEmpty() && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    runCatching {
                        _deleteConsent.emit(android.provider.MediaStore.createDeleteRequest(context.contentResolver, needConsent).intentSender)
                    }
                }
            } finally {
                unhideWhenGone(ids)
            }
        }
    }

    /** Reverses [hideForDeletion] — the user tapped Undo before [confirmDelete] ever ran, so
     * nothing was actually deleted and this just un-hides the ids. */
    fun cancelDeletion(ids: Set<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            hidden(ids)
            _deletingIds.update { it - ids }
        }
    }

    /** Of [ids]' saved files, the gallery ones Android deletes only with the user's OK (not this
     * app's own: saved by another install, say). Asked about before anything leaves the Library:
     * the card stays until the user allows it, and stays put if they don't. */
    suspend fun filesNeedingDeleteOk(ids: Set<String>): List<Uri> = withContext(Dispatchers.IO) {
        val context = getApplication<Application>()
        MediaStoreHelper.needsDeleteConsent(context, DownloadDispatcher.savedFileUris(context, ids))
    }

    /** The Library's "Move to private" (PrivateVault) and, in its Private filter, "Unhide". */
    fun setPrivate(
        ids: Set<String>,
        private: Boolean,
        onNeedConsent: ((uris: List<android.net.Uri>, onResult: (Boolean) -> Unit) -> Unit)? = null,
        onDone: (com.comfort.app.data.PrivateMoves.Outcome) -> Unit,
    ) {
        if (ids.isEmpty()) return
        // Not in viewModelScope: leaving the app (Back) cut it off midway.
        com.comfort.app.data.PrivateMoves.start(getApplication(), ids, private, onNeedConsent, onDone)
    }

    fun setFavorite(id: String, isFavorite: Boolean) {
        viewModelScope.launch {
            dao.setFavorite(id, isFavorite)
        }
    }

    fun renameDownload(id: String, newTitle: String) {
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            dao.updateTitle(id, trimmed)
        }
    }

    /** Called on app resume or when MediaStore reports a change while the app is active: runs both
     * the full-download deletion scan and the multi-item partial-delete refresh right away. */
    fun onExternalMediaChange() {
        scanForDeletedMedia()
        refreshDeleted()
    }

    /** Checks every finished download's file against the actual MediaStore and moves any that no
     * longer resolve — i.e. the user deleted it from their gallery outside the app — into the
     * Deleted section, instead of leaving a permanently broken thumbnail in Library. The file is
     * mediaUri when there is one: a song's thumbnailPath is a copy of its cover art, which
     * outlives the song (and can be cleared while the song is still there). A Deleted download
     * whose file is back (restored from the gallery's trash) returns to the Library. */
    /** The first of [downloadId]'s saved files still on the phone (in its order), if any.
     * [visibleOnly]: one this app can see; otherwise one merely hidden from it counts too. */
    private suspend fun firstFileLeft(
        context: android.content.Context,
        downloadId: String,
        visibleOnly: Boolean,
        preloadedFiles: List<com.comfort.app.data.SavedFile>? = null,
        presenceByVolume: Map<String, MediaStoreHelper.MediaStorePresence> = emptyMap(),
    ): String? {
        val files = preloadedFiles ?: dao.savedFiles(downloadId)
        if (files.isEmpty()) return null
        val effectivePresence = if (preloadedFiles != null && presenceByVolume.isNotEmpty()) {
            presenceByVolume
        } else {
            val byVolume = HashMap<String, MutableList<Long>>()
            for (file in files) {
                val uri = runCatching { Uri.parse(file.uri) }.getOrNull() ?: continue
                if (uri.authority != MediaStore.AUTHORITY) continue
                val id = uri.lastPathSegment?.toLongOrNull() ?: continue
                val volume = uri.pathSegments.firstOrNull() ?: "external"
                byVolume.getOrPut(volume) { ArrayList() } += id
            }
            byVolume.mapValues { (volume, ids) ->
                MediaStoreHelper.queryMediaStorePresence(context, volume, ids)
            }
        }
        return files.sortedBy { it.position }.firstOrNull { file ->
            val uri = runCatching { Uri.parse(file.uri) }.getOrNull() ?: return@firstOrNull false
            if (uri.authority != MediaStore.AUTHORITY) return@firstOrNull MediaStoreHelper.exists(context, file.uri, failOpen = false)
            val id = uri.lastPathSegment?.toLongOrNull()
            val volume = uri.pathSegments.firstOrNull() ?: "external"
            val presence = effectivePresence[volume]
            if (id != null && presence != null && presence.readable) {
                if (id in presence.present) return@firstOrNull true
                if (id in presence.trashed) return@firstOrNull false
                return@firstOrNull !visibleOnly && !MediaStoreHelper.reallyGone(context, uri)
            }
            val seen = runCatching {
                context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToFirst() } == true
            }.getOrDefault(false)
            seen || (!visibleOnly && !MediaStoreHelper.reallyGone(context, uri))
        }?.uri
    }

    fun scanForDeletedMedia() {
        if (!isScanning.compareAndSet(false, true)) {
            rescanRequested.set(true)
            return
        }
        viewModelScope.launch {
            try {
                do {
                    rescanRequested.set(false)
                    runDeletedMediaScanOnce()
                } while (rescanRequested.get())
            } finally {
                isScanning.set(false)
                if (rescanRequested.compareAndSet(true, false)) {
                    scanForDeletedMedia()
                }
            }
        }
    }

    private suspend fun runDeletedMediaScanOnce() {
        val context = getApplication<Application>()
        val candidates = dao.getHistoryWithThumbnailOnce()
        val deleted = dao.getDeletedOnce()
        if (candidates.isEmpty() && deleted.isEmpty()) return
        withContext(Dispatchers.IO) {
            // Batch-load saved_files for already-deleted multi-item downloads so we can check
            // them in the same MediaStore query instead of issuing O(N) SQL + IPC calls per scan.
            val deletedSavedByDownload = if (deleted.isEmpty()) {
                emptyMap()
            } else {
                deleted.map { it.id }.chunked(500).flatMap { dao.savedFiles(it) }.groupBy { it.downloadId }
            }

            val idsByVolume = HashMap<String, MutableList<Long>>()
            fun collectMediaStoreUri(uriStr: String?) {
                if (uriStr == null) return
                val uri = runCatching { Uri.parse(uriStr) }.getOrNull() ?: return
                if (uri.authority != MediaStore.AUTHORITY) return
                val id = uri.lastPathSegment?.toLongOrNull() ?: return
                val volume = uri.pathSegments.firstOrNull() ?: "external"
                idsByVolume.getOrPut(volume) { ArrayList() } += id
            }
            candidates.forEach { collectMediaStoreUri(it.mediaUri ?: it.thumbnailPath) }
            deleted.forEach { collectMediaStoreUri(it.mediaUri ?: it.thumbnailPath) }
            deletedSavedByDownload.values.forEach { files -> files.forEach { collectMediaStoreUri(it.uri) } }

            val presenceByVolume = idsByVolume.mapValues { (volume, ids) ->
                MediaStoreHelper.queryMediaStorePresence(context, volume, ids)
            }

            val gone = ArrayList<String>()
            candidates.forEach { entity ->
                if (com.comfort.app.data.PrivateMoves.isMoving(entity.id)) return@forEach
                val uriStr = entity.mediaUri ?: entity.thumbnailPath ?: return@forEach
                val uri = runCatching { Uri.parse(uriStr) }.getOrNull()
                val exists = if (uri?.authority == MediaStore.AUTHORITY) {
                    val id = uri.lastPathSegment?.toLongOrNull()
                    val volume = uri.pathSegments.firstOrNull() ?: "external"
                    val presence = presenceByVolume[volume]
                    when {
                        presence == null || !presence.readable -> true // fail open
                        id != null && id in presence.present -> true
                        id != null && id in presence.trashed -> false
                        // Absent from MediaStore: either permanently gone, or hidden from the app
                        // (e.g. saved before a reinstall without media permission).
                        else -> !MediaStoreHelper.reallyGone(context, uri)
                    }
                } else {
                    MediaStoreHelper.exists(context, uriStr)
                }
                if (!exists) {
                    // A multi-item download whose card picture went but whose other files
                    // are still there isn't deleted: its card shows the first one left
                    // (marked deleted, it sat under Deleted with its files still on the
                    // phone, and its items sheet still showed them — reported).
                    val left = firstFileLeft(context, entity.id, visibleOnly = false)
                    if (left != null) {
                        dao.setThumbnail(entity.id, left)
                        if (entity.mediaUri == uriStr) dao.setMediaUri(entity.id, left)
                    } else {
                        gone += entity.id
                    }
                }
            }
            // Marked leaving first, so their cards fade out as the list drops them.
            val stillGone = gone.filterNot { com.comfort.app.data.PrivateMoves.isMoving(it) }
            if (stillGone.isNotEmpty()) {
                com.comfort.app.data.DeletedFiles.leaving.update { it + stillGone }
                kotlinx.coroutines.delay(50)
                stillGone.chunked(500).forEach { dao.updateStatuses(it, DownloadStatus.DELETED) }
                viewModelScope.launch {
                    kotlinx.coroutines.delay(1500)
                    com.comfort.app.data.DeletedFiles.leaving.update { it - stillGone.toSet() }
                }
            }

            val restored = ArrayList<String>()
            deleted.forEach { entity ->
                val uriStr = entity.mediaUri ?: entity.thumbnailPath ?: return@forEach
                val uri = runCatching { Uri.parse(uriStr) }.getOrNull()
                val exists = if (uri?.authority == MediaStore.AUTHORITY) {
                    val id = uri.lastPathSegment?.toLongOrNull()
                    val volume = uri.pathSegments.firstOrNull() ?: "external"
                    val presence = presenceByVolume[volume]
                    presence != null && presence.readable && id != null && id in presence.present
                } else {
                    MediaStoreHelper.exists(context, uriStr, failOpen = false)
                }
                if (exists) {
                    restored += entity.id
                } else {
                    // Its card picture gone, but other files of it still on the phone: back
                    // in the Library, the card on the first of them.
                    val savedFiles = deletedSavedByDownload[entity.id].orEmpty()
                    if (savedFiles.isNotEmpty()) {
                        val left = firstFileLeft(
                            context,
                            entity.id,
                            visibleOnly = true,
                            preloadedFiles = savedFiles,
                            presenceByVolume = presenceByVolume,
                        )
                        if (left != null) {
                            dao.setThumbnail(entity.id, left)
                            if (entity.mediaUri == uriStr) dao.setMediaUri(entity.id, left)
                            restored += entity.id
                        }
                    }
                }
            }
            if (restored.isNotEmpty()) {
                restored.chunked(500).forEach { dao.updateStatuses(it, DownloadStatus.FINISHED) }
            }
        }
    }
}

/** How often (at most) the Queue's and Library's lists update while their downloads change fast. */
private const val LIST_UPDATE_MS = 150L

private const val PENDING_MOVE_TIMEOUT_MS = 15_000L

/** Safety timeout for a move bridged across QUEUED straight to RUNNING: if the worker doesn't
 * claim a slot within this window (e.g. network drop or unexpected hold), reveal real QUEUED. */
private const val BRIDGE_RUNNING_TIMEOUT_MS = 4_000L

private val PAUSABLE = setOf(DownloadStatus.RUNNING, DownloadStatus.QUEUED, DownloadStatus.SCHEDULED)

/** A change the user just asked for, shown before the database has it: [apply] turns the row
 * into what it will be while the database is still in [from] (or passing through [bridge], such
 * as QUEUED on the way from PAUSED straight to RUNNING). */
internal class PendingMove(
    val from: DownloadStatus,
    val bridge: DownloadStatus? = null,
    val apply: (DownloadEntity) -> DownloadEntity,
) {
    fun matches(status: DownloadStatus?): Boolean =
        status == from || (bridge != null && status == bridge)
}

/** Which of [candidates] will start running immediately rather than wait in In Queue. */
internal fun predictImmediateRunIds(
    candidates: List<DownloadEntity>,
    running: List<DownloadEntity>,
    existingQueuedCount: Int,
    concurrencyLimit: Int,
    networkOk: Boolean,
    canBumpRunning: Boolean = false,
    isPaced: (DownloadEntity) -> Boolean = { false },
    laneOf: (DownloadEntity) -> String? = { null },
): Set<String> {
    if (!networkOk || candidates.isEmpty()) return emptySet()
    val limit = concurrencyLimit.coerceAtLeast(1)
    var slots = if (canBumpRunning) limit else (limit - running.size - existingQueuedCount).coerceAtLeast(0)
    if (slots <= 0) return emptySet()
    val keptRunning = if (canBumpRunning && running.size >= limit) {
        val keep = (limit - candidates.size).coerceAtLeast(0)
        running.sortedBy { it.downloadStartTime }.take(keep)
    } else {
        running
    }
    val busyLanes = keptRunning.mapNotNullTo(HashSet()) { laneOf(it) }
    val started = LinkedHashSet<String>()
    for (item in candidates) {
        if (slots <= 0) break
        if (isPaced(item)) continue
        val lane = laneOf(item)
        if (lane != null && lane in busyLanes) continue
        started += item.id
        if (lane != null) busyLanes += lane
        slots--
    }
    return started
}

/** What the Queue shows, from the database's [queue] (in getQueueFlow's order): without the rows
 * being deleted ([deleting], waiting for Undo), with [pending] moves applied to the rows still in
 * the status they were made from (and re-sorted, since a move changes status or order), and with
 * the running downloads' [live] bytes and speed (LiveProgress.overlay). DownloadsViewModel.queueFlow;
 * a function of its own so it's unit-tested (QueueRowsTest). */
internal fun queueRows(
    queue: List<DownloadEntity>,
    deleting: Set<String>,
    pending: Map<String, PendingMove>,
    live: Map<String, com.comfort.app.data.LiveProgress.Live>,
): List<DownloadEntity> {
    val shown = if (deleting.isEmpty()) queue else queue.filterNot { it.id in deleting }
    val moved = if (pending.isEmpty()) shown
    else shown.map { item -> pending[item.id]?.takeIf { it.matches(item.status) }?.apply?.invoke(item) ?: item }
        .sortedWith(QUEUE_ORDER)
    return com.comfort.app.data.LiveProgress.overlay(moved, live)
}

/** [queue] with its running downloads in the order they started, in the places running ones
 * have: one that finishes leaves the others to move up, and the next to start joins at the end.
 * By queue order, a download started next could sort above the ones still running ("Start now",
 * a retry) and took the finished one's place at the top. [before]: the running ids as last shown;
 * returns the list and the running ids now, in that order (new ones in queue order). */
internal fun runningInStartOrder(queue: List<DownloadEntity>, before: List<String>): Pair<List<DownloadEntity>, List<String>> {
    val running = queue.filter { it.status == DownloadStatus.RUNNING }
    if (running.isEmpty()) return queue to emptyList()
    val ids = running.mapTo(HashSet()) { it.id }
    val kept = before.filter { it in ids }
    val keptSet = kept.toHashSet()
    val order = kept + running.map { it.id }.filter { it !in keptSet }
    if (running.size < 2 || order == running.map { it.id }) return queue to order
    val byId = running.associateBy { it.id }
    val inOrder = order.map { byId.getValue(it) }.iterator()
    return queue.map { if (it.status == DownloadStatus.RUNNING) inOrder.next() else it } to order
}

/** A private download's row as the Queue shows it while private downloads are locked: [label] for
 * a title, and nothing that says what it is. */
internal fun maskedPrivate(item: DownloadEntity, label: String): DownloadEntity = item.copy(
    url = "", title = label, thumbnailPath = null, mediaUri = null,
    artist = null, album = null, track = null, overrideTitle = null, overrideArtist = null,
    errorMessage = null, errorDetails = null,
)

/** DownloadDao.getQueueFlow's ORDER BY, for the Queue while pending moves change rows the database
 * hasn't yet: failed downloads first, newest failure first; then queue order, then oldest added;
 * cancelled ones last, newest first. */
private val QUEUE_ORDER = compareBy<DownloadEntity>(
    { when (it.status) { DownloadStatus.ERRORED -> 0; DownloadStatus.CANCELLED -> 2; else -> 1 } },
    { if (it.status == DownloadStatus.ERRORED || it.status == DownloadStatus.CANCELLED) -(it.erroredAt ?: it.dateAdded) else it.queueOrder.toLong() },
    { it.dateAdded },
)

/** Each value at once if nothing came for [periodMs], else the latest one at the end of the period:
 * a burst of N values becomes about one per period, never delaying the first or dropping the last. */
private fun <T> kotlinx.coroutines.flow.Flow<T>.throttleLatest(periodMs: Long): kotlinx.coroutines.flow.Flow<T> =
    conflate().transform {
        emit(it)
        kotlinx.coroutines.delay(periodMs)
    }
