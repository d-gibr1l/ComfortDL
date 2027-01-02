package com.comfort.app.worker

import android.app.ActivityManager
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.util.AppUpdater
import com.comfort.app.viewmodel.nextAppUpdateReminderCount
import com.comfort.app.viewmodel.shouldRemindAppUpdate
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

/** Periodically checks GitHub Releases for a newer Comfort app build and posts a notification
 * when one is available (immediately for a new version, then at most once a week while not yet
 * updated). Skips notifying while Comfort is open in the foreground, where the in-app update
 * prompt handles it directly. */
class AppUpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            val status = AppUpdater.check(applicationContext)
            val version = status.latestVersion
            // Network/API failure returns latestVersion == null: keep existing badge/notification
            // intact and let WorkManager retry rather than wiping update state for 24 hours.
            if (version == null) {
                return Result.retry()
            }
            val now = System.currentTimeMillis()
            GalleryDlPreferences.setAppUpdateLastCheckMs(applicationContext, now)
            GalleryDlPreferences.setAppUpdateAvailable(applicationContext, status.updateAvailable)
            if (!status.updateAvailable || status.downloadUrl == null) {
                DownloadNotifications.cancelAppUpdate(applicationContext)
                return Result.success()
            }
            if (isAppInForeground()) return Result.success()
            val lastVersion = GalleryDlPreferences.getNotifiedAppVersion(applicationContext)
            val lastCount = GalleryDlPreferences.getNotifiedAppCount(applicationContext)
            if (shouldRemindAppUpdate(
                    version = version,
                    lastVersion = lastVersion,
                    lastAtMs = GalleryDlPreferences.getNotifiedAppAtMs(applicationContext),
                    count = lastCount,
                    nowMs = now,
                )
            ) {
                GalleryDlPreferences.setNotifiedAppVersion(applicationContext, version)
                GalleryDlPreferences.setNotifiedAppAtMs(applicationContext, now)
                GalleryDlPreferences.setNotifiedAppCount(applicationContext, nextAppUpdateReminderCount(version, lastVersion, lastCount))
                DownloadNotifications.notifyAppUpdate(applicationContext, version)
            }
            Result.success()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            android.util.Log.e("AppUpdateWorker", "Background app update check failed", e)
            Result.retry()
        }
    }

    private fun isAppInForeground(): Boolean {
        val state = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(state)
        return state.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    companion object {
        const val PERIODIC_WORK_NAME = "comfort_app_update_periodic"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<AppUpdateWorker>(24, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}
