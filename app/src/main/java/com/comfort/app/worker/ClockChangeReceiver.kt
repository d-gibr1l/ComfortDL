package com.comfort.app.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.comfort.app.data.DownloadDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The Schedule window's delay is computed once, as a relative `setInitialDelay` millisecond
 * offset from "now" (see DownloadDispatcher.scheduleDelayMillis/enqueueWork) — WorkManager has no
 * concept of an absolute wall-clock target, it just counts down that duration. If the user
 * manually sets the clock forward/back, or crosses a timezone (or DST flips) while a job is
 * sitting on that delay, the countdown keeps ticking against the *old* notion of "now", so the job
 * fires at the wrong real-world local time relative to the configured window.
 *
 * Manifest-registered for ACTION_TIME_CHANGED/ACTION_TIMEZONE_CHANGED specifically because those
 * two remain exempt from Android 8's implicit-broadcast restrictions (unlike most other system
 * broadcasts, which require a runtime-registered receiver to still be delivered here). */
class ClockChangeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_TIME_CHANGED && action != Intent.ACTION_TIMEZONE_CHANGED) return
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val wakeLock = runCatching {
            powerManager?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "comfort:clock_change")?.apply {
                setReferenceCounted(false)
                acquire(20_000L)
            }
        }.getOrNull()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(8_500L) {
                    // On timezone changes, existing random start times can fall outside the new local
                    // schedule window — clear them so rescheduleQueuedDownloads picks fresh ones.
                    if (action == Intent.ACTION_TIMEZONE_CHANGED) {
                        runCatching { DownloadDispatcher.clearRandomStarts(appContext) }
                    }
                    // keepRunningJobs = true: routine automatic NTP/NITZ time syncs must not kill
                    // workers already waiting at PacingGate, DownloadConcurrencyGate, or the Wi-Fi loop.
                    runCatching {
                        DownloadDispatcher.rescheduleQueuedDownloads(appContext, keepRunningJobs = true)
                    }
                    // Re-arm both wake alarms (window + per-download Start at…) and sync the watchdog.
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
