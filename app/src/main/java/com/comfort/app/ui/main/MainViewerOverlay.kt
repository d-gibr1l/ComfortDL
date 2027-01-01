package com.comfort.app.ui.main

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.comfort.app.music.MusicPlayer
import com.comfort.app.ui.viewer.MediaViewerHost
import com.comfort.app.ui.viewer.MediaViewerRequest
import com.comfort.app.ui.viewer.PlayerViewPool
import com.comfort.app.ui.viewer.ViewerDismissPose
import com.comfort.app.ui.viewer.ViewerOrigin
import com.comfort.app.viewmodel.DownloadsViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
internal fun MainViewerOverlay(
    mediaViewer: MediaViewerRequest?,
    viewModel: DownloadsViewModel,
    viewerDelete: (Set<String>) -> Unit,
    viewerDeleteFromPhone: (Set<String>) -> Unit,
    pageSwipe: PageSwipeState,
    showQueueScreen: Boolean,
    selectedTab: Int,
    onClearMediaViewer: () -> Unit,
    onRedownload: (String) -> Unit,
) {
    val latestMediaViewer by rememberUpdatedState(mediaViewer)
    val latestShowQueueScreen by rememberUpdatedState(showQueueScreen)
    val latestSelectedTab by rememberUpdatedState(selectedTab)

    // Back out of the viewer follows the finger, as out of the Queue (predictive back). After the
    // pages' own handlers, so it's the one back reaches first; the viewer's own sheets and menus
    // are composed later still and close before it.
    val viewerBack = rememberBackRevealState(enabled = mediaViewer != null) {
        onClearMediaViewer(); ViewerOrigin.closed()
        // A video with sound paused the music: it plays on once the viewer is gone.
        MusicPlayer.resumeAfterInterruption()
    }
    // A video's player view built ahead, with the viewer shut: 2 s after the app comes up or the
    // viewer closes, at a quiet moment (PlayerViewPool), not as the next video opens.
    val poolContext = LocalContext.current
    val poolOwner = LocalLifecycleOwner.current
    LaunchedEffect(mediaViewer == null) {
        if (mediaViewer == null) PlayerViewPool.prepare(poolContext, poolOwner, 2000L)
    }
    // Shrinking back into a card: a swipe sideways turns the page then (the viewer's own touches
    // took it, and it was lost). The catcher over the viewer (below) takes the swipe, kept until
    // that swipe settles, past the viewer's going; the viewer fades out as the page moves.
    var viewerClosingNow by remember { mutableStateOf(false) }
    var viewerSwipeCatcher by remember { mutableStateOf(false) }
    LaunchedEffect(viewerClosingNow, pageSwipe.neighbor) {
        if (viewerClosingNow) viewerSwipeCatcher = true
        else if (pageSwipe.neighbor == null) viewerSwipeCatcher = false
    }
    // The media viewer over everything, the nav rail included (on a tablet it opened beside it).
    mediaViewer?.let { request ->
        // Opening: out of the tapped thumbnail (ViewerOrigin) — clipped to it and scaled down to
        // it, the Library showing around it, then grown to the whole screen. With no thumbnail to
        // grow from (Home's Recently downloaded, a notification): a fade in while scaling up a little.
        // Closing: back into the thumbnail of the item it shows then, the same way in reverse, when
        // that card is on the screen (otherwise the usual slide out).
        var viewerLook by remember(request) { mutableStateOf(ViewerOrigin.take(request.startId)) }
        val look = viewerLook
        val origin = look?.rect
        // The card's whole picture on the screen (its crop and parallax as the card showed it):
        // where the viewer's own picture starts and ends, so the card's copy fading over it lines
        // up with it (the viewer centred on the card instead, the two showed side by side, a
        // ghost of every pole and street light, through the fade).
        val pictureStart = look?.let { lk ->
            val pic = lk.picture ?: return@let null
            val src = lk.pictureSrc ?: return@let null
            if (src.width() <= 0f || pic.width <= 0) return@let null
            val k0 = lk.rect.width / src.width()
            Rect(
                lk.rect.left - src.left * k0, lk.rect.top - src.top * k0,
                lk.rect.left + (pic.width - src.left) * k0, lk.rect.top + (pic.height - src.top) * k0,
            )
        }
        val viewerDensity = LocalDensity.current.density
        val viewerOpen = remember(request) { Animatable(0f) }
        // Not shown while it waits to grow: the Library's own thumbnail stays as it is meanwhile
        // (shown, it sat there frozen, the video's first frame in place of the thumbnail).
        var viewerGrowing by remember(request) { mutableStateOf(false) }
        // Pulled down: where the picture is (the shrink back into the card starts from there).
        val dismissPose = remember(request) {
            ViewerDismissPose().apply {
                // Growing out of a card: the picture alone at first (its shape from the card's
                // own picture until the viewer knows it), the rest coming in at the end.
                if (origin != null) hostFade = 1f
                look?.picture?.takeIf { it.height > 0 }?.let { contentAspect = it.width.toFloat() / it.height }
            }
        }
        // The card's picture is the one in the viewer, by its shape. A carousel's card shows its
        // first picture: closing on another (a wide one, the first tall) lined it up with the
        // first one's whole picture, so it shrank to a strip inside the card, and the card's
        // copy fading in over it was stretched to its shape (recorded). Then the viewer's picture
        // covers the card, cropped to it, and the copy is the card's crop of its own picture.
        // By shape: a later picture of the same shape (a carousel of 3:4 photos) lines up with the
        // card's picture and crossfades into it as the first does, which looked right (told so).
        val cardIsThisPicture: () -> Boolean = {
            val pic = viewerLook?.picture
            val a = dismissPose.contentAspect
            pic != null && pic.height > 0 && (a <= 0f || kotlin.math.abs(pic.width.toFloat() / pic.height / a - 1f) < 0.03f)
        }
        LaunchedEffect(request) {
            // Let the initial composition/layout frame settle before starting the grow timer so
            // slow first-frame setup doesn't jump the animation forward — kept brief now that
            // off-screen neighbor pages and PlayerView spares don't compete with open.
            var last = withFrameNanos { it }
            val holdUntil = last + 150_000_000L
            var onTime = 0
            while (onTime < 2 && last < holdUntil) {
                val now = withFrameNanos { it }
                onTime = if (now - last < 22_000_000L) onTime + 1 else 0
                last = now
            }
            // Material's standard curve: an even start (a steep one put most of the growth into
            // the first frames, where a slow one shows most).
            viewerGrowing = true
            ViewerOrigin.stopVideos = false
            // The card's own thumbnail emptied (it's out in the viewer, as in Samsung's Gallery),
            // in the same frame its copy is first drawn over it.
            if (ViewerOrigin.viewingId == null) ViewerOrigin.viewingId = request.startId
            ViewerOrigin.cardHidden = true
            viewerOpen.animateTo(1f, tween(VIEWER_GROW_MS, easing = FastOutSlowInEasing)) { dismissPose.hostFade = viewerChromeHidden(value) }
            if (viewerOpen.value >= 1f) dismissPose.viewerSettled = true
        }
        val viewerScope = rememberCoroutineScope()
        // Gone at once (a page swiped to as it shrank back): faded out, not into a card that's
        // sliding away with its page.
        val viewerCut = remember(request) { Animatable(1f) }
        LaunchedEffect(request) {
            snapshotFlow { viewerGrowing && viewerOpen.targetValue == 0f }
                .collect { viewerClosingNow = it }
        }
        DisposableEffect(request) { onDispose { viewerClosingNow = false } }
        LaunchedEffect(request) {
            snapshotFlow { viewerClosingNow && pageSwipe.neighbor != null }.first { it }
            // The card shows its own picture again as its page moves; the videos stop.
            ViewerOrigin.cardHidden = false
            ViewerOrigin.stopVideos = true
            viewerCut.animateTo(0f, tween(VIEWER_CUT_MS))
        }
        // The thumbnail to shrink back into: the tab on the screen's (the Library's card, Home's
        // Recently downloaded). The Library stays composed behind the other tabs, so asking it from
        // Home took the viewer into its card, wherever that sat under Home (over Supported sources).
        val libraryCardFor: (String) -> ViewerOrigin.Look? = { id ->
            when {
                latestShowQueueScreen -> null
                latestSelectedTab == 1 -> ViewerOrigin.locate(id)
                latestSelectedTab == 0 -> ViewerOrigin.locateOnHome(id)
                else -> null
            }
        }
        val dismissInto: () -> Boolean = {
            val into = libraryCardFor(ViewerOrigin.viewingId ?: request.startId)
            if (into == null) false else {
                viewerLook = into
                viewerGrowing = true
                dismissPose.viewerSettled = false
                // Pinched and turned: it turns back upright in step with the shrink, the host
                // turning it (its outline with it), the shorter way round.
                val turnFrom = ((dismissPose.turn % 360f + 540f) % 360f) - 180f
                viewerScope.launch {
                    try {
                        viewerOpen.animateTo(0f, tween(VIEWER_DRAG_SHRINK_MS, easing = FastOutSlowInEasing)) {
                            // Handed over once the shrink has started: at its first frame (still 1)
                            // the host's layer does nothing, so turning off MediaViewerScreen's
                            // clip early flashed sharp 90° square corners on release (recorded).
                            if (value < 1f) {
                                dismissPose.hostShrinking = true
                                if (turnFrom != 0f) {
                                    dismissPose.hostTurns = true
                                    dismissPose.turn = turnFrom * value
                                }
                            }
                            dismissPose.hostFade = viewerChromeHidden(value)
                            if (value < VIEWER_STOP_VIDEOS_AT) ViewerOrigin.stopVideos = true
                        }
                        if (latestMediaViewer == request) {
                            // Reveal the underlying Library card one frame before disposing the
                            // viewer (the opaque thumbnail copy sits pixel-matched over it at p=0),
                            // splitting RecyclerView invalidation from MediaViewerHost teardown.
                            ViewerOrigin.cardHidden = false
                            withFrameNanos { }
                            if (latestMediaViewer == request) {
                                onClearMediaViewer(); ViewerOrigin.closed()
                                MusicPlayer.resumeAfterInterruption()
                            }
                        }
                    } finally {
                        dismissPose.hostShrinking = false
                    }
                }
                true
            }
        }
        val viewingId = ViewerOrigin.viewingId ?: request.startId
        val vanishOnHomeBack = latestSelectedTab == 0 && !latestShowQueueScreen && libraryCardFor(viewingId) == null
        var vanishClosing by remember(request) { mutableStateOf(false) }
        val vanishBackProgress = remember(request) { Animatable(0f) }
        var vanishBackFromRight by remember(request) { mutableStateOf(false) }
        fun requestHomeVanish() {
            if (vanishClosing) return
            vanishClosing = true
            viewerScope.launch {
                viewerLook = null
                viewerGrowing = true
                dismissPose.hostFade = 0f
                ViewerOrigin.cardHidden = false
                viewerOpen.animateTo(0f, tween(200, easing = FastOutLinearInEasing)) {
                    if (value < VIEWER_STOP_VIDEOS_AT) ViewerOrigin.stopVideos = true
                }
                ViewerOrigin.stopVideos = true
                if (latestMediaViewer == request) {
                    onClearMediaViewer()
                    ViewerOrigin.closed()
                    MusicPlayer.resumeAfterInterruption()
                }
            }
        }
        // Matches ComicReaderHost's inward predictive back + vanish when opened from Home's
        // Recently downloaded and scrolled to an item not among its visible cards.
        PredictiveBackHandler(enabled = vanishOnHomeBack || vanishClosing) { progressFlow ->
            try {
                progressFlow.collect { event ->
                    if (!vanishClosing) {
                        vanishBackFromRight = event.swipeEdge == BackEventCompat.EDGE_RIGHT
                        vanishBackProgress.snapTo(event.progress.coerceIn(0f, 1f))
                    }
                }
                requestHomeVanish()
            } catch (_: kotlinx.coroutines.CancellationException) {
                if (!vanishClosing) {
                    vanishBackProgress.animateTo(
                        targetValue = 0f,
                        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
                    )
                }
            }
        }
        DisposableEffect(request) {
            viewerBack.closeInto = closeInto@{
                val into = libraryCardFor(ViewerOrigin.viewingId ?: request.startId)
                if (into == null) {
                    // No card to shrink into: Back slides the viewer away as a page, and it's gone
                    // at the end. The videos stop now, as the slide starts: still playing when
                    // the viewer went, their release held the screen still (as the shrink's did).
                    ViewerOrigin.stopVideos = true
                    return@closeInto null
                }
                val shrink: suspend () -> Unit = {
                    viewerLook = into
                    viewerGrowing = true
                    dismissPose.viewerSettled = false
                    try {
                        viewerOpen.animateTo(0f, tween(VIEWER_SHRINK_MS, easing = FastOutSlowInEasing)) {
                            if (value < 1f) dismissPose.hostShrinking = true
                            dismissPose.hostFade = viewerChromeHidden(value)
                            if (value < VIEWER_STOP_VIDEOS_AT) ViewerOrigin.stopVideos = true
                        }
                        ViewerOrigin.cardHidden = false
                        withFrameNanos { }
                    } finally {
                        dismissPose.hostShrinking = false
                    }
                }
                shrink
            }
            onDispose { viewerBack.closeInto = null }
        }
        // Behind the growing picture: the viewer's background coming in (going, as it shrinks
        // back), all over the screen; none when it was pulled down (already gone then).
        val navFloor = NavFloor(
            with(LocalDensity.current) { navBarClearance().toPx() },
            MaterialTheme.colorScheme.background,
        )
        if (origin != null && !vanishClosing && vanishBackProgress.value <= 0.001f) {
            val scrimColor = MaterialTheme.colorScheme.surfaceContainerLowest
            Canvas(Modifier.fillMaxSize()) {
                val p = viewerOpen.value
                if (!viewerGrowing || p >= 1f) return@Canvas
                val a = p * (1f - dismissPose.dragFade(density)) * viewerCut.value
                if (a > 0f) drawRect(scrimColor, alpha = a)
            }
        } else {
            Canvas(Modifier.fillMaxSize()) {
                val p = viewerOpen.value.coerceIn(0f, 1f)
                val back = vanishBackProgress.value.coerceIn(0f, 1f)
                if (!viewerGrowing || (p >= 0.999f && back <= 0.001f)) return@Canvas
                val a = (0.55f * p * (1f - back * 0.5f) * viewerCut.value).coerceIn(0f, 1f)
                if (a > 0f) drawRect(Color.Black, alpha = a)
            }
        }
        val viewerNavPillHole = remember { Path() }
        val pictureCornersBuf = remember { FloatArray(2) }
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = viewerCut.value }
                // A card partly behind the nav pill: grown out from behind it, gone back in behind
                // it (the pill's shape cut out, sliding down off the screen as it grows).
                .drawWithContent {
                    val p = viewerOpen.value
                    val layerBounds = if (origin != null && viewerGrowing && p < 1f && (!dismissPose.hostTurns || dismissPose.turn == 0f)) {
                        viewerFrame(origin, size.width, size.height, p, dismissPose, density, pictureStart?.takeIf { cardIsThisPicture() }).box
                    } else null
                    withoutNavPill(look, p, viewerGrowing, navFloor, viewerNavPillHole, layerBounds) { this@drawWithContent.drawContent() }
                }
                .graphicsLayer {
                    // Waiting: all but invisible, not invisible: at 0 it isn't drawn at all, and
                    // its first, slow draws (the video's view) came in the growth instead, which
                    // stood still for 60 ms and then jumped.
                    val waiting = !viewerGrowing
                    val p = viewerOpen.value
                    val back = vanishBackProgress.value.coerceIn(0f, 1f)
                    if (p >= 1f && back <= 0.001f) return@graphicsLayer
                    val w = size.width
                    val h = size.height
                    if (waiting) alpha = 0.004f
                    if (origin == null || vanishClosing || back > 0.001f || w <= 0f || h <= 0f) {
                        alpha = if (waiting) 0.004f else p
                        val enterScale = 0.93f + 0.07f * p
                        val backScale = 1f - 0.12f * back
                        val s = enterScale * backScale
                        scaleX = s
                        scaleY = s
                        translationY = (1f - p) * 28.dp.toPx()
                        val dir = if (vanishBackFromRight) -1f else 1f
                        translationX = back * 24.dp.toPx() * dir
                        if (!waiting && (p < 0.999f || back > 0.001f)) {
                            shape = RoundedCornerShape(((1f - p) * 44f + back * 44f).coerceAtMost(48f).dp)
                            clip = true
                        }
                        return@graphicsLayer
                    }
                    // The whole viewer scaled to cover the thumbnail, centred on it, and clipped
                    // to it; both eased out to the full screen (or, pulled down, to where the
                    // picture was let go: the viewer's own pull is inside this layer, so it's
                    // taken out of it here).
                    val f = viewerFrame(origin, w, h, p, dismissPose, density, pictureStart?.takeIf { cardIsThisPicture() })
                    val s = f.scale / f.pullScale
                    val tx = f.left - f.scale * f.pullLeft / f.pullScale
                    val ty = f.top - f.scale * f.pullTop / f.pullScale
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = s
                    scaleY = s
                    translationX = tx
                    translationY = ty
                    // Pinched and turned, going back into its card: turned about the box's centre.
                    val turn = if (dismissPose.hostTurns) dismissPose.turn else 0f
                    rotationZ = turn
                    if (turn != 0f) {
                        val r = Math.toRadians(turn.toDouble())
                        val cos = kotlin.math.cos(r).toFloat()
                        val sin = kotlin.math.sin(r).toFloat()
                        val c = f.box.center
                        val dx = tx - c.x
                        val dy = ty - c.y
                        translationX = c.x + dx * cos - dy * sin
                        translationY = c.y + dx * sin + dy * cos
                    }
                    // The visible part, on the screen: the thumbnail's rect growing to the screen.
                    val box = f.box
                    // In the layer's own (unscaled) space.
                    val clipRect = Rect((box.left - tx) / s, (box.top - ty) / s, (box.right - tx) / s, (box.bottom - ty) / s)
                    // The thumbnail's own corners (the list's arch), kept in proportion as it grows
                    // (an arch the whole way, a big one), squared off only near the end.
                    // Top half of the arch via hardware Outline.setRoundRect (bottom corners pushed
                    // below clipRect.bottom; paired with the second hardware clip below when
                    // top != bottom, avoiding Outline.setPath stencil masks & path-atlas stalls).
                    val (topR, bottomR) = viewerArchRadii(look, origin, box.width, p)
                    val (rt, rb) = clampedArchRadii(clipRect, (topR + f.pullCorner * p) / s, (bottomR + f.pullCorner * p) / s)
                    clip = true
                    shape = if (kotlin.math.abs(rt - rb) < 0.5f) {
                        UniformRoundRectShape(clipRect.left, clipRect.top, clipRect.right, clipRect.bottom, rt)
                    } else {
                        UniformRoundRectShape(clipRect.left, clipRect.top, clipRect.right, clipRect.bottom + rt, rt)
                    }
                }
                .graphicsLayer {
                    val p = viewerOpen.value
                    if (p >= 1f || origin == null || size.width <= 0f || size.height <= 0f) {
                        clip = false
                        return@graphicsLayer
                    }
                    val f = viewerFrame(origin, size.width, size.height, p, dismissPose, density, pictureStart?.takeIf { cardIsThisPicture() })
                    val s = f.scale / f.pullScale
                    val tx = f.left - f.scale * f.pullLeft / f.pullScale
                    val ty = f.top - f.scale * f.pullTop / f.pullScale
                    val box = f.box
                    val clipRect = Rect((box.left - tx) / s, (box.top - ty) / s, (box.right - tx) / s, (box.bottom - ty) / s)
                    val (topR, bottomR) = viewerArchRadii(look, origin, box.width, p)
                    val (rt, rb) = clampedArchRadii(clipRect, (topR + f.pullCorner * p) / s, (bottomR + f.pullCorner * p) / s)
                    if (kotlin.math.abs(rt - rb) < 0.5f) {
                        clip = false
                    } else {
                        clip = true
                        shape = UniformRoundRectShape(clipRect.left, clipRect.top - rb, clipRect.right, clipRect.bottom, rb)
                    }
                }
                .predictiveBackReveal(viewerBack)
                // The mini player stays under it now: no touch reaches it through the viewer.
                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
        ) {
            // A new request (a download's notification tapped while the viewer was already up)
            // builds it afresh: kept, its pager stayed on the item it had, and the video playing
            // before went on playing (reported).
            key(request) {
            MediaViewerHost(
                request, viewModel,
                requestDelete = viewerDelete,
                requestDeleteFromPhone = viewerDeleteFromPhone,
                // Its back arrow: the viewer slides out, as a page does from its back button
                // (viewerBack's onBack closes it, and the music a video paused plays on).
                onClose = { if (vanishOnHomeBack) requestHomeVanish() else viewerBack.animateBack() },
                // Pulled down and away: it's already off the screen.
                onDismissed = {
                    onClearMediaViewer(); ViewerOrigin.closed()
                    MusicPlayer.resumeAfterInterruption()
                },
                dismissPose = dismissPose,
                onDismissInto = dismissInto,
                usePageBack = vanishOnHomeBack,
                pictureCorners = { w, h ->
                    val o = origin
                    val lk = look
                    val p = viewerOpen.value
                    if (o == null || lk == null || !viewerGrowing || p >= 1f) null else {
                        val f = viewerFrame(o, w, h, p, dismissPose, viewerDensity, pictureStart?.takeIf { cardIsThisPicture() })
                        val (topR, bottomR) = viewerArchRadii(lk, o, f.box.width, p)
                        val topU = (topR + f.pullCorner * p) / f.scale
                        val bottomU = (bottomR + f.pullCorner * p) / f.scale
                        if (topU < 0.5f && bottomU < 0.5f) null else {
                            // Only needed when the outer clip box extends past the picture's fitted
                            // rect (letterboxed/pillarboxed media); when clipRect lies completely
                            // inside contentRect, the outer clip already clips the exact corners.
                            val s = f.scale / f.pullScale
                            val tx = f.left - f.scale * f.pullLeft / f.pullScale
                            val ty = f.top - f.scale * f.pullTop / f.pullScale
                            val c = dismissPose.contentRect(w, h)
                            val clipL = (f.box.left - tx) / s
                            val clipT = (f.box.top - ty) / s
                            val clipR = (f.box.right - tx) / s
                            val clipB = (f.box.bottom - ty) / s
                            val escapes = clipL < c.left - 0.5f || clipR > c.right + 0.5f || clipT < c.top - 0.5f || clipB > c.bottom + 0.5f
                            if (!escapes) null else {
                                pictureCornersBuf[0] = topU
                                pictureCornersBuf[1] = bottomU
                                pictureCornersBuf
                            }
                        }
                    }
                },
                // Re-download: the viewer closes and the link's configure sheet opens.
                onRedownload = { url ->
                    onClearMediaViewer(); ViewerOrigin.closed()
                    onRedownload(url)
                },
            )
            }
        }
        // Over it as it starts to grow: the thumbnail itself, the same picture framed the same
        // way, in the same growing outline, fading out over the first part of the growth. The
        // viewer's own first frame (a video's first picture) differs from the thumbnail: grown
        // without it, the tile's picture changed at the tap.
        val thumbPicture = look?.picture
        val thumbSrc = look?.pictureSrc
        if (origin != null && thumbPicture != null && thumbSrc != null) {
            val img = remember(thumbPicture) { thumbPicture.asImageBitmap() }
            val copyNavPillHole = remember { Path() }
            val copyFadeEnd = if (cardIsThisPicture()) VIEWER_COPY_FADE_MATCH else VIEWER_COPY_FADE
            Canvas(
                Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        if (!viewerGrowing) return@drawWithContent
                        val p = viewerOpen.value
                        val a = (1f - p / copyFadeEnd).coerceIn(0f, 1f)
                        if (a <= 0f) return@drawWithContent
                        val f = viewerFrame(origin, size.width, size.height, p, dismissPose, density, pictureStart?.takeIf { cardIsThisPicture() })
                        val copyBounds = if (!dismissPose.hostTurns || dismissPose.turn == 0f) f.box else null
                        withoutNavPill(look, p, true, navFloor, copyNavPillHole, copyBounds) {
                            this@drawWithContent.drawContent()
                        }
                    }
                    .graphicsLayer {
                        val p = viewerOpen.value
                        val a = if (viewerGrowing) (1f - p / copyFadeEnd).coerceIn(0f, 1f) else 0f
                        if (a <= 0f || size.width <= 0f || size.height <= 0f) {
                            clip = false
                            return@graphicsLayer
                        }
                        val f = viewerFrame(origin, size.width, size.height, p, dismissPose, density, pictureStart?.takeIf { cardIsThisPicture() })
                        val box = f.box
                        val turn = if (dismissPose.hostTurns) dismissPose.turn else 0f
                        rotationZ = turn
                        if (turn != 0f) {
                            transformOrigin = TransformOrigin(
                                box.center.x / size.width,
                                box.center.y / size.height,
                            )
                        }
                        val (topR, bottomR) = viewerArchRadii(look, origin, box.width, p)
                        val (rt, rb) = clampedArchRadii(box, topR + f.pullCorner * p, bottomR + f.pullCorner * p)
                        clip = true
                        shape = if (kotlin.math.abs(rt - rb) < 0.5f) {
                            UniformRoundRectShape(box.left, box.top, box.right, box.bottom, rt)
                        } else {
                            UniformRoundRectShape(box.left, box.top, box.right, box.bottom + rt, rt)
                        }
                    }
                    .graphicsLayer {
                        val p = viewerOpen.value
                        val a = if (viewerGrowing) (1f - p / copyFadeEnd).coerceIn(0f, 1f) else 0f
                        if (a <= 0f || size.width <= 0f || size.height <= 0f) {
                            clip = false
                            return@graphicsLayer
                        }
                        val f = viewerFrame(origin, size.width, size.height, p, dismissPose, density, pictureStart?.takeIf { cardIsThisPicture() })
                        val box = f.box
                        val (topR, bottomR) = viewerArchRadii(look, origin, box.width, p)
                        val (rt, rb) = clampedArchRadii(box, topR + f.pullCorner * p, bottomR + f.pullCorner * p)
                        if (kotlin.math.abs(rt - rb) < 0.5f) {
                            clip = false
                        } else {
                            clip = true
                            shape = UniformRoundRectShape(box.left, box.top - rb, box.right, box.bottom, rb)
                        }
                    },
            ) {
                if (!viewerGrowing) return@Canvas
                val p = viewerOpen.value
                val a = (1f - p / copyFadeEnd).coerceIn(0f, 1f)
                if (a <= 0f) return@Canvas
                val w = size.width
                val h = size.height
                val f = viewerFrame(origin, w, h, p, dismissPose, density, pictureStart?.takeIf { cardIsThisPicture() })
                val box = f.box
                // Over the viewer's own picture all the way (the viewer starts where the card had
                // its picture: viewerFrame), so the two are one over the other as it fades.
                val pic = dismissPose.contentRect(w, h)
                val picL = f.left + f.scale * pic.left
                val picT = f.top + f.scale * pic.top
                val picW = f.scale * pic.width
                val picH = f.scale * pic.height
                if (cardIsThisPicture()) {
                    drawImage(
                        img,
                        dstOffset = IntOffset(kotlin.math.round(picL).toInt(), kotlin.math.round(picT).toInt()),
                        dstSize = IntSize(kotlin.math.round(picW).toInt().coerceAtLeast(1), kotlin.math.round(picH).toInt().coerceAtLeast(1)),
                        alpha = a * viewerCut.value,
                        filterQuality = FilterQuality.Low,
                    )
                } else {
                    // Another shape than the card's picture (see cardIsThisPicture): the card's
                    // picture filling the outline, crossfading with the viewer's (cropped to
                    // the outline too). As the card crops it (thumbSrc, its parallax with it):
                    // cropped about the centre instead, it ended a little off the card's and
                    // snapped to it (told so). The same part, widened or narrowed to the
                    // outline's shape about its centre while the two differ.
                    val k = maxOf(box.width / thumbSrc.width(), box.height / thumbSrc.height())
                    val sw = (box.width / k).coerceIn(1f, img.width.toFloat())
                    val sh = (box.height / k).coerceIn(1f, img.height.toFloat())
                    val sx = (thumbSrc.centerX() - sw / 2f).coerceIn(0f, img.width - sw)
                    val sy = (thumbSrc.centerY() - sh / 2f).coerceIn(0f, img.height - sh)
                    drawImage(
                        img,
                        srcOffset = IntOffset(kotlin.math.round(sx).toInt(), kotlin.math.round(sy).toInt()),
                        srcSize = IntSize(sw.toInt(), sh.toInt()),
                        dstOffset = IntOffset(kotlin.math.round(box.left).toInt(), kotlin.math.round(box.top).toInt()),
                        dstSize = IntSize(kotlin.math.round(box.width).toInt().coerceAtLeast(1), kotlin.math.round(box.height).toInt().coerceAtLeast(1)),
                        alpha = a * viewerCut.value,
                        filterQuality = FilterQuality.Low,
                    )
                }
            }
        }
    }
    // Over the viewer while it shrinks back, and after it until a swipe begun on it settles: a
    // sideways swipe turns the page (viewerSwipeCatcher); a tap does nothing.
    if (viewerSwipeCatcher) {
        Box(Modifier.fillMaxSize().pageSwipeArea(pageSwipe).pageSwipeEdges(pageSwipe, zone = 10_000.dp))
    }
}

/** How long the viewer takes to grow out of its thumbnail, and to shrink back into it. */
private const val VIEWER_GROW_MS = 450
private const val VIEWER_SHRINK_MS = 420
/** A page swiped to as the viewer shrank back: how quickly it fades out. */
private const val VIEWER_CUT_MS = 120
/** Shrinking back, how far from the card the videos stop (ViewerOrigin.stopVideos): their last
 * frame held while it fades into the card's picture. */
private const val VIEWER_STOP_VIDEOS_AT = 0.3f
/** Pulled down and let go: quicker, as in Samsung's Gallery (it's partly there already). */
private const val VIEWER_DRAG_SHRINK_MS = 300

/**
 * Growing (or shrinking) between its card and the screen, how far the background and the bars
 * are gone: all the way at first, only the picture growing into its place (as in Samsung's
 * Gallery), coming in over the last third.
 */
internal fun viewerChromeHidden(p: Float): Float {
    val k = ((p - 0.65f) / 0.35f).coerceIn(0f, 1f)
    return 1f - k * k * (3f - 2f * k)
}

/**
 * Where the full-screen viewer is drawn at [p] (0 the thumbnail, 1 the screen), on the screen:
 * its scale and top left, and the visible box; at 1, where it was pulled down to ([pose]).
 */
private class ViewerFrame(
    val scale: Float, val left: Float, val top: Float, val box: Rect,
    val pullScale: Float, val pullLeft: Float, val pullTop: Float, val pullCorner: Float,
)

private fun viewerFrame(
    origin: Rect,
    w: Float,
    h: Float,
    p: Float,
    pose: ViewerDismissPose,
    density: Float,
    /** The card's whole picture on the screen, when the card gave its picture (see pictureStart). */
    start: Rect? = null,
): ViewerFrame {
    val k = pose.scale(density)
    val pl = pose.left(w, density)
    val pt = pose.top(h, density)
    // At 1: the part of it showing, on the screen (pulled down, the picture alone).
    val vis = pose.visibleRect(w, h, density)
    // At 0: the picture itself (its fitted box in the viewer) covering the thumbnail, centred on
    // it. Covering with the whole screen instead, a wide video (fitted to the screen's width) came
    // down narrower than the tile and a third of its height, and landed in it as a flat strip.
    val c = pose.contentRect(w, h)
    // With the card's picture: the viewer's exactly over it (its crop and parallax).
    val s0 = if (start != null) start.width / c.width else maxOf(origin.width / c.width, origin.height / c.height)
    val at = start?.center ?: origin.center
    val q = 1f - p
    return ViewerFrame(
        scale = s0 + (k - s0) * p,
        left = (at.x - s0 * c.center.x) * q + pl * p,
        top = (at.y - s0 * c.center.y) * q + pt * p,
        box = Rect(
            origin.left * q + (pl + k * vis.left) * p, origin.top * q + (pt + k * vis.top) * p,
            origin.right * q + (pl + k * vis.right) * p, origin.bottom * q + (pt + k * vis.bottom) * p,
        ),
        pullScale = k, pullLeft = pl, pullTop = pt, pullCorner = pose.cornerPx(density),
    )
}

/** How far into the growth the thumbnail's own picture is gone (shrinking: where it comes back).
 * Kept crisp so the viewer and the thumbnail copy don't double-draw for most of the zoom; even
 * shorter when the card already holds the exact same picture as the viewer. */
private const val VIEWER_COPY_FADE = 0.28f
private const val VIEWER_COPY_FADE_MATCH = 0.16f

/** How far into the lift-off the List card's uneven arch relaxes into equal rounded corners, so
 * the remaining ~72% of opening and closing runs on a single fast hardware RoundRect clip. */
private const val VIEWER_ARCH_RELAX_AT = 0.28f

/**
 * The growing outline's top and bottom corner radii, on the screen, for a box [boxWidth] wide at
 * [p] (0 the thumbnail, 1 the whole screen): starts as the exact arch on the list card, relaxes
 * smoothly into uniform rounded corners over the first [VIEWER_ARCH_RELAX_AT] of lift-off, and
 * flattens evenly to square as it reaches the screen's edges.
 */
internal fun viewerArchRadii(
    look: ViewerOrigin.Look,
    origin: Rect,
    boxWidth: Float,
    p: Float,
): Pair<Float, Float> {
    val t = p.coerceIn(0f, 1f)
    val keep = 1f - t
    val perPx = boxWidth / origin.width * keep
    val u = (t / VIEWER_ARCH_RELAX_AT).coerceIn(0f, 1f)
    val relax = u * u * (3f - 2f * u)
    val effectiveTop = look.bottomRadius + (look.topRadius - look.bottomRadius) * (1f - relax)
    return effectiveTop * perPx to look.bottomRadius * perPx
}

/** Clamps asymmetric top/bottom arch radii to match Skia's RoundRect scaling for [rect], so
 * decomposing an arch into two overlapping uniform-radius hardware `Outline.setRoundRect` clips
 * is geometrically identical to `RoundRect(rect, top, top, bottom, bottom)`. */
internal fun clampedArchRadii(
    rect: Rect,
    topRadius: Float,
    bottomRadius: Float,
): Pair<Float, Float> {
    val halfW = (rect.width / 2f).coerceAtLeast(0f)
    val h = rect.height.coerceAtLeast(0f)
    var rt = topRadius.coerceIn(0f, halfW)
    var rb = bottomRadius.coerceIn(0f, halfW)
    val sum = rt + rb
    if (sum > h && sum > 0f) {
        val k = h / sum
        rt *= k
        rb *= k
    }
    return rt to rb
}

/** Uniform-radius RoundRect shape hitting Android's hardware `Outline.setRoundRect` fast-path
 * instead of `Outline.setPath` stencil masks and per-frame GPU path-atlas tessellation. */
internal data class UniformRoundRectShape(
    private val left: Float,
    private val top: Float,
    private val right: Float,
    private val bottom: Float,
    private val radius: Float,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ) = Outline.Rounded(
        RoundRect(
            left, top, right, bottom,
            CornerRadius(radius),
        ),
    )
}
