package com.comfort.app.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build

/** Opens external web/app URLs directly in their installed native app (Twitter/X, Instagram,
 * YouTube, Pixiv, Spotify, ...) or the user's default browser — without popping up a chooser
 * dialog and without ever routing back into Comfort's own [com.comfort.app.ShareActivity], even
 * when Comfort's debug and release builds are installed side by side. */
object ExternalLinks {
    private val COMFORT_PACKAGES = setOf(
        "com.comfort.app",
        "com.comfort.app.release",
        "com.comfort.app.perf",
        "com.comfort.app.sxs",
    )

    internal val ALLOWED_SCHEMES = setOf(
        "http",
        "https",
        "mailto",
        "tel",
        "sms",
        "geo",
        "market",
    )

    internal fun isAllowedScheme(scheme: String?): Boolean =
        scheme?.lowercase() in ALLOWED_SCHEMES

    fun open(context: Context, url: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return
        open(context, Uri.parse(trimmed))
    }

    fun open(context: Context, uri: Uri) {
        if (!isAllowedScheme(uri.scheme)) return
        val baseIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pm = context.packageManager
        val isOwnPackage: (String?) -> Boolean = { pkg ->
            pkg == null || pkg == context.packageName || pkg in COMFORT_PACKAGES
        }

        // 1. If Android already has a single default non-Comfort handler for this URL (e.g. a
        // verified App Link like Instagram, X, YouTube, Spotify, or the user's default browser),
        // launch it directly with no chooser popup.
        val directDefault = resolveDefaultPackage(pm, baseIntent)
        if (!isOwnPackage(directDefault)) {
            if (runCatching { context.startActivity(Intent(baseIntent).setPackage(directDefault)) }.isSuccess) return
        }

        // 2. Otherwise inspect available non-Comfort handlers and prefer an installed native app
        // over generic browsers, launching directly without forcing a chooser dialog.
        val candidates = queryActivities(pm, baseIntent)
            .filterNot { isOwnPackage(it.activityInfo?.packageName) }
            .distinctBy { it.activityInfo.packageName }

        if (candidates.isNotEmpty()) {
            val browserProbe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
                .addCategory(Intent.CATEGORY_BROWSABLE)
            val browserPackages = queryActivities(pm, browserProbe)
                .mapNotNull { it.activityInfo?.packageName }
                .filterNot(isOwnPackage)
                .toSet()

            val nativeApps = candidates
                .filter { it.activityInfo.packageName !in browserPackages }
                .sortedByDescending { it.priority }
            if (nativeApps.isNotEmpty()) {
                val targetPkg = nativeApps.first().activityInfo.packageName
                if (runCatching { context.startActivity(Intent(baseIntent).setPackage(targetPkg)) }.isSuccess) return
            }

            val browsers = candidates.filter { it.activityInfo.packageName in browserPackages }
            if (browsers.isNotEmpty()) {
                val defaultBrowser = resolveDefaultPackage(pm, browserProbe)
                val targetBrowser = if (defaultBrowser != null && browsers.any { it.activityInfo.packageName == defaultBrowser }) {
                    defaultBrowser
                } else {
                    browsers.first().activityInfo.packageName
                }
                if (runCatching { context.startActivity(Intent(baseIntent).setPackage(targetBrowser)) }.isSuccess) return
            }

            val fallbackPkg = candidates.first().activityInfo.packageName
            if (runCatching { context.startActivity(Intent(baseIntent).setPackage(fallbackPkg)) }.isSuccess) return
        }

        // 3. On Android 11+, let the OS launch a matching non-browser app directly without needing
        // package visibility, then fall back to a plain ACTION_VIEW (opens the default browser).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val nonBrowser = Intent(baseIntent).addFlags(Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER)
            if (runCatching { context.startActivity(nonBrowser) }.isSuccess) return
        }
        if (runCatching { context.startActivity(baseIntent) }.isSuccess) return

        // 4. Last-resort chooser explicitly excluding Comfort's own ShareActivity.
        val excluded = (COMFORT_PACKAGES + context.packageName)
            .map { ComponentName(it, "com.comfort.app.ShareActivity") }
            .toTypedArray()
        val chooser = Intent.createChooser(baseIntent, null).apply {
            putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, excluded)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(chooser) }
    }

    private fun queryActivities(pm: PackageManager, intent: Intent): List<ResolveInfo> = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        }
    }.getOrDefault(emptyList())

    private fun resolveDefaultPackage(pm: PackageManager, intent: Intent): String? = runCatching {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        info?.activityInfo?.packageName?.takeIf { it != "android" }
    }.getOrNull()
}
