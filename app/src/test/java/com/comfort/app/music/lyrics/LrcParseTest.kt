package com.comfort.app.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Test

class LrcParseTest {

    private fun sung(lrc: String) = LrcLib.parseLrc(lrc).filterNot { it.isGap }

    @Test fun aLineWithSeveralTimesIsShownAtEach() {
        val lines = sung(
            """
            [00:01.00]<00:01.00>verse <00:02.00>one<00:03.00>
            [00:05.00][00:20.00]<00:05.00>chorus <00:06.00>line<00:07.00>
            """.trimIndent(),
        )
        assertEquals(listOf(1_000L, 5_000L, 20_000L), lines.map { it.timeMs })
        assertEquals(listOf("verse one", "chorus line", "chorus line"), lines.map { it.text })
        // The repeat's words are timed from its own start, not the first time's.
        assertEquals(listOf(20_000L, 21_000L), lines[2].words.map { it.startMs })
        assertEquals(listOf(5_000L, 6_000L), lines[1].words.map { it.startMs })
    }

    @Test fun timesWithoutAFractionAreRead() {
        val lines = sung("[01:02]first\n[01:04.5]second\n[1:06.25]third")
        assertEquals(listOf(62_000L, 64_500L, 66_250L), lines.map { it.timeMs })
    }
}
