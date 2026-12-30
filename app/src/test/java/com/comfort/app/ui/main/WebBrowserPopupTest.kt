package com.comfort.app.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebBrowserPopupTest {

    @Test
    fun shouldAllowPopupWindow_allowsUserGestureWhenBlockingPopups() {
        assertTrue(
            shouldAllowPopupWindow(
                active = true,
                blockPopups = true,
                isUserGesture = true,
                currentPopupCount = 0,
                hasTransport = true,
            ),
        )
    }

    @Test
    fun shouldAllowPopupWindow_blocksNonUserGestureWhenBlockingPopups() {
        assertFalse(
            shouldAllowPopupWindow(
                active = true,
                blockPopups = true,
                isUserGesture = false,
                currentPopupCount = 0,
                hasTransport = true,
            ),
        )
    }

    @Test
    fun shouldAllowPopupWindow_allowsNonUserGestureWhenNotBlockingPopups() {
        assertTrue(
            shouldAllowPopupWindow(
                active = true,
                blockPopups = false,
                isUserGesture = false,
                currentPopupCount = 0,
                hasTransport = true,
            ),
        )
    }

    @Test
    fun shouldAllowPopupWindow_blocksWhenInactiveMissingTransportOrAtLimit() {
        assertFalse(
            shouldAllowPopupWindow(
                active = false,
                blockPopups = false,
                isUserGesture = true,
                currentPopupCount = 0,
                hasTransport = true,
            ),
        )
        assertFalse(
            shouldAllowPopupWindow(
                active = true,
                blockPopups = false,
                isUserGesture = true,
                currentPopupCount = 0,
                hasTransport = false,
            ),
        )
        assertFalse(
            shouldAllowPopupWindow(
                active = true,
                blockPopups = false,
                isUserGesture = true,
                currentPopupCount = MAX_BROWSER_POPUPS,
                hasTransport = true,
            ),
        )
    }

    @Test
    fun popupHostLabel_extractsHostAndStripsWww() {
        assertEquals(
            "accounts.google.com",
            popupHostLabel("https://accounts.google.com/v3/signin/accountchooser?client_id=123", "Sign in"),
        )
        assertEquals(
            "example.com",
            popupHostLabel("https://www.example.com/login", "Example Login"),
        )
    }

    @Test
    fun popupHostLabel_fallsBackToTitleOrUrl() {
        assertEquals("Sign in", popupHostLabel("about:blank", "Sign in"))
        assertEquals("Loading", popupHostLabel("", "Loading"))
        assertEquals("about:blank", popupHostLabel("about:blank", ""))
    }
}
