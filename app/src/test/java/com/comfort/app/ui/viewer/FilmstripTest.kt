package com.comfort.app.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmstripTest {

    @Test
    fun filmstripEdgeExit_insideGroupIsStationaryAndOpaque() {
        val start = filmstripEdgeExit(0f, lastIndex = 3, stripWidthPx = 1000f)
        val mid = filmstripEdgeExit(1.5f, lastIndex = 3, stripWidthPx = 1000f)
        val end = filmstripEdgeExit(3f, lastIndex = 3, stripWidthPx = 1000f)

        assertEquals(0f, start.translationX, 1e-4f)
        assertEquals(1f, start.alpha, 1e-4f)
        assertEquals(0f, mid.translationX, 1e-4f)
        assertEquals(1f, mid.alpha, 1e-4f)
        assertEquals(0f, end.translationX, 1e-4f)
        assertEquals(1f, end.alpha, 1e-4f)
    }

    @Test
    fun filmstripEdgeExit_tracksForwardAndBackwardSwipeOffEdge() {
        // Swiping forward past the last item (index 3 -> 3.5): moves left with the outgoing photo.
        val forward = filmstripEdgeExit(3.5f, lastIndex = 3, stripWidthPx = 1000f)
        assertEquals(-500f, forward.translationX, 1e-3f)
        assertTrue(forward.alpha in 0.35f..0.5f)

        // Fully past the last item (index 4): faded completely out.
        val forwardDone = filmstripEdgeExit(4f, lastIndex = 3, stripWidthPx = 1000f)
        assertEquals(-1000f, forwardDone.translationX, 1e-3f)
        assertEquals(0f, forwardDone.alpha, 1e-4f)

        // Swiping backward past the first item (index 0 -> -0.5): moves right with the outgoing photo.
        val back = filmstripEdgeExit(-0.5f, lastIndex = 3, stripWidthPx = 1000f)
        assertEquals(500f, back.translationX, 1e-3f)
        assertTrue(back.alpha in 0.35f..0.5f)
    }

    @Test
    fun filmstripEdgeExit_reducedMotionFadesWithoutHorizontalSlide() {
        val forward = filmstripEdgeExit(3.5f, lastIndex = 3, stripWidthPx = 1000f, reducedMotion = true)
        assertEquals(0f, forward.translationX, 1e-4f)
        assertTrue(forward.alpha in 0.35f..0.5f)
    }
}
