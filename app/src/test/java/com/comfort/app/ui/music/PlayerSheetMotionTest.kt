package com.comfort.app.ui.music

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerSheetMotionTest {

    @Test
    fun controlsAlphaWaitsUntilFinal35Percent() {
        assertEquals(0f, sheetControlsAlpha(-0.2f), 1e-4f)
        assertEquals(0f, sheetControlsAlpha(0f), 1e-4f)
        assertEquals(0f, sheetControlsAlpha(0.5f), 1e-4f)
        assertEquals(0f, sheetControlsAlpha(0.65f), 1e-4f)
        assertEquals(0.5f, sheetControlsAlpha(0.825f), 1e-4f)
        assertEquals(1f, sheetControlsAlpha(1f), 1e-4f)
        assertEquals(1f, sheetControlsAlpha(1.4f), 1e-4f)
    }

    @Test
    fun miniAlphaFadesOutOverFirstQuarter() {
        assertEquals(1f, sheetMiniAlpha(-0.1f), 1e-4f)
        assertEquals(1f, sheetMiniAlpha(0f), 1e-4f)
        assertEquals(0.5f, sheetMiniAlpha(0.125f), 1e-4f)
        assertEquals(0f, sheetMiniAlpha(0.25f), 1e-4f)
        assertEquals(0f, sheetMiniAlpha(0.5f), 1e-4f)
        assertEquals(0f, sheetMiniAlpha(1f), 1e-4f)
    }

    @Test
    fun backdropEdgeBottomAndNavCurvesRespectBounds() {
        assertEquals(0f, sheetBackdropAlpha(-1f), 1e-4f)
        assertEquals(0.5f, sheetBackdropAlpha(0.125f), 1e-4f)
        assertEquals(1f, sheetBackdropAlpha(0.25f), 1e-4f)
        assertEquals(1f, sheetBackdropAlpha(1f), 1e-4f)

        assertEquals(0f, sheetEdgeProgress(0f), 1e-4f)
        assertEquals(0.5f, sheetEdgeProgress(0.14f), 1e-4f)
        assertEquals(1f, sheetEdgeProgress(0.28f), 1e-4f)
        assertEquals(1f, sheetEdgeProgress(2f), 1e-4f)

        assertEquals(0f, sheetBottomProgress(0f), 1e-4f)
        assertEquals(0.5f, sheetBottomProgress(0.175f), 1e-4f)
        assertEquals(1f, sheetBottomProgress(0.35f), 1e-4f)
        assertEquals(1f, sheetBottomProgress(1f), 1e-4f)

        assertEquals(0f, sheetNavExitProgress(-0.5f), 1e-4f)
        assertEquals(0.5f, sheetNavExitProgress(0.175f), 1e-4f)
        assertEquals(1f, sheetNavExitProgress(0.35f), 1e-4f)
        assertEquals(1f, sheetNavExitProgress(1f), 1e-4f)
    }

    @Test
    fun sheetCoverRectInterpolatesLinearly() {
        val mini = Rect(left = 20f, top = 800f, right = 68f, bottom = 848f)
        val full = Rect(left = 60f, top = 160f, right = 360f, bottom = 460f)

        assertEquals(mini, sheetCoverRect(mini, full, -0.2f))
        assertEquals(mini, sheetCoverRect(mini, full, 0f))

        val mid = sheetCoverRect(mini, full, 0.5f)
        assertEquals(40f, mid.left, 1e-4f)
        assertEquals(480f, mid.top, 1e-4f)
        assertEquals(214f, mid.right, 1e-4f)
        assertEquals(654f, mid.bottom, 1e-4f)

        assertEquals(full, sheetCoverRect(mini, full, 1f))
        assertEquals(full, sheetCoverRect(mini, full, 1.5f))
    }

    @Test
    fun shouldExpandSheetHandlesFlicksAndThresholds() {
        val threshold = 260f

        // Fast upward flick always expands, fast downward flick always collapses.
        assertTrue(shouldExpandSheet(0.05f, -300f, wasOpen = false, velocityThresholdPx = threshold))
        assertTrue(shouldExpandSheet(0.2f, -300f, wasOpen = true, velocityThresholdPx = threshold))
        assertFalse(shouldExpandSheet(0.95f, 300f, wasOpen = true, velocityThresholdPx = threshold))
        assertFalse(shouldExpandSheet(0.8f, 300f, wasOpen = false, velocityThresholdPx = threshold))

        // Slow release from closed: >= 0.18 expands.
        assertFalse(shouldExpandSheet(0.17f, 0f, wasOpen = false, velocityThresholdPx = threshold))
        assertTrue(shouldExpandSheet(0.18f, 0f, wasOpen = false, velocityThresholdPx = threshold))

        // Slow release from open: < 0.85 collapses.
        assertFalse(shouldExpandSheet(0.84f, 0f, wasOpen = true, velocityThresholdPx = threshold))
        assertTrue(shouldExpandSheet(0.85f, 0f, wasOpen = true, velocityThresholdPx = threshold))
    }

    @Test
    fun isSheetMorphActiveCoversFrameZeroOpenAndClose() {
        // Never active when morphing is unavailable.
        assertFalse(isSheetMorphActive(canMorph = false, dragging = true, progress = 0.5f, isSlideUpMode = true, targetOpen = true))
        assertFalse(isSheetMorphActive(canMorph = false, dragging = false, progress = 1f, isSlideUpMode = true, targetOpen = false))

        // At rest closed.
        assertFalse(isSheetMorphActive(canMorph = true, dragging = false, progress = 0f, isSlideUpMode = true, targetOpen = false))

        // Frame 0 of tap-to-open.
        assertTrue(isSheetMorphActive(canMorph = true, dragging = false, progress = 0f, isSlideUpMode = true, targetOpen = true))

        // Cover-flight / fallback opens never trigger sheet morph.
        assertFalse(isSheetMorphActive(canMorph = true, dragging = false, progress = 0f, isSlideUpMode = false, targetOpen = true))
        assertFalse(isSheetMorphActive(canMorph = true, dragging = false, progress = 0.5f, isSlideUpMode = false, targetOpen = true))

        // At rest open.
        assertFalse(isSheetMorphActive(canMorph = true, dragging = false, progress = 1f, isSlideUpMode = true, targetOpen = true))

        // Frame 0 and mid-flight of Back/chevron close.
        assertTrue(isSheetMorphActive(canMorph = true, dragging = false, progress = 1f, isSlideUpMode = true, targetOpen = false))
        assertTrue(isSheetMorphActive(canMorph = true, dragging = false, progress = 1f, isSlideUpMode = false, targetOpen = false))
        assertTrue(isSheetMorphActive(canMorph = true, dragging = false, progress = 0.4f, isSlideUpMode = true, targetOpen = false))

        // Active while dragging at any progress.
        assertTrue(isSheetMorphActive(canMorph = true, dragging = true, progress = 0f, isSlideUpMode = true, targetOpen = false))
        assertTrue(isSheetMorphActive(canMorph = true, dragging = true, progress = 0.5f, isSlideUpMode = false, targetOpen = true))
        assertTrue(isSheetMorphActive(canMorph = true, dragging = true, progress = 1f, isSlideUpMode = true, targetOpen = true))
    }

    @Test
    fun shadowElevationRampsSmoothlyWithEdgeProgress() {
        assertEquals(6f, sheetShadowElevationDp(-0.1f), 1e-4f)
        assertEquals(6f, sheetShadowElevationDp(0f), 1e-4f)
        assertEquals(3f, sheetShadowElevationDp(0.14f), 1e-4f)
        assertEquals(0f, sheetShadowElevationDp(0.28f), 1e-4f)
        assertEquals(0f, sheetShadowElevationDp(1f), 1e-4f)
    }
}
