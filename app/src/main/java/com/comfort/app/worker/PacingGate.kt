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

/** Random timing (see [RandomGaps]): a download in a paced group waits here, before it takes a
 * download slot, until it's first in its group's line, the group's previous download has
 * finished, and the random gap after it is over. One at a time per group; other downloads go
 * straight on to DownloadConcurrencyGate. The groups: a chosen site (its own random gaps), and the
 * downloads given random start times in the Schedule window (no gap: their times are the
 * randomness; this only keeps two whose times fall close together from running at once). Start
 * now and a start time the user picked ("Start at…") skip it. */
internal object PacingGate {
    /** [site] null: the scheduled downloads' group. */
    class Group(val key: String, val range: RandomGaps.Range, val site: String?)

    private class Place(val queueOrder: Int, val dateAdded: Long)
    private val lines = ConcurrentHashMap<String, ConcurrentHashMap<String, Place>>()
    private val order = compareBy<Map.Entry<String, Place>>({ it.value.queueOrder }, { it.value.dateAdded }, { it.key })

    // The download each group has running (one at a time).
    private val running = ConcurrentHashMap<String, String>()

    // Something changed (a download finished, left the line): waiters check again.
    private val changed = MutableSharedFlow<Unit>(replay = 0, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    // Re-checked at least this often: settings may change while waiting.
    private const val RECHECK_MS = 5_000L

    /** The group download [downloadId] ([url]) is paced in, or null to start as usual. */
    fun groupFor(context: Context, downloadId: String, url: String, forceStart: Boolean, ownStartTime: Long?): Group? {
        if (forceStart) return null
        if (ownStartTime != null) {
            return if (RandomGaps.isRandomStart(context, downloadId)) Group(RandomGaps.SCHEDULE_GROUP, NO_GAP, null) else null
        }
        RandomGaps.siteOf(url)?.let { site ->
            RandomGaps.sites(context)[site]?.let { return Group(RandomGaps.siteGroup(site), it, site) }
        }
        return null
    }

    private val NO_GAP = RandomGaps.Range(0, 0)

    /** Waits for [downloadId]'s turn in [group]. True: start now (the group is this download's
     * until [release]). False: a scheduled download whose start would come after the Schedule
     * window closes, to wait for the next window. [note] gets what the Queue card says meanwhile
     * (null: nothing, "In Queue"). */
    suspend fun await(
        context: Context,
        downloadId: String,
        group: Group,
        queueOrder: Int,
        dateAdded: Long,
        note: (String?) -> Unit,
    ): Boolean {
        val line = lines.getOrPut(group.key) { ConcurrentHashMap() }
        val place = Place(queueOrder, dateAdded)
        line[downloadId] = place
        try {
            while (true) {
                val first = line.entries.minWithOrNull(order)?.key == downloadId
                val holder = running[group.key]
                val busy = holder != null && holder != downloadId
                val next = RandomGaps.nextStart(context, group.key)
                val now = System.currentTimeMillis()
                if (first && !busy) {
                    // Held past the window's end (the one before it ran long): the next window.
                    if (group.site == null && !windowOpenAt(context, maxOf(now, next))) {
                        note(null)
                        return false
                    }
                    if (now >= next && (running.putIfAbsent(group.key, downloadId) == null || running[group.key] == downloadId)) {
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
            line.remove(downloadId, place)
            changed.tryEmit(Unit)
        }
    }

    /** [downloadId] has finished (or stopped) in [group]: the next one waits a random gap. */
    fun release(context: Context, group: Group, downloadId: String) {
        if (running.remove(group.key, downloadId)) {
            RandomGaps.scheduleNext(context, group.key, group.range)
            changed.tryEmit(Unit)
        }
    }

    /** Whether the Schedule window is open at [time]. */
    private fun windowOpenAt(context: Context, time: Long): Boolean {
        if (!GalleryDlPreferences.isScheduleEnabled(context)) return true
        val start = GalleryDlPreferences.getScheduleStartMinutes(context).coerceIn(0, 1439)
        val end = GalleryDlPreferences.getScheduleEndMinutes(context).coerceIn(0, 1439)
        val at = Calendar.getInstance().apply { timeInMillis = time }
        return DispatchTiming.windowDelayMillis(start, end, at) == 0L
    }

    private fun timeOf(context: Context, time: Long): String =
        android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(time))
}
