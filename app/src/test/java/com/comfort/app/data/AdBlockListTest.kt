package com.comfort.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBlockListTest {
    private val sample = """
        # Title: StevenBlack/hosts
        127.0.0.1 localhost
        127.0.0.1 localhost.localdomain
        255.255.255.255 broadcasthost
        ::1 localhost
        0.0.0.0 0.0.0.0
        # [ads]
        0.0.0.0 ads.example.com
        0.0.0.0 tracker.net   # inline comment
        0.0.0.0	Tabbed.Ads.org.
        127.0.0.1 old-style.com
    """.trimIndent()

    @Test fun parsesOnlyBlockedDomains() {
        assertEquals(setOf("ads.example.com", "tracker.net", "tabbed.ads.org", "old-style.com"),
            AdBlockList.parseHosts(sample.lineSequence()))
    }

    @Test fun matchesHostAndParents() {
        val set = AdBlockList.parseHosts(sample.lineSequence())
        assertTrue(AdBlockList.isBlocked(set, "ads.example.com"))
        assertTrue(AdBlockList.isBlocked(set, "cdn.ads.example.com"))
        assertTrue(AdBlockList.isBlocked(set, "x.y.TRACKER.net"))
        assertFalse(AdBlockList.isBlocked(set, "example.com"))
        assertFalse(AdBlockList.isBlocked(set, "notads.example.com"))
        assertFalse(AdBlockList.isBlocked(set, "net"))
        assertFalse(AdBlockList.isBlocked(set, null))
        assertFalse(AdBlockList.isBlocked(emptySet(), "ads.example.com"))
    }
}
