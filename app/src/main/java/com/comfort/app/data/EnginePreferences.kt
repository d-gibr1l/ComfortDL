package com.comfort.app.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Engine update channels, custom forks, update prompt/notification tracking, deferred engine
 * updates, engine enablement/ordering, site host overrides, and aria2 toggles — backed by
 * [GalleryDlPreferences.PREFS_NAME] and delegated from [GalleryDlPreferences].
 */
internal object EnginePreferences {

    private const val KEY_PROMPTED_APP_VERSION = "update_prompted_app_version"
    private const val KEY_PROMPTED_APP_AT_MS = "update_prompted_app_at_ms"
    private const val KEY_PROMPTED_APP_COUNT = "update_prompted_app_count"
    private const val KEY_NOTIFIED_APP_VERSION = "update_notified_app_version"
    private const val KEY_NOTIFIED_APP_AT_MS = "update_notified_app_at_ms"
    private const val KEY_NOTIFIED_APP_COUNT = "update_notified_app_count"
    private const val KEY_PROMPTED_ENGINE_VERSIONS = "update_prompted_engine_versions"
    private const val KEY_ENGINE_UPDATES_PUT_OFF = "engine_updates_put_off"

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(GalleryDlPreferences.PREFS_NAME, Context.MODE_PRIVATE)

    fun getEngineFork(context: Context, packageName: String): String =
        prefs(context).getString("engine_fork_$packageName", "").orEmpty()

    fun getEngineForkBranch(context: Context, packageName: String): String =
        prefs(context).getString("engine_fork_branch_$packageName", "").orEmpty()

    fun setEngineFork(context: Context, packageName: String, repo: String, branch: String) {
        prefs(context).edit()
            .putString("engine_fork_$packageName", repo)
            .putString("engine_fork_branch_$packageName", branch)
            .apply()
    }

    private fun getUpdateChannel(context: Context, key: String): EngineUpdateChannel {
        val stored = prefs(context).getString(key, EngineUpdateChannel.STABLE.name)
        return runCatching { EngineUpdateChannel.valueOf(stored ?: EngineUpdateChannel.STABLE.name) }
            .getOrDefault(EngineUpdateChannel.STABLE)
    }

    private fun setUpdateChannel(context: Context, key: String, channel: EngineUpdateChannel) {
        prefs(context).edit().putString(key, channel.name).apply()
    }

    fun getYtDlpUpdateChannel(context: Context): EngineUpdateChannel =
        getUpdateChannel(context, GalleryDlPreferences.KEY_YTDLP_UPDATE_CHANNEL)

    fun setYtDlpUpdateChannel(context: Context, channel: EngineUpdateChannel) =
        setUpdateChannel(context, GalleryDlPreferences.KEY_YTDLP_UPDATE_CHANNEL, channel)

    fun getGalleryDlUpdateChannel(context: Context): EngineUpdateChannel =
        getUpdateChannel(context, GalleryDlPreferences.KEY_GALLERYDL_UPDATE_CHANNEL)

    fun setGalleryDlUpdateChannel(context: Context, channel: EngineUpdateChannel) =
        setUpdateChannel(context, GalleryDlPreferences.KEY_GALLERYDL_UPDATE_CHANNEL, channel)

    fun getInstaloaderUpdateChannel(context: Context): EngineUpdateChannel =
        getUpdateChannel(context, GalleryDlPreferences.KEY_INSTALOADER_UPDATE_CHANNEL)

    fun setInstaloaderUpdateChannel(context: Context, channel: EngineUpdateChannel) =
        setUpdateChannel(context, GalleryDlPreferences.KEY_INSTALOADER_UPDATE_CHANNEL, channel)

    fun isEngineEnabled(context: Context, engine: DownloadEngine): Boolean = when (engine) {
        DownloadEngine.INSTALOADER -> isInstaloaderForInstagram(context)
        DownloadEngine.SPOTIFY -> isEngineEnabled(context, DownloadEngine.YT_DLP)
        else -> prefs(context).getBoolean(GalleryDlPreferences.KEY_ENGINE_ENABLED_PREFIX + engine.name, true)
    }

    fun setEngineEnabled(context: Context, engine: DownloadEngine, enabled: Boolean) {
        when (engine) {
            DownloadEngine.INSTALOADER -> setInstaloaderForInstagram(context, enabled)
            DownloadEngine.SPOTIFY -> Unit
            else -> prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_ENGINE_ENABLED_PREFIX + engine.name, enabled).apply()
        }
    }

    fun getSiteHosts(context: Context, key: String): Set<String> =
        prefs(context).getStringSet(key, emptySet()).orEmpty().toSet()

    fun setSiteHosts(context: Context, key: String, hosts: Set<String>) {
        prefs(context).edit().putStringSet(key, hosts).apply()
    }

    fun setAllSiteHostSets(
        context: Context,
        yt: Set<String>,
        gdl: Set<String>,
        removed: Set<String>,
        both: Set<String>,
        deleted: Set<String>,
    ) {
        prefs(context).edit()
            .putStringSet(GalleryDlPreferences.KEY_SITES_YT_DLP, yt)
            .putStringSet(GalleryDlPreferences.KEY_SITES_GALLERY_DL, gdl)
            .putStringSet(GalleryDlPreferences.KEY_SITES_YT_DLP_REMOVED, removed)
            .putStringSet(GalleryDlPreferences.KEY_SITES_BOTH, both)
            .putStringSet(GalleryDlPreferences.KEY_SITES_DELETED, deleted)
            .apply()
    }

    fun getEngineOrder(context: Context): List<String>? =
        prefs(context).getString(GalleryDlPreferences.KEY_ENGINE_ORDER, null)?.split(',')?.filter { it.isNotBlank() }

    fun setEngineOrder(context: Context, order: List<String>) {
        prefs(context).edit().putString(GalleryDlPreferences.KEY_ENGINE_ORDER, order.joinToString(",")).apply()
    }

    fun isInstaloaderForInstagram(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_INSTALOADER_FOR_INSTAGRAM, true)

    fun setInstaloaderForInstagram(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_INSTALOADER_FOR_INSTAGRAM, enabled).apply()
    }

    fun isAria2Enabled(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_ARIA2_ENABLED, false)

    fun setAria2Enabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_ARIA2_ENABLED, enabled)
            // When it was turned off, for Aria2Runtime.sweepIfUnused; cleared while on.
            .apply {
                if (enabled) remove(GalleryDlPreferences.KEY_ARIA2_OFF_SINCE)
                else putLong(GalleryDlPreferences.KEY_ARIA2_OFF_SINCE, System.currentTimeMillis())
            }
            .apply()
    }

    fun getAria2OffSinceMs(context: Context): Long =
        prefs(context).getLong(GalleryDlPreferences.KEY_ARIA2_OFF_SINCE, 0L)

    fun setAria2OffSinceMs(context: Context, ms: Long) {
        prefs(context).edit().putLong(GalleryDlPreferences.KEY_ARIA2_OFF_SINCE, ms).apply()
    }

    fun getPromptedAppVersion(context: Context): String? = prefs(context).getString(KEY_PROMPTED_APP_VERSION, null)
    fun setPromptedAppVersion(context: Context, version: String) = prefs(context).edit().putString(KEY_PROMPTED_APP_VERSION, version).apply()
    fun getPromptedAppAtMs(context: Context): Long = prefs(context).getLong(KEY_PROMPTED_APP_AT_MS, 0L)
    fun setPromptedAppAtMs(context: Context, ms: Long) = prefs(context).edit().putLong(KEY_PROMPTED_APP_AT_MS, ms).apply()
    fun getPromptedAppCount(context: Context): Int = prefs(context).getInt(KEY_PROMPTED_APP_COUNT, 0)
    fun setPromptedAppCount(context: Context, count: Int) = prefs(context).edit().putInt(KEY_PROMPTED_APP_COUNT, count).apply()
    fun getNotifiedAppVersion(context: Context): String? = prefs(context).getString(KEY_NOTIFIED_APP_VERSION, null)
    fun setNotifiedAppVersion(context: Context, version: String) = prefs(context).edit().putString(KEY_NOTIFIED_APP_VERSION, version).apply()
    fun getNotifiedAppAtMs(context: Context): Long = prefs(context).getLong(KEY_NOTIFIED_APP_AT_MS, 0L)
    fun setNotifiedAppAtMs(context: Context, ms: Long) = prefs(context).edit().putLong(KEY_NOTIFIED_APP_AT_MS, ms).apply()
    fun getNotifiedAppCount(context: Context): Int = prefs(context).getInt(KEY_NOTIFIED_APP_COUNT, 0)
    fun setNotifiedAppCount(context: Context, count: Int) = prefs(context).edit().putInt(KEY_NOTIFIED_APP_COUNT, count).apply()
    fun getPromptedEngineVersions(context: Context): String? = prefs(context).getString(KEY_PROMPTED_ENGINE_VERSIONS, null)
    fun setPromptedEngineVersions(context: Context, versions: String) = prefs(context).edit().putString(KEY_PROMPTED_ENGINE_VERSIONS, versions).apply()

    fun getEngineUpdatesPutOff(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_ENGINE_UPDATES_PUT_OFF, emptySet()).orEmpty().toSet()

    @Synchronized
    fun setEngineUpdatePutOff(context: Context, engine: String, putOff: Boolean) {
        val now = getEngineUpdatesPutOff(context)
        val next = if (putOff) now + engine else now - engine
        if (next != now) prefs(context).edit().putStringSet(KEY_ENGINE_UPDATES_PUT_OFF, next).commit()
    }

    fun isAutoUpdateEnginesEnabled(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_AUTO_UPDATE_ENGINES, true)

    fun setAutoUpdateEnginesEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_AUTO_UPDATE_ENGINES, enabled).apply()
    }
}
