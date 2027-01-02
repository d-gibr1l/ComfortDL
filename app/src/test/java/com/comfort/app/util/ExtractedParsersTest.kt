package com.comfort.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM unit tests for [ListingParsers], [InstagramMediaParser], and [MediaSnifferClassifier]. */
class ExtractedParsersTest {

    @Test fun sanitizeErrorMessage_handlesBlankMarkupAndLongErrors() {
        assertNull(ListingParsers.sanitizeErrorMessage("   "))
        assertEquals("Rate limited", ListingParsers.sanitizeErrorMessage("  Rate limited  "))

        val htmlSanitized = ListingParsers.sanitizeErrorMessage("<html><body>403 Forbidden</body></html>")
        assertNotNull(htmlSanitized)
        assertFalse(htmlSanitized!!.contains("<html>"))

        val cssSanitized = ListingParsers.sanitizeErrorMessage(":root { --color-bg: #fff; }")
        assertNotNull(cssSanitized)
        assertFalse(cssSanitized!!.contains("--color-bg"))

        val longMsg = "x".repeat(500)
        val truncated = ListingParsers.sanitizeErrorMessage(longMsg)!!
        assertEquals(401, truncated.length)
        assertTrue(truncated.endsWith("…"))
    }

    @Test fun browserListing_mapsSingleAndCarouselMedia() {
        val single = BackgroundBrowserExtractor.ExtractedMedia(
            primaryUrl = "https://cdn.example/video.mp4",
            isVideo = true,
            pageTitle = "Clip title",
            uploader = "alice",
            referer = "https://www.instagram.com/p/ABC/",
            userAgent = "TestUA/1.0",
            coverUrl = "https://cdn.example/thumb.jpg",
            durationMs = 12_500L,
        )
        val singleResult = ListingParsers.browserListing(single)
        assertEquals(1, singleResult.items.size)
        val item = singleResult.items[0]
        assertEquals(1, item.num)
        assertEquals("1.mp4", item.filename)
        assertEquals("https://cdn.example/thumb.jpg", item.url)
        assertEquals(listOf("https://cdn.example/video.mp4"), item.streamUrls)
        assertEquals("Clip title", item.title)
        assertEquals("alice", item.uploader)
        assertEquals(12_500L, item.durationMs)

        val carousel = BackgroundBrowserExtractor.ExtractedMedia(
            primaryUrl = "https://cdn.example/1.jpg",
            isVideo = false,
            referer = "https://www.instagram.com/p/DEF/",
            userAgent = "TestUA/1.0",
            carouselSlides = listOf(
                BackgroundBrowserExtractor.Slide("https://cdn.example/1.jpg", isVideo = false, thumb = "https://cdn.example/t1.jpg"),
                BackgroundBrowserExtractor.Slide("https://cdn.example/2.mp4", isVideo = true, thumb = "https://cdn.example/t2.jpg", durationMs = 5_000L),
            ),
        )
        val carouselResult = ListingParsers.browserListing(carousel)
        assertEquals(2, carouselResult.items.size)
        assertEquals(listOf("1.jpg", "2.mp4"), carouselResult.items.map { it.filename })
        assertEquals(emptyList<String>(), carouselResult.items[0].streamUrls)
        assertEquals(listOf("https://cdn.example/2.mp4"), carouselResult.items[1].streamUrls)
    }

    @Test fun instagramMediaParser_authPathAndPostPageNormalization() {
        val cfg = InstagramExtractorConfig.Config()
        assertTrue(InstagramMediaParser.isAuthOrChallenge("/accounts/login/?next=/p/abc/", cfg))
        assertTrue(InstagramMediaParser.isAuthOrChallenge("/CHALLENGE/action/", cfg))
        assertTrue(InstagramMediaParser.isAuthOrChallenge("/consent/", cfg))
        assertFalse(InstagramMediaParser.isAuthOrChallenge("/p/C8abc123/", cfg))
        assertFalse(InstagramMediaParser.isAuthOrChallenge(null, cfg))

        assertEquals("https://www.instagram.com/reel/XYZ/", InstagramMediaParser.postPage("https://www.instagram.com/reels/XYZ/?igsh=1"))
        assertEquals("https://www.instagram.com/tv/XYZ/", InstagramMediaParser.postPage("https://www.instagram.com/user/tv/XYZ/"))
        assertEquals("https://www.instagram.com/p/ABC/", InstagramMediaParser.postPage("http://www.instagram.com/p/ABC/"))
        assertEquals("", InstagramMediaParser.postPage("https://evil.example/p/ABC/"))
        assertEquals("", InstagramMediaParser.postPage("javascript:alert(1)"))
    }

    @Test fun mediaSnifferClassifier_urlTypeAndRankingRules() {
        assertEquals(
            "https://cdn.example/v.mp4?efg=abc",
            MediaSnifferClassifier.wholeFile("https://cdn.example/v.mp4?efg=abc&bytestart=0&byteend=99999"),
        )
        assertEquals(MediaSniffer.Kind.STREAM, MediaSnifferClassifier.kindOf("https://cdn.example/master.m3u8?token=1"))
        assertEquals(MediaSniffer.Kind.VIDEO, MediaSnifferClassifier.kindOf("https://cdn.example/clip.mp4"))
        assertEquals(MediaSniffer.Kind.AUDIO, MediaSnifferClassifier.kindOf("https://cdn.example/song.m4a"))
        assertEquals(MediaSniffer.Kind.IMAGE, MediaSnifferClassifier.kindOf("https://cdn.example/pic.webp"))
        assertEquals(MediaSniffer.Kind.SEGMENT, MediaSnifferClassifier.kindOf("https://cdn.example/seg1.ts"))
        assertNull(MediaSnifferClassifier.kindOf("ftp://cdn.example/clip.mp4"))

        assertEquals(MediaSniffer.Kind.STREAM, MediaSnifferClassifier.kindOfType("application/vnd.apple.mpegurl"))
        assertEquals(MediaSniffer.Kind.STREAM, MediaSnifferClassifier.kindOfType("application/dash+xml"))
        assertEquals(MediaSniffer.Kind.VIDEO, MediaSnifferClassifier.kindOfType("video/mp4"))
        assertEquals(MediaSniffer.Kind.AUDIO, MediaSnifferClassifier.kindOfType("audio/mpeg"))
        assertNull(MediaSnifferClassifier.kindOfType("text/html"))

        assertTrue(MediaSnifferClassifier.looksLikeMedia("https://cdn.example/stream", mapOf("Range" to "bytes=0-1024")))
        assertTrue(MediaSnifferClassifier.looksLikeMedia("https://cdn.example/stream?mime=video", emptyMap()))
        assertFalse(MediaSnifferClassifier.looksLikeMedia("https://cdn.example/app.js", mapOf("Range" to "bytes=0-1024")))
        assertFalse(MediaSnifferClassifier.looksLikeMedia("https://cdn.example/photo.jpg", mapOf("Accept" to "video/mp4")))

        val adVideo = MediaSniffer.Caught("https://doubleclick.net/ad.mp4", MediaSniffer.Kind.VIDEO, bytes = 2_000_000)
        val tinyVideo = MediaSniffer.Caught("https://site.example/tiny.mp4", MediaSniffer.Kind.VIDEO, bytes = 50_000)
        val bigPreload = MediaSniffer.Caught("https://cdn.other.com/preload_1920x1080.mp4", MediaSniffer.Kind.VIDEO, bytes = 5_000_000)
        val playingClip = MediaSniffer.Caught("https://videos.site.example/clip_720p.mp4", MediaSniffer.Kind.VIDEO, bytes = 2_000_000, playing = true)
        val smallIcon = MediaSniffer.Caught("https://site.example/logo.png", MediaSniffer.Kind.IMAGE, width = 568, height = 53)
        val photo = MediaSniffer.Caught("https://site.example/full.jpg", MediaSniffer.Kind.IMAGE, width = 1080, height = 1080)

        val ranked = MediaSnifferClassifier.ranked(
            listOf(adVideo, tinyVideo, bigPreload, playingClip, smallIcon, photo),
            pageUrl = "https://www.site.example/watch",
        )
        assertEquals(listOf(playingClip.url, bigPreload.url, photo.url), ranked.map { it.url })
        assertEquals(1920 to 1080, MediaSnifferClassifier.sizeOf(bigPreload))
        assertEquals(1280 to 720, MediaSnifferClassifier.sizeOf(playingClip))
    }
}
