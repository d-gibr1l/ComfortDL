package com.comfort.app.viewmodel

import com.comfort.app.data.GalleryDlPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateReminderTest {

    @Test
    fun shouldRemindAppUpdate_offersNewVersionImmediatelyRepeatsWeeklyAndStopsAtSix() {
        val week = GalleryDlPreferences.APP_UPDATE_REMINDER_INTERVAL_MS
        val t0 = 1_700_000_000_000L

        // Never prompted before -> offer immediately
        assertTrue(shouldRemindAppUpdate("1.7.0", lastVersion = null, lastAtMs = 0L, count = 0, nowMs = t0))
        assertEquals(1, nextAppUpdateReminderCount("1.7.0", lastVersion = null, lastCount = 0))
        // Different/newer version -> offer immediately and reset count to 1
        assertTrue(shouldRemindAppUpdate("1.7.1", lastVersion = "1.7.0", lastAtMs = t0 - 1_000L, count = 6, nowMs = t0))
        assertEquals(1, nextAppUpdateReminderCount("1.7.1", lastVersion = "1.7.0", lastCount = 6))
        // Same version within 7 days -> do not nag
        assertFalse(shouldRemindAppUpdate("1.7.0", lastVersion = "1.7.0", lastAtMs = t0, count = 1, nowMs = t0 + week - 1L))
        // Same version after 7 days (up to 6th reminder) -> remind again
        assertTrue(shouldRemindAppUpdate("1.7.0", lastVersion = "1.7.0", lastAtMs = t0, count = 5, nowMs = t0 + week))
        assertEquals(6, nextAppUpdateReminderCount("1.7.0", lastVersion = "1.7.0", lastCount = 5))
        // Reached 6 reminders for the same version -> stop reminding
        assertFalse(shouldRemindAppUpdate("1.7.0", lastVersion = "1.7.0", lastAtMs = t0, count = 6, nowMs = t0 + week * 10))
    }
}
