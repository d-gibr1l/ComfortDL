package com.comfort.app.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import com.comfort.app.data.DispatchTiming
import com.comfort.app.data.DownloadDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Fires when the Schedule window's or a per-download "Start at…" alarm wakes the device, or
 * when the user grants the Alarms & reminders permission in system settings. Holds a short
 * partial WakeLock so the CPU stays awake long enough to repair any dropped jobs, dispatch
 * everything due (with [DispatchTiming.EARLY_WAKE_GRACE_MS] so an alarm firing a few seconds
 * early never re-delays into Android's Doze throttle), and re-arm the next wake alarm. */
class ScheduleAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        // Permission-state broadcast: only re-arm existing alarms with exact-alarm privilege
        // instead of acquiring a wake lock and rescheduling the queue.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
            intent.action == android.app.AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        ) {
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    withTimeoutOrNull(8_500L) {
                        runCatching { DownloadDispatcher.syncScheduleAlarmsAndWatchdog(appContext) }
                    }
                } finally {
                    pendingResult.finish()
                }
            }
            return
        }
        val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = runCatching {
            powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "comfort:schedule_alarm")?.apply {
                setReferenceCounted(false)
                acquire(30_000L)
            }
        }.getOrNull()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(8_500L) {
                    runCatching { DownloadDispatcher.repairOrphanedRunning(appContext) }
                    // Dispatch only SCHEDULED rows that are actually due now (avoiding churning future
                    // scheduled items or resetting Download Delay timers on QUEUED items).
                    runCatching {
                        DownloadDispatcher.dispatchDueScheduledDownloads(
                            appContext,
                            graceMillis = DispatchTiming.EARLY_WAKE_GRACE_MS,
                        )
                    }
                    runCatching { DownloadDispatcher.repairOrphanedQueue(appContext) }
                    runCatching { DownloadDispatcher.syncScheduleAlarmsAndWatchdog(appContext) }
                }
            } finally {
                runCatching {
                    if (wakeLock?.isHeld == true) wakeLock.release()
                }
                pendingResult.finish()
            }
        }
    }
}
