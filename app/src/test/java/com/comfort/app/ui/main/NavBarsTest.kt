package com.comfort.app.ui.main

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavBarsTest {

    @Test
    fun isInsideCapsule_acceptsInteriorAndEndCapsRejectsOuterCorners() {
        val w = 300f
        val h = 68f

        // Center, top/bottom edges of middle section, and left/right cap midpoints are inside.
        assertTrue(isInsideCapsule(150f, 34f, w, h))
        assertTrue(isInsideCapsule(150f, 0f, w, h))
        assertTrue(isInsideCapsule(150f, 68f, w, h))
        assertTrue(isInsideCapsule(0f, 34f, w, h))
        assertTrue(isInsideCapsule(300f, 34f, w, h))

        // Rounded corner cutouts outside the end semicircles are outside.
        assertFalse(isInsideCapsule(2f, 2f, w, h))
        assertFalse(isInsideCapsule(2f, 66f, w, h))
        assertFalse(isInsideCapsule(298f, 2f, w, h))
        assertFalse(isInsideCapsule(298f, 66f, w, h))

        // Out-of-bounds coordinates are outside.
        assertFalse(isInsideCapsule(-1f, 34f, w, h))
        assertFalse(isInsideCapsule(301f, 34f, w, h))
        assertFalse(isInsideCapsule(150f, -1f, w, h))
        assertFalse(isInsideCapsule(150f, 69f, w, h))
    }
}
