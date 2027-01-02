package com.comfort.app.worker

import android.content.Context
import com.comfort.app.R
import com.comfort.app.data.DispatchTiming
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.data.RandomGaps
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

/** Random start times (see [RandomGaps]): the downloads given a random start time in the Schedule
 * window run one at a time. One whose time comes while another is still running waits here,
 * before it takes a download slot, for that one to finish; other downloads go straight on to
 * DownloadConcurrencyGate. Start now and a start time the user picked ("Start at…") skip it. */
internal object PacingGate {
    /** [site] null: the scheduled downloads' group. */
    class Group(val key: String, val range: RandomGaps.Range, val site: String?)

    private class Place(val queueOrder: Int, val dateAdded: Long)
    private val lines = ConcurrentHashMap<String, ConcurrentHashMap<String, Place>>()
    private val order = compareBy<Map.Entry<String, Place>>({ it.value.queueOrder }, { it.value.dateAdded }, { it.key })

    // The download each group has running (one at a time), and which run of it: a download's job
    // replaced while the old run winds down (Start now bumping it, a speed-limit change) takes the
    // claim over, and the old run's release must not then free the group under the new one.
    private class Claim(val downloadId: String, val owner: Any)
    private val running = ConcurrentHashMap<String, Claim>()

    // Something changed (a download finished, left the line): waiters check again.
    private val changed = MutableSharedFlow<Unit>(replay = 0, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    // Re-checked at least this often: settings may change while waiting.
    private const val RECHECK_MS = 5_000L

    /** The group download [downloadId] is paced in (one with a random start time), or null to
     * start as usual. */
    fun groupFor(context: Context, downloadId: String, forceStart: Boolean, ownStartTime: Long?): Group? {
        if (forceStart || ownStartTime == null || !RandomGaps.isRandomStart(context, downloadId)) return null
        return Group(RandomGaps.SCHEDULE_GROUP, NO_GAP, null)
    }

    private val NO_GAP = RandomGaps.Range(0, 0)

    /** Waits for [downloadId]'s turn in [group]. True: start now (the group is this download's
     * until [release]). False: a scheduled download whose start would come after the Schedule
     * window closes, to wait for the next window. [note] gets what the Queue card says meanwhile
     * (null: nothing, "In Queue"). [owner]: this run of it, the same object given to [release]. */
    suspend fun await(
        context: Context,
        downloadId: String,
        owner: Any,
        group: Group,
        queueOrder: Int,
        dateAdded: Long,
        note: (String?) -> Unit,
    ): Boolean {
        val line = lines.computeIfAbsent(group.key) { ConcurrentHashMap() }
        val place = Place(queueOrder, dateAdded)
        line[downloadId] = place
        val hasGap = group.range.maxMinutes > 0
        try {
            while (true) {
                val head = line.entries.minWithOrNull(order)
                // Require identity match (`head?.value === place`) so a superseded worker winding
                // down cannot overwrite its replacement's claim and prematurely release the group.
                val first = head != null && head.key == downloadId && head.value === place
                val holder = running[group.key]
                val busy = holder != null && holder.downloadId != downloadId
                val now = System.currentTimeMillis()
                val next = if (hasGap) RandomGaps.nextStart(context, group.key) else 0L
                if (first && !busy) {
                    // Held past the window's end (the one before it ran long): the next window.
                    // Honor EARLY_WAKE_GRACE_MS so an alarm woken a few seconds early waits out
                    // the tiny remainder instead of bouncing back to suspendForSchedule().
                    val windowDelay = if (group.site == null) windowDelayAt(context, maxOf(now, next)) else 0L
                    if (windowDelay > DispatchTiming.EARLY_WAKE_GRACE_MS) {
                        note(null)
                        return false
                    }
                    if (windowDelay > 0L) {
                        withTimeoutOrNull(windowDelay) { changed.first() }
                        continue
                    }
                    if (now >= next && line[downloadId] === place && claim(group.key, Claim(downloadId, owner))) {
                        note(null)
                        changed.tryEmit(Unit)
                        return true
                    }
                    note(context.getString(R.string.random_gap_starts_at_x, timeOf(context, next)))
                } else if (first) {
                    note(context.getString(R.string.random_gap_waits_for_previous))
                } else {
                    note(null)
                }
                val wait = if (first && !busy && next > now) (next - now).coerceIn(200L, RECHECK_MS) else RECHECK_MS
                withTimeoutOrNull(wait) { changed.first() }
            }
        } finally {
            note(null)
            line.remove(downloadId, place)
            changed.tryEmit(Unit)
        }
    }

    /** The group for [mine]: free, or held by an earlier run of the same download. */
    private fun claim(key: String, mine: Claim): Boolean {
        while (true) {
            val holder = running.putIfAbsent(key, mine) ?: return true
            if (holder.downloadId != mine.downloadId) return false
            if (running.replace(key, holder, mine)) return true
        }
    }

    /** [owner]'s run has finished (or stopped) in [group]: the next one waits a random gap. A run
     * whose claim was taken over by a newer run of its download frees nothing. */
    fun release(context: Context, group: Group, owner: Any) {
        val holder = running[group.key] ?: return
        if (holder.owner === owner && running.remove(group.key, holder)) {
            if (group.range.maxMinutes > 0) {
                RandomGaps.scheduleNext(context, group.key, group.range)
            }
            changed.tryEmit(Unit)
        }
    }

    /** Millis until the Schedule window opens at [time], or 0 if already open. */
    private fun windowDelayAt(context: Context, time: Long): Long {
        if (!GalleryDlPreferences.isScheduleEnabled(context)) return 0L
        val start = GalleryDlPreferences.getScheduleStartMinutes(context).coerceIn(0, 1439)
        val end = GalleryDlPreferences.getScheduleEndMinutes(context).coerceIn(0, 1439)
        val at = Calendar.getInstance().apply { timeInMillis = time }
        return DispatchTiming.windowDelayMillis(start, end, at)
    }

    private fun timeOf(context: Context, time: Long): String =
        android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(time))
}
