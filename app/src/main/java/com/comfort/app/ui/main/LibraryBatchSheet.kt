package com.comfort.app.ui.main

import com.comfort.app.theme.AppBottomSheet
import androidx.compose.animation.togetherWith
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.filled.Check
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import com.comfort.app.ui.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.data.AppDatabase
import com.comfort.app.data.DownloadEntity
import com.comfort.app.theme.HeaderFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The download whose items a Library card's stack button asked to see; DownloadsHistoryScreen
 * shows them in [LibraryBatchSheet]. */
internal object BatchViewRequest {
    var download by mutableStateOf<DownloadEntity?>(null)
}

/** The items sheet for whichever card's stack button was tapped (BatchViewRequest), in the
 * Library or the Queue. A picture or video opens on its page in the viewer (with [libraryItems],
 * the Library's pictures and videos, around it); a song in the music player, the playlist's songs as
 * the queue (a song's lyrics file plays its song). */
@Composable
internal fun BatchViewHost(libraryItemsProvider: () -> List<DownloadEntity>) {
    val openViewer = com.comfort.app.ui.viewer.LocalOpenMediaViewer.current
    BatchViewRequest.download?.let { batch ->
        LibraryBatchSheet(
            download = batch,
            onDismiss = { BatchViewRequest.download = null },
            onOpen = { pageId, _, mime ->
                BatchViewRequest.download = null
                if (batch.isAudio && mime?.startsWith("image/") != true && mime?.startsWith("video/") != true) {
                    openViewer(com.comfort.app.ui.viewer.MediaViewerRequest(downloads = listOf(batch), startId = pageId))
                } else if (batch.isAudio) {
                    // A picture (or video) saved with a song: the viewer on it alone — the song's
                    // download isn't among the Library's pictures and videos, which opened on the
                    // Library's first one. Its song isn't a page (galleryItemsFor).
                    openViewer(com.comfort.app.ui.viewer.MediaViewerRequest(downloads = listOf(batch.copy(isAudio = false)), startId = pageId))
                } else {
                    val visual = libraryItemsProvider().filter { !it.isAudio && it.id != batch.id } + batch
                    openViewer(com.comfort.app.ui.viewer.MediaViewerRequest(downloads = visual, startId = pageId))
                }
            },
        )
    }
}

/** One file of a multi-item download, as the batch sheet lists it. [pageId] is the media viewer's
 * page for it (the download's id for its first file, "id#n" after). */
private data class BatchItem(
    val uri: Uri,
    val pageId: String,
    val number: Int,
    val name: String,
    val mime: String?,
    val sizeBytes: Long,
    val durationMs: Long?,
) {
    val ext get() = name.substringAfterLast('.', "").lowercase()
    val isLyrics get() = ext == "lrc"
    /** A file that goes with another one (lyrics, subtitles), not a picture, video or song. */
    val isSidecar get() = isLyrics || ext in setOf("srt", "vtt", "ass", "ssa")
    /** The name as the Library shows a download's: without the "[id] [site]" the file name carries,
     * a " (1)" copy number, or the extension. */
    val shownName: String get() = name.substringBeforeLast('.')
        .replace(Regex("""(\s*\[[^\[\]]*])+\s*(\(\d+\))?\s*$"""), "")
        .trim().ifBlank { name }
}

private const val PREFS = "library_batch_view"

/**
 * Every file of a multi-item download (a carousel, a gallery, a playlist), in a sheet: as a grid of
 * thumbnails or a list with names, sizes and lengths (remembered). A tap opens the file (the media
 * viewer on its page, or the music player for a song); the bin deletes that one file from the
 * phone, the download's count and size following.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryBatchSheet(download: DownloadEntity, onDismiss: () -> Unit, onOpen: (pageId: String, uri: Uri, mime: String?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    var grid by remember { mutableStateOf(prefs.getBoolean("grid", true)) }
    var revision by remember { mutableIntStateOf(0) }
    // Still downloading (opened from the Queue): the download as it is now, and its items looked
    // at again every few seconds as more are saved.
    val live by produceState(download, download.id) {
        val dao = AppDatabase.getDatabase(context).downloadDao()
        while (true) {
            value = withContext(Dispatchers.IO) { dao.getById(download.id) } ?: value
            if (value.status != com.comfort.app.data.DownloadStatus.RUNNING && value.status != com.comfort.app.data.DownloadStatus.QUEUED) break
            kotlinx.coroutines.delay(2_000)
            revision++
        }
    }
    val downloading = live.status == com.comfort.app.data.DownloadStatus.RUNNING || live.status == com.comfort.app.data.DownloadStatus.QUEUED
    val currentItem = com.comfort.app.data.DownloadNotes.items.collectAsState().value[download.id]
    val items by produceState<List<BatchItem>?>(null, download.id, revision) {
        value = withContext(Dispatchers.IO) { loadItems(context, download) }
    }
    // A scroll that runs into the list's bottom end doesn't go on to move the sheet. One down at
    // the list's top is left to the sheet, which it pulls down to close (taking both, the sheet
    // only came down by its header).
    val keepSheet = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = Offset(0f, available.y.coerceAtMost(0f))
            override suspend fun onPostFling(consumed: Velocity, available: Velocity) = Velocity(0f, available.y.coerceAtMost(0f))
        }
    }
    // Lyrics, subtitles and a song's saved thumbnail: listed, but not items of their own.
    fun uncounted(item: BatchItem) = item.isSidecar || (item.mime?.startsWith("image/") == true &&
        items.orEmpty().any { it.mime?.startsWith("audio/") == true && it.name.substringBeforeLast('.') == item.name.substringBeforeLast('.') })
    // The file is gone: its record and the download's count and size follow.
    suspend fun forget(item: BatchItem) = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getDatabase(context).downloadDao()
        dao.deleteSavedFile(download.id, item.uri.toString())
        // Lyrics and subtitles aren't counted as items.
        if (!uncounted(item)) dao.decrementDownloadedItems(download.id, 1)
        if (item.sizeBytes > 0) dao.addBytes(download.id, -item.sizeBytes)
    }
    // Deleted just now: out of the list at once, animated (the others close up the gap), before
    // the items are looked at again.
    var gone by remember { mutableStateOf(emptySet<String>()) }
    // Picked files (their uris): a long press starts picking, then a tap picks or drops one. The
    // bar above the list acts on them (share, delete); back drops them.
    var selected by remember { mutableStateOf(emptySet<String>()) }
    val selecting = selected.isNotEmpty()
    fun toggle(item: BatchItem) {
        val key = item.uri.toString()
        selected = if (key in selected) selected - key else selected + key
    }
    // Files Android only deletes with the user's OK (its own dialog, one for all of them).
    var awaitingOk by remember { mutableStateOf<List<BatchItem>>(emptyList()) }
    val consent = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val waiting = awaitingOk
        awaitingOk = emptyList()
        if (waiting.isNotEmpty() && result.resultCode == android.app.Activity.RESULT_OK) {
            gone = gone + waiting.map { it.uri.toString() }
            scope.launch { waiting.forEach { forget(it) }; revision++ }
        }
    }
    fun delete(batch: List<BatchItem>) {
        if (batch.isEmpty()) return
        scope.launch {
            android.util.Log.i("LibraryBatchSheet", "delete ${batch.size}: ${batch.joinToString { "#${it.number}" }}")
            val needsOk = withContext(Dispatchers.IO) {
                com.comfort.app.util.MediaStoreHelper.deleteSavedFiles(context, batch.map { it.uri }).also { left ->
                    batch.filter { it.uri !in left }.forEach { forget(it) }
                }
            }
            gone = gone + batch.filter { it.uri !in needsOk }.map { it.uri.toString() }
            revision++
            if (needsOk.isEmpty()) return@launch
            // The system's delete dialog is Android 11+; before it, the file stays (said so below).
            val request = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                runCatching { MediaStore.createDeleteRequest(context.contentResolver, needsOk) }.getOrNull()
            } else null
            if (request != null) {
                awaitingOk = batch.filter { it.uri in needsOk }
                consent.launch(androidx.activity.result.IntentSenderRequest.Builder(request.intentSender).build())
            } else {
                android.widget.Toast.makeText(context, R.string.batch_item_not_deleted, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    // Out of this download's list only, the file left on the phone ("Don't delete from phone").
    fun keep(batch: List<BatchItem>) {
        gone = gone + batch.map { it.uri.toString() }
        scope.launch { batch.forEach { forget(it) }; revision++ }
    }
    // The bin, as the Library's delete: asks first (DeleteFromPhoneDialog, the same two boxes)
    // while Settings › Library's "Ask before deleting from phone" is on; otherwise as "When you
    // delete" says.
    var confirming by remember { mutableStateOf<List<BatchItem>>(emptyList()) }
    if (confirming.isNotEmpty()) {
        val batch = confirming
        DeleteFromPhoneDialog(
            onDismiss = { confirming = emptyList() },
            onConfirm = { keepFiles, dontAsk ->
                confirming = emptyList()
                selected = emptySet()
                if (dontAsk) {
                    if (keepFiles) com.comfort.app.data.LibrarySettings.setDeleteFromPhone(context, false)
                    else com.comfort.app.data.LibrarySettings.setAskBeforeDeletingFromPhone(context, false)
                }
                if (keepFiles) keep(batch) else delete(batch)
            },
        )
    }
    fun requestDelete(batch: List<BatchItem>) {
        when {
            batch.isEmpty() -> Unit
            com.comfort.app.data.LibrarySettings.askBeforeDeletingFromPhone.value -> confirming = batch
            com.comfort.app.data.LibrarySettings.deleteFromPhone.value -> { selected = emptySet(); delete(batch) }
            else -> { selected = emptySet(); keep(batch) }
        }
    }

    // A song's lyrics (or a video's subtitles) open the file they go with: the one of the same name.
    fun open(item: BatchItem) {
        val target = if (item.isSidecar) {
            items.orEmpty().firstOrNull { !it.isSidecar && it.name.substringBeforeLast('.') == item.name.substringBeforeLast('.') }
                ?: items.orEmpty().firstOrNull { !it.isSidecar }
        } else item
        target?.let { onOpen(it.pageId, it.uri, it.mime) }
    }

    AppBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberSturdySheetState(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        // In the sheet: it's a window of its own, and back there would close it before a handler
        // outside it was asked.
        androidx.activity.compose.BackHandler(enabled = selecting) { selected = emptySet() }
        val height = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.85f).dp
        Column(Modifier.fillMaxWidth().heightIn(max = height).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, bottom = 12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(
                        download.title.ifBlank { download.url },
                        style = MaterialTheme.typography.titleLarge.copy(fontFamily = HeaderFontFamily),
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val shown = items?.filterNot { it.uri.toString() in gone }
                    if (shown != null) {
                        val total = shown.sumOf { it.sizeBytes }
                        // Lyrics and subtitles are listed but aren't items of their own.
                        val count = shown.count { !uncounted(it) }
                        Text(
                            pluralStringResource(R.plurals.item_count, count, count) +
                                (if (total > 0) " · " + com.comfort.app.ui.main.formatFileSize(total) else ""),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // Still downloading: what it's on, and how far the whole run is.
                    if (downloading) {
                        Text(
                            stringResource(R.string.downloading_x, currentItem ?: "${live.downloadedItems} / ${maxOf(live.totalItems, live.downloadedItems)}"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (live.totalItems > 0) {
                            val batchProgressState = com.comfort.app.ui.music.rememberGlidingFraction(
                                target = (live.downloadedItems.toFloat() / live.totalItems).coerceIn(0f, 1f),
                                key = live.id,
                                liveSmoothMs = 300,
                            )
                            LinearProgressIndicator(
                                progress = { batchProgressState.value },
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                SingleChoiceSegmentedButtonRow {
                    SegmentedButton(
                        selected = grid,
                        onClick = { grid = true; prefs.edit().putBoolean("grid", true).apply() },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                        icon = {},
                    ) { Icon(Icons.Outlined.GridView, contentDescription = stringResource(R.string.grid_view), modifier = Modifier.size(18.dp)) }
                    SegmentedButton(
                        selected = !grid,
                        onClick = { grid = false; prefs.edit().putBoolean("grid", false).apply() },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                        icon = {},
                    ) { Icon(Icons.Outlined.ViewAgenda, contentDescription = stringResource(R.string.list_view), modifier = Modifier.size(18.dp)) }
                }
            }
            val shown = items?.filterNot { it.uri.toString() in gone }
            // Picking files: how many, Select all, and what to do with them.
            androidx.compose.animation.AnimatedVisibility(
                visible = selecting && shown != null,
                enter = androidx.compose.animation.expandVertically() + androidx.compose.animation.fadeIn(),
                exit = androidx.compose.animation.shrinkVertically() + androidx.compose.animation.fadeOut(),
            ) {
                val all = shown.orEmpty()
                val picked = all.filter { it.uri.toString() in selected }
                val allPicked = all.isNotEmpty() && picked.size == all.size
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)) {
                        IconButton(onClick = { selected = emptySet() }) {
                            Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.cancel_selection))
                        }
                        Text(
                            stringResource(R.string.x_selected, picked.size),
                            style = MaterialTheme.typography.titleSmall.copy(fontFamily = HeaderFontFamily),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { selected = if (allPicked) emptySet() else all.map { it.uri.toString() }.toSet() }, shape = com.comfort.app.theme.ContinuousCapsuleShape) {
                            Text(stringResource(if (allPicked) R.string.deselect_all else R.string.select_all), maxLines = 1)
                        }
                        IconButton(onClick = {
                            val uris = picked.map { it.uri }
                            scope.launch { runCatching { com.comfort.app.ui.viewer.ShareUtils.shareMedia(context, uris, false) } }
                        }) {
                            Icon(Icons.Outlined.Share, contentDescription = stringResource(R.string.share))
                        }
                        IconButton(onClick = { requestDelete(picked) }) {
                            Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.delete_from_phone), tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            if (shown == null) {
                Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                // Grid to list and back: the one fades and settles in as the other fades out, the
                // sheet's height following.
                androidx.compose.animation.AnimatedContent(
                    targetState = grid,
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                    transitionSpec = {
                        (androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220, delayMillis = 60)) +
                            androidx.compose.animation.scaleIn(initialScale = 0.96f, animationSpec = androidx.compose.animation.core.tween(280, delayMillis = 60)))
                            .togetherWith(androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)))
                            .using(androidx.compose.animation.SizeTransform(clip = false))
                    },
                    contentAlignment = Alignment.TopCenter,
                    label = "batchGridOrList",
                ) { asGrid ->
                    if (asGrid) LazyVerticalGrid(
                        columns = GridCells.Adaptive(150.dp),
                        modifier = Modifier.fillMaxWidth().nestedScroll(keepSheet),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                    ) {
                        items(shown, key = { it.uri.toString() }) { item ->
                            GridTile(item, selecting = selecting, picked = item.uri.toString() in selected, onClick = { if (selecting) toggle(item) else open(item) }, onLongClick = { toggle(item) }, onDelete = { requestDelete(listOf(item)) }, modifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = BATCH_ITEM_OUT, placementSpec = BATCH_ITEM_MOVE))
                        }
                    } else LazyColumn(
                        modifier = Modifier.fillMaxWidth().nestedScroll(keepSheet),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                    ) {
                        items(shown, key = { it.uri.toString() }) { item ->
                            ListRow(item, selecting = selecting, picked = item.uri.toString() in selected, onClick = { if (selecting) toggle(item) else open(item) }, onLongClick = { toggle(item) }, onDelete = { requestDelete(listOf(item)) }, modifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = BATCH_ITEM_OUT, placementSpec = BATCH_ITEM_MOVE))
                        }
                    }
                }
            }
            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
    }
}

// A deleted item fading out, the rest moving up into its place.
private val BATCH_ITEM_OUT = androidx.compose.animation.core.tween<Float>(220)
private val BATCH_ITEM_MOVE = androidx.compose.animation.core.spring<androidx.compose.ui.unit.IntOffset>(
    dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
    stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
)

@Composable
private fun GridTile(item: BatchItem, selecting: Boolean, picked: Boolean, onClick: () -> Unit, onLongClick: () -> Unit, onDelete: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (picked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = if (picked) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).pickable(onClick, onLongClick),
    ) {
        Column {
            Box(Modifier.fillMaxWidth().height(120.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                Thumb(item, Modifier.fillMaxSize())
                Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f), modifier = Modifier.align(Alignment.TopStart).padding(6.dp)) {
                    Text("#${item.number}", style = MaterialTheme.typography.labelSmall.copy(fontFamily = HeaderFontFamily), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                }
                if (selecting) {
                    PickMark(picked, Modifier.align(Alignment.TopEnd).padding(8.dp))
                } else IconButton(onClick = onDelete, modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).size(36.dp)) {
                    Surface(shape = androidx.compose.foundation.shape.CircleShape, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f)) {
                        Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.delete_from_phone), tint = MaterialTheme.colorScheme.error, modifier = Modifier.padding(5.dp).size(18.dp))
                    }
                }
            }
            Column(Modifier.padding(10.dp)) {
                Text(item.shownName, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = HeaderFontFamily), fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(meta(item), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

@Composable
private fun ListRow(item: BatchItem, selecting: Boolean, picked: Boolean, onClick: () -> Unit, onLongClick: () -> Unit, onDelete: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (picked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = if (picked) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).pickable(onClick, onLongClick),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                Thumb(item, Modifier.fillMaxSize())
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("${item.number}. ${item.shownName}", style = MaterialTheme.typography.bodyMedium.copy(fontFamily = HeaderFontFamily), fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(meta(item), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            if (selecting) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { PickMark(picked) }
            } else IconButton(onClick = onDelete) {
                Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.delete_from_phone), tint = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** A tap, and a long press (which starts picking). */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun Modifier.pickable(onClick: () -> Unit, onLongClick: () -> Unit) =
    combinedClickable(onClick = onClick, onLongClick = onLongClick)

/** While picking: a filled check on a picked file, an empty ring on the others. */
@Composable
private fun PickMark(picked: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(24.dp)
            .clip(androidx.compose.foundation.shape.CircleShape)
            .background(if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface.copy(alpha = 0.7f))
            .then(
                if (picked) Modifier
                else Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f), androidx.compose.foundation.shape.CircleShape)
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (picked) Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun Thumb(item: BatchItem, modifier: Modifier) {
    val audio = item.mime?.startsWith("audio/") == true
    if (audio) {
        // A song: its own embedded cover (as the music player shows it), a note without one.
        var failed by remember(item.uri) { mutableStateOf(false) }
        Box(modifier, contentAlignment = Alignment.Center) {
            if (failed) Icon(Icons.Outlined.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            else coil.compose.AsyncImage(
                model = com.comfort.app.util.AudioCover(item.uri.toString(), null),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
    } else if (item.isSidecar) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Icon(
                when {
                    item.isLyrics -> Icons.Outlined.Lyrics
                    item.isSidecar -> Icons.Outlined.Subtitles
                    else -> Icons.Outlined.MusicNote
                },
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } else {
        Box(modifier) {
            coil.compose.AsyncImage(model = item.uri, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (item.mime?.startsWith("video/") == true) {
                Icon(Icons.Outlined.PlayCircle, contentDescription = null, tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.align(Alignment.Center).size(28.dp))
            }
        }
    }
}

@Composable
private fun meta(item: BatchItem): String {
    val context = LocalContext.current
    val kind = when {
        item.isLyrics -> stringResource(R.string.lyrics)
        item.isSidecar -> stringResource(R.string.subtitles)
        item.mime?.startsWith("video/") == true -> stringResource(R.string.video)
        item.mime?.startsWith("audio/") == true -> stringResource(R.string.song)
        else -> stringResource(R.string.picture)
    }
    return listOfNotNull(
        kind,
        item.durationMs?.takeIf { it > 0 }?.let { android.text.format.DateUtils.formatElapsedTime(it / 1000) },
        item.sizeBytes.takeIf { it > 0 }?.let { com.comfort.app.ui.main.formatFileSize(it) },
    ).joinToString(" · ")
}

/** The download's recorded files that are still on the phone, in its order, with their names,
 * types, sizes and lengths from MediaStore (or the file's own provider). */
private suspend fun loadItems(context: Context, download: DownloadEntity): List<BatchItem> {
    val dao = AppDatabase.getDatabase(context).downloadDao()
    val files = dao.savedFiles(download.id)
    val resolver = context.contentResolver
    return files.mapIndexedNotNull { i, f ->
        val uri = Uri.parse(f.uri)
        var name: String? = null
        var size = 0L
        var duration: Long? = null
        val present = runCatching {
            resolver.query(uri, null, null, null, null)?.use { c ->
                if (!c.moveToFirst()) return@use false
                c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = c.getString(it) }
                c.getColumnIndex(MediaStore.MediaColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { size = c.getLong(it) }
                c.getColumnIndex(MediaStore.MediaColumns.DURATION).takeIf { it >= 0 && !c.isNull(it) }?.let { duration = c.getLong(it) }
                true
            } ?: false
        }.getOrDefault(false)
        // Gone from the phone: not listed (the card says so, and offers it again).
        if (!present && com.comfort.app.util.MediaStoreHelper.reallyGone(context, uri)) return@mapIndexedNotNull null
        BatchItem(
            uri = uri,
            pageId = if (i == 0) download.id else "${download.id}#$i",
            number = i + 1,
            name = name ?: f.path ?: uri.lastPathSegment.orEmpty(),
            mime = runCatching { resolver.getType(uri) }.getOrNull(),
            sizeBytes = size,
            durationMs = duration,
        )
    }
}
