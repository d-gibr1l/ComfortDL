package com.comfort.app.ui.main

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import com.comfort.app.ui.icons.outlined.CalendarMonth
import com.comfort.app.ui.icons.outlined.PermMedia
import com.comfort.app.ui.icons.outlined.SortByAlpha
import com.comfort.app.ui.icons.outlined.Storage
import androidx.compose.ui.graphics.vector.ImageVector
import com.comfort.app.R
import com.comfort.app.data.ComicSites
import com.comfort.app.data.DownloadEntity
import com.comfort.app.util.MediaShape
import java.util.Locale

/** What the Library sorts by, each with its usual order and the reverse (the sort card's rows). */
internal enum class LibrarySortKey(
    @param:StringRes val label: Int,
    val icon: ImageVector,
    @param:StringRes val usualOrder: Int,
    @param:StringRes val reverseOrder: Int,
) {
    DATE(R.string.sort_date, Icons.Outlined.CalendarMonth, R.string.sort_newest_first, R.string.sort_oldest_first),
    NAME(R.string.sort_name, Icons.Outlined.SortByAlpha, R.string.sort_a_to_z, R.string.sort_z_to_a),
    SIZE(R.string.sort_size, Icons.Outlined.Storage, R.string.sort_largest_first, R.string.sort_smallest_first),
    FILE_TYPE(R.string.sort_file_type, Icons.Outlined.PermMedia, R.string.sort_type_default, R.string.sort_type_reverse),
}

internal enum class LibrarySort(val key: LibrarySortKey, val reversed: Boolean) {
    DATE_NEWEST(LibrarySortKey.DATE, false),
    DATE_OLDEST(LibrarySortKey.DATE, true),
    NAME(LibrarySortKey.NAME, false),
    NAME_DESC(LibrarySortKey.NAME, true),
    SIZE(LibrarySortKey.SIZE, false),
    SIZE_SMALLEST(LibrarySortKey.SIZE, true),
    FILE_TYPE(LibrarySortKey.FILE_TYPE, false),
    FILE_TYPE_DESC(LibrarySortKey.FILE_TYPE, true);

    companion object {
        fun of(key: LibrarySortKey, reversed: Boolean = false): LibrarySort = entries.first { it.key == key && it.reversed == reversed }
    }
}

/** High-level file category for Library "File type" sorting and fast-scroll labels. */
internal enum class LibraryFileType(@param:StringRes val labelRes: Int) {
    VIDEO(R.string.file_type_video),
    PHOTO(R.string.file_type_photo),
    AUDIO(R.string.file_type_audio),
    COMIC(R.string.file_type_comic),
    OTHER(R.string.file_type_other),
}

private val LIBRARY_VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "mov", "m4v", "avi", "flv", "ts", "3gp")
private val LIBRARY_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "heic", "heif", "bmp")
private val LIBRARY_VIDEO_OUTPUT_FORMATS = setOf("mp4", "mkv", "webm", "mov")

private fun cleanLibraryPath(raw: String?): String? =
    raw?.trim()?.substringBefore('?')?.substringBefore('#')?.takeIf { it.isNotBlank() }

private fun libraryPathExtension(raw: String?): String? {
    val clean = cleanLibraryPath(raw) ?: return null
    val segment = clean.substringAfterLast('/').substringAfterLast('\\')
    val dot = segment.lastIndexOf('.')
    if (dot <= 0 || dot == segment.lastIndex) return null
    return segment.substring(dot + 1).lowercase(Locale.ROOT)
}

internal fun classifyLibraryFileType(item: DownloadEntity, shape: MediaShape?): LibraryFileType {
    if (item.isAudio) return LibraryFileType.AUDIO

    val mediaPath = cleanLibraryPath(item.mediaUri)
    val thumbPath = cleanLibraryPath(item.thumbnailPath)
    val downloadPath = cleanLibraryPath(item.downloadPath)

    if (isCbzDownload(item) ||
        ComicSites.isComicFile(mediaPath, null) ||
        ComicSites.isComicFile(thumbPath, null) ||
        ComicSites.isComicFile(downloadPath, null)
    ) {
        return LibraryFileType.COMIC
    }

    val mediaExt = libraryPathExtension(mediaPath)
    val thumbExt = libraryPathExtension(thumbPath)
    val isMediaStoreVideoUri = mediaPath?.lowercase(Locale.ROOT)?.contains("/video/") == true ||
        thumbPath?.lowercase(Locale.ROOT)?.contains("/video/") == true

    if (shape?.durationMs != null ||
        mediaExt in LIBRARY_VIDEO_EXTENSIONS ||
        thumbExt in LIBRARY_VIDEO_EXTENSIONS ||
        isMediaStoreVideoUri
    ) {
        return LibraryFileType.VIDEO
    }

    val outputFmt = item.outputFormat?.trim()?.lowercase(Locale.ROOT)
    val isMediaStoreImageUri = mediaPath?.lowercase(Locale.ROOT)?.contains("/images/") == true ||
        thumbPath?.lowercase(Locale.ROOT)?.contains("/images/") == true

    if (mediaExt in LIBRARY_IMAGE_EXTENSIONS ||
        thumbExt in LIBRARY_IMAGE_EXTENSIONS ||
        isMediaStoreImageUri ||
        outputFmt == "gif" ||
        shape != null
    ) {
        return LibraryFileType.PHOTO
    }

    if (outputFmt != null && outputFmt in LIBRARY_VIDEO_OUTPUT_FORMATS) {
        return LibraryFileType.VIDEO
    }

    if ((mediaPath != null && mediaExt == null) || (thumbPath != null && thumbExt == null)) {
        return LibraryFileType.PHOTO
    }

    return LibraryFileType.OTHER
}

/** User-selectable primary types shown under the Library "File type" sort option. */
internal val FILE_TYPE_SORT_CHOICES: List<LibraryFileType> = listOf(
    LibraryFileType.PHOTO,
    LibraryFileType.VIDEO,
    LibraryFileType.AUDIO,
)

private val DEFAULT_PRIMARY_FILE_TYPE_ORDER: List<LibraryFileType> = listOf(
    LibraryFileType.VIDEO,
    LibraryFileType.PHOTO,
    LibraryFileType.AUDIO,
)

/** Updates the ordered File type picks when the user taps [tapped]:
 * - If File type sort wasn't active yet, starts fresh with `[tapped]` as #1.
 * - If all 3 chips were already numbered, starts fresh with `[tapped]` as #1.
 * - If [tapped] is already numbered (< 3 picks), unpicks it and shifts remaining slots up.
 * - Otherwise appends [tapped] into the next slot (1 → 2 → 3). */
internal fun toggleFileTypePick(
    currentPicks: List<LibraryFileType>,
    tapped: LibraryFileType,
    isFileTypeSortActive: Boolean,
): List<LibraryFileType> {
    if (!isFileTypeSortActive) return listOf(tapped)
    if (currentPicks.size >= FILE_TYPE_SORT_CHOICES.size) return listOf(tapped)
    return if (tapped in currentPicks) currentPicks - tapped else currentPicks + tapped
}

/** Resolves the effective order of the 3 primary types (Videos, Photos, Audio) from user [picks]
 * and [reversed]. Unpicked types follow in default order (Videos, Photos, Audio). */
internal fun resolvedPrimaryFileTypeOrder(
    picks: List<LibraryFileType>,
    reversed: Boolean = false,
): List<LibraryFileType> {
    val validPicks = picks.filter { it in DEFAULT_PRIMARY_FILE_TYPE_ORDER }.distinct()
    val base = validPicks + DEFAULT_PRIMARY_FILE_TYPE_ORDER.filterNot { it in validPicks }
    return if (reversed) base.reversed() else base
}

/** Rank of [type] when sorting by File type with user [picks] and [reversed]. Comics and Other
 * always follow the 3 primary media categories so the first item matches the subtitle. */
internal fun fileTypeSortRank(
    type: LibraryFileType,
    picks: List<LibraryFileType>,
    reversed: Boolean = false,
): Int {
    val primary = resolvedPrimaryFileTypeOrder(picks, reversed)
    val idx = primary.indexOf(type)
    if (idx >= 0) return idx
    return when (type) {
        LibraryFileType.COMIC -> primary.size
        else -> primary.size + 1
    }
}

internal fun sortLibraryItems(
    items: List<DownloadEntity>,
    sortOption: LibrarySort,
    shapes: Map<String, MediaShape> = emptyMap(),
    fileTypePicks: List<LibraryFileType> = emptyList(),
): List<DownloadEntity> = when (sortOption) {
    // By when each finished (DownloadEntity.libraryDate), not when it started.
    LibrarySort.DATE_NEWEST -> items.sortedByDescending { it.libraryDate }
    LibrarySort.DATE_OLDEST -> items.sortedBy { it.libraryDate }
    LibrarySort.NAME -> items.sortedBy { it.title.ifBlank { it.url }.lowercase() }
    LibrarySort.NAME_DESC -> items.sortedByDescending { it.title.ifBlank { it.url }.lowercase() }
    LibrarySort.SIZE -> items.sortedByDescending { it.totalBytes }
    LibrarySort.SIZE_SMALLEST -> items.sortedBy { it.totalBytes }
    LibrarySort.FILE_TYPE -> items.sortedWith(
        compareBy<DownloadEntity> { fileTypeSortRank(classifyLibraryFileType(it, shapes[it.id]), fileTypePicks, reversed = false) }
            .thenByDescending { it.libraryDate },
    )
    LibrarySort.FILE_TYPE_DESC -> items.sortedWith(
        compareBy<DownloadEntity> { fileTypeSortRank(classifyLibraryFileType(it, shapes[it.id]), fileTypePicks, reversed = true) }
            .thenByDescending { it.libraryDate },
    )
}

internal fun isAllLibraryItemsSelected(selectedIds: Set<String>, visibleIds: Collection<String>): Boolean =
    visibleIds.isNotEmpty() && visibleIds.all { it in selectedIds }

internal fun toggleSelectAllLibraryIds(selectedIds: Set<String>, visibleIds: Collection<String>): Set<String> =
    if (isAllLibraryItemsSelected(selectedIds, visibleIds)) emptySet() else visibleIds.toSet()
