package com.comfort.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class RandomGapsTest {
    @Test fun gapsStayInsideTheRangeAndVary() {
        val random = Random(42)
        val gaps = List(500) { RandomGaps.gapMillis(RandomGaps.Range(2, 10), random) }
        assertTrue(gaps.all { it in 2 * 60_000L..10 * 60_000L })
        // Spread across the range, not stuck at one end.
        assertTrue(gaps.min() < 3 * 60_000L)
        assertTrue(gaps.max() > 9 * 60_000L)
    }

    @Test fun minAboveMaxIsSwapped() {
        assertEquals(RandomGaps.Range(3, 15), RandomGaps.Range(15, 3).normalized())
        val gap = RandomGaps.gapMillis(RandomGaps.Range(15, 3), Random(1))
        assertTrue(gap in 3 * 60_000L..15 * 60_000L)
    }

    @Test fun equalMinAndMaxIsThatGap() {
        assertEquals(5 * 60_000L, RandomGaps.gapMillis(RandomGaps.Range(5, 5)))
        assertEquals(0L, RandomGaps.gapMillis(RandomGaps.Range(0, 0)))
    }

    @Test fun sitesAreKeptAsTheirRegistrableDomain() {
        assertEquals("instagram.com", RandomGaps.siteOf("instagram.com"))
        assertEquals("instagram.com", RandomGaps.siteOf("  WWW.Instagram.com "))
        assertEquals("instagram.com", RandomGaps.siteOf("https://www.instagram.com/p/abc/?img_index=1"))
        assertEquals("x.com", RandomGaps.siteOf("https://x.com/user/status/1"))
        assertEquals("bbc.co.uk", RandomGaps.siteOf("news.bbc.co.uk"))
    }

    @Test fun notSitesAreRefused() {
        assertNull(RandomGaps.siteOf(""))
        assertNull(RandomGaps.siteOf("instagram"))
        assertNull(RandomGaps.siteOf("not a site"))
    }
}
