package com.comfort.app.ui.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverCarouselTest {
    @Test
    fun coverNudgePxIsSymmetricAndBounded() {
        assertEquals(0f, coverNudgePx(0f, 100f), 0.001f)
        val right = coverNudgePx(120f, 100f)
        val left = coverNudgePx(-120f, 100f)
        assertEquals(-right, left, 0.001f)
        assertTrue(right > 0f && right < 100f)
        // Even a huge drag stays strictly inside maxNudgePx so the cover never leaves center.
        assertTrue(coverNudgePx(5000f, 100f) < 100f)
    }

    @Test
    fun coverNudgeScaleStaysSubtleBetweenCenterAndMaxNudge() {
        assertEquals(1f, coverNudgeScale(0f), 0.001f)
        assertEquals(0.98f, coverNudgeScale(1f), 0.001f)
        assertEquals(0.98f, coverNudgeScale(-1.5f), 0.001f)
    }

    @Test
    fun adjacentInOrderHandlesNormalAndWrapAround() {
        val queue = listOf(0 to "a", 1 to "b", 2 to "c")
        assertEquals("a" to "c", adjacentInOrder(queue, currentIndex = 1, hasPrevious = true, hasNext = true, wrap = false))
        assertEquals(null to "b", adjacentInOrder(queue, currentIndex = 0, hasPrevious = false, hasNext = true, wrap = false))
        assertEquals("c" to "b", adjacentInOrder(queue, currentIndex = 0, hasPrevious = true, hasNext = true, wrap = true))
        assertEquals("b" to "a", adjacentInOrder(queue, currentIndex = 2, hasPrevious = true, hasNext = true, wrap = true))
    }
}
