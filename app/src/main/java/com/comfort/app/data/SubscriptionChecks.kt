package com.comfort.app.data

import com.comfort.app.util.FeedEntry

/** The rules of a subscription check, kept free of Android so they're unit-tested: when a source
 * is due, and which of the uploads a check found get downloaded. [Subscriptions] applies them. */
object SubscriptionChecks {
    /** The check intervals Settings › Subscriptions offers, in hours: hourly to weekly. */
    val INTERVAL_CHOICES = listOf(1, 3, 6, 12, 24, 48, 168)

    /** How many of a source's newest uploads its first check can download (0: none). */
    val BACKFILL_CHOICES = listOf(0, 3, 5, 10)

    /** How many times an upload whose download keeps failing is queued, in all. */
    const val MAX_TRIES = 3
    const val DEFAULT_INTERVAL_HOURS = 24

    /** How many of a source's newest uploads a check asks yt-dlp for. Comfortably more than any
     * channel posts in a day, so nothing slips between two checks; a longer list only makes the
     * check slower. */
    const val FETCH_LIMIT = 30

    /** How much of a playlist a check reads: all of it, within reason. A playlist lists its videos
     * in its own order — usually oldest first, with new additions at the end — so its first
     * [FETCH_LIMIT] entries are its oldest, and a long playlist's new videos were never reached. */
    const val PLAYLIST_FETCH_LIMIT = 1000

    /** A YouTube playlist's link (its `list=`), as opposed to a channel's. */
    private val PLAYLIST_LINK = Regex("""[?&]list=[^&#]+""")

    fun isPlaylist(url: String): Boolean = PLAYLIST_LINK.containsMatchIn(url) && !url.contains("/watch")

    /** How many entries a check of [url] asks for. */
    fun fetchLimit(url: String): Int = if (isPlaylist(url)) PLAYLIST_FETCH_LIMIT else FETCH_LIMIT

    /** The most downloads one check queues for one source. Anything a check sees for the first
     * time counts as new, and a channel that reorganises its uploads (re-ordering a playlist,
     * re-uploading, an old video made public again) can make a whole page of them look new at
     * once — this keeps that to a handful of downloads instead of a flooded queue. The ones past
     * the cap are still marked seen, so they don't come back on every later check. */
    const val MAX_NEW_PER_CHECK = 10

    /** A failed check is retried after this rather than after the source's full interval, so a
     * dropped connection costs an hour, not a day. Repeated consecutive failures back off
     * (1h → 3h → 12h → 24h) so a deleted/private channel doesn't burn battery every hour forever. */
    const val RETRY_AFTER_ERROR_MS = 60 * 60 * 1000L

    fun errorBackoffMs(consecutiveFailures: Int): Long = when {
        consecutiveFailures <= 1 -> RETRY_AFTER_ERROR_MS
        consecutiveFailures == 2 -> 3 * 60 * 60 * 1000L
        consecutiveFailures == 3 -> 12 * 60 * 60 * 1000L
        else -> 24 * 60 * 60 * 1000L
    }

    /** The worker runs about hourly and WorkManager runs periodic work a little early or late, so
     * a source due in five minutes is checked now rather than an hour from now. */
    const val DUE_TOLERANCE_MS = 10 * 60 * 1000L

    /** How late after its time of day a check can have run: the hourly worker plus its tolerance. */
    const val SLOT_SLACK_MS = 90 * 60 * 1000L

    /** What a check does with the uploads it found. [toDownload] is queued in this order (oldest
     * first, so the queue follows upload order); every id in [toMarkSeen] is remembered, the
     * downloaded ones included. */
    data class Plan(val toDownload: List<FeedEntry>, val toMarkSeen: List<String>)

    /** [entries] as the feed lists them: newest first for a channel, or in the playlist's own order
     * ([newestLast]: a playlist adds its new videos at the end). A source's first successful check
     * ([initialized] false) only records what's there: subscribing shouldn't download a whole back
     * catalogue. After that, entries not in [seen] are new wherever they are in the list: the
     * newest [cap] are downloaded and the rest are only marked seen (see [MAX_NEW_PER_CHECK]). */
    fun plan(
        entries: List<FeedEntry>,
        seen: Set<String>,
        initialized: Boolean,
        cap: Int = MAX_NEW_PER_CHECK,
        newestLast: Boolean = false,
        // The first check's downloads ("Also download the latest N"): the newest this many.
        backfill: Int = 0,
    ): Plan {
        val newestFirst = if (newestLast) entries.reversed() else entries
        val fresh = newestFirst.distinctBy { it.id }.filter { it.id !in seen }
        val ids = fresh.map { it.id }
        if (!initialized) return Plan(fresh.take(minOf(backfill, cap).coerceAtLeast(0)).reversed(), ids)
        return Plan(fresh.take(cap.coerceAtLeast(0)).reversed(), ids)
    }

    /** [day]'s bit in [Subscription.weekdays]. */
    fun dayBit(day: java.time.DayOfWeek): Int = 1 shl (day.value - 1)

    /** Whether [at] falls on one of the days [weekdays] allows (0: every day). */
    fun onAllowedDay(weekdays: Int, at: Long, zone: java.time.ZoneId): Boolean =
        weekdays == 0 || weekdays and dayBit(java.time.Instant.ofEpochMilli(at).atZone(zone).dayOfWeek) != 0

    /** The latest of the source's check times not after [at]: its time of day on an allowed day. */
    internal fun lastSlot(weekdays: Int, checkAtMinute: Int, at: Long, zone: java.time.ZoneId): Long? {
        val day = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        val time = java.time.LocalTime.of((checkAtMinute / 60).coerceIn(0, 23), (checkAtMinute % 60).coerceIn(0, 59))
        for (back in 0..7L) {
            val slot = day.minusDays(back).atTime(time).atZone(zone)
            val ms = slot.toInstant().toEpochMilli()
            if (ms <= at && (weekdays == 0 || weekdays and dayBit(slot.dayOfWeek) != 0)) return ms
        }
        return null
    }

    /** Whether the background worker should check this source at [now]: its interval has passed,
     * on one of its days, and, with a time of day (daily or longer), at or after that time. The
     * worker runs about hourly, so a check lands within the hour after its time. */
    fun isDue(
        subscription: Subscription,
        now: Long,
        zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
        consecutiveFailures: Int = 1,
    ): Boolean {
        if (subscription.paused) return false
        val last = subscription.lastCheckedAt ?: return true
        // A check "in the future" means the clock was set back; waiting for it to catch up could
        // take days.
        if (last > now) return true
        val intervalMs = subscription.intervalHours.coerceAtLeast(1) * 60 * 60 * 1000L
        // A failed check is tried again after error backoff, on an allowed day, whatever its time of day.
        val retryWaitMs = minOf(intervalMs, errorBackoffMs(consecutiveFailures))
        if (subscription.lastError != null && now - last >= retryWaitMs - DUE_TOLERANCE_MS) {
            return onAllowedDay(subscription.weekdays, now, zone)
        }
        val at = subscription.checkAtMinute
        if (at != null && subscription.intervalHours >= 24) {
            val slot = lastSlot(subscription.weekdays, at, now + DUE_TOLERANCE_MS, zone) ?: return false
            if (last >= slot - DUE_TOLERANCE_MS) return false
            // Compare local calendar dates so a check delayed past SLOT_SLACK_MS (offline phone)
            // or a 23-hour DST spring-forward day never skips the next scheduled day's slot.
            val intervalDays = (subscription.intervalHours / 24L).coerceAtLeast(1L)
            val lastDate = java.time.Instant.ofEpochMilli(last + DUE_TOLERANCE_MS).atZone(zone).toLocalDate()
            val slotDate = java.time.Instant.ofEpochMilli(slot).atZone(zone).toLocalDate()
            return java.time.temporal.ChronoUnit.DAYS.between(lastDate, slotDate) >= intervalDays
        }
        if (!onAllowedDay(subscription.weekdays, now, zone)) return false
        return now - last >= intervalMs - DUE_TOLERANCE_MS
    }

    /** Whether a seen upload is queued again: every download of it so far failed, and fewer than
     * [MAX_TRIES] times. One the user cancelled, deleted, or that's queued or done, isn't. */
    fun shouldRetry(statuses: List<DownloadStatus>): Boolean =
        statuses.isNotEmpty() && statuses.size < MAX_TRIES && statuses.all { it == DownloadStatus.ERRORED }
}
