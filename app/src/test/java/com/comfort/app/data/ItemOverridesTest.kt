package com.comfort.app.data

import com.comfort.app.ui.main.SheetSettings
import com.comfort.app.ui.main.itemNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ItemOverridesTest {
    private fun download(itemFilter: String?, itemSettings: String?) = DownloadEntity(
        id = "d", url = "https://example.com/p", title = "p", thumbnailPath = null, status = DownloadStatus.QUEUED, progress = 0f,
        downloadedItems = 0, totalItems = 5, speedMbs = 0f, etaSeconds = 0, errorMessage = null, dateAdded = 0,
        itemFilter = itemFilter, itemSettings = itemSettings, videoQuality = "P720", outputFormat = "MKV",
    )

    private val gif = ItemSettings(videoQuality = "P1080", outputFormat = "GIF", clipRange = "00:01-00:04")

    @Test
    fun `settings survive a round trip`() {
        val text = ItemOverrides.encode(mapOf(2 to gif))!!
        assertEquals(mapOf(2 to gif), ItemOverrides.decode(text))
        assertNull(ItemOverrides.encode(emptyMap()))
        assertEquals(emptyMap<Int, ItemSettings>(), ItemOverrides.decode("not json"))
    }

    @Test
    fun `the rest run first on the download's settings, then each item alone on its own`() {
        val runs = ItemOverrides.passes(download("num in {1,2,3,4,5}", ItemOverrides.encode(mapOf(2 to gif))))!!
        assertEquals(2, runs.size)
        assertEquals("num in {1,3,4,5}", runs[0].itemFilter)
        assertEquals("P720", runs[0].videoQuality)
        assertEquals("MKV", runs[0].outputFormat)
        assertEquals("num in {2}", runs[1].itemFilter)
        assertEquals("P1080", runs[1].videoQuality)
        assertEquals("GIF", runs[1].outputFormat)
        assertEquals("00:01-00:04", runs[1].clipRange)
        runs.forEach { assertNull(it.itemSettings) }
    }

    @Test
    fun `an item no longer selected, or all items with their own, or nothing to split`() {
        assertNull(ItemOverrides.passes(download("num in {1,3}", ItemOverrides.encode(mapOf(2 to gif)))))
        val all = ItemOverrides.passes(download("num in {2}", ItemOverrides.encode(mapOf(2 to gif))))!!
        assertEquals(listOf("num in {2}"), all.map { it.itemFilter })
        assertNull(ItemOverrides.passes(download(null, ItemOverrides.encode(mapOf(2 to gif)))))
        assertNull(ItemOverrides.passes(download("num in {1,2}", null)))
    }

    @Test
    fun `the row's label names what differs`() {
        val base = SheetSettings(VideoQuality.P720, OutputFormat.MKV, AudioFormat.ORIGINAL, null, null, false, emptyList(), emptyList(), false, null)
        assertEquals("GIF", itemNote(base.copy(outputFormat = OutputFormat.GIF), base, "Trimmed", "Own settings"))
        assertEquals("GIF · Trimmed", itemNote(base.copy(outputFormat = OutputFormat.GIF, segmentsEdited = true), base, "Trimmed", "Own settings"))
        assertEquals("Own settings", itemNote(base.copy(saveThumbnail = true), base, "Trimmed", "Own settings"))
        assertNull(itemNote(base, base, "Trimmed", "Own settings"))
    }
}
