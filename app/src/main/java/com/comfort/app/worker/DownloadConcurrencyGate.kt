package com.comfort.app.worker

import android.content.Context
import com.comfort.app.data.CookieStore
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.data.VideoSiteRouter
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/** Hard cap on how many DownloadWorkers can be doing real download work at once, independent of
 * DownloadDispatcher's own round-robin unique-work-chain scheduling. Reported live: 5 downloads
 * running concurrently while "Concurrent downloads" was set to 2. That round-robin design assumes
 * WorkManager's APPEND_OR_REPLACE unique-work chains guarantee only one active job per chain at a
 * time — a real, normally-reliable WorkManager guarantee, but retries/reschedules re-picking a
 * slot via the same shared counter, a chain getting silently replaced (not appended) once its head
 * reaches a terminal cancelled/failed state, etc. leave real room for more chains to exist, and
 * therefore more simultaneously-active heads, than the configured limit intends. Rather than fully
 * re-audit every one of those WorkManager edge cases, this enforces the cap directly at the one
 * place that actually matters — whether a worker is allowed to start doing its real work — no
 * matter how many chains/slots exist or how they got there.
 *
 * Poll-based (checked once per [POLL_INTERVAL_MS]) rather than a fixed-size Semaphore specifically
 * so it keeps respecting a concurrency-limit change made mid-session without needing to recreate or
 * resize anything — each wait iteration re-reads the current preference value fresh. */
internal object DownloadConcurrencyGate {
    // Fallback only now, not the steady-state wait — a waiter normally wakes the instant
    // slotFreed fires below, so this only actually matters for the one case that can't signal
    // itself: the user *raising* the concurrency limit in Settings while every existing slot is
    // still legitimately busy (nothing released, so there's nothing for release() to emit).
    // Reproduced-anti-pattern this replaces: the previous version polled on this same 500ms
    // interval *unconditionally*, waking every waiting worker twice a second for the entire time
    // it sat at the concurrency limit regardless of whether anything had actually changed.
    private const val POLL_FALLBACK_MS = 5_000L
    private val active = AtomicInteger(0)

    // release() emits here; a suspended acquire() wakes on the very next line instead of waiting
    // out whatever's left of a fixed poll interval. DROP_OLDEST + capacity 1 because this is a
    // pure "something changed, go recheck the real state" signal, not a value in itself — a
    // waiter that's about to recheck anyway doesn't need every past release queued up for it.
    private val slotFreed = MutableSharedFlow<Unit>(replay = 0, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    // Everyone currently waiting for a slot, with their place in line — same ordering the Queue
    // screen shows (queueOrder ASC, then dateAdded ASC). Slots used to go to whichever waiter
    // happened to re-check first, so several downloads moved up with "Up next" (see
    // DownloadDispatcher.startNow) raced each other at random instead of going in the order the
    // queue promises. Now only the front of this line may take a free slot.
    // A plain class (identity equality), not a data class: every acquire() gets its own Place, and
    // cleanup removes only *that* instance. A download re-enqueued while its previous worker is
    // still winding down at the gate (Up next, schedule change, ...) has two acquire() calls for
    // the same id briefly overlapping; removing by id alone let the old one's cleanup delete the
    // new one's entry, after which the new worker could never be "first in line" again.
    private class Place(val queueOrder: Int, val dateAdded: Long, val lane: String?)
    private val waiting = java.util.concurrent.ConcurrentHashMap<String, Place>()
    private val lineOrder = compareBy<Map.Entry<String, Place>>({ it.value.queueOrder }, { it.value.dateAdded }, { it.key })

    // Downloads on hold: selected in the Queue's In Queue tab, so they don't start while being
    // moved, edited or deleted. They keep their place in line; the next one not on hold takes a
    // free slot meanwhile. In memory: a hold ends with the selection, or the app.
    @Volatile private var held: Set<String> = emptySet()

    /** Puts [ids] on hold, and only those (empty: none). See [held]. */
    fun hold(ids: Set<String>) {
        if (ids == held) return
        held = ids
        // Released ones may take a free slot now.
        slotFreed.tryEmit(Unit)
    }

    // Lanes: downloads that run one at a time among themselves (INSTAGRAM_ACCOUNT_LANE), however
    // many slots there are. Lane -> owner token while one of its downloads holds a slot.
    private val busyLanes = java.util.concurrent.ConcurrentHashMap<String, Any>()

    /** Signed-in Instagram downloads through the background browser: one at a time, so the
     * account isn't seen fetching several posts at once (a ban risk). Dev builds only (that route
     * is: GalleryDlPreferences.isBrowserRouteInstagram). */
    const val INSTAGRAM_ACCOUNT_LANE = "instagram-account"

    /** [lane]: one at a time with the other downloads of that lane (null: none). A download whose
     * lane is busy waits, and the next in line not in it takes a free slot meanwhile. Released
     * with [release] and the same lane/owner. */
    suspend fun acquire(
        context: Context,
        downloadId: String,
        queueOrder: Int,
        dateAdded: Long,
        lane: String? = null,
        owner: Any? = null,
    ) = acquire(downloadId, queueOrder, dateAdded, lane, owner) {
        GalleryDlPreferences.getEffectiveConcurrentDownloads(context)
    }

    /** [acquire] with the concurrency limit read from [limit] each time it's checked (Settings',
     * for the app; the tests' own). */
    internal suspend fun acquire(
        downloadId: String,
        queueOrder: Int,
        dateAdded: Long,
        lane: String?,
        owner: Any? = null,
        limit: () -> Int,
    ) {
        val place = Place(queueOrder, dateAdded, lane)
        val laneToken: Any = owner ?: place
        waiting[downloadId] = place
        try {
            while (true) {
                val limit = limit().coerceAtLeast(1)
                val onHold = held
                fun blocked(entry: Map.Entry<String, Place>): Boolean =
                    entry.key in onHold || entry.value.lane?.let { busyLanes.containsKey(it) } == true
                val head = waiting.entries.filter { !blocked(it) }.minWithOrNull(lineOrder)
                // Require identity match (`head?.value === place`) so a superseded worker winding
                // down cannot steal a slot meant for its replacement.
                val myTurn = head != null && head.key == downloadId && head.value === place

                // Perfectly atomic lock-free compare-and-set loop. Eliminates the previous
                // race condition where multiple waiters could read a stale "under limit" value
                // simultaneously and overshoot the cap.
                while (myTurn) {
                    val current = active.get()
                    if (current >= limit) break
                    // Its lane taken first, atomically: two of a lane both passing blocked() above
                    // can't both get in.
                    if (lane != null && busyLanes.putIfAbsent(lane, laneToken) != null) break
                    if (active.compareAndSet(current, current + 1)) {
                        waiting.remove(downloadId, place)
                        // The next in line may also fit (concurrency limit above 1).
                        slotFreed.tryEmit(Unit)
                        return
                    }
                    // The count moved under it: the lane goes back, and it tries again.
                    if (lane != null) busyLanes.remove(lane, laneToken)
                }

                withTimeoutOrNull(POLL_FALLBACK_MS) { slotFreed.first() }
            }
        } finally {
            // Cancelled while waiting (paused/cancelled): leave the line so it can't block others.
            waiting.remove(downloadId, place)
        }
    }

    fun release(downloadId: String? = null, lane: String? = null, owner: Any? = null) {
        if (lane != null) {
            if (owner != null) busyLanes.remove(lane, owner) else busyLanes.remove(lane)
        }
        active.updateAndGet { (it - 1).coerceAtLeast(0) }
        slotFreed.tryEmit(Unit)
    }

    /** Whether [downloadId]'s worker is in line here for a slot — Start now waits for this before
     * freeing one (see DownloadDispatcher.startNow). */
    fun isWaiting(downloadId: String): Boolean = waiting.containsKey(downloadId)

    /** How many slots are taken now (tests). */
    internal val running: Int get() = active.get()

    /** Back to nothing running, waiting, held or in a lane (tests: the gate is one for the app). */
    internal fun resetForTests() {
        active.set(0)
        waiting.clear()
        held = emptySet()
        busyLanes.clear()
    }
}

/** [DownloadConcurrencyGate.INSTAGRAM_ACCOUNT_LANE] for an Instagram post that goes through the
 * background browser (with the route on and no engine picked for it) while an account is signed
 * in: in the app's browser (its cookies are the background browser's) or in the cookies saved in
 * Settings (the engines' when it falls back to them). Null otherwise.
 *
 * Intentionally gated behind [GalleryDlPreferences.hasDevFeatures] for developer-only use — public
 * release builds do not enforce this lane even though the browser route is available there. */
internal fun instagramAccountLane(context: Context, url: String, engineOverride: String?): String? {
    // Intentional: dev/side-by-side builds only (for the developer's own use).
    if (!GalleryDlPreferences.hasDevFeatures(context)) return null
    if (engineOverride != null || !VideoSiteRouter.isInstagramBrowserExtractable(url)) return null
    if (!GalleryDlPreferences.isBrowserRouteInstagram(context)) return null
    val browser = com.comfort.app.util.BackgroundBrowserExtractor.browserInstagramCookies()
    return if (isInstagramSignedIn(browser, runCatching { CookieStore.file(context).takeIf { it.isFile }?.readText() }.getOrNull())) {
        DownloadConcurrencyGate.INSTAGRAM_ACCOUNT_LANE
    } else null
}

private val SAVED_INSTAGRAM_SESSION_RE = Regex("""(?m)^[^\t\n]*instagram\.com\t(?:[^\t\n]*\t){4}sessionid\t[^\s]""")

/** Whether an Instagram account is signed in: a sessionid in the browser's [browserCookies]
 * ("a=b; sessionid=..."), or for instagram.com in [savedCookies] (Netscape cookies.txt). */
internal fun isInstagramSignedIn(browserCookies: String, savedCookies: String?): Boolean =
    com.comfort.app.util.BackgroundBrowserExtractor.hasSessionCookie(browserCookies) ||
        (savedCookies != null && SAVED_INSTAGRAM_SESSION_RE.containsMatchIn(savedCookies))
