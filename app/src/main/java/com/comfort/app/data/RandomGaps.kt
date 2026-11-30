package com.comfort.app.data

import android.content.Context
import org.json.JSONObject

/** Random gaps between downloads (Settings › Downloads › Schedule), to look less like a bot to
 * sites that wall rapid repeat requests (Instagram's rate limits):
 *
 * - **Scheduled downloads** ([isEnabled], with the Schedule window on): one at a time, each
 *   starting a random [range] after the previous one finished.
 * - **Chosen sites** ([sites]): that site's downloads one at a time, any time (Schedule or not),
 *   each a random gap of its own range after the site's previous one finished. Other sites
 *   aren't held up.
 *
 * The waiting itself is worker.PacingGate's; the next start of each group is kept here so it
 * survives the app being closed. */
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
    private const val KEY_MIN = "random_gaps_min_minutes"
    private const val KEY_MAX = "random_gaps_max_minutes"
    private const val KEY_SITES = "random_gaps_sites"

    // When each group may next start: the app's state, not a setting (own file, not backed up).
    private const val STATE_PREFS = "random_gaps_state"

    private fun prefs(context: Context) = context.getSharedPreferences(GalleryDlPreferences.PREFS_NAME, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun range(context: Context): Range = Range(
        prefs(context).getInt(KEY_MIN, DEFAULT_RANGE.minMinutes),
        prefs(context).getInt(KEY_MAX, DEFAULT_RANGE.maxMinutes),
    ).normalized()

    fun setRange(context: Context, range: Range) {
        prefs(context).edit().putInt(KEY_MIN, range.minMinutes).putInt(KEY_MAX, range.maxMinutes).apply()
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
