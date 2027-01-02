package com.comfort.app.viewmodel

import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import com.comfort.app.data.LiveProgress
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.transform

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
    live: Map<String, LiveProgress.Live>,
): List<DownloadEntity> {
    val shown = if (deleting.isEmpty()) queue else queue.filterNot { it.id in deleting }
    val moved = if (pending.isEmpty()) shown
    else shown.map { item -> pending[item.id]?.takeIf { it.matches(item.status) }?.apply?.invoke(item) ?: item }
        .sortedWith(QUEUE_ORDER)
    return LiveProgress.overlay(moved, live)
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
internal fun <T> Flow<T>.throttleLatest(periodMs: Long): Flow<T> =
    conflate().transform {
        emit(it)
        delay(periodMs)
    }
