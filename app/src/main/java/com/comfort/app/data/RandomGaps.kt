package com.comfort.app.data

import android.content.Context
import org.json.JSONObject

/** Random start times (Settings › Downloads › Schedule), to look less like a bot to sites that
 * wall rapid repeat requests (Instagram's rate limits). With the Schedule window on, a scheduled
 * download gets a random start time anywhere in the window ([randomStartInWindow]) with the switch
 * on ([isEnabled]): only those from the chosen [sites] if any are chosen, else every one. It's kept as the
 * download's own start time (DownloadEntity.scheduledAt) and marked as random ([isRandomStart]) so
 * it isn't taken for one the user picked; they still run one at a time (worker.PacingGate). The
 * marks and the one-at-a-time state are kept here so they survive the app being closed. */
object RandomGaps {
    data class Range(val minMinutes: Int, val maxMinutes: Int) {
        /** Low and high in order, at least 0, at most a day. */
        fun normalized(): Range {
            val lo = minOf(minMinutes, maxMinutes).coerceIn(0, MAX_MINUTES)
            val hi = maxOf(minMinutes, maxMinutes).coerceIn(0, MAX_MINUTES)
            return Range(lo, hi)
        }
    }

    const val MAX_MINUTES = 24 * 60

    // Settings (in GalleryDlPrefs, so Backup & restore carries them).
    private const val KEY_ENABLED = "random_gaps_enabled"
    private const val KEY_SITES = "random_start_sites"

    // When each group may next start: the app's state, not a setting (own file, not backed up).
    private const val STATE_PREFS = "random_gaps_state"

    private fun prefs(context: Context) = context.getSharedPreferences(GalleryDlPreferences.PREFS_NAME, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean {
        migrateSiteMode(context)
        return prefs(context).getBoolean(KEY_ENABLED, false)
    }

    // Before, the switch meant every site and the sites applied only with it off (turning it on
    // went past a site choice). Now the sites narrow the switch. Chosen sites with the switch off
    // meant those sites: the switch is turned on so they still do. Once (a restored older backup
    // has no mark, and is brought over the same way).
    private const val KEY_SITE_MODE = "random_start_sites_narrow"

    private fun migrateSiteMode(context: Context) {
        val prefs = prefs(context)
        if (prefs.getBoolean(KEY_SITE_MODE, false)) return
        val edit = prefs.edit().putBoolean(KEY_SITE_MODE, true)
        if (!prefs.getBoolean(KEY_ENABLED, false) && prefs.getStringSet(KEY_SITES, emptySet()).orEmpty().isNotEmpty()) {
            edit.putBoolean(KEY_ENABLED, true)
        }
        edit.apply()
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    /** A random moment in the Schedule window: the rest of it when it's open at [now], else all of
     * the next one. Null without a window (off, or start and end the same: no restriction). */
    fun randomStartInWindow(context: Context, now: Long = System.currentTimeMillis(), random: kotlin.random.Random = kotlin.random.Random): Long? {
        if (!GalleryDlPreferences.isScheduleEnabled(context)) return null
        val start = GalleryDlPreferences.getScheduleStartMinutes(context).coerceIn(0, 1439)
        val end = GalleryDlPreferences.getScheduleEndMinutes(context).coerceIn(0, 1439)
        return randomStartInWindow(start, end, java.util.Calendar.getInstance().apply { timeInMillis = now }, random)
    }

    /** Maximum safety margin kept before the schedule window closes so randomly timed downloads
     * have room to finish instead of starting seconds before the end time. Shorter windows scale
     * the margin down to 20% of the remaining window. */
    internal const val END_BUFFER_MS = 30 * 60_000L

    internal fun randomStartInWindow(startMin: Int, endMin: Int, now: java.util.Calendar, random: kotlin.random.Random = kotlin.random.Random): Long? {
        if (startMin == endMin) return null
        val open = now.timeInMillis + DispatchTiming.windowDelayMillis(startMin, endMin, now)
        // The window's last minute, to its end: the end time is part of the window.
        // Set MILLISECOND = 999 and check `< open` so the final second of endMin (e.g. 06:00:59.500)
        // never wraps `close` to tomorrow and picks a random time outside the window.
        val close = java.util.Calendar.getInstance(now.timeZone).apply {
            timeInMillis = open
            set(java.util.Calendar.HOUR_OF_DAY, endMin / 60)
            set(java.util.Calendar.MINUTE, endMin % 60)
            set(java.util.Calendar.SECOND, 59)
            set(java.util.Calendar.MILLISECOND, 999)
            if (timeInMillis < open) add(java.util.Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis
        val span = close - open
        if (span <= 0L) return open
        val buffer = minOf(END_BUFFER_MS, span / 5L)
        val latest = (close - buffer).coerceAtLeast(open)
        return if (latest > open) random.nextLong(open, latest) else open
    }

    private const val KEY_RANDOM_STARTS = "random_start_ids"

    /** Whether [downloadId]'s own start time is a random one ([randomStartInWindow]), not one the
     * user picked with "Start at…". */
    fun isRandomStart(context: Context, downloadId: String): Boolean =
        downloadId in state(context).getStringSet(KEY_RANDOM_STARTS, emptySet()).orEmpty()

    fun markRandomStart(context: Context, downloadId: String) = editRandomStarts(context) { it + downloadId }

    fun unmarkRandomStart(context: Context, downloadId: String) = editRandomStarts(context) { it - downloadId }

    @Synchronized
    fun allRandomStarts(context: Context): Set<String> =
        state(context).getStringSet(KEY_RANDOM_STARTS, emptySet()).orEmpty().toSet()

    /** Every download with a random start time; the marks are cleared. */
    @Synchronized
    fun takeRandomStarts(context: Context): Set<String> {
        val ids = state(context).getStringSet(KEY_RANDOM_STARTS, emptySet()).orEmpty().toSet()
        state(context).edit().remove(KEY_RANDOM_STARTS).commit()
        return ids
    }

    @Synchronized
    private fun editRandomStarts(context: Context, change: (Set<String>) -> Set<String>) {
        val now = state(context).getStringSet(KEY_RANDOM_STARTS, emptySet()).orEmpty().toSet()
        state(context).edit().putStringSet(KEY_RANDOM_STARTS, change(now)).commit()
    }

    /** The chosen sites (registrable domains, "instagram.com"), sorted. */
    fun sites(context: Context): List<String> =
        prefs(context).getStringSet(KEY_SITES, emptySet()).orEmpty().sorted()

    /** Adds [site] (typed as "instagram.com", "www.instagram.com" or a whole link). Returns the
     * site as kept, or null when it isn't one. */
    fun addSite(context: Context, site: String): String? {
        val key = siteOf(site) ?: return null
        prefs(context).edit().putStringSet(KEY_SITES, sites(context).toSet() + key).apply()
        return key
    }

    /** The chosen sites become [sites] (each as [siteOf] keeps it; ones that aren't sites dropped). */
    fun setSites(context: Context, sites: Set<String>) {
        prefs(context).edit().putStringSet(KEY_SITES, sites.mapNotNull(::siteOf).toSet()).apply()
    }

    fun removeSite(context: Context, site: String) {
        prefs(context).edit().putStringSet(KEY_SITES, sites(context).toSet() - site).apply()
    }

    /** Whether [url]'s download gets a random start time when scheduled: the switch on, and its
     * site chosen if any are ([sites] may be given, read once for many); none chosen, every site.
     * With the window on. */
    fun randomStartFor(context: Context, url: String, sites: Collection<String> = sites(context)): Boolean =
        GalleryDlPreferences.isScheduleEnabled(context) && isEnabled(context) &&
            (sites.isEmpty() || siteOf(url)?.let { it in sites } == true)

    /** The site of [input], a link or a bare domain: its registrable domain, lowercase. */
    fun siteOf(input: String): String? {
        val text = input.trim().lowercase()
        if (text.isEmpty()) return null
        val withScheme = if ("://" in text) text else "https://$text"
        val host = runCatching { java.net.URI(withScheme).host }.getOrNull()?.trimEnd('.')
            ?.takeIf { it.contains('.') && it.all { c -> c.isLetterOrDigit() || c == '.' || c == '-' } }
            ?: return null
        return CookieStore.registrableDomain(host.removePrefix("www."))
    }

    const val SCHEDULE_GROUP = "schedule"

    private fun state(context: Context) = context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
    private fun nextKey(group: String) = "next_$group"

    /** When [group]'s next download may start (0: whenever). */
    fun nextStart(context: Context, group: String): Long = state(context).getLong(nextKey(group), 0L)

    /** [group]'s previous download just finished: the next one waits a random [range] from now. */
    fun scheduleNext(context: Context, group: String, range: Range, now: Long = System.currentTimeMillis(), random: kotlin.random.Random = kotlin.random.Random) {
        state(context).edit().putLong(nextKey(group), now + gapMillis(range, random)).apply()
    }

    /** A random gap within [range], to the second. */
    internal fun gapMillis(range: Range, random: kotlin.random.Random = kotlin.random.Random): Long {
        val r = range.normalized()
        val lo = r.minMinutes * 60L
        val hi = r.maxMinutes * 60L
        return (if (hi > lo) random.nextLong(lo, hi + 1) else lo) * 1000L
    }
}
