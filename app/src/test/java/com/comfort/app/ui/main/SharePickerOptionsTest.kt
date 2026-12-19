package com.comfort.app.ui.main

import com.comfort.app.data.ImageSaveFormat
import com.comfort.app.util.GalleryItem
import org.junit.Assert.assertEquals
import org.junit.Test

class SharePickerOptionsTest {

    @Test
    fun partitionGalleryItemNums_splitsPhotosAndVideosAccurately() {
        val items = listOf(
            GalleryItem(num = 1, url = "https://example.com/1", filename = "a.jpg", title = null, listIndex = 0),
            GalleryItem(num = 2, url = "https://example.com/2", filename = "b.mp4", title = null, listIndex = 1),
            GalleryItem(num = 3, url = "https://example.com/3", filename = "c.webp", title = null, listIndex = 2),
            GalleryItem(num = 4, url = "https://example.com/4", filename = "d.mkv", title = null, listIndex = 3),
            GalleryItem(num = 5, url = "https://example.com/5", filename = null, title = null, listIndex = 4),
        )
        val (photos, videos) = partitionGalleryItemNums(items)
        assertEquals(setOf(1, 3, 5), photos)
        assertEquals(setOf(2, 4), videos)
    }

    @Test
    fun activeSharePickerOptionCount_countsEveryActiveOverride() {
        assertEquals(
            0,
            activeSharePickerOptionCount(
                isPrivate = false,
                incognito = false,
                imageSaveFormat = ImageSaveFormat.ORIGINAL,
                filenameTemplate = null,
                commandCount = 0,
            ),
        )
        assertEquals(
            2,
            activeSharePickerOptionCount(
                isPrivate = true,
                incognito = false,
                imageSaveFormat = ImageSaveFormat.ORIGINAL,
                filenameTemplate = "{title}.{ext}",
                commandCount = 0,
            ),
        )
        assertEquals(
            4,
            activeSharePickerOptionCount(
                isPrivate = false,
                incognito = true,
                imageSaveFormat = ImageSaveFormat.CBZ,
                filenameTemplate = "{id}",
                commandCount = 2,
            ),
        )
    }

    @Test
    fun imageSaveFormat_roundTripsStoredValuesAndIgnoresVideoContainers() {
        assertEquals(ImageSaveFormat.ORIGINAL, ImageSaveFormat.fromStored(null))
        assertEquals(ImageSaveFormat.ORIGINAL, ImageSaveFormat.fromStored("MP4"))
        assertEquals(ImageSaveFormat.ORIGINAL, ImageSaveFormat.fromStored("MKV"))
        assertEquals(ImageSaveFormat.JPG, ImageSaveFormat.fromStored(ImageSaveFormat.JPG.storedValue))
        assertEquals(ImageSaveFormat.PNG, ImageSaveFormat.fromStored(ImageSaveFormat.PNG.storedValue))
        assertEquals(ImageSaveFormat.WEBP, ImageSaveFormat.fromStored(ImageSaveFormat.WEBP.storedValue))
        assertEquals(ImageSaveFormat.CBZ, ImageSaveFormat.fromStored(ImageSaveFormat.CBZ.storedValue))
    }

    @Test
    fun toggleQuickFilterSelection_secondTapRestoresPriorSelection() {
        val photos = setOf(1, 3)
        val videos = setOf(2, 4)
        val all = setOf(1, 2, 3, 4)
        val custom = setOf(1, 2)

        // First tap on Photos saves custom selection and picks Photos.
        val (sel1, saved1) = toggleQuickFilterSelection(custom, photos, videos, all, null)
        assertEquals(photos, sel1)
        assertEquals(custom, saved1)

        // Switching to Videos preserves the original pre-filter custom selection.
        val (sel2, saved2) = toggleQuickFilterSelection(sel1, videos, photos, all, saved1)
        assertEquals(videos, sel2)
        assertEquals(custom, saved2)

        // Tapping Videos a second time undoes the filter back to custom selection.
        val (sel3, saved3) = toggleQuickFilterSelection(sel2, videos, photos, all, saved2)
        assertEquals(custom, sel3)
        assertEquals(null, saved3)

        // Second tap with no saved prior selection falls back to selecting all items.
        val (sel4, saved4) = toggleQuickFilterSelection(photos, photos, videos, all, null)
        assertEquals(all, sel4)
        assertEquals(null, saved4)
    }
}
