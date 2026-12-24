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
        val running = dao.getRunningOnce()
        val queued = dao.getQueuedOnce()
        if (running.isEmpty() && queued.isEmpty()) {
            DownloadDispatcher.cancelQueueWatchdog(applicationContext)
            return Result.success()
        }
        runCatching { DownloadDispatcher.repairOrphanedRunning(applicationContext) }
        runCatching { DownloadDispatcher.repairOrphanedQueue(applicationContext) }
        // Only dispatch SCHEDULED rows that are actually due now (or expired random-start rows
        // needing re-roll into the next window), leaving future scheduled and healthy queued rows alone.
        runCatching {
            DownloadDispatcher.dispatchDueScheduledDownloads(
                applicationContext,
                graceMillis = DispatchTiming.EARLY_WAKE_GRACE_MS,
            )
        }
        DownloadDispatcher.syncScheduleAlarmsAndWatchdog(applicationContext)
        return Result.success()
    }
}
