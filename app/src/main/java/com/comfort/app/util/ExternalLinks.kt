package com.comfort.app.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build

/** Opens external web/app URLs in their installed native app (Twitter/X, Instagram, YouTube,
 * Pixiv, Spotify, ...) or the user's default browser — never routing back into Comfort's own
 * [com.comfort.app.ShareActivity], even when Comfort's debug and release builds are installed
 * side by side. */
object ExternalLinks {
    private val COMFORT_PACKAGES = setOf(
        "com.comfort.app",
        "com.comfort.app.release",
    )

    fun open(context: Context, url: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return
        open(context, Uri.parse(trimmed))
    }

    fun open(context: Context, uri: Uri) {
        val baseIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pm = context.packageManager
        val isOwnPackage: (String?) -> Boolean = { pkg ->
            pkg == null || pkg == context.packageName || pkg in COMFORT_PACKAGES
        }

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

            val nativeApps = candidates.filter { it.activityInfo.packageName !in browserPackages }
            if (nativeApps.isNotEmpty()) {
                val defaultPkg = resolveDefaultPackage(pm, baseIntent)
                val targetPkg = when {
                    nativeApps.size == 1 -> nativeApps.first().activityInfo.packageName
                    defaultPkg != null && nativeApps.any { it.activityInfo.packageName == defaultPkg } -> defaultPkg
                    else -> null
                }
                if (targetPkg != null) {
                    if (runCatching { context.startActivity(Intent(baseIntent).setPackage(targetPkg)) }.isSuccess) return
                }
                val targeted = nativeApps.map { Intent(baseIntent).setPackage(it.activityInfo.packageName) }
                val chooser = Intent.createChooser(targeted.first(), null).apply {
                    if (targeted.size > 1) {
                        putExtra(Intent.EXTRA_INITIAL_INTENTS, targeted.drop(1).toTypedArray())
                    }
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (runCatching { context.startActivity(chooser) }.isSuccess) return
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

            // Any remaining non-Comfort handler (e.g. custom scheme).
            val fallbackPkg = candidates.first().activityInfo.packageName
            if (runCatching { context.startActivity(Intent(baseIntent).setPackage(fallbackPkg)) }.isSuccess) return
        }

        // Ultimate fallback: chooser explicitly excluding Comfort's own ShareActivity.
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
