package com.comfort.app.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Concurrency, schedule window, bandwidth/size limits, proxy, retry/timeout, fragment, TLS, and
 * pacing preferences backed by [GalleryDlPreferences.PREFS_NAME] and delegated from
 * [GalleryDlPreferences].
 */
internal object NetworkPreferences {

    private val TRAILING_BYTE_UNIT_RE = Regex("(?i)b$")

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(GalleryDlPreferences.PREFS_NAME, Context.MODE_PRIVATE)

    /** Strips one trailing `b`/`B` (e.g. `"500kb"` -> `"500k"`, `"2MB"` -> `"2M"`) so both
     * gallery-dl and yt-dlp's single-letter rate/size parsers accept it. */
    internal fun sanitizeRateOrSize(raw: String): String =
        raw.trim().replace(TRAILING_BYTE_UNIT_RE, "")

    fun getConcurrentDownloads(context: Context): Int =
        prefs(context).getInt(GalleryDlPreferences.KEY_CONCURRENT_DOWNLOADS, GalleryDlPreferences.DEFAULT_CONCURRENT_DOWNLOADS)
            .coerceIn(1, GalleryDlPreferences.MAX_CONCURRENT_DOWNLOADS)

    fun setConcurrentDownloads(context: Context, count: Int) {
        prefs(context).edit().putInt(GalleryDlPreferences.KEY_CONCURRENT_DOWNLOADS, count.coerceIn(1, GalleryDlPreferences.MAX_CONCURRENT_DOWNLOADS)).apply()
    }

    fun isConcurrentDownloadsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_CONCURRENT_DOWNLOADS_ENABLED, true)

    fun setConcurrentDownloadsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_CONCURRENT_DOWNLOADS_ENABLED, enabled).apply()
    }

    fun getEffectiveConcurrentDownloads(context: Context): Int =
        if (!isConcurrentDownloadsEnabled(context)) 1 else getConcurrentDownloads(context)

    fun isWifiOnly(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_WIFI_ONLY, false)

    fun setWifiOnly(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_WIFI_ONLY, enabled).apply()
    }

    fun isScheduleEnabled(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_SCHEDULE_ENABLED, false)

    fun setScheduleEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_SCHEDULE_ENABLED, enabled).apply()
    }

    fun isAlarmSchedulingEnabled(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_ALARM_SCHEDULING_ENABLED, true)

    fun setAlarmSchedulingEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_ALARM_SCHEDULING_ENABLED, enabled).apply()
    }

    fun getScheduleStartMinutes(context: Context): Int =
        prefs(context).getInt(GalleryDlPreferences.KEY_SCHEDULE_START_MIN, 0)

    fun getScheduleEndMinutes(context: Context): Int =
        prefs(context).getInt(GalleryDlPreferences.KEY_SCHEDULE_END_MIN, 23 * 60 + 59)

    fun setScheduleWindow(context: Context, startMinutes: Int, endMinutes: Int) {
        prefs(context).edit()
            .putInt(GalleryDlPreferences.KEY_SCHEDULE_START_MIN, startMinutes)
            .putInt(GalleryDlPreferences.KEY_SCHEDULE_END_MIN, endMinutes)
            .apply()
    }

    fun getSpeedLimit(context: Context): String =
        prefs(context).getString(GalleryDlPreferences.KEY_SPEED_LIMIT, "") ?: ""

    fun setSpeedLimit(context: Context, limit: String) {
        prefs(context).edit().putString(GalleryDlPreferences.KEY_SPEED_LIMIT, sanitizeRateOrSize(limit)).apply()
    }

    fun isSpeedLimitEnabled(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_SPEED_LIMIT_ENABLED, true)

    fun setSpeedLimitEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_SPEED_LIMIT_ENABLED, enabled).apply()
    }

    fun getEffectiveSpeedLimit(context: Context): String =
        if (!isSpeedLimitEnabled(context)) "" else getSpeedLimit(context)

    fun isMaxFilesizeEnabled(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_MAX_FILESIZE_ENABLED, false)

    fun setMaxFilesizeEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_MAX_FILESIZE_ENABLED, enabled).apply()
    }

    fun getMaxFilesize(context: Context): String =
        prefs(context).getString(GalleryDlPreferences.KEY_MAX_FILESIZE, "") ?: ""

    fun setMaxFilesize(context: Context, value: String) {
        prefs(context).edit().putString(GalleryDlPreferences.KEY_MAX_FILESIZE, sanitizeRateOrSize(value)).apply()
    }

    fun getEffectiveMaxFilesize(context: Context): String? =
        if (!isMaxFilesizeEnabled(context)) null else getMaxFilesize(context).takeIf { it.isNotBlank() }

    fun getProxyUrl(context: Context): String =
        prefs(context).getString(GalleryDlPreferences.KEY_PROXY_URL, "") ?: ""

    fun setProxyUrl(context: Context, url: String) {
        prefs(context).edit().putString(GalleryDlPreferences.KEY_PROXY_URL, url.trim()).apply()
    }

    fun isProxyEnabled(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_PROXY_ENABLED, true)

    fun setProxyEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_PROXY_ENABLED, enabled).apply()
    }

    fun getEffectiveProxyUrl(context: Context): String =
        if (!isProxyEnabled(context)) "" else getProxyUrl(context)

    fun getNetworkRetries(context: Context): Int =
        prefs(context).getInt(GalleryDlPreferences.KEY_NETWORK_RETRIES, GalleryDlPreferences.DEFAULT_NETWORK_RETRIES)
            .coerceIn(1, GalleryDlPreferences.MAX_NETWORK_RETRIES)

    fun setNetworkRetries(context: Context, retries: Int) {
        prefs(context).edit().putInt(GalleryDlPreferences.KEY_NETWORK_RETRIES, retries.coerceIn(1, GalleryDlPreferences.MAX_NETWORK_RETRIES)).apply()
    }

    fun isNetworkRetriesEnabled(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_NETWORK_RETRIES_ENABLED, true)

    fun setNetworkRetriesEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_NETWORK_RETRIES_ENABLED, enabled).apply()
    }

    fun getEffectiveNetworkRetries(context: Context): String =
        if (!isNetworkRetriesEnabled(context)) "" else getNetworkRetries(context).toString()

    fun getFragmentRetries(context: Context): Int =
        prefs(context).getInt(GalleryDlPreferences.KEY_FRAGMENT_RETRIES, GalleryDlPreferences.DEFAULT_FRAGMENT_RETRIES)
            .coerceIn(1, GalleryDlPreferences.MAX_FRAGMENT_RETRIES)

    fun setFragmentRetries(context: Context, retries: Int) {
        prefs(context).edit().putInt(GalleryDlPreferences.KEY_FRAGMENT_RETRIES, retries.coerceIn(1, GalleryDlPreferences.MAX_FRAGMENT_RETRIES)).apply()
    }

    fun isFragmentRetriesEnabled(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_FRAGMENT_RETRIES_ENABLED, false)

    fun setFragmentRetriesEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_FRAGMENT_RETRIES_ENABLED, enabled).apply()
    }

    fun getEffectiveFragmentRetries(context: Context): String =
        if (!isFragmentRetriesEnabled(context)) "" else getFragmentRetries(context).toString()

    fun getSocketTimeoutSeconds(context: Context): Int =
        prefs(context).getInt(GalleryDlPreferences.KEY_SOCKET_TIMEOUT_SECONDS, 20).coerceIn(1, 300)

    fun setSocketTimeoutSeconds(context: Context, seconds: Int) {
        prefs(context).edit().putInt(GalleryDlPreferences.KEY_SOCKET_TIMEOUT_SECONDS, seconds.coerceIn(1, 300)).apply()
    }

    fun isSocketTimeoutEnabled(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_SOCKET_TIMEOUT_ENABLED, false)

    fun setSocketTimeoutEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_SOCKET_TIMEOUT_ENABLED, enabled).apply()
    }

    fun getEffectiveSocketTimeoutSeconds(context: Context): String =
        if (!isSocketTimeoutEnabled(context)) "" else getSocketTimeoutSeconds(context).toString()

    fun getBufferSizeKb(context: Context): Int =
        prefs(context).getInt(GalleryDlPreferences.KEY_BUFFER_SIZE_KB, 1024).coerceIn(1, 65536)

    fun setBufferSizeKb(context: Context, kb: Int) {
        prefs(context).edit().putInt(GalleryDlPreferences.KEY_BUFFER_SIZE_KB, kb.coerceIn(1, 65536)).apply()
    }

    fun isBufferSizeEnabled(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_BUFFER_SIZE_ENABLED, false)

    fun setBufferSizeEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_BUFFER_SIZE_ENABLED, enabled).apply()
    }

    fun getEffectiveBufferSizeKb(context: Context): String =
        if (!isBufferSizeEnabled(context)) "" else getBufferSizeKb(context).toString()

    fun isForceIpv4(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_FORCE_IPV4, false)

    fun setForceIpv4(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_FORCE_IPV4, enabled).apply()
    }

    fun getConcurrentFragments(context: Context): Int =
        prefs(context).getInt(GalleryDlPreferences.KEY_CONCURRENT_FRAGMENTS, GalleryDlPreferences.DEFAULT_CONCURRENT_FRAGMENTS)
            .coerceIn(1, GalleryDlPreferences.MAX_CONCURRENT_FRAGMENTS)

    fun setConcurrentFragments(context: Context, count: Int) {
        prefs(context).edit().putInt(GalleryDlPreferences.KEY_CONCURRENT_FRAGMENTS, count.coerceIn(1, GalleryDlPreferences.MAX_CONCURRENT_FRAGMENTS)).apply()
    }

    fun isConcurrentFragmentsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_CONCURRENT_FRAGMENTS_ENABLED, true)

    fun setConcurrentFragmentsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_CONCURRENT_FRAGMENTS_ENABLED, enabled).apply()
    }

    fun getEffectiveConcurrentFragments(context: Context): Int =
        if (!isConcurrentFragmentsEnabled(context)) 1 else getConcurrentFragments(context)

    fun isNoCheckCertificates(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_NO_CHECK_CERTIFICATES, false)

    fun setNoCheckCertificates(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_NO_CHECK_CERTIFICATES, enabled).apply()
    }

    fun getSleepIntervalSeconds(context: Context): Int =
        prefs(context).getInt(GalleryDlPreferences.KEY_SLEEP_INTERVAL_SECONDS, GalleryDlPreferences.MAX_SLEEP_INTERVAL_SECONDS / 2)
            .coerceIn(2, GalleryDlPreferences.MAX_SLEEP_INTERVAL_SECONDS)

    fun setSleepIntervalSeconds(context: Context, seconds: Int) {
        prefs(context).edit().putInt(GalleryDlPreferences.KEY_SLEEP_INTERVAL_SECONDS, seconds.coerceIn(2, GalleryDlPreferences.MAX_SLEEP_INTERVAL_SECONDS)).apply()
    }

    fun isSleepIntervalEnabled(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_SLEEP_INTERVAL_ENABLED, false)

    fun setSleepIntervalEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_SLEEP_INTERVAL_ENABLED, enabled).apply()
    }

    fun getEffectiveSleepIntervalSeconds(context: Context): Int =
        if (!isSleepIntervalEnabled(context)) 0 else getSleepIntervalSeconds(context)

    fun getCustomHeaders(context: Context): String =
        prefs(context).getString(GalleryDlPreferences.KEY_CUSTOM_HEADERS, "") ?: ""

    fun setCustomHeaders(context: Context, headers: String) {
        prefs(context).edit().putString(GalleryDlPreferences.KEY_CUSTOM_HEADERS, headers).apply()
    }

    fun isDownloadDelayEnabled(context: Context): Boolean =
        prefs(context).getBoolean(GalleryDlPreferences.KEY_DOWNLOAD_DELAY_ENABLED, false)

    fun setDownloadDelayEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(GalleryDlPreferences.KEY_DOWNLOAD_DELAY_ENABLED, enabled).apply()
    }

    fun getDownloadDelaySeconds(context: Context): Int =
        prefs(context).getInt(GalleryDlPreferences.KEY_DOWNLOAD_DELAY_SECONDS, 0).coerceIn(0, 3600)

    fun setDownloadDelaySeconds(context: Context, seconds: Int) {
        prefs(context).edit().putInt(GalleryDlPreferences.KEY_DOWNLOAD_DELAY_SECONDS, seconds.coerceIn(0, 3600)).apply()
    }

    fun getEffectiveDownloadDelaySeconds(context: Context): Int =
        if (!isDownloadDelayEnabled(context)) 0 else getDownloadDelaySeconds(context)
}
