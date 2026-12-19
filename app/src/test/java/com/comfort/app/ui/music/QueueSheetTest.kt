package com.comfort.app.ui.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueSheetTest {

    // ---- playNextTargetIndex ----

    @Test
    fun playNextFromAfterCurrentMovesDirectlyAfterCurrent() {
        assertEquals(2, playNextTargetIndex(fromPos = 4, currentPos = 1, queueSize = 6))
        assertEquals(1, playNextTargetIndex(fromPos = 2, currentPos = 0, queueSize = 3))
        assertEquals(1, playNextTargetIndex(fromPos = 5, currentPos = 0, queueSize = 6))
    }

    @Test
    fun playNextFromBeforeCurrentAccountsForIndexShift() {
        assertEquals(2, playNextTargetIndex(fromPos = 0, currentPos = 2, queueSize = 5))
        assertEquals(2, playNextTargetIndex(fromPos = 1, currentPos = 2, queueSize = 5))
        // Currently playing track is the last track in the queue.
        assertEquals(2, playNextTargetIndex(fromPos = 0, currentPos = 2, queueSize = 3))
    }

    @Test
    fun playNextReturnsNullForCurrentOrAlreadyNext() {
        assertNull(playNextTargetIndex(fromPos = 2, currentPos = 2, queueSize = 5))
        assertNull(playNextTargetIndex(fromPos = 3, currentPos = 2, queueSize = 5))
        assertNull(playNextTargetIndex(fromPos = 0, currentPos = 0, queueSize = 2))
        assertNull(playNextTargetIndex(fromPos = 1, currentPos = 0, queueSize = 2))
    }

    @Test
    fun playNextReturnsNullWhenOutOfBoundsOrSingleton() {
        assertNull(playNextTargetIndex(fromPos = 0, currentPos = 0, queueSize = 0))
        assertNull(playNextTargetIndex(fromPos = 0, currentPos = 0, queueSize = 1))
        assertNull(playNextTargetIndex(fromPos = -1, currentPos = 1, queueSize = 5))
        assertNull(playNextTargetIndex(fromPos = 5, currentPos = 1, queueSize = 5))
        assertNull(playNextTargetIndex(fromPos = 1, currentPos = -1, queueSize = 5))
        assertNull(playNextTargetIndex(fromPos = 1, currentPos = 5, queueSize = 5))
    }

    @Test
    fun playNextMoveAlwaysLandsImmediatelyAfterPlayingTrack() {
        val queue = listOf("A", "B", "C", "D", "E", "F")
        for (currentPos in queue.indices) {
            val currentSong = queue[currentPos]
            for (fromPos in queue.indices) {
                val target = playNextTargetIndex(fromPos, currentPos, queue.size)
                if (fromPos == currentPos || fromPos == currentPos + 1) {
                    assertNull(target)
                } else {
                    val moved = moveQueueItem(queue, fromPos, target!!)
                    val newCurrentPos = moved.indexOf(currentSong)
                    assertEquals(
                        "from=$fromPos cur=$currentPos -> target=$target",
                        queue[fromPos],
                        moved[newCurrentPos + 1],
                    )
                    assertEquals(queue.size, moved.size)
                }
            }
        }
    }

    // ---- edgeAutoScrollSpeed ----

    @Test
    fun autoScrollIsZeroInMiddleOfViewport() {
        val speed = edgeAutoScrollSpeed(
            pointerY = 300f,
            viewportHeight = 600f,
            topInset = 0f,
            bottomInset = 0f,
            edgeZonePx = 64f,
            maxSpeedPxPerSec = 900f,
        )
        assertEquals(0f, speed, 0.001f)
    }

    @Test
    fun autoScrollRampsLinearlyInTopAndBottomZones() {
        // Exactly on top boundary -> 0
        assertEquals(
            0f,
            edgeAutoScrollSpeed(64f, 600f, 0f, 0f, 64f, 900f),
            0.001f,
        )
        // Halfway into top zone -> -450
        assertEquals(
            -450f,
            edgeAutoScrollSpeed(32f, 600f, 0f, 0f, 64f, 900f),
            0.001f,
        )
        // Past top edge -> clamped at -900
        assertEquals(
            -900f,
            edgeAutoScrollSpeed(-20f, 600f, 0f, 0f, 64f, 900f),
            0.001f,
        )
        // Exactly on bottom boundary -> 0
        assertEquals(
            0f,
            edgeAutoScrollSpeed(536f, 600f, 0f, 0f, 64f, 900f),
            0.001f,
        )
        // Halfway into bottom zone -> +450
        assertEquals(
            450f,
            edgeAutoScrollSpeed(568f, 600f, 0f, 0f, 64f, 900f),
            0.001f,
        )
        // Past bottom edge -> clamped at +900
        assertEquals(
            900f,
            edgeAutoScrollSpeed(650f, 600f, 0f, 0f, 64f, 900f),
            0.001f,
        )
    }

    @Test
    fun autoScrollRespectsBottomInset() {
        // Viewport 600, navBar inset 100 -> usable bottom is 500, bottom zone is [436, 500].
        assertEquals(0f, edgeAutoScrollSpeed(436f, 600f, 0f, 100f, 64f, 900f), 0.001f)
        assertEquals(450f, edgeAutoScrollSpeed(468f, 600f, 0f, 100f, 64f, 900f), 0.001f)
        assertEquals(900f, edgeAutoScrollSpeed(500f, 600f, 0f, 100f, 64f, 900f), 0.001f)
    }

    @Test
    fun autoScrollKeepsDeadZoneInShortLandscapeViewport() {
        // Short landscape viewport: 100px tall with 64px requested edge zone -> clamped to 35px each.
        assertEquals(0f, edgeAutoScrollSpeed(50f, 100f, 0f, 0f, 64f, 900f), 0.001f)
        assertTrue(edgeAutoScrollSpeed(10f, 100f, 0f, 0f, 64f, 900f) < 0f)
        assertTrue(edgeAutoScrollSpeed(90f, 100f, 0f, 0f, 64f, 900f) > 0f)
        assertEquals(0f, edgeAutoScrollSpeed(50f, 0f, 0f, 0f, 64f, 900f), 0.001f)
    }

    // ---- clampDragOffset / computeDragTarget / moveQueueItem ----

    @Test
    fun clampDragOffsetKeepsItemWithinBounds() {
        assertEquals(-200f, clampDragOffset(dragStart = 2, rawOffsetPx = -500f, rowHeightPx = 100f, itemCount = 5), 0.001f)
        assertEquals(200f, clampDragOffset(dragStart = 2, rawOffsetPx = 500f, rowHeightPx = 100f, itemCount = 5), 0.001f)
        assertEquals(75f, clampDragOffset(dragStart = 2, rawOffsetPx = 75f, rowHeightPx = 100f, itemCount = 5), 0.001f)
        assertEquals(0f, clampDragOffset(dragStart = 0, rawOffsetPx = 50f, rowHeightPx = 100f, itemCount = 0), 0.001f)
    }

    @Test
    fun computeDragTargetRoundsAndClamps() {
        assertEquals(2, computeDragTarget(dragStart = 2, dragOffsetPx = 49f, rowHeightPx = 100f, itemCount = 5))
        assertEquals(3, computeDragTarget(dragStart = 2, dragOffsetPx = 51f, rowHeightPx = 100f, itemCount = 5))
        assertEquals(0, computeDragTarget(dragStart = 2, dragOffsetPx = -900f, rowHeightPx = 100f, itemCount = 5))
        assertEquals(4, computeDragTarget(dragStart = 2, dragOffsetPx = 900f, rowHeightPx = 100f, itemCount = 5))
        assertEquals(-1, computeDragTarget(dragStart = 0, dragOffsetPx = 0f, rowHeightPx = 100f, itemCount = 0))
    }

    @Test
    fun moveQueueItemReordersCleanly() {
        assertEquals(listOf("B", "C", "D", "A", "E"), moveQueueItem(listOf("A", "B", "C", "D", "E"), 0, 3))
        assertEquals(listOf("A", "E", "B", "C", "D"), moveQueueItem(listOf("A", "B", "C", "D", "E"), 4, 1))
        assertEquals(listOf("A", "B"), moveQueueItem(listOf("A", "B"), 1, 1))
        assertEquals(listOf("A", "B"), moveQueueItem(listOf("A", "B"), -1, 1))
    }

    @Test
    fun queueSwipeThresholdsAllowFastFlicksWithoutHalfScreenDrag() {
        // 400px card with 88px max cap -> 88px (~22%), well under halfway (200px).
        assertEquals(88f, queueSwipePositionalThresholdPx(totalDistancePx = 400f, maxThresholdPx = 88f), 0.001f)
        // Narrow card: 22% of 300px = 66px.
        assertEquals(66f, queueSwipePositionalThresholdPx(totalDistancePx = 300f, maxThresholdPx = 88f), 0.001f)
        // Fast flick covering 25px confirms cleanly; tiny 10px micro-jitter does not.
        assertTrue(queueSwipeShouldConfirm(slidPx = 25f, minFlickDistancePx = 18f))
        assertEquals(false, queueSwipeShouldConfirm(slidPx = 10f, minFlickDistancePx = 18f))
    }

    @Test
    fun isRowPlayedDuringDrag_darkensAndBrightensSurroundingRowsAroundActiveTrack() {
        // Active track starts at pos 1 and is dragged down to pos 3.
        // Row 0 stays above -> played (dimmed).
        assertTrue(isRowPlayedDuringDrag(rowPos = 0, isCurrentTrack = false, currentPos = 1, draggingActive = true, dragStart = 1, dragTarget = 3))
        // Rows 2 and 3 slide up above the dragged active track -> darken to played!
        assertTrue(isRowPlayedDuringDrag(rowPos = 2, isCurrentTrack = false, currentPos = 1, draggingActive = true, dragStart = 1, dragTarget = 3))
        assertTrue(isRowPlayedDuringDrag(rowPos = 3, isCurrentTrack = false, currentPos = 1, draggingActive = true, dragStart = 1, dragTarget = 3))
        // Row 4 remains below -> bright (not played).
        assertEquals(false, isRowPlayedDuringDrag(rowPos = 4, isCurrentTrack = false, currentPos = 1, draggingActive = true, dragStart = 1, dragTarget = 3))
        // Dragging active track from pos 3 UP to pos 1 -> rows 1 and 2 slide below it and brighten!
        assertEquals(false, isRowPlayedDuringDrag(rowPos = 1, isCurrentTrack = false, currentPos = 3, draggingActive = true, dragStart = 3, dragTarget = 1))
        assertEquals(false, isRowPlayedDuringDrag(rowPos = 2, isCurrentTrack = false, currentPos = 3, draggingActive = true, dragStart = 3, dragTarget = 1))
        // Row 0 stays above -> still dimmed.
        assertTrue(isRowPlayedDuringDrag(rowPos = 0, isCurrentTrack = false, currentPos = 3, draggingActive = true, dragStart = 3, dragTarget = 1))
        // Active track itself is never dimmed.
        assertEquals(false, isRowPlayedDuringDrag(rowPos = 1, isCurrentTrack = true, currentPos = 1, draggingActive = true, dragStart = 1, dragTarget = 3))
    }
}
