package com.comfort.app.ui.music

import com.comfort.app.music.Lyrics
import com.comfort.app.music.lyrics.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM unit tests for [LyricsPanelMath] and [NowPlayingComponents] pure helpers. */
class LyricsPanelMathTest {

    @Test fun rtlAndAlignmentDetection() {
        assertFalse(isRtl("Hello world"))
        assertTrue(isRtl("مرحبا بالعالم"))
        assertTrue(isRtl("שלום עולם"))
        assertFalse(alignsRight("Hello", alignEnd = true, laneLocked = false))
        assertTrue(alignsRight("Hello", alignEnd = true, laneLocked = true))
        assertTrue(alignsRight("שלום", alignEnd = false, laneLocked = false))
    }

    @Test fun breathingDotsAndSmoothStep() {
        assertEquals(0f, smoothStep(-1f), 1e-6f)
        assertEquals(0.5f, smoothStep(0.5f), 1e-6f)
        assertEquals(1f, smoothStep(2f), 1e-6f)

        assertEquals(0f, breathingGrey(elapsedMs = 0L, spanMs = 3_000L), 1e-6f)
        assertEquals(1f, breathingGrey(elapsedMs = 3_000L, spanMs = 3_000L), 1e-6f)
        assertEquals(1f, breathingCalm(elapsedMs = 0L, spanMs = 3_000L), 1e-6f)
        assertEquals(0f, breathingCalm(elapsedMs = 3_000L, spanMs = 3_000L), 1e-6f)

        assertEquals(1f to 1f, breathingDot(0, elapsedMs = 0L, spanMs = 0L))
        val (d0, _) = breathingDot(0, elapsedMs = 1_000L, spanMs = 3_000L)
        val (d2, _) = breathingDot(2, elapsedMs = 1_000L, spanMs = 3_000L)
        assertTrue(d0 > d2)
    }

    @Test fun lineLookupAndOverlapFocus() {
        val lines = listOf(
            LyricLine(timeMs = 1_000L, text = "First", sungUntilMs = 5_000L),
            LyricLine(timeMs = 3_000L, text = "Overlap", sungUntilMs = 6_000L),
            LyricLine(timeMs = 7_000L, text = "Later", sungUntilMs = 9_000L),
        )
        assertEquals(-1, lastLineAtOrBefore(lines, 500L))
        assertEquals(0, lastLineAtOrBefore(lines, 1_000L))
        assertEquals(1, lastLineAtOrBefore(lines, 4_000L))
        assertEquals(2, lastLineAtOrBefore(lines, 10_000L))

        assertEquals(listOf(0, 1), activeLyricRows(lines, 4_000L))
        assertEquals(listOf(2), activeLyricRows(lines, 7_500L))
        assertEquals(500L, scrollLead(lines, 3_500L))
    }

    @Test fun panelLines_buildsIntroGapAndStripsMusicGlyphs() {
        val lrc = Lyrics(
            lines = listOf(
                Lyrics.Line(10_000L, "Hello"),
                Lyrics.Line(12_000L, "♪"),
            ),
            plain = null,
        )
        val panel = lrc.panelLines()
        assertEquals(3, panel.size)
        assertEquals(0L, panel[0].timeMs)
        assertEquals("", panel[0].text)
        assertEquals("Hello", panel[1].text)
        assertEquals("", panel[2].text)
    }

    @Test fun formatTimeAndPreviewBarVisibility() {
        assertEquals("0:00", formatTime(-500L))
        assertEquals("0:05", formatTime(5_000L))
        assertEquals("3:42", formatTime(222_000L))
        assertEquals("1:02:03", formatTime(3_723_000L))

        assertTrue(shouldShowLyricsPreviewBar(true, false, true, false, false, false, false))
        assertFalse(shouldShowLyricsPreviewBar(true, true, true, false, true, false, true))
        assertFalse(shouldShowLyricsPreviewBar(true, false, false, false, true, false, true))
        assertTrue(shouldShowLyricsPreviewBar(false, false, true, false, true, true, true))
        assertFalse(shouldShowLyricsPreviewBar(false, false, true, false, true, false, true))
    }
}
