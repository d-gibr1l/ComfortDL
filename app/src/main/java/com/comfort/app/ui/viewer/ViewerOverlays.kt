package com.comfort.app.ui.viewer

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.comfort.app.R
import com.comfort.app.data.PrivateVault
import com.comfort.app.theme.ContinuousCapsuleShape
import com.comfort.app.theme.HeaderFontFamily
import com.comfort.app.theme.SoftActionDialog
import com.comfort.app.ui.icons.outlined.AvTimer
import com.comfort.app.ui.icons.outlined.Language
import com.comfort.app.ui.icons.outlined.Subtitles
import com.comfort.app.ui.icons.outlined.Tune
import com.comfort.app.ui.main.menuButtonColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
internal fun ViewerRenameDialog(
    currentItem: GalleryItem,
    initialName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var renameValue by remember(currentItem) { mutableStateOf(initialName) }
    SoftActionDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.rename),
        icon = Icons.Outlined.Edit,
        dismissLabel = stringResource(R.string.action_cancel),
        confirmLabel = stringResource(R.string.action_save),
        confirmEnabled = renameValue.isNotBlank(),
        onConfirm = {
            val trimmed = renameValue.trim()
            if (trimmed.isNotEmpty() && trimmed != initialName) {
                onConfirm(trimmed)
            }
            onDismiss()
        },
    ) {
        OutlinedTextField(
            value = renameValue,
            onValueChange = { renameValue = it },
            label = { Text(stringResource(R.string.command_template_name)) },
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun BoxScope.ViewerMinimapOverlay(
    resolvedUri: Uri,
    scale: MutableFloatState,
    offsetX: MutableFloatState,
    offsetY: MutableFloatState,
    imageAspectRatio: Float,
    parentWidth: Float,
    parentHeight: Float,
) {
    val context = LocalContext.current
    val showMinimap by remember { derivedStateOf { scale.floatValue >= 5f } }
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
            .padding(top = 8.dp, end = 16.dp),
    ) {
        val maxThumbnailWidth = 80.dp
        val maxThumbnailHeight = 120.dp

        val thumbnailWidth = remember(imageAspectRatio) {
            if (imageAspectRatio > (80f / 120f)) maxThumbnailWidth else maxThumbnailHeight * imageAspectRatio
        }
        val thumbnailHeight = remember(imageAspectRatio) {
            if (imageAspectRatio > (80f / 120f)) maxThumbnailWidth / imageAspectRatio else maxThumbnailHeight
        }

        Box(
            modifier = Modifier
                .size(thumbnailWidth, thumbnailHeight)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .border(0.5.dp, Color.White.copy(alpha = 0.5f)),
        ) {
            AsyncImage(
                model = minimapRequest,
                contentDescription = stringResource(R.string.minimap_map),
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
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
                    color = Color.White,
                    topLeft = Offset(rectX, rectY),
                    size = Size(viewportWidth, viewportHeight),
                    style = Stroke(width = 1.5.dp.toPx()),
                )
            }
        }
    }
}

/**
 * Photo counter pill (e.g. "23 / 487") that appears on page change and auto-hides after 2 seconds.
 * Isolated in its own composable scope so reading [pagerState.currentPage] mid-swipe never
 * recomposes the outer viewer.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BoxScope.ViewerCounterPill(
    chromeMounted: Boolean,
    pagerState: PagerState,
    itemCount: Int,
    dismissPose: ViewerDismissPose,
) {
    val counterShown = remember { MutableTransitionState(true) }
    LaunchedEffect(Unit) {
        snapshotFlow { pagerState.currentPage }.collectLatest {
            counterShown.targetState = true
            delay(2000)
            counterShown.targetState = false
        }
    }
    if (!chromeMounted || itemCount <= 1) return
    AnimatedVisibility(
        visibleState = counterShown,
        enter = fadeIn(MotionTokens.gentleSpring()) +
            scaleIn(MotionTokens.bouncySpring(), initialScale = 0.8f),
        exit = fadeOut(MotionTokens.gentleSpring()) +
            scaleOut(MotionTokens.gentleSpring(), targetScale = 0.8f),
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .graphicsLayer { alpha = 1f - dismissPose.fade(density) }
            // Below the camera cutout, and where the status bar would be even while it's
            // hidden: with the bars hidden (the viewer's full screen), statusBarsPadding was 0
            // and the pill sat under the punch-hole camera.
            .windowInsetsPadding(
                WindowInsets.displayCutout
                    .union(WindowInsets.statusBarsIgnoringVisibility)
                    .only(WindowInsetsSides.Top),
            )
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().height(48.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                // The continuous (squircle-cornered) capsule the app's other pills use.
                shape = ContinuousCapsuleShape,
                color = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Text(
                    text = "${pagerState.currentPage + 1} / $itemCount",
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = HeaderFontFamily),
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BoxScope.ViewerTopBar(
    chromeMounted: Boolean,
    showUi: Boolean,
    showInfoCard: Boolean,
    infoCardClosing: Boolean,
    dismissPose: ViewerDismissPose,
    onBack: () -> Unit,
    onToggleInfo: () -> Unit,
) {
    if (!chromeMounted) return
    AnimatedVisibility(
        visible = showUi,
        enter = fadeIn(MotionTokens.gentleSpring()) +
            slideInVertically(MotionTokens.gentleSpring()) { -it },
        exit = fadeOut(MotionTokens.gentleSpring()) +
            slideOutVertically(MotionTokens.gentleSpring()) { -it },
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .graphicsLayer { alpha = 1f - dismissPose.fade(density) }
            // The bars' heights whether they show or not (also below): they hide and show
            // with these, and padded by what showed, these jumped and re-laid out every step
            // of the bars' animation as they slid (2026-12-09).
            .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ExpressiveFilledIconButton(
                onClick = onBack,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(R.drawable.ic_ms_arrow_back),
                    contentDescription = stringResource(R.string.go_back),
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ExpressiveFilledIconButton(
                    onClick = onToggleInfo,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (showInfoCard && !infoCardClosing) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(R.drawable.ic_ms_info),
                        contentDescription = stringResource(R.string.info),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BoxScope.ViewerActionToolbar(
    currentItem: GalleryItem?,
    tappedItem: () -> GalleryItem?,
    favoriteIds: Set<String>,
    onToggleFavorite: (GalleryItem) -> Unit,
    onDelete: (GalleryItem) -> Unit,
    showMoreMenu: Boolean,
    menuFor: GalleryItem?,
    onOpenMoreMenu: (GalleryItem?) -> Unit,
    onDismissMoreMenu: () -> Unit,
    renameText: (GalleryItem) -> String,
    onOpenVideoSettings: () -> Unit,
    onOpenVideoDetails: () -> Unit,
    onRedownload: ((GalleryItem) -> Unit)?,
    pageTracks: Pair<String, VideoTracks?>?,
    subtitleOffsetMs: Long,
    onOpenTrackPicker: (Int) -> Unit,
    onStartSubtitleTiming: () -> Unit,
    onOpenRenameDialog: () -> Unit,
    extraMenuItems: @Composable (item: GalleryItem, close: () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    HorizontalFloatingToolbar(
        expanded = true,
        colors = androidx.compose.material3.FloatingToolbarDefaults.standardFloatingToolbarColors(
            toolbarContainerColor = MaterialTheme.colorScheme.secondaryContainer,
            toolbarContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
        modifier = Modifier.align(Alignment.BottomCenter).height(48.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Comfort: Photon's recycle-bin branch is gone (no bin here), sharing has no
            // metadata-stripping setting, Edit hands the file to an editor app for
            // pictures too (Photon's own editor isn't ported), Delete goes through the
            // caller (with Undo), and the ⋮ menu lives here instead of the top bar.
            IconButton(
                onClick = {
                    val item = tappedItem()
                    if (item != null) {
                        ShareUtils.shareMedia(context, listOf(item.uri))
                    }
                },
                enabled = currentItem?.localExists == true,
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
                    stiffness = Spring.StiffnessMedium,
                ),
                label = "heartScale",
                finishedListener = { if (heartBounce) heartBounce = false },
            )
            val heartHaptics = LocalHapticFeedback.current
            IconButton(
                onClick = {
                    val item = tappedItem()
                    if (item != null) {
                        heartBounce = true
                        heartHaptics.performHapticFeedback(
                            if (isFavorite) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn,
                        )
                        onToggleFavorite(item)
                    }
                },
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(R.drawable.ic_ms_favorite),
                    contentDescription = stringResource(R.string.favorite),
                    tint = if (isFavorite) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.graphicsLayer {
                        scaleX = heartScale
                        scaleY = heartScale
                    },
                )
            }
            val currentIsPrivate = currentItem?.uri?.let { PrivateVault.isPrivateUri(context, it) } == true
            IconButton(
                enabled = currentItem?.localExists == true && !currentIsPrivate,
                onClick = {
                    val item = tappedItem()
                    if (item != null && !PrivateVault.isPrivateUri(context, item.uri)) {
                        val uri = item.uri
                        val editIntent = Intent(Intent.ACTION_EDIT).apply {
                            setDataAndType(uri, context.contentResolver.getType(uri) ?: if (item.isVideo) "video/*" else "image/*")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                        }
                        try {
                            context.startActivity(Intent.createChooser(editIntent, context.getString(R.string.edit_with)))
                        } catch (_: Exception) {
                            Toast.makeText(context, context.getString(R.string.no_editor_available_on_device), Toast.LENGTH_SHORT).show()
                        }
                    }
                },
            ) {
                Icon(ImageVector.vectorResource(R.drawable.ic_ms_edit), contentDescription = stringResource(R.string.edit))
            }
            IconButton(
                onClick = { tappedItem()?.let(onDelete) },
            ) {
                Icon(ImageVector.vectorResource(R.drawable.ic_ms_delete), contentDescription = stringResource(R.string.delete))
            }
            Box {
                // On the toolbar's secondaryContainer: the primary colour.
                IconButton(
                    onClick = { onOpenMoreMenu(tappedItem()) },
                    colors = menuButtonColors(showMoreMenu, MaterialTheme.colorScheme.primary),
                ) {
                    Icon(ImageVector.vectorResource(R.drawable.ic_ms_more_vert), contentDescription = stringResource(R.string.more_options))
                }
                // A sheet, as the music player's song menu (it was a dropdown).
                val menuItem = menuFor ?: currentItem
                if (showMoreMenu && menuItem != null) {
                    fun close() { onDismissMoreMenu() }
                    ViewerMenuSheet(item = menuItem, title = renameText(menuItem).ifBlank { menuItem.name }, onDismiss = { close() }) {
                        if (menuItem.isVideo) {
                            // These open over the menu, so closing them comes back to it (as in the music player).
                            ViewerMenuOption(Icons.Outlined.Tune, stringResource(R.string.video_settings), onClick = onOpenVideoSettings)
                            ViewerMenuOption(ImageVector.vectorResource(R.drawable.ic_ms_info), stringResource(R.string.video_details), enabled = menuItem.localExists, onClick = onOpenVideoDetails)
                        }
                        // The download again, from the configure sheet.
                        if (onRedownload != null) {
                            ViewerMenuOption(Icons.Outlined.Refresh, stringResource(R.string.redownload), onClick = { close(); onRedownload(menuItem) })
                        }
                        // Comfort: a downloaded video's subtitles, and its audio tracks when it has dubs.
                        val tracks = pageTracks?.takeIf { it.first == menuItem.id }?.second
                        if (menuItem.isVideo && tracks != null) {
                            if (tracks.subtitles.isNotEmpty()) {
                                ViewerMenuOption(
                                    Icons.Outlined.Subtitles,
                                    stringResource(R.string.subtitles),
                                    value = tracks.subtitles.firstOrNull { it.selected }?.label ?: stringResource(R.string.subtitles_off_short),
                                    // One language: a tap turns it on or off (a picker with a
                                    // single choice in it was a step for nothing).
                                    onClick = {
                                        if (tracks.subtitles.size == 1) {
                                            tracks.selectSubtitles(if (tracks.subtitlesOff) tracks.subtitles.first() else null)
                                        } else {
                                            onOpenTrackPicker(androidx.media3.common.C.TRACK_TYPE_TEXT)
                                        }
                                    },
                                )
                            }
                            // Subtitles on: their timing, for ones out of sync.
                            if (!tracks.subtitlesOff) {
                                ViewerMenuOption(
                                    Icons.Outlined.AvTimer,
                                    stringResource(R.string.subtitle_timing),
                                    value = subtitleOffsetLabel(subtitleOffsetMs),
                                    onClick = {
                                        close()
                                        onStartSubtitleTiming()
                                    },
                                )
                            }
                            if (tracks.audio.size > 1) {
                                ViewerMenuOption(
                                    Icons.Outlined.Language,
                                    stringResource(R.string.audio_track),
                                    value = tracks.audio.firstOrNull { it.selected }?.label.orEmpty(),
                                    onClick = { onOpenTrackPicker(androidx.media3.common.C.TRACK_TYPE_AUDIO) },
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
                            } catch (_: Exception) {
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
                                } catch (_: Exception) {
                                    Toast.makeText(context, context.getString(R.string.no_app_available_to_set_wallpaper), Toast.LENGTH_SHORT).show()
                                }
                            })
                        }
                        ViewerMenuOption(ImageVector.vectorResource(R.drawable.ic_ms_edit), stringResource(R.string.rename), onClick = { close(); onOpenRenameDialog() })
                        extraMenuItems(menuItem) { close() }
                    }
                }
            }
        }
    }
}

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
internal fun ViewerFilmstripHost(
    galleryItems: List<GalleryItem>,
    filmstripGroups: Map<String, Triple<String, Int, List<GalleryItem>>>,
    groupKey: (GalleryItem) -> String,
    pagerState: PagerState,
    dismissPose: ViewerDismissPose,
    reducedMotion: Boolean,
    fileLeavingFor: String?,
    fileLeavingProgress: () -> Float,
    onPick: (GalleryItem) -> Unit,
    onScrub: (GalleryItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val liveFilmstrip by remember(galleryItems, filmstripGroups) {
        derivedStateOf {
            galleryItems.getOrNull(pagerState.currentPage)?.let { filmstripGroups[groupKey(it)] }
        }
    }
    val settledFilmstrip by remember(galleryItems, filmstripGroups) {
        derivedStateOf {
            galleryItems.getOrNull(pagerState.settledPage)?.let { filmstripGroups[groupKey(it)] }
        }
    }
    val stripsToShow = listOfNotNull(
        settledFilmstrip?.takeIf { it.first != liveFilmstrip?.first },
        liveFilmstrip,
    )
    if (stripsToShow.isEmpty()) return

    val liftPx = with(LocalDensity.current) { 24.dp.toPx() }
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
        for ((stripKey, groupStart, stripItems) in stripsToShow) {
            key(stripKey) {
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
                    snapshotFlow { dismissPose.hostFade <= 0.1f }.first { it }
                    // Let the newly composed Filmstrip finish its first measure/draw frame at
                    // alpha = 0 so composition cost never eats the opening frames of the spring.
                    withFrameNanos { it }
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
