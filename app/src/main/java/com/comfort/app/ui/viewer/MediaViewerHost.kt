package com.comfort.app.ui.viewer

import androidx.compose.material.icons.outlined.Lock
import androidx.room.withTransaction
import com.comfort.app.ui.icons.outlined.LockOpen
import androidx.compose.ui.res.stringResource
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.comfort.app.R
import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import com.comfort.app.viewmodel.DownloadsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

/** What the viewer pages through, in this order, and the one it opens on. */
data class MediaViewerRequest(val downloads: List<DownloadEntity>, val startId: String)

/** Where the tapped thumbnail was on the screen (root/window coordinates), for the viewer to
 * grow out of as it opens. Set by the Library just before it opens the viewer; taken (once) by
 * MainScreen as the viewer comes up. */
object ViewerOrigin {
    /**
     * Where the tapped thumbnail was and how it looked: its corners (the list's arch: round top,
     * small bottom corners), and its picture with the part of it that showed ([pictureSrc], in the
     * picture's pixels), for the opening to start as an exact copy of it.
     */
    class Look(
        val rect: androidx.compose.ui.geometry.Rect,
        val topRadius: Float,
        val bottomRadius: Float,
        val picture: android.graphics.Bitmap?,
        val pictureSrc: android.graphics.RectF?,
        /** Where it's covered from, on the screen (the nav pill's top), when its bottom is under it. */
        val visibleBottom: Float = Float.POSITIVE_INFINITY,
    )

    private var id: String? = null
    private var look: Look? = null

    fun set(id: String, look: Look) {
        set(id, look.rect, look.topRadius, look.bottomRadius, look.picture, look.pictureSrc)
        this.look = this.look?.let { Look(it.rect, it.topRadius, it.bottomRadius, it.picture, it.pictureSrc, look.visibleBottom) }
    }

    fun set(
        id: String,
        rect: androidx.compose.ui.geometry.Rect,
        topRadius: Float = 0f,
        bottomRadius: Float = 0f,
        picture: android.graphics.Bitmap? = null,
        pictureSrc: android.graphics.RectF? = null,
    ) {
        this.id = id
        look = if (rect.width > 0f && rect.height > 0f) {
            val src = pictureSrc?.takeIf { picture != null && it.width() > 0f && it.height() > 0f }
            Look(rect, topRadius, bottomRadius, picture?.takeIf { src != null }, src)
        } else null
    }

    /** The item the viewer shows now (its pager's page): what it shrinks back into on close. */
    var viewingId by androidx.compose.runtime.mutableStateOf<String?>(null)

    /**
     * The card of the item the viewer shows is left empty, as in Samsung's Gallery (pulled down,
     * the picture isn't in two places): from the frame the viewer starts to grow over it until
     * the one it's gone in (MainScreen clears it with the viewer, see [closed]).
     */
    var cardHidden by androidx.compose.runtime.mutableStateOf(false)

    /** The floating nav pill, in the window: a picture growing out of a card behind it is cut to its shape. */
    var navPill: androidx.compose.ui.geometry.Rect? = null
    val hiddenCardId: String? get() = if (cardHidden) viewingId?.substringBefore('#') else null

    fun closed() {
        cardHidden = false
        viewingId = null
        stopVideos = false
    }

    /**
     * Closing, most of the way: the viewer's players stop (VideoPlayerItem), their decoders
     * released on the players' own threads while the close finishes. Released as the viewer went
     * away instead, each player's release held the main thread ~30 ms waiting for its decoder, a
     * 100 ms freeze just after the close (traced).
     */
    var stopVideos by androidx.compose.runtime.mutableStateOf(false)

    /** Finds an item's thumbnail on the screen (the Library's list or grid registers it), for the
     * viewer to shrink back into; null when it isn't on the screen. */
    var locator: ((String) -> Look?)? = null

    /** [locator] for a viewer item's id (a batch's files are "id#n": their download's card). */
    fun locate(viewerId: String): Look? = locator?.invoke(viewerId.substringBefore('#'))

    /** The same as [locator], for Home's Recently downloaded strip. Its own: the Library stays
     * composed behind Home, and the viewer went back into its card from Home. */
    var homeLocator: ((String) -> Look?)? = null

    fun locateOnHome(viewerId: String): Look? = homeLocator?.invoke(viewerId.substringBefore('#'))

    /** The thumbnail if it was this item's, and forgets it. */
    fun take(startId: String): Look? {
        val l = look.takeIf { id == startId || startId.startsWith("$id#") }
        id = null
        look = null
        return l
    }
}

/** Opens the media viewer (MainScreen hosts it over everything, nav bar included). */
val LocalOpenMediaViewer = staticCompositionLocalOf<(MediaViewerRequest) -> Unit> { {} }

/**
 * Photon Gallery's viewer (MediaViewerScreen) over Comfort's Library: each download's saved file as
 * one of Photon's GalleryItems, read from MediaStore; favourite, rename and delete through the
 * Library's own actions — a delete hides the item at once and the snackbar's Undo brings it back,
 * the same as in the Library (rememberUndoableDelete). A post with several files (a carousel) is
 * one page per file, with a filmstrip of them; favourite and rename act on the whole post, as they
 * do in the Library, and delete on the file shown (the whole post when it's the last one).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaViewerHost(
    request: MediaViewerRequest,
    viewModel: DownloadsViewModel,
    /** The Library's delete with Undo (MainScreen's rememberUndoableDelete): owned out there so
     * it outlives the viewer — deleting the viewer's last item closes it, and an Undo run in the
     * viewer's own scope was cancelled with it, committing the delete (from the phone too) with no
     * Undo ever shown. */
    requestDelete: (Set<String>) -> Unit,
    requestDeleteFromPhone: (Set<String>) -> Unit,
    onClose: () -> Unit,
    /** Swiped down and already slid away: closed at once. */
    onDismissed: () -> Unit = onClose,
    /** Where the viewer's picture is as it's pulled down (the host shrinks it from there). */
    dismissPose: ViewerDismissPose = remember { ViewerDismissPose() },
    /** Pulled down far enough: true if the host takes the close (back into the card). */
    onDismissInto: () -> Boolean = { false },
    /** When true, yield system back to the host's predictive-back vanish instead of pinch-card back. */
    usePageBack: Boolean = false,
    pictureCorners: (w: Float, h: Float) -> FloatArray? = { _, _ -> null },
    /** The ⋮ sheet's Re-download: opens the link's configure sheet. */
    onRedownload: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    // Into private (after the one-time note) or back out: the ⋮ menu's Move to private / Unhide.
    val movePrivate = com.comfort.app.ui.main.rememberMovePrivate(viewModel)
    // Live, so a favourite or a delete (and its Undo) shows here at once.
    val history by viewModel.historyFlow.collectAsStateWithLifecycle()
    val live = remember(history, request.downloads) {
        if (history.isEmpty()) request.downloads.associateBy { it.id }
        else history.associateBy { it.id }
    }
    // Reuse the resolved GalleryItem list when the Library hasn't changed since the last open
    // (within a short window): skips the 50–100 ms Room + MediaStore round-trip and avoids
    // double-composing the placeholder and then tearing it down for MediaViewerScreen.
    val cachedItems = remember(request) { ViewerItemsCache.get(request.downloads) }
    val resolved by produceState<List<GalleryItem>?>(cachedItems, request) {
        if (cachedItems != null) return@produceState
        val dao = com.comfort.app.data.AppDatabase.getDatabase(context).downloadDao()
        val tapped = request.downloads.firstOrNull { it.id == request.startId }
        val all = async(Dispatchers.IO) { galleryItemsFor(context, dao, request.downloads) }
        val quick = kotlinx.coroutines.withTimeoutOrNull(600) { all.await() }
        if (quick != null) {
            ViewerItemsCache.put(request.downloads, quick)
            value = quick
        } else {
            if (tapped != null) value = withContext(Dispatchers.IO) { galleryItemsFor(context, dao, listOf(tapped)) }
            val full = all.await()
            ViewerItemsCache.put(request.downloads, full)
            value = full
        }
    }

    // Back is MainScreen's (viewerBack): a predictive back, the viewer following the finger.

    // Files of a several-file post deleted here, one at a time: out of the pager at once.
    var goneFiles by remember { androidx.compose.runtime.mutableStateOf(emptySet<String>()) }
    // The one deleted just now, on its way out (the pages slide on from it first).
    var leavingFile by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    // The file is gone: its record, and the download's count and size follow; its card's
    // picture, if it was this file, becomes [next]'s. NonCancellable + transaction so closing
    // the viewer right after deleting from disk can't leave partial DB state.
    suspend fun forgetFile(item: GalleryItem, next: GalleryItem) = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
        ViewerItemsCache.invalidate()
        val id = downloadIdOf(item)
        val db = com.comfort.app.data.AppDatabase.getDatabase(context)
        val dao = db.downloadDao()
        val uri = item.uri.toString()
        db.withTransaction {
            dao.deleteSavedFile(id, uri)
            dao.decrementDownloadedItems(id, 1)
            if (item.size > 0) dao.addBytes(id, -item.size)
            val download = dao.getById(id)
            if (download?.thumbnailPath == uri || download?.mediaUri == uri) dao.setThumbnail(id, next.uri.toString())
        }
    }
    // Files Android only deletes with the user's OK (its own dialog).
    var awaitingOk by remember { androidx.compose.runtime.mutableStateOf<Pair<GalleryItem, GalleryItem>?>(null) }
    val consent = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val waiting = awaitingOk
        awaitingOk = null
        if (waiting != null && result.resultCode == android.app.Activity.RESULT_OK) {
            leavingFile = waiting.first.id
            scope.launch { forgetFile(waiting.first, waiting.second) }
        }
    }
    fun deleteFile(item: GalleryItem, next: GalleryItem, fromPhone: Boolean) {
        if (item.id in goneFiles || item.id == leavingFile) return
        scope.launch {
            if (!fromPhone) {
                leavingFile = item.id
                forgetFile(item, next)
                return@launch
            }
            val needsOk = withContext(Dispatchers.IO) {
                com.comfort.app.util.MediaStoreHelper.deleteSavedFiles(context, listOf(item.uri))
            }
            if (needsOk.isEmpty()) {
                leavingFile = item.id
                forgetFile(item, next)
                return@launch
            }
            val request = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                runCatching { android.provider.MediaStore.createDeleteRequest(context.contentResolver, needsOk) }.getOrNull()
            } else null
            if (request != null) {
                awaitingOk = item to next
                consent.launch(androidx.activity.result.IntentSenderRequest.Builder(request.intentSender).build())
            } else {
                android.widget.Toast.makeText(context, com.comfort.app.R.string.batch_item_not_deleted, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
    // As the Library's delete: asks first while "Ask before deleting from phone" is on (the same
    // two boxes), otherwise as "When you delete" says.
    var confirmingFile by remember { androidx.compose.runtime.mutableStateOf<Pair<GalleryItem, GalleryItem>?>(null) }
    confirmingFile?.let { (item, next) ->
        com.comfort.app.ui.main.DeleteFromPhoneDialog(
            onDismiss = { confirmingFile = null },
            onConfirm = { keepFiles, dontAsk ->
                confirmingFile = null
                if (dontAsk) {
                    if (keepFiles) com.comfort.app.data.LibrarySettings.setDeleteFromPhone(context, false)
                    else com.comfort.app.data.LibrarySettings.setAskBeforeDeletingFromPhone(context, false)
                }
                deleteFile(item, next, fromPhone = !keepFiles)
            },
        )
    }
    fun requestDeleteFile(item: GalleryItem, next: GalleryItem) {
        when {
            com.comfort.app.data.LibrarySettings.askBeforeDeletingFromPhone.value -> confirmingFile = item to next
            else -> deleteFile(item, next, fromPhone = com.comfort.app.data.LibrarySettings.deleteFromPhone.value)
        }
    }

    // Opaque only while the files are looked up: then the viewer's own backdrop, which fades as
    // it's pulled down so the page behind shows through.
    Box(modifier = Modifier.fillMaxSize().then(
        if (resolved == null) Modifier.background(MaterialTheme.colorScheme.surfaceContainerLowest) else Modifier
    )) {
        val all = resolved
        if (all == null) {
            // Comfort: the tapped item's Library thumbnail while its files are looked up (a moment),
            // where the viewer will show it, rather than an empty page flashing first.
            request.downloads.firstOrNull { it.id == request.startId }?.let { tapped ->
                val file = tapped.mediaUri ?: tapped.thumbnailPath
                if (file != null) {
                    // A video: its first frame, as its page will show it until it plays — not the
                    // Library thumbnail meanwhile, which for one with an embedded cover is the
                    // site's thumbnail (it flashed up first, reported).
                    val isVideo = remember(file) {
                        tapped.mediaUri?.let { runCatching { context.contentResolver.getType(android.net.Uri.parse(it)) }.getOrNull() }
                            ?.startsWith("video/") == true
                    }
                    coil.compose.AsyncImage(
                        model = remember(file) {
                            coil.request.ImageRequest.Builder(context).data(file)
                                // The page picks this up at once (see viewerOpeningKey).
                                .memoryCacheKey(viewerOpeningKey(file))
                                .apply {
                                    if (isVideo) setParameter(com.comfort.app.util.AppImageLoader.PARAM_VIDEO_FRAME, true, memoryCacheKey = "frame")
                                    else placeholderMemoryCacheKey(com.comfort.app.util.thumbnailCacheKey(tapped.id))
                                }
                                .build()
                        },
                        contentDescription = null,
                        contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        if (all != null) {
            val items = remember(all, live, goneFiles) { all.filter { downloadIdOf(it) in live && it.id !in goneFiles } }
            MediaViewerScreen(
                galleryItems = items,
                leavingFileId = leavingFile,
                onFileLeft = { id -> goneFiles = goneFiles + id; if (leavingFile == id) leavingFile = null },
                mediaId = request.startId,
                favoriteIds = remember(items, live) { items.filter { live[downloadIdOf(it)]?.isFavorite == true }.map { it.id }.toSet() },
                onToggleFavorite = { item -> live[downloadIdOf(item)]?.let { viewModel.setFavorite(it.id, !it.isFavorite) } },
                // As Settings › Library says: from the phone, or from the Library only.
                onDelete = { item ->
                    val id = downloadIdOf(item)
                    val others = items.filter { downloadIdOf(it) == id && it.id != item.id }
                    if (others.isNotEmpty()) {
                        // One of a post's several files: that one only (asked for), as the
                        // download's file list (LibrarySheet's bin) deletes one.
                        requestDeleteFile(item, others.first())
                    } else {
                        ViewerItemsCache.invalidate()
                        val ids = setOf(id)
                        if (com.comfort.app.data.LibrarySettings.deleteFromPhone.value) requestDeleteFromPhone(ids) else requestDelete(ids)
                    }
                },
                renameText = { item -> live[downloadIdOf(item)]?.title.orEmpty() },
                onRename = { item, name -> viewModel.renameDownload(downloadIdOf(item), name) },
                groupKey = ::downloadIdOf,
                startMuted = remember { !com.comfort.app.data.GalleryDlPreferences.isViewerSound(context) },
                onSoundSettingChange = { com.comfort.app.data.GalleryDlPreferences.setViewerSound(context, it) },
                extraMenuItems = { item, close ->
                    val download = live[downloadIdOf(item)] ?: return@MediaViewerScreen
                    ViewerMenuOption(ImageVector.vectorResource(R.drawable.ic_ms_open_in_new), stringResource(R.string.view_original_source_2), onClick = {
                        close()
                        com.comfort.app.util.ExternalLinks.open(context, download.url)
                    })
                    ViewerMenuOption(ImageVector.vectorResource(R.drawable.ic_ms_content_copy), stringResource(R.string.copy_post_link_2), onClick = {
                        close()
                        scope.launch {
                            clipboard.setClipEntry(androidx.compose.ui.platform.ClipEntry(ClipData.newPlainText(context.getString(R.string.post_link), com.comfort.app.data.LinkCleaner.cleanIfOn(context, download.url))))
                        }
                    })
                    // The whole download into private (or, a private one, back out), as its Library ⋮ menu.
                    ViewerMenuOption(
                        if (download.isPrivate) androidx.compose.material.icons.Icons.Outlined.LockOpen else androidx.compose.material.icons.Icons.Outlined.Lock,
                        stringResource(if (download.isPrivate) R.string.unhide else R.string.move_to_private),
                        onClick = {
                            close()
                            movePrivate(setOf(download.id), !download.isPrivate)
                        },
                    )
                },
                onRedownload = onRedownload?.let { open -> { item -> live[downloadIdOf(item)]?.let { open(it.url) } } },
                onBack = onClose,
                onDismissed = onDismissed,
                dismissPose = dismissPose,
                onDismissInto = onDismissInto,
                usePageBack = usePageBack,
                pictureCorners = pictureCorners,
            )
        }
    }
}

/** A page's download: the first file of a post has the download's id as its own, the rest
 * "<id>#<n>" (GalleryItem ids are the pager's keys, so each must be unique). */
private fun downloadIdOf(item: GalleryItem) = item.id.substringBefore('#')

/** The downloads' saved files as GalleryItems, in order, each post's files in the post's order:
 * the ones recorded as it saved them (SavedFile); for a download from before that, its files found
 * by name, in the order they arrived; else just the file its Library tile shows. Songs are left
 * out (the music player plays them), as are files deleted from the phone since. A few batched
 * queries for all of them: one query per file took ~3 s for a 100-item Library. */
private suspend fun galleryItemsFor(
    context: Context,
    dao: com.comfort.app.data.DownloadDao,
    downloads: List<DownloadEntity>,
): List<GalleryItem> {
    // Songs play in the music player (ui/music) and .cbz comics open in ComicReader, not here.
    val viewable = downloads.filter {
        it.status != DownloadStatus.DELETED && !it.isAudio && !com.comfort.app.ui.main.isCbzDownload(it)
    }
    val saved = viewable.map { it.id }.chunked(500).flatMap { dao.savedFiles(it) }.groupBy { it.downloadId }
    // Older carousels: their files' names, found in MediaStore all at once.
    val older = viewable.filter { (saved[it.id]?.size ?: 0) <= 1 && it.downloadedItems > 1 }
    val namesOf = older.associate { it.id to dao.downloadedFileNames(it.id) }
    val byName = filesByName(context, namesOf.values.flatten())
    val filesOf = viewable.associate { download ->
        val main = (download.mediaUri ?: download.thumbnailPath)?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        val recorded = saved[download.id].orEmpty().map { Uri.parse(it.uri) }
        val named = namesOf[download.id].orEmpty().mapNotNull { name ->
            byName[name] ?: if (name.endsWith(".webp", ignoreCase = true)) byName[name.dropLast(5) + ".jpg"] else null
        }
        download.id to when {
            recorded.size > 1 -> recorded
            named.size > 1 -> named
            else -> listOfNotNull(main)
        }
    }
    val details = mediaDetails(context, filesOf.values.flatten())
    return viewable.flatMap { download ->
        val files = filesOf[download.id].orEmpty()
        files.mapIndexedNotNull { index, uri ->
            val info = details[uri]
            // A carousel's file deleted from the phone since: left out.
            if (files.size > 1 && info == null) return@mapIndexedNotNull null
            val mime = info?.mime ?: runCatching { context.contentResolver.getType(uri) }.getOrNull()
            // Comic archives (.cbz) open in ComicReader, not the photo/video pager.
            if (com.comfort.app.data.ComicSites.isComicFile(info?.name ?: uri.lastPathSegment, mime)) return@mapIndexedNotNull null
            // A song among a download's files: the music player's, not a page; lyrics and
            // subtitles aren't pages either.
            if (files.size > 1 && (mime?.startsWith("audio/") == true || com.comfort.app.data.DeletedFiles.isSidecarName(info?.name))) return@mapIndexedNotNull null
            GalleryItem(
                id = if (index == 0) download.id else "${download.id}#$index",
                uri = uri,
                bucketName = info?.bucket.orEmpty(),
                dateAdded = download.dateAdded / 1000,
                size = info?.size?.takeIf { it > 0 } ?: download.totalBytes,
                name = info?.name ?: download.title,
                dateModified = info?.modified?.takeIf { it > 0 } ?: (download.dateAdded / 1000),
                path = info?.path.orEmpty(),
                isVideo = mime?.startsWith("video/") == true,
                durationMs = info?.duration?.takeIf { it > 0 },
            )
        }
    }
}

private class MediaDetails(
    val name: String?, val size: Long, val path: String?, val bucket: String?,
    val modified: Long, val mime: String?, val duration: Long,
)

/** MediaStore's details for these files, in one query per 500 (they're all rows of its Files
 * table, whichever collection their Uri names), plus direct metadata for Private Vault and SAF
 * document URIs so multi-file carousels in Private Vault or custom folders aren't dropped. */
private fun mediaDetails(context: Context, uris: List<Uri>): Map<Uri, MediaDetails> {
    val byId = uris.filter { it.authority == MediaStore.AUTHORITY }
        .mapNotNull { uri -> uri.lastPathSegment?.toLongOrNull()?.let { it to uri } }
        .groupBy({ it.first }, { it.second })
    val out = HashMap<Uri, MediaDetails>()
    byId.keys.chunked(500).forEach { ids ->
        runCatching {
            context.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(
                    MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
                    MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DURATION,
                ),
                "${MediaStore.MediaColumns._ID} IN (${ids.joinToString(",")})", null, null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val details = MediaDetails(
                        name = c.getString(1), size = c.getLong(2), path = c.getString(3), bucket = c.getString(4),
                        modified = c.getLong(5), mime = c.getString(6), duration = c.getLong(7),
                    )
                    byId[c.getLong(0)]?.forEach { out[it] = details }
                }
            }
        }
    }
    for (uri in uris) {
        if (uri in out || uri.authority == MediaStore.AUTHORITY) continue
        val privateFile = com.comfort.app.data.PrivateVault.fileFor(context, uri)
        if (privateFile != null) {
            if (!privateFile.isFile) continue
            val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            out[uri] = MediaDetails(
                name = privateFile.name,
                size = privateFile.length(),
                path = privateFile.absolutePath,
                bucket = null,
                modified = privateFile.lastModified() / 1000L,
                mime = mime,
                duration = 0L,
            )
            continue
        }
        // SAF document URIs (custom download folders) or other non-MediaStore content URIs.
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE),
                null, null, null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    val name = if (!c.isNull(0)) c.getString(0) else uri.lastPathSegment
                    val size = if (!c.isNull(1)) c.getLong(1) else 0L
                    val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
                    out[uri] = MediaDetails(
                        name = name,
                        size = size,
                        path = null,
                        bucket = null,
                        modified = 0L,
                        mime = mime,
                        duration = 0L,
                    )
                }
            }
        }
    }
    return out
}

/** The saved files with these display names, the newest of each name, in one query per 500. */
private fun filesByName(context: Context, names: List<String>): Map<String, Uri> {
    if (names.isEmpty()) return emptyMap()
    val webp = names.filter { it.endsWith(".webp", ignoreCase = true) }.map { it.dropLast(5) + ".jpg" }
    val wanted = (names + webp).distinct()
    val collection = MediaStore.Files.getContentUri("external")
    val out = HashMap<String, Uri>()
    wanted.chunked(500).forEach { chunk ->
        val placeholders = chunk.joinToString(",") { "?" }
        runCatching {
            context.contentResolver.query(
                collection, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.DISPLAY_NAME} IN ($placeholders)", chunk.toTypedArray(),
                "${MediaStore.MediaColumns._ID} ASC",
            )?.use { c ->
                // Ascending, so the newest of each name is the one left in the map.
                while (c.moveToNext()) out[c.getString(1)] = android.content.ContentUris.withAppendedId(collection, c.getLong(0))
            }
        }
    }
    return out
}

/**
 * The viewer pulled down, as in Samsung's Gallery: the picture follows the finger (down and
 * sideways), shrinking to 90 % over the first 48 dp, while the background and the bars fade over
 * the first 30 dp. Kept outside the viewer so the host, shrinking it back into its card, starts
 * from where the picture was let go.
 */
class ViewerDismissPose {
    val x = androidx.compose.animation.core.Animatable(0f)
    val y = androidx.compose.animation.core.Animatable(0f)
    /** Let go to close: the background and bars go the rest of the way (a quick flick left some). */
    val release = androidx.compose.animation.core.Animatable(0f)
    var closing by androidx.compose.runtime.mutableStateOf(false)

    /** The current page's picture's width / height (0 not known yet). */
    var contentAspect by androidx.compose.runtime.mutableFloatStateOf(0f)

    /**
     * Growing out of its card or shrinking back (the host's part): as pulled down, the picture
     * alone, the background and bars gone (1), coming in over the last part of the growth (0).
     */
    var hostFade by androidx.compose.runtime.mutableFloatStateOf(0f)

    /**
     * Pinched in with two fingers, as in Samsung's Gallery: the picture comes off as a card over the
     * page behind, following the fingers (sized, moved and turned with them). [pinchScale] its size
     * (1 the full viewer), [turn] in degrees about its centre, [panX]/[panY] where its centre went.
     */
    var pinchScale by androidx.compose.runtime.mutableFloatStateOf(1f)
    var turn by androidx.compose.runtime.mutableFloatStateOf(0f)
    var panX by androidx.compose.runtime.mutableFloatStateOf(0f)
    var panY by androidx.compose.runtime.mutableFloatStateOf(0f)
    /** Shrinking back into its card from a pinch: the host turns it (its outline with it), not the viewer. */
    var hostTurns by androidx.compose.runtime.mutableStateOf(false)
    /** True while MainScreen's outer grow/shrink clip is actively clipping the viewer; skips
     * redundant inner full-screen rounded-rect clips without changing a single pixel. */
    var hostShrinking by androidx.compose.runtime.mutableStateOf(false)
    /** True once the viewer's opening transition has settled and before closing begins; allows
     * off-screen neighbor pages and prefetches to stay idle during open/close animations. */
    var viewerSettled by androidx.compose.runtime.mutableStateOf(false)
    val pinched: Boolean get() = pinchScale < 1f || turn != 0f || panX != 0f || panY != 0f
    /** Springing back to the viewer after a pinch: how much of the way back it still has to go
     * (1 at the let-go, 0 there), or -1. The background, bars and square corners come back over
     * the whole of it; by the size alone they came back in its last few percent, nearly at once. */
    var pinchBack by androidx.compose.runtime.mutableFloatStateOf(-1f)

    private fun down() = y.value.coerceAtLeast(0f)
    private fun pinchPull() = ((1f - pinchScale) / 0.1f).coerceIn(0f, 1f).let { if (pinchBack >= 0f) minOf(it, pinchBack) else it }
    private fun pinchFade() = ((1f - pinchScale) / 0.05f).coerceIn(0f, 1f).let { if (pinchBack >= 0f) minOf(it, pinchBack) else it }
    private fun pull(density: Float) = maxOf((down() / (48f * density)).coerceIn(0f, 1f), pinchPull())
    fun scale(density: Float) = (1f - 0.1f * (down() / (48f * density)).coerceIn(0f, 1f)) * pinchScale
    /** Pulled down: how far the background and bars are gone (the finger's part only). */
    fun dragFade(density: Float) = maxOf((down() / (30f * density)).coerceIn(0f, 1f), release.value, pinchFade())
    fun fade(density: Float) = maxOf(dragFade(density), hostFade)
    /** The picture's corners, on the screen: Samsung's, 25 dp, growing with the shrink. */
    fun cornerPx(density: Float) = 25f * density * pull(density)

    /**
     * The visible part of the full-screen viewer (before the pull's scale): the screen, turning
     * into the picture's own fitted box as the background fades, so the picture itself is what's
     * rounded (rounding the page, a picture narrower or shorter than the screen kept square
     * corners).
     */
    /** The picture's own fitted rect, in the viewer's space ([w] by [h]). */
    fun contentRect(w: Float, h: Float): androidx.compose.ui.geometry.Rect {
        val a = contentAspect
        if (a <= 0f || w <= 0f || h <= 0f) return androidx.compose.ui.geometry.Rect(0f, 0f, w, h)
        return if (a > w / h) {
            val ch = w / a
            androidx.compose.ui.geometry.Rect(0f, (h - ch) / 2f, w, (h + ch) / 2f)
        } else {
            val cw = h * a
            androidx.compose.ui.geometry.Rect((w - cw) / 2f, 0f, (w + cw) / 2f, h)
        }
    }

    fun visibleRect(w: Float, h: Float, density: Float): androidx.compose.ui.geometry.Rect {
        val a = contentAspect
        if (a <= 0f || w <= 0f || h <= 0f) return androidx.compose.ui.geometry.Rect(0f, 0f, w, h)
        val c = contentRect(w, h)
        val f = fade(density)
        return androidx.compose.ui.geometry.Rect(c.left * f, c.top * f, w + (c.right - w) * f, h + (c.bottom - h) * f)
    }
    /** Where the full-screen viewer's top left is now, on the screen (scaled about its centre). */
    fun left(width: Float, density: Float) = width / 2f * (1f - scale(density)) + x.value + panX
    fun top(height: Float, density: Float) = height / 2f * (1f - scale(density)) + down() + panY
}

/** Short-lived in-memory cache of resolved [GalleryItem]s keyed by the Library download snapshot's
 * fingerprint, avoiding redundant Room + MediaStore queries on back-to-back opens. */
internal object ViewerItemsCache {
    private const val TTL_MS = 30_000L
    private var fingerprint: Long = 0L
    private var count: Int = -1
    private var storedAtMs: Long = 0L
    private var items: List<GalleryItem>? = null

    private fun fingerprintOf(downloads: List<DownloadEntity>): Long {
        var h = 1125899906842597L
        for (d in downloads) {
            h = 31L * h + d.id.hashCode()
            h = 31L * h + (d.mediaUri?.hashCode() ?: 0)
            h = 31L * h + (d.thumbnailPath?.hashCode() ?: 0)
            h = 31L * h + d.downloadedItems
            h = 31L * h + d.status.ordinal
            h = 31L * h + if (d.isAudio) 1 else 0
            h = 31L * h + d.title.hashCode()
            h = 31L * h + d.totalBytes.hashCode()
        }
        return h
    }

    @Synchronized
    fun get(downloads: List<DownloadEntity>): List<GalleryItem>? {
        val cached = items ?: return null
        if (android.os.SystemClock.elapsedRealtime() - storedAtMs > TTL_MS) {
            items = null
            return null
        }
        if (downloads.size != count || fingerprintOf(downloads) != fingerprint) return null
        return cached
    }

    @Synchronized
    fun put(downloads: List<DownloadEntity>, resolved: List<GalleryItem>) {
        fingerprint = fingerprintOf(downloads)
        count = downloads.size
        storedAtMs = android.os.SystemClock.elapsedRealtime()
        items = resolved
    }

    @Synchronized
    fun invalidate() {
        items = null
        count = -1
    }
}
