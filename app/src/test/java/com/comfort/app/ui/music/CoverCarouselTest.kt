package com.comfort.app.ui.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverCarouselTest {

    @Test
    fun adjacentInOrder_middleOfQueueReturnsPrevAndNext() {
        val queue = listOf(0 to "a", 1 to "b", 2 to "c")
        val (prev, next) = adjacentInOrder(queue, currentIndex = 1, hasPrevious = true, hasNext = true, wrap = false)
        assertEquals("a", prev)
        assertEquals("c", next)
    }

    @Test
    fun adjacentInOrder_honorsShuffledPlayOrder() {
        // Shuffled play order: c (idx 2) -> a (idx 0) -> b (idx 1)
        val queue = listOf(2 to "c", 0 to "a", 1 to "b")
        val (prev, next) = adjacentInOrder(queue, currentIndex = 0, hasPrevious = true, hasNext = true, wrap = false)
        assertEquals("c", prev)
        assertEquals("b", next)
    }

    @Test
    fun adjacentInOrder_wrapsAroundWhenRepeatAll() {
        val queue = listOf(0 to "a", 1 to "b")
        val (prevWrap, nextWrap) = adjacentInOrder(queue, currentIndex = 0, hasPrevious = true, hasNext = true, wrap = true)
        assertEquals("b", prevWrap)
        assertEquals("b", nextWrap)

        val (prevOff, nextOff) = adjacentInOrder(queue, currentIndex = 0, hasPrevious = false, hasNext = true, wrap = false)
        assertNull(prevOff)
        assertEquals("b", nextOff)
    }

    @Test
    fun coverCardDepth_peaksAtCenterAndSoftensSideways() {
        assertEquals(1f, coverCardScale(0f), 0.0001f)
        assertEquals(0.92f, coverCardScale(1f), 0.0001f)
        assertEquals(0.92f, coverCardScale(-1f), 0.0001f)

        assertEquals(1f, coverCardShadowFactor(0f), 0.0001f)
        assertTrue(coverCardShadowFactor(1f) < coverCardShadowFactor(0f))
        assertTrue(coverCardShadowFactor(1f) >= 0.25f)
    }

    @Test
    fun coverCarouselStepPx_keepsNeighborsCompletelyOffscreenAtRest() {
        val viewportWidth = 412f
        val gap = 20f
        val edgeMargin = 12f
        // Check both a full-width portrait cover and one shortened by lyrics, both playing and paused.
        for (side in listOf(364f, 310f, 240f)) {
            val step = coverCarouselStepPx(viewportWidth, side, gap, edgeMargin)
            for (coverScale in listOf(1f, 0.9f)) {
                val neighborInnerEdgeFromCenter = step - (side / 2f) * coverScale * coverCardScale(1f)
                assertTrue(
                    "Neighbor peeks onto screen for side=$side coverScale=$coverScale",
                    neighborInnerEdgeFromCenter > viewportWidth / 2f + edgeMargin,
                )
            }
        }
        // In landscape where maxWidth == side, keeps at least side + gap.
        assertEquals(320f, coverCarouselStepPx(300f, 300f, gap, edgeMargin), 0.001f)
    }

    @Test
    fun shouldShowLyricsPreviewBar_holdsOpenWhileNextSongLyricsLoad() {
        // Switching from a song with synced lyrics to the next song: keep the bar open while
        // local/cached lyrics are loading so the cover above never collapses and snaps back.
        assertTrue(
            shouldShowLyricsPreviewBar(
                hasSyncedLyrics = false,
                lyricsShown = false,
                lyricLineEnabled = true,
                linesHidden = false,
                wasOpen = true,
                lyricsLoading = true,
                hasHeldLyrics = true,
            ),
        )
        // Once local/cached check completes with no synced lyrics, collapse smoothly.
        assertEquals(
            false,
            shouldShowLyricsPreviewBar(
                hasSyncedLyrics = false,
                lyricsShown = false,
                lyricLineEnabled = true,
                linesHidden = false,
                wasOpen = true,
                lyricsLoading = false,
                hasHeldLyrics = true,
            ),
        )
        // Respects user hiding lyric lines or opening full lyrics view immediately.
        assertEquals(
            false,
            shouldShowLyricsPreviewBar(
                hasSyncedLyrics = true,
                lyricsShown = true,
                lyricLineEnabled = true,
                linesHidden = false,
                wasOpen = true,
                lyricsLoading = true,
                hasHeldLyrics = true,
            ),
        )
        assertEquals(
            false,
            shouldShowLyricsPreviewBar(
                hasSyncedLyrics = false,
                lyricsShown = false,
                lyricLineEnabled = true,
                linesHidden = true,
                wasOpen = true,
                lyricsLoading = true,
                hasHeldLyrics = true,
            ),
        )
    }

    @Test
    fun seekBarFraction_zeroWhenDurationNotReady() {
        // Switching songs temporarily reports duration = 0 while previous position is still > 0.
        assertEquals(0f, seekBarFraction(position = 45_000L, duration = 0L), 0.0001f)
        assertEquals(0f, seekBarFraction(position = 45_000L, duration = -1L), 0.0001f)
        assertEquals(0.25f, seekBarFraction(position = 45_000L, duration = 180_000L), 0.0001f)
        assertEquals(1f, seekBarFraction(position = 200_000L, duration = 180_000L), 0.0001f)
    }
}
