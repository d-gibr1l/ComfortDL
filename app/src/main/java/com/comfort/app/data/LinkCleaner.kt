package com.comfort.app.data

import android.content.Context

/** "Clean links": a link without the bits that only say who shared it and how ("?si=", "?igsh=",
 * "utm_…", X's "?s=&t="), for what's downloaded, saved, copied and shared. Narrower than
 * [UrlKey]'s list, which only tells two links apart: this one is the link itself, so a parameter
 * that names the page on some site ("t" is a forum topic) is only cut where it's known to be
 * share data. Scheme, host, path and fragment stay as typed. */
object LinkCleaner {

    /** [url] cleaned when the setting is on; otherwise as given. */
    fun cleanIfOn(context: Context, url: String): String =
        if (GalleryDlPreferences.isCleanLinks(context)) clean(url) else url

    fun clean(url: String): String {
        val raw = url.trim()
        val q = raw.indexOf('?')
        if (q < 0) return raw
        // "#/page?x=1": an app's route in the fragment, not the link's query.
        val hash = raw.indexOf('#')
        if (hash in 0 until q) return raw
        val end = raw.indexOf('#', q).let { if (it < 0) raw.length else it }
        val base = raw.substring(0, q)
        val afterScheme = base.substringAfter("://", "")
        if (afterScheme.isEmpty()) return raw
        val hostPart = afterScheme.substringBefore('/')
        var host = hostPart.substringAfter('@').substringBefore(':').lowercase()
        for (prefix in listOf("www.", "mobile.", "m.")) host = host.removePrefix(prefix)
        val path = afterScheme.substring(hostPart.length)

        fun on(sites: Collection<String>) = sites.any { host == it || host.endsWith(".$it") }
        val x = on(UrlKey.X_HOSTS)
        // A post its path names on its own: the whole query is share data (TikTok's copied links
        // carry twenty-odd parameters, X's a fresh token every copy).
        val pathNamesPost = (x && UrlKey.X_STATUS.containsMatchIn(path)) ||
            UrlKey.PATH_IDS.any { (site, pattern, _) -> on(listOf(site)) && pattern.containsMatchIn(path) }
        val siteShare = when {
            x -> setOf("s", "t")
            on(UrlKey.YT_HOSTS) -> setOf("feature", "pp")
            else -> emptySet()
        }
        val kept = if (pathNamesPost) emptyList() else raw.substring(q + 1, end).split('&').filter { param ->
            val name = param.substringBefore('=').lowercase()
            param.isNotEmpty() && name !in UrlKey.SHARE_PARAMS && name !in siteShare && !name.startsWith("utm_")
        }
        return base + (if (kept.isEmpty()) "" else "?" + kept.joinToString("&")) + raw.substring(end)
    }
}
