package com.comfort.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
    @Test fun majorityAndTiedImagesUsePickerEvenWithFourPlusVideos() {
        // 5 images + 4 videos (> 50% images) -> multiple-picture configure sheet (Picker).
        assertFalse(listing("a.mp4", "b.mp4", "c.mp4", "d.mp4", "e.jpg", "f.jpg", "g.jpg", "h.jpg", "i.jpg").shouldUsePreviewSheet(url))
        // 4 images + 4 videos (exact 50/50 tie) -> also opens Picker consistently with 1+1, 2+2, 3+3.
        assertFalse(listing("a.mp4", "b.mp4", "c.mp4", "d.mp4", "e.jpg", "f.jpg", "g.jpg", "h.jpg").shouldUsePreviewSheet(url))
        // 3 images + 4 videos (strict majority videos, 4+ videos) -> video configure sheet (Preview).
        assertTrue(listing("a.mp4", "b.mp4", "c.mp4", "d.mp4", "e.jpg", "f.jpg", "g.jpg").shouldUsePreviewSheet(url))
    }
    @Test fun isMixedPhotoVideo_trueOnlyWhenBothPresent() {
        assertFalse(listing().isMixedPhotoVideo())
        assertFalse(listing("a.jpg", "b.jpg").isMixedPhotoVideo())
        assertFalse(listing("a.mp4", "b.mp4").isMixedPhotoVideo())
        assertTrue(listing("a.mp4", "b.jpg").isMixedPhotoVideo())
        assertTrue(listing("a.mp4", "b.mp4", "c.mp4", "d.mp4", "e.jpg").isMixedPhotoVideo())
    }
    @Test fun toPreviewInfo_convertsMixedListingSynchronously() {
        val mixed = listing("a.jpg", "b.mp4", "c.jpg")
        val preview = mixed.toPreviewInfo()
        assertNotNull(preview)
        assertEquals(3, preview!!.tracks.size)
        assertEquals(false, preview.tracks[0].isVideo)
        assertEquals(true, preview.tracks[1].isVideo)
        assertEquals(false, preview.tracks[2].isVideo)
    }
    @Test fun picturesOnly() = assertFalse(listing("a.jpg", "b.jpg").shouldUsePreviewSheet(url))
    @Test fun nothing() = assertFalse(listing().shouldUsePreviewSheet(url))
}
