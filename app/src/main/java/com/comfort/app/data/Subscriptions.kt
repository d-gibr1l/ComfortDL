package com.comfort.app.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.comfort.app.util.SubscriptionFeed
import com.comfort.app.worker.DownloadNotifications
import com.comfort.app.worker.SubscriptionWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** The download choices a subscription queues its new uploads with — the preview sheet's own, at
 * the moment Subscribe was tapped. */
data class SubscriptionOptions(
    val videoQuality: VideoQuality?,
    val outputFormat: OutputFormat?,
    val audioFormat: AudioFormat?,
    val saveThumbnail: Boolean?,
    val extraCommands: String?,
    val filenameTemplate: String?,
    /** How many of its newest uploads the first check downloads ([SubscriptionChecks.BACKFILL_CHOICES]). */
    val backfill: Int = 0,
)

/** Watched YouTube channels and playlists (Settings › Subscriptions): subscribing, checking a
 * source for new uploads and queueing them, and the background schedule that does it. A check's
 * downloads go through [DownloadDispatcher.enqueueDownload] like any other, so the schedule
 * window, Wi-Fi only, concurrency and the duplicates rule all apply to them. */
object Subscriptions {
    private const val PERIODIC_WORK_NAME = "subscription-checks"
    private fun checkWorkName(id: String) = "subscription-check-$id"

    sealed class SubscribeResult {
        class Added(val subscription: Subscription) : SubscribeResult()
        class AlreadySubscribed(val subscription: Subscription) : SubscribeResult()
    }

    // One check per source at a time: the hourly worker and a "Check now" landing together would
    // otherwise both see the same uploads as new and queue each twice.
    private val locks = ConcurrentHashMap<String, Mutex>()
    // Consecutive fetch failures per subscription ID, used for exponential error backoff.
    private val failureStreaks = ConcurrentHashMap<String, Int>()

    private val _checking = MutableStateFlow<Set<String>>(emptySet())
    /** Ids of the sources being checked right now, for the page's progress indicator. */
    val checking: StateFlow<Set<String>> = _checking.asStateFlow()

    private fun dao(context: Context) = AppDatabase.getDatabase(context).subscriptionDao()

    fun observeAll(context: Context): Flow<List<Subscription>> = dao(context).observeAll()

    /** Saves [url] as a subscription and runs its first check, which records what the source
     * already has (see [SubscriptionChecks.plan]) and downloads only the newest [SubscriptionOptions.backfill]
     * of it, none by default: subscribing never downloads the whole listing. */
    suspend fun subscribe(context: Context, url: String, title: String, thumbnail: String?, options: SubscriptionOptions): SubscribeResult {
        val trimmed = url.trim()
        val canonical = youTubeSourceUrl(trimmed) ?: trimmed
        dao(context).findByUrl(canonical)?.let { return SubscribeResult.AlreadySubscribed(it) }
        if (canonical != trimmed) {
            dao(context).findByUrl(trimmed)?.let { return SubscribeResult.AlreadySubscribed(it) }
        }
        val subscription = Subscription(
            id = UUID.randomUUID().toString(),
            url = canonical,
            title = title.trim().ifBlank { canonical },
            thumbnail = thumbnail,
            intervalHours = SubscriptionChecks.DEFAULT_INTERVAL_HOURS,
            videoQuality = options.videoQuality?.name,
            outputFormat = options.outputFormat?.takeIf { it != OutputFormat.GIF }?.name,
            audioFormat = options.audioFormat?.name,
            saveThumbnail = options.saveThumbnail,
            extraCommands = options.extraCommands,
            filenameTemplate = options.filenameTemplate,
            createdAt = System.currentTimeMillis(),
            backfill = options.backfill.coerceIn(0, SubscriptionChecks.MAX_NEW_PER_CHECK),
        )
        dao(context).insert(subscription)
        reschedule(context)
        requestCheck(context, subscription.id)
        return SubscribeResult.Added(subscription)
    }

    /** A YouTube channel or playlist address from what was typed or pasted on the Subscriptions
     * page — "youtube.com/@name", a bare "@name", /channel/, /c/, /user/, or a playlist (list=) —
     * as a canonical https link; null for anything else (a single video, another site). */
    fun youTubeSourceUrl(input: String): String? {
        val text = input.trim().takeIf { it.isNotEmpty() } ?: return null
        if (Regex("""^@[\w.\-]+$""").matches(text)) return "https://www.youtube.com/$text"
        val withScheme = if (text.startsWith("http://", ignoreCase = true) || text.startsWith("https://", ignoreCase = true)) text else "https://$text"
        val uri = runCatching { java.net.URI(withScheme) }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.")?.removePrefix("music.") ?: return null
        if (host != "youtube.com") return null
        val path = uri.path.orEmpty().trimEnd('/')
        val channelMatch = Regex("""^/(@[^/]+|channel/[\w\-]+|c/[^/]+|user/[^/]+)(/[^/]+)?$""").matchEntire(path)
        if (channelMatch != null) {
            val base = channelMatch.groupValues[1]
            val tab = channelMatch.groupValues[2].lowercase()
            val normalizedTab = if (tab.isEmpty() || tab == "/videos" || tab == "/featured" || tab == "/home") "" else tab
            return "https://www.youtube.com/$base$normalizedTab"
        }
        // A playlist, or a video opened from one (watch?v=…&list=…): the playlist itself.
        val list = uri.query.orEmpty().split('&').firstOrNull { it.startsWith("list=") }?.removePrefix("list=")
        return list?.takeIf { it.isNotBlank() }?.let { "https://www.youtube.com/playlist?list=$it" }
    }

    suspend fun setPaused(context: Context, id: String, paused: Boolean) = dao(context).setPaused(id, paused)

    suspend fun setInterval(context: Context, id: String, hours: Int) = dao(context).setInterval(id, hours)

    /** The days it's checked on (0: every day) and, for daily or longer, the time of day. */
    suspend fun setDays(context: Context, id: String, weekdays: Int, checkAtMinute: Int?) = dao(context).setDays(id, weekdays, checkAtMinute)

    suspend fun setRetryFailed(context: Context, id: String, on: Boolean) = dao(context).setRetryFailed(id, on)

    /** Removes the source and its seen uploads. Downloads it already queued are left alone. */
    suspend fun remove(context: Context, id: String) {
        WorkManager.getInstance(context).cancelUniqueWork(checkWorkName(id))
        failureStreaks.remove(id)
        dao(context).delete(id)
        locks.remove(id)
        reschedule(context)
    }

    /** Checks one source soon, in WorkManager (so it finishes even if the page is left), once
     * there's a connection. A check already waiting for that source is kept, not doubled. */
    fun requestCheck(context: Context, id: String) {
        val request = OneTimeWorkRequestBuilder<SubscriptionWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf(SubscriptionWorker.KEY_SUBSCRIPTION_ID to id))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(checkWorkName(id), ExistingWorkPolicy.KEEP, request)
    }

    /** Arms the hourly background check while there's anything to check, and cancels it when the
     * last source is removed. Called at app start too, like the staging cleanup's schedule:
     * KEEP leaves a schedule that's already running on its own timing. WorkManager's periodic
     * minimum is 15 minutes and sources are due every 6-24 hours, so the worker runs hourly and
     * checks only the sources whose interval has passed ([SubscriptionChecks.isDue]). */
    suspend fun reschedule(context: Context) {
        val workManager = WorkManager.getInstance(context)
        if (dao(context).count() == 0) {
            workManager.cancelUniqueWork(PERIODIC_WORK_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<SubscriptionWorker>(1, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        workManager.enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** Checks every source that's due; the periodic worker's job. */
    suspend fun checkDue(context: Context) {
        val now = System.currentTimeMillis()
        for (subscription in dao(context).getAllOnce()) {
            val failures = failureStreaks[subscription.id] ?: 1
            if (!SubscriptionChecks.isDue(subscription, now, consecutiveFailures = failures)) continue
            // One source failing unexpectedly shouldn't stop the rest being checked.
            try {
                check(context, subscription.id, onlyIfDue = true)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                android.util.Log.e("Subscriptions", "Checking ${subscription.url} failed", e)
            }
        }
    }

    /** Checks one source now: lists its newest uploads, queues the new ones and remembers them.
     * Returns how many downloads it queued, or null if the check failed (the error is saved on
     * the source). When [onlyIfDue] is true, re-verifies [SubscriptionChecks.isDue] under the
     * per-source lock so a concurrent manual check prevents a duplicate periodic fetch. */
    suspend fun check(context: Context, id: String, onlyIfDue: Boolean = false): Int? = locks.computeIfAbsent(id) { Mutex() }.withLock {
        val dao = dao(context)
        // Re-read under the lock: a check that just finished changed what's seen and initialized.
        val subscription = dao.getById(id) ?: return@withLock null
        if (onlyIfDue) {
            val failures = failureStreaks[id] ?: 1
            if (!SubscriptionChecks.isDue(subscription, System.currentTimeMillis(), consecutiveFailures = failures)) {
                return@withLock 0
            }
        }
        _checking.update { it + id }
        try {
            val feed = SubscriptionFeed.fetch(context, subscription.url, SubscriptionChecks.fetchLimit(subscription.url)).getOrElse { error ->
                if (error is CancellationException) throw error
                failureStreaks.compute(id) { _, prev -> (prev ?: 0) + 1 }
                dao.setCheckResult(id, System.currentTimeMillis(), error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName)
                return@withLock null
            }
            failureStreaks.remove(id)
            val seen = dao.getSeenIds(id).toSet()
            val plan = SubscriptionChecks.plan(
                feed.entries, seen, subscription.initialized,
                newestLast = SubscriptionChecks.isPlaylist(subscription.url),
                backfill = subscription.backfill,
            )
            // Uploads seen before whose downloads all failed, queued again (up to MAX_TRIES in all),
            // among the newest few: a playlist's thousand entries aren't looked up every check.
            val retries = if (!subscription.retryFailed || !subscription.initialized) emptyList() else {
                val planned = plan.toDownload.map { it.id }.toSet()
                val downloads = AppDatabase.getDatabase(context).downloadDao()
                val newestFirst = if (SubscriptionChecks.isPlaylist(subscription.url)) feed.entries.reversed() else feed.entries
                newestFirst.take(SubscriptionChecks.FETCH_LIMIT)
                    .filter { it.id in seen && it.id !in planned }
                    .filter { entry ->
                        val statuses = downloads.findAllByUrlKey(UrlKey.of(entry.url)).map { it.status }
                        SubscriptionChecks.shouldRetry(statuses)
                    }
                    .take((SubscriptionChecks.MAX_NEW_PER_CHECK - plan.toDownload.size).coerceAtLeast(0))
                    .reversed()
            }
            var queued = 0
            val failedIds = mutableSetOf<String>()
            for (entry in plan.toDownload + retries) {
                // Removed while this check was fetching (remove() doesn't wait for it): nothing more
                // is queued, remembered or announced for a source that's gone.
                if (dao.getById(id) == null) return@withLock queued
                val result = DownloadDispatcher.enqueueDownload(
                    context,
                    url = entry.url,
                    title = entry.title ?: entry.url,
                    videoQuality = subscription.videoQuality?.let { runCatching { VideoQuality.valueOf(it) }.getOrNull() },
                    extraCommands = subscription.extraCommands,
                    outputFormat = subscription.outputFormat?.let { runCatching { OutputFormat.valueOf(it) }.getOrNull() },
                    filenameTemplate = subscription.filenameTemplate,
                    saveThumbnail = subscription.saveThumbnail,
                    audioFormat = subscription.audioFormat?.let { runCatching { AudioFormat.valueOf(it) }.getOrNull() },
                )
                if (result is EnqueueResult.Failed) {
                    failedIds += entry.id
                } else {
                    if (result is EnqueueResult.Started) queued++
                    // Seen as soon as it's queued, not after the loop: if the process dies part-way,
                    // the next check doesn't queue these again. Atomic existence check avoids orphan rows.
                    dao.insertSeenIfExists(id, entry.id)
                }
            }
            if (dao.getById(id) == null) return@withLock queued
            val remainingToMark = plan.toMarkSeen.filterNot { it in failedIds }.map { SubscriptionSeenEntry(id, it) }
            if (remainingToMark.isNotEmpty()) dao.insertSeenIfExists(remainingToMark)
            dao.setCheckSucceeded(id, System.currentTimeMillis(), feed.title.ifBlank { subscription.title }, feed.thumbnail)
            if (queued > 0) DownloadNotifications.notifySubscriptionDownloads(context, id, feed.title.ifBlank { subscription.title }, queued)
            queued
        } finally {
            _checking.update { it - id }
        }
    }
}
