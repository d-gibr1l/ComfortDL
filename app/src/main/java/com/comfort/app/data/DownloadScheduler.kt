package com.comfort.app.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.comfort.app.worker.QueueWatchdogWorker
import com.comfort.app.worker.ScheduleAlarmReceiver
import com.comfort.app.worker.StagingCleanupWorker
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * Schedule-window math, Doze-exempt wake alarms ([ScheduleAlarmReceiver]), periodic queue
 * watchdog ([QueueWatchdogWorker]), and periodic staging cleanup ([StagingCleanupWorker])
 * delegated from [DownloadDispatcher].
 */
internal object DownloadScheduler {

    private const val STAGING_CLEANUP_WORK_NAME = "staging-cleanup-sweep"
    private const val QUEUE_WATCHDOG_WORK_NAME = "queue-schedule-watchdog"
    private const val SCHEDULE_ALARM_REQUEST_CODE = 1001
    private const val START_AT_ALARM_REQUEST_CODE = 1002

    fun cancelQueueWatchdog(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(QUEUE_WATCHDOG_WORK_NAME)
    }

    suspend fun syncQueueWatchdog(context: Context) {
        val dao = AppDatabase.getDatabase(context).downloadDao()
        val hasActive = dao.getRunningOnce().isNotEmpty() || dao.getQueuedOnce().isNotEmpty()
        if (!hasActive) {
            cancelQueueWatchdog(context)
            return
        }
        val request = PeriodicWorkRequestBuilder<QueueWatchdogWorker>(15, TimeUnit.MINUTES)
            .setInitialDelay(15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            QUEUE_WATCHDOG_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    fun rescheduleStagingCleanup(context: Context) {
        val workManager = WorkManager.getInstance(context)
        val intervalDays = if (!GalleryDlPreferences.isDeleteLeftoverOnFailure(context)) null else when (
            GalleryDlPreferences.getCleanupLeftoverInterval(context)
        ) {
            "daily" -> 1L
            "weekly" -> 7L
            "monthly" -> 30L
            else -> null
        }
        if (intervalDays == null) {
            workManager.cancelUniqueWork(STAGING_CLEANUP_WORK_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<StagingCleanupWorker>(intervalDays, TimeUnit.DAYS).build()
        workManager.enqueueUniquePeriodicWork(
            STAGING_CLEANUP_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    fun isWithinScheduleWindow(context: Context): Boolean = scheduleDelayMillis(context) == 0L

    fun nextWindowOpenMillis(context: Context, nowMs: Long = System.currentTimeMillis()): Long? {
        if (!GalleryDlPreferences.isScheduleEnabled(context)) return null
        val startMin = GalleryDlPreferences.getScheduleStartMinutes(context).coerceIn(0, 1439)
        val endMin = GalleryDlPreferences.getScheduleEndMinutes(context).coerceIn(0, 1439)
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        return DispatchTiming.nextWindowOpenMillis(startMin, endMin, cal)
    }

    fun scheduleDelayMillis(context: Context, nowMs: Long = System.currentTimeMillis()): Long {
        val openAt = nextWindowOpenMillis(context, nowMs) ?: return 0L
        return (openAt - nowMs).coerceAtLeast(1L)
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return alarmManager.canScheduleExactAlarms()
    }

    private fun scheduleWakeAlarm(
        context: Context,
        alarmManager: AlarmManager,
        triggerAtMillis: Long,
        pendingIntent: PendingIntent,
    ) {
        if (canScheduleExactAlarms(context)) {
            try {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                return
            } catch (_: SecurityException) {
                // Permission was revoked right before scheduling — fall back to inexact alarm.
            }
        }
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
    }

    suspend fun scheduleStartAtAlarm(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pendingIntent = PendingIntent.getBroadcast(
            context, START_AT_ALARM_REQUEST_CODE,
            Intent(context, ScheduleAlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val at = if (GalleryDlPreferences.isAlarmSchedulingEnabled(context)) {
            AppDatabase.getDatabase(context).downloadDao().earliestScheduledAt(System.currentTimeMillis())
        } else null
        if (at == null) {
            runCatching { alarmManager.cancel(pendingIntent) }
            return
        }
        runCatching {
            scheduleWakeAlarm(context, alarmManager, at, pendingIntent)
        }.onFailure { e ->
            Log.w("DownloadDispatcher", "Failed to schedule start-time alarm", e)
        }
    }

    suspend fun syncScheduleAlarmsAndWatchdog(context: Context) {
        runCatching { scheduleWindowAlarm(context) }
        runCatching { scheduleStartAtAlarm(context) }
        runCatching { syncQueueWatchdog(context) }
    }

    suspend fun scheduleWindowAlarm(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pendingIntent = PendingIntent.getBroadcast(
            context, SCHEDULE_ALARM_REQUEST_CODE,
            Intent(context, ScheduleAlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (!GalleryDlPreferences.isScheduleEnabled(context) || !GalleryDlPreferences.isAlarmSchedulingEnabled(context)) {
            runCatching { alarmManager.cancel(pendingIntent) }
            return
        }
        val hasWaiting = runCatching { AppDatabase.getDatabase(context).downloadDao().hasWindowScheduled() }.getOrDefault(false)
        if (!hasWaiting) {
            runCatching { alarmManager.cancel(pendingIntent) }
            return
        }
        val now = System.currentTimeMillis()
        val openAt = nextWindowOpenMillis(context, now)
        if (openAt == null || openAt - now <= DispatchTiming.EARLY_WAKE_GRACE_MS) {
            // Already inside the window (or within the early-wake grace window where due items
            // were already dispatched) — don't arm a duplicate alarm seconds from now.
            runCatching { alarmManager.cancel(pendingIntent) }
            return
        }
        runCatching {
            scheduleWakeAlarm(context, alarmManager, openAt, pendingIntent)
        }.onFailure { e ->
            Log.w("DownloadDispatcher", "Failed to schedule window alarm", e)
        }
    }
}
