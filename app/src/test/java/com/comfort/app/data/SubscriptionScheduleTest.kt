package com.comfort.app.data

import com.comfort.app.util.FeedEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneOffset

/** Days, time of day, backfill and retries (Settings › Subscriptions), in UTC; 2026-12-07 is a Monday. */
class SubscriptionScheduleTest {
    private val utc = ZoneOffset.UTC
    private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 12, day, hour, minute).toInstant(utc).toEpochMilli()
    private fun days(vararg d: DayOfWeek) = d.fold(0) { acc, it -> acc or SubscriptionChecks.dayBit(it) }

    private fun sub(intervalHours: Int = 24, weekdays: Int = 0, checkAt: Int? = null, last: Long? = null, error: String? = null) =
        Subscription(
            id = "s", url = "https://www.youtube.com/@x", title = "x", intervalHours = intervalHours, createdAt = 0L,
            lastCheckedAt = last, lastError = error, weekdays = weekdays, checkAtMinute = checkAt,
        )

    private fun due(s: Subscription, now: Long) = SubscriptionChecks.isDue(s, now, utc)

    @Test fun dailyAtEight_dueFromEight_evenIfYesterdaysRanLate() {
        val s = sub(checkAt = 8 * 60, last = at(7, 8, 50))
        assertFalse(due(s, at(8, 7, 30)))
        assertTrue(due(s, at(8, 7, 55))) // within the tolerance
        assertTrue(due(s, at(8, 8, 40)))
        assertFalse(due(s.copy(lastCheckedAt = at(8, 8, 40)), at(8, 9, 40)))
    }

    @Test fun everyTwoDaysAtEight_skipsTheDayBetween() {
        val s = sub(intervalHours = 48, checkAt = 8 * 60, last = at(7, 8, 30))
        assertFalse(due(s, at(8, 8, 30)))
        assertTrue(due(s, at(9, 8, 30)))
    }

    @Test fun weeklyOnMondays() {
        val s = sub(intervalHours = 168, weekdays = days(DayOfWeek.MONDAY), checkAt = 9 * 60, last = at(7, 9, 20))
        assertFalse(due(s, at(10, 9, 30)))
        assertFalse(due(s, at(14, 8, 0)))
        assertTrue(due(s, at(14, 9, 15)))
    }

    @Test fun weekendsOnly_withoutATime() {
        val s = sub(intervalHours = 6, weekdays = days(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), last = at(11, 0))
        assertFalse(due(s, at(11, 12))) // Friday
        assertTrue(due(s, at(12, 1))) // Saturday
    }

    @Test fun failedCheckRetriedInAnHour_onlyOnAllowedDays() {
        val s = sub(weekdays = days(DayOfWeek.MONDAY), checkAt = 8 * 60, last = at(7, 8, 10), error = "offline")
        assertTrue(due(s, at(7, 9, 15)))
        assertFalse(due(s.copy(lastCheckedAt = at(7, 23, 30)), at(8, 0, 45))) // Tuesday
    }

    @Test fun newIntervals() {
        assertTrue(due(sub(intervalHours = 1, last = at(7, 8)), at(7, 9)))
        assertFalse(due(sub(intervalHours = 3, last = at(7, 8)), at(7, 10)))
        assertTrue(due(sub(intervalHours = 3, last = at(7, 8)), at(7, 11)))
    }

    @Test fun backfillTakesTheNewestOnTheFirstCheck() {
        val feed = (0 until 20).map { FeedEntry("e$it", "https://www.youtube.com/watch?v=e$it", "e$it", null, null, null) }
        val plan = SubscriptionChecks.plan(feed, emptySet(), initialized = false, backfill = 3)
        assertEquals(listOf("e2", "e1", "e0"), plan.toDownload.map { it.id })
        assertEquals(20, plan.toMarkSeen.size)
        assertTrue(SubscriptionChecks.plan(feed, emptySet(), initialized = false).toDownload.isEmpty())
    }

    @Test fun retryOnlyFailedOnes_upToThreeTries() {
        val e = DownloadStatus.ERRORED
        assertTrue(SubscriptionChecks.shouldRetry(listOf(e)))
        assertTrue(SubscriptionChecks.shouldRetry(listOf(e, e)))
        assertFalse(SubscriptionChecks.shouldRetry(listOf(e, e, e)))
        assertFalse(SubscriptionChecks.shouldRetry(listOf(e, DownloadStatus.FINISHED)))
        assertFalse(SubscriptionChecks.shouldRetry(listOf(DownloadStatus.CANCELLED)))
        assertFalse(SubscriptionChecks.shouldRetry(emptyList()))
    }
}
