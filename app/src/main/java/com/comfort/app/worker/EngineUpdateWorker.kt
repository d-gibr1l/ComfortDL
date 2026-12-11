package com.comfort.app.worker

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.BackoffPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.workDataOf
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.util.EngineUpdater
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

/** Periodically checks and updates the Python engines (yt-dlp, gallery-dl, Instaloader) in the
 * background when auto-update is enabled. Ensures extractors stay fresh even if the user hasn't
 * opened the main app screen in days. Runs when connected to a network and battery is not low. */
class EngineUpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val putOff = GalleryDlPreferences.getEngineUpdatesPutOff(applicationContext)
        if (inputData.getBoolean(KEY_PUT_OFF_RUN, false)) {
            // The run that installs updates put off for a download (installWhenIdle).
            if (putOff.isEmpty()) return Result.success()
            val running = com.comfort.app.data.AppDatabase.getDatabase(applicationContext).downloadDao().getRunningOnce()
            // Still downloading: asked again a minute later, and sooner once one ends (afterDownload).
            if (running.isNotEmpty()) return Result.retry()
            android.util.Log.i("EngineUpdateWorker", "downloads done: installing put-off updates ${putOff.sorted()}")
        } else if (!GalleryDlPreferences.isAutoUpdateEnginesEnabled(applicationContext) && putOff.isEmpty()) {
            return Result.success()
        }
        return try {
            EngineUpdater.checkAndAutoUpdate(applicationContext)
            Result.success()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            android.util.Log.e("EngineUpdateWorker", "Background engine update check failed", e)
            Result.retry()
        }
    }

    companion object {
        const val PERIODIC_WORK_NAME = "comfort_engine_update_periodic"

        /** Schedules or cancels the periodic background engine update worker based on whether
         * [GalleryDlPreferences.isAutoUpdateEnginesEnabled] is true. */
        fun schedule(context: Context) {
            val workManager = WorkManager.getInstance(context)
            if (!GalleryDlPreferences.isAutoUpdateEnginesEnabled(context)) {
                workManager.cancelUniqueWork(PERIODIC_WORK_NAME)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<EngineUpdateWorker>(12, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            workManager.enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK_NAME)
        }

        private const val PUT_OFF_WORK_NAME = "comfort_engine_update_put_off"
        private const val KEY_PUT_OFF_RUN = "put_off_run"

        /** Installs the updates put off for a running download
         * (GalleryDlPreferences.getEngineUpdatesPutOff) once no download runs, with the app open
         * or not: before, only the app's own screen retried, so a put-off update closed with the
         * app waited for the next launch or the 12-hour check. [replace] starts the wait again
         * (a download just ended); otherwise one already waiting is kept. */
        fun installWhenIdle(context: Context, replace: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<EngineUpdateWorker>()
                .setInputData(workDataOf(KEY_PUT_OFF_RUN to true))
                .setInitialDelay(if (replace) 10L else 30L, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 60L, TimeUnit.SECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                PUT_OFF_WORK_NAME, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request,
            )
        }

        /** A download's run ended (DownloadWorker): a put-off update is tried 10 s later instead
         * of at its next minute. Never replaces one that's installing right now. */
        fun afterDownload(context: Context) {
            if (GalleryDlPreferences.getEngineUpdatesPutOff(context).isEmpty()) return
            val installing = runCatching {
                WorkManager.getInstance(context).getWorkInfosForUniqueWork(PUT_OFF_WORK_NAME).get()
                    .any { it.state == WorkInfo.State.RUNNING }
            }.getOrDefault(false)
            if (!installing) installWhenIdle(context, replace = true)
        }
    }
}
