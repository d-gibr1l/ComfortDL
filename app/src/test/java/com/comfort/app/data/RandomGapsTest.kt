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

    private fun at(day: Int, hour: Int, minute: Int): java.util.Calendar =
        java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(2026, java.util.Calendar.NOVEMBER, day, hour, minute, 0)
        }

    private fun minuteOfDay(millis: Long): Int {
        val c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { timeInMillis = millis }
        return c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE)
    }

    @Test fun randomStartsLeaveBufferBeforeWindowClose() {
        // Window 01:00-05:00, before it opens: spread across 01:00-04:30 (30 min safety buffer).
        val now = at(30, 0, 30)
        val random = Random(7)
        val starts = List(400) { RandomGaps.randomStartInWindow(60, 300, now, random)!! }
        assertTrue(starts.all { minuteOfDay(it) in 60..270 && it > now.timeInMillis })
        assertTrue(starts.minOf(::minuteOfDay) < 75)
        assertTrue(starts.maxOf(::minuteOfDay) > 255)
    }

    @Test fun shortWindowScalesEndBufferToTwentyPercent() {
        // 1-hour window 02:00-03:00: 20% (~12 min) kept free before close -> ends by 02:48.
        val now = at(30, 1, 0)
        val random = Random(11)
        val starts = List(300) { RandomGaps.randomStartInWindow(120, 180, now, random)!! }
        assertTrue(starts.all { minuteOfDay(it) in 120..168 })
        assertTrue(starts.maxOf(::minuteOfDay) > 155)
    }

    @Test fun insideTheWindowOnlyTheRestOfIt() {
        // 03:00 inside 01:00-05:00: from now to 05:00, today.
        val now = at(30, 3, 0)
        val starts = List(200) { RandomGaps.randomStartInWindow(60, 300, now, Random(it))!! }
        assertTrue(starts.all { it >= now.timeInMillis && it < now.timeInMillis + 2 * 3_600_000L + 60_000L })
    }

    @Test fun aWindowPastMidnight() {
        // 22:00-06:00, at 20:00: tonight at 22:00 to tomorrow at 06:00.
        val now = at(30, 20, 0)
        val starts = List(200) { RandomGaps.randomStartInWindow(22 * 60, 6 * 60, now, Random(it))!! }
        assertTrue(starts.all { it >= now.timeInMillis + 2 * 3_600_000L && it < now.timeInMillis + 10 * 3_600_000L + 60_000L })
    }

    @Test fun noWindowNoRandomStart() {
        assertNull(RandomGaps.randomStartInWindow(120, 120, at(30, 1, 0)))
    }

    @Test fun notSitesAreRefused() {
        assertNull(RandomGaps.siteOf(""))
        assertNull(RandomGaps.siteOf("instagram"))
        assertNull(RandomGaps.siteOf("not a site"))
    }
}
