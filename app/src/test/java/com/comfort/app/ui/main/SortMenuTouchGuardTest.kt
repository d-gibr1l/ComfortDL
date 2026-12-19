package com.comfort.app.ui.main

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SortMenuTouchGuardTest {

    @Test
    fun outsideDismissBeforeTouchDown_suppressesOnlyFirstGesture() {
        var now = 1_000L
        val guard = SortMenuTouchGuard(clockMs = { now })

        guard.updateMenuExpanded(true)
        assertTrue(guard.suppressComposeCardPress)

        // Popup receives ACTION_OUTSIDE 5 ms before main window receives ACTION_DOWN.
        guard.onPopupDismissedByOutsideTouch()
        assertFalse(guard.menuExpanded)
        assertTrue(guard.suppressComposeCardPress)

        now += 5L
        assertTrue(guard.onCardTouchDown())
        assertTrue(guard.gestureSuppressed)
        assertTrue(guard.suppressComposeCardPress)

        // Finger lifts (or finishes scrolling).
        now += 140L
        guard.onCardTouchEnd()
        assertFalse(guard.gestureSuppressed)
        assertFalse(guard.suppressComposeCardPress)

        // An immediate follow-up tap works normally without being swallowed.
        now += 20L
        assertFalse(guard.onCardTouchDown())
        assertFalse(guard.isClosingTap())
    }

    @Test
    fun touchDownBeforeOutsideDismiss_doesNotSuppressSecondTap() {
        var now = 2_000L
        val guard = SortMenuTouchGuard(clockMs = { now })

        guard.updateMenuExpanded(true)

        // Main window receives ACTION_DOWN 4 ms before popup receives ACTION_OUTSIDE.
        assertTrue(guard.onCardTouchDown())
        assertTrue(guard.gestureSuppressed)

        now += 4L
        guard.onPopupDismissedByOutsideTouch()
        assertFalse(guard.menuExpanded)

        now += 150L
        guard.onCardTouchEnd()
        assertFalse(guard.suppressComposeCardPress)

        // Next tap right after must NOT be suppressed.
        now += 10L
        assertFalse(guard.onCardTouchDown())
        assertFalse(guard.isClosingTap())
    }

    @Test
    fun closingViaPickOrBack_allowsImmediateCardTap() {
        var now = 3_000L
        val guard = SortMenuTouchGuard(clockMs = { now })

        guard.updateMenuExpanded(true)
        guard.updateMenuExpanded(false)

        assertFalse(guard.suppressComposeCardPress)
        assertFalse(guard.onCardTouchDown())
        assertFalse(guard.isClosingTap())
    }

    @Test
    fun outsideDismissElsewhere_expiresCleanlyAfterWindow() {
        var now = 4_000L
        val guard = SortMenuTouchGuard(clockMs = { now })

        guard.updateMenuExpanded(true)
        guard.onPopupDismissedByOutsideTouch()
        assertTrue(guard.suppressComposeCardPress)

        // User tapped outside the list (e.g. nav bar); no card ACTION_DOWN arrives.
        now += SortMenuTouchGuard.OUTSIDE_WINDOW_MS
        guard.expireOutsideDismiss()

        assertFalse(guard.suppressComposeCardPress)
        assertFalse(guard.onCardTouchDown())
    }
}
