package com.comfort.app.viewmodel

import com.comfort.app.data.GalleryDlPreferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateReminderTest {

    @Test
    fun shouldRemindAppUpdate_offersNewVersionImmediatelyAndRepeatsWeekly() {
        val week = GalleryDlPreferences.APP_UPDATE_REMINDER_INTERVAL_MS
        val t0 = 1_700_000_000_000L

        // Never prompted before -> offer immediately
        assertTrue(shouldRemindAppUpdate("1.7.0", lastVersion = null, lastAtMs = 0L, nowMs = t0))
        // Different/newer version -> offer immediately even if prompted recently
        assertTrue(shouldRemindAppUpdate("1.7.1", lastVersion = "1.7.0", lastAtMs = t0 - 1_000L, nowMs = t0))
        // Same version within 7 days -> do not nag
        assertFalse(shouldRemindAppUpdate("1.7.0", lastVersion = "1.7.0", lastAtMs = t0, nowMs = t0 + week - 1L))
        // Same version after 7 days -> remind again
        assertTrue(shouldRemindAppUpdate("1.7.0", lastVersion = "1.7.0", lastAtMs = t0, nowMs = t0 + week))
    }
}
