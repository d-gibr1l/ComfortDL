package com.comfort.app.ui.main

import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueProgressTest {
    private fun entity(
        totalItems: Int = 0,
        downloadedItems: Int = 0,
        expectedBytes: Long = 0,
        totalBytes: Long = 0,
        liveBytes: Long = 0,
    ) = DownloadEntity(
        id = "d1",
        url = "https://example.com/post",
        title = "Post",
        thumbnailPath = null,
        status = DownloadStatus.RUNNING,
        progress = 0f,
        downloadedItems = downloadedItems,
        totalItems = totalItems,
        speedMbs = 1f,
        etaSeconds = 0,
        errorMessage = null,
        dateAdded = 0,
        totalBytes = totalBytes,
        expectedBytes = expectedBytes,
        liveBytes = liveBytes,
    )

    @Test
    fun sizedWholeBeatsSongProgressSoMultiVideoBarDoesNotResetPerItem() {
        // 3 videos with 30 MB combined total: video 1 (10 MB) finished and held, video 2 halfway (5 MB).
        val item = entity(totalItems = 3, downloadedItems = 1, expectedBytes = 30_000_000, totalBytes = 0, liveBytes = 15_000_000)
        val p = computeRunningCardProgress(item, currentItemName = "Video 2", sizedWhole = true, heldNow = 10_000_000)
        assertFalse(p.songProgress)
        assertNull(p.itemProgress)
        assertEquals(0.5f, p.byteProgress!!, 0.001f)
    }

    @Test
    fun playlistWithoutWholeSizeUsesPerSongProgress() {
        val item = entity(totalItems = 5, downloadedItems = 1, expectedBytes = 4_000_000, totalBytes = 0, liveBytes = 12_000_000)
        val p = computeRunningCardProgress(item, currentItemName = "Song 2", sizedWhole = false, heldNow = 10_000_000)
        assertTrue(p.songProgress)
        assertEquals(0.5f, p.byteProgress!!, 0.001f)
    }

    @Test
    fun unknownMultiItemTotalStaysIndeterminateInsteadOfBouncingBySingleFileSize() {
        // Listing timed out (totalItems=0), 2 files already downloaded, file 3 reporting its own size.
        val item = entity(totalItems = 0, downloadedItems = 2, expectedBytes = 5_000_000, totalBytes = 8_000_000, liveBytes = 1_000_000)
        val p = computeRunningCardProgress(item, currentItemName = null, sizedWhole = false, heldNow = 0)
        assertNull(p.rawProgress)
    }

    @Test
    fun itemProgressClampsDenominatorWhenDownloadedExceedsTotal() {
        val item = entity(totalItems = 3, downloadedItems = 4)
        val p = computeRunningCardProgress(item, currentItemName = null, sizedWhole = false, heldNow = 0)
        assertEquals(1f, p.itemProgress!!, 0.001f)
    }
}
