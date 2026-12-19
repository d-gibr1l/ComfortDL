package com.comfort.app.viewmodel

import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import com.comfort.app.data.LiveProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** DownloadsViewModel.queueFlow's rows (queueRows): Undo-hidden rows, pending bulk moves, and the
 * running downloads' live bytes and speed. */
class QueueRowsTest {
    private fun row(
        id: String,
        status: DownloadStatus = DownloadStatus.QUEUED,
        order: Int = 0,
        added: Long = 0,
        liveBytes: Long = 0,
        speed: Float = 0f,
    ) = DownloadEntity(
        id = id, url = "https://example.com/$id", title = id, thumbnailPath = null, status = status, progress = 0f,
        downloadedItems = 0, totalItems = 0, speedMbs = speed, etaSeconds = 0, errorMessage = null, dateAdded = added,
        queueOrder = order, liveBytes = liveBytes,
    )

    private fun ids(rows: List<DownloadEntity>) = rows.map { it.id }

    @Test fun nothingToChangeIsTheSameList() {
        val queue = listOf(row("a"), row("b"))
        assertSame(queue, queueRows(queue, emptySet(), emptyMap(), emptyMap()))
    }

    @Test fun rowsBeingDeletedAreHidden() {
        val queue = listOf(row("a"), row("b"), row("c"))
        assertEquals(listOf("a", "c"), ids(queueRows(queue, setOf("b"), emptyMap(), emptyMap())))
    }

    @Test fun aPendingMoveAppliesWhileTheRowIsStillInItsOldStatus() {
        val queue = listOf(row("a", DownloadStatus.RUNNING), row("b", DownloadStatus.QUEUED))
        val pause = PendingMove(DownloadStatus.RUNNING) { it.copy(status = DownloadStatus.PAUSED, speedMbs = 0f) }
        val out = queueRows(queue, emptySet(), mapOf("a" to pause), emptyMap())
        assertEquals(DownloadStatus.PAUSED, out.single { it.id == "a" }.status)
    }

    @Test fun aPendingMoveEndsOnceTheDatabaseHasMovedOn() {
        // Its row is in another status now (the database caught up, or something else happened).
        val queue = listOf(row("a", DownloadStatus.ERRORED))
        val pause = PendingMove(DownloadStatus.RUNNING) { it.copy(status = DownloadStatus.PAUSED) }
        assertEquals(DownloadStatus.ERRORED, queueRows(queue, emptySet(), mapOf("a" to pause), emptyMap()).single().status)
    }

    @Test fun pendingMovesResortTheQueue() {
        // Start now gives "c" the most negative order: it goes to the front at once.
        val queue = listOf(row("a", order = 0, added = 1), row("b", order = 0, added = 2), row("c", order = 0, added = 3))
        val startNow = PendingMove(DownloadStatus.QUEUED) { it.copy(queueOrder = -5) }
        assertEquals(listOf("c", "a", "b"), ids(queueRows(queue, emptySet(), mapOf("c" to startNow), emptyMap())))
    }

    @Test fun runningRowsGetTheirLiveBytesAndSpeed() {
        val queue = listOf(row("a", DownloadStatus.RUNNING, liveBytes = 10), row("b", DownloadStatus.QUEUED))
        val out = queueRows(queue, emptySet(), emptyMap(), mapOf("a" to LiveProgress.Live(500, 2.5f)))
        assertEquals(500L, out[0].liveBytes)
        assertEquals(2.5f, out[0].speedMbs)
        assertSame(queue[1], out[1])
    }

    @Test fun aRunningRowJustPausedShowsNoLiveSpeed() {
        // The pause shows before the database has it; the run's last speed mustn't stay on the card.
        val queue = listOf(row("a", DownloadStatus.RUNNING, speed = 3f))
        val pause = PendingMove(DownloadStatus.RUNNING) { it.copy(status = DownloadStatus.PAUSED, speedMbs = 0f) }
        val out = queueRows(queue, emptySet(), mapOf("a" to pause), mapOf("a" to LiveProgress.Live(700, 4f)))
        assertEquals(DownloadStatus.PAUSED, out.single().status)
        assertEquals(0f, out.single().speedMbs)
    }

    @Test fun aHiddenRowGetsNoLiveValuesBack() {
        val queue = listOf(row("a", DownloadStatus.RUNNING))
        assertEquals(emptyList<DownloadEntity>(), queueRows(queue, setOf("a"), emptyMap(), mapOf("a" to LiveProgress.Live(1, 1f))))
    }

    @Test fun aLockedPrivateRowSaysNothingOfWhatItIs() {
        val item = row("p", DownloadStatus.PAUSED).copy(isPrivate = true, thumbnailPath = "content://x/1", artist = "A", errorMessage = "e")
        val shown = maskedPrivate(item, "Private download")
        assertEquals("Private download", shown.title)
        assertEquals("", shown.url)
        assertEquals(null, shown.thumbnailPath)
        assertEquals(null, shown.artist)
        assertEquals(null, shown.errorMessage)
        assertEquals(item.id, shown.id)
        assertEquals(item.status, shown.status)
    }

    @Test fun aFinishedRunningDownloadsPlaceGoesToTheOnesBelowIt() {
        // a, b, c running; a finishes and d starts, sorting above the rest by queue order.
        val (_, before) = runningInStartOrder(listOf(row("a", DownloadStatus.RUNNING, 1), row("b", DownloadStatus.RUNNING, 2), row("c", DownloadStatus.RUNNING, 3)), emptyList())
        val now = listOf(row("d", DownloadStatus.RUNNING, -5), row("b", DownloadStatus.RUNNING, 2), row("c", DownloadStatus.RUNNING, 3), row("q", order = 4))
        val (shown, order) = runningInStartOrder(now, before)
        assertEquals(listOf("b", "c", "d", "q"), ids(shown))
        assertEquals(listOf("b", "c", "d"), order)
    }

    @Test fun runningInQueueOrderIsTheSameList() {
        val queue = listOf(row("a", DownloadStatus.RUNNING, 1), row("b", DownloadStatus.RUNNING, 2))
        assertSame(queue, runningInStartOrder(queue, listOf("a")).first)
    }

    @Test fun bridgedPendingMoveHoldsRunningAcrossQueuedHandoff() {
        val move = PendingMove(from = DownloadStatus.PAUSED, bridge = DownloadStatus.QUEUED) {
            it.copy(status = DownloadStatus.RUNNING)
        }
        // Still PAUSED in DB -> shown as RUNNING immediately.
        assertEquals(DownloadStatus.RUNNING, queueRows(listOf(row("a", DownloadStatus.PAUSED)), emptySet(), mapOf("a" to move), emptyMap()).single().status)
        // DB passes through QUEUED while worker wakes -> still shown as RUNNING (no hop to In Queue).
        assertEquals(DownloadStatus.RUNNING, queueRows(listOf(row("a", DownloadStatus.QUEUED)), emptySet(), mapOf("a" to move), emptyMap()).single().status)
        // Worker reaches RUNNING -> move ends cleanly; terminal ERRORED isn't masked either.
        assertEquals(DownloadStatus.ERRORED, queueRows(listOf(row("a", DownloadStatus.ERRORED)), emptySet(), mapOf("a" to move), emptyMap()).single().status)
    }

    @Test fun predictImmediateRunRespectsFreeSlotsAndQueuedAhead() {
        val candidates = listOf(row("a", DownloadStatus.PAUSED), row("b", DownloadStatus.PAUSED), row("c", DownloadStatus.PAUSED))
        // Limit 3, 1 running, 0 queued -> first 2 jump straight to Running, 3rd goes to In Queue.
        assertEquals(
            setOf("a", "b"),
            predictImmediateRunIds(candidates, running = listOf(row("r1", DownloadStatus.RUNNING)), existingQueuedCount = 0, concurrencyLimit = 3, networkOk = true),
        )
        // Limit 3, 1 running, 1 already queued ahead -> only 1 slot left.
        assertEquals(
            setOf("a"),
            predictImmediateRunIds(candidates, running = listOf(row("r1", DownloadStatus.RUNNING)), existingQueuedCount = 1, concurrencyLimit = 3, networkOk = true),
        )
        // Offline -> none go straight to Running.
        assertEquals(
            emptySet<String>(),
            predictImmediateRunIds(candidates, running = emptyList(), existingQueuedCount = 0, concurrencyLimit = 3, networkOk = false),
        )
    }

    @Test fun predictImmediateRunRespectsSingleLaneAndPacingAndStartNowBump() {
        val ig1 = row("ig1", DownloadStatus.PAUSED)
        val ig2 = row("ig2", DownloadStatus.PAUSED)
        val other = row("yt1", DownloadStatus.PAUSED)
        // Signed-in Instagram lane allows at most 1 Instagram download at a time, while other sites fill remaining slots.
        assertEquals(
            setOf("ig1", "yt1"),
            predictImmediateRunIds(
                candidates = listOf(ig1, ig2, other),
                running = emptyList(),
                existingQueuedCount = 0,
                concurrencyLimit = 3,
                networkOk = true,
                laneOf = { if (it.id.startsWith("ig")) "instagram" else null },
            ),
        )
        // Start now with full slots bumps the running download, freeing its lane too.
        assertEquals(
            setOf("ig2"),
            predictImmediateRunIds(
                candidates = listOf(ig2),
                running = listOf(row("igRunning", DownloadStatus.RUNNING)),
                existingQueuedCount = 0,
                concurrencyLimit = 1,
                networkOk = true,
                canBumpRunning = true,
                laneOf = { if (it.id.startsWith("ig")) "instagram" else null },
            ),
        )
        // Paced downloads wait in In Queue instead of jumping straight to Running.
        assertEquals(
            setOf("yt1"),
            predictImmediateRunIds(
                candidates = listOf(ig1, other),
                running = emptyList(),
                existingQueuedCount = 0,
                concurrencyLimit = 3,
                networkOk = true,
                isPaced = { it.id == "ig1" },
            ),
        )
    }
}
