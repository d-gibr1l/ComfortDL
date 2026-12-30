@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.comfort.app.ui.main

import androidx.compose.foundation.layout.statusBarsIgnoringVisibility

import androidx.compose.foundation.layout.windowInsetsPadding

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
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.material.icons.filled.PlayArrow
import com.comfort.app.ui.icons.rounded.Shuffle
import androidx.compose.material.icons.filled.Star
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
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
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The Library header — real list content now (its caller composes it via `item { }` /
 * `item(span = { GridItemSpan(maxLineSpan) }) { }`), so it's a fixed, static block like any other
 * row: nothing here shrinks or fades on its own any more. It moves exactly as far and as fast as
 * the finger drags the list, because from the list's own point of view it IS the list — there's
 * nothing left to keep "in sync" with scroll position, which is the whole point. */
/** The status bar's height, when the header sits in a view of its own that doesn't know it yet
 * (the list's header row, see LibraryRecyclerList). Null: the header reads it itself. */
internal val LocalStatusBarTop = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.ui.unit.Dp?> { null }

@Composable
internal fun LibraryHeader(
    libraryTopicIcon: ImageVector,
    searchExpanded: Boolean,
    onSearchExpandedChange: (Boolean) -> Unit,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    subtitle: String,
    favoritesOnly: Boolean,
    onFavoritesOnlyChange: (Boolean) -> Unit,
    gridView: Boolean,
    onToggleGridView: () -> Unit,
    hasActiveDownloads: Boolean,
    activeDownloadsCount: Int,
    onOpenQueue: (() -> Unit)?,
    reducedMotion: Boolean,
    sortMenuExpanded: Boolean,
    onSortMenuExpandedChange: (Boolean) -> Unit,
    /** The sort card closed by a touch outside it, which goes on to the list (a scroll). */
    onSortMenuClosedByTouch: () -> Unit = {},
    sortOption: LibrarySort,
    onSortOptionChange: (LibrarySort) -> Unit,
    fileTypePicks: List<LibraryFileType> = emptyList(),
    onToggleFileTypePick: (LibraryFileType) -> Unit = {},
    showDeletedOnly: Boolean,
    onToggleShowDeletedOnly: () -> Unit,
    showDuplicatesOnly: Boolean,
    onToggleShowDuplicatesOnly: () -> Unit,
    duplicateAttemptsCount: Int,
    deletedCount: Int,
    onClearDeleted: () -> Unit,
    audioOnly: Boolean,
    onToggleAudioOnly: () -> Unit,
    activeCollectionName: String? = null,
    onOpenCollections: () -> Unit = {},
    selectedSites: List<String> = emptyList(),
    onOpenSiteFilter: () -> Unit = {},
    onOpenStorage: () -> Unit = {},
    // The Private filter (PrivateVault): shown once there are private downloads, opened with the
    // phone's lock.
    privateOnly: Boolean = false,
    privateCount: Int = 0,
    onTogglePrivateOnly: () -> Unit = {},
    // True while LibraryCompactBar is actively merging down into this header's title/actions
    // position: hides this header's duplicate title/subtitle/actions (leaving the chips visible)
    // so the real header's subtitle never peeks out or doubles under the compact bar.
    hideTitleRow: () -> Boolean = { false },
    // Hoisted chip-row nudge & scroll state so temporary header overlays (e.g. during pinch-zoom)
    // don't re-trigger the one-time chip scroll nudge or reset the user's chip scroll position.
    hasNudgedToolbar: Boolean = false,
    onToolbarNudged: () -> Unit = {},
    initialToolbarScroll: Int = 0,
    onToolbarScrollChanged: (Int) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Box(
        // No background of its own: it's the list's first item, so nothing scrolls under it, and
        // under it is the page's background in the same colour.
        modifier = modifier
            .fillMaxWidth()
            .then(LocalStatusBarTop.current?.let { Modifier.padding(top = it) } ?: Modifier.windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.statusBarsIgnoringVisibility)),
    ) {
        // Storage usage (Database icon), pinned symmetrically at top-left across from the right
        // action buttons.
        Box(modifier = Modifier.align(Alignment.TopStart).graphicsLayer { alpha = if (hideTitleRow()) 0f else 1f }) {
            val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
            IconButton(
                onClick = {
                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
                    onOpenStorage()
                },
                modifier = Modifier.padding(start = 12.dp, top = 12.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Database,
                    contentDescription = stringResource(R.string.storage),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // Sites/Favorites/Grid-List/Queue, pinned at a fixed top=12dp position independent of the
        // icon+title/search row below, same long-standing spot near the status bar as before.
        // Kept while searching too: site filter, favourites and the grid/list switch apply to the results.
        Box(modifier = Modifier.align(Alignment.TopEnd).graphicsLayer { alpha = if (hideTitleRow()) 0f else 1f }) {
            Row(modifier = Modifier.padding(end = 12.dp, top = 12.dp)) {
                LibraryHeaderActions(
                    selectedSitesCount = selectedSites.size,
                    onOpenSiteFilter = onOpenSiteFilter,
                    favoritesOnly = favoritesOnly,
                    onFavoritesOnlyChange = onFavoritesOnlyChange,
                    gridView = gridView,
                    onToggleGridView = onToggleGridView,
                    hasActiveDownloads = hasActiveDownloads,
                    activeDownloadsCount = activeDownloadsCount,
                    onOpenQueue = onOpenQueue,
                )
            }
        }
        Column(modifier = Modifier.fillMaxWidth()) {
        run {
            val expanded = searchExpanded
            // Landscape: the title up beside the buttons, not under them (76dp down left a phone on
            // its side with one card under the header); the row stops short of the buttons.
            val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { alpha = if (hideTitleRow() && !expanded) 0f else 1f }
                    .padding(start = if (landscape) 64.dp else 20.dp, end = if (landscape) 224.dp else 12.dp, top = if (landscape) 8.dp else 76.dp, bottom = 2.dp),
            ) {
            // The title row and the search field cross-fade in the same place, as on Settings'
            // root page (they swapped in a single frame).
            AnimatedContent(targetState = expanded, label = "library-top-bar") { showSearch ->
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (showSearch) {
                    PillSearchBar(
                        query = searchQuery,
                        onQueryChange = onSearchQueryChange,
                        placeholder = stringResource(R.string.search_downloads),
                        modifier = Modifier.weight(1f),
                        autoFocus = true,
                        onDismissEmpty = {
                            onSearchExpandedChange(false)
                            onSearchQueryChange("")
                        },
                    )
                    Spacer(Modifier.width(8.dp))
                    IconButton(
                        onClick = {
                            onSearchExpandedChange(false)
                            onSearchQueryChange("")
                        },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.close_search),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    // 40dp box around the (non-clickable) leading icon, not just the bare 32dp
                    // icon — matches the 40dp touch target every Settings sub-page's own topic
                    // icon sits in.
                    Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        Icon(
                            libraryTopicIcon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.shortcut_library_short),
                            // Same style declaration as the Settings root header's own "Settings"
                            // title (see SettingsScreen.kt's SettingsRootScreen) — displayMedium (30sp)
                            // plus the Google Sans HeaderFontFamily.
                            style = MaterialTheme.typography.displayMedium,
                            fontFamily = HeaderFontFamily,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(
                        onClick = { onSearchExpandedChange(true) },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Search,
                            contentDescription = stringResource(R.string.search),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clipToBounds(),
        ) {
            // better-interface review: this row silently overflowed past the last couple of chips
            // ("Deleted", Grid/List) on typical phone widths with no visible cue that anything
            // more was scrollable. Two earlier attempts (an edge fade, then a scrollbar-style
            // track/thumb strip) both worked but the user didn't want either look — this is a
            // one-time "nudge" instead: a brief auto-scroll-and-back on first appearance, the
            // physical equivalent of someone tapping the row and pointing right. Scrolls all the
            // way to maxValue (the real end), not a small hinting bump — a fixed small nudge
            // (reported live, and true of the analogous Queue-screen fix too) stopped short of
            // actually revealing the last chip.
            val toolbarScrollState = rememberScrollState(initial = initialToolbarScroll)
            val latestToolbarScrollChanged by androidx.compose.runtime.rememberUpdatedState(onToolbarScrollChanged)
            LaunchedEffect(toolbarScrollState) {
                androidx.compose.runtime.snapshotFlow { toolbarScrollState.value }.collect { latestToolbarScrollChanged(it) }
            }
            LaunchedEffect(hasNudgedToolbar) {
                if (hasNudgedToolbar) return@LaunchedEffect
                // Give the static state a beat to register before moving anything — also lets the
                // real maxValue (only known post-layout) settle so a screen where every chip
                // already fits doesn't nudge toward nothing.
                delay(500)
                // An automatic scroll the user didn't ask for — same reduce-motion gate as the
                // entrance animations elsewhere in this screen, not just decorative here.
                if (!reducedMotion && toolbarScrollState.maxValue > 0) {
                    toolbarScrollState.animateScrollTo(toolbarScrollState.maxValue, animationSpec = tween(450))
                    delay(250)
                    toolbarScrollState.animateScrollTo(0, animationSpec = tween(450))
                }
                onToolbarNudged()
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(toolbarScrollState)
                    .padding(horizontal = 16.dp)
                    .padding(top = 8.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
            ) {
                // Deleted and Duplicates only when Settings › Library shows them; the group's ends
                // rounded on whichever chips are there.
                val withDeleted by com.comfort.app.data.LibrarySettings.showDeleted.collectAsState()
                val withDuplicates by com.comfort.app.data.LibrarySettings.showDuplicates.collectAsState()
                // Private: once there are private downloads, or always (Settings › Library › Private).
                val privateChipAlways by com.comfort.app.data.PrivateVault.chipAlways.collectAsState()
                val withPrivate = privateChipAlways || privateCount > 0 || privateOnly
                val chipCount = 3 + (if (withDeleted) 1 else 0) + (if (withDuplicates) 1 else 0) + (if (withPrivate) 1 else 0)
                var nextChipIndex = 0
                val sortIndex = nextChipIndex++
                val collectionsIndex = nextChipIndex++
                val deletedIndex = if (withDeleted) nextChipIndex++ else -1
                val audioIndex = nextChipIndex++
                val privateIndex = if (withPrivate) nextChipIndex++ else -1
                val duplicatesIndex = if (withDuplicates) nextChipIndex++ else -1
                Box {
                    LibraryToolbarChip(
                        icon = Icons.Outlined.Tune,
                        label = stringResource(R.string.sort),
                        // Lit while its card is open, and while a sort other than the usual
                        // newest-first is on, like Deleted and Duplicates when they're on.
                        active = sortMenuExpanded || sortOption != LibrarySort.DATE_NEWEST,
                        onClick = { onSortMenuExpandedChange(true) },
                        groupIndex = sortIndex, groupSize = chipCount,
                    )
                    // Only in the header that's on the screen. The list (a RecyclerView) keeps spare
                    // copies of its header row, composed but detached, and the open state is shared:
                    // every copy opened its menu, and a detached one's popup has no lifecycle to
                    // attach to, which crashed the app (after a chip switch left copies behind).
                    val hostView = androidx.compose.ui.platform.LocalView.current
                    var onScreen by remember(hostView) { mutableStateOf(hostView.isAttachedToWindow) }
                    androidx.compose.runtime.DisposableEffect(hostView) {
                        val listener = object : android.view.View.OnAttachStateChangeListener {
                            override fun onViewAttachedToWindow(v: android.view.View) { onScreen = true }
                            override fun onViewDetachedFromWindow(v: android.view.View) { onScreen = false }
                        }
                        hostView.addOnAttachStateChangeListener(listener)
                        onDispose { hostView.removeOnAttachStateChangeListener(listener) }
                    }
                    // Kept while on screen, not only while open: removed at once on closing, its
                    // exit animation never ran.
                    if (onScreen) {
                        // Back closes the card first (not focusable, it doesn't get the key itself).
                        BackHandler(enabled = sortMenuExpanded) { onSortMenuExpandedChange(false) }
                        DropdownMenu(
                            expanded = sortMenuExpanded,
                            onDismissRequest = { onSortMenuClosedByTouch(); onSortMenuExpandedChange(false) },
                            // Not focusable: a touch outside closes the card and also reaches the
                            // list behind it, so a scroll scrolls at once instead of only closing it.
                            properties = androidx.compose.ui.window.PopupProperties(focusable = false),
                            shape = com.comfort.app.theme.ContinuousRoundedRectShape(32.dp),
                            // A tone above the Library's cards (surfaceContainerHigh), and an outline:
                            // on a black page a shadow doesn't show, and the card ran into the list.
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                            shadowElevation = 6.dp,
                        ) {
                            val sortHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
                            LibrarySortCard(
                                sortOption = sortOption,
                                fileTypePicks = fileTypePicks,
                                onPick = {
                                    sortHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
                                    onSortOptionChange(it)
                                },
                                onToggleFileTypePick = {
                                    sortHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
                                    onToggleFileTypePick(it)
                                },
                                onReverse = {
                                    sortHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
                                    onSortOptionChange(LibrarySort.of(sortOption.key, !sortOption.reversed))
                                },
                                reducedMotion = reducedMotion,
                            )
                        }
                    }
                }
                LibraryToolbarChip(
                    icon = Icons.Outlined.Bookmarks,
                    label = activeCollectionName ?: stringResource(R.string.collections_chip),
                    active = activeCollectionName != null,
                    onClick = onOpenCollections,
                    groupIndex = collectionsIndex, groupSize = chipCount,
                )
                if (withDeleted) LibraryToolbarChip(
                    icon = Icons.Outlined.Delete,
                    label = stringResource(R.string.deleted),
                    active = showDeletedOnly,
                    onClick = onToggleShowDeletedOnly,
                    groupIndex = deletedIndex, groupSize = chipCount,
                )
                LibraryToolbarChip(
                    icon = Icons.Outlined.MusicNote,
                    label = stringResource(R.string.audio),
                    active = audioOnly,
                    onClick = onToggleAudioOnly,
                    groupIndex = audioIndex, groupSize = chipCount,
                )
                if (withPrivate) LibraryToolbarChip(
                    icon = Icons.Outlined.Lock,
                    label = stringResource(R.string.private_chip),
                    active = privateOnly,
                    onClick = onTogglePrivateOnly,
                    groupIndex = privateIndex, groupSize = chipCount,
                )
                if (withDuplicates) LibraryToolbarChip(
                    icon = Icons.Outlined.ContentCopy,
                    label = stringResource(R.string.duplicates),
                    active = showDuplicatesOnly,
                    count = duplicateAttemptsCount,
                    onClick = onToggleShowDuplicatesOnly,
                    groupIndex = duplicatesIndex, groupSize = chipCount,
                )
            }
        }
        // Deleted: their files are gone, so all that's left to do with them is clear them out.
        if (showDeletedOnly && deletedCount > 0) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    pluralStringResource(R.plurals.downloads_files_deleted, deletedCount, deletedCount),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onClearDeleted, shape = com.comfort.app.theme.ContinuousCapsuleShape) { Text(stringResource(R.string.clear_all)) }
            }
            // A file put back from the gallery's recycle bin isn't seen again: the gallery gives it a
            // new identity Comfort has no access to (it would need permission to read all your
            // photos). Download again is the way back.
            Text(
                stringResource(R.string.restored_files_stay_deleted),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 4.dp),
            )
        }
        }
    }
}

/** The pinned bar that replaces [LibraryHeader] once it has scrolled fully out of view as real
 * list content — see the caller's own `showCompactBar` doc comment for the exact index-based
 * threshold that keeps this from ever being visible at the same time as any part of the real
 * header. Icon + title + Favorites/Grid/Queue, all in one row (so they share the exact same
 * `verticalAlignment` and can't drift out of line with each other) — no search, no chip row.
 *
 * [headerScrollOffsetPx] drives a position-matched transform: the whole row translates downward
 * by exactly (76dp − 4dp − offset), landing on top of where the real header's own title sits by
 * the time they'd otherwise coincide. An earlier version of this same idea reproduced live as the
 * two titles visibly overlapping at slightly different heights — not because the translation math
 * was wrong, but because this bar's own title sat at a different position *within its own row*
 * than the real header's title does within *its* row: the real header wraps its title in a
 * Column above a subtitle line, so [CenterVertically][Alignment.CenterVertically] centers that
 * whole two-line block and the title itself ends up above the row's true center, while this bar's
 * title — with no subtitle beneath it — was centered directly at its row's true center instead.
 * The invisible placeholder [Text] below reserves exactly the subtitle's own line height so the
 * same Column/CenterVertically math lands the title identically in both places, without needing
 * to hand-tune a second offset on top of the real one. */
@Composable
internal fun LibraryCompactBar(
    subtitle: String,
    selectedSitesCount: Int = 0,
    onOpenSiteFilter: () -> Unit = {},
    onOpenStorage: () -> Unit = {},
    favoritesOnly: Boolean,
    onFavoritesOnlyChange: (Boolean) -> Unit,
    gridView: Boolean,
    onToggleGridView: () -> Unit,
    hasActiveDownloads: Boolean,
    activeDownloadsCount: Int,
    onOpenQueue: (() -> Unit)?,
    headerScrollOffsetPx: () -> Float,
    modifier: Modifier = Modifier,
) {
    val bgColor = MaterialTheme.colorScheme.background
    
    // 45dp is the rough density-independent height of displayMedium (45sp) text.
    val initialHeight = with(androidx.compose.ui.platform.LocalDensity.current) { 45.dp.toPx() }
    var libraryHeightPx by remember { mutableFloatStateOf(initialHeight) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .drawBehind {
                val maxTranslatePx = (76.dp - 4.dp).toPx()
                val rawOffset = headerScrollOffsetPx()
                val offset = if (rawOffset == Float.POSITIVE_INFINITY) maxTranslatePx else rawOffset.coerceIn(0f, maxTranslatePx)
                val fraction = 1f - (offset / maxTranslatePx)
                val currentTranslate = maxTranslatePx * fraction
                drawRect(
                    color = bgColor,
                    size = size.copy(height = size.height + currentTranslate)
                )
            }
            .windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.statusBarsIgnoringVisibility),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 2.dp)
                .graphicsLayer {
                    val maxTranslatePx = (76.dp - 4.dp).toPx()
                    val rawOffset = headerScrollOffsetPx()
                    val offset = if (rawOffset == Float.POSITIVE_INFINITY) maxTranslatePx else rawOffset.coerceIn(0f, maxTranslatePx)
                    val fraction = 1f - (offset / maxTranslatePx)
                    translationY = maxTranslatePx * fraction
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                Icon(
                    ImageVector.vectorResource(id = com.comfort.app.R.drawable.ic_gallery_thumbnail),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(32.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            // This structure EXACTLY mirrors LibraryRealHeader, guaranteeing the layout heights
            // perfectly match in the expanded state, preventing background overlap on the chips!
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.shortcut_library_short),
                    style = MaterialTheme.typography.displayMedium,
                    fontFamily = HeaderFontFamily,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.onSizeChanged { libraryHeightPx = it.height.toFloat() }
                )

                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        // Layout height grows with the transform so the title lands on the real
                        // header's exact Y. Placed BEFORE graphicsLayer so the offscreen alpha
                        // layer uses the full text height instead of clipping/slicing the line
                        // to currentHeight while alpha < 1f.
                        .layout { measurable, constraints ->
                            val maxTranslatePx = (76.dp - 4.dp).toPx()
                            val rawOffset = headerScrollOffsetPx()
                            val offset = if (rawOffset == Float.POSITIVE_INFINITY) maxTranslatePx else rawOffset.coerceIn(0f, maxTranslatePx)
                            val fraction = offset / maxTranslatePx
                            val placeable = measurable.measure(constraints)
                            val currentHeight = (placeable.height * (1f - fraction)).toInt()
                            layout(placeable.width, currentHeight) {
                                placeable.place(0, 0)
                            }
                        }
                        .graphicsLayer {
                            val maxTranslatePx = (76.dp - 4.dp).toPx()
                            val rawOffset = headerScrollOffsetPx()
                            val offset = if (rawOffset == Float.POSITIVE_INFINITY) maxTranslatePx else rawOffset.coerceIn(0f, maxTranslatePx)
                            val progress = 1f - (offset / maxTranslatePx)
                            alpha = ((progress - 0.5f) / 0.5f).coerceIn(0f, 1f)
                        }
                )
            }
        }
        
        // Mirror the top-left Database button at rest (fraction = 0) and fade it cleanly out
        // before the title row reaches the top-left spot (fraction = 0.45), skipping placement
        // entirely once hidden so it never alters compact bar height or intercepts taps.
        val compactDensity = LocalDensity.current
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 12.dp, top = 12.dp)
                .layout { measurable, constraints ->
                    val maxTranslatePx = (76.dp - 4.dp).toPx()
                    val rawOffset = headerScrollOffsetPx()
                    val offset = if (rawOffset == Float.POSITIVE_INFINITY) maxTranslatePx else rawOffset.coerceIn(0f, maxTranslatePx)
                    val fraction = offset / maxTranslatePx
                    if (fraction >= 0.45f) {
                        layout(0, 0) {}
                    } else {
                        val placeable = measurable.measure(constraints)
                        layout(0, 0) {
                            placeable.place(0, 0)
                        }
                    }
                }
                .graphicsLayer {
                    val maxTranslatePx = (76.dp - 4.dp).toPx()
                    val rawOffset = headerScrollOffsetPx()
                    val offset = if (rawOffset == Float.POSITIVE_INFINITY) maxTranslatePx else rawOffset.coerceIn(0f, maxTranslatePx)
                    val fraction = offset / maxTranslatePx
                    alpha = (1f - fraction / 0.45f).coerceIn(0f, 1f)
                    translationY = -12.dp.toPx() * (fraction / 0.45f).coerceIn(0f, 1f)
                },
        ) {
            val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
            IconButton(
                onClick = {
                    val maxTranslatePx = with(compactDensity) { (76.dp - 4.dp).toPx() }
                    val rawOffset = headerScrollOffsetPx()
                    if (rawOffset < maxTranslatePx * 0.45f) {
                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
                        onOpenStorage()
                    }
                },
            ) {
                Icon(
                    imageVector = Icons.Outlined.Database,
                    contentDescription = stringResource(R.string.storage),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(end = 12.dp, top = 12.dp)
                // Eliminate the 11dp background gap: this row is 60dp tall naturally, which props
                // open the parent Box when the Main Row shrinks to 51dp. Reporting 0 height lets
                // the Box perfectly hug the shrinking text block instead.
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, 0) {
                        placeable.place(0, 0)
                    }
                }
                .graphicsLayer {
                    val maxTranslatePx = (76.dp - 4.dp).toPx()
                    val rawOffset = headerScrollOffsetPx()
                    val offset = if (rawOffset == Float.POSITIVE_INFINITY) maxTranslatePx else rawOffset.coerceIn(0f, maxTranslatePx)
                    val fraction = offset / maxTranslatePx
                    
                    // We perfectly align the Centers of both bounding boxes.
                    // In compact state (fraction=1), the Main Row's top is 4dp.
                    // The center of the Library text layout box is 4dp + (libraryHeightPx / 2).
                    // To perfectly center the Actions (48dp), we subtract half its height.
                    // The user requested a tiny manual nudge downward, so we add 3.dp.
                    val targetScreenTop = 4.dp.toPx() + (libraryHeightPx / 2f) - 24.dp.toPx() + 3.dp.toPx()
                    
                    // Natural top is 12.dp, so we translate the difference.
                    val endTranslateY = targetScreenTop - 12.dp.toPx()
                    translationY = endTranslateY * fraction
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LibraryHeaderActions(
                selectedSitesCount = selectedSitesCount,
                onOpenSiteFilter = onOpenSiteFilter,
                favoritesOnly = favoritesOnly,
                onFavoritesOnlyChange = onFavoritesOnlyChange,
                gridView = gridView,
                onToggleGridView = onToggleGridView,
                hasActiveDownloads = hasActiveDownloads,
                activeDownloadsCount = activeDownloadsCount,
                onOpenQueue = onOpenQueue,
            )
        }
    }
}

/** The Sites filter button, Favorites toggle, Grid/List view toggle, and Queue button (with its
 * active-downloads badge) — shared between the full header's own title row and the compact
 * header's title row so the two stay pixel-identical and can't drift out of sync with each other. */
@Composable
private fun LibraryHeaderActions(
    selectedSitesCount: Int,
    onOpenSiteFilter: () -> Unit,
    favoritesOnly: Boolean,
    onFavoritesOnlyChange: (Boolean) -> Unit,
    gridView: Boolean,
    onToggleGridView: () -> Unit,
    hasActiveDownloads: Boolean,
    activeDownloadsCount: Int,
    onOpenQueue: (() -> Unit)?,
) {
    // On: a round highlight behind the icon, as the ⋮ buttons have while their menu is open.
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    Box {
        IconToggleButton(
            checked = selectedSitesCount > 0,
            onCheckedChange = {
                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
                onOpenSiteFilter()
            },
            colors = IconButtonDefaults.iconToggleButtonColors(
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                checkedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                checkedContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ),
        ) {
            Icon(Icons.Outlined.TravelExplore, contentDescription = stringResource(R.string.site_filter_title))
        }
        if (selectedSitesCount > 0) {
            Badge(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 2.dp),
            ) {
                Text(selectedSitesCount.toString(), fontFamily = com.comfort.app.theme.HeaderFontFamily)
            }
        }
    }
    IconToggleButton(
        checked = favoritesOnly,
        onCheckedChange = {
            haptics.performHapticFeedback(
                if (it) androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOn
                else androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOff,
            )
            onFavoritesOnlyChange(it)
        },
        colors = IconButtonDefaults.iconToggleButtonColors(
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            checkedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
            checkedContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
    ) {
        Icon(ImageVector.vectorResource(R.drawable.ic_ms_favorite), contentDescription = stringResource(R.string.favorites_only))
    }
    IconButton(onClick = {
        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
        onToggleGridView()
    }) {
        Icon(
            if (gridView) Icons.AutoMirrored.Outlined.List else Icons.Outlined.GridView,
            contentDescription = if (gridView) stringResource(R.string.switch_to_list_view) else stringResource(R.string.switch_to_grid_view),
        )
    }
    // The badge sits beside the button, not inside it: BadgedBox placed it past the icon's edge,
    // and inside the button that part was clipped (a 3-digit count was cut off at the screen
    // edge). Aligned to the button's own top-end corner it always stays within its 48dp area.
    // Not there with the Queue's own tab in the navigation bar (onOpenQueue null).
    if (onOpenQueue != null) Box {
        IconButton(onClick = onOpenQueue) {
            Icon(Icons.Outlined.DownloadForOffline, contentDescription = stringResource(R.string.active_downloads))
        }
        if (hasActiveDownloads) {
            Badge(
                containerColor = MaterialTheme.colorScheme.error,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 2.dp),
            ) {
                Text(badgeCountText(activeDownloadsCount), fontFamily = com.comfort.app.theme.HeaderFontFamily)
            }
        }
    }
}

// A labeled, pill-shaped filter/action button for the Library toolbar — echoes the floating nav
// bar's own chip treatment (icon + label, accent-colored when active) so the two feel like one
// design system instead of the nav bar being the only polished piece of chrome on screen.
@Composable
private fun LibraryToolbarChip(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    // Null (the default) renders a plain icon — only Duplicates passes this today. Same
    // BadgedBox+Badge treatment as this screen's own "Active downloads" queue button above
    // (and FloatingNavBar's own Settings-tab dot), not a "(N)" suffix on the label text, so a
    // count on any icon in this app always looks like the same one thing.
    count: Int? = null,
    // Same connected-group treatment as the Queue card's Pause/Cancel chips: the caller passes
    // this chip's own position/row size so rememberMorphingChipShape below can compute the
    // row's outer ends fully rounded and the chips facing each other the tighter shared corner
    // — now owned internally (not a plain passed-in Shape) since the morph needs this chip's own
    // interactionSource, which only this composable creates.
    groupIndex: Int = 0,
    groupSize: Int = 1,
) {
    // Badge sits on the whole chip's own top-right corner (not the icon inside it — tried that
    // first, reported live as reading like it belonged to the icon rather than as a count on the
    // chip itself) — an outer Box wrapping the real FilterChip plus the badge as its own sibling,
    // so [modifier] (whatever a caller passes — e.g. the Sort chip's own wrapping Box for its
    // DropdownMenu) still sizes/positions the *whole* chip+badge unit as one thing.
    //
    // Positioned via a measured pixel width, not .align(Alignment.TopEnd) — tried that on the
    // (differently-scoped) icon-only version of this earlier and it landed top-left instead of
    // top-right despite it, for reasons that didn't trace back to anything in this file (no RTL/
    // LayoutDirection override anywhere here). A plain top-left-anchored offset (Box's own default
    // child placement, no alignment modifier) sidesteps needing to trust that alignment resolution
    // at all — and doing it off this Row's own real onSizeChanged width, rather than a fixed dp
    // guess, keeps the badge correctly at the corner regardless of the label text's own length.
    var chipWidthPx by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    val interactionSource = remember { MutableInteractionSource() }
    val chipHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    Box(modifier = modifier) {
        // A real FilterChip instead of a hand-rolled Row+clip+background+clickable — same tokens,
        // same animated color transition (FilterChip animates its own colors on selection change
        // internally), but now with the chip API's own accessibility semantics, minimum touch
        // target, and selected-state contract for free instead of reimplementing them.
        FilterChip(
            selected = active,
            onClick = {
                chipHaptics.performHapticFeedback(
                    if (active) androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOff
                    else androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOn,
                )
                onClick()
            },
            modifier = Modifier.height(40.dp).then(if (count != null) Modifier.onSizeChanged { chipWidthPx = it.width } else Modifier),
            interactionSource = interactionSource,
            shape = rememberMorphingChipShape(groupIndex, groupSize, selected = active, interactionSource = interactionSource, height = 40.dp),
            leadingIcon = {
                // better-interface review: this icon's contentDescription duplicated the visible
                // Text right next to it inside one clickable (merged-semantics) row — decorative
                // next to real text, so null here, not a repeat of the same name TalkBack already
                // gets from the label.
                Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            },
            label = { Text(label, style = MaterialTheme.typography.labelLarge.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily), fontWeight = FontWeight.Medium) },
            colors = FilterChipDefaults.filterChipColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                iconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
            border = null,
        )
        if (count != null && count > 0 && chipWidthPx > 0) {
            Badge(
                containerColor = MaterialTheme.colorScheme.error,
                // -10dp so roughly half the badge overlaps the chip's own corner (the usual
                // notification-badge look) instead of sitting fully outside it.
                modifier = Modifier.offset(x = with(density) { chipWidthPx.toDp() } - 10.dp, y = (-6).dp),
            ) { Text(badgeCountText(count), fontFamily = com.comfort.app.theme.HeaderFontFamily) }
        }
    }
}


/** Next sort state when tapping [tappedKey] in [LibrarySortCard]: switches to [tappedKey] in its
 * default order, or flips the current order when tapping the already-selected row. */
internal fun nextLibrarySortOnPick(current: LibrarySort, tappedKey: LibrarySortKey): LibrarySort =
    if (current.key == tappedKey) LibrarySort.of(tappedKey, !current.reversed)
    else LibrarySort.of(tappedKey)

/** The Library's Sort card: Date, Name, Size and File type as one connected group, each saying
 * which way it sorts. A tap picks one in its usual order and keeps the card open so the list
 * reorders right away; tapping the already-selected row — or its reverse button — turns the order
 * round and leaves the card open too. */
@Composable
private fun LibrarySortCard(
    sortOption: LibrarySort,
    fileTypePicks: List<LibraryFileType>,
    onPick: (LibrarySort) -> Unit,
    onToggleFileTypePick: (LibraryFileType) -> Unit,
    onReverse: () -> Unit,
    reducedMotion: Boolean = false,
) {
    Column(modifier = Modifier.width(272.dp).padding(horizontal = 12.dp, vertical = 4.dp)) {
        Text(
            text = stringResource(R.string.sort_by),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.sortCardEntrance(0, reducedMotion).padding(start = 8.dp, top = 6.dp, bottom = 10.dp),
        )
        val keys = LibrarySortKey.entries
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            keys.forEachIndexed { i, key ->
                val picked = key == sortOption.key
                val reversed = picked && sortOption.reversed
                val shape = RoundedCornerShape(
                    topStart = if (i == 0) 20.dp else 6.dp, topEnd = if (i == 0) 20.dp else 6.dp,
                    bottomStart = if (i == keys.lastIndex) 20.dp else 6.dp, bottomEnd = if (i == keys.lastIndex) 20.dp else 6.dp,
                )
                val container by animateColorAsState(
                    if (picked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    label = "sortRow",
                )
                val content = if (picked) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface
                val effectiveTypeOrder = if (key == LibrarySortKey.FILE_TYPE) {
                    resolvedPrimaryFileTypeOrder(fileTypePicks, reversed)
                } else {
                    emptyList()
                }
                val subtitleText = if (key == LibrarySortKey.FILE_TYPE) {
                    effectiveTypeOrder.mapIndexed { idx, t ->
                        val raw = stringResource(t.labelRes)
                        if (idx == 0) raw else raw.lowercase(Locale.getDefault())
                    }.joinToString(", ")
                } else {
                    stringResource(if (reversed) key.reverseOrder else key.usualOrder)
                }
                Column(
                    modifier = Modifier
                        .sortCardEntrance(i + 1, reducedMotion)
                        .fillMaxWidth()
                        .clip(shape)
                        .background(container),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.RadioButton) { onPick(nextLibrarySortOnPick(sortOption, key)) }
                            .semantics { selected = picked }
                            .padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest),
                        ) {
                            Icon(
                                key.icon,
                                contentDescription = null,
                                tint = if (picked) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(key.label),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = content,
                            )
                            AnimatedContent(targetState = subtitleText, label = "sortOrder") { text ->
                                Text(
                                    text = text,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (picked) content.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (picked) {
                            val turn by animateFloatAsState(if (reversed) 180f else 0f, label = "sortTurn")
                            FilledTonalIconButton(
                                onClick = onReverse,
                                colors = IconButtonDefaults.filledTonalIconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.6f),
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                ),
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    Icons.Outlined.SwapVert,
                                    contentDescription = stringResource(R.string.sort_reverse),
                                    modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = turn },
                                )
                            }
                        } else {
                            Spacer(Modifier.size(36.dp))
                        }
                    }
                    if (key == LibrarySortKey.FILE_TYPE) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                        ) {
                            FILE_TYPE_SORT_CHOICES.forEach { choice ->
                                val slotNumber = if (!picked || fileTypePicks.isEmpty()) {
                                    null
                                } else if (reversed) {
                                    effectiveTypeOrder.indexOf(choice).takeIf { it >= 0 }?.plus(1)
                                } else {
                                    fileTypePicks.indexOf(choice).takeIf { it >= 0 }?.plus(1)
                                }
                                val activeChoice = slotNumber != null
                                val pillBg by animateColorAsState(
                                    when {
                                        activeChoice -> MaterialTheme.colorScheme.primary
                                        picked -> MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.65f)
                                        else -> MaterialTheme.colorScheme.surfaceContainerHighest
                                    },
                                    label = "fileTypePill",
                                )
                                val pillFg = when {
                                    activeChoice -> MaterialTheme.colorScheme.onPrimary
                                    picked -> MaterialTheme.colorScheme.onSecondaryContainer
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(CircleShape)
                                        .background(pillBg)
                                        .clickable(role = Role.Checkbox) { onToggleFileTypePick(choice) }
                                        .semantics { selected = activeChoice }
                                        .padding(horizontal = 6.dp, vertical = 6.dp),
                                ) {
                                    if (slotNumber != null) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(16.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.22f)),
                                        ) {
                                            Text(
                                                text = slotNumber.toString(),
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = HeaderFontFamily,
                                                    fontSize = 10.sp,
                                                    lineHeight = 10.sp,
                                                ),
                                                fontWeight = FontWeight.Bold,
                                                color = pillFg,
                                            )
                                        }
                                        Spacer(Modifier.width(4.dp))
                                    }
                                    Text(
                                        text = stringResource(choice.labelRes),
                                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = HeaderFontFamily),
                                        fontWeight = if (activeChoice) FontWeight.SemiBold else FontWeight.Medium,
                                        color = pillFg,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}


/** The sort card's header and rows coming in one after another as it opens: each fades in and
 * rises 12dp, [index] × 35ms after the last. None with reduced motion. */
@Composable
private fun Modifier.sortCardEntrance(index: Int, reducedMotion: Boolean): Modifier {
    val shown = remember { androidx.compose.animation.core.Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (reducedMotion) return@LaunchedEffect
        delay(35L * index)
        shown.animateTo(1f, tween(260, easing = androidx.compose.animation.core.FastOutSlowInEasing))
    }
    return graphicsLayer {
        alpha = shown.value
        translationY = (1f - shown.value) * 12.dp.toPx()
    }
}

/**
 * Coordinates the non-focusable sort popup's outside-touch dismissal with library cards underneath.
 * Suppresses tap/press highlights and clicks on the single dismiss gesture while leaving
 * first-contact scrolling untouched.
 *
 * WindowManager can deliver the popup's `ACTION_OUTSIDE` ([onPopupDismissedByOutsideTouch]) either
 * just before or just after the main window's `ACTION_DOWN` ([onCardTouchDown]). Both orderings
 * are absorbed into a single suppressed gesture so an immediate follow-up tap still works.
 */
internal class SortMenuTouchGuard(
    private val clockMs: () -> Long = { android.os.SystemClock.uptimeMillis() },
) {
    var menuExpanded by mutableStateOf(false)
        private set

    private var outsideDismissAtMs: Long = Long.MIN_VALUE
    private var outsideDismissPending by mutableStateOf(false)
    var outsideDismissTick by mutableIntStateOf(0)
        private set

    private var lastSuppressedDownAtMs: Long = Long.MIN_VALUE
    var gestureSuppressed by mutableStateOf(false)
        private set

    /** True while Compose grid tiles should suppress tap/press ripples and clicks. */
    val suppressComposeCardPress: Boolean
        get() = menuExpanded || gestureSuppressed || outsideDismissPending

    fun updateMenuExpanded(expanded: Boolean) {
        menuExpanded = expanded
        if (expanded) {
            outsideDismissPending = false
            gestureSuppressed = false
        }
    }

    fun onPopupDismissedByOutsideTouch() {
        val now = clockMs()
        menuExpanded = false
        if (now - lastSuppressedDownAtMs in 0L..SAME_TOUCH_WINDOW_MS) {
            // ACTION_DOWN arrived first and already suppressed this gesture.
            outsideDismissPending = false
        } else {
            outsideDismissAtMs = now
            outsideDismissPending = true
            outsideDismissTick++
        }
    }

    /** Clears an unconsumed outside-dismiss arming if the dismiss touch landed outside the list/grid. */
    fun expireOutsideDismiss() {
        if (outsideDismissPending && clockMs() - outsideDismissAtMs >= OUTSIDE_WINDOW_MS) {
            outsideDismissPending = false
        }
    }

    /** Called on `ACTION_DOWN` over library items. Returns `true` iff this gesture should suppress
     * card press highlights and clicks while still allowing scrolling on first contact. */
    fun onCardTouchDown(): Boolean {
        val now = clockMs()
        val shouldSuppress = menuExpanded || isOutsideDismissPending(now)
        outsideDismissPending = false
        gestureSuppressed = shouldSuppress
        if (shouldSuppress) {
            lastSuppressedDownAtMs = now
        }
        return shouldSuppress
    }

    /** Called when the touch gesture finishes (`ACTION_UP` / `ACTION_CANCEL`). */
    fun onCardTouchEnd() {
        gestureSuppressed = false
    }

    /** Fallback click guard for any card click fired during or right after the dismiss touch. */
    fun isClosingTap(): Boolean {
        val now = clockMs()
        return menuExpanded || gestureSuppressed ||
            isOutsideDismissPending(now) ||
            (now - lastSuppressedDownAtMs in 0L..CLICK_GUARD_WINDOW_MS)
    }

    private fun isOutsideDismissPending(now: Long): Boolean =
        outsideDismissPending && (now - outsideDismissAtMs in 0L..OUTSIDE_WINDOW_MS)

    companion object {
        internal const val OUTSIDE_WINDOW_MS = 150L
        internal const val SAME_TOUCH_WINDOW_MS = 80L
        internal const val CLICK_GUARD_WINDOW_MS = 120L
    }
}
