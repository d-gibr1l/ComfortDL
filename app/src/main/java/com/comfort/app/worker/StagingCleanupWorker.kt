package com.comfort.app.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.comfort.app.data.AppDatabase
import java.io.File

/** Periodic sweep, ported from YTDLnis's own "Clean-up leftover downloads (cancelled, errored)"
 * setting (Settings > Downloads). [isDeleteLeftoverOnFailure][com.comfort.app.data.GalleryDlPreferences.isDeleteLeftoverOnFailure]
 * only cleans a failed download's staging directory from inside DownloadWorker's own catch
 * block — it never runs at all if the process was killed outright (an OS out-of-memory kill,
 * force-stop, a crash) before that code got a chance to execute, or if the setting was off at
 * the time. This worker instead looks at what's actually left behind: every CANCELLED or
 * ERRORED download's staging directory, regardless of when or why the per-download cleanup
 * didn't happen, and removes it. Scheduled by
 * [DownloadDispatcher.rescheduleStagingCleanup][com.comfort.app.data.DownloadDispatcher.rescheduleStagingCleanup].
 */
class StagingCleanupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val dao = AppDatabase.getDatabase(applicationContext).downloadDao()
        val leftoverIds = dao.getCancelledOrErroredIdsOnce().toSet()
        val activeStatuses = setOf(
            com.comfort.app.data.DownloadStatus.RUNNING,
            com.comfort.app.data.DownloadStatus.QUEUED,
            com.comfort.app.data.DownloadStatus.SCHEDULED,
            com.comfort.app.data.DownloadStatus.PAUSED,
        )
        val stagingRoot = File(applicationContext.cacheDir, "gallery-dl-staging")
        val dirs = stagingRoot.listFiles().orEmpty()
        val canonicalStagingRoot = stagingRoot.canonicalFile
        for (dir in dirs) {
            // Re-verify row status right before deleting so a download retried after the
            // initial snapshot is never wiped mid-run.
            if (dir.isDirectory && dir.name in leftoverIds && dir.canonicalFile.parentFile == canonicalStagingRoot) {
                val liveStatus = dao.getById(dir.name)?.status
                if (liveStatus == null || liveStatus !in activeStatuses) {
                    dir.deleteRecursively()
                }
            }
        }
        val cacheFiles = applicationContext.cacheDir.listFiles().orEmpty()
        val canonicalCacheDir = applicationContext.cacheDir.canonicalFile
        for (file in cacheFiles) {
            if (file.isFile && file.canonicalFile.parentFile == canonicalCacheDir && file.name.startsWith("cookies-normalized-") && file.name.endsWith(".txt")) {
                val fileDownloadId = file.name.removePrefix("cookies-normalized-").removeSuffix(".txt")
                if (fileDownloadId in leftoverIds || System.currentTimeMillis() - file.lastModified() > 86_400_000L) {
                    val liveStatus = dao.getById(fileDownloadId)?.status
                    if (liveStatus == null || liveStatus !in activeStatuses) {
                        file.delete()
                    }
                }
            }
        }
        return Result.success()
    }
}
