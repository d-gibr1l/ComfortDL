package com.comfort.app.ui.main

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.comfort.app.R
import com.comfort.app.data.DeletedFiles
import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.data.GestureSettings
import com.comfort.app.data.LibrarySettings
import com.comfort.app.data.PrivateVault
import com.comfort.app.ui.viewer.LocalOpenMediaViewer
import com.comfort.app.ui.viewer.MediaViewerRequest
import com.comfort.app.ui.viewer.ViewerOrigin
import com.comfort.app.util.StorageBreakdown
import com.comfort.app.util.StorageUsage
import com.comfort.app.util.rememberIsReducedMotionEnabled
import com.comfort.app.viewmodel.DownloadsViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Persistent browsing state for [DownloadsHistoryScreen] held by [MainScreen] so swiping or
 * switching to another tab and back preserves filters, search, sort, and scroll position even
 * when Library is rebuilt during active downloads. */
@androidx.compose.runtime.Stable
class LibraryScreenState {
    val favoritesOnly = mutableStateOf(false)
    val showDeletedOnly = mutableStateOf(false)
    val showDuplicatesOnly = mutableStateOf(false)
    val audioOnly = mutableStateOf(false)
    val activeCollectionId = mutableStateOf<String?>(null)
    val selectedSites = mutableStateOf<List<String>>(emptyList())
    val searchQuery = mutableStateOf("")
    val searchExpanded = mutableStateOf(false)
    internal val sortOption = mutableStateOf(LibrarySort.DATE_NEWEST)
    internal val fileTypePicks = mutableStateOf<List<LibraryFileType>>(emptyList())
    internal val recyclerState = LibraryRecyclerState()
}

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
    // build). Hidden, it preserves filters, search, sort, and scroll position while keeping its
    // Back handlers off and Private locked.
    isVisible: Boolean = true,
    // Held by MainScreen, so the place it was scrolled to survives the screen being rebuilt
    // (it isn't kept between visits while something's downloading).
    listState: LazyListState = rememberLazyListState(),
    gridState: LazyGridState = rememberLazyGridState(),
    libraryState: LibraryScreenState = remember { LibraryScreenState() },
) {
    // Library's own topic icon in its header — same role Icons.Outlined.SettingsApplications
    // plays in the Settings root header (see SettingsScreen.kt's SettingsRootScreen).
    val libraryTopicIcon = ImageVector.vectorResource(id = R.drawable.ic_gallery_thumbnail)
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
    val deletedCounts by DeletedFiles.counts.collectAsStateWithLifecycle()
    val swipeToRemove by GestureSettings.swipeToRemove.collectAsStateWithLifecycle()
    val hasActiveDownloads by viewModel.hasActiveDownloads.collectAsStateWithLifecycle()
    val activeDownloadsCount by viewModel.activeDownloadsCount.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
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
    val leavingIds by DeletedFiles.leaving.collectAsState()
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    var favoritesOnly by libraryState.favoritesOnly
    var showDeletedOnly by libraryState.showDeletedOnly
    var showDuplicatesOnly by libraryState.showDuplicatesOnly
    var audioOnly by libraryState.audioOnly
    LaunchedEffect(Unit) { com.comfort.app.data.LibraryCollections.ensureLoaded(context) }
    val libraryCollections by com.comfort.app.data.LibraryCollections.collections.collectAsStateWithLifecycle()
    var activeCollectionId by libraryState.activeCollectionId
    var collectionsBrowserOpen by remember { mutableStateOf(false) }
    var selectedSites by libraryState.selectedSites
    var siteFilterSheetOpen by remember { mutableStateOf(false) }
    var storageSheetOpen by remember { mutableStateOf(false) }
    var storageInitialBreakdown by remember { mutableStateOf<StorageBreakdown?>(null) }
    var openingStorageSheet by remember { mutableStateOf(false) }
    val storageScope = rememberCoroutineScope()
    LaunchedEffect(isVisible) {
        if (isVisible && StorageUsage.lastBreakdown == null) {
            delay(350)
            StorageUsage.getOrScan(context)
        }
    }
    val openStorageSheet: () -> Unit = {
        if (!storageSheetOpen && !openingStorageSheet) {
            val cached = StorageUsage.lastBreakdown
            if (cached != null) {
                storageInitialBreakdown = cached
                storageSheetOpen = true
            } else {
                openingStorageSheet = true
                storageScope.launch {
                    try {
                        storageInitialBreakdown = StorageUsage.getOrScan(context)
                        storageSheetOpen = true
                    } finally {
                        openingStorageSheet = false
                    }
                }
            }
        }
    }
    var assignCollectionIds by remember { mutableStateOf<Set<String>?>(null) }
    var assignPlaylistIds by remember { mutableStateOf<Set<String>?>(null) }
    val activeCollection = remember(libraryCollections, activeCollectionId) {
        activeCollectionId?.let { id -> libraryCollections.firstOrNull { it.id == id } }
    }
    LaunchedEffect(libraryCollections, activeCollectionId) {
        if (activeCollectionId != null && libraryCollections.none { it.id == activeCollectionId }) {
            activeCollectionId = null
        }
    }
    // The Private filter: private downloads (PrivateVault) only, after the phone's lock. Off, they
    // aren't in the Library at all; it locks them again as it's turned off or the Library is left.
    var privateOnly by remember { mutableStateOf(false) }
    val privateCount by viewModel.privateCount.collectAsStateWithLifecycle()
    val privateUnlocked by PrivateVault.unlocked.collectAsStateWithLifecycle()
    val unlockPrivate = rememberPrivateUnlock()
    LaunchedEffect(privateUnlocked) { if (!privateUnlocked) privateOnly = false }
    // Into private (after the one-time note) or back out: the selection bar and the ⋮ menu.
    val movePrivate = rememberMovePrivate(viewModel)
    fun setPrivateOnly(on: Boolean) {
        if (!on) {
            privateOnly = false
            PrivateVault.lock()
        } else {
            unlockPrivate { privateOnly = true }
        }
    }
    // The fade over the content when a filter chip changes it (drawn under the header, below).
    val filterReveal = remember { Animatable(0f) }
    var headerBottomInRoot by remember { mutableFloatStateOf(0f) }
    var branchTopInRoot by remember { mutableFloatStateOf(0f) }
    var filtersSeen by remember { mutableStateOf<List<Any?>?>(null) }
    LaunchedEffect(favoritesOnly, showDeletedOnly, showDuplicatesOnly, audioOnly, privateOnly, activeCollectionId, selectedSites) {
        val now = listOf<Any?>(favoritesOnly, showDeletedOnly, showDuplicatesOnly, audioOnly, privateOnly, activeCollectionId, selectedSites)
        val before = filtersSeen
        filtersSeen = now
        if (before == null || before == now) return@LaunchedEffect
        filterReveal.snapTo(1f)
        filterReveal.animateTo(0f, tween(260, easing = LinearOutSlowInEasing))
    }
    val duplicateAttempts by viewModel.duplicateAttemptsFlow.collectAsStateWithLifecycle()
    var searchQuery by libraryState.searchQuery
    // Toggles the header's title row into the search field, same crossfade-in-place behavior as
    // the Settings root header's own search icon (see SettingsScreen.kt's SettingsRootScreen) — this
    // replaces the old always-visible PillSearchBar that used to sit permanently below the title.
    var searchExpanded by libraryState.searchExpanded
    LaunchedEffect(openSearchSignal) { if (openSearchSignal > 0) searchExpanded = true }
    var sortOption by libraryState.sortOption
    var fileTypePicks by libraryState.fileTypePicks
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
    val deleteFromPhone by LibrarySettings.deleteFromPhone.collectAsState()
    val requestDeleteAsSet: (Set<String>) -> Unit = { ids -> if (deleteFromPhone) requestDeleteFromPhone(ids) else requestDelete(ids) }
    val showDeletedChip by LibrarySettings.showDeleted.collectAsState()
    val showDuplicatesChip by LibrarySettings.showDuplicates.collectAsState()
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
    val recyclerState = libraryState.recyclerState
    var activeMenuItem by remember { mutableStateOf<Pair<DownloadEntity, IntOffset>?>(null) }
    var renameItem by remember { mutableStateOf<DownloadEntity?>(null) }
    var compressItem by remember { mutableStateOf<DownloadEntity?>(null) }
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
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                // Allow both UserInput (drag) and SideEffect (fling momentum) so an upward fling
                // in Grid view finishes sliding the compact bar in rather than leaving it frozen
                // off-screen while nearTopTransformActive hides the real header. Programmatic
                // scroll-to-top is already gated by isScrollingToTop.
                onLibraryScrollDelta(-consumed.y, scrollValuePx)
                return Offset.Zero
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
    val chipActive = favoritesOnly || showDeletedOnly || showDuplicatesOnly || audioOnly || privateOnly ||
        activeCollectionId != null || selectedSites.isNotEmpty()
    BackHandler(enabled = isVisible && chipActive && !isQueueOpen && !isViewerOpen) {
        favoritesOnly = false; showDeletedOnly = false; showDuplicatesOnly = false; audioOnly = false
        activeCollectionId = null
        selectedSites = emptyList()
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
            // Preserve filters, search, sort, and scroll position across tab switches; only clear
            // transient UI chrome and lock Private for privacy.
            exitSelection()
            if (searchExpanded && searchQuery.isEmpty()) searchExpanded = false
            sortTouchGuard.updateMenuExpanded(false)
            if (privateOnly) {
                setPrivateOnly(false)
                recyclerState.scrollToTop(smooth = false)
                gridState.scrollToItem(0)
            }
        }
    }

    // Each item's shape (grid tile widths) and length (the list's duration badge) — see
    // DownloadsViewModel.mediaShapes.
    val shapes by viewModel.mediaShapes.collectAsStateWithLifecycle()

    val openViewer = LocalOpenMediaViewer.current
    // A multi-item card's stack button: its items (BatchViewHost, in MainScreen, so the Queue's
    // cards have it too).
    val sortShapes = if (sortOption.key == LibrarySortKey.FILE_TYPE) shapes else null
    val availableSites = remember(showDeletedOnly, deletedItems, historyItems, privateOnly) {
        val base = (if (showDeletedOnly) deletedItems else historyItems).filter { it.isPrivate == privateOnly }
        summarizeLibrarySites(base)
    }
    LaunchedEffect(availableSites, selectedSites) {
        if (selectedSites.isEmpty()) return@LaunchedEffect
        val valid = availableSites.mapTo(HashSet()) { it.name }
        val pruned = selectedSites.filter { it in valid }
        if (pruned.size != selectedSites.size) selectedSites = pruned
    }
    val visibleItems = remember(
        showDeletedOnly,
        deletedItems,
        historyItems,
        favoritesOnly,
        audioOnly,
        privateOnly,
        activeCollection,
        selectedSites,
        searchQuery,
        sortOption,
        fileTypePicks,
        sortShapes,
    ) {
        val collectionItemIds = activeCollection?.itemIds?.toHashSet()
        (if (showDeletedOnly) deletedItems else historyItems)
            .filter { it.isPrivate == privateOnly }
            .let { if (collectionItemIds != null) it.filter { item -> item.id in collectionItemIds } else it }
            .let { if (favoritesOnly) it.filter { item -> item.isFavorite } else it }
            .let { if (audioOnly) it.filter { item -> item.isAudio } else it }
            .let { list ->
                if (searchQuery.isBlank()) list
                else list.filter {
                    it.title.contains(searchQuery, ignoreCase = true) || it.url.contains(searchQuery, ignoreCase = true)
                }
            }
            .let { list -> sortLibraryItems(list, sortOption, sortShapes.orEmpty(), fileTypePicks) }
            .let { list -> filterAndOrderByLibrarySites(list, selectedSites) }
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
    SideEffect { if (visibleItems.isNotEmpty()) lastShownIds = visibleItems.mapTo(HashSet()) { it.id } }
    LaunchedEffect(lastLeaving) {
        if (lastLeaving) {
            delay(400)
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
            var hasNudgedToolbar by rememberSaveable { mutableStateOf(false) }
            val toolbarScrollPx = remember { IntArray(1) }
            // Hoisted to the screen's own live composition so toggling selection mode while
            // RecyclerView's header ComposeView is detached in the pool can never leave collapse stuck.
            val headerCollapse by animateFloatAsState(
                if (selectionMode) 1f else 0f,
                tween(300, easing = FastOutSlowInEasing),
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
                        activeCollectionName = activeCollection?.name,
                        onOpenCollections = { collectionsBrowserOpen = true },
                        selectedSites = selectedSites,
                        onOpenSiteFilter = { siteFilterSheetOpen = true },
                        onOpenStorage = openStorageSheet,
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
                    LibraryAudioActionsRow(
                        visibleItems = visibleItems,
                        audioOnly = audioOnly,
                        allAudioItems = historyItems.filter { it.isPrivate == privateOnly && it.isAudio },
                    )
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
                LibraryDuplicatesView(
                    duplicateAttempts = duplicateAttempts,
                    duplicateIds = duplicateIds,
                    selectedIds = selectedIds,
                    selectionMode = selectionMode,
                    swipeToRemove = swipeToRemove,
                    dragSelect = dragSelect,
                    duplicatesListState = duplicatesListState,
                    topPaddingWhileSelecting = topPaddingWhileSelecting,
                    reducedMotion = reducedMotion,
                    fullHeaderContent = fullHeaderContent,
                    isClosingTap = ::closingTap,
                    onRedownload = { viewModel.redownloadDuplicate(it) },
                    onDismiss = { viewModel.dismissDuplicateAttempt(it) },
                    onSelectionChange = { selectedIds = it },
                    onStartDragSelect = { attemptId ->
                        inSelectionMode = true
                        selectedIds = dragSelect.start(attemptId, selectedIds)
                    },
                )
            } else if (showEmptyState) {
                LibraryEmptyState(
                    searchQuery = searchQuery,
                    privateOnly = privateOnly,
                    showDeletedOnly = showDeletedOnly,
                    favoritesOnly = favoritesOnly,
                    topPaddingWhileSelecting = topPaddingWhileSelecting,
                    fullHeaderContent = fullHeaderContent,
                )
            } else if (gridView) {
                LibraryGridView(
                    visibleItems = visibleItems,
                    visibleIds = visibleIds,
                    shapes = shapes,
                    deletedCounts = deletedCounts,
                    leavingIds = leavingIds,
                    selectedIds = selectedIds,
                    selectionMode = selectionMode,
                    reducedMotion = reducedMotion,
                    isVisible = isVisible,
                    gridSize = gridSize,
                    gridState = gridState,
                    dragSelect = dragSelect,
                    sortTouchGuard = sortTouchGuard,
                    selectionBarInset = selectionBarInset,
                    topPaddingWhileSelecting = topPaddingWhileSelecting,
                    renderHeader = renderHeader,
                    onGridMetricsChanged = { cells, geometry, widthDp ->
                        currentGridCells = cells
                        currentGridGeometry = geometry
                        currentGridWidthDp = widthDp
                    },
                    onHideCompactBarForPinch = {
                        nearTopTransformActive = false
                        compactBarReveal.hide()
                    },
                    onGridSizeChange = { next ->
                        gridSize = next
                        GalleryDlPreferences.setLibraryGridSize(context, next)
                    },
                    onSelectionChange = { selectedIds = it },
                    onToggleSelectItem = { id ->
                        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
                    },
                    onStartDragSelect = { id ->
                        inSelectionMode = true
                        selectedIds = dragSelect.start(id, selectedIds)
                    },
                    isClosingTap = ::closingTap,
                    onOpenViewer = openViewer,
                    onDelete = { id -> requestDelete(setOf(id)) },
                    onDeleteFromPhone = { id -> requestDeleteFromPhone(setOf(id)) },
                    onTogglePrivate = { item -> movePrivate(setOf(item.id), !item.isPrivate) },
                    onToggleFavorite = { item -> viewModel.setFavorite(item.id, !item.isFavorite) },
                    onRename = { id, newTitle -> viewModel.renameDownload(id, newTitle) },
                    onRedownload = { id -> viewModel.redownloadDeleted(id) },
                    onDownloadMissing = { id -> viewModel.downloadMissing(id) },
                )
            } else {
                // Native Android RecyclerView for the Library list (item 0 is a ComposeView hosting
                // fullHeaderContent, cards are recycled native ViewHolders — avoids Compose per-card
                // composition/measurement on budget/midrange CPUs during fast flings).
                val twoColumns = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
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
                    onOpen = { item -> if (!closingTap()) openViewer(MediaViewerRequest(visibleItems, item.id)) },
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

            LibraryItemActionOverlays(
                renameItem = renameItem,
                compressItem = compressItem,
                activeMenuItem = activeMenuItem,
                deletedCounts = deletedCounts,
                onDismissRename = { renameItem = null },
                onConfirmRename = { item, newTitle ->
                    viewModel.renameDownload(item.id, newTitle)
                    renameItem = null
                },
                onDismissCompress = { compressItem = null },
                onDismissMenu = { activeMenuItem = null },
                onToggleFavorite = { item -> viewModel.setFavorite(item.id, !item.isFavorite) },
                onRequestRename = { item -> renameItem = item },
                onRequestCompress = { item -> compressItem = item },
                onRedownload = { item -> viewModel.redownloadDeleted(item.id) },
                onDownloadMissing = { item -> viewModel.downloadMissing(item.id) },
                onDelete = { item -> requestDelete(setOf(item.id)) },
                onDeleteFromPhone = { item -> requestDeleteFromPhone(setOf(item.id)) },
                onTogglePrivate = { item -> movePrivate(setOf(item.id), !item.isPrivate) },
                onAddToCollection = { item -> assignCollectionIds = setOf(item.id) },
                onAddToPlaylist = { item -> assignPlaylistIds = setOf(item.id) },
            )

            if (collectionsBrowserOpen) {
                val availableIds = remember(historyItems, privateOnly) {
                    historyItems.filter { it.isPrivate == privateOnly }.mapTo(HashSet()) { it.id }
                }
                LibraryCollectionsBrowserSheet(
                    activeCollectionId = activeCollectionId,
                    availableItemIds = availableIds,
                    onSelectCollection = { picked ->
                        activeCollectionId = picked
                        if (picked != null) {
                            showDeletedOnly = false
                            showDuplicatesOnly = false
                        }
                    },
                    onDismiss = { collectionsBrowserOpen = false },
                )
            }
            if (siteFilterSheetOpen) {
                LibrarySiteFilterSheet(
                    sites = availableSites,
                    selectedSites = selectedSites,
                    onSelectedSitesChange = { picked ->
                        selectedSites = picked
                        if (picked.isNotEmpty()) {
                            showDuplicatesOnly = false
                        }
                    },
                    onDismiss = { siteFilterSheetOpen = false },
                )
            }
            if (storageSheetOpen) {
                StorageBreakdownSheet(
                    initialBreakdown = storageInitialBreakdown,
                    onRequestUnlockPrivate = { unlockPrivate {} },
                    onDismiss = {
                        storageSheetOpen = false
                        // Re-lock Private if it was only unlocked inside the Storage sheet
                        // (leave unlocked if the user is actively viewing the Private filter).
                        if (!privateOnly) PrivateVault.lock()
                    },
                )
            }
            assignCollectionIds?.let { ids ->
                AssignCollectionsSheet(
                    itemIds = ids,
                    onDismiss = {
                        assignCollectionIds = null
                        if (selectionMode) exitSelection()
                    },
                )
            }
            assignPlaylistIds?.let { ids ->
                com.comfort.app.ui.music.AddToPlaylistAppSheet(
                    songIds = ids,
                    onDismiss = { assignPlaylistIds = null },
                )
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
                            seen != listOf<Any?>(favoritesOnly, showDeletedOnly, showDuplicatesOnly, audioOnly, privateOnly, activeCollectionId, selectedSites)
                        val a = if (switching) 1f else filterReveal.value
                        if (a <= 0f) return@drawBehind
                        val top = (headerBottomInRoot - branchTopInRoot).coerceIn(0f, size.height)
                        drawRect(pageColor.copy(alpha = a), topLeft = Offset(0f, top), size = Size(size.width, size.height - top))
                    },
            )
            // Right-edge Material 3 fast scroller for Library Grid and List views.
            val libraryBottomClearance = navBarClearance()
            val libraryBottomClearancePx = with(density) { libraryBottomClearance.toPx() }
            val libraryGapPx = remember(density) { with(density) { GRID_GAP_DP.dp.roundToPx() } }
            // Auto-scroll Library behind the viewer so the active item lands above the FAB whenever
            // the user swipes to an item that is currently off-screen. Never scroll on initial tap of
            // a card that is already on screen, and never touch Library's scroll position when the
            // viewer was opened from another tab (e.g. Home's Recently downloaded strip).
            val activeViewerDownloadId = if (isVisible) ViewerOrigin.viewingId?.substringBefore('#') else null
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
                    withFrameNanos { }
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
            LibraryFastScroller(
                gridView = gridView,
                gridState = gridState,
                recyclerState = recyclerState,
                visibleItems = visibleItems,
                shapes = shapes,
                sortOption = sortOption,
                todayLabel = todayLabel,
                yesterdayLabel = yesterdayLabel,
                gridGeometry = { currentGridGeometry },
                measuredHeaderHeightPx = measuredHeaderHeightPx,
                selectionBarHeightPx = selectionBarHeightPx,
                selectionMode = selectionMode,
                showEmptyState = showEmptyState,
                showDuplicatesOnly = showDuplicatesOnly,
                dragSelectActive = dragSelect.active,
                isScrollingToTop = isScrollingToTop,
                reducedMotion = reducedMotion,
                bottomClearance = libraryBottomClearance,
                bottomClearancePx = libraryBottomClearancePx,
                gapPx = libraryGapPx,
                onScrubStart = {
                    isFastScrubbing = true
                    compactBarReveal.hide()
                    nearTopTransformActive = false
                },
                onScrubEnd = {
                    isFastScrubbing = false
                    if (scrollValuePx <= 4f) {
                        compactBarReveal.hide()
                        nearTopTransformActive = false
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
            LibraryScrollToTopFab(
                visible = showScrollToTopFab,
                onClick = {
                    if (isScrollingToTop) return@LibraryScrollToTopFab
                    haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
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
                modifier = Modifier.align(Alignment.BottomStart),
            )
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
            LibrarySelectionTopBar(
                selectedIds = selectedIds,
                visibleItems = visibleItems,
                visibleIds = visibleIds,
                historyItems = historyItems,
                deletedItems = deletedItems,
                duplicateAttempts = duplicateAttempts,
                duplicateIds = duplicateIds,
                showDuplicatesOnly = showDuplicatesOnly,
                privateOnly = privateOnly,
                actionScope = scrollTopScope,
                onExitSelection = ::exitSelection,
                onSelectedIdsChange = { selectedIds = it },
                onRedownloadDuplicates = { viewModel.redownloadDuplicates(it) },
                onDismissDuplicateAttempts = { viewModel.dismissDuplicateAttempts(it) },
                onSetFavorite = { id, fav -> viewModel.setFavorite(id, fav) },
                onAddToCollection = { ids -> assignCollectionIds = ids },
                onMovePrivate = movePrivate,
                onRequestDelete = requestDeleteAsSet,
                onHeightMeasured = { selectionBarHeightPx = it },
                modifier = Modifier.align(Alignment.TopStart),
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
                selectedSitesCount = selectedSites.size,
                onOpenSiteFilter = { siteFilterSheetOpen = true },
                onOpenStorage = openStorageSheet,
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
