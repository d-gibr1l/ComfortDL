package com.comfort.app.worker

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.comfort.app.R
import com.comfort.app.data.AutoBackupSettings
import com.comfort.app.data.BackupRestore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Periodically exports a Comfort backup JSON into the user's chosen SAF folder
 * (Settings › Backup & restore › Automatic backups) and prunes older auto-backups past the
 * configured retention cap.
 */
class AutoBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val config = AutoBackupSettings.load(applicationContext)
        if (!config.enabled || config.folderUri.isNullOrBlank() || !config.hasAnyPart) {
            return Result.success()
        }
        val outcome = runBackup(applicationContext, config)
        return if (outcome.ok) Result.success() else Result.failure()
    }

    data class RunOutcome(val ok: Boolean, val message: String)

    companion object {
        private const val WORK_NAME = "comfort_auto_backup"

        /** Schedules or cancels the periodic WorkManager job to match [AutoBackupSettings]. */
        fun syncSchedule(context: Context, replace: Boolean = false) {
            val wm = WorkManager.getInstance(context.applicationContext)
            val config = AutoBackupSettings.load(context)
            if (!config.enabled || config.folderUri.isNullOrBlank() || !config.hasAnyPart) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(
                config.intervalDays.toLong(),
                TimeUnit.DAYS,
            )
                .setConstraints(constraints)
                .build()
            wm.enqueueUniquePeriodicWork(
                WORK_NAME,
                if (replace) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        /** Runs an automatic backup immediately into the configured SAF folder (used by both
         * [doWork] and the "Back up now" button in Settings). */
        suspend fun runBackup(
            context: Context,
            config: AutoBackupSettings.Config = AutoBackupSettings.load(context),
        ): RunOutcome = withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val now = System.currentTimeMillis()
            val folderUriStr = config.folderUri
            if (folderUriStr.isNullOrBlank()) {
                val msg = app.getString(R.string.auto_backup_no_folder)
                AutoBackupSettings.recordRun(app, now, ok = false, status = msg)
                return@withContext RunOutcome(false, msg)
            }
            if (!config.hasAnyPart) {
                val msg = app.getString(R.string.backup_nothing)
                AutoBackupSettings.recordRun(app, now, ok = false, status = msg)
                return@withContext RunOutcome(false, msg)
            }

            var createdDoc: DocumentFile? = null
            try {
                val treeUri = Uri.parse(folderUriStr)
                val dir = DocumentFile.fromTreeUri(app, treeUri)
                    ?: error(app.getString(R.string.auto_backup_folder_unavailable))
                if (!dir.exists() || !dir.canWrite()) {
                    error(app.getString(R.string.auto_backup_folder_unavailable))
                }

                val filename = AutoBackupSettings.autoBackupFilename(now)
                // If an earlier run happened in the exact same minute, overwrite cleanly.
                dir.findFile(filename)?.delete()
                val doc = dir.createFile("application/json", filename)
                    ?: error(app.getString(R.string.backup_couldnt_open_file))
                createdDoc = doc

                val saved = BackupRestore.export(app, doc.uri, config.parts)
                createdDoc = null

                // Prune oldest automatic backups beyond the retention limit.
                if (config.keepCount > 0) {
                    val children = dir.listFiles()
                    val pairs = children.mapNotNull { file ->
                        val name = file.name ?: return@mapNotNull null
                        name to file.lastModified()
                    }
                    val toDelete = AutoBackupSettings.selectFilesToPrune(pairs, config.keepCount).toSet()
                    if (toDelete.isNotEmpty()) {
                        for (child in children) {
                            if (child.name in toDelete) child.delete()
                        }
                    }
                }

                val summary = describeContents(app, saved)
                AutoBackupSettings.recordRun(app, now, ok = true, status = summary)
                RunOutcome(true, app.getString(R.string.backup_saved, summary))
            } catch (e: kotlinx.coroutines.CancellationException) {
                runCatching { createdDoc?.delete() }
                throw e
            } catch (err: Exception) {
                runCatching { createdDoc?.delete() }
                val msg = app.getString(R.string.backup_failed, err.message ?: err.javaClass.simpleName)
                AutoBackupSettings.recordRun(app, now, ok = false, status = msg)
                RunOutcome(false, msg)
            }
        }

        private fun describeContents(context: Context, c: BackupRestore.Contents): String {
            val res = context.resources
            return listOfNotNull(
                res.getQuantityString(R.plurals.backup_settings_count, c.settings, c.settings).takeIf { c.settings > 0 },
                res.getString(R.string.backup_cookies_included).takeIf { c.hasCookies },
                res.getQuantityString(R.plurals.backup_history_count, c.history, c.history).takeIf { c.history > 0 },
                res.getQuantityString(R.plurals.backup_subscriptions_count, c.subscriptions, c.subscriptions).takeIf { c.subscriptions > 0 },
            ).joinToString(", ").ifEmpty { res.getString(R.string.backup_nothing) }
        }
    }
}
