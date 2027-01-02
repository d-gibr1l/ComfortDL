/*
 * Ported from Photon Gallery (https://github.com/Bn5prS/Photon_Gallery), GPL-3.0, like Comfort.
 * Adapted for Comfort: package, imports and the pieces Photon's app provides that Comfort doesn't
 * (see the notes where they were changed).
 */
package com.comfort.app.ui.viewer

import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility

import androidx.compose.ui.res.stringResource
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import com.comfort.app.ui.icons.outlined.AvTimer
import com.comfort.app.ui.icons.outlined.Language
import com.comfort.app.ui.icons.outlined.Subtitles
import com.comfort.app.ui.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh

import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.detectVerticalDragGestures

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState

import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil.imageLoader
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onSizeChanged
import android.content.Intent
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.Text
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import kotlinx.coroutines.launch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.produceState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.res.vectorResource
import com.comfort.app.R
import androidx.compose.ui.graphics.vector.ImageVector

// Comfort: the items and what the buttons do come from the caller (MediaViewerHost) instead of
// Photon's GalleryViewModel; Photon's own defaults stand in for its settings (no forced max
// brightness, no blurred backdrop, no delete confirmation — Comfort's delete has Undo instead of
// a recycle bin). Photon's OCR search highlight, album copy/move, private vault and photo editor
// have no counterpart here and were left out; the ⋮ menu moved into the bottom toolbar.
@OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@androidx.compose.material3.ExperimentalMaterial3Api
@Composable
fun MediaViewerScreen(
    galleryItems: List<GalleryItem>,
    /** A file deleted on its own (one of a post's several): the pages slide on to the next of the
     * post and its preview closes up in the strip, then [onFileLeft] takes it out of the list. */
    leavingFileId: String? = null,
    onFileLeft: (String) -> Unit = {},
    mediaId: String,
    favoriteIds: Set<String>,
    onToggleFavorite: (GalleryItem) -> Unit,
    onDelete: (GalleryItem) -> Unit,
    /** The name the Rename dialog starts from, and what saving one does. */
    renameText: (GalleryItem) -> String,
    onRename: (GalleryItem, String) -> Unit,
    /** Which post an item belongs to: a post with several files gets a filmstrip of them. */
    groupKey: (GalleryItem) -> String = { it.id },
    /** Extra entries for the ⋮ menu (the post's link, ...); call close() when one is picked. */
    extraMenuItems: @Composable (item: GalleryItem, close: () -> Unit) -> Unit = { _, _ -> },
    useFullScreenGlobal: Boolean = false,
    /** Videos start muted (the ⋮ menu's "Play videos with sound" off). */
    startMuted: Boolean = true,
    /** The ⋮ menu's "Play videos with sound": remembered for next time by the caller. */
    onSoundSettingChange: (Boolean) -> Unit = {},
    /** The ⋮ sheet's Re-download: the item's download again, from the configure sheet. */
    onRedownload: ((GalleryItem) -> Unit)? = null,
    onBack: () -> Unit,
    /** A swipe down closed it: it has already slid away, so it goes at once (no back animation). */
    onDismissed: () -> Unit = onBack,
    dismissPose: ViewerDismissPose = remember { ViewerDismissPose() },
    /** Pulled down far enough: true if the host takes the close (shrinks it into its card). */
    onDismissInto: () -> Boolean = { false },
    /** When true, yield system back to the host's predictive-back vanish instead of pinch-card back. */
    usePageBack: Boolean = false,
    /**
     * Growing out of its card (or shrinking back): the picture's own top and bottom corner radii,
     * in this screen's space, for it to be rounded as the outline around it is; null otherwise.
     */
    pictureCorners: (w: Float, h: Float) -> FloatArray? = { _, _ -> null },
) {
    val context = LocalContext.current
    val activity = context as? android.app.Activity
    val window = activity?.window
    val insetsController = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, it.decorView) }

    val maxBrightnessEnabled = false
    val viewerBlurEffect = false

    // Overrides screen brightness to maximum in fullscreen and restores it when leaving
    androidx.compose.runtime.DisposableEffect(maxBrightnessEnabled) {
        if (maxBrightnessEnabled) {
            val layoutParams = window?.attributes
            if (layoutParams != null) {
                val originalBrightness = layoutParams.screenBrightness
                layoutParams.screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
                window.attributes = layoutParams

                onDispose {
                    val currentParams = window.attributes
                    if (currentParams != null) {
                        currentParams.screenBrightness = originalBrightness
                        window.attributes = currentParams
                    }
                }
            } else {
                onDispose {}
            }
        } else {
            onDispose {}
        }
    }

    // Ensure we don't crash if items is empty
    if (galleryItems.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLowest))
        LaunchedEffect(Unit) { onBack() }
        return
    }

    val initialPage = remember(mediaId) {
        // Its first file, or (that one deleted from the phone) the first of its files that's
        // left: a carousel's pages are "id", "id#1", "id#2"…, and with the first gone it opened
        // on the Library's first item instead (reported).
        val index = galleryItems.indexOfFirst { it.id == mediaId }
            .takeIf { it >= 0 } ?: galleryItems.indexOfFirst { it.id.startsWith("$mediaId#") }
        if (index >= 0) index else 0
    }

    val pagerState = rememberPagerState(
        initialPage = initialPage,
        pageCount = { galleryItems.size }
    )

    val itemsNow by androidx.compose.runtime.rememberUpdatedState(galleryItems)
    // Wait until the pager finishes settling before swapping ExoPlayer instances so teardown
    // and player creation never stall the settling frames. With visibilityThreshold = 2f on the
    // pager spring and initialAspectRatio passed to VideoPlayerItem, playback starts right away
    // once the page lands without choppy settling.
    var playingPage by remember { androidx.compose.runtime.mutableIntStateOf(pagerState.currentPage) }
    LaunchedEffect(Unit) {
        androidx.compose.runtime.snapshotFlow { pagerState.isScrollInProgress to pagerState.settledPage }
            .collect { (scrolling, settled) ->
                if (!scrolling) playingPage = settled
            }
    }
    // Native screen longest edge for 1x viewing; full Size.ORIGINAL is loaded on demand when
    // zooming in past 1.35x so multi-megapixel photos don't saturate mid-range GPUs during open/close.
    val displayMaxPx = remember(context) {
        val dm = context.resources.displayMetrics
        maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1080)
    }

    // Watched, not a key (a key rebuilt the viewer as the page changed mid-swipe).
    // Wait until the open animation settles before enqueuing neighbor image decodes so
    // background bitmap decoding doesn't compete with the zoom-in frames.
    LaunchedEffect(Unit) {
      androidx.compose.runtime.snapshotFlow { dismissPose.viewerSettled }.first { it }
      androidx.compose.runtime.snapshotFlow { pagerState.currentPage }.collect { cur ->
        val imageLoader = context.imageLoader
        for (offset in -2..2) {
            if (offset == 0) continue
            val prefetchItem = itemsNow.getOrNull(cur + offset) ?: continue
            if (prefetchItem.isVideo) continue
            val prefetchUri = prefetchItem.uri
            val req = coil.request.ImageRequest.Builder(context)
                .data(prefetchUri)
                .size(displayMaxPx)
                .memoryCacheKey("viewer-fit:$displayMaxPx:$prefetchUri")
                .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
                .diskCachePolicy(coil.request.CachePolicy.ENABLED)
                .build()
            imageLoader.enqueue(req)
        }
      }
    }

    // Delete: the page shrinks and fades away as it leaves (DeletedFiles.leaving: once the delete
    // is really going ahead, after any question or Android's own dialog), then the one that takes
    // its place fades in. Reduced motion: at once.
    val deleteReducedMotion = com.comfort.app.util.rememberIsReducedMotionEnabled()
    val pageShown = remember { androidx.compose.animation.core.Animatable(1f) }
    var leavingId by remember { mutableStateOf<String?>(null) }
    // Which way the pages were last gone through (1: on, -1: back), for where a delete goes next:
    // it went on to the right one even after swiping back through them (reported). Pages the
    // viewer moves itself on a delete don't count.
    var lastStep by remember { androidx.compose.runtime.mutableIntStateOf(1) }
    var deleteMoving by remember { mutableStateOf(false) }
    // Where the download being deleted was (its page), for the one before it.
    var leavingAt by remember { androidx.compose.runtime.mutableIntStateOf(-1) }
    // The page a delete moves to in one step (the collector below may only see it after the flags
    // are down).
    var deleteMovedTo by remember { androidx.compose.runtime.mutableIntStateOf(-1) }
    LaunchedEffect(pagerState) {
        var prevPage = pagerState.currentPage
        var prevId = galleryItems.getOrNull(prevPage)?.id
        androidx.compose.runtime.snapshotFlow { pagerState.currentPage to itemsNow.getOrNull(pagerState.currentPage)?.id }
            .collect { (page, id) ->
                if (page == deleteMovedTo) {
                    deleteMovedTo = -1
                } else if (id != prevId && page != prevPage && !deleteMoving && leavingId == null) {
                    lastStep = if (page > prevPage) 1 else -1
                }
                prevPage = page
                prevId = id
            }
    }
    val leavingDownloads by com.comfort.app.data.DeletedFiles.leaving.collectAsState()
    LaunchedEffect(leavingDownloads) {
        if (deleteReducedMotion) return@LaunchedEffect
        val current = itemsNow.getOrNull(pagerState.currentPage) ?: return@LaunchedEffect
        if (groupKey(current) !in leavingDownloads || leavingId == current.id) return@LaunchedEffect
        leavingId = current.id
        leavingAt = pagerState.currentPage
        pageShown.animateTo(0f, androidx.compose.animation.core.tween(110, easing = androidx.compose.animation.core.FastOutLinearInEasing))
    }
    LaunchedEffect(galleryItems) {
        val gone = leavingId ?: return@LaunchedEffect
        if (galleryItems.any { it.id == gone }) return@LaunchedEffect
        // Swiping back: the one before it, not the one that moved into its place.
        val page = pagerState.currentPage
        if (lastStep < 0 && leavingAt > 0 && page == leavingAt) {
            deleteMovedTo = page - 1
            pagerState.requestScrollToPage(page - 1)
        }
        leavingId = null
        pageShown.snapTo(0f)
        pageShown.animateTo(1f, androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.LinearOutSlowInEasing))
    }
    // Not gone after all (Undo before the list dropped it): shown again.
    LaunchedEffect(leavingDownloads, galleryItems) {
        val id = leavingId ?: return@LaunchedEffect
        val item = galleryItems.firstOrNull { it.id == id } ?: return@LaunchedEffect
        if (groupKey(item) in leavingDownloads) return@LaunchedEffect
        leavingId = null
        pageShown.animateTo(1f, androidx.compose.animation.core.tween(220))
    }

    // One file of a post deleted: slid away from (to the next of the post, or the one before if it
    // was the last), its preview closing up in the strip, before it leaves the list; leaving it
    // straight away snapped the next one in.
    val fileLeaving = remember { androidx.compose.animation.core.Animatable(0f) }
    // The file [fileLeaving] is for: the strip's preview closes up only once its own run has
    // started (left at 1 from the one before, the next preview vanished for a frame: recorded).
    var fileLeavingFor by remember { mutableStateOf<String?>(null) }
    val latestOnFileLeft by androidx.compose.runtime.rememberUpdatedState(onFileLeft)
    LaunchedEffect(leavingFileId) {
        val id = leavingFileId ?: return@LaunchedEffect
        var reportedLeft = false
        try {
            fileLeaving.snapTo(0f)
            fileLeavingFor = id
            val items = itemsNow
            val at = items.indexOfFirst { it.id == id }
            if (at >= 0 && !deleteReducedMotion) {
                val post = groupKey(items[at])
                // The way the pages were last gone through first, the other way if that's the post's end.
                val ahead = at + lastStep
                val behind = at - lastStep
                val to = when {
                    items.getOrNull(ahead)?.let(groupKey) == post -> ahead
                    items.getOrNull(behind)?.let(groupKey) == post -> behind
                    else -> -1
                }
                if (to >= 0 && pagerState.currentPage == at) {
                    deleteMoving = true
                    try {
                        pagerState.animateScrollToPage(to, animationSpec = androidx.compose.animation.core.tween(340, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                    } finally { deleteMoving = false }
                }
                fileLeaving.animateTo(1f, androidx.compose.animation.core.tween(240, easing = androidx.compose.animation.core.FastOutSlowInEasing))
            }
            val page = pagerState.currentPage
            reportedLeft = true
            latestOnFileLeft(id)
            // The pages after it move back one: the pager too, in the same frame the list changes.
            // Left to follow by its key, for a frame it was a page on (drawn as the next one,
            // smaller and darker: recorded).
            val gone = itemsNow.indexOfFirst { it.id == id }
            if (gone in 0 until page) pagerState.requestScrollToPage(page - 1, pagerState.currentPageOffsetFraction)
        } finally {
            // If a rapid second delete cancels this animation, still remove [id] so it never
            // stays behind as a ghost page that could be deleted a second time.
            if (!reportedLeft) latestOnFileLeft(id)
        }
    }

    // Swiping, the viewer is rebuilt only where it must be: each rebuild of it rebuilt the pages
    // either side too (10-15 ms, over a 120 Hz frame), and a swipe set off about five (its start
    // and end, the page changing half way, a picture's shape coming in: traced). What follows the
    // page goes by [shownPage], the page settled on, changing once the swipe's over; the counter
    // follows the page under the finger on its own.
    val shownPage = pagerState.settledPage
    val currentItem = galleryItems.getOrNull(shownPage)
    // What closing shrinks back into (MainScreen): the item on the screen now, not the one tapped.
    LaunchedEffect(currentItem?.id) { ViewerOrigin.viewingId = currentItem?.id }

    var isLocalFileMissing by remember(currentItem) { mutableStateOf(false) }
    LaunchedEffect(currentItem) {
        if (currentItem != null) {
            isLocalFileMissing = withContext(Dispatchers.IO) {
                currentItem.path.isNotBlank() && !java.io.File(currentItem.path).exists()
            }
        }
    }

    val resolvedCurrentUri by produceState<Uri?>(initialValue = currentItem?.uri, key1 = currentItem) {
        val uri = currentItem?.uri
        value = uri
    }

    var activeHighlight by remember { mutableStateOf<String?>(null) }
    var highlightRects by remember { mutableStateOf<List<android.graphics.Rect>>(emptyList()) }
    var highlightImageSize by remember { mutableStateOf<androidx.compose.ui.geometry.Size?>(null) }
    var highlightOverlayVisible by remember { mutableStateOf(false) }

    val coroutineScope = rememberCoroutineScope()
    val screenWidth = context.resources.displayMetrics.widthPixels.toFloat()
    val screenHeight = context.resources.displayMetrics.heightPixels.toFloat()

    var showUi by remember { mutableStateOf(true) }

    // Comfort: videos' sound is one setting for the whole viewer (muted to start unless Settings'
    // "Play videos with sound" is on — Photon's "Autoplay with sound"),
    // so it carries over from video to video; volume up unmutes (see the key handler below).
    var videosMuted by remember { mutableStateOf(startMuted) }
    // The saved setting itself, as the video settings sheet shows it: not the sound of the moment
    // (a video unmuted by hand showed the setting as turned on, though it wasn't).
    var soundSetting by remember { mutableStateOf(!startMuted) }
    // Whether the video on screen is playing (reported by its VideoPlayerItem).
    var currentVideoPlaying by remember { mutableStateOf(true) }

    // Comfort: the controls hide by themselves only until they're tapped back — then they stay
    // until tapped away (showControlsByTap).
    var autoHide by remember { mutableStateOf(true) }
    fun showControlsByTap() {
        showUi = true
        autoHide = false
    }

    // Auto hide UI after 6 seconds of inactivity (e.g., no swiping/page change). Comfort: 6 s, not
    // Photon's 4, and never while the video on screen is paused, so its controls stay at hand.
    val pausedVideo = currentItem?.isVideo == true && !currentVideoPlaying

    // Comfort: volume up unmutes, as in most galleries; the key isn't consumed, so it still turns
    // the volume up. Through KeySink: the viewer taking focus itself scrolled the Library when it
    // went.
    com.comfort.app.ui.main.KeySink.Keys { event ->
        if (event.key == androidx.compose.ui.input.key.Key.VolumeUp &&
            event.type == androidx.compose.ui.input.key.KeyEventType.KeyDown
        ) {
            videosMuted = false
        }
        false
    }

    var currentScale by remember { mutableStateOf(1f) }
    // A pinch's let-go (back to the viewer, or away): a new pinch takes over from it.
    var pinchJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    var showRenameDialog by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    // The item the ⋮ menu was opened for (see tappedItem).
    var menuFor by remember { mutableStateOf<GalleryItem?>(null) }
    // The ⋮ sheet's Settings and Details (videos).
    var videoSettingsOpen by remember { mutableStateOf(false) }
    var videoDetailsOpen by remember { mutableStateOf(false) }
    // Comfort: the tracks of the video on screen (with its page, so a page swiped away doesn't
    // leave its tracks behind), and which picker of the ⋮ menu is open.
    var pageTracks by remember { mutableStateOf<Pair<String, VideoTracks?>?>(null) }
    var trackPicker by remember { mutableStateOf<Int?>(null) }
    // Comfort: how much later (or earlier) the video on screen shows its subtitles: each video's
    // own, remembered (SubtitleOffsets), so it is still set when the video is opened again.
    val offsetContext = androidx.compose.ui.platform.LocalContext.current
    val offsetUri = currentItem?.takeIf { it.isVideo }?.uri
    var subtitleOffsetMs by remember(offsetUri) {
        mutableStateOf(offsetUri?.let { SubtitleOffsets.get(offsetContext, it) } ?: 0L)
    }
    // Comfort: adjusting it (⋮ › Subtitle timing), as the music player's lyrics timing: the steps
    // in the video's controls card, Cancel | Done in the toolbar's place. Cancel puts back what it
    // was when that began; another video swiped to ends it, kept.
    var subtitleTiming by remember { mutableStateOf(false) }
    var timingStart by remember { mutableStateOf(0L) }
    LaunchedEffect(offsetUri) { subtitleTiming = false }
    val setSubtitleOffset: (Long) -> Unit = { offset ->
        subtitleOffsetMs = offset
        offsetUri?.let { SubtitleOffsets.set(offsetContext, it, offset) }
    }
    val cancelSubtitleTiming = {
        setSubtitleOffset(timingStart)
        subtitleTiming = false
    }
    androidx.activity.compose.BackHandler(enabled = subtitleTiming) { cancelSubtitleTiming() }
    // The timing pieces are the music player's, in this screen's light or dark.
    val timingLight = MaterialTheme.colorScheme.surfaceContainerHigh.luminance() > 0.5f

    androidx.compose.runtime.DisposableEffect(useFullScreenGlobal) {
        if (window != null && insetsController != null) {
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)

            if (useFullScreenGlobal) {
                // Global full screen mode is enabled -> hide system bars
                insetsController.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                insetsController.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                // Global full screen mode is disabled -> show system bars
                insetsController.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            }
        }

        onDispose {
            // Restore to the global state when leaving DetailScreen
            if (window != null && insetsController != null) {
                if (!useFullScreenGlobal) {
                    insetsController.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                } else {
                    insetsController.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                    insetsController.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }
        }
    }

    // Comfort: the ⋮ menu's track pickers.
    pageTracks?.takeIf { it.first == currentItem?.id }?.second?.let { tracks ->
        trackPicker?.let { type ->
            TrackPickerDialog(
                tracks = tracks,
                subtitles = type == androidx.media3.common.C.TRACK_TYPE_TEXT,
                onDismiss = { trackPicker = null },
            )
        }
    }
    if (showRenameDialog && currentItem != null) {
        var renameValue by remember(currentItem) { mutableStateOf(renameText(currentItem)) }
        com.comfort.app.theme.SoftActionDialog(
            onDismissRequest = { showRenameDialog = false },
            title = stringResource(R.string.rename),
            icon = androidx.compose.material.icons.Icons.Outlined.Edit,
            dismissLabel = stringResource(R.string.action_cancel),
            confirmLabel = stringResource(R.string.action_save),
            confirmEnabled = renameValue.isNotBlank(),
            onConfirm = {
                val trimmed = renameValue.trim()
                if (trimmed.isNotEmpty() && trimmed != renameText(currentItem)) {
                    onRename(currentItem, trimmed)
                }
                showRenameDialog = false
            },
        ) {
            androidx.compose.material3.OutlinedTextField(
                value = renameValue,
                onValueChange = { renameValue = it },
                label = { androidx.compose.material3.Text(stringResource(R.string.command_template_name)) },
                singleLine = true,
                shape = androidx.compose.material3.MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    var showInfoCard by remember { mutableStateOf(false) }
    var infoCardClosing by remember { mutableStateOf(false) }
    // Only the page where the sheet was opened slides up; every item swiped to while it is open
    // renders already fully open without re-running the open animation.
    val infoOpenedOnPage = remember(showInfoCard) {
        if (showInfoCard) androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { pagerState.currentPage } else -1
    }
    // Not while one of the controls' sheets is open: the ⋮ menu is part of the toolbar, and went
    // away with it when the controls hid by themselves.
    val sheetOpen = showMoreMenu || videoSettingsOpen || videoDetailsOpen || showInfoCard

    // A card let go of (by a pinch, or a back swipe): away into its thumbnail on the
    // page behind, or shrinking away where it is when that's not on the screen.
    suspend fun cardAway() {
        if (onDismissInto()) {
            dismissPose.closing = true
            return
        }
        ViewerOrigin.stopVideos = true
        dismissPose.closing = true
        androidx.compose.animation.core.animate(dismissPose.pinchScale, 0f, animationSpec = androidx.compose.animation.core.tween(180, easing = androidx.compose.animation.core.FastOutLinearInEasing)) { v, _ -> dismissPose.pinchScale = v }
        onDismissed()
    }
    // Or back to the viewer, the background and corners coming back over the whole way.
    suspend fun cardBack() = kotlinx.coroutines.coroutineScope {
        val spec = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
        launch { androidx.compose.animation.core.animate(dismissPose.turn, 0f, animationSpec = spec) { v, _ -> dismissPose.turn = v } }
        launch { androidx.compose.animation.core.animate(dismissPose.panX, 0f, animationSpec = spec) { v, _ -> dismissPose.panX = v } }
        launch { androidx.compose.animation.core.animate(dismissPose.panY, 0f, animationSpec = spec) { v, _ -> dismissPose.panY = v } }
        val from = dismissPose.pinchScale
        dismissPose.pinchBack = 1f
        try {
            androidx.compose.animation.core.animate(from, 1f, animationSpec = spec) { v, _ ->
                dismissPose.pinchScale = v
                dismissPose.pinchBack = if (from >= 1f) 0f else ((1f - v) / (1f - from)).coerceIn(0f, 1f)
            }
        } finally {
            dismissPose.pinchBack = -1f
        }
    }
    // A back swipe looks as a pinch does (videos asked for first, then every kind) (asked for, from a recording of one): the
    // background and controls go, and the video comes off as a card that shrinks in the middle as the
    // swipe goes (not following the finger: asked for); let go, it goes into its thumbnail, or back if the swipe is called
    // off. Before, the whole page (black background and controls) slid and shrank as a page does.
    // Registered after MainScreen's own back for the viewer, so it's asked first. Kept enabled
    // while sheets are open/tearing down: modal sheets have their own Dialog back dispatcher and
    // the inline ViewerSheet is registered after this in composition, so keeping this enabled
    // prevents a rapid second back swipe during sheet teardown from falling through to MainScreen's
    // viewerBack or racing with sheetOpen toggling back to false.
    androidx.activity.compose.PredictiveBackHandler(
        enabled = !usePageBack && currentItem != null && !subtitleTiming && trackPicker == null &&
            currentScale <= 1.05f && !dismissPose.closing,
    ) { progress ->
        pinchJob?.cancel()
        showInfoCard = false
        infoCardClosing = false
        try {
            progress.collect { e -> dismissPose.pinchScale = 1f - BACK_CARD_SHRINK * e.progress }
            pinchJob = coroutineScope.launch { cardAway() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            pinchJob = coroutineScope.launch { cardBack() }
        }
    }
    // Pulled down (or going back into its card): the picture alone, the controls hidden for it.
    // Pulled down or going back into its card by a drag: the video's controls go (not as it
    // grows or shrinks from Back: they fade with it there, composed already).
    val screenDensity = androidx.compose.ui.platform.LocalDensity.current.density
    val draggedDown by remember { androidx.compose.runtime.derivedStateOf { dismissPose.y.value > 0f || dismissPose.closing || dismissPose.pinched } }
    val pulledDown by remember { androidx.compose.runtime.derivedStateOf { dismissPose.y.value > 0f || dismissPose.closing || dismissPose.pinched || dismissPose.hostFade > 0.5f } }
    // Each page's picture's shape (width / height), once loaded: the current one's is what's
    // rounded as it's pulled down.
    val pageAspects = remember { androidx.compose.runtime.mutableStateMapOf<String, Float>() }
    // Only this page's: read straight from the map, any picture's shape coming in rebuilt the viewer.
    val currentAspect by remember {
        androidx.compose.runtime.derivedStateOf {
            galleryItems.getOrNull(pagerState.settledPage)?.id?.let { pageAspects[it] } ?: 0f
        }
    }
    // (Not cleared while unknown: the host starts it from the card's own picture's shape.)
    LaunchedEffect(currentAspect) { if (currentAspect > 0f) dismissPose.contentAspect = currentAspect }
    // Not while it's pulled down either: hiding the system bars then moved the page behind it
    // (the status bar's height) under the picture, and back again once it closed.
    LaunchedEffect(showUi, autoHide, pausedVideo, sheetOpen, pulledDown) {
        if (showUi && autoHide && !pausedVideo && !sheetOpen && !subtitleTiming && !pulledDown) {
            // Counted again from each swipe and page; watched here, not as keys (read by the
            // viewer, they rebuilt it as a swipe started and ended).
            androidx.compose.runtime.snapshotFlow { pagerState.isScrollInProgress to pagerState.currentPage }
                .collectLatest {
                    kotlinx.coroutines.delay(6000)
                    showUi = false
                }
        }
    }
    // Comfort: pre-index every multi-item carousel once per galleryItems change (hoisted outside
    // AnimatedVisibility so toggling the HUD doesn't rebuild the index across the whole library).
    val filmstripGroups = remember(galleryItems) {
        val map = HashMap<String, Triple<String, Int, List<GalleryItem>>>()
        var i = 0
        while (i < galleryItems.size) {
            val key = groupKey(galleryItems[i])
            var j = i + 1
            while (j < galleryItems.size && groupKey(galleryItems[j]) == key) j++
            if (j - i > 1) {
                map[key] = Triple(key, i, galleryItems.subList(i, j))
            }
            i = j
        }
        map
    }

    // ── Swipe-to-dismiss state ─────────────────────────────────────────────
    // Vertical drag offset (px). When the user drags the image downward at
    // 1× zoom, this translates the pager and fades the black scrim.
    val dismissOffsetY = dismissPose.y
    val dismissOffsetX = dismissPose.x
    // Comfort: only a drag down closes the viewer (a drag up opens the info sheet). Pulled down,
    // as in Samsung's Gallery: the background and the bars fade out over the first 30 dp (the
    // page behind showing), the picture shrinks to 90 % and follows the finger.

    // Comfort: with the controls hidden, the bands above and below the picture go black and the
    // system bars hide, as in other galleries; they come back with the controls.
    val backdrop by androidx.compose.animation.animateColorAsState(
        if (showUi) MaterialTheme.colorScheme.surfaceContainerLowest else Color.Black,
        animationSpec = androidx.compose.animation.core.tween(250),
        label = "viewerBackdrop",
    )
    LaunchedEffect(showUi) {
        if (window != null && insetsController != null) {
            if (showUi) {
                insetsController.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            } else {
                insetsController.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                insetsController.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            }
        }
    }
    // The backdrop (and the blurred picture behind it) stays as the viewer is pulled down.
    val bgAlpha = 1f

    val viewerHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            // Pinched in at its normal size: the picture comes off as a card, following both
            // fingers (Samsung's Gallery). Read here, outside the card's own layer below, so the
            // fingers are where they are on the screen; first (the Initial pass), so once it's a
            // pinch-in the page's zoom, the pager and the pull-down don't take it too.
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    var pinchCloseTicked = false
                    var taking = false
                    var pinchedIn = 1f
                    var lastZoom = 1f
                    while (true) {
                        val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        val pressed = event.changes.count { it.pressed }
                        if (pressed == 0) break
                        if (!taking) {
                            if (pressed < 2) continue
                            // Not with a pull-down under way: the fingers' midpoint moves as
                            // they close, and the pull-down caught that first (one finger is
                            // enough for it), so the pinch was refused, or taken late and only a
                            // little of it shown (let go at 87 %, it sprang back). It takes over
                            // from the pull-down, which eases back.
                            if (currentScale > 1.05f || dismissPose.closing || sheetOpen) continue
                            pinchedIn *= event.calculateZoom()
                            // Spread first: the page's own zoom has it.
                            if (pinchedIn > 1.08f) break
                            if (pinchedIn > 0.94f) continue
                            taking = true
                            pinchJob?.cancel()
                            // From where the fingers are now, not where it was taken.
                            dismissPose.pinchScale = pinchedIn.coerceIn(0.12f, 1f)
                            event.changes.forEach { it.consume() }
                            continue
                        }
                        // A finger put down or lifted: the midpoint jumps (to the one finger
                        // left), and the card jumped half the fingers' distance with it.
                        if (event.changes.any { it.pressed != it.previousPressed }) {
                            event.changes.forEach { it.consume() }
                            continue
                        }
                        val zoom = event.calculateZoom()
                        lastZoom = zoom
                        val turnBy = event.calculateRotation()
                        val pan = event.calculatePan()
                        val c = event.calculateCentroid(useCurrent = false)
                        val k = dismissPose.pinchScale
                        val k2 = (k * zoom).coerceIn(0.12f, 1f)
                        val z = k2 / k
                        // About the fingers: the point under them stays under them.
                        val rad = Math.toRadians(turnBy.toDouble())
                        val cos = kotlin.math.cos(rad).toFloat()
                        val sin = kotlin.math.sin(rad).toFloat()
                        val ox = size.width / 2f + dismissPose.panX - c.x
                        val oy = size.height / 2f + dismissPose.panY - c.y
                        dismissPose.panX = c.x - size.width / 2f + z * (ox * cos - oy * sin) + pan.x
                        dismissPose.panY = c.y - size.height / 2f + z * (ox * sin + oy * cos) + pan.y
                        dismissPose.pinchScale = k2
                        if (!pinchCloseTicked && k2 < 0.8f) {
                            pinchCloseTicked = true
                            viewerHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.GestureThresholdActivate)
                        } else if (pinchCloseTicked && k2 >= 0.85f) {
                            pinchCloseTicked = false
                        }
                        dismissPose.turn += turnBy
                        event.changes.forEach { it.consume() }
                    }
                    if (taking) {
                        // Let go small (or still pinching in): back into its card; near full size
                        // (or spreading again): back to the viewer.
                        val close = dismissPose.pinchScale < 0.8f || (dismissPose.pinchScale < 0.92f && lastZoom < 0.99f)
                        pinchJob = coroutineScope.launch { if (close) cardAway() else cardBack() }
                    }
                }
            }
            .graphicsLayer {
                if (dismissOffsetY.value <= 0f && !dismissPose.closing && !dismissPose.pinched) return@graphicsLayer
                translationX = dismissOffsetX.value + dismissPose.panX
                translationY = dismissOffsetY.value.coerceAtLeast(0f) + dismissPose.panY
                // Turned by the fingers; going back into its card, the host turns it instead.
                rotationZ = if (dismissPose.hostTurns) 0f else dismissPose.turn
                val k = dismissPose.scale(density)
                scaleX = k
                scaleY = k
                // The picture itself rounded (Samsung's corners), in this layer's own space.
                // Skip this clip once MainScreen's outer shrink clip takes over (it's strictly
                // inside visibleRect, so clipping twice only wastes GPU passes).
                if (!dismissPose.hostShrinking) {
                    val visible = dismissPose.visibleRect(size.width, size.height, density)
                    val r = androidx.compose.ui.geometry.CornerRadius(dismissPose.cornerPx(density) / k)
                    shape = object : androidx.compose.ui.graphics.Shape {
                        override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection, density: androidx.compose.ui.unit.Density) =
                            androidx.compose.ui.graphics.Outline.Rounded(androidx.compose.ui.geometry.RoundRect(visible, r))
                    }
                    clip = true
                } else {
                    clip = false
                }
            }
            // Gone as it's pulled down: only the picture goes with the finger.
            .drawBehind { drawRect(backdrop, alpha = backdrop.alpha * (1f - dismissPose.fade(density))) },
        contentAlignment = Alignment.Center
    ) {
        if (viewerBlurEffect && currentItem != null) {
            val blurRequest = remember(currentItem.uri) {
                ImageRequest.Builder(context)
                    .data(currentItem.uri)
                    .size(300, 300)
                    .memoryCachePolicy(CachePolicy.ENABLED)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .build()
            }
            Box(modifier = Modifier.fillMaxSize()) {
                AsyncImage(
                    model = blurRequest,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .blur(20.dp, edgeTreatment = BlurredEdgeTreatment.Unbounded)
                        .alpha(0.4f * bgAlpha)
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f * bgAlpha))
                )
            }
        }

        // Build adjacent pages only after the opening animation settles (and drop them once
        // closing starts) so opening a photo next to a video doesn't spin up a neighbor ExoPlayer
        // on the main thread during open, and closing doesn't tear down 3 pages on the landing frame.
        var neighborsReady by remember { mutableStateOf(false) }
        // Keep chrome mounted on open so controls fade in right on schedule during the end of the
        // zoom, and unmount it during close once already invisible to avoid end-of-close teardown jank.
        var chromeMounted by remember { mutableStateOf(true) }
        LaunchedEffect(Unit) {
            androidx.compose.runtime.snapshotFlow { dismissPose.viewerSettled && !dismissPose.closing }
                .collectLatest { ready ->
                    if (ready) {
                        chromeMounted = true
                        kotlinx.coroutines.delay(100)
                        neighborsReady = true
                    } else {
                        neighborsReady = false
                    }
                }
        }
        LaunchedEffect(Unit) {
            androidx.compose.runtime.snapshotFlow { dismissPose.hostShrinking && dismissPose.hostFade >= 0.999f }
                .collect { hiddenDuringClose ->
                    if (hiddenDuringClose) chromeMounted = false
                }
        }

        val pagerFling = PagerDefaults.flingBehavior(
            state = pagerState,
            snapAnimationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = 280f,
                visibilityThreshold = 2f,
            ),
        )

        HorizontalPager(
            state = pagerState,
            flingBehavior = pagerFling,
            // A gap between items while swiping, like Samsung's Gallery, so one ends visibly
            // before the next begins.
            pageSpacing = 16.dp,
            // The pages either side built ahead once settled, while nothing moves: built as a
            // swipe brought one in, it took 5-15 ms (a video's player 10 more) of the swipe's
            // first frames (traced).
            beyondViewportPageCount = if (neighborsReady) 1 else 0,
            userScrollEnabled = currentScale <= 1.05f && dismissOffsetY.value == 0f,
            modifier = Modifier
                .fillMaxSize()
                // Up, only the page follows (a little: it opens the info sheet); down, the whole
                // viewer does (the root Box's layer).
                .graphicsLayer {
                    translationY = dismissOffsetY.value.coerceAtMost(0f)
                    // Growing: the picture rounded as the outline is. That outline widens to the
                    // whole screen as the bars come in, and its round corners were out in the dark
                    // beyond the picture: the picture showed square well short of the edges.
                    // Split into two hardware Outline.setRoundRect clips when top != bottom so
                    // Skia never falls back to Outline.setPath stencil masks.
                    val c = pictureCorners(size.width, size.height)
                    if (c != null) {
                        val rect = dismissPose.contentRect(size.width, size.height)
                        val (rt, rb) = com.comfort.app.ui.main.clampedArchRadii(rect, c[0], c[1])
                        clip = true
                        shape = if (kotlin.math.abs(rt - rb) < 0.5f) {
                            com.comfort.app.ui.main.UniformRoundRectShape(rect.left, rect.top, rect.right, rect.bottom, rt)
                        } else {
                            com.comfort.app.ui.main.UniformRoundRectShape(rect.left, rect.top, rect.right, rect.bottom + rt, rt)
                        }
                    } else clip = false
                }
                .graphicsLayer {
                    val c = pictureCorners(size.width, size.height)
                    if (c != null) {
                        val rect = dismissPose.contentRect(size.width, size.height)
                        val (rt, rb) = com.comfort.app.ui.main.clampedArchRadii(rect, c[0], c[1])
                        if (kotlin.math.abs(rt - rb) < 0.5f) {
                            clip = false
                        } else {
                            clip = true
                            shape = com.comfort.app.ui.main.UniformRoundRectShape(rect.left, rect.top - rb, rect.right, rect.bottom, rb)
                        }
                    } else clip = false
                }
                .pointerInput(currentScale) {
                    // Swipe-to-dismiss: only when not zoomed in.
                    if (currentScale > 1.05f) return@pointerInput
                    // Samsung's Gallery: about 55 dp of finger travel (46 past the touch slop) or a
                    // flick closes it.
                    val dismissThreshold = 46.dp.toPx()
                    val velocityThreshold = 700f
                    val velocityTracker = VelocityTracker()
                    var startedWithInfoCard = false
                    var dismissThresholdTicked = false
                    var infoThresholdTicked = false
                    detectVerticalDragGestures(
                        onDragStart = { offset ->
                            velocityTracker.resetTracking()
                            startedWithInfoCard = showInfoCard
                            dismissThresholdTicked = false
                            infoThresholdTicked = false
                        },
                        onDragEnd = {
                            val velocity = velocityTracker.calculateVelocity().y
                            if (startedWithInfoCard || dismissPose.closing) return@detectVerticalDragGestures
                            coroutineScope.launch {
                                val current = dismissOffsetY.value
                                // Comfort: down closes, up opens the info sheet (Photon closed on both).
                                if (current > 0f && (current > dismissThreshold || velocity > velocityThreshold)) {
                                    if (!dismissThresholdTicked) {
                                        viewerHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.GestureThresholdActivate)
                                    }
                                    // Back into its card from where it was let go, if the card's
                                    // on the screen (the host shrinks it); else off the bottom.
                                    if (onDismissInto()) {
                                        dismissPose.closing = true
                                        dismissPose.release.animateTo(1f, androidx.compose.animation.core.tween(150))
                                        return@launch
                                    }
                                    // On down and off the screen from where it was let go, a quick
                                    // fling faster, then gone.
                                    // Gone in a moment: the videos stop now (ViewerOrigin.stopVideos).
                                    ViewerOrigin.stopVideos = true
                                    val remaining = (size.height - current).coerceAtLeast(0f)
                                    val ms = (remaining / maxOf(velocity, 2500f) * 1000f).toInt().coerceIn(140, 280)
                                    dismissOffsetY.animateTo(
                                        size.height.toFloat(),
                                        animationSpec = androidx.compose.animation.core.tween(ms, easing = androidx.compose.animation.core.FastOutLinearInEasing),
                                        initialVelocity = velocity,
                                    )
                                    onDismissed()
                                } else {
                                    if (current < 0f && (current < -INFO_SWIPE_PX || velocity < -velocityThreshold)) {
                                        if (!infoThresholdTicked) {
                                            viewerHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
                                        }
                                        infoCardClosing = false
                                        showInfoCard = true
                                    }
                                    // Snap back with spring. From above (a swipe up, to the info sheet)
                                    // with no bounce: a bounce overshot below 0, into the pull-down
                                    // that closes the viewer, and for a few frames it shrank and faded
                                    // with the Library showing through as the sheet came up.
                                    launch { dismissOffsetX.animateTo(0f, animationSpec = MotionTokens.bouncySpring()) }
                                    dismissOffsetY.animateTo(
                                        0f,
                                        animationSpec = if (current < 0f) spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
                                        else MotionTokens.bouncySpring()
                                    )
                                }
                            }
                        },
                        onDragCancel = {
                            if (startedWithInfoCard || dismissPose.closing) return@detectVerticalDragGestures
                            coroutineScope.launch { dismissOffsetX.animateTo(0f) }
                            coroutineScope.launch {
                                dismissOffsetY.animateTo(
                                    0f,
                                    animationSpec = spring(
                                        // From above, no bounce (see onDragEnd).
                                        dampingRatio = if (dismissOffsetY.value < 0f) Spring.DampingRatioNoBouncy else Spring.DampingRatioMediumBouncy,
                                        stiffness = Spring.StiffnessMedium
                                    )
                                )
                            }
                        }
                    ) { change, dragAmount ->
                        velocityTracker.addPointerInputChange(change)
                        if (startedWithInfoCard || dismissPose.closing) return@detectVerticalDragGestures
                        // Pulled down, sideways too (the picture follows the finger).
                        val dx = change.position.x - change.previousPosition.x
                        coroutineScope.launch {
                            // Comfort: upward, the page only follows a little (it opens the sheet).
                            val step = if (dismissOffsetY.value + dragAmount < 0f) dragAmount * 0.35f else dragAmount
                            val nextY = dismissOffsetY.value + step
                            dismissOffsetY.snapTo(nextY)
                            if (nextY > 0f) dismissOffsetX.snapTo(dismissOffsetX.value + dx)
                            if (!dismissThresholdTicked && nextY > dismissThreshold) {
                                dismissThresholdTicked = true
                                viewerHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.GestureThresholdActivate)
                            } else if (dismissThresholdTicked && nextY < dismissThreshold * 0.7f) {
                                dismissThresholdTicked = false
                            }
                            if (!infoThresholdTicked && nextY < -INFO_SWIPE_PX) {
                                infoThresholdTicked = true
                                viewerHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
                            } else if (infoThresholdTicked && nextY > -INFO_SWIPE_PX * 0.7f) {
                                infoThresholdTicked = false
                            }
                        }
                    }
                },
            // Comfort: by id (unique per page, unlike the file's Uri across posts), so the page on
            // screen stays put while the host fills in the pages around it.
            key = { page -> galleryItems.getOrNull(page)?.id ?: page.toString() }
        ) { page ->
            val item = galleryItems.getOrNull(page) ?: return@HorizontalPager
            val resolvedUri by produceState(initialValue = item.uri, key1 = item) {
                value = item.uri
            }

            var imageAspectRatio by remember(item) { mutableStateOf(1f) }
            val scale = remember { androidx.compose.runtime.mutableFloatStateOf(1f) }
            val offsetX = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
            val offsetY = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
            val animJob = remember { androidx.compose.runtime.mutableStateOf<kotlinx.coroutines.Job?>(null) }

            val screenCacheKey = remember(resolvedUri, displayMaxPx) { "viewer-fit:$displayMaxPx:$resolvedUri" }
            var loadFullRes by remember(resolvedUri) { mutableStateOf(false) }
            LaunchedEffect(resolvedUri) {
                if (!item.isVideo) {
                    androidx.compose.runtime.snapshotFlow { scale.floatValue }.collectLatest { s ->
                        if (!loadFullRes && s > 1.35f) {
                            loadFullRes = true
                        } else if (loadFullRes && s <= 1.05f) {
                            kotlinx.coroutines.delay(600)
                            loadFullRes = false
                        }
                    }
                }
            }
            val request: coil.request.ImageRequest = remember(resolvedUri, loadFullRes, displayMaxPx) {
                ImageRequest.Builder(context)
                    .data(resolvedUri)
                    .apply {
                        if (loadFullRes) {
                            // Cap max decoded edge to avoid GPU GL_MAX_TEXTURE_SIZE / OOM crashes on 50-108MP photos.
                            size(4096)
                            placeholderMemoryCacheKey(screenCacheKey)
                            crossfade(false)
                        } else {
                            size(displayMaxPx)
                            memoryCacheKey(screenCacheKey)
                            // Comfort: the Library's thumbnail of it (Photon's grid key isn't Comfort's), or
                            // else the filmstrip's: a carousel's later page jumped to from the strip shows
                            // its picture at once rather than black while the full one decodes.
                            placeholderMemoryCacheKey(
                                com.comfort.app.util.viewerPlaceholderKey(context, item.id)
                                    ?: com.comfort.app.util.thumbnailCacheKey(item.id)
                            )
                            crossfade(true)
                        }
                    }
                    .memoryCachePolicy(CachePolicy.ENABLED)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .build()
            }

            val isPageUnderFinger by remember(page) { androidx.compose.runtime.derivedStateOf { playingPage == page } }
            val latestPage by androidx.compose.runtime.rememberUpdatedState(page)
            androidx.compose.runtime.LaunchedEffect(Unit) {
                // Watched, not a key: a key, the page was rebuilt as the page changed mid-swipe.
                // latestPage keeps this accurate when deleting an earlier item shifts page indices.
                androidx.compose.runtime.snapshotFlow { pagerState.currentPage }.collect { cur ->
                    if (cur != latestPage) {
                        scale.floatValue = 1f
                        offsetX.floatValue = 0f
                        offsetY.floatValue = 0f
                    } else {
                        currentScale = scale.floatValue
                    }
                }
            }
            
            // A page a little smaller while it's swiped away, read as it's drawn: worked out here,
            // every page was composed again each frame of a swipe (the slow frames in a recording).
            // No fade any more: half see-through, the two pages looked smeared together mid-swipe.
            fun pagerScale(): Float {
                val off = kotlin.math.abs((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction)
                return 1f - off.coerceIn(0f, 1f) * 0.05f
            }

            androidx.compose.foundation.layout.BoxWithConstraints(modifier = Modifier.fillMaxSize().graphicsLayer {
                if (page == pagerState.currentPage) {
                    val shown = pageShown.value
                    alpha = shown
                    scaleX = 0.88f + 0.12f * shown
                    scaleY = 0.88f + 0.12f * shown
                }
            }) {
                val parentWidth = constraints.maxWidth.toFloat()
                val parentHeight = constraints.maxHeight.toFloat()
                if (item.isVideo) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        val sideControls = remember(resolvedUri) { VideoSideControls() }
                        VideoPlayerItem(
                            uri = resolvedUri,
                            sideControls = sideControls,
                            // 65 % through a swipe, the video coming in starts; worked out per page, so
                            // only the two whose answer changes are rebuilt.
                            isCurrentPage = isPageUnderFinger,
                            // Composed with the viewer so controls fade in smoothly right with the zoom.
                            showControls = showUi && !draggedDown,
                            controlsAlpha = { 1f - dismissPose.fade(screenDensity) },
                            muted = videosMuted,
                            onMutedChange = { videosMuted = it },
                            onPlayingChange = { playing -> if (page == pagerState.currentPage) currentVideoPlaying = playing },
                            // Play or Pause pressed: the controls stay up (until tapped away), as
                            // after tapping them back; they hid 6 s after Play.
                            onPlayPausePressed = { autoHide = false },
                            onTracksChange = { tracks -> pageTracks = item.id to tracks },
                            initialAspectRatio = pageAspects[item.id],
                            onAspectRatio = { pageAspects[item.id] = it },
                            subtitleOffsetMs = if (page == pagerState.settledPage) subtitleOffsetMs else 0L,
                            timingControls = if (subtitleTiming && page == pagerState.settledPage) ({
                                androidx.compose.runtime.CompositionLocalProvider(com.comfort.app.ui.music.LocalPlayerLight provides timingLight) {
                                    com.comfort.app.ui.music.LyricsTimingControls(subtitleOffsetMs, setSubtitleOffset)
                                }
                            }) else null,
                            // Comfort: above a carousel's filmstrip.
                            controlsBottomPadding = if (groupKey(item) in filmstripGroups) 64.dp + FILMSTRIP_SPACE else 64.dp,
                            // Comfort: zoomed like a photo (pinch, double-tap, pan); the zoom
                            // takes the taps too.
                            modifier = Modifier
                                .fillMaxSize()
                                .viewerZoom(
                                    tapAtOnce = { showInfoCard },
                                    mediaAspectRatio = { pageAspects[item.id] },
                                    scale = scale, offsetX = offsetX, offsetY = offsetY, animJob = animJob, scope = coroutineScope,
                                    currentScale = { currentScale },
                                    onScaleChange = { currentScale = it },
                                    onZoomIn = { showUi = false },
                                    onTap = {
                                        if (showInfoCard) {
                                            infoCardClosing = true
                                            showUi = false
                                        } else if (showUi) {
                                            showUi = false
                                        } else {
                                            showControlsByTap()
                                        }
                                    },
                                    side = sideControls,
                                ),
                            videoModifier = Modifier.graphicsLayer {
                                scaleX = scale.floatValue
                                scaleY = scale.floatValue
                                translationX = offsetX.floatValue
                                translationY = offsetY.floatValue
                            },
                            onTap = null,
                        )
                    }
                } else {
                    run {
                        AsyncImage(
                            model = request,
                            contentDescription = stringResource(R.string.full_screen_photo),
                            contentScale = ContentScale.Fit,
                            onSuccess = { state ->
                                val size = state.painter.intrinsicSize
                                if (size.width > 0f && size.height > 0f && size.width.isFinite() && size.height.isFinite()) {
                                    imageAspectRatio = size.width / size.height
                                    pageAspects[item.id] = imageAspectRatio
                                }
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                // IMPORTANT: pointerInput MUST be before graphicsLayer.
                                // When pointerInput is placed after graphicsLayer, Compose
                                // inverse-transforms all pointer coordinates through the layer's
                                // scale matrix (divides by scaleX/Y). At 5x zoom that makes
                                // calculatePan() return 1/5 of the actual finger delta, causing
                                // pan to be 5x slower than the finger. With pointerInput first
                                // (outer), events arrive in screen/layout space — 1:1 with finger.
                                .viewerZoom(
                                    tapAtOnce = { showInfoCard },
                                    mediaAspectRatio = { pageAspects[item.id] },
                                    scale = scale, offsetX = offsetX, offsetY = offsetY, animJob = animJob, scope = coroutineScope,
                                    currentScale = { currentScale },
                                    onScaleChange = { currentScale = it },
                                    onZoomIn = { showUi = false },
                                    onTap = {
                                        activeHighlight = null
                                        highlightOverlayVisible = false
                                        if (showInfoCard) {
                                            infoCardClosing = true
                                            showUi = false
                                        } else if (showUi) {
                                            showUi = false
                                        } else {
                                            showControlsByTap()
                                        }
                                    },
                                )
                                .graphicsLayer {
                                    val ps = pagerScale()
                                    scaleX = scale.floatValue * ps
                                    scaleY = scale.floatValue * ps
                                    translationX = offsetX.floatValue
                                    translationY = offsetY.floatValue
                                }
                        )
                        
                        if (activeHighlight != null) {
                            val highlightColor = MaterialTheme.colorScheme.primary
                            Canvas(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        val ps = pagerScale()
                                        scaleX = scale.floatValue * ps
                                        scaleY = scale.floatValue * ps
                                        translationX = offsetX.floatValue
                                        translationY = offsetY.floatValue
                                    }
                            ) {
                                val iSize = highlightImageSize
                                val hasRects = iSize != null && highlightRects.isNotEmpty()
                                
                                val fitScale = if (hasRects) kotlin.math.min(size.width / iSize!!.width, size.height / iSize.height) else 1f
                                val dx = if (hasRects) (size.width - iSize!!.width * fitScale) / 2f else 0f
                                val dy = if (hasRects) (size.height - iSize!!.height * fitScale) / 2f else 0f
                                val padding = 6.dp.toPx()

                                if (highlightOverlayVisible) {
                                    if (hasRects) {
                                        val clipPath = androidx.compose.ui.graphics.Path().apply {
                                            for (rect in highlightRects) {
                                                val rLeft = dx + rect.left * fitScale - padding
                                                val rTop = dy + rect.top * fitScale - padding
                                                val rWidth = (rect.right - rect.left) * fitScale + (padding * 2)
                                                val rHeight = (rect.bottom - rect.top) * fitScale + (padding * 2)
                                                addRoundRect(androidx.compose.ui.geometry.RoundRect(
                                                    rLeft, rTop, rLeft + rWidth, rTop + rHeight,
                                                    androidx.compose.ui.geometry.CornerRadius(8.dp.toPx())
                                                ))
                                            }
                                        }
                                        clipPath(path = clipPath, clipOp = androidx.compose.ui.graphics.ClipOp.Difference) {
                                            drawRect(Color.Black.copy(alpha = 0.6f))
                                        }
                                    } else {
                                        drawRect(Color.Black.copy(alpha = 0.6f))
                                    }
                                }
                                
                                if (hasRects) {
                                    for (rect in highlightRects) {
                                        val rLeft = dx + rect.left * fitScale - padding
                                        val rTop = dy + rect.top * fitScale - padding
                                        val rWidth = (rect.right - rect.left) * fitScale + (padding * 2)
                                        val rHeight = (rect.bottom - rect.top) * fitScale + (padding * 2)
                                        
                                        drawRoundRect(
                                            color = highlightColor.copy(alpha = 0.4f),
                                            topLeft = Offset(rLeft, rTop),
                                            size = androidx.compose.ui.geometry.Size(rWidth, rHeight),
                                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(8.dp.toPx())
                                        )
                                        drawRoundRect(
                                            color = highlightColor,
                                            topLeft = Offset(rLeft, rTop),
                                            size = androidx.compose.ui.geometry.Size(rWidth, rHeight),
                                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(8.dp.toPx()),
                                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3.dp.toPx())
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

            // Minimap Overlay — top-right corner
            val showMinimap by remember { androidx.compose.runtime.derivedStateOf { scale.floatValue >= 5f } }
            val minimapRequest = remember(resolvedUri) {
                ImageRequest.Builder(context)
                    .data(resolvedUri)
                    .size(240, 360)
                    .memoryCachePolicy(CachePolicy.ENABLED)
                    .build()
            }
            AnimatedVisibility(
                visible = showMinimap,
                enter = fadeIn(MotionTokens.gentleSpring()),
                exit = fadeOut(MotionTokens.gentleSpring()),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 8.dp, end = 16.dp)
            ) {
                val maxThumbnailWidth = 80.dp
                val maxThumbnailHeight = 120.dp

                val thumbnailWidth = remember(imageAspectRatio) {
                    if (imageAspectRatio > (80f / 120f)) {
                        maxThumbnailWidth
                    } else {
                        maxThumbnailHeight * imageAspectRatio
                    }
                }
                val thumbnailHeight = remember(imageAspectRatio) {
                    if (imageAspectRatio > (80f / 120f)) {
                        maxThumbnailWidth / imageAspectRatio
                    } else {
                        maxThumbnailHeight
                    }
                }

                Box(
                    modifier = Modifier
                        .size(thumbnailWidth, thumbnailHeight)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .border(0.5.dp, Color.White.copy(alpha = 0.5f))
                ) {
                    AsyncImage(
                        model = minimapRequest,
                        contentDescription = stringResource(R.string.minimap_map),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                    // Draw the Viewport Indicator Map
                    Canvas(modifier = Modifier.matchParentSize()) {
                        val viewportWidth = size.width / scale.floatValue
                        val viewportHeight = size.height / scale.floatValue
                        
                        val maxOffsetX = (parentWidth * (scale.floatValue - 1)) / 2
                        val maxOffsetY = (parentHeight * (scale.floatValue - 1)) / 2
                        
                        val pctX = if (maxOffsetX > 0) -offsetX.floatValue / maxOffsetX else 0f
                        val pctY = if (maxOffsetY > 0) -offsetY.floatValue / maxOffsetY else 0f
                        
                        val maxViewportW = maxOf(0f, size.width - viewportWidth)
                        val maxViewportH = maxOf(0f, size.height - viewportHeight)
                        val rectX = ((size.width - viewportWidth) / 2 * (1 + pctX)).coerceIn(0f, maxViewportW)
                        val rectY = ((size.height - viewportHeight) / 2 * (1 + pctY)).coerceIn(0f, maxViewportH)
                        drawRect(
                            color = androidx.compose.ui.graphics.Color.White,
                            topLeft = Offset(rectX, rectY),
                            size = androidx.compose.ui.geometry.Size(viewportWidth, viewportHeight),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5.dp.toPx())
                        )
                    }
                }
            }
            // The ⓘ sheet, on every page while it's open: it moves with its page as the viewer is
            // swiped (the next item's is already open), and a swipe across the sheet turns the page
            // too. The toolbar is hidden while it's open (it would sit over the sheet).
            if (showInfoCard) {
                Box(Modifier.fillMaxSize()) {
                    val isCurrent = page == pagerState.currentPage
                    val animateIn = remember(infoOpenedOnPage, page) { page == infoOpenedOnPage }
                    if (item.isVideo) {
                        VideoDetailsSheet(
                            uri = item.uri,
                            onDismiss = { showInfoCard = false; infoCardClosing = false },
                            modal = false,
                            animateIn = animateIn,
                            isCurrent = isCurrent,
                            dismissRequested = infoCardClosing,
                        )
                    } else {
                        val pageExif by produceState<DetailedExifData?>(null, item) { value = extractDetailedExif(context, item) }
                        ExifDetailsSheet(
                            isOpen = true,
                            onDismiss = { showInfoCard = false; infoCardClosing = false },
                            galleryItem = item,
                            exifData = pageExif,
                            modal = false,
                            animateIn = animateIn,
                            isCurrent = isCurrent,
                            dismissRequested = infoCardClosing,
                        )
                    }
                }
            }
        }
        }

        // ── Photo counter pill (e.g. "23 / 487") ──────────────────────────────
        // Appears on page change, auto-hides after 2 seconds.
        // Its own state, not read by the viewer: shown again as the page changes mid-swipe, it
        // rebuilt the whole viewer there.
        val counterShown = remember { androidx.compose.animation.core.MutableTransitionState(true) }
        LaunchedEffect(Unit) {
            androidx.compose.runtime.snapshotFlow { pagerState.currentPage }.collectLatest {
                counterShown.targetState = true
                kotlinx.coroutines.delay(2000)
                counterShown.targetState = false
            }
        }
        if (chromeMounted && galleryItems.size > 1) AnimatedVisibility(
            visibleState = counterShown,
            enter = fadeIn(MotionTokens.gentleSpring()) +
                    scaleIn(MotionTokens.bouncySpring(), initialScale = 0.8f),
            exit  = fadeOut(MotionTokens.gentleSpring()) +
                    scaleOut(MotionTokens.gentleSpring(), targetScale = 0.8f),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .graphicsLayer { alpha = 1f - dismissPose.fade(density) }
                // Below the camera cutout, and where the status bar would be even while it's
                // hidden: with the bars hidden (the viewer's full screen), statusBarsPadding was 0
                // and the pill sat under the punch-hole camera.
                .windowInsetsPadding(
                    androidx.compose.foundation.layout.WindowInsets.displayCutout
                        .union(androidx.compose.foundation.layout.WindowInsets.statusBarsIgnoringVisibility)
                        .only(androidx.compose.foundation.layout.WindowInsetsSides.Top)
                )
                .padding(horizontal = 8.dp, vertical = 8.dp)
        ) {
            Box(
                modifier = Modifier.fillMaxWidth().height(48.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    // The continuous (squircle-cornered) capsule the app's other pills use.
                    shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Text(
                        text = "${pagerState.currentPage + 1} / ${galleryItems.size}",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // UI Overlay — Top bar: back button (left) + info button (right)
        if (chromeMounted) AnimatedVisibility(
            visible = showUi,
            enter = fadeIn(MotionTokens.gentleSpring()) +
                    slideInVertically(MotionTokens.gentleSpring()) { -it },
            exit  = fadeOut(MotionTokens.gentleSpring()) +
                    slideOutVertically(MotionTokens.gentleSpring()) { -it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .graphicsLayer { alpha = 1f - dismissPose.fade(density) }
                // The bars' heights whether they show or not (also below): they hide and show
                // with these, and padded by what showed, these jumped and re-laid out every step
                // of the bars' animation as they slid (2026-12-09).
                .windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.statusBarsIgnoringVisibility)
                .padding(horizontal = 8.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                ExpressiveFilledIconButton(
                    onClick = onBack,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(R.drawable.ic_ms_arrow_back),
                        contentDescription = stringResource(R.string.go_back)
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ExpressiveFilledIconButton(
                        onClick = {
                            if (showInfoCard && !infoCardClosing) {
                                infoCardClosing = true
                            } else {
                                infoCardClosing = false
                                showInfoCard = true
                            }
                        },
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = if (showInfoCard && !infoCardClosing) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceContainer,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        )
                    ) {
                        Icon(
                            imageVector = ImageVector.vectorResource(R.drawable.ic_ms_info),
                            contentDescription = stringResource(R.string.info)
                        )
                    }

                }
            }
        }

        // A video's ⓘ (a page's own sheet: see the pager) and the ⋮ menu's video details.
        val infoItem = galleryItems.getOrNull(shownPage)
        if (videoDetailsOpen && infoItem != null) {
            VideoDetailsSheet(uri = infoItem.uri, onDismiss = { videoDetailsOpen = false })
        }
        if (videoSettingsOpen) {
            VideoSettingsSheet(
                soundOn = soundSetting,
                onSoundChange = { on -> soundSetting = on; videosMuted = !on; onSoundSettingChange(on) },
                onDismiss = { videoSettingsOpen = false },
            )
        }

        if (chromeMounted) AnimatedVisibility(
            // Not over the info sheet, which takes the bottom of the screen.
            visible = showUi && !showInfoCard,
            enter = fadeIn(MotionTokens.gentleSpring()) +
                    slideInVertically(MotionTokens.gentleSpring()) { it },
            exit  = fadeOut(MotionTokens.gentleSpring()) +
                    slideOutVertically(MotionTokens.gentleSpring()) { it },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .graphicsLayer { alpha = 1f - dismissPose.fade(density) }
                .windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.navigationBarsIgnoringVisibility)
                .padding(bottom = 4.dp)
        ) {
            Box(
                modifier = Modifier.fillMaxWidth().wrapContentHeight(),
                contentAlignment = Alignment.BottomCenter,
            ) {
                val currentItem = galleryItems.getOrNull(shownPage)
                // What a button acts on: the item on the screen as it's tapped. [currentItem] (the
                // page settled on, for how the bar looks) lags behind while a swipe or a delete's
                // move is finishing, and a delete tapped then deleted the item just left (reported).
                fun tappedItem() = itemsNow.getOrNull(pagerState.currentPage)

                val group = remember(galleryItems, currentItem, filmstripGroups) {
                    currentItem?.let { cur -> filmstripGroups[groupKey(cur)]?.third ?: listOf(cur) }.orEmpty()
                }
                // The posts either side's previews, loaded ahead (after a short beat so enqueue
                // work never competes with the entering bounce animation): swiped to, a post's
                // strip is already in memory and draws on frame 0 with no grey blink.
                LaunchedEffect(group, filmstripGroups) {
                    if (group.isEmpty()) return@LaunchedEffect
                    kotlinx.coroutines.delay(180)
                    val start = filmstripGroups[groupKey(group.first())]?.second
                        ?: galleryItems.indexOfFirst { it.id == group.first().id }
                    if (start < 0) return@LaunchedEffect
                    val end = start + group.size
                    val loader = coil.Coil.imageLoader(context)
                    for (edge in listOf(start - 1, end)) {
                        val near = galleryItems.getOrNull(edge) ?: continue
                        val nearGroup = filmstripGroups[groupKey(near)]?.third ?: continue
                        for (it in nearGroup) {
                            if (loader.memoryCache?.get(coil.memory.MemoryCache.Key(com.comfort.app.util.filmstripCacheKey(it.id))) != null) continue
                            loader.enqueue(filmstripRequest(context, it))
                        }
                    }
                }
                // Isolated into its own composable scope so reading pagerState.currentPage for
                // instant 50%-cross entry NEVER recomposes the toolbar or bottom chrome container.
                ViewerFilmstripHost(
                    galleryItems = galleryItems,
                    filmstripGroups = filmstripGroups,
                    groupKey = groupKey,
                    pagerState = pagerState,
                    dismissPose = dismissPose,
                    reducedMotion = deleteReducedMotion,
                    fileLeavingFor = fileLeavingFor,
                    fileLeavingProgress = { fileLeaving.value },
                    onPick = { target ->
                        val index = galleryItems.indexOf(target)
                        if (index >= 0) coroutineScope.launch { pagerState.animateScrollToPage(index) }
                    },
                    onScrub = { target ->
                        val index = galleryItems.indexOf(target)
                        if (index >= 0) coroutineScope.launch { pagerState.scrollToPage(index) }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 48.dp + (FILMSTRIP_SPACE - 56.dp)),
                )

                // Comfort: while the subtitle timing's adjusted, Cancel | Done in the toolbar's place.
                if (subtitleTiming) {
                    Box(Modifier.align(Alignment.BottomCenter)) {
                        androidx.compose.runtime.CompositionLocalProvider(com.comfort.app.ui.music.LocalPlayerLight provides timingLight) {
                            com.comfort.app.ui.music.TimingSplitButton(onCancel = cancelSubtitleTiming, onDone = { subtitleTiming = false })
                        }
                    }
                } else HorizontalFloatingToolbar(
                    expanded = true,
                    colors = androidx.compose.material3.FloatingToolbarDefaults.standardFloatingToolbarColors(
                        toolbarContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        toolbarContentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    ),
                    modifier = Modifier.align(Alignment.BottomCenter).height(48.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Comfort: Photon's recycle-bin branch is gone (no bin here), sharing has no
                        // metadata-stripping setting, Edit hands the file to an editor app for
                        // pictures too (Photon's own editor isn't ported), Delete goes through the
                        // caller (with Undo), and the ⋮ menu lives here instead of the top bar.
                        IconButton(
                            onClick = {
                                val item = tappedItem()
                                if (item != null) {
                                    coroutineScope.launch {
                                        ShareUtils.shareMedia(context, listOf(item.uri), false)
                                    }
                                }
                            },
                            enabled = currentItem?.localExists == true
                        ) {
                            Icon(ImageVector.vectorResource(R.drawable.ic_ms_share), contentDescription = stringResource(R.string.share))
                        }
                            val isFavorite = currentItem?.id?.let { favoriteIds.contains(it) } ?: false
                            // Heart pop: triggers a scale bounce when toggling to favorite
                            var heartBounce by remember { mutableStateOf(false) }
                            val heartScale by animateFloatAsState(
                                targetValue = if (heartBounce) 1.45f else 1f,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                    stiffness = Spring.StiffnessMedium
                                ),
                                label = "heartScale",
                                finishedListener = { if (heartBounce) heartBounce = false }
                            )
                            val heartHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
                            IconButton(
                                onClick = {
                                    val item = tappedItem()
                                    if (item != null) {
                                        heartBounce = true
                                        heartHaptics.performHapticFeedback(
                                            if (isFavorite) androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOff
                                            else androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOn,
                                        )
                                        onToggleFavorite(item)
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = if (isFavorite) ImageVector.vectorResource(R.drawable.ic_ms_favorite) else ImageVector.vectorResource(R.drawable.ic_ms_favorite),
                                    contentDescription = stringResource(R.string.favorite),
                                    tint = if (isFavorite) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.graphicsLayer {
                                        scaleX = heartScale
                                        scaleY = heartScale
                                    }
                                )
                            }
                            val currentIsPrivate = currentItem?.uri?.let { com.comfort.app.data.PrivateVault.isPrivateUri(context, it) } == true
                            IconButton(
                                enabled = currentItem?.localExists == true && !currentIsPrivate,
                                onClick = {
                                    val item = tappedItem()
                                    if (item != null && !com.comfort.app.data.PrivateVault.isPrivateUri(context, item.uri)) {
                                        val uri = item.uri
                                        val editIntent = Intent(Intent.ACTION_EDIT).apply {
                                            setDataAndType(uri, context.contentResolver.getType(uri) ?: if (item.isVideo) "video/*" else "image/*")
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                                        }
                                        try {
                                            context.startActivity(Intent.createChooser(editIntent, context.getString(R.string.edit_with)))
                                        } catch (e: Exception) {
                                            android.widget.Toast.makeText(context, context.getString(R.string.no_editor_available_on_device), android.widget.Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            ) {
                                Icon(ImageVector.vectorResource(R.drawable.ic_ms_edit), contentDescription = stringResource(R.string.edit))
                            }
                            IconButton(
                                onClick = { tappedItem()?.let(onDelete) }
                            ) {
                                Icon(ImageVector.vectorResource(R.drawable.ic_ms_delete), contentDescription = stringResource(R.string.delete))
                            }
                            Box {
                                // On the toolbar's secondaryContainer: the primary colour.
                                IconButton(onClick = { menuFor = tappedItem(); showMoreMenu = true }, colors = com.comfort.app.ui.main.menuButtonColors(showMoreMenu, MaterialTheme.colorScheme.primary)) {
                                    Icon(ImageVector.vectorResource(R.drawable.ic_ms_more_vert), contentDescription = stringResource(R.string.more_options))
                                }
                                // A sheet, as the music player's song menu (it was a dropdown).
                                val menuItem = menuFor ?: currentItem
                                if (showMoreMenu && menuItem != null) {
                                    fun close() { showMoreMenu = false }
                                    ViewerMenuSheet(item = menuItem, title = renameText(menuItem).ifBlank { menuItem.name }, onDismiss = { close() }) {
                                        if (menuItem.isVideo) {
                                            // These open over the menu, so closing them comes back to it (as in the music player).
                                            ViewerMenuOption(androidx.compose.material.icons.Icons.Outlined.Tune, stringResource(R.string.video_settings), onClick = { videoSettingsOpen = true })
                                            ViewerMenuOption(ImageVector.vectorResource(R.drawable.ic_ms_info), stringResource(R.string.video_details), enabled = menuItem.localExists, onClick = { videoDetailsOpen = true })
                                        }
                                        // The download again, from the configure sheet.
                                        if (onRedownload != null) {
                                            ViewerMenuOption(androidx.compose.material.icons.Icons.Outlined.Refresh, stringResource(R.string.redownload), onClick = { close(); onRedownload(menuItem) })
                                        }
                                        // Comfort: a downloaded video's subtitles, and its audio tracks when it has dubs.
                                        val tracks = pageTracks?.takeIf { it.first == menuItem.id }?.second
                                        if (menuItem.isVideo && tracks != null) {
                                            if (tracks.subtitles.isNotEmpty()) {
                                                ViewerMenuOption(
                                                    androidx.compose.material.icons.Icons.Outlined.Subtitles,
                                                    stringResource(R.string.subtitles),
                                                    value = tracks.subtitles.firstOrNull { it.selected }?.label ?: stringResource(R.string.subtitles_off_short),
                                                    // One language: a tap turns it on or off (a picker with a
                                                    // single choice in it was a step for nothing).
                                                    onClick = {
                                                        if (tracks.subtitles.size == 1) {
                                                            tracks.selectSubtitles(if (tracks.subtitlesOff) tracks.subtitles.first() else null)
                                                        } else {
                                                            trackPicker = androidx.media3.common.C.TRACK_TYPE_TEXT
                                                        }
                                                    },
                                                )
                                            }
                                            // Subtitles on: their timing, for ones out of sync.
                                            if (!tracks.subtitlesOff) {
                                                ViewerMenuOption(
                                                    androidx.compose.material.icons.Icons.Outlined.AvTimer,
                                                    stringResource(R.string.subtitle_timing),
                                                    value = subtitleOffsetLabel(subtitleOffsetMs),
                                                    onClick = {
                                                        close()
                                                        timingStart = subtitleOffsetMs
                                                        subtitleTiming = true
                                                        showUi = true
                                                        autoHide = false
                                                    },
                                                )
                                            }
                                            if (tracks.audio.size > 1) {
                                                ViewerMenuOption(
                                                    androidx.compose.material.icons.Icons.Outlined.Language,
                                                    stringResource(R.string.audio_track),
                                                    value = tracks.audio.firstOrNull { it.selected }?.label.orEmpty(),
                                                    onClick = { trackPicker = androidx.media3.common.C.TRACK_TYPE_AUDIO },
                                                )
                                            }
                                        }
                                        ViewerMenuOption(ImageVector.vectorResource(R.drawable.ic_ms_open_in_new), stringResource(R.string.open_with), enabled = menuItem.localExists, onClick = {
                                            close()
                                            val uri = menuItem.uri
                                            val mimeType = context.contentResolver.getType(uri) ?: if (menuItem.isVideo) "video/*" else "image/*"
                                            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                                                setDataAndType(uri, mimeType)
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            try {
                                                context.startActivity(Intent.createChooser(viewIntent, context.getString(R.string.open_with)))
                                            } catch (e: Exception) {
                                                Toast.makeText(context, context.getString(R.string.no_app_available_to_open_this), Toast.LENGTH_SHORT).show()
                                            }
                                        })
                                        if (!menuItem.isVideo) {
                                            ViewerMenuOption(ImageVector.vectorResource(R.drawable.ic_ms_image), stringResource(R.string.set_as_wallpaper), enabled = menuItem.localExists, onClick = {
                                                close()
                                                val intent = Intent(Intent.ACTION_ATTACH_DATA).apply {
                                                    setDataAndType(menuItem.uri, "image/*")
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                    putExtra("mimeType", "image/*")
                                                }
                                                try {
                                                    context.startActivity(Intent.createChooser(intent, context.getString(R.string.set_as)))
                                                } catch (e: Exception) {
                                                    Toast.makeText(context, context.getString(R.string.no_app_available_to_set_wallpaper), Toast.LENGTH_SHORT).show()
                                                }
                                            })
                                        }
                                        ViewerMenuOption(ImageVector.vectorResource(R.drawable.ic_ms_edit), stringResource(R.string.rename), onClick = { close(); showRenameDialog = true })
                                        extraMenuItems(menuItem) { close() }
                                    }
                                }
                            }
                    }
                }
        }
        }

    }
}

// How far up (px) a page is dragged to open the info sheet (after the 0.35 resistance).
private const val INFO_SWIPE_PX = 60f

/** How much smaller the card gets over a whole back swipe (in place, in the middle). */
private const val BACK_CARD_SHRINK = 0.35f

/**
 * Hosts the photo viewer's carousel [Filmstrip] in its own narrow recomposition scope so reading
 * `pagerState.currentPage` at the 50% swipe cross never recomposes the floating toolbar or outer
 * viewer chrome.
 *
 * - Entering (swipe into a carousel or opening a carousel from Library): waits until viewer
 *   growth reveals chrome (`dismissPose.hostFade <= 0.1f`) and one layout frame settles, then
 *   plays a clean fade + 24 dp upward lift with a crisp bounce (`dampingRatio = 0.56f`).
 * - Leaving: tracks the finger live off the first/last picture of the carousel (`filmstripEdgeExit`)
 *   and glides back cleanly if the swipe is cancelled.
 */
@Composable
private fun ViewerFilmstripHost(
    galleryItems: List<GalleryItem>,
    filmstripGroups: Map<String, Triple<String, Int, List<GalleryItem>>>,
    groupKey: (GalleryItem) -> String,
    pagerState: androidx.compose.foundation.pager.PagerState,
    dismissPose: ViewerDismissPose,
    reducedMotion: Boolean,
    fileLeavingFor: String?,
    fileLeavingProgress: () -> Float,
    onPick: (GalleryItem) -> Unit,
    onScrub: (GalleryItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val liveFilmstrip by remember(galleryItems, filmstripGroups) {
        androidx.compose.runtime.derivedStateOf {
            galleryItems.getOrNull(pagerState.currentPage)?.let { filmstripGroups[groupKey(it)] }
        }
    }
    val settledFilmstrip by remember(galleryItems, filmstripGroups) {
        androidx.compose.runtime.derivedStateOf {
            galleryItems.getOrNull(pagerState.settledPage)?.let { filmstripGroups[groupKey(it)] }
        }
    }
    val stripsToShow = listOfNotNull(
        settledFilmstrip?.takeIf { it.first != liveFilmstrip?.first },
        liveFilmstrip,
    )
    if (stripsToShow.isEmpty()) return

    val liftPx = with(androidx.compose.ui.platform.LocalDensity.current) { 24.dp.toPx() }
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
        for ((stripKey, groupStart, stripItems) in stripsToShow) {
            androidx.compose.runtime.key(stripKey) {
                val enterLift = remember { Animatable(if (reducedMotion) 0f else 1f) }
                val enterAlpha = remember { Animatable(0f) }
                val lastIdx = (stripItems.size - 1).coerceAtLeast(0)
                // Only apply horizontal edge-exit once the pager has actually settled inside this
                // carousel (settledFilmstrip?.first == stripKey). Checking rel in graphicsLayer
                // armed prematurely on HorizontalPager's transient 0f offset at the 50% currentPage
                // flip, kicking the incoming strip sideways to the right/left mid-bounce.
                val canEdgeExit = settledFilmstrip?.first == stripKey
                LaunchedEffect(Unit) {
                    // On Library open, wait until the viewer finishes growing out of the card
                    // (toolbar unclipped and stationary) before launching the upward bounce.
                    androidx.compose.runtime.snapshotFlow { dismissPose.hostFade <= 0.1f }.first { it }
                    // Let the newly composed Filmstrip finish its first measure/draw frame at
                    // alpha = 0 so composition cost never eats the opening frames of the spring.
                    androidx.compose.runtime.withFrameNanos { it }
                    if (reducedMotion) {
                        enterLift.snapTo(0f)
                        enterAlpha.animateTo(1f, tween(150))
                    } else {
                        launch {
                            enterLift.animateTo(
                                0f,
                                spring(
                                    dampingRatio = 0.56f,
                                    stiffness = 320f,
                                    visibilityThreshold = 0.002f,
                                ),
                            )
                        }
                        enterAlpha.animateTo(1f, tween(220))
                    }
                }
                Filmstrip(
                    items = stripItems,
                    position = { pagerState.currentPage + pagerState.currentPageOffsetFraction - groupStart },
                    onPick = onPick,
                    onScrub = onScrub,
                    leavingId = fileLeavingFor,
                    leavingProgress = fileLeavingProgress,
                    modifier = Modifier.graphicsLayer {
                        val rel = pagerState.currentPage + pagerState.currentPageOffsetFraction - groupStart
                        val edge = if (canEdgeExit) {
                            filmstripEdgeExit(rel, lastIdx, size.width, reducedMotion)
                        } else {
                            FilmstripEdgeExit(0f, 1f)
                        }
                        translationX = edge.translationX
                        translationY = enterLift.value * liftPx
                        alpha = enterAlpha.value * edge.alpha
                    },
                )
            }
        }
    }
}
