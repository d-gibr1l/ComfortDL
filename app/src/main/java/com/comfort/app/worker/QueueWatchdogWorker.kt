package com.comfort.app.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.comfort.app.data.AppDatabase
import com.comfort.app.data.DispatchTiming
import com.comfort.app.data.DownloadDispatcher

/** Lightweight periodic safety net that runs every 15 minutes ONLY while there are active
 * downloads (RUNNING, QUEUED, or SCHEDULED). If Android killed a waiting worker behind the
 * concurrency gate or missed a Doze wake alarm while the app was closed, this repairs any
 * dropped jobs, dispatches due scheduled items, and re-arms the next exact alarm. Cancels itself
 * immediately once the queue is empty so it uses zero battery while idle. */
class QueueWatchdogWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val dao = AppDatabase.getDatabase(applicationContext).downloadDao()
        val hasActive = dao.getRunningOnce().isNotEmpty() || dao.getQueuedOnce().isNotEmpty()
        if (!hasActive) {
            DownloadDispatcher.cancelQueueWatchdog(applicationContext)
            return Result.success()
        }
        runCatching { DownloadDispatcher.repairOrphanedRunning(applicationContext) }
        runCatching {
            DownloadDispatcher.rescheduleQueuedDownloads(
                applicationContext,
                keepRunningJobs = true,
                graceMillis = DispatchTiming.EARLY_WAKE_GRACE_MS,
            )
        }
        runCatching { DownloadDispatcher.repairOrphanedQueue(applicationContext) }
        DownloadDispatcher.scheduleWindowAlarm(applicationContext)
        runCatching { DownloadDispatcher.scheduleStartAtAlarm(applicationContext) }
        runCatching { DownloadDispatcher.syncQueueWatchdog(applicationContext) }
        return Result.success()
    }
}
