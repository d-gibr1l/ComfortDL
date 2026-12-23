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
        // Only re-dispatch SCHEDULED rows when at least one is actually due now (within the
        // early-wake grace window), so healthy queued/scheduled jobs aren't churned every 15 min.
        val now = System.currentTimeMillis()
        val windowOpenNow = DownloadDispatcher.scheduleDelayMillis(applicationContext) <= DispatchTiming.EARLY_WAKE_GRACE_MS
        val anyScheduledDue = queued.any { row ->
            row.status == com.comfort.app.data.DownloadStatus.SCHEDULED && (
                (row.scheduledAt != null && row.scheduledAt <= now + DispatchTiming.EARLY_WAKE_GRACE_MS) ||
                    (row.scheduledAt == null && windowOpenNow)
                )
        }
        if (anyScheduledDue) {
            runCatching {
                DownloadDispatcher.rescheduleQueuedDownloads(
                    applicationContext,
                    keepRunningJobs = true,
                    graceMillis = DispatchTiming.EARLY_WAKE_GRACE_MS,
                )
            }
        }
        DownloadDispatcher.scheduleWindowAlarm(applicationContext)
        runCatching { DownloadDispatcher.scheduleStartAtAlarm(applicationContext) }
        runCatching { DownloadDispatcher.syncQueueWatchdog(applicationContext) }
        return Result.success()
    }
}
