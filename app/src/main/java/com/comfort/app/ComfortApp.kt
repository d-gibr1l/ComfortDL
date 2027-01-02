package com.comfort.app

import android.app.Application
import com.comfort.app.data.AppDatabase
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.data.VideoSiteRouter
import com.comfort.app.util.MediaStoreHelper
import com.comfort.app.util.OldNames
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Process start-up: loads the user's Sites lists into VideoSiteRouter before anything routes a
 * link — the worker can start the process on its own, without any screen — and, once, sorts
 * downloads saved under the old folders into Download/Comfort's and renames old-style names. */
class ComfortApp : Application(), androidx.work.Configuration.Provider {
    override val workManagerConfiguration: androidx.work.Configuration
        get() = androidx.work.Configuration.Builder().build()

    // The app's own language before Android 13 (see AppLanguage), for text built from the
    // application context: notifications, workers.
    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(com.comfort.app.util.AppLanguage.wrap(base))
    }

    /** The launcher shortcuts are all in res/xml/shortcuts.xml. An older build registered a
     * long-lived "Quick download" one at run time, which Android kept across updates — blank icon,
     * and it pushed one of the real four out of the launcher's four slots. Clears any such leftover. */
    private fun removeStaleShortcuts() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.N_MR1) return
        runCatching {
            val manager = getSystemService(android.content.pm.ShortcutManager::class.java) ?: return
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                val ids = manager.getShortcuts(android.content.pm.ShortcutManager.FLAG_MATCH_DYNAMIC).map { it.id }
                if (ids.isNotEmpty()) manager.removeLongLivedShortcuts(ids)
            }
            manager.removeAllDynamicShortcuts()
        }
    }

    override fun onCreate() {
        super.onCreate()
        if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            android.os.StrictMode.setThreadPolicy(
                android.os.StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .penaltyLog()
                    .build()
            )
        }
        // First: a crash anywhere after this is kept for the next launch (CrashReportDialog).
        com.comfort.app.util.CrashReport.install(this)
        // Pre-warm SharedPreferences & caches read on Frame 1 off the main thread in parallel
        // so they are already parsed in memory by the time MainActivity.setContent runs.
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        appScope.launch {
            getSharedPreferences("welcome", MODE_PRIVATE)
            getSharedPreferences(GalleryDlPreferences.PREFS_NAME, MODE_PRIVATE)
            com.comfort.app.data.RecentDownloadsCache.get(this@ComfortApp)
            com.comfort.app.music.MusicSettings.init(this@ComfortApp)
            com.comfort.app.data.PlayerChoice.init(this@ComfortApp)
            com.comfort.app.ui.viewer.VideoSettings.init(this@ComfortApp)
            VideoSiteRouter.loadSiteRules(this@ComfortApp)
            com.comfort.app.theme.ThemePreferences.applyNightMode(this@ComfortApp)
        }
        // Only settings read on Frame 1 stay synchronous; everything else loads off the main thread.
        com.comfort.app.data.GestureSettings.init(this)
        com.comfort.app.theme.AppSize.init(this)
        com.comfort.app.data.LibrarySettings.init(this)
        com.comfort.app.data.PrivateVault.init(this)
        appScope.launch {
            // Copies a move to or from private left behind when it was cut off (the app ended).
            runCatching { com.comfort.app.data.PrivateMoves.removeLeftovers(this@ComfortApp) }
            // Once: cards that showed a later file than their first (see pointThumbnailsAtFirstItem).
            val prefs = getSharedPreferences("app_repairs", MODE_PRIVATE)
            if (!prefs.getBoolean("thumbnails_first_item", false)) {
                runCatching { com.comfort.app.data.AppDatabase.getDatabase(this@ComfortApp).downloadDao().pointThumbnailsAtFirstItem() }
                    .onSuccess { prefs.edit().putBoolean("thumbnails_first_item", true).apply() }
            }
            if (!GalleryDlPreferences.isSavedFilesUnhidden(this@ComfortApp)) {
                runCatching { MediaStoreHelper.unhideSavedFiles(this@ComfortApp) }
                GalleryDlPreferences.setSavedFilesUnhidden(this@ComfortApp)
            }
            val organize = !GalleryDlPreferences.isSavedFilesOrganized(this@ComfortApp)
            val rename = !GalleryDlPreferences.isOldNamesTidied(this@ComfortApp)
            if (organize || rename) {
                if (organize) {
                    MediaStoreHelper.organizeSavedFiles(this@ComfortApp)
                    GalleryDlPreferences.setSavedFilesOrganized(this@ComfortApp)
                }
                if (rename) {
                    val dao = AppDatabase.getDatabase(this@ComfortApp).downloadDao()
                    MediaStoreHelper.tidyOldNames(this@ComfortApp) { dao.urlForSavedFile(it) }
                    // The Library's titles came from the same old naming.
                    runCatching {
                        for (download in dao.getAllOnce()) {
                            OldNames.tidyTitle(download.title, OldNames.xPoster(download.url))
                                ?.let { dao.updateTitle(download.id, it) }
                        }
                    }
                    GalleryDlPreferences.setOldNamesTidied(this@ComfortApp)
                }
            }
            // Every process start, not just the main screen's: the app can run for days on
            // downloads and shares alone. The shortcut clean-up too, but off the main thread: it's
            // binder calls to the system's ShortcutManager, before the first frame on a cold start.
            kotlinx.coroutines.delay(3_000)
            removeStaleShortcuts()
            runCatching { com.comfort.app.util.GalleryDlListing.sweepStaleCache(this@ComfortApp) }
            runCatching { com.comfort.app.util.MseRecorder.sweepStaleDirs(this@ComfortApp) }
            runCatching { com.comfort.app.worker.EngineUpdateWorker.schedule(this@ComfortApp) }
            runCatching { com.comfort.app.worker.AppUpdateWorker.schedule(this@ComfortApp) }
            runCatching { com.comfort.app.worker.AutoBackupWorker.syncSchedule(this@ComfortApp) }
            // Once, Android 7-9: songs and files saved before the scanner indexed them (see
            // MediaStoreHelper.rescanLegacySavedFiles). Later, so it doesn't slow the first screens.
            if (!prefs.getBoolean("legacy_media_rescanned", false)) {
                kotlinx.coroutines.delay(2_000)
                runCatching { MediaStoreHelper.rescanLegacySavedFiles(this@ComfortApp) }
                    .onSuccess { prefs.edit().putBoolean("legacy_media_rescanned", true).apply() }
            }
        }
    }
}
