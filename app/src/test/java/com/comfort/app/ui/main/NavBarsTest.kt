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

    @Test
    fun continuousCapsule_curvesInsideSemicircleAndInsetStaysInsideOuterContour() {
        val unitEnd = com.comfort.app.theme.ContinuousCapsuleShape.unitEnd
        val reach = com.comfort.app.theme.ContinuousCapsuleShape.reach
        // Clothoid ramp extends further along the straight edges than a semicircle (reach = 0.5).
        assertTrue(reach > 0.5f)

        val h = 204f // 68dp at 3x density
        val n = unitEnd.size / 2
        var maxGapPastContinuous = 0f
        for (i in 1 until n / 2) {
            val y = unitEnd[i * 2 + 1] * h
            val xCont = (reach + unitEnd[i * 2]) * h
            val dy = 0.5f * h - y
            val xSemi = 0.5f * h - kotlin.math.sqrt((0.5f * h * 0.5f * h - dy * dy).coerceAtLeast(0f))
            // Semicircle RoundRect sticks out to the left of ContinuousCapsuleShape along the shoulder.
            assertTrue("Expected continuous curve inside semicircle at y=$y", xCont >= xSemi - 0.01f)
            maxGapPastContinuous = maxOf(maxGapPastContinuous, xCont - xSemi)
        }
        assertTrue("Expected noticeable shoulder gap between semicircle and continuous capsule", maxGapPastContinuous > 5f)

        // Shrinking the bounding rect by 1px keeps every end-cap point strictly inside the outer pill.
        val inset = 1f
        val innerH = h - 2f * inset
        for (i in 0 until n) {
            val outerX = (reach + unitEnd[i * 2]) * h
            val innerX = inset + (reach + unitEnd[i * 2]) * innerH
            val outerY = unitEnd[i * 2 + 1] * h
            val innerY = inset + unitEnd[i * 2 + 1] * innerH
            if (i == 0) {
                assertTrue(innerY > outerY)
            } else if (i == n / 2) {
                assertTrue(innerX > outerX)
            }
        }
    }

    @Test
    fun clampedArchRadii_keepsTwoUniformRoundRectsNonOverlapping() {
        val rect = androidx.compose.ui.geometry.Rect(0f, 0f, 152f, 152f)
        val (rt, rb) = clampedArchRadii(rect, topRadius = 76f, bottomRadius = 27.4f)
        assertTrue(rt <= rect.width / 2f + 0.001f)
        assertTrue(rb <= rect.width / 2f + 0.001f)
        assertTrue(rt + rb <= rect.height + 0.001f)
        assertTrue(rt > rb)

        // When topRadius + bottomRadius exceeds height, both scale proportionally so top and bottom
        // uniform RoundRect extensions never bleed into the opposite half.
        val shortRect = androidx.compose.ui.geometry.Rect(0f, 0f, 200f, 100f)
        val (srt, srb) = clampedArchRadii(shortRect, topRadius = 100f, bottomRadius = 50f)
        assertTrue(srt + srb <= shortRect.height + 0.001f)
        assertTrue(kotlin.math.abs(srt / srb - 2f) < 0.01f)
    }

    @Test
    fun viewerArchRadii_startsAsExactArchAndRelaxesToUniformCorners() {
        val origin = androidx.compose.ui.geometry.Rect(0f, 0f, 152f, 152f)
        val look = com.comfort.app.ui.viewer.ViewerOrigin.Look(
            rect = origin,
            topRadius = 76f,
            bottomRadius = 27.4f,
            picture = null,
            pictureSrc = null,
        )
        // At p = 0 (sitting on the card): exact arch radii.
        val (t0, b0) = viewerArchRadii(look, origin, origin.width, 0f)
        assertTrue(kotlin.math.abs(t0 - 76f) < 0.01f)
        assertTrue(kotlin.math.abs(b0 - 27.4f) < 0.01f)

        // Past the arch-relaxation point (p >= 0.28): uniform corners (single hardware clip).
        val (tMid, bMid) = viewerArchRadii(look, origin, 400f, 0.35f)
        assertTrue(kotlin.math.abs(tMid - bMid) < 0.001f)
        assertTrue(tMid > 0f)

        // At p = 1 (full screen): completely square.
        val (t1, b1) = viewerArchRadii(look, origin, 720f, 1f)
        assertTrue(t1 == 0f && b1 == 0f)
    }
}
