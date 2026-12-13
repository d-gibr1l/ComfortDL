package com.comfort.app.util

import com.comfort.app.data.VideoQuality
import com.comfort.app.util.BackgroundBrowserExtractor.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A carousel video's version, as the quality setting asks (BackgroundBrowserExtractor.pickVersion). */
class InstagramVersionPickTest {
    // Portrait, as Instagram's are: the short side is the width.
    private val versions = listOf(
        Version("u480", 480, 852),
        Version("u1080", 1080, 1920),
        Version("u720", 720, 1280),
    )

    private fun pick(q: VideoQuality) = BackgroundBrowserExtractor.pickVersion(versions, q)?.url

    @Test fun bestTakesTheLargest() = assertEquals("u1080", pick(VideoQuality.BEST))

    @Test fun capTakesTheLargestUnderIt() {
        assertEquals("u720", pick(VideoQuality.P720))
        assertEquals("u1080", pick(VideoQuality.P2160))
        assertEquals("u480", pick(VideoQuality.P480))
    }

    @Test fun nothingUnderTheCapTakesTheSmallest() = assertEquals("u480", pick(VideoQuality.P360))

    @Test fun lowestTakesTheSmallest() = assertEquals("u480", pick(VideoQuality.LOWEST))

    @Test fun unknownSizesStillPick() {
        val noSizes = listOf(Version("a", 0, 0), Version("b", 640, 0))
        assertEquals("b", BackgroundBrowserExtractor.pickVersion(noSizes, VideoQuality.P720)?.url)
    }

    @Test fun noneIsNull() = assertNull(BackgroundBrowserExtractor.pickVersion(emptyList(), VideoQuality.BEST))
}
