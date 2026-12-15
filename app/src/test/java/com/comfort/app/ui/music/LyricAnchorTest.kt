package com.comfort.app.ui.music

import org.junit.Assert.assertEquals
import com.comfort.app.music.lyrics.LyricLine
import com.comfort.app.music.lyrics.LyricWord
import org.junit.Test

/** anchorShift: how far past the top of the line being sung the lyrics scroll, so the line sung
 * with it is in view too. */
class LyricAnchorTest {
    @Test fun oneLine() = assertEquals(0, anchorShift(listOf(4), mapOf(4 to 300), 100))

    @Test fun bothFit() = assertEquals(0, anchorShift(listOf(3, 4), mapOf(3 to 200, 4 to 100), 500))

    @Test fun aLongLineRunningOnScrollsJustEnoughForTheNext() =
        // The mini lyrics: a long line (300) and the next (60) in 200: 160 of the long line goes up.
        assertEquals(160, anchorShift(listOf(3, 4), mapOf(3 to 300, 4 to 60), 200))

    @Test fun neverPastTheLastLinesTop() =
        assertEquals(300, anchorShift(listOf(3, 4), mapOf(3 to 300, 4 to 400), 200))

    @Test fun rowsBetweenCount() =
        assertEquals(20, anchorShift(listOf(2, 4), mapOf(2 to 100, 3 to 60, 4 to 60), 200))

    @Test fun unknownHeights() = assertEquals(0, anchorShift(listOf(3, 4), mapOf(4 to 60), 100))

    // "aaaa bbbb cccc" sung a word a second.
    private val line = LyricLine(0, "aaaa bbbb cccc", listOf(LyricWord(0, 1000, "aaaa"), LyricWord(1000, 2000, "bbbb"), LyricWord(2000, 3000, "cccc")))

    @Test fun sungOffsetIsTheWordsEnd() {
        assertEquals(3, sungCharOffset(line, 500))
        assertEquals(8, sungCharOffset(line, 1500))
        assertEquals(13, sungCharOffset(line, 2500))
    }

    @Test fun notStarted() = assertEquals(null, sungCharOffset(line.copy(timeMs = 0), -1))

    // Rows after the first start at 100 and 200.
    @Test fun firstRowBeingSungNoShift() = assertEquals(0, shiftToRow(150, listOf(100, 200), 0))
    @Test fun upToTheRowBeingSung() = assertEquals(100, shiftToRow(150, listOf(100, 200), 1))
    @Test fun aWholeRowAtOrPastWhatsNeeded() = assertEquals(200, shiftToRow(150, listOf(100, 200), 2))
    @Test fun aRowIsEnough() = assertEquals(100, shiftToRow(60, listOf(100, 200), 2))
    @Test fun nothingNeeded() = assertEquals(0, shiftToRow(0, listOf(100, 200), 2))
}
