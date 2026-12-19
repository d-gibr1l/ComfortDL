package com.comfort.app.ui.main

import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import com.comfort.app.util.MediaShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySortAndSelectionTest {

    private fun item(
        id: String,
        title: String = "Item $id",
        url: String = "https://example.com/$id",
        thumbnailPath: String? = null,
        mediaUri: String? = null,
        downloadPath: String = "",
        status: DownloadStatus = DownloadStatus.FINISHED,
        isAudio: Boolean = false,
        outputFormat: String? = null,
        totalBytes: Long = 0L,
        dateAdded: Long = 1_000L,
        finishedAt: Long? = dateAdded,
    ) = DownloadEntity(
        id = id,
        url = url,
        title = title,
        thumbnailPath = thumbnailPath,
        status = status,
        progress = 1f,
        downloadedItems = 1,
        totalItems = 1,
        speedMbs = 0f,
        etaSeconds = 0L,
        errorMessage = null,
        dateAdded = dateAdded,
        downloadPath = downloadPath,
        totalBytes = totalBytes,
        outputFormat = outputFormat,
        finishedAt = finishedAt,
        mediaUri = mediaUri,
        isAudio = isAudio,
    )

    @Test
    fun classifyLibraryFileType_identifiesAllCategoriesAccurately() {
        val audio = item(
            id = "a1",
            isAudio = true,
            mediaUri = "content://media/external/audio/media/1",
            thumbnailPath = "file:///cache/cover.jpg",
        )
        assertEquals(LibraryFileType.AUDIO, classifyLibraryFileType(audio, MediaShape(1f, 180_000L)))

        val comicByMedia = item(
            id = "c1",
            mediaUri = "file:///storage/emulated/0/Download/Comics/ch01.cbz",
            thumbnailPath = "file:///cache/cover.jpg",
        )
        assertEquals(LibraryFileType.COMIC, classifyLibraryFileType(comicByMedia, MediaShape(0.7f, null)))

        val comicByDownloadPath = item(
            id = "c2",
            mediaUri = "content://media/external/file/42",
            downloadPath = "/storage/emulated/0/Download/Comics/Chapter_02.CBZ?raw=1",
        )
        assertEquals(LibraryFileType.COMIC, classifyLibraryFileType(comicByDownloadPath, null))

        val videoByShape = item(
            id = "v1",
            thumbnailPath = "content://media/external/file/10",
        )
        assertEquals(LibraryFileType.VIDEO, classifyLibraryFileType(videoByShape, MediaShape(16f / 9f, 45_000L)))

        val videoByExtension = item(
            id = "v2",
            mediaUri = "file:///data/user/0/com.comfort.app/files/private/clip.mp4",
        )
        assertEquals(LibraryFileType.VIDEO, classifyLibraryFileType(videoByExtension, null))

        val videoByMediaStoreUri = item(
            id = "v3",
            thumbnailPath = "content://media/external/video/media/99",
        )
        assertEquals(LibraryFileType.VIDEO, classifyLibraryFileType(videoByMediaStoreUri, null))

        val deletedVideoByOutputFormat = item(
            id = "v4",
            status = DownloadStatus.DELETED,
            outputFormat = "MP4",
        )
        assertEquals(LibraryFileType.VIDEO, classifyLibraryFileType(deletedVideoByOutputFormat, null))

        val photoByExtension = item(
            id = "p1",
            thumbnailPath = "file:///storage/emulated/0/Pictures/photo.jpg",
            outputFormat = "MKV",
        )
        assertEquals(LibraryFileType.PHOTO, classifyLibraryFileType(photoByExtension, null))

        val photoByShapeEvenWithVideoOutputFormat = item(
            id = "p2",
            thumbnailPath = "content://media/external/file/20",
            outputFormat = "MP4",
        )
        assertEquals(LibraryFileType.PHOTO, classifyLibraryFileType(photoByShapeEvenWithVideoOutputFormat, MediaShape(1.5f, null)))

        val gifOutputPhoto = item(
            id = "p3",
            thumbnailPath = "content://media/external/images/media/33",
            outputFormat = "GIF",
        )
        assertEquals(LibraryFileType.PHOTO, classifyLibraryFileType(gifOutputPhoto, null))

        val genericVisualPhoto = item(
            id = "p4",
            thumbnailPath = "content://media/external/images/media/34",
        )
        assertEquals(LibraryFileType.PHOTO, classifyLibraryFileType(genericVisualPhoto, null))

        val deletedUnknown = item(
            id = "o1",
            status = DownloadStatus.DELETED,
        )
        assertEquals(LibraryFileType.OTHER, classifyLibraryFileType(deletedUnknown, null))
    }

    @Test
    fun sortLibraryItems_byFileType_ordersCategoriesAndKeepsTiesNewestFirst() {
        val oldVideo = item(id = "v_old", mediaUri = "file:///clip1.mp4", finishedAt = 100L)
        val newVideo = item(id = "v_new", mediaUri = "file:///clip2.mkv", finishedAt = 500L)
        val oldPhoto = item(id = "p_old", thumbnailPath = "file:///pic1.png", finishedAt = 200L)
        val newPhoto = item(id = "p_new", thumbnailPath = "file:///pic2.jpg", finishedAt = 600L)
        val oldAudio = item(id = "a_old", isAudio = true, finishedAt = 150L)
        val newAudio = item(id = "a_new", isAudio = true, finishedAt = 700L)
        val comic = item(id = "c1", mediaUri = "file:///ch1.cbz", finishedAt = 300L)
        val other = item(id = "o1", status = DownloadStatus.DELETED, finishedAt = 400L)

        val shuffled = listOf(other, oldAudio, oldPhoto, comic, oldVideo, newAudio, newVideo, newPhoto)

        // Default order (no picks): Videos, Photos, Audio, Comics, Other (ties newest-first).
        val defaultOrder = sortLibraryItems(shuffled, LibrarySort.FILE_TYPE).map { it.id }
        assertEquals(
            listOf("v_new", "v_old", "p_new", "p_old", "a_new", "a_old", "c1", "o1"),
            defaultOrder,
        )

        // Custom 1→2→3 picks: Photos #1, Audio #2 (Videos automatically #3).
        val photosThenAudio = sortLibraryItems(
            shuffled,
            LibrarySort.FILE_TYPE,
            fileTypePicks = listOf(LibraryFileType.PHOTO, LibraryFileType.AUDIO),
        ).map { it.id }
        assertEquals(
            listOf("p_new", "p_old", "a_new", "a_old", "v_new", "v_old", "c1", "o1"),
            photosThenAudio,
        )

        // Reversed puts Audio → Photos → Videos (Comics/Other still after the 3 primary types).
        val reversedDefault = sortLibraryItems(shuffled, LibrarySort.FILE_TYPE_DESC).map { it.id }
        assertEquals(
            listOf("a_new", "a_old", "p_new", "p_old", "v_new", "v_old", "c1", "o1"),
            reversedDefault,
        )
    }

    @Test
    fun toggleFileTypePick_buildsUnpicksAndResetsOrderedPriority() {
        // Switching in from another sort starts fresh with the tapped type as #1.
        assertEquals(
            listOf(LibraryFileType.VIDEO),
            toggleFileTypePick(
                currentPicks = listOf(LibraryFileType.PHOTO, LibraryFileType.AUDIO),
                tapped = LibraryFileType.VIDEO,
                isFileTypeSortActive = false,
            ),
        )
        // Picking 1 → 2 → 3 appends in tap order.
        val step1 = toggleFileTypePick(emptyList(), LibraryFileType.VIDEO, isFileTypeSortActive = true)
        assertEquals(listOf(LibraryFileType.VIDEO), step1)
        val step2 = toggleFileTypePick(step1, LibraryFileType.AUDIO, isFileTypeSortActive = true)
        assertEquals(listOf(LibraryFileType.VIDEO, LibraryFileType.AUDIO), step2)
        // Tapping an already-picked chip (< 3 picks) unpicks it and shifts remaining up.
        val unpicked = toggleFileTypePick(step2, LibraryFileType.VIDEO, isFileTypeSortActive = true)
        assertEquals(listOf(LibraryFileType.AUDIO), unpicked)
        // Picking all 3 then tapping again starts fresh from #1.
        val step3 = toggleFileTypePick(step2, LibraryFileType.PHOTO, isFileTypeSortActive = true)
        assertEquals(listOf(LibraryFileType.VIDEO, LibraryFileType.AUDIO, LibraryFileType.PHOTO), step3)
        val fresh = toggleFileTypePick(step3, LibraryFileType.PHOTO, isFileTypeSortActive = true)
        assertEquals(listOf(LibraryFileType.PHOTO), fresh)
    }

    @Test
    fun nextLibrarySortOnPick_switchesToUsualOrderOrTogglesSelected() {
        assertEquals(LibrarySort.NAME, nextLibrarySortOnPick(LibrarySort.DATE_NEWEST, LibrarySortKey.NAME))
        assertEquals(LibrarySort.NAME_DESC, nextLibrarySortOnPick(LibrarySort.NAME, LibrarySortKey.NAME))
        assertEquals(LibrarySort.NAME, nextLibrarySortOnPick(LibrarySort.NAME_DESC, LibrarySortKey.NAME))

        assertEquals(LibrarySort.FILE_TYPE, nextLibrarySortOnPick(LibrarySort.NAME_DESC, LibrarySortKey.FILE_TYPE))
        assertEquals(LibrarySort.FILE_TYPE_DESC, nextLibrarySortOnPick(LibrarySort.FILE_TYPE, LibrarySortKey.FILE_TYPE))
        assertEquals(LibrarySort.FILE_TYPE, nextLibrarySortOnPick(LibrarySort.FILE_TYPE_DESC, LibrarySortKey.FILE_TYPE))
    }

    @Test
    fun formatLibraryFastScrollLabel_fileTypeReturnsCategoryLabel() {
        val labels = mapOf(
            LibraryFileType.VIDEO to "Videos",
            LibraryFileType.PHOTO to "Photos",
            LibraryFileType.AUDIO to "Audio",
            LibraryFileType.COMIC to "Comics",
            LibraryFileType.OTHER to "Other",
        )
        val lookup: (LibraryFileType) -> String = { labels.getValue(it) }

        val video = item(id = "v", thumbnailPath = "content://media/external/file/1")
        val photo = item(id = "p", thumbnailPath = "file:///pic.webp")
        val audio = item(id = "a", isAudio = true)
        val comic = item(id = "c", mediaUri = "file:///vol1.cbz")
        val other = item(id = "o", status = DownloadStatus.DELETED)

        assertEquals(
            "Videos",
            formatLibraryFastScrollLabel(
                item = video,
                sort = LibrarySort.FILE_TYPE,
                nowMs = 10_000L,
                todayLabel = "Today",
                yesterdayLabel = "Yesterday",
                shape = MediaShape(16f / 9f, 12_000L),
                fileTypeLabel = lookup,
            ),
        )
        assertEquals(
            "Photos",
            formatLibraryFastScrollLabel(photo, LibrarySort.FILE_TYPE_DESC, 10_000L, "Today", "Yesterday", null, lookup),
        )
        assertEquals(
            "Audio",
            formatLibraryFastScrollLabel(audio, LibrarySort.FILE_TYPE, 10_000L, "Today", "Yesterday", null, lookup),
        )
        assertEquals(
            "Comics",
            formatLibraryFastScrollLabel(comic, LibrarySort.FILE_TYPE, 10_000L, "Today", "Yesterday", null, lookup),
        )
        assertEquals(
            "Other",
            formatLibraryFastScrollLabel(other, LibrarySort.FILE_TYPE, 10_000L, "Today", "Yesterday", null, lookup),
        )
    }

    @Test
    fun selectAllAndDeselectAll_operateAgainstVisibleItems() {
        val visible = listOf("1", "2", "3")

        assertFalse(isAllLibraryItemsSelected(setOf("1"), visible))
        assertEquals(setOf("1", "2", "3"), toggleSelectAllLibraryIds(setOf("1"), visible))

        assertTrue(isAllLibraryItemsSelected(setOf("1", "2", "3"), visible))
        assertEquals(emptySet<String>(), toggleSelectAllLibraryIds(setOf("1", "2", "3"), visible))

        // Filtered visible list: if all currently visible items are selected, toggling deselects all.
        assertTrue(isAllLibraryItemsSelected(setOf("1", "2", "3", "hidden"), visible))
        assertEquals(emptySet<String>(), toggleSelectAllLibraryIds(setOf("1", "2", "3", "hidden"), visible))

        // Empty visible list never counts as all selected and clears selection safely.
        assertFalse(isAllLibraryItemsSelected(setOf("stale"), emptyList()))
        assertEquals(emptySet<String>(), toggleSelectAllLibraryIds(setOf("stale"), emptyList()))
    }
}
