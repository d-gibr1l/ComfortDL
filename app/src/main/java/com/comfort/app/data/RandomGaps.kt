package com.comfort.app.data

import android.content.Context
import org.json.JSONObject

/** Random timing (Settings › Downloads › Schedule), to look less like a bot to sites that wall
 * rapid repeat requests (Instagram's rate limits):
 *
 * - **Random start times** ([isEnabled], with the Schedule window on): each scheduled download
 *   gets a random start time anywhere in the window ([randomStartInWindow]), kept as its own start
 *   time (DownloadEntity.scheduledAt) and marked as random ([isRandomStart]) so it isn't taken for
 *   one the user picked. They still run one at a time (worker.PacingGate).
 * - **Chosen sites** ([sites]): that site's downloads one at a time, any time (Schedule or not),
 *   each a random gap of its own range after the site's previous one finished. Other sites
 *   aren't held up.
 *
 * The next start of each group and the random-start marks are kept here so they survive the app
 * being closed. */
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
    val DEFAULT_RANGE = Range(2, 10)

    // Settings (in GalleryDlPrefs, so Backup & restore carries them).
    private const val KEY_ENABLED = "random_gaps_enabled"
    private const val KEY_SITES = "random_gaps_sites"

    // When each group may next start: the app's state, not a setting (own file, not backed up).
    private const val STATE_PREFS = "random_gaps_state"

    private fun prefs(context: Context) = context.getSharedPreferences(GalleryDlPreferences.PREFS_NAME, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    /** Random start times are on: the setting, and a Schedule window to put them in. */
    fun randomStartsOn(context: Context): Boolean =
        isEnabled(context) && GalleryDlPreferences.isScheduleEnabled(context)

    /** A random moment in the Schedule window: the rest of it when it's open at [now], else all of
     * the next one. Null without a window (off, or start and end the same: no restriction). */
    fun randomStartInWindow(context: Context, now: Long = System.currentTimeMillis(), random: kotlin.random.Random = kotlin.random.Random): Long? {
        if (!GalleryDlPreferences.isScheduleEnabled(context)) return null
        val start = GalleryDlPreferences.getScheduleStartMinutes(context).coerceIn(0, 1439)
        val end = GalleryDlPreferences.getScheduleEndMinutes(context).coerceIn(0, 1439)
        return randomStartInWindow(start, end, java.util.Calendar.getInstance().apply { timeInMillis = now }, random)
    }

    internal fun randomStartInWindow(startMin: Int, endMin: Int, now: java.util.Calendar, random: kotlin.random.Random = kotlin.random.Random): Long? {
        if (startMin == endMin) return null
        val open = now.timeInMillis + DispatchTiming.windowDelayMillis(startMin, endMin, now)
        // The window's last minute, to its end: the end time is part of the window.
        val close = java.util.Calendar.getInstance(now.timeZone).apply {
            timeInMillis = open
            set(java.util.Calendar.HOUR_OF_DAY, endMin / 60)
            set(java.util.Calendar.MINUTE, endMin % 60)
            set(java.util.Calendar.SECOND, 59)
            set(java.util.Calendar.MILLISECOND, 0)
            if (timeInMillis <= open) add(java.util.Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis
        return if (close > open) random.nextLong(open, close) else open
    }

    private const val KEY_RANDOM_STARTS = "random_start_ids"

    /** Whether [downloadId]'s own start time is a random one ([randomStartInWindow]), not one the
     * user picked with "Start at…". */
    fun isRandomStart(context: Context, downloadId: String): Boolean =
        downloadId in state(context).getStringSet(KEY_RANDOM_STARTS, emptySet()).orEmpty()

    fun markRandomStart(context: Context, downloadId: String) = editRandomStarts(context) { it + downloadId }

    fun unmarkRandomStart(context: Context, downloadId: String) = editRandomStarts(context) { it - downloadId }

    /** Every download with a random start time; the marks are cleared. */
    fun takeRandomStarts(context: Context): Set<String> {
        val ids = state(context).getStringSet(KEY_RANDOM_STARTS, emptySet()).orEmpty().toSet()
        state(context).edit().remove(KEY_RANDOM_STARTS).apply()
        return ids
    }

    @Synchronized
    private fun editRandomStarts(context: Context, change: (Set<String>) -> Set<String>) {
        val now = state(context).getStringSet(KEY_RANDOM_STARTS, emptySet()).orEmpty().toSet()
        state(context).edit().putStringSet(KEY_RANDOM_STARTS, change(now)).commit()
    }

    /** The chosen sites (registrable domains, "instagram.com") with their own ranges, in the
     * order they were added. */
    fun sites(context: Context): Map<String, Range> {
        val json = runCatching { JSONObject(prefs(context).getString(KEY_SITES, null) ?: return emptyMap()) }.getOrNull()
            ?: return emptyMap()
        return buildMap {
            json.keys().forEach { site ->
                val o = json.optJSONObject(site) ?: return@forEach
                put(site, Range(o.optInt("min", DEFAULT_RANGE.minMinutes), o.optInt("max", DEFAULT_RANGE.maxMinutes)).normalized())
            }
        }
    }

    private fun saveSites(context: Context, sites: Map<String, Range>) {
        val json = JSONObject()
        sites.forEach { (site, r) -> json.put(site, JSONObject().put("min", r.minMinutes).put("max", r.maxMinutes)) }
        prefs(context).edit().putString(KEY_SITES, json.toString()).apply()
    }

    /** Adds or changes [site] (typed as "instagram.com", "www.instagram.com" or a whole link).
     * Returns the site as kept, or null when it isn't one. */
    fun setSite(context: Context, site: String, range: Range): String? {
        val key = siteOf(site) ?: return null
        saveSites(context, sites(context) + (key to range.normalized()))
        return key
    }

    fun removeSite(context: Context, site: String) {
        saveSites(context, sites(context) - site)
        state(context).edit().remove(nextKey(siteGroup(site))).apply()
    }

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

    fun siteGroup(site: String) = "site:$site"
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
