package com.comfort.app.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeLyricsAlignerTest {

    private fun captionPhrase(startMs: Long, text: String, stepMs: Long = 250L): List<YouTubeLyricsAligner.TimedWord> =
        text.split(" ").mapIndexed { index, word ->
            YouTubeLyricsAligner.TimedWord(timeMs = startMs + index * stepMs, word = word)
        }

    // --- extractVideoId ---

    @Test fun extractVideoId_supportsStandardWatchShortMusicShortsAndEmbedUrls() {
        assertEquals(
            "MUzRyuUbOhU",
            YouTubeLyricsAligner.extractVideoId("https://www.youtube.com/watch?v=MUzRyuUbOhU&list=PL123"),
        )
        assertEquals(
            "MUzRyuUbOhU",
            YouTubeLyricsAligner.extractVideoId("https://youtu.be/MUzRyuUbOhU?t=10"),
        )
        assertEquals(
            "SCjZUxmCK8g",
            YouTubeLyricsAligner.extractVideoId("https://music.youtube.com/watch?v=SCjZUxmCK8g"),
        )
        assertEquals(
            "MUzRyuUbOhU",
            YouTubeLyricsAligner.extractVideoId("https://www.youtube.com/shorts/MUzRyuUbOhU"),
        )
        assertEquals(
            "MUzRyuUbOhU",
            YouTubeLyricsAligner.extractVideoId("https://www.youtube.com/embed/MUzRyuUbOhU"),
        )
    }

    @Test fun extractVideoId_returnsNullForNonYouTubeOrBlankUrls() {
        assertNull(YouTubeLyricsAligner.extractVideoId("https://open.spotify.com/track/abc"))
        assertNull(YouTubeLyricsAligner.extractVideoId(""))
    }

    // --- normalizeToken ---

    @Test fun normalizeToken_normalizesArabicVariantsAndStripsTashkeel() {
        assertEquals(
            YouTubeLyricsAligner.normalizeToken("أَحْمَد"),
            YouTubeLyricsAligner.normalizeToken("احمد"),
        )
        assertEquals(
            YouTubeLyricsAligner.normalizeToken("إِلَى"),
            YouTubeLyricsAligner.normalizeToken("الي"),
        )
        assertEquals(
            YouTubeLyricsAligner.normalizeToken("آمَنَ"),
            YouTubeLyricsAligner.normalizeToken("امن"),
        )
        assertEquals(
            YouTubeLyricsAligner.normalizeToken("الحَيَاةِ"),
            YouTubeLyricsAligner.normalizeToken("الحياه"),
        )
    }

    // --- parseTimedTextWords ---

    @Test fun parseTimedTextWords_parsesSpanAndPlainParagraphsAndSkipsBrackets() {
        val xml = """
            <?xml version="1.0" encoding="utf-8" ?>
            <timedtext format="3">
              <body>
                <p t="500">[Music]</p>
                <p t="16760"><s t="0">I</s><s t="200"> don't</s><s t="450"> know</s></p>
                <p t="20000">[Applause]</p>
                <p t="76440">I'm stubborn and brittle</p>
              </body>
            </timedtext>
        """.trimIndent()

        val words = YouTubeLyricsAligner.parseTimedTextWords(xml)

        assertEquals(
            listOf(
                YouTubeLyricsAligner.TimedWord(16_760L, "I"),
                YouTubeLyricsAligner.TimedWord(16_960L, "don't"),
                YouTubeLyricsAligner.TimedWord(17_210L, "know"),
            ),
            words.take(3),
        )
        val plainWords = words.drop(3)
        assertEquals(listOf("I'm", "stubborn", "and", "brittle"), plainWords.map { it.word })
        assertEquals(76_440L, plainWords.first().timeMs)
        assertTrue(plainWords.zipWithNext().all { (a, b) -> b.timeMs >= a.timeMs })
        assertFalse(words.any { it.word.contains("Music", ignoreCase = true) })
        assertFalse(words.any { it.word.contains("Applause", ignoreCase = true) })
    }

    // --- estimateOffsetMs ---

    @Test fun estimateOffsetMs_realHabitsMvWithRepeatedChorusOutliers() {
        val lines = listOf(
            LyricLine(11_040L, "I don't know why I try anymore"),
            LyricLine(25_230L, "I don't know why I try anymore"),
            LyricLine(56_460L, "I don't know what to say or do"),
            LyricLine(70_640L, "I'm stubborn and brittle"),
            LyricLine(77_580L, "I'm growing up but"),
            LyricLine(113_220L, "I don't know what to say or do"),
        )
        // Includes repeated chorus phrases creating +108s and -8s outlier candidates
        // alongside consensus matches: +5720ms, +5800ms, +5600ms, +5940ms.
        val captions = buildList {
            addAll(captionPhrase(16_760L, "I don't know why I try anymore"))
            addAll(captionPhrase(76_440L, "I'm stubborn and brittle"))
            addAll(captionPhrase(83_180L, "I'm growing up but"))
            addAll(captionPhrase(119_160L, "I don't know what to say or do"))
        }

        val offsetMs = YouTubeLyricsAligner.estimateOffsetMs(lines, captions, fileDurationMs = 146_000L)

        assertTrue(
            "Expected consensus MV offset in 5500..6000ms, got ${offsetMs}ms",
            offsetMs in 5_500L..6_000L,
        )
    }

    @Test fun estimateOffsetMs_alreadySyncedReturnsZero() {
        val lines = listOf(
            LyricLine(10_000L, "Walking down the quiet street tonight"),
            LyricLine(20_000L, "Every single light is turning gold"),
            LyricLine(30_000L, "Holding onto memories we kept"),
            LyricLine(40_000L, "Never letting all the stories fade"),
        )
        val captions = buildList {
            addAll(captionPhrase(10_150L, "Walking down the quiet street tonight"))
            addAll(captionPhrase(19_800L, "Every single light is turning gold"))
            addAll(captionPhrase(30_100L, "Holding onto memories we kept"))
            addAll(captionPhrase(39_950L, "Never letting all the stories fade"))
        }

        val offsetMs = YouTubeLyricsAligner.estimateOffsetMs(lines, captions, fileDurationMs = 120_000L)

        assertEquals(0L, offsetMs)
    }

    @Test fun estimateOffsetMs_arabicUnicodeNormalization() {
        val lines = listOf(
            LyricLine(10_000L, "أَنَا إِلَى الحَيَاةِ قَادِمُ"),
            LyricLine(20_000L, "آمَنْتُ بِالسَّلَامِ وَالأَمَلِ"),
            LyricLine(30_000L, "أَيَّامُنَا تَمْضِي سَرِيعَةً"),
        )
        val captions = buildList {
            addAll(captionPhrase(14_500L, "انا الي الحياه قادم"))
            addAll(captionPhrase(24_550L, "امنت بالسلام والامل"))
            addAll(captionPhrase(34_450L, "ايامنا تمضي سريعه"))
        }

        val offsetMs = YouTubeLyricsAligner.estimateOffsetMs(lines, captions, fileDurationMs = 180_000L)

        assertTrue(
            "Expected Arabic consensus offset near +4500ms, got ${offsetMs}ms",
            offsetMs in 4_200L..4_800L,
        )
    }

    @Test fun estimateOffsetMs_singleCoincidentalMatchReturnsZero() {
        val lines = listOf(
            LyricLine(10_000L, "We stayed until the morning light"),
            LyricLine(20_000L, "Completely unrelated second verse here"),
            LyricLine(30_000L, "Completely unrelated third verse here"),
        )
        val captions = captionPhrase(15_000L, "We stayed until the morning light")

        val offsetMs = YouTubeLyricsAligner.estimateOffsetMs(lines, captions, fileDurationMs = 120_000L)

        assertEquals(0L, offsetMs)
    }

    // --- sponsorBlockIntroOffsetMs ---

    @Test fun sponsorBlockIntroOffsetMs_returnsIntroOffsetWhenFileHasHeadroom() {
        val json = """[{"segment":[0.0,6.2],"category":"music_offtopic"}]"""
        val lines = listOf(
            LyricLine(2_000L, "Intro line"),
            LyricLine(132_000L, "Final line"),
        )

        assertEquals(
            6_200L,
            YouTubeLyricsAligner.sponsorBlockIntroOffsetMs(json, lines, fileDurationMs = 146_000L),
        )
    }

    @Test fun sponsorBlockIntroOffsetMs_ignoresMidSongSegment() {
        val json = """[{"segment":[45.0,52.0],"category":"music_offtopic"}]"""
        val lines = listOf(
            LyricLine(2_000L, "Intro line"),
            LyricLine(132_000L, "Final line"),
        )

        assertEquals(
            0L,
            YouTubeLyricsAligner.sponsorBlockIntroOffsetMs(json, lines, fileDurationMs = 146_000L),
        )
    }

    @Test fun sponsorBlockIntroOffsetMs_ignoresStudioLengthFileWithoutHeadroom() {
        val json = """[{"segment":[0.0,6.2],"category":"music_offtopic"}]"""
        val lines = listOf(
            LyricLine(2_000L, "Intro line"),
            LyricLine(132_000L, "Final line"),
        )

        // 132_000 + 6_200 = 138_200 exceeds fileDurationMs (135_000), so intro shift is rejected.
        assertEquals(
            0L,
            YouTubeLyricsAligner.sponsorBlockIntroOffsetMs(json, lines, fileDurationMs = 135_000L),
        )
    }

    @Test fun sponsorBlockIntroOffsetMs_returnsZeroForEmptyOrInvalidJson() {
        val lines = listOf(LyricLine(2_000L, "Only line"))

        assertEquals(0L, YouTubeLyricsAligner.sponsorBlockIntroOffsetMs("[]", lines, 146_000L))
        assertEquals(0L, YouTubeLyricsAligner.sponsorBlockIntroOffsetMs("not-json", lines, 146_000L))
    }

    @Test fun sponsorBlockIntroOffsetMs_rejectsOffsetBeyondMaxBound() {
        val json = """[{"segment":[0.0,95.0],"category":"music_offtopic"}]"""
        val lines = listOf(LyricLine(2_000L, "Intro line"), LyricLine(100_000L, "Final line"))

        assertEquals(0L, YouTubeLyricsAligner.sponsorBlockIntroOffsetMs(json, lines, fileDurationMs = 240_000L))
    }

    // --- selectCaptionTrack ---

    @Test fun selectCaptionTrack_prefersMatchingLyricLanguageOverEnglish() {
        val tracks = listOf(
            YouTubeLyricsAligner.CaptionTrack("en", null, "https://example.com/en"),
            YouTubeLyricsAligner.CaptionTrack("es", null, "https://example.com/es"),
            YouTubeLyricsAligner.CaptionTrack("ja", null, "https://example.com/ja"),
        )
        val spanishLyrics = listOf(
            LyricLine(1_000L, "Quiero respirar tu cuello despacito con calma"),
            LyricLine(5_000L, "Que yo estoy aqui para ti cuando quieras bailar"),
            LyricLine(9_000L, "Pero sin prisa como siempre en el camino"),
        )
        val selected = YouTubeLyricsAligner.selectCaptionTrack(
            tracks = tracks,
            originalAudioLanguage = null,
            defaultCaptionTrackIndex = 0,
            lyricLines = spanishLyrics,
        )
        assertEquals("es", selected?.languageCode)
    }

    @Test fun selectCaptionTrack_prefersArabicAndJapaneseScriptsOverEnglish() {
        val arTracks = listOf(
            YouTubeLyricsAligner.CaptionTrack("en", null, "https://example.com/en"),
            YouTubeLyricsAligner.CaptionTrack("ar", "asr", "https://example.com/ar"),
        )
        val arLyrics = listOf(LyricLine(1_000L, "انا الي الحياه قادم امنت بالسلام والامل"))
        assertEquals(
            "ar",
            YouTubeLyricsAligner.selectCaptionTrack(arTracks, null, 0, arLyrics)?.languageCode,
        )

        val jaTracks = listOf(
            YouTubeLyricsAligner.CaptionTrack("en", null, "https://example.com/en"),
            YouTubeLyricsAligner.CaptionTrack("ja", "asr", "https://example.com/ja"),
        )
        val jaLyrics = listOf(LyricLine(1_000L, "君の声が聞こえる夜に"))
        assertEquals(
            "ja",
            YouTubeLyricsAligner.selectCaptionTrack(jaTracks, null, 0, jaLyrics)?.languageCode,
        )
    }

    @Test fun selectCaptionTrack_prefersOriginalAudioLanguageWhenNoLyricHint() {
        val tracks = listOf(
            YouTubeLyricsAligner.CaptionTrack("en", null, "https://example.com/en"),
            YouTubeLyricsAligner.CaptionTrack("ko", "asr", "https://example.com/ko-asr"),
            YouTubeLyricsAligner.CaptionTrack("ko", null, "https://example.com/ko"),
        )
        assertEquals(
            "https://example.com/ko",
            YouTubeLyricsAligner.selectCaptionTrack(tracks, "ko", 0, emptyList())?.baseUrl,
        )
    }

    // --- performance ---

    @Test fun estimateOffsetMs_longRepetitiveChorusIsFastAndAccurate() {
        val lines = (0 until 80).map { i ->
            val t = i * 2_000L + 1_000L
            val text = if (i % 4 == 0) "We are running through the night" else "Verse$i story unfolds number $i"
            LyricLine(t, text)
        }
        val captions = buildList {
            for (line in lines) {
                addAll(captionPhrase(line.timeMs + 4_200L, line.text))
            }
        }

        val started = System.nanoTime()
        val offset = YouTubeLyricsAligner.estimateOffsetMs(lines, captions, fileDurationMs = 180_000L)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L

        assertTrue("Expected offset near +4200ms, got ${offset}ms", offset in 3_900L..4_500L)
        assertTrue("Expected fast sliding-window alignment (< 500ms), took ${elapsedMs}ms", elapsedMs < 500L)
    }

    // --- shiftedBy ---

    @Test fun shiftedBy_positiveShiftUpdatesLineWordsSyllablesBackgroundAndAddsIntroGap() {
        val original = listOf(
            LyricLine(
                timeMs = 2_000L,
                text = "trying",
                sungUntilMs = 3_500L,
                words = listOf(
                    LyricWord(
                        startMs = 2_000L,
                        endMs = 3_500L,
                        text = "trying",
                        syllables = listOf(
                            LyricSyllable(2_000L, 2_500L, 0, 3),
                            LyricSyllable(2_500L, 3_500L, 3, 6),
                        ),
                    ),
                ),
                background = LyricLine(
                    timeMs = 2_800L,
                    text = "(ooh)",
                    sungUntilMs = 3_800L,
                    words = listOf(
                        LyricWord(
                            startMs = 2_800L,
                            endMs = 3_800L,
                            text = "(ooh)",
                            syllables = listOf(
                                LyricSyllable(2_800L, 3_200L, 0, 2),
                                LyricSyllable(3_200L, 3_800L, 2, 5),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val shifted = original.shiftedBy(5_760L)

        // First non-gap line is now at 7_760L >= MIN_GAP_MS (4_000L), so leading gap is added.
        assertEquals(2, shifted.size)
        assertEquals(LyricLine(0L, ""), shifted[0])

        val line = shifted[1]
        assertEquals(7_760L, line.timeMs)
        assertEquals(9_260L, line.sungUntilMs)
        assertEquals(7_760L, line.words[0].startMs)
        assertEquals(9_260L, line.words[0].endMs)
        assertEquals(
            listOf(
                LyricSyllable(7_760L, 8_260L, 0, 3),
                LyricSyllable(8_260L, 9_260L, 3, 6),
            ),
            line.words[0].syllables,
        )

        val bg = line.background!!
        assertEquals(8_560L, bg.timeMs)
        assertEquals(9_560L, bg.sungUntilMs)
        assertEquals(8_560L, bg.words[0].startMs)
        assertEquals(9_560L, bg.words[0].endMs)
        assertEquals(
            listOf(
                LyricSyllable(8_560L, 8_960L, 0, 2),
                LyricSyllable(8_960L, 9_560L, 2, 5),
            ),
            bg.words[0].syllables,
        )
    }

    @Test fun shiftedBy_negativeShiftClampsToZero() {
        val original = listOf(
            LyricLine(
                timeMs = 1_000L,
                text = "Habits",
                sungUntilMs = 2_000L,
                words = listOf(
                    LyricWord(
                        startMs = 1_000L,
                        endMs = 2_000L,
                        text = "Habits",
                        syllables = listOf(
                            LyricSyllable(1_000L, 1_500L, 0, 3),
                            LyricSyllable(1_500L, 2_000L, 3, 6),
                        ),
                    ),
                ),
                background = LyricLine(
                    timeMs = 1_200L,
                    text = "(ah)",
                    sungUntilMs = 2_200L,
                    words = listOf(LyricWord(1_200L, 2_200L, "(ah)")),
                ),
            ),
        )

        val shifted = original.shiftedBy(-3_000L)

        assertEquals(1, shifted.size)
        val line = shifted[0]
        assertEquals(0L, line.timeMs)
        assertEquals(0L, line.sungUntilMs)
        assertEquals(0L, line.words[0].startMs)
        assertEquals(0L, line.words[0].endMs)
        assertEquals(
            listOf(
                LyricSyllable(0L, 0L, 0, 3),
                LyricSyllable(0L, 0L, 3, 6),
            ),
            line.words[0].syllables,
        )
        val bg = requireNotNull(line.background)
        assertEquals(0L, bg.timeMs)
        assertEquals(0L, bg.sungUntilMs)
        assertEquals(0L, bg.words[0].startMs)
        assertEquals(0L, bg.words[0].endMs)
    }

    @Test fun shiftedBy_zeroOffsetReturnsUnchanged() {
        val original = listOf(
            LyricLine(timeMs = 1_000L, text = "First"),
            LyricLine(timeMs = 5_000L, text = "Second"),
        )

        assertEquals(original, original.shiftedBy(0L))
    }

    @Test fun shiftedBy_preservesExistingLeadingIntroGapWithoutDuplicating() {
        val original = listOf(
            LyricLine(0L, ""),
            LyricLine(timeMs = 5_000L, text = "After intro"),
        )

        val shifted = original.shiftedBy(3_000L)

        assertEquals(
            listOf(
                LyricLine(0L, ""),
                LyricLine(timeMs = 8_000L, text = "After intro"),
            ),
            shifted,
        )
    }
}
