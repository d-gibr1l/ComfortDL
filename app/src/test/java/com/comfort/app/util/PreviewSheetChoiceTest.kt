package com.comfort.app.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which sheet a listing opens (shouldUsePreviewSheet): the preview for videos, the picker's grid
 * for pictures with a few videos among them. */
class PreviewSheetChoiceTest {
    private fun listing(vararg names: String) =
        ListingResult(names.mapIndexed { i, n -> GalleryItem(num = i + 1, url = "https://example.com/$n", filename = n, title = null, listIndex = i) })

    private val url = "https://example.com/post"

    @Test fun oneVideo() = assertTrue(listing("a.mp4").shouldUsePreviewSheet(url))
    @Test fun twoOrThreeVideosAlone() {
        assertTrue(listing("a.mp4", "b.mp4").shouldUsePreviewSheet(url))
        assertTrue(listing("a.mp4", "b.mp4", "c.mp4").shouldUsePreviewSheet(url))
    }
    @Test fun aFewVideosAmongPictures() {
        assertFalse(listing("a.mp4", "b.jpg").shouldUsePreviewSheet(url))
        assertFalse(listing("a.mp4", "b.mp4", "c.jpg", "d.jpg").shouldUsePreviewSheet(url))
    }
    @Test fun fourVideosAmongPictures() = assertTrue(listing("a.mp4", "b.mp4", "c.mp4", "d.mp4", "e.jpg").shouldUsePreviewSheet(url))
    @Test fun picturesOnly() = assertFalse(listing("a.jpg", "b.jpg").shouldUsePreviewSheet(url))
    @Test fun nothing() = assertFalse(listing().shouldUsePreviewSheet(url))
}
