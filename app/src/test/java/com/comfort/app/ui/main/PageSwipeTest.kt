package com.comfort.app.ui.main

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class PageSwipeTest {

    /** Suspends frame animations mid-flight so tests can inspect live settle state deterministically. */
    private class PausedFrameClock : MonotonicFrameClock {
        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
            return CompletableDeferred<R>().await()
        }
    }

    private fun newState(
        initialPage: Int = 0,
        pageCount: Int = 3,
        quickSwipes: Boolean = true,
        dir: Float = 1f,
        onSettled: (Int) -> Unit = {},
    ): Pair<PageSwipeState, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + PausedFrameClock())
        val current = mutableIntStateOf(initialPage)
        val count = mutableIntStateOf(pageCount)
        val allowed = mutableStateOf(true)
        val settled = mutableStateOf(onSettled)
        val state = PageSwipeState(scope, current, count, allowed, settled, quickSwipes).apply {
            this.dir = dir
        }
        return state to scope
    }

    @Test
    fun singleFlickForwardAndBackward() {
        assertEquals(
            1,
            resolveSwipeTarget(
                scrollPos = 0.08f,
                dragStartPos = 0f,
                maxDragAbs = 0.08f,
                pageVelocity = 2.0f,
                pageCount = 3,
                cancelled = false,
                dragAnchorPage = 0,
                caughtFromSettle = false,
                caughtTarget = null,
            ),
        )
        assertEquals(
            1,
            resolveSwipeTarget(
                scrollPos = 1.92f,
                dragStartPos = 2f,
                maxDragAbs = 0.08f,
                pageVelocity = -2.0f,
                pageCount = 3,
                cancelled = false,
                dragAnchorPage = 2,
                caughtFromSettle = false,
                caughtTarget = null,
            ),
        )
    }

    @Test
    fun rapidDoubleFlickForwardAdvancesStraightToSettings() {
        assertEquals(
            2,
            resolveSwipeTarget(
                scrollPos = 0.40f,
                dragStartPos = 0.35f,
                maxDragAbs = 0.05f,
                pageVelocity = 2.0f,
                pageCount = 3,
                cancelled = false,
                dragAnchorPage = 0,
                caughtFromSettle = true,
                caughtTarget = 1,
            ),
        )
    }

    @Test
    fun rapidDoubleFlickBackwardAdvancesStraightToHome() {
        assertEquals(
            0,
            resolveSwipeTarget(
                scrollPos = 1.60f,
                dragStartPos = 1.65f,
                maxDragAbs = 0.05f,
                pageVelocity = -2.0f,
                pageCount = 3,
                cancelled = false,
                dragAnchorPage = 2,
                caughtFromSettle = true,
                caughtTarget = 1,
            ),
        )
    }

    @Test
    fun rapidTripleFlickWithFourPagesAdvancesToLastPage() {
        assertEquals(
            3,
            resolveSwipeTarget(
                scrollPos = 1.20f,
                dragStartPos = 1.15f,
                maxDragAbs = 0.05f,
                pageVelocity = 2.0f,
                pageCount = 4,
                cancelled = false,
                dragAnchorPage = 1,
                caughtFromSettle = true,
                caughtTarget = 2,
            ),
        )
    }

    @Test
    fun midSettleDirectionReversalReturnsCleanly() {
        assertEquals(
            0,
            resolveSwipeTarget(
                scrollPos = 0.45f,
                dragStartPos = 0.50f,
                maxDragAbs = 0.05f,
                pageVelocity = -1.8f,
                pageCount = 3,
                cancelled = false,
                dragAnchorPage = 0,
                caughtFromSettle = true,
                caughtTarget = 1,
            ),
        )
        assertEquals(
            2,
            resolveSwipeTarget(
                scrollPos = 1.45f,
                dragStartPos = 1.40f,
                maxDragAbs = 0.05f,
                pageVelocity = 1.8f,
                pageCount = 3,
                cancelled = false,
                dragAnchorPage = 1,
                caughtFromSettle = true,
                caughtTarget = 1,
            ),
        )
    }

    @Test
    fun dragPastHalfwayThenFlickBackwardReturnsToStart() {
        assertEquals(
            0,
            resolveSwipeTarget(
                scrollPos = 0.60f,
                dragStartPos = 0f,
                maxDragAbs = 0.70f,
                pageVelocity = -1.5f,
                pageCount = 3,
                cancelled = false,
                dragAnchorPage = 0,
                caughtFromSettle = false,
                caughtTarget = null,
            ),
        )
    }

    @Test
    fun slowReleaseRoundsToNearestPage() {
        assertEquals(
            1,
            resolveSwipeTarget(
                scrollPos = 0.55f,
                dragStartPos = 0f,
                maxDragAbs = 0.55f,
                pageVelocity = 0.1f,
                pageCount = 3,
                cancelled = false,
                dragAnchorPage = 0,
                caughtFromSettle = false,
                caughtTarget = null,
            ),
        )
        assertEquals(
            0,
            resolveSwipeTarget(
                scrollPos = 0.45f,
                dragStartPos = 0f,
                maxDragAbs = 0.45f,
                pageVelocity = 0.1f,
                pageCount = 3,
                cancelled = false,
                dragAnchorPage = 0,
                caughtFromSettle = false,
                caughtTarget = null,
            ),
        )
    }

    @Test
    fun microJitterBelowFlingMinProgressDoesNotFlip() {
        assertEquals(
            0,
            resolveSwipeTarget(
                scrollPos = 0.01f,
                dragStartPos = 0f,
                maxDragAbs = 0.01f,
                pageVelocity = 5.0f,
                pageCount = 3,
                cancelled = false,
                dragAnchorPage = 0,
                caughtFromSettle = false,
                caughtTarget = null,
            ),
        )
    }

    @Test
    fun targetsClampToPageBounds() {
        assertEquals(
            0,
            resolveSwipeTarget(
                scrollPos = 0.05f,
                dragStartPos = 0.2f,
                maxDragAbs = 0.15f,
                pageVelocity = -3.0f,
                pageCount = 3,
                cancelled = false,
                dragAnchorPage = 0,
                caughtFromSettle = true,
                caughtTarget = 0,
            ),
        )
        assertEquals(
            2,
            resolveSwipeTarget(
                scrollPos = 1.95f,
                dragStartPos = 1.8f,
                maxDragAbs = 0.15f,
                pageVelocity = 3.0f,
                pageCount = 3,
                cancelled = false,
                dragAnchorPage = 2,
                caughtFromSettle = true,
                caughtTarget = 2,
            ),
        )
    }

    @Test
    fun cancelledGestureRestoresAppropriatePage() {
        assertEquals(
            1,
            resolveSwipeTarget(
                scrollPos = 0.40f,
                dragStartPos = 0.35f,
                maxDragAbs = 0.05f,
                pageVelocity = 3.0f,
                pageCount = 3,
                cancelled = true,
                dragAnchorPage = 0,
                caughtFromSettle = true,
                caughtTarget = 1,
            ),
        )
        assertEquals(
            0,
            resolveSwipeTarget(
                scrollPos = 0.70f,
                dragStartPos = 0f,
                maxDragAbs = 0.70f,
                pageVelocity = 3.0f,
                pageCount = 3,
                cancelled = true,
                dragAnchorPage = 0,
                caughtFromSettle = false,
                caughtTarget = null,
            ),
        )
    }

    @Test
    fun clampSettleVelocityCapsOnlyExcessiveInwardSpeed() {
        val stiffness = 320f
        val maxForHalf = sqrt(stiffness) * 0.5f
        assertEquals(maxForHalf, clampSettleVelocity(remaining = 0.5f, rawVelocity = 50f, stiffness = stiffness), 1e-4f)
        assertEquals(-maxForHalf, clampSettleVelocity(remaining = -0.5f, rawVelocity = -50f, stiffness = stiffness), 1e-4f)
        assertEquals(2.5f, clampSettleVelocity(remaining = 0.5f, rawVelocity = 2.5f, stiffness = stiffness), 1e-4f)
        assertEquals(-4.0f, clampSettleVelocity(remaining = 0.5f, rawVelocity = -4.0f, stiffness = stiffness), 1e-4f)
        assertEquals(4.0f, clampSettleVelocity(remaining = -0.5f, rawVelocity = 4.0f, stiffness = stiffness), 1e-4f)
    }

    @Test
    fun continuousDragSupportsReversingAcrossStartingPageAndExpandsRange() {
        val (state, scope) = newState(initialPage = 1, pageCount = 3, dir = 1f)
        try {
            state.beginDrag(initialAlignedDx = 10f)
            state.dragBy(0.3f) // LTR drag right -> toward page 0
            assertEquals(0.7f, state.scrollPos, 1e-4f)
            assertEquals(0..1, state.activeRange)

            state.dragBy(-0.6f) // Reverse left -> crosses page 1 toward page 2
            assertEquals(1.3f, state.scrollPos, 1e-4f)
            assertEquals(0..2, state.activeRange)
            assertTrue(state.involves(0) && state.involves(1) && state.involves(2))

            // Clamps smoothly at bounds
            state.dragBy(-2.0f)
            assertEquals(2.0f, state.scrollPos, 1e-4f)
            state.dragBy(5.0f)
            assertEquals(0.0f, state.scrollPos, 1e-4f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun drawPositionIgnoresStaleSelectedWhileActiveAndInRtl() {
        val (state, scope) = newState(initialPage = 0, pageCount = 3, dir = -1f)
        try {
            state.beginDrag(initialAlignedDx = -10f)
            state.dragBy(-0.42f) // screenFraction = dx * dir / width; negative advances scrollPos
            assertEquals(0.42f, state.scrollPos, 1e-4f)
            assertEquals(0.42f, state.drawPosition(selected = 2), 1e-4f)
            assertEquals(0.42f, state.drawPosition(selected = 0), 1e-4f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun catchSettlePreservesLivePositionAndLandingWithoutPrematureCommit() {
        val settledPages = mutableListOf<Int>()
        val (state, scope) = newState(initialPage = 0, pageCount = 3, quickSwipes = true) {
            settledPages.add(it)
        }
        try {
            // Start swipe 0 -> 1 and release into a paused mid-flight settle
            state.beginDrag(initialAlignedDx = -10f)
            state.dragBy(-0.35f)
            state.release(screenVelocity = -2.0f, cancelled = false)

            assertEquals(0.35f, state.scrollPos, 1e-4f)
            assertEquals(1, state.landing)
            assertEquals(0..1, state.activeRange)
            assertTrue(settledPages.isEmpty())

            // Catch mid-settle: must not snap, must not commit 1, must keep landing = 1
            assertTrue(state.catchSettle())
            assertEquals(0.35f, state.scrollPos, 1e-4f)
            assertEquals(1, state.landing)
            assertEquals(0..1, state.activeRange)
            assertTrue(settledPages.isEmpty())
            assertTrue(state.canStart())

            // Second quick flick continues straight from 0.35f to target 2 (Settings)
            state.beginDrag(initialAlignedDx = -10f)
            state.dragBy(-0.08f)
            assertEquals(0.43f, state.scrollPos, 1e-4f)
            state.release(screenVelocity = -2.0f, cancelled = false)

            assertEquals(2, state.landing)
            assertEquals(0..2, state.activeRange)
            assertTrue(settledPages.isEmpty())

            // Disabled quickSwipes cannot catch mid-settle
            val (noQuick, noQuickScope) = newState(initialPage = 0, pageCount = 3, quickSwipes = false)
            try {
                noQuick.beginDrag(-10f)
                noQuick.dragBy(-0.3f)
                noQuick.release(screenVelocity = -2.0f, cancelled = false)
                assertFalse(noQuick.catchSettle())
                assertFalse(noQuick.canStart())
            } finally {
                noQuickScope.cancel()
            }
            assertTrue(noQuick.isActive)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun redirectToReversesMidSettleAndMidDragWithoutCommittingOldTarget() {
        val settledPages = mutableListOf<Int>()
        val (state, scope) = newState(initialPage = 0, pageCount = 3, quickSwipes = true) {
            settledPages.add(it)
        }
        try {
            // Case 1: mid-settle 0 -> 1 redirected back to 0
            state.beginDrag(initialAlignedDx = -10f)
            state.dragBy(-0.55f)
            state.release(screenVelocity = -2.0f, cancelled = false)
            assertEquals(1, state.landing)
            assertTrue(state.isActive)
            assertTrue(settledPages.isEmpty())

            state.redirectTo(0)
            assertEquals(null, state.landing)
            assertEquals(0, state.neighbor)
            assertEquals(0.55f, state.scrollPos, 1e-4f)
            assertTrue(state.isActive)
            assertTrue(settledPages.isEmpty())
        } finally {
            scope.cancel()
        }

        // Case 2: mid-drag 0 -> 1 redirected to 0 ignores trailing drag/release
        val (dragState, dragScope) = newState(initialPage = 0, pageCount = 3, quickSwipes = true)
        try {
            dragState.beginDrag(initialAlignedDx = -10f)
            dragState.dragBy(-0.4f)
            dragState.redirectTo(0)
            dragState.dragBy(-0.3f)
            dragState.release(screenVelocity = -2.0f, cancelled = false)
            assertEquals(0.4f, dragState.scrollPos, 1e-4f)
            assertEquals(null, dragState.landing)
        } finally {
            dragScope.cancel()
        }

        // Case 3: mid-settle 2 -> 1 redirected straight to 0
        val (fromEnd, fromEndScope) = newState(initialPage = 2, pageCount = 3, quickSwipes = true)
        try {
            fromEnd.beginDrag(initialAlignedDx = 10f)
            fromEnd.dragBy(0.45f)
            fromEnd.release(screenVelocity = 2.0f, cancelled = false)
            assertEquals(1, fromEnd.landing)
            assertEquals(1..2, fromEnd.activeRange)

            fromEnd.redirectTo(0)
            assertEquals(0, fromEnd.landing)
            assertEquals(0..2, fromEnd.activeRange)
            assertEquals(0, fromEnd.neighbor)
        } finally {
            fromEndScope.cancel()
        }
    }
}
