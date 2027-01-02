package com.comfort.app.ui.main

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import com.comfort.app.ui.icons.outlined.ArrowUpward
import com.comfort.app.ui.icons.outlined.BookmarkAdd
import com.comfort.app.ui.icons.outlined.ContentCopy
import com.comfort.app.ui.icons.outlined.Deselect
import com.comfort.app.ui.icons.outlined.Image
import com.comfort.app.ui.icons.outlined.LockOpen
import com.comfort.app.ui.icons.outlined.Restore
import com.comfort.app.ui.icons.outlined.SelectAll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import com.comfort.app.data.DuplicateAttempt
import com.comfort.app.data.PrivateVault
import com.comfort.app.ui.icons.rounded.Shuffle
import com.comfort.app.ui.music.LocalPlaySongs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Audio filter's songs, played in the music player: all in order, or shuffled, plus custom playlists. */
@Composable
internal fun LibraryAudioActionsRow(
    visibleItems: List<DownloadEntity>,
    audioOnly: Boolean,
    allAudioItems: List<DownloadEntity> = visibleItems,
) {
    val songs = remember(visibleItems) { visibleItems.filter { it.isAudio && it.status != DownloadStatus.DELETED } }
    val allAudio = remember(allAudioItems) { allAudioItems.filter { it.isAudio && it.status != DownloadStatus.DELETED } }
    if (audioOnly) {
        val playSongs = LocalPlaySongs.current
        Column(modifier = Modifier.fillMaxWidth()) {
            if (songs.isNotEmpty()) {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    Row(
                        modifier = Modifier
                            .widthIn(max = CONTENT_MAX_WIDTH)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Button(onClick = { playSongs(songs, false) }, modifier = Modifier.weight(1f), shape = com.comfort.app.theme.ContinuousCapsuleShape) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.play_all))
                        }
                        FilledTonalButton(onClick = { playSongs(songs, true) }, modifier = Modifier.weight(1f), shape = com.comfort.app.theme.ContinuousCapsuleShape) {
                            Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.shuffle))
                        }
                    }
                }
            }
            com.comfort.app.ui.music.LibraryMusicPlaylistsStrip(audioDownloads = allAudio)
        }
    }
}

/** Duplicates filter branch: either its empty state or the scrollable list with drag-select and fast scroller. */
@Composable
internal fun LibraryDuplicatesView(
    duplicateAttempts: List<DuplicateAttempt>,
    duplicateIds: List<String>,
    selectedIds: Set<String>,
    selectionMode: Boolean,
    swipeToRemove: Boolean,
    dragSelect: DragSelectState,
    duplicatesListState: LazyListState,
    topPaddingWhileSelecting: Dp,
    reducedMotion: Boolean,
    fullHeaderContent: @Composable () -> Unit,
    isClosingTap: () -> Boolean,
    onRedownload: (DuplicateAttempt) -> Unit,
    onDismiss: (String) -> Unit,
    onSelectionChange: (Set<String>) -> Unit,
    onStartDragSelect: (String) -> Unit,
) {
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
        val scrubScope = rememberCoroutineScope()
        Column(modifier = Modifier.fillMaxSize().padding(top = topPaddingWhileSelecting)) {
            fullHeaderContent()
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val dupNavClearance = navBarClearance()
                DuplicatesList(
                    attempts = duplicateAttempts,
                    contentPadding = PaddingValues(bottom = dupNavClearance),
                    onRedownload = onRedownload,
                    onDismiss = onDismiss,
                    selectedIds = selectedIds,
                    selectionMode = selectionMode,
                    swipeToRemove = swipeToRemove,
                    userScrollEnabled = !dragSelect.active,
                    onTap = { attempt ->
                        if (selectionMode && !isClosingTap()) {
                            onSelectionChange(if (attempt.id in selectedIds) selectedIds - attempt.id else selectedIds + attempt.id)
                        }
                    },
                    onLongPress = { attempt ->
                        if (!isClosingTap()) {
                            onStartDragSelect(attempt.id)
                        }
                    },
                    listState = duplicatesListState,
                    modifier = Modifier.fillMaxSize().dragToSelect(
                        dragSelect,
                        duplicateIds,
                        itemAt = { point -> duplicatesListState.idAt(point) },
                        scrollBy = { delta -> duplicatesListState.scrollBy(delta) },
                        onSelectionChange = onSelectionChange,
                        topInset = 0.dp,
                        bottomInset = dupNavClearance,
                    ),
                )
                val dupScrubJob = remember { arrayOfNulls<Job>(1) }
                FastScroller(
                    fraction = { lazyListScrollFraction(duplicatesListState, headerItems = 0) },
                    scrollable = { lazyListIsScrollableEnough(duplicatesListState, duplicateAttempts.size, headerItems = 0) },
                    isScrolling = { duplicatesListState.isScrollInProgress },
                    scrollActivityKey = { duplicatesListState.firstVisibleItemIndex * 100_000 + duplicatesListState.firstVisibleItemScrollOffset },
                    onScrub = { frac ->
                        dupScrubJob[0]?.cancel()
                        dupScrubJob[0] = scrubScope.launch(start = CoroutineStart.UNDISPATCHED) {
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
}

/** Empty-state view shown when no items match the active Library filter or search query. */
@Composable
internal fun LibraryEmptyState(
    searchQuery: String,
    privateOnly: Boolean,
    showDeletedOnly: Boolean,
    favoritesOnly: Boolean,
    topPaddingWhileSelecting: Dp,
    fullHeaderContent: @Composable () -> Unit,
) {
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
}

/** Compose DownloadActionsMenu & RenameDialog triggered from the RecyclerView's ⋮ button. */
@Composable
internal fun LibraryItemActionOverlays(
    renameItem: DownloadEntity?,
    compressItem: DownloadEntity?,
    activeMenuItem: Pair<DownloadEntity, IntOffset>?,
    deletedCounts: Map<String, Int>,
    onDismissRename: () -> Unit,
    onConfirmRename: (DownloadEntity, String) -> Unit,
    onDismissCompress: () -> Unit,
    onDismissMenu: () -> Unit,
    onToggleFavorite: (DownloadEntity) -> Unit,
    onRequestRename: (DownloadEntity) -> Unit,
    onRequestCompress: (DownloadEntity) -> Unit,
    onRedownload: (DownloadEntity) -> Unit,
    onDownloadMissing: (DownloadEntity) -> Unit,
    onDelete: (DownloadEntity) -> Unit,
    onDeleteFromPhone: (DownloadEntity) -> Unit,
    onTogglePrivate: (DownloadEntity) -> Unit,
    onAddToCollection: (DownloadEntity) -> Unit,
    onAddToPlaylist: (DownloadEntity) -> Unit,
) {
    renameItem?.let { item ->
        RenameDialog(
            currentTitle = item.title.ifBlank { item.url },
            onDismiss = onDismissRename,
            onConfirm = { newTitle -> onConfirmRename(item, newTitle) },
        )
    }
    compressItem?.let { item ->
        val fileUri = (item.mediaUri ?: item.thumbnailPath)?.takeIf { it.isNotBlank() && item.status != DownloadStatus.DELETED }
        if (fileUri != null) {
            CompressDialog(
                item = item,
                fileUri = android.net.Uri.parse(fileUri),
                onDismiss = onDismissCompress,
            )
        } else {
            onDismissCompress()
        }
    }
    activeMenuItem?.let { (item, anchor) ->
        Box(modifier = Modifier.offset { anchor }) {
            DownloadActionsMenu(
                item = item,
                deletedFilesCount = deletedCounts[item.id] ?: 0,
                expanded = true,
                onDismiss = onDismissMenu,
                onToggleFavorite = { onToggleFavorite(item) },
                onRename = { onRequestRename(item) },
                onCompress = { onRequestCompress(item) },
                onRedownload = { onRedownload(item) },
                onDownloadMissing = { onDownloadMissing(item) },
                onDelete = { onDelete(item) },
                onDeleteFromPhone = { onDeleteFromPhone(item) },
                onTogglePrivate = { onTogglePrivate(item) },
                onAddToCollection = { onAddToCollection(item) },
                onAddToPlaylist = { onAddToPlaylist(item) },
            )
        }
    }
}

/** Floating action button that smoothly scrolls the Library back to the top. */
@Composable
internal fun LibraryScrollToTopFab(
    visible: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(200)),
        exit = fadeOut(tween(200)),
        modifier = modifier.padding(bottom = navBarClearance(), start = 24.dp),
    ) {
        FloatingActionButton(
            onClick = onClick,
            shape = CircleShape,
            containerColor = Color.Black,
            contentColor = Color.White,
            modifier = Modifier.reportsFabInset("library_top"),
        ) {
            Icon(Icons.Outlined.ArrowUpward, contentDescription = stringResource(R.string.scroll_to_top))
        }
    }
}

/** Multi-select TopAppBar for bulk Library and Duplicate actions. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibrarySelectionTopBar(
    selectedIds: Set<String>,
    visibleItems: List<DownloadEntity>,
    visibleIds: List<String>,
    historyItems: List<DownloadEntity>,
    deletedItems: List<DownloadEntity>,
    duplicateAttempts: List<DuplicateAttempt>,
    duplicateIds: List<String>,
    showDuplicatesOnly: Boolean,
    privateOnly: Boolean,
    actionScope: CoroutineScope,
    onExitSelection: () -> Unit,
    onSelectedIdsChange: (Set<String>) -> Unit,
    onRedownloadDuplicates: (List<DuplicateAttempt>) -> Unit,
    onDismissDuplicateAttempts: (Set<String>) -> Unit,
    onSetFavorite: (String, Boolean) -> Unit,
    onAddToCollection: (Set<String>) -> Unit,
    onMovePrivate: (Set<String>, Boolean) -> Unit,
    onRequestDelete: (Set<String>) -> Unit,
    onHeightMeasured: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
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
            IconButton(onClick = onExitSelection) {
                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.cancel_selection))
            }
        },
        actions = {
            val hasSelection = selectedIds.isNotEmpty()
            val selectableIds = if (showDuplicatesOnly) duplicateIds else visibleIds
            val allSelected = isAllLibraryItemsSelected(selectedIds, selectableIds)
            IconButton(onClick = { onSelectedIdsChange(toggleSelectAllLibraryIds(selectedIds, selectableIds)) }) {
                Icon(
                    if (allSelected) Icons.Outlined.Deselect else Icons.Outlined.SelectAll,
                    contentDescription = stringResource(if (allSelected) R.string.deselect_all else R.string.select_all),
                )
            }
            if (showDuplicatesOnly) {
                IconButton(enabled = hasSelection, onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    val picked = duplicateAttempts.filter { it.id in selectedIds }
                    onRedownloadDuplicates(picked)
                    onExitSelection()
                }) {
                    Icon(
                        Icons.Outlined.Restore,
                        contentDescription = stringResource(R.string.redownload),
                    )
                }
                IconButton(enabled = hasSelection, onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    onDismissDuplicateAttempts(selectedIds)
                    onExitSelection()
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
                        actionScope.launch {
                            val mimeTypes = withContext(Dispatchers.IO) {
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
                        if (allFavorites) HapticFeedbackType.ToggleOff
                        else HapticFeedbackType.ToggleOn,
                    )
                    selectedIds.forEach { onSetFavorite(it, !allFavorites) }
                    onExitSelection()
                }) {
                    Icon(
                        if (allFavorites) Icons.Filled.Favorite else ImageVector.vectorResource(R.drawable.ic_ms_favorite),
                        contentDescription = stringResource(if (allFavorites) R.string.remove_selected_from_favorites else R.string.add_selected_to_favorites),
                    )
                }
                IconButton(enabled = hasSelection, onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                    onAddToCollection(selectedIds)
                }) {
                    Icon(
                        Icons.Outlined.BookmarkAdd,
                        contentDescription = stringResource(R.string.add_to_collection),
                    )
                }
                // Into the private folder, or (in the Private filter) back out of it.
                IconButton(enabled = hasSelection, onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    val ids = selectedIds
                    // Kept selected when it can't go (no screen lock), so nothing seems to have happened to it.
                    if (privateOnly || PrivateVault.canLock(context)) onExitSelection()
                    onMovePrivate(ids, !privateOnly)
                }) {
                    Icon(
                        if (privateOnly) Icons.Outlined.LockOpen else Icons.Outlined.Lock,
                        contentDescription = stringResource(if (privateOnly) R.string.unhide else R.string.move_to_private),
                    )
                }
                IconButton(enabled = hasSelection, onClick = {
                    onRequestDelete(selectedIds)
                    onExitSelection()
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
        modifier = modifier.onSizeChanged { onHeightMeasured(it.height.toFloat()) },
    )
}
