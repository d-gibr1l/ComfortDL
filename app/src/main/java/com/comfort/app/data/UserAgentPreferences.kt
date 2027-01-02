package com.comfort.app.data

import android.content.Context
import android.content.SharedPreferences

/**
 * User-Agent selection, per-domain cookie User-Agent tracking, desktop Chrome UA synthesis, and
 * cookie domain filtering helpers delegated from [GalleryDlPreferences].
 */
internal object UserAgentPreferences {

    // Desktop mode's before it followed the phone's Chrome: the user agent cookies saved before
    // the browser's own was recorded were made with.
    private const val LEGACY_CHROME_MAJOR = "120"
    private const val LEGACY_DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    private val CHROME_MAJOR_RE = Regex("""Chrome/(\d+)""")

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(GalleryDlPreferences.PREFS_NAME, Context.MODE_PRIVATE)

    // Spotify downloads through yt-dlp: the same choice.
    private fun engineKey(engine: DownloadEngine) =
        if (engine == DownloadEngine.SPOTIFY) DownloadEngine.YT_DLP.name else engine.name

    /** Instagram's user agent (Instaloader's page): "MATCH" the phone's browser, the one the in-app
     * sign-in used (the default); "DEFAULT" for its own ("INSTALOADER", as first saved, reads as it); "CUSTOM" for [getInstagramUserAgentCustom]. */
    fun getInstagramUserAgentMode(context: Context): String =
        (prefs(context).getString("instagram_user_agent_mode", "MATCH") ?: "MATCH")
            .let { if (it == "INSTALOADER") "DEFAULT" else it }

    fun getInstagramUserAgentCustom(context: Context): String =
        prefs(context).getString("instagram_user_agent_custom", "").orEmpty()

    fun setInstagramUserAgent(context: Context, mode: String, custom: String) {
        prefs(context).edit()
            .putString("instagram_user_agent_mode", mode)
            .putString("instagram_user_agent_custom", custom)
            .apply()
    }

    /** [engine]'s user agent choice (its page's User agent): "DEFAULT" leaves it to the engine
     * (yt-dlp's and gallery-dl's default: yt-dlp's impersonation keeps its own matched to its
     * connection), "MATCH" the phone's browser, "CUSTOM" the user's. Instaloader's is Instagram's
     * (getInstagramUserAgentMode, "MATCH" being its default). */
    fun getUserAgentMode(context: Context, engine: DownloadEngine): String = when (engine) {
        DownloadEngine.INSTALOADER -> getInstagramUserAgentMode(context)
        else -> prefs(context).getString("user_agent_mode_${engineKey(engine)}", "DEFAULT") ?: "DEFAULT"
    }

    fun getUserAgentCustom(context: Context, engine: DownloadEngine): String = when (engine) {
        DownloadEngine.INSTALOADER -> getInstagramUserAgentCustom(context)
        else -> prefs(context).getString("user_agent_custom_${engineKey(engine)}", "").orEmpty()
    }

    fun setUserAgent(context: Context, engine: DownloadEngine, mode: String, custom: String) {
        if (engine == DownloadEngine.INSTALOADER) return setInstagramUserAgent(context, mode, custom)
        prefs(context).edit()
            .putString("user_agent_mode_${engineKey(engine)}", mode)
            .putString("user_agent_custom_${engineKey(engine)}", custom)
            .apply()
    }

    /** The user agent [engine] sends for [url] (Instagram for Instaloader), or "" for its own.
     * "MATCH" is the one Comfort's browser used when it saved that site's cookies (desktop mode's,
     * for a sign-in from Cookies & Login). A site with no cookies saved: Instaloader's is the
     * browser's own (WebView's), yt-dlp's and gallery-dl's their own, there being no cookies to
     * match. They got the phone's WebView one, a mobile browser's, and a site gives a mobile
     * browser its mobile pages, not the ones the engines read: SoundCloud's had no client id
     * yt-dlp could find in any of its 36 scripts, and every SoundCloud link failed (found testing
     * new sites). */
    fun userAgent(context: Context, engine: DownloadEngine, url: String? = null): String = when (getUserAgentMode(context, engine)) {
        "CUSTOM" -> getUserAgentCustom(context, engine).trim()
        "MATCH" -> {
            val instaloader = engine == DownloadEngine.INSTALOADER
            val host = (if (instaloader) "instagram.com" else url)
                ?.let { runCatching { java.net.URI(if (it.contains("://")) it else "https://$it").host }.getOrNull() }
            host?.let { getCookieUserAgent(context, CookieStore.registrableDomain(it)) }
                ?: if (instaloader) runCatching { android.webkit.WebSettings.getDefaultUserAgent(context) }.getOrDefault("") else ""
        }
        else -> ""
    }

    /** The in-app browser's desktop mode user agent (WebBrowser), the one Cookies & Login signs in
     * with: desktop Chrome on Windows at the phone's own Chrome (WebView) version, so it's never
     * years old (a fixed Chrome/120 was, by late 2026). Chrome itself reports only the major
     * version on the desktop ("157.0.0.0"). */
    fun browserDesktopUserAgent(context: Context): String {
        val major = runCatching { android.webkit.WebSettings.getDefaultUserAgent(context) }.getOrNull()
            ?.let { CHROME_MAJOR_RE.find(it)?.groupValues?.get(1) }
            ?: LEGACY_CHROME_MAJOR
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
    }

    /** The user agent Comfort's browser used when it saved [domain]'s cookies. Cookies saved before
     * that was recorded: desktop mode's, the way Cookies & Login signs in. */
    fun getCookieUserAgent(context: Context, domain: String): String? =
        prefs(context).getString("cookie_user_agent_$domain", null)?.takeIf { it.isNotBlank() }
            ?: LEGACY_DESKTOP_USER_AGENT.takeIf { hasCookiesFor(context, domain) }

    private fun hasCookiesFor(context: Context, domain: String): Boolean =
        CookieStore.read(context).lineSequence().any { line ->
            val host = line.removePrefix("#HttpOnly_").substringBefore('\t').trimStart('.')
            !line.startsWith("# ") && host.isNotEmpty() && (host == domain || host.endsWith(".$domain"))
        }

    fun setCookieUserAgent(context: Context, domain: String, userAgent: String) {
        prefs(context).edit().putString("cookie_user_agent_$domain", userAgent).apply()
    }

    /** Filters raw Netscape cookies.txt content down to only the domains NOT in [disabledDomains]
     * — same registrable-domain extraction (CookieStore.registrableDomain, from a cookie's own
     * domain field, minus any leading ".") the Cookies & Login screen's own per-site grouping
     * uses for its rows, kept here rather than imported from the UI since this is a plain data
     * transform DownloadWorker needs at download time, not a UI concern. Comment lines and
     * anything that doesn't look like a real cookie row pass through untouched. */
    fun filterCookiesByDisabledDomains(content: String, disabledDomains: Set<String>): String {
        if (disabledDomains.isEmpty()) return content
        return content.lineSequence().filter { rawLine ->
            val trimmed = rawLine.trimEnd('\r')
            val dataLine = trimmed.removePrefix("#HttpOnly_")
            if (trimmed.isBlank() || (dataLine.startsWith("#") && dataLine == trimmed)) return@filter true
            var start = 0
            while (start < dataLine.length && dataLine[start].isWhitespace()) start++
            var end = start
            while (end < dataLine.length && !dataLine[end].isWhitespace()) end++
            if (start >= end) return@filter true
            val domainField = dataLine.substring(start, end)
            val registrable = CookieStore.registrableDomain(domainField)
            registrable !in disabledDomains
        }.joinToString("\n")
    }
}
