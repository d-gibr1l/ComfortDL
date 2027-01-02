package com.comfort.app.util

import com.comfort.app.data.VideoQuality
import com.comfort.app.data.VideoSiteRouter
import com.comfort.app.util.BackgroundBrowserExtractor.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A carousel video's version, as the quality setting asks (BackgroundBrowserExtractor.pickVersion),
 * plus URL classification and high-tier ABR settle rules. */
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

    @Test fun audioOnlyTakesTheSmallest() = assertEquals("u480", pick(VideoQuality.AUDIO_ONLY))

    @Test fun unknownSizesStillPick() {
        val noSizes = listOf(Version("a", 0, 0), Version("b", 640, 0))
        assertEquals("b", BackgroundBrowserExtractor.pickVersion(noSizes, VideoQuality.P720)?.url)
    }

    @Test fun noneIsNull() = assertNull(BackgroundBrowserExtractor.pickVersion(emptyList(), VideoQuality.BEST))

    @Test fun postCodeAndVideoOnlyUrls() {
        assertEquals("C8abc123", BackgroundBrowserExtractor.postCode("https://www.instagram.com/p/C8abc123/c/99999/"))
        assertEquals("C8abc123", BackgroundBrowserExtractor.postCode("https://www.instagram.com/user.name/p/C8abc123/embed/"))
        assertEquals("D9xyz789", BackgroundBrowserExtractor.postCode("https://www.instagram.com/reels/D9xyz789/?igsh=1"))
        assertNull(BackgroundBrowserExtractor.postCode("https://www.instagram.com/share/reel/TOKEN123/"))
        assertNull(BackgroundBrowserExtractor.postCode("https://www.instagram.com/reels/audio/123456789/"))

        assertEquals("https://www.instagram.com/reel/D9xyz789/", BackgroundBrowserExtractor.postPage("https://www.instagram.com/reels/D9xyz789/"))
        assertEquals("https://www.instagram.com/reels/audio/123456789/", BackgroundBrowserExtractor.postPage("https://www.instagram.com/reels/audio/123456789/"))
        assertEquals("https://www.instagram.com/share/reel/TOKEN123/", BackgroundBrowserExtractor.postPage("https://www.instagram.com/share/reel/TOKEN123/"))

        assertTrue(BackgroundBrowserExtractor.isVideoOnlyUrl("https://www.instagram.com/reel/D9xyz789/"))
        assertTrue(BackgroundBrowserExtractor.isVideoOnlyUrl("https://www.instagram.com/tv/D9xyz789/"))
        assertFalse(BackgroundBrowserExtractor.isVideoOnlyUrl("https://www.instagram.com/p/C8abc123/"))
        assertFalse(BackgroundBrowserExtractor.isVideoOnlyUrl("https://www.instagram.com/reels/audio/123456789/"))
        assertFalse(BackgroundBrowserExtractor.isVideoOnlyUrl("https://www.instagram.com/share/reel/TOKEN123/"))

        assertFalse(VideoSiteRouter.isInstagramPost("https://www.instagram.com/reels/audio/123456789/"))
        assertFalse(VideoSiteRouter.isInstagramReel("https://www.instagram.com/reels/audio/123456789/"))
        assertTrue(VideoSiteRouter.isInstagramPost("https://www.instagram.com/reel/D9xyz789/"))
        assertTrue(VideoSiteRouter.isInstagramPost("https://www.instagram.com/share/reel/TOKEN123/"))
    }

    @Test fun highTierDistinguishesLowBitrateFromHighTags() {
        assertFalse(BackgroundBrowserExtractor.isHighTierVideo(efgBitrate = 250_000, rank = 250_000))
        assertFalse(BackgroundBrowserExtractor.isHighTierVideo(efgBitrate = 900_000, rank = 900_000))
        assertTrue(BackgroundBrowserExtractor.isHighTierVideo(efgBitrate = 1_500_000, rank = 1_500_000))
        assertFalse(BackgroundBrowserExtractor.isHighTierVideo(efgBitrate = 0, rank = 36_000))
        assertTrue(BackgroundBrowserExtractor.isHighTierVideo(efgBitrate = 0, rank = 108_000))
    }

    @Test fun storyAndHighlightUrlClassification() {
        val userStory = "https://www.instagram.com/stories/natashapandda/"
        val singleStory = "https://www.instagram.com/stories/natashapandda/4015891499522208385/?igsh=abc"
        val highlight = "https://www.instagram.com/stories/highlights/1801234567890/"
        val highlightItem = "https://www.instagram.com/stories/highlights/1801234567890/3999888777/"
        val badHighlight = "https://www.instagram.com/stories/highlights/"
        val reserved = "https://www.instagram.com/stories/accounts/"
        val otherSite = "https://example.com/stories/natashapandda/4015891499522208385/"

        assertTrue(VideoSiteRouter.isInstagramStory(userStory))
        assertTrue(VideoSiteRouter.isInstagramStory(singleStory))
        assertTrue(VideoSiteRouter.isInstagramStory(highlight))
        assertTrue(VideoSiteRouter.isInstagramStory(highlightItem))
        assertFalse(VideoSiteRouter.isInstagramStory(badHighlight))
        assertFalse(VideoSiteRouter.isInstagramStory(reserved))
        assertFalse(VideoSiteRouter.isInstagramStory(otherSite))
        assertFalse(VideoSiteRouter.isInstagramStory("https://www.instagram.com/reel/D9xyz789/"))

        assertTrue(VideoSiteRouter.isInstagramBrowserExtractable(userStory))
        assertTrue(VideoSiteRouter.isInstagramBrowserExtractable(highlight))
        assertTrue(VideoSiteRouter.isInstagramBrowserExtractable("https://www.instagram.com/p/C8abc123/"))
        assertFalse(VideoSiteRouter.isInstagramBrowserExtractable("https://www.instagram.com/natashapandda/"))

        assertEquals(
            BackgroundBrowserExtractor.StoryTarget(username = "natashapandda", itemPk = null, highlightId = null),
            BackgroundBrowserExtractor.storyTarget(userStory),
        )
        assertEquals(
            BackgroundBrowserExtractor.StoryTarget(username = "natashapandda", itemPk = "4015891499522208385", highlightId = null),
            BackgroundBrowserExtractor.storyTarget(singleStory),
        )
        assertEquals(
            BackgroundBrowserExtractor.StoryTarget(username = null, itemPk = null, highlightId = "1801234567890"),
            BackgroundBrowserExtractor.storyTarget(highlight),
        )
        assertEquals(
            BackgroundBrowserExtractor.StoryTarget(username = null, itemPk = "3999888777", highlightId = "1801234567890"),
            BackgroundBrowserExtractor.storyTarget(highlightItem),
        )
        assertNull(BackgroundBrowserExtractor.storyTarget(badHighlight))
        assertNull(BackgroundBrowserExtractor.storyTarget(reserved))
        assertNull(BackgroundBrowserExtractor.storyTarget(otherSite))
    }

    @Test fun sessionCookieDetection() {
        assertTrue(BackgroundBrowserExtractor.hasSessionCookie("csrftoken=abc; sessionid=12345%3Axyz; ds_user_id=99"))
        assertTrue(BackgroundBrowserExtractor.hasSessionCookie("sessionid=12345"))
        assertFalse(BackgroundBrowserExtractor.hasSessionCookie("csrftoken=abc; sessionid=; ds_user_id=99"))
        assertFalse(BackgroundBrowserExtractor.hasSessionCookie("csrftoken=abc; mid=xyz"))
        assertFalse(BackgroundBrowserExtractor.hasSessionCookie(""))
        assertFalse(BackgroundBrowserExtractor.hasSessionCookie(null))
    }

    @Test fun storyVideoVersionsWithoutDimensionsStillPick() {
        val storyVersions = listOf(Version("https://cdn.example/type101.mp4", 0, 0), Version("https://cdn.example/type102.mp4", 0, 0))
        assertEquals("https://cdn.example/type101.mp4", BackgroundBrowserExtractor.pickVersion(storyVersions, VideoQuality.BEST)?.url)
        assertEquals("https://cdn.example/type101.mp4", BackgroundBrowserExtractor.pickVersion(storyVersions, VideoQuality.P720)?.url)
        assertEquals("https://cdn.example/type101.mp4", BackgroundBrowserExtractor.pickVersion(storyVersions, VideoQuality.LOWEST)?.url)
    }

    @Test fun instagramHostAndCdnHelpers() {
        assertTrue(VideoSiteRouter.isInstagramHostName("instagram.com"))
        assertTrue(VideoSiteRouter.isInstagramHostName("www.INSTAGRAM.com"))
        assertFalse(VideoSiteRouter.isInstagramHostName("notinstagram.com"))

        assertTrue(VideoSiteRouter.isInstagramCdnHostName("scontent.cdninstagram.com"))
        assertTrue(VideoSiteRouter.isInstagramCdnHostName("instagram.fsgn5-1.fna.fbcdn.net"))
        assertFalse(VideoSiteRouter.isInstagramCdnHostName("evilcdninstagram.com"))
        assertFalse(VideoSiteRouter.isInstagramCdnHostName("evilfbcdn.net"))
    }
}
