package com.comfort.app.data

import android.content.Context
import android.content.SharedPreferences

enum class BrowserSearchEngine(val key: String, val label: String, val homeUrl: String, private val queryPrefix: String) {
    GOOGLE("google", "Google", "https://www.google.com", "https://www.google.com/search?q="),
    DUCKDUCKGO("ddg", "DuckDuckGo", "https://duckduckgo.com", "https://duckduckgo.com/?q="),
    BRAVE("brave", "Brave", "https://search.brave.com", "https://search.brave.com/search?q="),
    BING("bing", "Bing", "https://www.bing.com", "https://www.bing.com/search?q="),
    STARTPAGE("startpage", "Startpage", "https://www.startpage.com", "https://www.startpage.com/do/search?query="),
    ;

    fun searchUrl(query: String): String = queryPrefix + java.net.URLEncoder.encode(query, "UTF-8")

    companion object {
        fun fromKey(key: String?): BrowserSearchEngine = entries.firstOrNull { it.key == key } ?: GOOGLE
    }
}

enum class BrowserStartMode(val key: String) {
    START_PAGE("start_page"),
    SEARCH_ENGINE("search_engine"),
    ;

    companion object {
        fun fromKey(key: String?): BrowserStartMode = entries.firstOrNull { it.key == key } ?: START_PAGE
    }
}

enum class BrowserFabMode(val key: String) {
    ALWAYS("always"),
    WHEN_FOUND("when_found"),
    OFF("off"),
    ;

    companion object {
        fun fromKey(key: String?): BrowserFabMode = entries.firstOrNull { it.key == key } ?: ALWAYS
    }
}

/**
 * In-app browser settings backed by [GalleryDlPreferences.PREFS_NAME], kept separate from
 * download engine preferences and delegated through [GalleryDlPreferences].
 */
internal object BrowserPreferences {

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(GalleryDlPreferences.PREFS_NAME, Context.MODE_PRIVATE)

    fun isAdblock(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_BROWSER_ADBLOCK, true)

    fun setAdblock(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_BROWSER_ADBLOCK, enabled).apply()
    }

    fun adblockAllowedSites(context: Context): Set<String> =
        GalleryDlPreferences.getSiteHosts(context, GalleryDlPreferences.KEY_ADBLOCK_ALLOWED_SITES)

    fun setAdblockAllowed(context: Context, host: String, allowed: Boolean) {
        val site = host.lowercase().removePrefix("www.")
        val now = adblockAllowedSites(context)
        GalleryDlPreferences.setSiteHosts(context, GalleryDlPreferences.KEY_ADBLOCK_ALLOWED_SITES, if (allowed) now + site else now - site)
    }

    fun getSearchEngine(context: Context): BrowserSearchEngine =
        BrowserSearchEngine.fromKey(prefs(context).getString(GalleryDlPreferences.KEY_BROWSER_SEARCH_ENGINE, null))

    fun setSearchEngine(context: Context, engine: BrowserSearchEngine) {
        prefs(context).edit().putString(GalleryDlPreferences.KEY_BROWSER_SEARCH_ENGINE, engine.key).apply()
    }

    fun getStartMode(context: Context): BrowserStartMode =
        BrowserStartMode.fromKey(prefs(context).getString(GalleryDlPreferences.KEY_BROWSER_START_MODE, null))

    fun setStartMode(context: Context, mode: BrowserStartMode) {
        prefs(context).edit().putString(GalleryDlPreferences.KEY_BROWSER_START_MODE, mode.key).apply()
    }

    fun isDesktopDefault(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_BROWSER_DESKTOP_DEFAULT, false)

    fun setDesktopDefault(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_BROWSER_DESKTOP_DEFAULT, enabled).apply()
    }

    fun getFabMode(context: Context): BrowserFabMode =
        BrowserFabMode.fromKey(prefs(context).getString(GalleryDlPreferences.KEY_BROWSER_FAB_MODE, null))

    fun setFabMode(context: Context, mode: BrowserFabMode) {
        prefs(context).edit().putString(GalleryDlPreferences.KEY_BROWSER_FAB_MODE, mode.key).apply()
    }

    fun isFabOnLeft(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_BROWSER_FAB_LEFT, false)

    fun getFabY(context: Context): Float =
        prefs(context).getFloat(GalleryDlPreferences.KEY_BROWSER_FAB_Y, 1f).coerceIn(0f, 1f)

    fun setFabPlace(context: Context, onLeft: Boolean, y: Float) {
        prefs(context).edit()
            .putBoolean(GalleryDlPreferences.KEY_BROWSER_FAB_LEFT, onLeft)
            .putFloat(GalleryDlPreferences.KEY_BROWSER_FAB_Y, y.coerceIn(0f, 1f))
            .apply()
    }

    fun isMediaSniffer(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_BROWSER_MEDIA_SNIFFER, true)

    fun setMediaSniffer(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_BROWSER_MEDIA_SNIFFER, enabled).apply()
    }

    fun isRouteInstagram(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_BROWSER_ROUTE_INSTAGRAM, true)

    fun setRouteInstagram(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_BROWSER_ROUTE_INSTAGRAM, enabled).apply()
    }

    fun isBlockPopups(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_BROWSER_BLOCK_POPUPS, true)

    fun setBlockPopups(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_BROWSER_BLOCK_POPUPS, enabled).apply()
    }

    fun isBlockThirdPartyCookies(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_BROWSER_BLOCK_3P_COOKIES, false)

    fun setBlockThirdPartyCookies(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_BROWSER_BLOCK_3P_COOKIES, enabled).apply()
    }

    fun isClearOnExit(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_BROWSER_CLEAR_ON_EXIT, false)

    fun setClearOnExit(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_BROWSER_CLEAR_ON_EXIT, enabled).apply()
    }

    fun isForceDark(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_BROWSER_FORCE_DARK, true)

    fun setForceDark(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_BROWSER_FORCE_DARK, enabled).apply()
    }

    fun getTextZoom(context: Context): Int =
        prefs(context).getInt(GalleryDlPreferences.KEY_BROWSER_TEXT_ZOOM, 100).coerceIn(75, 150)

    fun setTextZoom(context: Context, percent: Int) {
        prefs(context).edit().putInt(GalleryDlPreferences.KEY_BROWSER_TEXT_ZOOM, percent.coerceIn(75, 150)).apply()
    }

    fun getDesktopSize(context: Context): Int =
        prefs(context).getInt(GalleryDlPreferences.KEY_BROWSER_DESKTOP_SIZE, 100).coerceIn(70, 150)

    fun setDesktopSize(context: Context, percent: Int) {
        prefs(context).edit().putInt(GalleryDlPreferences.KEY_BROWSER_DESKTOP_SIZE, percent.coerceIn(70, 150)).apply()
    }

    /** The width, in CSS pixels, a desktop page is laid out at for [sizePercent]. */
    fun desktopWidth(sizePercent: Int): Int = Math.round(800f * 100f / sizePercent.coerceIn(70, 150))
}
