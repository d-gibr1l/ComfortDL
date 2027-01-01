package com.comfort.app.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun isNewer_ignoresBuildTypeVersionSuffixes() {
        assertFalse(AppUpdater.isNewer("1.7.1", "1.7.1-release"))
        assertFalse(AppUpdater.isNewer("v1.7.1", "1.7.1-sxs"))
        assertFalse(AppUpdater.isNewer("1.7.1", "1.7.1-perf"))
        assertFalse(AppUpdater.isNewer("1.7.0", "1.7.1-release"))
        assertTrue(AppUpdater.isNewer("1.7.2", "1.7.1-release"))
        assertTrue(AppUpdater.isNewer("1.10.0", "1.9.0-release"))
    }

    @Test
    fun isNewer_handlesDifferingLengthsAndVPrefix() {
        assertTrue(AppUpdater.isNewer("1.2.1", "1.2"))
        assertFalse(AppUpdater.isNewer("1.2", "1.2.0"))
        assertTrue(AppUpdater.isNewer("v2.0.0", "1.9.9"))
    }
}
