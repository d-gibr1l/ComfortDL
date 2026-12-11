package com.comfort.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedTextTest {
    @Test fun tiktokLiteShareKeepsOnlyThePost() {
        // The links Patterns.WEB_URL finds in a TikTok Lite share.
        val found = listOf("https://vm.tiktok.com/ZSG2s9ALY/", "https://www.tiktok.com/tiktoklite")
        assertEquals(listOf("https://vm.tiktok.com/ZSG2s9ALY/"), SharedText.withoutAppPromos(found))
    }

    @Test fun promosAndRealLinks() {
        assertTrue(SharedText.isAppPromo("https://www.tiktok.com/tiktoklite"))
        assertTrue(SharedText.isAppPromo("https://tiktok.com/download?lang=en"))
        assertTrue(SharedText.isAppPromo("https://play.google.com/store/apps/details?id=com.zhiliaoapp.musically.go"))
        assertTrue(SharedText.isAppPromo("https://apps.apple.com/app/id835599320"))
        assertFalse(SharedText.isAppPromo("https://www.tiktok.com/@someone/video/7400000000000000000"))
        assertFalse(SharedText.isAppPromo("https://www.tiktok.com/@tiktoklite"))
        assertFalse(SharedText.isAppPromo("https://vm.tiktok.com/ZSG2s9ALY/"))
    }

    @Test fun aStoreLinkOnItsOwnIsKept() {
        val only = listOf("https://play.google.com/store/apps/details?id=x")
        assertEquals(only, SharedText.withoutAppPromos(only))
    }
}
