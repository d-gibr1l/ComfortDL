package com.comfort.app.music

import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicPlayerFastSwitchTest {

    private fun audioDownload(
        id: String,
        title: String = "Track $id",
        artist: String? = "Artist",
        album: String? = "Album",
        downloadedItems: Int = 1,
        mediaUri: String? = "content://media/external/audio/$id",
        thumbnailPath: String? = "file:///cache/art_$id.jpg",
        isAudio: Boolean = true,
    ) = DownloadEntity(
        id = id,
        url = "https://example.com/$id",
        title = title,
        thumbnailPath = thumbnailPath,
        status = DownloadStatus.FINISHED,
        progress = 1f,
        downloadedItems = downloadedItems,
        totalItems = downloadedItems,
        speedMbs = 0f,
        etaSeconds = 0L,
        errorMessage = null,
        dateAdded = 1_700_000_000_000L,
        mediaUri = mediaUri,
        isAudio = isAudio,
        artist = artist,
        album = album,
    )

    // --- Queue signature & same-queue instant-seek matching --------------------------------------

    @Test
    fun queueSignature_ignoresNonAudioAndDetectsOrderOrMetadataChanges() {
        val a = audioDownload("a")
        val b = audioDownload("b")
        val video = audioDownload("v", isAudio = false)

        val sigWithVideo = queueSignature(listOf(a, video, b))
        val sigAudioOnly = queueSignature(listOf(a, b))
        assertEquals(sigAudioOnly, sigWithVideo)

        // Sort order change invalidates signature.
        assertNotEquals(sigAudioOnly, queueSignature(listOf(b, a)))
        // Added/removed item invalidates signature.
        assertNotEquals(sigAudioOnly, queueSignature(listOf(a, b, audioDownload("c"))))
        // Metadata or URI edit invalidates signature.
        assertNotEquals(sigAudioOnly, queueSignature(listOf(a.copy(title = "Renamed"), b)))
        assertNotEquals(sigAudioOnly, queueSignature(listOf(a.copy(mediaUri = "content://new/a"), b)))
        assertNotEquals(sigAudioOnly, queueSignature(listOf(a.copy(downloadedItems = 4), b)))
    }

    @Test
    fun findSameQueueSeekIndex_hitsFastPathWhenTrackedSignatureAndTimelineMatch() {
        val downloads = listOf(
            audioDownload("s1"),
            audioDownload("alb", downloadedItems = 3),
            audioDownload("s2"),
        )
        val sig = queueSignature(downloads)
        val mediaIds = listOf("s1", "alb", "alb#1", "alb#2", "s2")

        assertEquals(
            0,
            findSameQueueSeekIndex(sig, "s1", shuffle = false, sig, mediaIds, mediaIds),
        )
        assertEquals(
            3,
            findSameQueueSeekIndex(sig, "alb#2", shuffle = false, sig, mediaIds, mediaIds),
        )
        assertEquals(
            4,
            findSameQueueSeekIndex(sig, "s2", shuffle = false, sig, mediaIds, mediaIds),
        )
    }

    @Test
    fun findSameQueueSeekIndex_rejectsShuffleNullStartFilterSortOrQueueMutations() {
        val a = audioDownload("a")
        val b = audioDownload("b")
        val c = audioDownload("c")
        val sig = queueSignature(listOf(a, b, c))
        val mediaIds = listOf("a", "b", "c")

        // Shuffle always rebuilds / reshuffles.
        assertEquals(-1, findSameQueueSeekIndex(sig, "b", shuffle = true, sig, mediaIds, mediaIds))
        // Null startId does not use same-queue seek fast path.
        assertEquals(-1, findSameQueueSeekIndex(sig, null, shuffle = false, sig, mediaIds, mediaIds))
        // Filter change (subset).
        assertEquals(
            -1,
            findSameQueueSeekIndex(queueSignature(listOf(a, c)), "c", shuffle = false, sig, mediaIds, mediaIds),
        )
        // Sort change (reordered).
        assertEquals(
            -1,
            findSameQueueSeekIndex(queueSignature(listOf(c, b, a)), "b", shuffle = false, sig, mediaIds, mediaIds),
        )
        // New download added to library.
        assertEquals(
            -1,
            findSameQueueSeekIndex(
                queueSignature(listOf(a, b, c, audioDownload("d"))),
                "b",
                shuffle = false,
                sig,
                mediaIds,
                mediaIds,
            ),
        )
        // Controller timeline mutated (e.g. user dragged or removed an item in QueueSheet).
        assertEquals(
            -1,
            findSameQueueSeekIndex(sig, "b", shuffle = false, sig, mediaIds, listOf("b", "a", "c")),
        )
        assertEquals(
            -1,
            findSameQueueSeekIndex(sig, "b", shuffle = false, sig, mediaIds, listOf("a", "b")),
        )
    }

    @Test
    fun findSameQueueSeekIndex_matchesRestoredControllerBeforeFirstPlay() {
        val downloads = listOf(
            audioDownload("s1"),
            audioDownload("alb", downloadedItems = 3),
            audioDownload("s2"),
        )
        val sig = queueSignature(downloads)
        val restoredIds = listOf("s1", "alb", "alb#1", "alb#2", "s2")

        // activeSignature is null after process restart before first MusicPlayer.play() call.
        assertEquals(
            4,
            findSameQueueSeekIndex(sig, "s2", shuffle = false, null, null, restoredIds),
        )
        assertEquals(
            2,
            findSameQueueSeekIndex(sig, "alb#1", shuffle = false, null, null, restoredIds),
        )

        // Rejects if an album grew from 1 item to 3 items since restore.
        assertFalse(
            restoredQueueMatchesSignature(sig, listOf("s1", "alb", "s2")),
        )
        // Rejects if non-contiguous duplicate base ids exist.
        assertFalse(
            restoredQueueMatchesSignature(
                queueSignature(listOf(audioDownload("s1"), audioDownload("s2"))),
                listOf("s1", "s2", "s1"),
            ),
        )
        // Rejects if order differs or extra tracks remain.
        assertFalse(restoredQueueMatchesSignature(sig, listOf("s2", "alb", "alb#1", "alb#2", "s1")))
        assertFalse(restoredQueueMatchesSignature(sig, restoredIds + "extra"))
    }

    @Test
    fun findTargetMediaIndex_handlesExactExpandedAndMissingTrackIds() {
        val ids = listOf("s1", "alb#1", "alb#2", "s2")
        // Exact match.
        assertEquals(3, findTargetMediaIndex(ids, "s2"))
        assertEquals(2, findTargetMediaIndex(ids, "alb#2"))
        // Base id matches first expanded track when index 0 was non-audio (e.g. .lrc).
        assertEquals(1, findTargetMediaIndex(ids, "alb"))
        // Specific sub-track that is missing does not fall back to another track.
        assertEquals(-1, findTargetMediaIndex(ids, "alb#9"))
        assertEquals(-1, findTargetMediaIndex(ids, "unknown"))
    }

    // --- Target download resolution --------------------------------------------------------------

    @Test
    fun resolveTargetDownloadIndex_coversExactSubTrackShuffleAndFallbacks() {
        val list = listOf(
            audioDownload("d1"),
            audioDownload("alb", downloadedItems = 4),
            audioDownload("d3"),
        )
        assertEquals(0, resolveTargetDownloadIndex(list, "d1", shuffle = false))
        assertEquals(1, resolveTargetDownloadIndex(list, "alb#3", shuffle = false))
        assertEquals(0, resolveTargetDownloadIndex(list, null, shuffle = false))
        assertEquals(2, resolveTargetDownloadIndex(list, null, shuffle = true, randomIndex = { 2 }))
        // Unknown startId falls back to index 0.
        assertEquals(0, resolveTargetDownloadIndex(list, "missing", shuffle = false))
        assertEquals(-1, resolveTargetDownloadIndex(emptyList(), "d1", shuffle = false))
    }

    // --- Before/after splice partitioning --------------------------------------------------------

    @Test
    fun partitionForSplice_middleAnchorReconstructsFullQueueInPlace() {
        val fullQueue = listOf("s0", "s1", "s2", "s3", "s4")
        val plan = partitionForSplice(fullQueue, anchorId = "s2") { it }
        assertNotNull(plan)
        plan!!
        assertEquals(listOf("s0", "s1"), plan.before)
        assertEquals(2, plan.anchorIndex)
        assertEquals("s2", plan.anchor)
        assertEquals(listOf("s3", "s4"), plan.after)

        // Simulate MediaController timeline: starts with [anchor], splice before at 0 and after at before.size + 1.
        val timeline = mutableListOf(plan.anchor)
        var playingIndex = 0
        if (plan.before.isNotEmpty()) {
            timeline.addAll(0, plan.before)
            playingIndex += plan.before.size
        }
        if (plan.after.isNotEmpty()) {
            timeline.addAll(plan.before.size + 1, plan.after)
        }
        assertEquals(fullQueue, timeline)
        assertEquals(2, playingIndex)
        assertEquals("s2", timeline[playingIndex])
    }

    @Test
    fun partitionForSplice_handlesFirstLastSingleStaleAlbumAndMissingAnchor() {
        val queue = listOf("a", "b", "c")

        val first = partitionForSplice(queue, "a") { it }!!
        assertTrue(first.before.isEmpty())
        assertEquals(0, first.anchorIndex)
        assertEquals(listOf("b", "c"), first.after)

        val last = partitionForSplice(queue, "c") { it }!!
        assertEquals(listOf("a", "b"), last.before)
        assertEquals(2, last.anchorIndex)
        assertTrue(last.after.isEmpty())

        val single = partitionForSplice(listOf("only"), "only") { it }!!
        assertTrue(single.before.isEmpty())
        assertEquals(0, single.anchorIndex)
        assertTrue(single.after.isEmpty())

        // Stale single-item snapshot that expanded into an album keeps track 0 playing while
        // splicing track #1 and #2 seamlessly into after.
        val expandedQueue = listOf("prev", "alb", "alb#1", "alb#2", "next")
        val expanded = partitionForSplice(expandedQueue, "alb") { it }!!
        assertEquals(listOf("prev"), expanded.before)
        assertEquals(1, expanded.anchorIndex)
        assertEquals(listOf("alb#1", "alb#2", "next"), expanded.after)

        // Deleted/missing anchor returns null so caller falls back to full setMediaItems.
        assertNull(partitionForSplice(queue, "deleted") { it })
    }

    // --- Generation guard staleness --------------------------------------------------------------

    @Test
    fun playGenerationGuard_invalidatesStaleTapsAndStopClear() {
        val guard = PlayGenerationGuard()

        val tapA = guard.next()
        assertTrue(guard.isCurrent(tapA))

        val tapB = guard.next()
        assertTrue(tapB > tapA)
        assertFalse(guard.isCurrent(tapA))
        assertTrue(guard.isCurrent(tapB))

        val tapC = guard.next()
        assertTrue(tapC > tapB)
        assertFalse(guard.isCurrent(tapA))
        assertFalse(guard.isCurrent(tapB))
        assertTrue(guard.isCurrent(tapC))

        // stop() / clearQueue() invalidates any in-flight background splice.
        val invalidated = guard.invalidate()
        assertTrue(invalidated > tapC)
        assertFalse(guard.isCurrent(tapC))

        // Subsequent tap gets a strictly newer generation.
        val tapD = guard.next()
        assertTrue(tapD > invalidated)
        assertTrue(guard.isCurrent(tapD))
        assertFalse(guard.isCurrent(tapC))
    }

    // --- Playlist song cache key & track ID helpers ----------------------------------------------

    @Test
    fun playlistCacheKeyAndTrackId_preserveFirstTrackIdAndDistinctKeys() {
        assertEquals("alb", playlistTrackId("alb", 0))
        assertEquals("alb#1", playlistTrackId("alb", 1))
        assertEquals("alb#12", playlistTrackId("alb", 12))

        val key1 = playlistSongCacheKey("alb", "content://media/audio/10")
        val key2 = playlistSongCacheKey("alb", "content://media/audio/11")
        val keyOtherDownload = playlistSongCacheKey("alb2", "content://media/audio/10")
        assertNotEquals(key1, key2)
        assertNotEquals(key1, keyOtherDownload)
    }
}
