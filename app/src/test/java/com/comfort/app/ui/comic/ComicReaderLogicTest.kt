package com.comfort.app.ui.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicReaderLogicTest {

    @Test
    fun verticalComicPageIndex_excludesStartAndEndCardsAndClampsBoundaries() {
        // Index 0 = Starting card -> clamped to page 0 (1 / N)
        assertEquals(0, verticalComicPageIndex(firstVisibleIndex = 0, atBottom = false, totalPages = 10))
        // Index 1 = Page 1 -> page 0 (1 / N)
        assertEquals(0, verticalComicPageIndex(firstVisibleIndex = 1, atBottom = false, totalPages = 10))
        // Index 5 = Page 5 -> page 4 (5 / N)
        assertEquals(4, verticalComicPageIndex(firstVisibleIndex = 5, atBottom = false, totalPages = 10))
        // Index 10 = Page 10 -> page 9 (10 / N)
        assertEquals(9, verticalComicPageIndex(firstVisibleIndex = 10, atBottom = false, totalPages = 10))
        // Index 11 = Ending card -> clamped to page 9 (10 / N)
        assertEquals(9, verticalComicPageIndex(firstVisibleIndex = 11, atBottom = false, totalPages = 10))
        // Scrolled all the way to bottom (Ending card visible alongside last page) -> clamped to N / N
        assertEquals(9, verticalComicPageIndex(firstVisibleIndex = 8, atBottom = true, totalPages = 10))
        // Single-page comic stays at 0 (1 / 1) everywhere
        assertEquals(0, verticalComicPageIndex(firstVisibleIndex = 0, atBottom = true, totalPages = 1))
        assertEquals(0, verticalComicPageIndex(firstVisibleIndex = 0, atBottom = false, totalPages = 0))
    }

    @Test
    fun rubberBandDisplacement_isSymmetricMonotonicAndBounded() {
        val maxDisp = 100f
        assertEquals(0f, rubberBandDisplacement(0f, maxDisp), 0.0001f)
        val smallPos = rubberBandDisplacement(40f, maxDisp)
        val largePos = rubberBandDisplacement(400f, maxDisp)
        val smallNeg = rubberBandDisplacement(-40f, maxDisp)
        assertTrue(smallPos > 0f && smallPos < largePos && largePos < maxDisp)
        assertEquals(-smallPos, smallNeg, 0.0001f)
    }

    @Test
    fun comicZoomOutHelpers_handleDoubleTapOffsetsAndHapticThreshold() {
        assertEquals(2.5f, comicDoubleTapTargetScale(1f), 0.0001f)
        assertEquals(1f, comicDoubleTapTargetScale(0.5f), 0.0001f)
        assertEquals(1f, comicDoubleTapTargetScale(0.85f), 0.0001f)
        assertEquals(1f, comicDoubleTapTargetScale(2.5f), 0.0001f)

        assertEquals(0f, comicMaxOffset(1080, 0.5f), 0.0001f)
        assertEquals(0f, comicMaxOffset(1080, 1f), 0.0001f)
        assertEquals(540f, comicMaxOffset(1080, 2f), 0.0001f)

        assertTrue(crossedIntoZoomOut(1f, 0.95f))
        assertTrue(crossedIntoZoomOut(1.5f, 0.9f))
        assertFalse(crossedIntoZoomOut(0.9f, 0.7f))
        assertFalse(crossedIntoZoomOut(1.5f, 1.0f))
        assertFalse(crossedIntoZoomOut(0.8f, 1.0f))

        assertEquals(0f, verticalZoomOutHorizontalPadding(400f, 0f, 1f), 0.0001f)
        assertEquals(0f, verticalZoomOutHorizontalPadding(400f, 0f, 2.5f), 0.0001f)
        assertEquals(100f, verticalZoomOutHorizontalPadding(400f, 0f, 0.5f), 0.0001f)
        assertEquals(120f, verticalZoomOutHorizontalPadding(400f, 40f, 0.5f), 0.0001f)
    }

    @Test
    fun comicZoomDetent_resistsCrossingNormalSizeInBothDirectionsAndAllowsFreshPinch() {
        val detent = ComicZoomDetent()
        // Zoomed in -> pinch down to 1.0x: snaps to 1.0x with haptic, then resists further zoom-out.
        val hitDown = detent.step(1.1f, 0.85f) // 0.935 -> held at 1.0x
        assertEquals(1f, hitDown.scale, 0.0001f)
        assertTrue(hitDown.haptic)

        val resistedDown = detent.step(1f, 0.95f) // accum ~0.888 > 1/1.22 (~0.819) -> still held
        assertEquals(1f, resistedDown.scale, 0.0001f)
        assertFalse(resistedDown.haptic)

        val brokeOut = detent.step(1f, 0.85f) // accum ~0.755 <= 0.819 -> breaks into zoom-out
        assertTrue(brokeOut.scale < 1f)
        assertFalse(brokeOut.haptic)

        // Zoomed out -> spread up to 1.0x: snaps to 1.0x with haptic, then resists further zoom-in.
        detent.reset()
        val hitUp = detent.step(0.9f, 1.15f) // 1.035 -> held at 1.0x
        assertEquals(1f, hitUp.scale, 0.0001f)
        assertTrue(hitUp.haptic)

        val resistedUp = detent.step(1f, 1.1f) // accum ~1.138 < 1.22 -> still held
        assertEquals(1f, resistedUp.scale, 0.0001f)
        assertFalse(resistedUp.haptic)

        val brokeIn = detent.step(1f, 1.15f) // accum ~1.309 >= 1.22 -> breaks into zoom-in
        assertTrue(brokeIn.scale > 1f)
        assertFalse(brokeIn.haptic)

        // Fresh pinch already starting at 1.0x moves immediately without resistance.
        detent.reset()
        val freshOut = detent.step(1f, 0.92f)
        assertEquals(0.92f, freshOut.scale, 0.0001f)
        assertTrue(freshOut.haptic)

        detent.reset()
        val freshIn = detent.step(1f, 1.1f)
        assertEquals(1.1f, freshIn.scale, 0.0001f)
        assertFalse(freshIn.haptic)
    }
}
