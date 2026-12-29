package com.comfort.app.util

import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageUsageTest {

    private fun download(id: String, url: String, bytes: Long): DownloadEntity = DownloadEntity(
        id = id,
        url = url,
        title = id,
        thumbnailPath = null,
        status = DownloadStatus.FINISHED,
        progress = 1f,
        downloadedItems = 1,
        totalItems = 1,
        speedMbs = 0f,
        etaSeconds = 0L,
        errorMessage = null,
        dateAdded = 0L,
        totalBytes = bytes,
    )

    @Test
    fun summarizeSitesGroupsCanonicalDomainsAndSortsByBytesDescending() {
        val items = listOf(
            download("1", "https://youtu.be/abc", 50_000_000L),
            download("2", "https://www.youtube.com/watch?v=def", 70_000_000L),
            download("3", "https://www.instagram.com/reel/123/", 200_000_000L),
            download("4", "https://x.com/user/status/1", 10_000_000L),
            download("5", "https://twitter.com/user/status/2", 15_000_000L),
        )
        val sites = StorageUsage.summarizeSites(items)
        assertEquals(3, sites.size)
        assertEquals("Instagram", sites[0].siteName)
        assertEquals(200_000_000L, sites[0].bytes)
        assertEquals(1, sites[0].itemCount)

        assertEquals("YouTube", sites[1].siteName)
        assertEquals(120_000_000L, sites[1].bytes)
        assertEquals(2, sites[1].itemCount)

        assertEquals("X", sites[2].siteName)
        assertEquals(25_000_000L, sites[2].bytes)
        assertEquals(2, sites[2].itemCount)
    }

    @Test
    fun normalizedBarFractionsEnforceLegibleFloorAndSumToOne() {
        assertEquals(listOf(0f, 0f, 0f, 0f), StorageUsage.normalizedBarFractions(listOf(0L, 0L, 0L, 0L)))

        val fracs = StorageUsage.normalizedBarFractions(listOf(10_000_000_000L, 0L, 50_000_000L, 1_000L))
        assertEquals(4, fracs.size)
        assertEquals(0f, fracs[1], 1e-6f)
        assertTrue("tiny non-zero segment stays visible", fracs[3] >= 0.03f)
        assertEquals(1f, fracs.sum(), 1e-5f)
    }
}
