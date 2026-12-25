package com.comfort.app.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcWriterTest {

    private val inlineStampRegex = Regex("""<\d{2}:\d{2}\.\d{2}>""")

    @Test fun defaultToLrcTextPreservesWordAndDuetTags() {
        val lines = listOf(
            LyricLine(
                timeMs = 2_270L,
                text = "Habits trying",
                words = listOf(
                    LyricWord(2_270L, 2_900L, "Habits"),
                    LyricWord(
                        startMs = 3_050L,
                        endMs = 3_800L,
                        text = "trying",
                        syllables = listOf(
                            LyricSyllable(startMs = 3_050L, endMs = 3_400L, startChar = 0, endChar = 3),
                            LyricSyllable(startMs = 3_400L, endMs = 3_800L, startChar = 3, endChar = 6),
                        ),
                    ),
                ),
            ),
            LyricLine(
                timeMs = 6_640L,
                text = "Lovers admit",
                alignment = LyricAlignment.End,
                words = listOf(
                    LyricWord(6_640L, 7_200L, "Lovers"),
                    LyricWord(7_500L, 8_100L, "admit"),
                ),
            ),
        )

        val lrc = lines.toLrcText()

        assertTrue("Default toLrcText() should keep inline word stamps:\n$lrc", inlineStampRegex.containsMatchIn(lrc))
        assertTrue("Default toLrcText() should keep <R> duet marker:\n$lrc", "<R>" in lrc)
    }

    @Test fun wordAndSyllableSyncedLinesWriteCleanLineSyncedLrcWhenEnhancedFalse() {
        val lines = listOf(
            LyricLine(
                timeMs = 2_270L,
                text = "Habits I'm trying to kick, can't get over it",
                words = listOf(
                    LyricWord(2_270L, 2_900L, "Habits"),
                    LyricWord(3_050L, 3_350L, "I'm"),
                    LyricWord(
                        startMs = 3_390L,
                        endMs = 3_800L,
                        text = "trying",
                        syllables = listOf(
                            LyricSyllable(startMs = 3_390L, endMs = 3_430L, startChar = 0, endChar = 3),
                            LyricSyllable(startMs = 3_430L, endMs = 3_800L, startChar = 3, endChar = 6),
                        ),
                    ),
                    LyricWord(3_850L, 4_000L, "to"),
                    LyricWord(4_050L, 4_400L, "kick,"),
                    LyricWord(4_500L, 4_900L, "can't"),
                    LyricWord(4_950L, 5_200L, "get"),
                    LyricWord(5_250L, 5_700L, "over"),
                    LyricWord(5_750L, 6_200L, "it"),
                ),
            ),
            LyricLine(
                timeMs = 6_640L,
                text = "Lovers I hate to admit are the ghost of it",
                alignment = LyricAlignment.End,
                words = listOf(
                    LyricWord(6_640L, 7_200L, "Lovers"),
                    LyricWord(7_250L, 7_450L, "I"),
                    LyricWord(7_500L, 7_900L, "hate"),
                    LyricWord(7_950L, 8_200L, "to"),
                    LyricWord(
                        startMs = 8_490L,
                        endMs = 9_100L,
                        text = "admit",
                        syllables = listOf(
                            LyricSyllable(startMs = 8_490L, endMs = 8_750L, startChar = 0, endChar = 2),
                            LyricSyllable(startMs = 8_750L, endMs = 9_100L, startChar = 2, endChar = 5),
                        ),
                    ),
                    LyricWord(9_150L, 9_350L, "are"),
                    LyricWord(9_400L, 9_600L, "the"),
                    LyricWord(9_650L, 10_100L, "ghost"),
                    LyricWord(10_150L, 10_400L, "of"),
                    LyricWord(10_450L, 10_800L, "it"),
                ),
            ),
            LyricLine(
                timeMs = 11_000L,
                text = "Say it again",
                words = listOf(
                    LyricWord(11_000L, 11_400L, "Say"),
                    LyricWord(11_450L, 11_700L, "it"),
                    LyricWord(11_750L, 12_300L, "again"),
                ),
                background = LyricLine(
                    timeMs = 12_000L,
                    text = "(ooh yeah)",
                    alignment = LyricAlignment.End,
                    words = listOf(
                        LyricWord(12_000L, 12_500L, "(ooh"),
                        LyricWord(12_550L, 13_000L, "yeah)"),
                    ),
                ),
            ),
        )

        val lrc = lines.toLrcText(enhanced = false)

        assertEquals(
            """
            [00:02.27]Habits I'm trying to kick, can't get over it
            [00:06.64]Lovers I hate to admit are the ghost of it
            [00:11.00]Say it again (ooh yeah)
            """.trimIndent(),
            lrc,
        )
        assertFalse("Unexpected word/syllable timestamp in LRC:\n$lrc", inlineStampRegex.containsMatchIn(lrc))
        assertFalse("Unexpected <R> duet marker in LRC:\n$lrc", "<R>" in lrc)
    }

    @Test fun plainUntimedLinesHaveNoStamps() {
        val lines = listOf(
            LyricLine(timeMs = 0L, text = "First line"),
            LyricLine(
                timeMs = 0L,
                text = "Second line",
                background = LyricLine(timeMs = 0L, text = "(echo)"),
            ),
        )

        assertEquals("First line\nSecond line (echo)", lines.toLrcText())
    }

    @Test fun emptyListReturnsEmptyString() {
        assertEquals("", emptyList<LyricLine>().toLrcText())
    }

    @Test fun instrumentalGapKeepsBareLineStamp() {
        val lines = listOf(
            LyricLine(timeMs = 2_270L, text = "Habits", words = listOf(LyricWord(2_270L, 2_900L, "Habits"))),
            LyricLine(timeMs = 14_330L, text = ""),
        )

        assertEquals("[00:02.27]Habits\n[00:14.33]", lines.toLrcText(enhanced = false))
    }
}
