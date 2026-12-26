@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.comfort.app.ui.main

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import com.comfort.app.R
import androidx.compose.foundation.gestures.animateScrollBy

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.MutatePriority
import androidx.compose.runtime.withFrameNanos
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.material.icons.filled.PlayArrow
import com.comfort.app.ui.icons.rounded.Shuffle
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.composed
import androidx.compose.animation.core.VectorConverter
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import com.comfort.app.theme.HeaderFontFamily
import com.comfort.app.util.rememberIsReducedMotionEnabled
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.comfort.app.util.MediaShape
import com.comfort.app.util.thumbnailModel
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import com.comfort.app.ui.icons.outlined.*
import com.comfort.app.viewmodel.DownloadsViewModel
import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import com.comfort.app.data.GalleryDlPreferences
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the Library sorts by, each with its usual order and the reverse (the sort card's rows). */
internal enum class LibrarySortKey(
    @androidx.annotation.StringRes val label: Int,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    @androidx.annotation.StringRes val usualOrder: Int,
    @androidx.annotation.StringRes val reverseOrder: Int,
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
internal enum class LibraryFileType(@androidx.annotation.StringRes val labelRes: Int) {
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
        com.comfort.app.data.ComicSites.isComicFile(mediaPath, null) ||
        com.comfort.app.data.ComicSites.isComicFile(thumbPath, null) ||
        com.comfort.app.data.ComicSites.isComicFile(downloadPath, null)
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

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DownloadsHistoryScreen(
    viewModel: DownloadsViewModel,
    // Null: no queue button in the header (the Queue has its own tab in the navigation bar).
    onOpenQueue: (() -> Unit)?,
    isQueueOpen: Boolean = false,
    // The media viewer is open over the Library: Back is its, not the Library's. Without this the
    // chips' Back could take it (seen after the phone's lock prompt): it turned Private off, which
    // locked it, and the viewer's video went with it.
    isViewerOpen: Boolean = false,
    // Bumped by the "Search Library" shortcut: opens the search, keyboard up.
    openSearchSignal: Int = 0,
    // False while MainScreen keeps this screen built but hidden (so opening it has nothing to
    // build). Hidden, it's put back the way a fresh visit starts — no filter, selection or search,
    // newest first, at the top — and its Back handlers stay off, so Back on Home is Home's.
    isVisible: Boolean = true,
    // Held by MainScreen, so the place it was scrolled to survives the screen being rebuilt
    // (it isn't kept between visits while something's downloading).
    listState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState = rememberLazyGridState(),
) {
    // Library's own topic icon in its header — same role Icons.Outlined.SettingsApplications
    // plays in the Settings root header (see SettingsScreen.kt's SettingsRootScreen).
    val libraryTopicIcon = ImageVector.vectorResource(id = com.comfort.app.R.drawable.ic_gallery_thumbnail)
    val historyItems by viewModel.historyFlow.collectAsStateWithLifecycle()
    // A card's "View log" (DownloadLogRequest).
    DownloadLogRequest.download?.let { download ->
        LogViewer(
            onDismiss = { DownloadLogRequest.download = null },
            downloadId = download.id,
            title = download.title.ifBlank { download.url },
        )
    }
    // Files deleted from the phone (multi-item downloads): checked when Library opens or counts
    // change; ON_RESUME and live MediaStore changes are handled by MediaStoreDeleteObserver in MainScreen.
    val multiItemKey = remember(historyItems) {
        historyItems.filter { it.downloadedItems > 1 }.joinToString(",") { "${it.id}:${it.downloadedItems}" }
    }
    LaunchedEffect(isVisible, multiItemKey) {
        if (!isVisible) return@LaunchedEffect
        viewModel.refreshDeleted()
    }
    val deletedItems by viewModel.deletedFlow.collectAsStateWithLifecycle()
    val deletedCounts by com.comfort.app.data.DeletedFiles.counts.collectAsStateWithLifecycle()
    val swipeToRemove by com.comfort.app.data.GestureSettings.swipeToRemove.collectAsStateWithLifecycle()
    val hasActiveDownloads by viewModel.hasActiveDownloads.collectAsStateWithLifecycle()
    val activeDownloadsCount by viewModel.activeDownloadsCount.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    // Hoisted here, not inside each card's own `remember(item.id)` below (shared by both the grid
    // and list layouts — same ids either way) — a Lazy layout destroys and recreates an item's
    // composable as it scrolls off-screen and back on, which reset a purely-local remember back to
    // its initial "not yet animated" state every time. Reproduced live: the whole visible list kept
    // re-playing its slide-up entrance animation on every scroll up/down, not just once when an
    // item was genuinely new. This map, owned by the screen instead of the item, remembers which
    // ids have already played their entrance once and never resets — Modifier.animateItem() below
    // already handles the smooth reflow/removal animation on its own, so this only ever needs to
    // gate the one-time entrance.

    // better-interface review: the entrance slide below animated unconditionally, with nothing
    // checking the OS-level reduce-motion setting — same finding already fixed on QueueScreen.kt.
    val reducedMotion = rememberIsReducedMotionEnabled()
    // Cards leaving because their files were deleted outside the app: they fade out and the rest
    // close up (every other change instant). See DeletedFiles.leaving.
    val leavingIds by com.comfort.app.data.DeletedFiles.leaving.collectAsState()
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    var favoritesOnly by remember { mutableStateOf(false) }
    var showDeletedOnly by remember { mutableStateOf(false) }
    var showDuplicatesOnly by remember { mutableStateOf(false) }
    var audioOnly by remember { mutableStateOf(false) }
    // The Private filter: private downloads (PrivateVault) only, after the phone's lock. Off, they
    // aren't in the Library at all; it locks them again as it's turned off or the Library is left.
    var privateOnly by remember { mutableStateOf(false) }
    val privateCount by viewModel.privateCount.collectAsStateWithLifecycle()
    val privateUnlocked by com.comfort.app.data.PrivateVault.unlocked.collectAsStateWithLifecycle()
    val unlockPrivate = rememberPrivateUnlock()
    LaunchedEffect(privateUnlocked) { if (!privateUnlocked) privateOnly = false }
    // Into private (after the one-time note) or back out: the selection bar and the ⋮ menu.
    val movePrivate = rememberMovePrivate(viewModel)
    fun setPrivateOnly(on: Boolean) {
        if (!on) {
            privateOnly = false
            com.comfort.app.data.PrivateVault.lock()
        } else {
            unlockPrivate { privateOnly = true }
        }
    }
    // The fade over the content when a filter chip changes it (drawn under the header, below).
    val filterReveal = remember { androidx.compose.animation.core.Animatable(0f) }
    var headerBottomInRoot by remember { mutableFloatStateOf(0f) }
    var branchTopInRoot by remember { mutableFloatStateOf(0f) }
    var filtersSeen by remember { mutableStateOf<List<Boolean>?>(null) }
    LaunchedEffect(favoritesOnly, showDeletedOnly, showDuplicatesOnly, audioOnly, privateOnly) {
        val now = listOf(favoritesOnly, showDeletedOnly, showDuplicatesOnly, audioOnly, privateOnly)
        val before = filtersSeen
        filtersSeen = now
        if (before == null || before == now) return@LaunchedEffect
        filterReveal.snapTo(1f)
        filterReveal.animateTo(0f, androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.LinearOutSlowInEasing))
    }
    val duplicateAttempts by viewModel.duplicateAttemptsFlow.collectAsStateWithLifecycle()
    var searchQuery by remember { mutableStateOf("") }
    // Toggles the header's title row into the search field, same crossfade-in-place behavior as
    // the Settings root header's own search icon (see SettingsScreen.kt's SettingsRootScreen) — this
    // replaces the old always-visible PillSearchBar that used to sit permanently below the title.
    var searchExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(openSearchSignal) { if (openSearchSignal > 0) searchExpanded = true }
    var sortOption by remember { mutableStateOf(LibrarySort.DATE_NEWEST) }
    var fileTypePicks by remember { mutableStateOf<List<LibraryFileType>>(emptyList()) }
    // Coordinates the non-focusable sort popup's outside touch so first-contact scrolling stays
    // untouched while library cards suppress tap/press highlights and accidental opens.
    val sortTouchGuard = remember { SortMenuTouchGuard() }
    LaunchedEffect(sortTouchGuard.outsideDismissTick) {
        if (sortTouchGuard.outsideDismissTick > 0) {
            delay(SortMenuTouchGuard.OUTSIDE_WINDOW_MS)
            sortTouchGuard.expireOutsideDismiss()
        }
    }
    fun closingTap() = sortTouchGuard.isClosingTap()
    var gridView by remember { mutableStateOf(GalleryDlPreferences.isLibraryGridView(context)) }
    // Tile size, changed by pinching the grid.
    var gridSize by remember { mutableStateOf(GalleryDlPreferences.getLibraryGridSize(context)) }
    // Kept separate from selectedIds.isNotEmpty() so unselecting all items (via Deselect all or
    // tapping the last selected card) clears the selection without exiting multi-select mode.
    var inSelectionMode by remember { mutableStateOf(false) }
    val selectionMode = inSelectionMode || selectedIds.isNotEmpty()
    fun exitSelection() {
        inSelectionMode = false
        selectedIds = emptySet()
    }
    // Long-press a download and drag: every one to the finger gets picked (DragSelect.kt).
    val dragSelect = rememberDragSelectState()

    // Every delete on this screen (bulk, one item's "Remove", swipe-to-dismiss) is undoable —
    // see rememberUndoableDelete.
    // Snackbars go through MainScreen's host (LocalAppSnackbars), drawn over the nav bar; their
    // Undo outlives this screen, which is rebuilt per visit while something downloads.
    val requestDelete = rememberUndoableDelete(viewModel)
    val requestDeleteFromPhone = rememberDeleteFromPhone(viewModel)
    // Delete, as Settings › Library says: from the phone (the files, the download kept under
    // Deleted) or from the Library only. Downloads already under Deleted only leave the Library.
    val deleteFromPhone by com.comfort.app.data.LibrarySettings.deleteFromPhone.collectAsState()
    val requestDeleteAsSet: (Set<String>) -> Unit = { ids -> if (deleteFromPhone) requestDeleteFromPhone(ids) else requestDelete(ids) }
    val showDeletedChip by com.comfort.app.data.LibrarySettings.showDeleted.collectAsState()
    val showDuplicatesChip by com.comfort.app.data.LibrarySettings.showDuplicates.collectAsState()
    LaunchedEffect(showDeletedChip, showDuplicatesChip) {
        if (!showDeletedChip) showDeletedOnly = false
        if (!showDuplicatesChip) showDuplicatesOnly = false
    }

    // MainScreen keeps this screen composed underneath the Download Queue overlay now (needed for
    // the predictive-back reveal animation), where it used to fully unmount and remount — which
    // reset scroll position back to the top as a side effect. A freshly-finished download lands at
    // the top of the newest-first list, so without this, coming back from Queue silently leaves
    // you scrolled wherever you were before, with the new item off-screen above.
    val scrollTopScope = rememberCoroutineScope()
    val recyclerState = rememberLibraryRecyclerState()
    var activeMenuItem by remember { mutableStateOf<Pair<DownloadEntity, androidx.compose.ui.unit.IntOffset>?>(null) }
    var renameItem by remember { mutableStateOf<DownloadEntity?>(null) }
    // Only when the Queue actually closes, not each time this screen is built (it ran then too,
    // so coming back to the Library always landed at the top).
    // And only when something finished while it was open: otherwise there's nothing new up there,
    // and the Library keeps the place you left it at.
    var queueWasOpen by remember { mutableStateOf(isQueueOpen) }
    var idsBeforeQueue by remember { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(isQueueOpen) {
        if (isQueueOpen && !queueWasOpen) idsBeforeQueue = historyItems.mapTo(HashSet()) { it.id }
        if (queueWasOpen && !isQueueOpen) {
            val before = idsBeforeQueue
            if (before == null || historyItems.any { it.id !in before }) {
                recyclerState.scrollToTop(smooth = false)
                gridState.scrollToItem(0)
            }
            idsBeforeQueue = null
        }
        queueWasOpen = isQueueOpen
    }

    // Every earlier version here — an alpha-crossfaded pair, a single continuously-morphing
    // overlay whose sub-elements (subtitle, chip row) shrank away via a scroll-derived
    // collapseFraction, first driven by list index/offset math and then ported to match Settings'
    // own ScrollState-based rememberCollapsingHeaderState — was reported live, repeatedly, as
    // still not "one component": the header and the content beneath it always remained two
    // separate things reacting to scroll position, no matter how precisely that reaction was
    // tuned, because a *collapse* (sub-elements independently shrinking to 0 height at their own
    // rate) is not the same motion as *scrolling* (the whole block translating together, rigidly,
    // at the exact same rate as every row below it). The fix is the header is now genuine list
    // content — the very first item in the LazyColumn/LazyVerticalGrid below, at its own fixed
    // natural size, nothing shrinking, nothing separately pinned or crossfaded on top of it. It
    // moves exactly like any other row, because from the list's own point of view it is one.
    //
    // A separate compact bar (icon + title + the 3 action icons, no subtitle/search/chip row)
    // pins to the top once the real header has scrolled completely out of view — gated on
    // `firstVisibleItemIndex > 0` alone, deliberately NOT also on `firstVisibleItemScrollOffset`
    // while still at index 0: that offset-based version (an earlier attempt this session) showed
    // the compact bar fully opaque while the header — a fixed, non-shrinking block now, not
    // something that fades or shrinks away — was still partially on screen underneath it,
    // reproduced live as a literal double "Library" title. Index alone is exact and binary: index
    // is 0 for as long as ANY part of the header is still visible (so the compact bar stays
    // unmounted the entire time), and only becomes 1 once the header has fully scrolled past —
    // the exact instant nothing of it remains on screen for the compact bar to ever overlap.
    val density = LocalDensity.current
    val defaultSelectionBarHeightPx = remember(density) { with(density) { 64.dp.toPx() } }
    var selectionBarHeightPx by remember { mutableFloatStateOf(defaultSelectionBarHeightPx) }
    // NOT `firstVisibleItemIndex > 0` alone, despite that being what actually eliminated the
    // double-title ghost above — live-testing that version surfaced a different bug: the header's
    // own natural height (icon+title+subtitle+chip row, plus its own statusBarsPadding) is much
    // taller than the point at which its visible content (the title) has scrolled away, so index
    // stayed 0 — and the compact bar stayed unmounted — for a long stretch where only the header's
    // trailing chip row remained, scrolled up flush against the status bar with nothing left to
    // protect it (the statusBarsPadding was on the header's own top edge, already scrolled off).
    // Reported live as exactly that: chip labels jammed against the status bar icons. Below this
    // fixed pixel threshold — comfortably past where the title row itself (statusBarsPadding + the
    // 76dp top padding + the title/subtitle row's own height) has scrolled fully out of view, so
    // there's never a moment the compact bar's opaque background would need to cover a still-
    // visible title — the compact bar takes over, which simply paints over that remaining chip-row
    // sliver instead of leaving it exposed against the status bar.
    val compactBarThresholdPx = remember(density) { with(density) { 170.dp.toPx() } }
    val compactBarMergeZonePx = remember(density) { with(density) { (76.dp - 4.dp).toPx() } }
    // A LazyListState/LazyGridState has no single running "total scrolled px" the way
    // ScrollState.value does (what Settings' own rememberCollapsingHeaderState reads directly) —
    // firstVisibleItemScrollOffset resets to 0 every time the index advances, so it alone can't
    // drive a direction comparison across that boundary. Combining index and offset into one large
    // monotonic value sidesteps that, same trick Settings' own port of this used before the header
    // became real list content: compactBarThresholdPx is far smaller than a single row's height,
    // so by the time the index has advanced past 0 we're already well past it regardless of the
    // exact offset, and multiplying the index by a value much larger than the threshold keeps that
    // true.
    val scrollValuePx by remember {
        derivedStateOf {
            val (index, offset) = if (gridView) {
                gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset
            } else {
                recyclerState.firstVisibleItemIndex to recyclerState.firstVisibleItemScrollOffset
            }
            index * 1_000_000f + offset
        }
    }
    // Same scroll-linked reveal as Settings' own sub-page headers (see CompactHeaderReveal): within
    // compactBarThresholdPx of the top, the compact bar stays hidden entirely (the real header is
    // on screen there, same reasoning as before); past it, the bar slides in and out pixel-for-pixel
    // with the scroll — up pulls it down into view at the finger's own pace, down pushes it back
    // out — instead of flipping between shown and hidden. Starts hidden: scrolling down from rest
    // must never show it. Pixel deltas come from nested scroll (libraryHeaderScrollConnection,
    // attached to this screen's root Box below), since scrollValuePx jumps by ~1,000,000 whenever
    // the first visible index changes and can't supply them.
    val compactBarReveal = remember { CompactHeaderReveal().apply { hide() } }
    // Whether a genuine upward scroll has "earned" the near-top transform below — NOT just
    // `offset < compactBarThresholdPx`. Reported live: scrolling straight DOWN from rest showed
    // the compact bar's title translating into view and overlapping the real header's own
    // still-visible title, because offset alone can't distinguish "heading toward the threshold
    // for the first time" from "coming back from beyond it" — both pass through the same offset
    // values. Only armed while the bar is at least partly revealed and moving up from beyond the
    // threshold; a reversal back into downward movement near the top disarms it immediately, same
    // as scrolling down should never show the compact bar there at all, transformed or not.
    var nearTopTransformActive by remember { mutableStateOf(false) }
    var isScrollingToTop by remember { mutableStateOf(false) }
    var isFastScrubbing by remember { mutableStateOf(false) }
    var currentGridCells by remember { mutableStateOf<List<JustifiedCell>>(emptyList()) }
    var currentGridGeometry by remember { mutableStateOf(GridGeometry(IntArray(0), 0)) }
    var currentGridWidthDp by remember { mutableFloatStateOf(0f) }
    var measuredHeaderHeightPx by remember { mutableFloatStateOf(0f) }
    val duplicatesListState = rememberLazyListState()
    val (todayLabel, yesterdayLabel) = rememberRelativeDayLabels()
    fun onLibraryScrollDelta(delta: Float, current: Float) {
        if (selectionMode || isScrollingToTop || isFastScrubbing || delta == 0f) return
        if (current <= compactBarThresholdPx) {
            if (delta > 0f || current <= 0f) {
                if (nearTopTransformActive) nearTopTransformActive = false
                if (compactBarReveal.fraction > 0f) compactBarReveal.hide()
            } else if (nearTopTransformActive) {
                // Still on the way up from a reveal that started deeper down: keep pulling
                // it the rest of the way into view as it transforms into the real header.
                compactBarReveal.scrollBy(delta)
                // If we reach the real title's merge zone without the compact bar having fully
                // slid into view, drop the compact bar so the real header scrolls in cleanly
                // instead of vanishing underneath a half-hidden bar.
                if (current < compactBarMergeZonePx && compactBarReveal.fraction < 0.99f) {
                    nearTopTransformActive = false
                    compactBarReveal.hide()
                }
            } else if (compactBarReveal.fraction > 0f) {
                compactBarReveal.hide()
            }
        } else {
            // Short-circuit when the compact bar is already fully hidden (scrolling down)
            // or fully revealed (scrolling up) so Compose state isn't written every frame.
            val alreadyHidden = delta > 0f && compactBarReveal.fraction <= 0f
            val alreadyShown = delta < 0f && compactBarReveal.fraction >= 1f
            if (!alreadyHidden && !alreadyShown) {
                compactBarReveal.scrollBy(delta)
            }
            if (compactBarReveal.fraction <= 0f) {
                if (nearTopTransformActive) nearTopTransformActive = false
            } else if (delta < 0f && !nearTopTransformActive) {
                nearTopTransformActive = true
            }
        }
    }
    val libraryHeaderScrollConnection = remember(compactBarThresholdPx, compactBarMergeZonePx, selectionMode) {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPostScroll(
                consumed: androidx.compose.ui.geometry.Offset,
                available: androidx.compose.ui.geometry.Offset,
                source: androidx.compose.ui.input.nestedscroll.NestedScrollSource,
            ): androidx.compose.ui.geometry.Offset {
                // Allow both UserInput (drag) and SideEffect (fling momentum) so an upward fling
                // in Grid view finishes sliding the compact bar in rather than leaving it frozen
                // off-screen while nearTopTransformActive hides the real header. Programmatic
                // scroll-to-top is already gated by isScrollingToTop.
                onLibraryScrollDelta(-consumed.y, scrollValuePx)
                return androidx.compose.ui.geometry.Offset.Zero
            }
        }
    }
    // Switching Grid/List or entering/leaving selection mode resets any in-progress compact bar
    // merge so stale state from one view can't hide the header in the other.
    LaunchedEffect(gridView, selectionMode) {
        nearTopTransformActive = false
        compactBarReveal.hide()
    }
    // Programmatic jumps back to the very top (scroll-to-top, reopening the tab) never pass through
    // nested scroll, so reset from the position itself there.
    LaunchedEffect(Unit) {
        snapshotFlow { scrollValuePx <= 0f }.collect { atTop ->
            if (atTop) { nearTopTransformActive = false; compactBarReveal.hide() }
        }
    }
    // The header's own real scroll offset, for LibraryCompactBar to translate its title against —
    // NOT scaled against compactBarThresholdPx. An earlier version returned a 0..1 fraction of
    // *that* distance, which reproduced live as the compact bar's title and the real header's own
    // title visibly overlapping at two different heights during the transform: threshold (170dp)
    // has nothing to do with the actual pixel gap between the compact bar's own resting position
    // and where the real title sits, so interpolating against it moved the compact bar's title at
    // the wrong rate to ever coincide with the real one except at the very end. The real title's
    // own screen position is (76dp top padding − offset) below the status bar, and the compact
    // bar's own resting position is 4dp below it (see LibraryCompactBar's own comment for both
    // values) — so translationY needs to close exactly a (76dp − 4dp − offset) gap, not some
    // fraction of an unrelated distance, which LibraryCompactBar computes for itself from this raw
    // offset. Returns +infinity when there's nothing to track (not armed, or already past index
    // 0), which coerces to zero translation there. A pure function, not a `derivedStateOf`, and
    // read directly inside graphicsLayer's own draw-phase lambda (see this composable's own
    // comment on the shared history), so it's never a frame behind the list's own scroll position.
    fun currentHeaderScrollOffsetPx(): Float {
        if (!nearTopTransformActive) return Float.POSITIVE_INFINITY
        return if (gridView) {
            if (gridState.firstVisibleItemIndex > 0) Float.POSITIVE_INFINITY else gridState.firstVisibleItemScrollOffset.toFloat()
        } else {
            recyclerState.liveHeaderScrollOffsetPx()
        }
    }
    // Whether LibraryCompactBar composes at all — safe to lag a frame behind (unlike its own
    // transform fraction), since mount/unmount is coarse either way. Stays composed (slid fully
    // out of view while hidden) everywhere past the threshold, so its height is already measured
    // by the time a reveal starts, plus during an active, still-in-progress near-top transform.
    val compactBarMounted by remember {
        derivedStateOf {
            val (index, offset) = if (gridView) {
                gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset
            } else {
                recyclerState.firstVisibleItemIndex to recyclerState.firstVisibleItemScrollOffset
            }
            !isScrollingToTop && (scrollValuePx > compactBarThresholdPx || (index == 0 && nearTopTransformActive && offset > 0))
        }
    }

    // Back turns an active filter chip off before it leaves the Library. Registered before the
    // selection handler, so with both active Back clears the selection first.
    val chipActive = favoritesOnly || showDeletedOnly || showDuplicatesOnly || audioOnly || privateOnly
    BackHandler(enabled = isVisible && chipActive && !isQueueOpen && !isViewerOpen) {
        favoritesOnly = false; showDeletedOnly = false; showDuplicatesOnly = false; audioOnly = false
        if (privateOnly) setPrivateOnly(false)
    }
    BackHandler(enabled = isVisible && selectionMode && !isViewerOpen) { exitSelection() }
    // While selecting, sideways swipes stay on the cards instead of turning the page.
    val pageSwipe = LocalPageSwipe.current
    DisposableEffect(pageSwipe, selectionMode, isVisible) {
        pageSwipe?.blocked = selectionMode && isVisible
        onDispose { pageSwipe?.blocked = false }
    }

    // Checks each finished download's file against MediaStore as soon as Library becomes visible
    // (ON_RESUME and live foreground changes are handled by MediaStoreDeleteObserver in MainScreen).
    LaunchedEffect(isVisible) {
        if (isVisible) {
            viewModel.scanForDeletedMedia()
        } else {
            // Back to the top only when the list itself is about to change (a filter, search or
            // sort put back); otherwise the next visit picks up where this one was scrolled to.
            val listChanges = favoritesOnly || showDeletedOnly || showDuplicatesOnly || audioOnly || privateOnly ||
                searchQuery.isNotEmpty() || sortOption != LibrarySort.DATE_NEWEST
            exitSelection()
            favoritesOnly = false; showDeletedOnly = false; showDuplicatesOnly = false; audioOnly = false
            if (privateOnly) setPrivateOnly(false)
            searchQuery = ""
            searchExpanded = false
            sortOption = LibrarySort.DATE_NEWEST
            fileTypePicks = emptyList()
            sortTouchGuard.updateMenuExpanded(false)
            if (listChanges) {
                recyclerState.scrollToTop(smooth = false)
                gridState.scrollToItem(0)
            }
        }
    }

    // Each item's shape (grid tile widths) and length (the list's duration badge) — see
    // DownloadsViewModel.mediaShapes.
    val shapes by viewModel.mediaShapes.collectAsStateWithLifecycle()

    val openViewer = com.comfort.app.ui.viewer.LocalOpenMediaViewer.current
    // A multi-item card's stack button: its items (BatchViewHost, in MainScreen, so the Queue's
    // cards have it too).
    val sortShapes = if (sortOption.key == LibrarySortKey.FILE_TYPE) shapes else null
    val visibleItems = remember(
        showDeletedOnly,
        deletedItems,
        historyItems,
        favoritesOnly,
        audioOnly,
        privateOnly,
        searchQuery,
        sortOption,
        fileTypePicks,
        sortShapes,
    ) {
        (if (showDeletedOnly) deletedItems else historyItems)
            .filter { it.isPrivate == privateOnly }
            .let { if (favoritesOnly) it.filter { item -> item.isFavorite } else it }
            .let { if (audioOnly) it.filter { item -> item.isAudio } else it }
            .let { list ->
                if (searchQuery.isBlank()) list
                else list.filter {
                    it.title.contains(searchQuery, ignoreCase = true) || it.url.contains(searchQuery, ignoreCase = true)
                }
            }
            .let { list -> sortLibraryItems(list, sortOption, sortShapes.orEmpty(), fileTypePicks) }
    }
    val visibleIds = remember(visibleItems) { visibleItems.map { it.id } }
    val duplicateIds = remember(duplicateAttempts) { duplicateAttempts.map { it.id } }
    // Leaving or entering the Duplicates filter always resets selection so DuplicateAttempt ids
    // and DownloadEntity ids never mix across views.
    LaunchedEffect(showDuplicatesOnly) { exitSelection() }
    LaunchedEffect(showDuplicatesOnly, duplicateIds) {
        if (!showDuplicatesOnly) return@LaunchedEffect
        if (duplicateIds.isEmpty()) {
            if (selectionMode) exitSelection()
        } else if (selectedIds.isNotEmpty()) {
            val validIds = duplicateIds.toHashSet()
            val pruned = selectedIds.filterTo(HashSet()) { it in validIds }
            if (pruned.size != selectedIds.size) selectedIds = pruned
        }
    }
    // Both the "duplicates, but none right now" and "nothing matches the current filter" branches
    // below render fullHeaderContent() unconditionally at the top of a plain Column — not as a
    // real list item behind a scroll-position-driven compact bar. Toggling a filter (e.g. tapping
    // Favorites while scrolled down, with the compact bar already mounted from before) can land
    // here directly, and the compact bar's own mount state — tracking scroll position on the
    // LazyColumn/LazyVerticalGrid these two branches don't even use — has no way to know the
    // content underneath just changed shape. Reported live as exactly that: the compact bar still
    // showing, stacked directly on top of this branch's own always-visible full header.
    // The last cards leaving (moved into or out of private, deleted): the list stays a moment longer
    // for their fade-out, rather than the empty state taking its place at once.
    var lastShownIds by remember { mutableStateOf(emptySet<String>()) }
    val lastLeaving = visibleItems.isEmpty() && !reducedMotion && lastShownIds.isNotEmpty() && leavingIds.containsAll(lastShownIds)
    androidx.compose.runtime.SideEffect { if (visibleItems.isNotEmpty()) lastShownIds = visibleItems.mapTo(HashSet()) { it.id } }
    LaunchedEffect(lastLeaving) {
        if (lastLeaving) {
            kotlinx.coroutines.delay(400)
            lastShownIds = emptySet()
        }
    }
    val showEmptyState = visibleItems.isEmpty() && !lastLeaving
    // Both Duplicates branches (empty and non-empty) and the empty-filter branch render
    // fullHeaderContent() statically at the top of a plain Column rather than inside the
    // scrolling grid/list, so LibraryCompactBar must never mount or hide the real header there.
    val usingStaticFullHeaderBranch = showDuplicatesOnly || showEmptyState
    var compactBarComposed by remember { mutableStateOf(false) }
    val showCompactBarState = rememberUpdatedState(
        !selectionMode && !usingStaticFullHeaderBranch && !searchExpanded && compactBarMounted,
    )
    LaunchedEffect(usingStaticFullHeaderBranch, searchExpanded) {
        if (usingStaticFullHeaderBranch || searchExpanded) {
            nearTopTransformActive = false
            compactBarReveal.hide()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            // No background: the page's box in MainScreen paints it (one full-screen fill, not two).
            .nestedScroll(libraryHeaderScrollConnection),
    ) {
        val subtitle = if (showDuplicatesOnly) {
            pluralStringResource(R.plurals.duplicate_count, duplicateAttempts.size, duplicateAttempts.size)
        } else {
            pluralStringResource(R.plurals.item_count, visibleItems.size, visibleItems.size)
        }

        // Wraps the whole branch below (previously each ending in its own early return) so the
        // bottom gradient scrim further down can sit as one unconditional sibling instead of
        // needing to be duplicated into every branch — see that scrim's own comment for why it
        // exists at all.
        Box(modifier = Modifier.fillMaxSize().onGloballyPositioned { branchTopInRoot = it.boundsInRoot().top }) {
        // The header, as one rigid, non-shrinking block — see this screen's own state-setup
        // comment for why this (real list content, not a synced or collapsing overlay) is what
        // makes it move as one component with the content scrolling beneath it. In selection mode
        // it's skipped entirely (TopAppBar takes over up top instead, see the bottom of this
        // function) rather than kept as a list item nobody can see space for correctly.
        var hasNudgedToolbar by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
        val toolbarScrollPx = remember { IntArray(1) }
        // Hoisted to the screen's own live composition so toggling selection mode while
        // RecyclerView's header ComposeView is detached in the pool can never leave collapse stuck.
        val headerCollapse by androidx.compose.animation.core.animateFloatAsState(
            if (selectionMode) 1f else 0f,
            androidx.compose.animation.core.tween(300, easing = androidx.compose.animation.core.FastOutSlowInEasing),
            label = "headerCollapse",
        )
        val renderHeader: @Composable (Boolean) -> Unit = { isPinchOverlay ->
            // Selecting: the header shrinks to the selection bar's height and fades, over 300 ms,
            // the cards gliding up after it (taken out at once, they jumped; kept full size, a gap
            // was left under the bar). Back the same way. Hidden, it takes no touches.
            val collapse = if (isPinchOverlay) 0f else headerCollapse
            val barPx = selectionBarHeightPx
            Column(
                modifier = Modifier
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        val h = (placeable.height + (barPx - placeable.height) * collapse).toInt().coerceAtLeast(0)
                        if (!isPinchOverlay && collapse == 0f && placeable.height > 0) {
                            measuredHeaderHeightPx = placeable.height.toFloat()
                        }
                        layout(placeable.width, h) { placeable.place(0, 0) }
                    }
                    .graphicsLayer { alpha = 1f - collapse }
                    .then(if (selectionMode) Modifier.blockTouches() else Modifier),
            ) {
                LibraryHeader(
                    libraryTopicIcon = libraryTopicIcon,
                    searchExpanded = searchExpanded,
                    onSearchExpandedChange = { searchExpanded = it },
                    searchQuery = searchQuery,
                    onSearchQueryChange = { searchQuery = it },
                    subtitle = subtitle,
                    favoritesOnly = favoritesOnly,
                    onFavoritesOnlyChange = {
                        favoritesOnly = it
                        if (favoritesOnly) { showDeletedOnly = false; showDuplicatesOnly = false; audioOnly = false }
                    },
                    gridView = gridView,
                    onToggleGridView = {
                        nearTopTransformActive = false
                        compactBarReveal.hide()
                        LibraryViewSwitch.switched()
                        gridView = !gridView
                        GalleryDlPreferences.setLibraryGridView(context, gridView)
                    },
                    hasActiveDownloads = hasActiveDownloads,
                    activeDownloadsCount = activeDownloadsCount,
                    onOpenQueue = onOpenQueue,
                    reducedMotion = reducedMotion,
                    sortMenuExpanded = sortTouchGuard.menuExpanded,
                    onSortMenuExpandedChange = { sortTouchGuard.updateMenuExpanded(it) },
                    onSortMenuClosedByTouch = { sortTouchGuard.onPopupDismissedByOutsideTouch() },
                    sortOption = sortOption,
                    onSortOptionChange = { sortOption = it },
                    fileTypePicks = fileTypePicks,
                    onToggleFileTypePick = { tapped ->
                        fileTypePicks = toggleFileTypePick(
                            currentPicks = fileTypePicks,
                            tapped = tapped,
                            isFileTypeSortActive = sortOption.key == LibrarySortKey.FILE_TYPE,
                        )
                        sortOption = LibrarySort.FILE_TYPE
                    },
                    showDeletedOnly = showDeletedOnly,
                    onToggleShowDeletedOnly = {
                        showDeletedOnly = !showDeletedOnly
                        if (showDeletedOnly) { favoritesOnly = false; showDuplicatesOnly = false; audioOnly = false }
                    },
                    showDuplicatesOnly = showDuplicatesOnly,
                    onToggleShowDuplicatesOnly = {
                        showDuplicatesOnly = !showDuplicatesOnly
                        if (showDuplicatesOnly) { favoritesOnly = false; showDeletedOnly = false; audioOnly = false }
                    },
                    duplicateAttemptsCount = duplicateAttempts.size,
                    deletedCount = deletedItems.size,
                    onClearDeleted = { requestDelete(deletedItems.map { it.id }.toSet()) },
                    audioOnly = audioOnly,
                    onToggleAudioOnly = {
                        audioOnly = !audioOnly
                        if (audioOnly) { favoritesOnly = false; showDeletedOnly = false; showDuplicatesOnly = false }
                    },
                    privateOnly = privateOnly,
                    privateCount = privateCount,
                    onTogglePrivateOnly = { setPrivateOnly(!privateOnly) },
                    // Defensive invariant: never hide the real header's title/actions unless
                    // LibraryCompactBar is simultaneously authorized, composed in the tree,
                    // measured with non-zero height, and fully revealed over the title row.
                    hideTitleRow = {
                        !isPinchOverlay &&
                            showCompactBarState.value &&
                            compactBarComposed &&
                            nearTopTransformActive &&
                            compactBarReveal.heightPx > 0f &&
                            compactBarReveal.fraction >= 0.99f
                    },
                    hasNudgedToolbar = if (isPinchOverlay) true else hasNudgedToolbar,
                    onToolbarNudged = { if (!isPinchOverlay) hasNudgedToolbar = true },
                    initialToolbarScroll = toolbarScrollPx[0],
                    onToolbarScrollChanged = { if (!isPinchOverlay) toolbarScrollPx[0] = it },
                    // Its bottom (under the chips), for the filter switch's fade (filterReveal) to
                    // start under it: what's below, the Audio filter's Play all row included,
                    // belongs to the filter and fades in with it.
                    modifier = if (isPinchOverlay) Modifier else Modifier.onGloballyPositioned { headerBottomInRoot = it.boundsInRoot().bottom },
                )
                // Restored downloads saved by another install: closed to this app until allowed.
                MediaAccessCard(historyItems)
                // The Audio filter's songs, played in the music player: all in order, or shuffled.
                val songs = remember(visibleItems) { visibleItems.filter { it.isAudio && it.status != DownloadStatus.DELETED } }
                if (audioOnly && songs.isNotEmpty()) {
                    val playSongs = com.comfort.app.ui.music.LocalPlaySongs.current
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        Row(
                            modifier = Modifier
                                .widthIn(max = CONTENT_MAX_WIDTH)
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            androidx.compose.material3.Button(onClick = { playSongs(songs, false) }, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.play_all))
                            }
                            androidx.compose.material3.FilledTonalButton(onClick = { playSongs(songs, true) }, modifier = Modifier.weight(1f)) {
                                Icon(androidx.compose.material.icons.Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.shuffle))
                            }
                        }
                    }
                }
            }
        }
        val fullHeaderContent: @Composable () -> Unit = { renderHeader(false) }
        // Where the selection bar ends, for the drag-select's top zone; the list itself keeps its
        // padding (the bar covers the hidden header, or the cards scrolled under it).
        val selectionBarInset = with(LocalDensity.current) {
            if (selectionMode) selectionBarHeightPx.toDp() else 0.dp
        }
        val topPaddingWhileSelecting = 0.dp
        if (showDuplicatesOnly) {
            if (duplicateAttempts.isEmpty()) {
                Column(modifier = Modifier.fillMaxSize().padding(top = topPaddingWhileSelecting)) {
                    fullHeaderContent()
                    EmptyState(
                        icon = Icons.Outlined.ContentCopy,
                        title = stringResource(R.string.no_duplicates),
                        subtitle = stringResource(R.string.a_link_you_share_in_that),
                        modifier = Modifier.padding(bottom = navBarClearance()),
                    )
                }
            } else {
                Column(modifier = Modifier.fillMaxSize().padding(top = topPaddingWhileSelecting)) {
                    fullHeaderContent()
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        val dupNavClearance = navBarClearance()
                        DuplicatesList(
                            attempts = duplicateAttempts,
                            contentPadding = PaddingValues(bottom = dupNavClearance),
                            onRedownload = { viewModel.redownloadDuplicate(it) },
                            onDismiss = { viewModel.dismissDuplicateAttempt(it) },
                            selectedIds = selectedIds,
                            selectionMode = selectionMode,
                            swipeToRemove = swipeToRemove,
                            userScrollEnabled = !dragSelect.active,
                            onTap = { attempt ->
                                if (selectionMode && !closingTap()) {
                                    selectedIds = if (attempt.id in selectedIds) selectedIds - attempt.id else selectedIds + attempt.id
                                }
                            },
                            onLongPress = { attempt ->
                                if (!closingTap()) {
                                    inSelectionMode = true
                                    selectedIds = dragSelect.start(attempt.id, selectedIds)
                                }
                            },
                            listState = duplicatesListState,
                            modifier = Modifier.fillMaxSize().dragToSelect(
                                dragSelect,
                                duplicateIds,
                                itemAt = { point -> duplicatesListState.idAt(point) },
                                scrollBy = { delta -> duplicatesListState.scrollBy(delta) },
                                onSelectionChange = { selectedIds = it },
                                topInset = 0.dp,
                                bottomInset = dupNavClearance,
                            ),
                        )
                        val dupScrubJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
                        FastScroller(
                            fraction = { lazyListScrollFraction(duplicatesListState, headerItems = 0) },
                            scrollable = { lazyListIsScrollableEnough(duplicatesListState, duplicateAttempts.size, headerItems = 0) },
                            isScrolling = { duplicatesListState.isScrollInProgress },
                            scrollActivityKey = { duplicatesListState.firstVisibleItemIndex * 100_000 + duplicatesListState.firstVisibleItemScrollOffset },
                            onScrub = { frac ->
                                dupScrubJob[0]?.cancel()
                                dupScrubJob[0] = scrollTopScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                                    duplicatesListState.scrubToFraction(frac, duplicateAttempts.size, headerItems = 0)
                                }
                            },
                            enabled = duplicateAttempts.isNotEmpty() && !dragSelect.active,
                            reducedMotion = reducedMotion,
                            topPadding = 8.dp,
                            bottomPadding = dupNavClearance + 16.dp,
                            bubbleLabel = { frac ->
                                val idx = (frac * (duplicateAttempts.size - 1)).toInt().coerceIn(0, (duplicateAttempts.size - 1).coerceAtLeast(0))
                                formatPositionLabel(idx, duplicateAttempts.size)
                            },
                            hapticKey = { frac, _ ->
                                val idx = (frac * (duplicateAttempts.size - 1)).toInt().coerceIn(0, (duplicateAttempts.size - 1).coerceAtLeast(0))
                                positionHapticBucket(idx, duplicateAttempts.size)
                            },
                        )
                    }
                }
            }
        } else if (showEmptyState) {
            val searching = searchQuery.isNotBlank()
            Column(modifier = Modifier.fillMaxSize().padding(top = topPaddingWhileSelecting)) {
                fullHeaderContent()
                if (privateOnly && !searching) EmptyState(
                    icon = Icons.Outlined.Lock,
                    title = stringResource(R.string.no_private_downloads),
                    subtitle = stringResource(R.string.no_private_downloads_hint),
                    modifier = Modifier.padding(bottom = navBarClearance()),
                ) else EmptyState(
                    icon = if (searching) Icons.Outlined.Search else if (showDeletedOnly) Icons.Outlined.Delete else if (favoritesOnly) ImageVector.vectorResource(R.drawable.ic_ms_favorite) else Icons.Outlined.Image,
                    title = if (searching) stringResource(R.string.no_matches) else if (showDeletedOnly) stringResource(R.string.nothing_deleted) else if (favoritesOnly) stringResource(R.string.no_favorites_yet) else stringResource(R.string.nothing_here_yet),
                    subtitle = if (searching) stringResource(R.string.try_a_different_search) else if (showDeletedOnly) stringResource(R.string.pictures_you_remove_from_your_device) else if (favoritesOnly) stringResource(R.string.star_a_download_to_pin_it) else stringResource(R.string.downloaded_pictures_will_show_up_in),
                    modifier = Modifier.padding(bottom = navBarClearance()),
                )
            }
        } else if (gridView) {
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            // Gallery-style: edge to edge, hairline gaps, and rows where every tile is as wide as
            // its media's shape needs (justifiedCells) rather than identical squares. A file whose
            // shape isn't known (yet) counts as square.
            // The grid's own width (not the screen's: a tablet's nav rail takes some). Tile sizes
            // come from a phone's width at most, so a wide screen fits more tiles to a row instead
            // of making them huge (one wide picture used to fill a whole tablet screen).
            val gridWidth = maxWidth.value
            val sizeRef = minOf(gridWidth, GRID_SIZE_REF_DP)
            val aspects = remember(visibleItems, shapes) { visibleItems.map { shapes[it.id]?.aspect ?: 1f } }
            fun cellsForSize(sizeIdx: Int): List<JustifiedCell> {
                val (targetFraction, minTileFraction, maxHeightFraction) = LIBRARY_GRID_SIZES[sizeIdx.coerceIn(0, LIBRARY_GRID_SIZES.lastIndex)]
                val baseMaxPerRow = if (sizeIdx == 0) 5 else 4
                return justifiedCells(
                    aspects = aspects,
                    width = gridWidth,
                    maxPerRow = maxOf(baseMaxPerRow, (baseMaxPerRow * gridWidth / GRID_SIZE_REF_DP).toInt()),
                    targetHeight = sizeRef * targetFraction,
                    gap = GRID_GAP_DP,
                    // Portraits cropped only down to 0.6 wide-to-tall: a row of three is taller (bigger
                    // tiles) and shows more of each video.
                    minAspect = 0.6f,
                    // No tile under 30% of the width: a wide video used to squeeze the portraits
                    // sharing its row to a fifth of the screen. Rows that end early for that are
                    // capped at 0.6x the width (tiles crop top and bottom), like Samsung Gallery.
                    maxAspect = 1.78f,
                    minTileWidth = sizeRef * minTileFraction,
                    maxHeight = sizeRef * maxHeightFraction,
                )
            }
            val cells = remember(aspects, gridWidth, gridSize) { cellsForSize(gridSize) }
            val gridGapPx = remember(density) { with(density) { GRID_GAP_DP.dp.roundToPx() } }
            val gridGeometry = remember(cells, gridGapPx, density) { computeGridGeometry(cells, gridGapPx, density) }
            SideEffect {
                currentGridCells = cells
                currentGridGeometry = gridGeometry
                currentGridWidthDp = gridWidth
            }
            // Where each tile is, for the viewer to shrink back into on close (ViewerOrigin): only
            // a tile whose top is inside the grid's own area. Its whole rectangle, not the part
            // that shows (boundsInRoot): a tile running off the bottom, behind the nav bar, was
            // shrunk into as a shorter one, its picture cropped otherwise, and the picture jumped
            // as the tile took over (recorded). The pill's cut (visibleBottom) hides the rest.
            val wholeInRoot: (androidx.compose.ui.layout.LayoutCoordinates) -> androidx.compose.ui.geometry.Rect = {
                androidx.compose.ui.geometry.Rect(it.positionInRoot(), androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat()))
            }
            val gridTilePlaces = remember { mutableMapOf<String, androidx.compose.ui.layout.LayoutCoordinates>() }
            var gridBounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
            // The nav pill's top, as the list finds it (its bottom padding reaches 24 dp above it):
            // a tile partly behind the pill is cut there as the viewer grows out of it or shrinks
            // back, not drawn over the pill to the screen's edge (recorded).
            val pillLift = with(androidx.compose.ui.platform.LocalDensity.current) { (navBarClearance() - 24.dp).toPx() }
            val imageLoader = coil.Coil.imageLoader(context)
            val tileLook: (String, androidx.compose.ui.geometry.Rect) -> com.comfort.app.ui.viewer.ViewerOrigin.Look = { id, r ->
                val pillTop = gridBounds?.let { it.bottom - pillLift }
                // The tile's picture and the part of it that shows (it fills the tile, cropped):
                // the viewer starts as a copy of it, and fades back into it as it closes, not
                // into a frame of the video that wasn't the tile's (recorded).
                val bmp = imageLoader.memoryCache?.get(coil.memory.MemoryCache.Key(com.comfort.app.util.thumbnailCacheKey(id)))?.bitmap
                    ?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
                val src = bmp?.let {
                    val k = maxOf(r.width / it.width, r.height / it.height)
                    val w = r.width / k
                    val h = r.height / k
                    android.graphics.RectF((it.width - w) / 2f, (it.height - h) / 2f, (it.width + w) / 2f, (it.height + h) / 2f)
                }
                com.comfort.app.ui.viewer.ViewerOrigin.Look(
                    r, 0f, 0f, bmp?.takeIf { src != null }, src,
                    visibleBottom = pillTop?.takeIf { r.bottom > it } ?: Float.POSITIVE_INFINITY,
                )
            }
            // The latest (the mini player moves the pill), for the locator kept from the first frame.
            val currentTileLook by androidx.compose.runtime.rememberUpdatedState(tileLook)
            androidx.compose.runtime.DisposableEffect(Unit) {
                val locate: (String) -> com.comfort.app.ui.viewer.ViewerOrigin.Look? = locate@{ id ->
                    val c = gridTilePlaces[id]?.takeIf { it.isAttached } ?: return@locate null
                    val r = wholeInRoot(c)
                    val area = gridBounds ?: return@locate null
                    if (r.width <= 0f || r.top < area.top || r.top >= area.bottom) return@locate null
                    currentTileLook(id, r).takeIf { r.top < it.visibleBottom - 8f }
                }
                com.comfort.app.ui.viewer.ViewerOrigin.locator = locate
                onDispose {
                    if (com.comfort.app.ui.viewer.ViewerOrigin.locator === locate) com.comfort.app.ui.viewer.ViewerOrigin.locator = null
                }
            }
            // Samsung Gallery-style continuous two-layer cross-morph pinch zoom:
            // Both Layer A (current grid) and Layer B (next density) anchor at top-left right below
            // the Library header (TransformOrigin(0f, headerBottomFraction)) and are clipped below
            // the header, while an unscaled stationary header renders cleanly on top so it never
            // moves, scales, clips, or gets overlapped by scaling tiles.
            val pinchAnim = remember { androidx.compose.animation.core.Animatable(0f) }
            var livePinchProgress by remember { mutableFloatStateOf(0f) }
            var pinchActive by remember { mutableStateOf(false) }
            var pinchSettling by remember { mutableStateOf(false) }
            var headerTopInGrid by remember { mutableFloatStateOf(0f) }
            var headerHeightPx by remember { mutableIntStateOf(0) }
            var frozenHeaderTop by remember { mutableFloatStateOf(0f) }
            var frozenHeaderBottom by remember { mutableFloatStateOf(0f) }
            var pinchSettleJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
            val latestGridSize by rememberUpdatedState(gridSize)
            LaunchedEffect(isVisible, selectionMode) {
                if (!isVisible || selectionMode) {
                    pinchSettleJob?.cancel()
                    pinchActive = false
                    pinchSettling = false
                    livePinchProgress = 0f
                    pinchAnim.snapTo(0f)
                }
            }

            fun currentPinchProgress(): Float = if (pinchActive) livePinchProgress else pinchAnim.value
            val morphTargetSize: Int? by remember(gridSize, reducedMotion) {
                derivedStateOf {
                    if (reducedMotion || (!pinchActive && !pinchSettling)) {
                        null
                    } else {
                        val p = currentPinchProgress()
                        val dir = when {
                            p > 0.005f -> +1
                            p < -0.005f -> -1
                            else -> 0
                        }
                        if (dir == 0) null else {
                            val next = (gridSize + dir).coerceIn(0, LIBRARY_GRID_SIZES.lastIndex)
                            if (next != gridSize) next else null
                        }
                    }
                }
            }
            val targetMorphSize = morphTargetSize
            val isPinchMorphing = targetMorphSize != null
            // Exact visual ratio between adjacent LIBRARY_GRID_SIZES levels (~1.54x) so Layer A
            // tiles match Layer B tile scale cleanly as they cross-fade.
            fun stepVisualRatio(fromIdx: Int, toIdx: Int): Float {
                val fromFrac = LIBRARY_GRID_SIZES[fromIdx.coerceIn(0, LIBRARY_GRID_SIZES.lastIndex)].first
                val toFrac = LIBRARY_GRID_SIZES[toIdx.coerceIn(0, LIBRARY_GRID_SIZES.lastIndex)].first
                val raw = if (toFrac >= fromFrac) (toFrac / fromFrac) else (fromFrac / toFrac)
                return raw.coerceIn(1.25f, 1.65f)
            }
            val ghostCells = remember(aspects, gridWidth, targetMorphSize) {
                targetMorphSize?.let { cellsForSize(it) }
            }
            // Start Layer B at Layer A's exact scroll position on frame 0 (no 1-frame scroll jump).
            val ghostGridState = remember(targetMorphSize) {
                androidx.compose.foundation.lazy.grid.LazyGridState(
                    firstVisibleItemIndex = gridState.firstVisibleItemIndex,
                    firstVisibleItemScrollOffset = gridState.firstVisibleItemScrollOffset,
                )
            }
            // Keep thumbnail decode sizes stable while pinching/settling so both layers hit Coil's
            // RAM cache immediately with zero blank flashes.
            var settledThumbCells by remember { mutableStateOf(cells) }
            LaunchedEffect(cells, pinchActive, pinchSettling) {
                if (!pinchActive && !pinchSettling) settledThumbCells = cells
            }

            // Layer B (behind Layer A): ultra-lightweight target grid density revealed as Layer A's
            // tiles fade out during an active pinch cross-morph. Clipped strictly below the Library
            // header and anchored at top-left right under the header (matching Samsung Gallery).
            if (targetMorphSize != null && ghostCells != null) {
                val ratio = stepVisualRatio(gridSize, targetMorphSize)
                LazyVerticalGrid(
                    columns = GridCells.Fixed(JUSTIFIED_COLUMNS),
                    state = ghostGridState,
                    contentPadding = PaddingValues(top = topPaddingWhileSelecting, bottom = navBarClearance()),
                    horizontalArrangement = Arrangement.spacedBy(GRID_GAP_DP.dp),
                    verticalArrangement = Arrangement.spacedBy(GRID_GAP_DP.dp),
                    userScrollEnabled = false,
                    modifier = Modifier
                        .fillMaxSize()
                        .drawWithContent {
                            clipRect(top = frozenHeaderBottom) {
                                this@drawWithContent.drawContent()
                            }
                        }
                        .graphicsLayer {
                            val p = currentPinchProgress()
                            val t = kotlin.math.abs(p).coerceIn(0f, 1f)
                            val eased = t * t * (3f - 2f * t)
                            val s = if (p > 0f) {
                                (1f / ratio) + (1f - 1f / ratio) * t
                            } else {
                                ratio - (ratio - 1f) * t
                            }
                            val gridH = (gridBounds?.height ?: size.height).coerceAtLeast(1f)
                            val pivotY = (frozenHeaderBottom / gridH).coerceIn(0f, 0.85f)
                            scaleX = s
                            scaleY = s
                            alpha = (0.25f + 0.75f * eased).coerceIn(0f, 1f)
                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, pivotY)
                        },
                ) {
                    item(key = "ghost_header_spacer", span = { GridItemSpan(maxLineSpan) }) {
                        Spacer(Modifier.height(with(density) { headerHeightPx.toDp() }))
                    }
                    gridItemsIndexed(
                        visibleItems,
                        key = { _, item -> item.id },
                        contentType = { _, _ -> "ghost_tile" },
                        span = { index, _ -> GridItemSpan(ghostCells.getOrNull(index)?.span ?: JUSTIFIED_COLUMNS / 3) },
                    ) { index, item ->
                        val cell = ghostCells.getOrNull(index)
                        val cellHeightDp = cell?.height ?: (gridWidth / 3)
                        val thumbCell = settledThumbCells.getOrNull(index) ?: cell
                        val (thumbW, thumbH) = gridThumbnailSizePx(
                            gridWidthDp = gridWidth,
                            span = thumbCell?.span ?: (JUSTIFIED_COLUMNS / 3),
                            heightDp = thumbCell?.height ?: cellHeightDp,
                            density = density,
                        )
                        val hasThumb = !item.thumbnailPath.isNullOrBlank() && item.status != DownloadStatus.DELETED
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(cellHeightDp.dp)
                                .background(MaterialTheme.colorScheme.surfaceContainer),
                        ) {
                            if (hasThumb) {
                                LibraryThumbnail(
                                    item = item,
                                    modifier = Modifier.fillMaxSize(),
                                    requestWidthPx = thumbW,
                                    requestHeightPx = thumbH,
                                )
                            }
                        }
                    }
                }
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(JUSTIFIED_COLUMNS),
                state = gridState,
                contentPadding = PaddingValues(top = topPaddingWhileSelecting, bottom = navBarClearance()),
                horizontalArrangement = Arrangement.spacedBy(GRID_GAP_DP.dp),
                verticalArrangement = Arrangement.spacedBy(GRID_GAP_DP.dp),
                // Pinch out for bigger tiles, in for smaller — continuous cross-morph, remembered.
                // While a drag selects, the grid doesn't scroll by the finger (DragSelect.kt).
                userScrollEnabled = !dragSelect.active && !pinchActive,
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        if (isPinchMorphing && frozenHeaderBottom > 0f) {
                            clipRect(top = frozenHeaderBottom) {
                                this@drawWithContent.drawContent()
                            }
                        } else {
                            this@drawWithContent.drawContent()
                        }
                    }
                    .graphicsLayer {
                        val p = currentPinchProgress()
                        if (p != 0f) {
                            val t = kotlin.math.abs(p).coerceIn(0f, 1f)
                            val targetIdx = morphTargetSize
                            val s = if (targetIdx != null) {
                                val ratio = stepVisualRatio(gridSize, targetIdx)
                                if (p > 0f) {
                                    1f + (ratio - 1f) * t
                                } else {
                                    1f - (1f - 1f / ratio) * t
                                }
                            } else {
                                // At min/max boundary: subtle damped bounce.
                                1f + p * 0.35f
                            }
                            val gridH = (gridBounds?.height ?: size.height).coerceAtLeast(1f)
                            val pivotY = (frozenHeaderBottom / gridH).coerceIn(0f, 0.85f)
                            scaleX = s
                            scaleY = s
                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, pivotY)
                        }
                    }
                    .onGloballyPositioned { gridBounds = it.boundsInRoot() }
                    .pointerInput(sortTouchGuard) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                            val changes = event.changes
                            if (changes.any { it.pressed && !it.previousPressed }) {
                                sortTouchGuard.onCardTouchDown()
                            }
                            if (changes.none { it.pressed } && sortTouchGuard.gestureSuppressed) {
                                sortTouchGuard.onCardTouchEnd()
                            }
                        }
                    }
                }.dragToSelect(
                    dragSelect, visibleIds,
                    itemAt = { gridState.idAt(it) },
                    scrollBy = { gridState.scrollBy(it) },
                    onSelectionChange = { selectedIds = it },
                    topInset = selectionBarInset,
                    bottomInset = navBarClearance(),
                ).pinchSteps(
                    enabled = { !dragSelect.active && !selectionMode },
                    canStep = { step ->
                        (latestGridSize + step).coerceIn(0, LIBRARY_GRID_SIZES.lastIndex) != latestGridSize
                    },
                    onProgress = { progress, _ ->
                        if (!reducedMotion) {
                            if (!pinchActive && !pinchSettling) {
                                val headerVisible = gridState.firstVisibleItemIndex == 0 && headerHeightPx > 0
                                frozenHeaderTop = if (headerVisible) headerTopInGrid else -headerHeightPx.toFloat()
                                frozenHeaderBottom = if (headerVisible) (headerTopInGrid + headerHeightPx).coerceAtLeast(0f) else 0f
                                if (headerVisible) {
                                    nearTopTransformActive = false
                                    compactBarReveal.hide()
                                }
                            }
                            pinchSettleJob?.cancel()
                            pinchSettling = false
                            livePinchProgress = progress
                            pinchActive = true
                        }
                    },
                    onCommitStep = { step ->
                        val cur = latestGridSize
                        val next = (cur + step).coerceIn(0, LIBRARY_GRID_SIZES.lastIndex)
                        if (next != cur) {
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
                            gridSize = next
                            GalleryDlPreferences.setLibraryGridSize(context, next)
                        }
                    },
                    onRelease = { finalProgress ->
                        pinchActive = false
                        val dir = if (finalProgress >= 0f) +1 else -1
                        val cur = latestGridSize
                        val next = (cur + dir).coerceIn(0, LIBRARY_GRID_SIZES.lastIndex)
                        val shouldCommit = !reducedMotion && next != cur && kotlin.math.abs(finalProgress) >= 0.40f
                        pinchSettleJob?.cancel()
                        if (reducedMotion) {
                            if (next != cur && kotlin.math.abs(finalProgress) >= 0.40f) {
                                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
                                gridSize = next
                                GalleryDlPreferences.setLibraryGridSize(context, next)
                            }
                            livePinchProgress = 0f
                            pinchSettling = false
                        } else {
                            pinchSettling = true
                            pinchSettleJob = scrollTopScope.launch {
                                try {
                                    pinchAnim.snapTo(finalProgress)
                                    val target = if (shouldCommit) dir.toFloat() else 0f
                                    pinchAnim.animateTo(
                                        target,
                                        androidx.compose.animation.core.spring(
                                            dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
                                            stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
                                        ),
                                    )
                                    if (shouldCommit) {
                                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
                                        gridSize = next
                                        GalleryDlPreferences.setLibraryGridSize(context, next)
                                    }
                                } finally {
                                    if (!pinchActive) {
                                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                                            pinchAnim.snapTo(0f)
                                        }
                                        livePinchProgress = 0f
                                        pinchSettling = false
                                    }
                                }
                            }
                        }
                    },
                ),
            ) {
                // Full-width span so the header isn't squeezed into a single grid cell's own 1/3
                // column — same instance, same fullHeaderContent(), as the list branch below.
                // Track its exact position & height when idle; while pinching, both grids clip below
                // frozenHeaderBottom and an unscaled stationary header renders cleanly on top.
                item(key = "library_header", contentType = "header", span = { GridItemSpan(maxLineSpan) }) {
                    Box(
                        modifier = Modifier
                            .onGloballyPositioned { coords ->
                                if (!pinchActive && !pinchSettling) {
                                    headerTopInGrid = coords.positionInParent().y
                                    headerHeightPx = coords.size.height
                                }
                            }
                            // Hide the inline header copy while the stationary overlay is drawn on
                            // top during pinch zoom, so scaled header chips can never bleed into
                            // the first thumbnail.
                            .graphicsLayer {
                                alpha = if (isPinchMorphing && frozenHeaderBottom > 0f) 0f else 1f
                            },
                    ) {
                        fullHeaderContent()
                    }
                }
                gridItemsIndexed(
                    visibleItems,
                    key = { _, item -> item.id },
                    contentType = { _, _ -> "tile" },
                    span = { index, _ -> GridItemSpan(cells.getOrNull(index)?.span ?: JUSTIFIED_COLUMNS / 3) },
                ) { index, item ->
                    // Where the tile is, for the viewer to grow out of (ViewerOrigin); kept, not
                    // measured into a state (no recomposition as it moves).
                    val tilePlace = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
                    // Just switched from the list: the tiles come in one after another (LibraryViewSwitch).
                    val arrive = remember {
                        if (!reducedMotion && LibraryViewSwitch.fresh()) androidx.compose.animation.core.Animatable(0f) else null
                    }
                    if (arrive != null) {
                        val step = (index + 1 - gridState.firstVisibleItemIndex).coerceIn(0, LibraryViewSwitch.MAX_STEPS)
                        LaunchedEffect(Unit) {
                            kotlinx.coroutines.delay(step * LibraryViewSwitch.STEP_MS)
                            arrive.animateTo(1f, androidx.compose.animation.core.tween(LibraryViewSwitch.DURATION_MS, easing = androidx.compose.animation.core.LinearOutSlowInEasing))
                        }
                    }
                    androidx.compose.runtime.DisposableEffect(item.id) { onDispose { gridTilePlaces.remove(item.id) } }
                    val cell = cells.getOrNull(index)
                    val cellHeightDp = cell?.height ?: (gridWidth / 3)
                    val tileHeight = cellHeightDp.dp
                    val thumbCell = settledThumbCells.getOrNull(index) ?: cell
                    val (thumbW, thumbH) = gridThumbnailSizePx(
                        gridWidthDp = gridWidth,
                        span = thumbCell?.span ?: (JUSTIFIED_COLUMNS / 3),
                        heightDp = thumbCell?.height ?: cellHeightDp,
                        density = density,
                    )
                    HistoryGridItem(
                        item = item,
                        height = tileHeight,
                        shape = shapes[item.id],
                        deletedFilesCount = deletedCounts[item.id] ?: 0,
                        selected = item.id in selectedIds,
                        selectionMode = selectionMode,
                        requestWidthPx = thumbW,
                        requestHeightPx = thumbH,
                        suppressPress = sortTouchGuard.suppressComposeCardPress,
                        onTap = {
                            if (selectionMode && !closingTap()) {
                                selectedIds = if (item.id in selectedIds) selectedIds - item.id else selectedIds + item.id
                            }
                        },
                        onLongPress = {
                            if (!closingTap()) {
                                inSelectionMode = true
                                selectedIds = dragSelect.start(item.id, selectedIds)
                            }
                        },
                        onOpen = {
                            if (!closingTap()) {
                                tilePlace[0]?.takeIf { it.isAttached }?.let { com.comfort.app.ui.viewer.ViewerOrigin.set(item.id, tileLook(item.id, wholeInRoot(it))) }
                                openViewer(com.comfort.app.ui.viewer.MediaViewerRequest(visibleItems, item.id))
                            }
                        },
                        onDelete = { requestDelete(setOf(item.id)) },
                        onDeleteFromPhone = { requestDeleteFromPhone(setOf(item.id)) },
                        onTogglePrivate = { movePrivate(setOf(item.id), !item.isPrivate) },
                        onToggleFavorite = { viewModel.setFavorite(item.id, !item.isFavorite) },
                        onRename = { newTitle -> viewModel.renameDownload(item.id, newTitle) },
                        onRedownload = { viewModel.redownloadDeleted(item.id) },
                        onDownloadMissing = { viewModel.downloadMissing(item.id) },
                        modifier = Modifier
                            .animateItem(
                                fadeInSpec = null,
                                fadeOutSpec = if (!reducedMotion && item.id in leavingIds) androidx.compose.animation.core.tween(220) else null,
                                placementSpec = if (!reducedMotion && leavingIds.isNotEmpty()) {
                                    androidx.compose.animation.core.tween(320, delayMillis = 120, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                                } else null,
                            )
                            .smoothTileSize(tileHeight) { !reducedMotion && leavingIds.isNotEmpty() }
                            .onPlaced { tilePlace[0] = it; gridTilePlaces[item.id] = it }
                            // Its item out in the viewer: an empty place. Also fades out smoothly
                            // during a two-layer pinch cross-morph (while the header stays opaque).
                            .graphicsLayer {
                                val p = arrive?.value ?: 1f
                                val fadeOut = if (morphTargetSize != null) {
                                    val t = kotlin.math.abs(currentPinchProgress()).coerceIn(0f, 1f)
                                    1f - (t * t * (3f - 2f * t))
                                } else 1f
                                alpha = if (com.comfort.app.ui.viewer.ViewerOrigin.hiddenCardId == item.id) 0f else p * fadeOut
                                translationY = (1f - p) * LibraryViewSwitch.RISE_DP.dp.toPx()
                            },
                    )
                }
            }
            // Stationary, unscaled, unclipped Library header overlay during an active pinch so the
            // header never shifts, scales, clips on the right, or gets overlapped by scaling tiles.
            if (isPinchMorphing && frozenHeaderBottom > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer { translationY = frozenHeaderTop }
                        .background(MaterialTheme.colorScheme.background),
                ) {
                    renderHeader(true)
                }
            }
            }
        } else {
            // Native Android RecyclerView for the Library list (item 0 is a ComposeView hosting
            // fullHeaderContent, cards are recycled native ViewHolders — avoids Compose per-card
            // composition/measurement on budget/midrange CPUs during fast flings).
            val twoColumns = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            LibraryRecyclerList(
                items = visibleItems,
                shapes = shapes,
                deletedCounts = deletedCounts,
                selectedIds = selectedIds,
                selectionMode = selectionMode,
                activeMenuItemId = activeMenuItem?.first?.id,
                swipeToRemove = swipeToRemove,
                twoColumns = twoColumns,
                reducedMotion = reducedMotion,
                userScrollEnabled = !dragSelect.active,
                bottomPadding = navBarClearance(),
                state = recyclerState,
                headerContent = fullHeaderContent,
                onScrollDelta = { dy, current ->
                    onLibraryScrollDelta(dy.toFloat(), current)
                },
                onTap = { item ->
                    if (selectionMode && !closingTap()) {
                        selectedIds = if (item.id in selectedIds) selectedIds - item.id else selectedIds + item.id
                    }
                },
                onLongPress = { item ->
                    if (!closingTap()) {
                        inSelectionMode = true
                        selectedIds = dragSelect.start(item.id, selectedIds)
                    }
                },
                onOpen = { item -> if (!closingTap()) openViewer(com.comfort.app.ui.viewer.MediaViewerRequest(visibleItems, item.id)) },
                onOpenBatch = { item -> if (!closingTap()) BatchViewRequest.download = item },
                onOpenMenu = { item, anchor -> if (!closingTap()) activeMenuItem = item to anchor },
                onCardTouchDown = { sortTouchGuard.onCardTouchDown() },
                onCardTouchEnd = { sortTouchGuard.onCardTouchEnd() },
                onSwipeDelete = { item ->
                    if (item.status == DownloadStatus.DELETED) requestDelete(setOf(item.id))
                    else requestDeleteAsSet(setOf(item.id))
                },
                modifier = Modifier.fillMaxSize().dragToSelect(
                    dragSelect, visibleIds,
                    itemAt = { point -> recyclerState.idAt(point) },
                    scrollBy = { delta -> recyclerState.scrollBy(delta) },
                    onSelectionChange = { selectedIds = it },
                    topInset = selectionBarInset,
                    bottomInset = navBarClearance(),
                ),
            )
        }

        // Compose DownloadActionsMenu & RenameDialog triggered from the RecyclerView's ⋮ button.
        renameItem?.let { item ->
            RenameDialog(
                currentTitle = item.title.ifBlank { item.url },
                onDismiss = { renameItem = null },
                onConfirm = { newTitle -> viewModel.renameDownload(item.id, newTitle); renameItem = null },
            )
        }
        activeMenuItem?.let { (item, anchor) ->
            Box(modifier = Modifier.offset { anchor }) {
                DownloadActionsMenu(
                    item = item,
                    deletedFilesCount = deletedCounts[item.id] ?: 0,
                    expanded = true,
                    onDismiss = { activeMenuItem = null },
                    onToggleFavorite = { viewModel.setFavorite(item.id, !item.isFavorite) },
                    onRename = { renameItem = item },
                    onRedownload = { viewModel.redownloadDeleted(item.id) },
                    onDownloadMissing = { viewModel.downloadMissing(item.id) },
                    onDelete = { requestDelete(setOf(item.id)) },
                    onDeleteFromPhone = { requestDeleteFromPhone(setOf(item.id)) },
                    onTogglePrivate = { movePrivate(setOf(item.id), !item.isPrivate) },
                )
            }
        }

        // The fade behind the floating nav pill is MainScreen's, shared by every page under it.

        // A chip switched (Deleted, Duplicates, Audio, Favourites): what's under the header comes
        // in with a fade rather than all at once. A cover in the page's colour, from the header's
        // bottom down, fading away: the same for the list (a RecyclerView), the grid, the
        // duplicates and the empty states, and the header and its chips stay as they are.
        val pageColor = MaterialTheme.colorScheme.background
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind {
                    // Covered already on the frame the chip changes: the fade's effect only starts
                    // a frame later, and the new list showed for that one frame first.
                    val seen = filtersSeen
                    val switching = seen != null &&
                        seen != listOf(favoritesOnly, showDeletedOnly, showDuplicatesOnly, audioOnly, privateOnly)
                    val a = if (switching) 1f else filterReveal.value
                    if (a <= 0f) return@drawBehind
                    val top = (headerBottomInRoot - branchTopInRoot).coerceIn(0f, size.height)
                    drawRect(pageColor.copy(alpha = a), topLeft = Offset(0f, top), size = Size(size.width, size.height - top))
                },
        )
        // Right-edge Material 3 fast scroller for Library Grid and List views.
        val libraryStatusBarTop = androidx.compose.foundation.layout.WindowInsets.statusBarsIgnoringVisibility
            .asPaddingValues().calculateTopPadding()
        val libraryBottomClearance = navBarClearance()
        val libraryBottomClearancePx = with(density) { libraryBottomClearance.toPx() }
        val libraryGapPx = remember(density) { with(density) { GRID_GAP_DP.dp.roundToPx() } }
        val fallbackHeaderPx = remember(density) { with(density) { 240.dp.toPx() } }
        val scrubJobRef = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
        val scrubNowMs = remember(visibleItems.size, sortOption) { System.currentTimeMillis() }
        val videoTypeLabel = stringResource(LibraryFileType.VIDEO.labelRes)
        val photoTypeLabel = stringResource(LibraryFileType.PHOTO.labelRes)
        val audioTypeLabel = stringResource(LibraryFileType.AUDIO.labelRes)
        val comicTypeLabel = stringResource(LibraryFileType.COMIC.labelRes)
        val otherTypeLabel = stringResource(LibraryFileType.OTHER.labelRes)
        val fileTypeLabel: (LibraryFileType) -> String = remember(
            videoTypeLabel,
            photoTypeLabel,
            audioTypeLabel,
            comicTypeLabel,
            otherTypeLabel,
        ) {
            { type ->
                when (type) {
                    LibraryFileType.VIDEO -> videoTypeLabel
                    LibraryFileType.PHOTO -> photoTypeLabel
                    LibraryFileType.AUDIO -> audioTypeLabel
                    LibraryFileType.COMIC -> comicTypeLabel
                    LibraryFileType.OTHER -> otherTypeLabel
                }
            }
        }
        // Auto-scroll Library behind the viewer so the active item lands above the FAB whenever
        // the user swipes to an item that is currently off-screen. Never scroll on initial tap of
        // a card that is already on screen.
        val activeViewerDownloadId = com.comfort.app.ui.viewer.ViewerOrigin.viewingId?.substringBefore('#')
        var initialViewerDownloadId by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(activeViewerDownloadId, gridView, visibleItems) {
            val targetId = activeViewerDownloadId
            if (targetId == null) {
                initialViewerDownloadId = null
                return@LaunchedEffect
            }
            if (initialViewerDownloadId == null) {
                initialViewerDownloadId = targetId
            }
            val isInitialOpen = targetId == initialViewerDownloadId
            val itemPos = visibleItems.indexOfFirst { it.id == targetId }
            if (itemPos < 0) return@LaunchedEffect
            val listIndex = itemPos + 1
            // Only treat an item as off-screen when it's outside the normal visible area above the
            // nav bar; when we do scroll an off-screen item into view, land it above the 56 dp
            // bottom-left scroll-to-top FAB (+16 dp gap).
            val visibleClearancePx = libraryBottomClearancePx
            val landingClearancePx = libraryBottomClearancePx + with(density) { 72.dp.toPx() }
            if (gridView) {
                val info = gridState.layoutInfo
                val existing = info.visibleItemsInfo.firstOrNull { it.index == listIndex }
                if (isInitialOpen && existing != null) return@LaunchedEffect
                val visibleBottom = (info.viewportEndOffset - visibleClearancePx).coerceAtLeast(0f)
                if (existing != null && existing.offset.y >= 0 && existing.offset.y + existing.size.height <= visibleBottom) {
                    return@LaunchedEffect
                }
                val landingBottom = (info.viewportEndOffset - landingClearancePx).coerceAtLeast(0f)
                gridState.scrollToItem(listIndex, 0)
                androidx.compose.runtime.withFrameNanos { }
                val placed = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listIndex }
                if (placed != null) {
                    val desiredTop = (landingBottom - placed.size.height - libraryGapPx).coerceAtLeast(0f)
                    if (desiredTop > 0f) gridState.scrollBy(-desiredTop)
                }
            } else {
                recyclerState.scrollItemToBottomIfOffscreen(
                    listIndex = listIndex,
                    visibleClearancePx = visibleClearancePx.toInt(),
                    landingClearancePx = landingClearancePx.toInt(),
                    skipIfAnyVisible = isInitialOpen,
                )
            }
        }
        FastScroller(
            fraction = {
                if (gridView) {
                    val headerPx = measuredHeaderHeightPx.takeIf { it > 0f } ?: fallbackHeaderPx
                    gridScrollFraction(gridState, currentGridGeometry, headerPx, libraryGapPx, libraryBottomClearancePx)
                } else {
                    recyclerState.scrollFraction
                }
            },
            scrollable = {
                if (gridView) {
                    val headerPx = measuredHeaderHeightPx.takeIf { it > 0f } ?: fallbackHeaderPx
                    gridIsScrollableEnough(gridState, currentGridGeometry, headerPx, libraryGapPx, libraryBottomClearancePx)
                } else {
                    recyclerState.isScrollableEnough
                }
            },
            isScrolling = {
                if (gridView) gridState.isScrollInProgress else recyclerState.isScrollInProgress
            },
            scrollActivityKey = {
                if (gridView) {
                    gridState.firstVisibleItemIndex * 100_000 + gridState.firstVisibleItemScrollOffset
                } else {
                    recyclerState.scrollActivityTick
                }
            },
            onScrubStart = {
                isFastScrubbing = true
                compactBarReveal.hide()
                nearTopTransformActive = false
            },
            onScrub = { frac ->
                if (gridView) {
                    val headerPx = measuredHeaderHeightPx.takeIf { it > 0f } ?: fallbackHeaderPx
                    val viewportPx = gridState.layoutInfo.viewportSize.height.toFloat().coerceAtLeast(1f)
                    val (itemIdx, offsetPx, _) = gridScrubTarget(
                        fraction = frac,
                        geometry = currentGridGeometry,
                        headerPx = headerPx,
                        gapPx = libraryGapPx,
                        viewportPx = viewportPx,
                        bottomPaddingPx = libraryBottomClearancePx,
                    )
                    scrubJobRef[0]?.cancel()
                    scrubJobRef[0] = scrollTopScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                        gridState.scrollToItem(itemIdx, offsetPx)
                    }
                } else {
                    recyclerState.scrubToFraction(frac, visibleItems.size)
                }
            },
            onScrubEnd = {
                isFastScrubbing = false
                if (scrollValuePx <= 4f) {
                    compactBarReveal.hide()
                    nearTopTransformActive = false
                }
            },
            enabled = !showEmptyState && !showDuplicatesOnly && !dragSelect.active && visibleItems.isNotEmpty(),
            fadeOutQuietly = isScrollingToTop,
            reducedMotion = reducedMotion,
            topPadding = if (selectionMode) {
                with(density) { selectionBarHeightPx.toDp() } + 8.dp
            } else {
                val headerDp = with(density) { measuredHeaderHeightPx.toDp() }
                (if (headerDp > 0.dp) headerDp else libraryStatusBarTop + 176.dp) + 4.dp
            },
            // With the scroll-to-top FAB on the bottom-left, the right-edge fast scroller can
            // extend all the way down above the navigation bar clearance.
            bottomPadding = libraryBottomClearance + 8.dp,
            bubbleLabel = { frac ->
                if (visibleItems.isEmpty()) {
                    null
                } else {
                    val idx = if (gridView) {
                        val headerPx = measuredHeaderHeightPx.takeIf { it > 0f } ?: fallbackHeaderPx
                        val viewportPx = gridState.layoutInfo.viewportSize.height.toFloat().coerceAtLeast(1f)
                        gridScrubTarget(
                            fraction = frac,
                            geometry = currentGridGeometry,
                            headerPx = headerPx,
                            gapPx = libraryGapPx,
                            viewportPx = viewportPx,
                            bottomPaddingPx = libraryBottomClearancePx,
                        ).third
                    } else {
                        (frac * (visibleItems.size - 1)).toInt().coerceIn(0, visibleItems.lastIndex)
                    }
                    visibleItems.getOrNull(idx)?.let { item ->
                        formatLibraryFastScrollLabel(
                            item = item,
                            sort = sortOption,
                            nowMs = scrubNowMs,
                            todayLabel = todayLabel,
                            yesterdayLabel = yesterdayLabel,
                            shape = shapes[item.id],
                            fileTypeLabel = fileTypeLabel,
                        )
                    }
                }
            },
        )
        val showScrollToTopFab by remember {
            derivedStateOf {
                // Index 0 is the header itself now, so a real row's Nth position is index N+1 —
                // the +1 keeps the FAB appearing after the same number of real rows as before.
                !selectionMode && !showDuplicatesOnly && !isFastScrubbing &&
                    (if (gridView) gridState.firstVisibleItemIndex else recyclerState.firstVisibleItemIndex) >= 7
            }
        }
        AnimatedVisibility(
            visible = showScrollToTopFab,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(200)),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(bottom = navBarClearance(), start = 24.dp),
        ) {
            FloatingActionButton(
                onClick = {
                    if (isScrollingToTop) return@FloatingActionButton
                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
                    compactBarReveal.hide()
                    nearTopTransformActive = false
                    isScrollingToTop = true
                    scrollTopScope.launch {
                        try {
                            if (reducedMotion) {
                                if (gridView) gridState.scrollToItem(0) else recyclerState.scrollToTop(smooth = false)
                            } else if (gridView) {
                                gridState.fastSmoothScrollToTop(
                                    context = context,
                                    items = visibleItems,
                                    gridWidthDp = currentGridWidthDp,
                                    density = density,
                                    cells = currentGridCells,
                                    measuredHeaderHeightPx = measuredHeaderHeightPx,
                                )
                            } else {
                                recyclerState.smoothScrollToTop()
                            }
                        } finally {
                            isScrollingToTop = false
                            compactBarReveal.hide()
                            nearTopTransformActive = false
                        }
                    }
                },
                shape = CircleShape,
                containerColor = Color.Black,
                contentColor = Color.White,
                modifier = Modifier.reportsFabInset("library_top"),
            ) {
                Icon(Icons.Outlined.ArrowUpward, contentDescription = stringResource(R.string.scroll_to_top))
            }
        }
        }

        // Only once the real header has scrolled away (same threshold the compact bar uses), and
        // never in the static-header branches, whose header can't scroll away at all — the list's
        // scroll state is left over from before switching into them and doesn't mean anything there.
        // derivedStateOf: scrollValuePx changes on every scrolled pixel, and reading it directly
        // here made the whole Library screen recompose on every scroll frame (a real source of the
        // scroll jank reported live). Only the crossing of the threshold matters.
        val pastHeader by remember { derivedStateOf { scrollValuePx >= compactBarThresholdPx } }
        val statusBarScrimVisible = !selectionMode && !usingStaticFullHeaderBranch && pastHeader
        val statusBarScrimAlpha = animateFloatAsState(
            targetValue = if (statusBarScrimVisible) 1f else 0f,
            animationSpec = tween(200),
            label = "library-status-bar-scrim",
        )
        StatusBarScrim(alpha = { statusBarScrimAlpha.value }, modifier = Modifier.align(Alignment.TopStart))

        if (selectionMode) {
            TopAppBar(
                title = {
                    Text(
                        stringResource(R.string.x_selected, selectedIds.size),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = { exitSelection() }) {
                        Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.cancel_selection))
                    }
                },
                actions = {
                    val hasSelection = selectedIds.isNotEmpty()
                    val selectableIds = if (showDuplicatesOnly) duplicateIds else visibleIds
                    val allSelected = isAllLibraryItemsSelected(selectedIds, selectableIds)
                    IconButton(onClick = { selectedIds = toggleSelectAllLibraryIds(selectedIds, selectableIds) }) {
                        Icon(
                            if (allSelected) Icons.Outlined.Deselect else Icons.Outlined.SelectAll,
                            contentDescription = stringResource(if (allSelected) R.string.deselect_all else R.string.select_all),
                        )
                    }
                    if (showDuplicatesOnly) {
                        IconButton(enabled = hasSelection, onClick = {
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm)
                            val picked = duplicateAttempts.filter { it.id in selectedIds }
                            viewModel.redownloadDuplicates(picked)
                            exitSelection()
                        }) {
                            Icon(
                                Icons.Outlined.Restore,
                                contentDescription = stringResource(R.string.redownload),
                            )
                        }
                        IconButton(enabled = hasSelection, onClick = {
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm)
                            viewModel.dismissDuplicateAttempts(selectedIds)
                            exitSelection()
                        }) {
                            Icon(
                                Icons.Outlined.Delete,
                                contentDescription = stringResource(R.string.remove_selected),
                                tint = if (hasSelection) MaterialTheme.colorScheme.error else LocalContentColor.current,
                            )
                        }
                    } else {
                        IconButton(enabled = hasSelection, onClick = {
                            val candidateItems = (historyItems + deletedItems).filter { it.id in selectedIds && it.status != DownloadStatus.DELETED }
                            val uris = candidateItems.mapNotNull {
                                (it.mediaUri ?: it.thumbnailPath)?.takeIf { p -> p.isNotBlank() }?.let { p -> Uri.parse(p) }
                            }
                            if (uris.isNotEmpty()) {
                                scrollTopScope.launch {
                                    val mimeTypes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        uris.mapNotNull { runCatching { context.contentResolver.getType(it) }.getOrNull() }.toSet()
                                    }
                                    val resolvedType = when {
                                        mimeTypes.size == 1 -> mimeTypes.single()
                                        mimeTypes.isNotEmpty() && mimeTypes.all { it.startsWith("image/") } -> "image/*"
                                        mimeTypes.isNotEmpty() && mimeTypes.all { it.startsWith("video/") } -> "video/*"
                                        mimeTypes.isNotEmpty() && mimeTypes.all { it.startsWith("audio/") } -> "audio/*"
                                        else -> "*/*"
                                    }
                                    val intent = if (uris.size == 1) {
                                        Intent(Intent.ACTION_SEND).apply {
                                            type = resolvedType
                                            putExtra(Intent.EXTRA_STREAM, uris.first())
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                    } else {
                                        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                                            type = resolvedType
                                            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                    }
                                    runCatching { context.startActivity(Intent.createChooser(intent, if (uris.size == 1) context.getString(R.string.share) else context.getString(R.string.share_files))) }
                                }
                            }
                        }) {
                            Icon(Icons.Outlined.Share, contentDescription = stringResource(R.string.share_selected))
                        }
                        // Every one selected a favourite already: out of favourites instead (it only ever
                        // added, so there was no taking them out again here, reported).
                        val allFavorites = hasSelection && visibleItems.filter { it.id in selectedIds }.let { picked ->
                            picked.size == selectedIds.size && picked.all { it.isFavorite }
                        }
                        IconButton(enabled = hasSelection, onClick = {
                            haptics.performHapticFeedback(
                                if (allFavorites) androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOff
                                else androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOn,
                            )
                            selectedIds.forEach { viewModel.setFavorite(it, !allFavorites) }
                            exitSelection()
                        }) {
                            Icon(
                                if (allFavorites) Icons.Filled.Favorite else ImageVector.vectorResource(R.drawable.ic_ms_favorite),
                                contentDescription = stringResource(if (allFavorites) R.string.remove_selected_from_favorites else R.string.add_selected_to_favorites),
                            )
                        }
                        // Into the private folder, or (in the Private filter) back out of it.
                        IconButton(enabled = hasSelection, onClick = {
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm)
                            val ids = selectedIds
                            // Kept selected when it can't go (no screen lock), so nothing seems to have happened to it.
                            if (privateOnly || com.comfort.app.data.PrivateVault.canLock(context)) exitSelection()
                            movePrivate(ids, !privateOnly)
                        }) {
                            Icon(
                                if (privateOnly) Icons.Outlined.LockOpen else Icons.Outlined.Lock,
                                contentDescription = stringResource(if (privateOnly) R.string.unhide else R.string.move_to_private),
                            )
                        }
                        IconButton(enabled = hasSelection, onClick = {
                            requestDeleteAsSet(selectedIds)
                            exitSelection()
                        }) {
                            Icon(
                                Icons.Outlined.Delete,
                                contentDescription = stringResource(R.string.delete),
                                tint = if (hasSelection) MaterialTheme.colorScheme.error else LocalContentColor.current,
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .onSizeChanged { selectionBarHeightPx = it.height.toFloat() },
            )
        } else if (showCompactBarState.value) {
            DisposableEffect(Unit) {
                compactBarComposed = true
                onDispose { compactBarComposed = false }
            }
            // The real header is list content (see fullHeaderContent() above); this is only the
            // compact replacement. Mounted whenever there's anything to show — either the
            // deep-scroll direction-based boolean, or an active, still-in-progress near-top
            // transform — with the real header's offset itself read fresh each frame inside
            // LibraryCompactBar's own translation modifier, not read here at composition time.
            // Suppressed outright while usingStaticFullHeaderBranch or searching — see those
            // checks above for why: those branches always show their own full header regardless
            // of scroll position, so a compact bar left mounted from before switching into one
            // of them would stack directly on top of it or hide its title.
            LibraryCompactBar(
                subtitle = subtitle,
                favoritesOnly = favoritesOnly,
                onFavoritesOnlyChange = {
                    favoritesOnly = it
                    if (favoritesOnly) { showDeletedOnly = false; showDuplicatesOnly = false; audioOnly = false }
                },
                gridView = gridView,
                onToggleGridView = {
                    nearTopTransformActive = false
                    compactBarReveal.hide()
                    LibraryViewSwitch.switched()
                    gridView = !gridView
                    GalleryDlPreferences.setLibraryGridView(context, gridView)
                },
                hasActiveDownloads = hasActiveDownloads,
                activeDownloadsCount = activeDownloadsCount,
                onOpenQueue = onOpenQueue,
                headerScrollOffsetPx = ::currentHeaderScrollOffsetPx,
                modifier = Modifier.align(Alignment.TopStart).compactHeaderReveal(compactBarReveal),
            )
        }
    }
}

/** Marks every item of [lists] as already shown ([shown], the lists' "played its entrance" set).
 * The entrance animation is only for an item that just arrived, so items that are already in the
 * library must not re-play entrance animations while scrolling down or up. */
@Composable
internal fun <T> MarkShownAfterFirstFrame(shown: MutableSet<String>, vararg lists: List<T>, id: (T) -> String) {
    SideEffect {
        lists.forEach { list -> list.forEach { shown.add(id(it)) } }
    }
}

/** Gap between grid tiles, horizontally and vertically (dp). */
private const val GRID_GAP_DP = 2f



/** The width (dp) the grid's tile sizes are measured against at most — about a big phone's. */
private const val GRID_SIZE_REF_DP = 480f

private suspend fun androidx.compose.foundation.lazy.LazyListState.fastSmoothScrollToTop(
    density: androidx.compose.ui.unit.Density,
) {
    if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0) return

    // If very far down (> 50 items), snap closer first so the user isn't waiting
    // through dozens of off-screen items.
    if (firstVisibleItemIndex > 50) {
        scrollToItem(30)
    }

    val avgCardSize = layoutInfo.visibleItemsInfo.filter { it.index != 0 }
        .map { it.size }
        .average()
        .toFloat()
        .takeIf { !it.isNaN() && it > 0 } ?: with(density) { 85.dp.toPx() }

    val estimatedHeaderSize = with(density) { 260.dp.toPx() }

    val aAccel = with(density) { 24000.dp.toPx() }
    val aDecel = with(density) { 16000.dp.toPx() }
    val maxV = with(density) {
        (4000f + (firstVisibleItemIndex * 90f).coerceAtMost(4500f)).dp.toPx()
    }

    var v = 0f
    var prevTimeNanos = 0L
    var reachedTop = false

    scroll(MutatePriority.Default) {
        while (!reachedTop && (firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0)) {
            withFrameNanos { frameTimeNanos ->
                val dt = if (prevTimeNanos == 0L) {
                    1f / 120f
                } else {
                    ((frameTimeNanos - prevTimeNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                }
                prevTimeNanos = frameTimeNanos

                val item0 = layoutInfo.visibleItemsInfo.find { it.index == 0 }
                val remaining = if (firstVisibleItemIndex == 0) {
                    firstVisibleItemScrollOffset.toFloat()
                } else if (item0 != null) {
                    (-item0.offset).toFloat()
                } else {
                    firstVisibleItemScrollOffset.toFloat() +
                        (firstVisibleItemIndex - 1).coerceAtLeast(0) * avgCardSize +
                        estimatedHeaderSize
                }

                if (remaining <= 0.5f) {
                    reachedTop = true
                    return@withFrameNanos
                }

                val targetVDecel = kotlin.math.sqrt(kotlin.math.max(0f, 2f * aDecel * remaining))
                val targetV = minOf(maxV, targetVDecel)
                v = minOf(v + aAccel * dt, targetV)

                val delta = minOf(v * dt, remaining)
                val consumed = scrollBy(-delta)
                if (consumed == 0f && delta > 0.5f) {
                    reachedTop = true
                }
            }
            if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0) {
                break
            }
        }
    }

    if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset in 1..2) {
        scrollToItem(0, 0)
    }
}

/** Target decode size for a justified-grid tile, capped at 960 px on the longer edge so full-width
 * tiles on 1080p/1440p phones stay inside [MediaStoreThumbnailFetcher]'s 1024 px limit and use the
 * system thumbnail cache instead of decoding raw video/photo files via VideoFrameDecoder. */
internal fun gridThumbnailSizePx(
    gridWidthDp: Float,
    span: Int,
    heightDp: Float,
    density: androidx.compose.ui.unit.Density,
): Pair<Int, Int> {
    val rawW = with(density) { (gridWidthDp * span / JUSTIFIED_COLUMNS).dp.roundToPx() }.coerceAtLeast(1)
    val rawH = with(density) { heightDp.dp.roundToPx() }.coerceAtLeast(1)
    val maxDim = maxOf(rawW, rawH)
    val cap = 960
    if (maxDim <= cap) return rawW to rawH
    val scale = cap.toFloat() / maxDim.toFloat()
    return (rawW * scale).toInt().coerceAtLeast(1) to (rawH * scale).toInt().coerceAtLeast(1)
}

private suspend fun androidx.compose.foundation.lazy.grid.LazyGridState.fastSmoothScrollToTop(
    context: android.content.Context,
    items: List<DownloadEntity>,
    gridWidthDp: Float,
    density: androidx.compose.ui.unit.Density,
    cells: List<JustifiedCell>,
    measuredHeaderHeightPx: Float,
) {
    if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0) return

    val viewportHeight = layoutInfo.viewportSize.height.toFloat()
        .takeIf { it > 0f } ?: with(density) { 800.dp.toPx() }
    val gapPx = with(density) { GRID_GAP_DP.dp.roundToPx() }
    val headerPx = measuredHeaderHeightPx.takeIf { it > 0f } ?: with(density) { 240.dp.toPx() }

    // Exact integer-pixel row top (below the header + gap) for every tile, matching smoothTileSize's
    // height.roundToPx() and Arrangement.spacedBy(GRID_GAP_DP.dp) so the total pixel distance is
    // exact and can be driven by a single continuous animateScrollBy with zero per-frame jitter.
    val rowTopsPx = computeGridGeometry(cells, gapPx, density).rowTopsPx

    val imageLoader = coil.Coil.imageLoader(context)
    fun thumbRequest(cellIdx: Int): coil.request.ImageRequest? {
        if (gridWidthDp <= 0f) return null
        val item = items.getOrNull(cellIdx) ?: return null
        if (item.thumbnailPath.isNullOrBlank() || item.status == DownloadStatus.DELETED) return null
        val cell = cells.getOrNull(cellIdx) ?: return null
        val (w, h) = gridThumbnailSizePx(gridWidthDp, cell.span, cell.height, density)
        return coil.request.ImageRequest.Builder(context)
            .data(item.thumbnailModel())
            .size(w, h)
            .scale(coil.size.Scale.FILL)
            .crossfade(false)
            .memoryCacheKey(com.comfort.app.util.thumbnailCacheKey(item.id))
            .build()
    }

    fun exactRemainingPx(): Float {
        val item0 = layoutInfo.visibleItemsInfo.find { it.index == 0 }
        if (firstVisibleItemIndex == 0) return firstVisibleItemScrollOffset.toFloat()
        if (item0 != null) return (-item0.offset.y).coerceAtLeast(0).toFloat()
        val cellIdx = (firstVisibleItemIndex - 1).coerceIn(0, (rowTopsPx.size - 1).coerceAtLeast(0))
        val tilesAbovePx = if (rowTopsPx.isNotEmpty()) rowTopsPx[cellIdx].toFloat() else 0f
        return firstVisibleItemScrollOffset.toFloat() + tilesAbovePx + headerPx + gapPx
    }

    // Match List view's ~2.4-screen runway when deep in the grid; moderate scrolls glide all the
    // way without snapping at all.
    val initialRemaining = exactRemainingPx()
    var didSnap = false
    if (initialRemaining > viewportHeight * 3.0f && rowTopsPx.isNotEmpty()) {
        val targetTilesPx = (viewportHeight * 2.4f - headerPx - gapPx).coerceAtLeast(0f).toInt()
        var snapCellIdx = rowTopsPx.indexOfFirst { it >= targetTilesPx }
        if (snapCellIdx < 0) snapCellIdx = rowTopsPx.lastIndex
        val snapItemIndex = (snapCellIdx + 1).coerceAtLeast(1)
        if (firstVisibleItemIndex > snapItemIndex) {
            // Pre-decode the landing viewport (plus one row immediately above it) into Coil's
            // memory cache BEFORE teleporting via scrollToItem, eliminating the 1-2 frame solid
            // black flash when jumping to evicted tiles.
            val snapTop = rowTopsPx[snapCellIdx]
            val landingEnd = (snapCellIdx until rowTopsPx.size)
                .takeWhile { rowTopsPx[it] < snapTop + viewportHeight }
                .lastOrNull() ?: snapCellIdx
            val prevRowTop = if (snapCellIdx > 0) rowTopsPx[snapCellIdx - 1] else snapTop
            val landingStart = (snapCellIdx - 1 downTo 0)
                .takeWhile { rowTopsPx[it] == prevRowTop }
                .lastOrNull() ?: snapCellIdx
            val landingRequests = (landingStart..landingEnd).mapNotNull { thumbRequest(it) }
            if (landingRequests.isNotEmpty()) {
                kotlinx.coroutines.withTimeoutOrNull(140L) {
                    kotlinx.coroutines.coroutineScope {
                        landingRequests.forEach { req ->
                            launch { runCatching { imageLoader.execute(req) } }
                        }
                    }
                }
            }
            // Pre-warm the rest of the runway (closest rows first, up to 0) asynchronously so
            // rows entering from the top edge during the glide are already in RAM on frame 0.
            val runwayStart = (landingStart - 1).coerceAtLeast(-1)
            val runwayFloor = (runwayStart - 39).coerceAtLeast(0)
            for (i in runwayStart downTo runwayFloor) {
                thumbRequest(i)?.let { imageLoader.enqueue(it) }
            }
            scrollToItem(snapItemIndex, 0)
            didSnap = true
        }
    }
    if (!didSnap && rowTopsPx.isNotEmpty()) {
        val startCell = (firstVisibleItemIndex - 2).coerceIn(-1, items.lastIndex)
        val floor = (startCell - 39).coerceAtLeast(0)
        for (i in startCell downTo floor) {
            thumbRequest(i)?.let { imageLoader.enqueue(it) }
        }
    }

    val totalPx = exactRemainingPx()
    if (totalPx <= 1f) {
        scrollToItem(0, 0)
        return
    }
    val screens = (totalPx / viewportHeight).coerceAtLeast(0.1f)
    val durationMs = (320f + screens * 145f).toInt().coerceIn(340, 660)
    // Out of a snap, launch straight into smooth upward motion (no brief stall after the cut)
    // and feather gently into the header; moderate non-snapped scrolls ease in from rest.
    val easing = if (didSnap) {
        androidx.compose.animation.core.CubicBezierEasing(0.12f, 0.04f, 0.18f, 1f)
    } else {
        androidx.compose.animation.core.CubicBezierEasing(0.25f, 0f, 0.20f, 1f)
    }
    val consumed = animateScrollBy(
        value = -(totalPx + 2f),
        animationSpec = tween(
            durationMillis = durationMs,
            easing = easing,
        ),
    )

    // Guarantee arrival at exact (0, 0) without a visible second bounce if any residual remains.
    val finishedMost = kotlin.math.abs(consumed) >= totalPx * 0.85f || firstVisibleItemIndex == 0
    if (finishedMost && (firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0)) {
        if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset <= 12) {
            scrollToItem(0, 0)
        } else {
            animateScrollToItem(0, 0)
        }
    }
}

/** Takes every touch on it, so nothing under it (a hidden header's buttons) gets one. */
private fun Modifier.blockTouches(): Modifier = this.pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
}

/** A grid tile's size changing as its row is laid out again (a tile beside it deleted): when
 * [animate], it grows or shrinks to its new size along with the slide to its new place, its
 * picture cropped afresh as it goes. It jumped to the new size at once before, its picture zooming
 * in a frame (recorded). Otherwise, as scrolling or turning the phone, it takes the new size at once. */
private class TileSize {
    var target: androidx.compose.ui.unit.IntSize? = null
    var from = androidx.compose.ui.unit.IntSize.Zero
    var job: kotlinx.coroutines.Job? = null
    var anim: androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D>? = null
}

private fun Modifier.smoothTileSize(
    height: androidx.compose.ui.unit.Dp,
    delayMs: Int = 120,
    durationMs: Int = 320,
    animate: () -> Boolean,
): Modifier = composed {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val state = remember { TileSize() }
    val latestAnimate = androidx.compose.runtime.rememberUpdatedState(animate).value
    val latestDelayMs = androidx.compose.runtime.rememberUpdatedState(delayMs).value
    val latestDurationMs = androidx.compose.runtime.rememberUpdatedState(durationMs).value
    layout { measurable, constraints ->
        if (!constraints.hasBoundedWidth) {
            val placeable = measurable.measure(constraints)
            return@layout layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }
        val target = androidx.compose.ui.unit.IntSize(constraints.maxWidth, height.roundToPx())
        // Where it's drawn now: between where it was and its new size while it runs (the run's
        // fraction, read here so each frame lays it out again), else its size.
        fun shown(): androidx.compose.ui.unit.IntSize {
            val to = state.target ?: return target
            val anim = state.anim ?: return to
            if (state.job?.isActive != true) return to
            val t = anim.value
            return androidx.compose.ui.unit.IntSize(
                (state.from.width + (to.width - state.from.width) * t).let { kotlin.math.round(it).toInt() },
                (state.from.height + (to.height - state.from.height) * t).let { kotlin.math.round(it).toInt() },
            )
        }
        val old = state.target
        if (old != null && old != target) {
            val from = shown()
            state.job?.cancel()
            state.target = target
            if (latestAnimate()) {
                state.from = from
                val anim = state.anim ?: androidx.compose.animation.core.Animatable(0f).also { state.anim = it }
                // From 0 now, so this frame draws it where it was (not a frame at the new size).
                state.job = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    anim.snapTo(0f)
                    anim.animateTo(1f, androidx.compose.animation.core.tween(latestDurationMs, delayMillis = latestDelayMs, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                }
            } else {
                state.job = null
            }
        } else if (old == null) {
            state.target = target
        }
        val now = shown()
        val placeable = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(now.width.coerceAtLeast(1), now.height.coerceAtLeast(1)))
        layout(constraints.maxWidth, placeable.height) { placeable.place(0, 0) }
    }
}
