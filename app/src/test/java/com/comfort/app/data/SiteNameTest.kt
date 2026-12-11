package com.comfort.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** The site's name in a download's placeholder title ("Downloading from YouTube"). */
class SiteNameTest {
    private fun name(url: String) = VideoSiteRouter.siteName(url)

    @Test fun shortLinksAndSpelling() {
        assertEquals("YouTube", name("https://youtu.be/jNQXAC9IVRw"))
        assertEquals("YouTube", name("https://www.youtube.com/watch?v=jNQXAC9IVRw"))
        assertEquals("Reddit", name("https://redd.it/1abcde"))
        assertEquals("Pinterest", name("https://pin.it/abc"))
        assertEquals("TikTok", name("https://vm.tiktok.com/ZM123/"))
        assertEquals("X", name("https://x.com/a/status/1"))
        assertEquals("X", name("https://twitter.com/a/status/1"))
    }

    @Test fun othersAsBefore() {
        assertEquals("Instagram", name("https://www.instagram.com/p/abc/"))
        assertEquals("Shueisha", name("https://mangaplus.shueisha.co.jp/viewer/1"))
    }
}
