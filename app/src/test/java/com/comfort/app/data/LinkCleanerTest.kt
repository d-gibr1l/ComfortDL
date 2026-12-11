package com.comfort.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkCleanerTest {
    private fun cleans(from: String, to: String) {
        assertEquals(from, to, LinkCleaner.clean(from))
        assertEquals("twice: $from", to, LinkCleaner.clean(to))
        // Duplicate detection sees the clean link as the same download.
        assertEquals("key: $from", UrlKey.of(from), UrlKey.of(to))
    }

    private fun keeps(url: String) = cleans(url, url)

    @Test fun youtube() {
        cleans("https://www.youtube.com/watch?v=jNQXAC9IVRw&si=abc&pp=ygUF&feature=shared",
            "https://www.youtube.com/watch?v=jNQXAC9IVRw")
        cleans("https://youtu.be/jNQXAC9IVRw?si=Xy12_ab", "https://youtu.be/jNQXAC9IVRw")
        cleans("https://youtube.com/shorts/jNQXAC9IVRw?si=abc", "https://youtube.com/shorts/jNQXAC9IVRw")
        cleans("https://www.youtube.com/watch?v=jNQXAC9IVRw&list=PL123&t=42&si=abc",
            "https://www.youtube.com/watch?v=jNQXAC9IVRw&list=PL123&t=42")
        cleans("https://music.youtube.com/watch?v=jNQXAC9IVRw&si=abc", "https://music.youtube.com/watch?v=jNQXAC9IVRw")
    }

    @Test fun postsNamedByTheirPath() {
        cleans("https://x.com/FearedBuck/status/2114384587770274126?a=HeNY-USjLsvGg58Oubc&s=09",
            "https://x.com/FearedBuck/status/2114384587770274126")
        cleans("https://twitter.com/a/status/1?s=20&t=abc", "https://twitter.com/a/status/1")
        cleans("https://www.instagram.com/reel/ABC123/?igsh=xyz&img_index=2", "https://www.instagram.com/reel/ABC123/")
        cleans("https://www.tiktok.com/@user/video/7300000000000000000?is_from_webapp=1&sender_device=pc&web_id=1&_r=1&_t=8abc",
            "https://www.tiktok.com/@user/video/7300000000000000000")
        cleans("https://www.reddit.com/r/pics/comments/abc123/title/?utm_source=share&utm_medium=web3x&share_id=x",
            "https://www.reddit.com/r/pics/comments/abc123/title/")
        cleans("https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC?si=abc", "https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC")
    }

    @Test fun otherSitesLoseOnlyShareData() {
        cleans("https://example.com/post/5?utm_source=a&utm_medium=b&id=7#top", "https://example.com/post/5?id=7#top")
        cleans("https://example.com/a?fbclid=IwAR0", "https://example.com/a")
        // Meaningful elsewhere: a forum topic, a search, a page.
        keeps("https://forum.example.com/viewtopic.php?t=123&s=abc")
        keeps("https://example.com/item?ref=main&feature=x")
        // X's s/t only mean share data on X; a profile keeps what isn't share data.
        cleans("https://x.com/FearedBuck?s=21&lang=en", "https://x.com/FearedBuck?lang=en")
    }

    @Test fun leftAlone() {
        keeps("https://example.com/post/5")
        keeps("https://example.com/#/page?x=1")
        keeps("not a link?si=1")
        assertEquals("https://youtu.be/jNQXAC9IVRw", LinkCleaner.clean("  https://youtu.be/jNQXAC9IVRw?si=a  "))
    }
}
