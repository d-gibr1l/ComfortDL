package com.comfort.app.ui.main

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import com.comfort.app.music.MusicState
import com.comfort.app.ui.music.CoverFlight
import com.comfort.app.ui.music.MiniPlayer
import com.comfort.app.ui.music.NowPlayingScreen
import com.comfort.app.ui.music.isSheetMorphActive
import com.comfort.app.ui.music.openBackdropAlpha
import com.comfort.app.ui.music.openControlsAlpha
import com.comfort.app.ui.music.sheetBackdropAlpha
import com.comfort.app.ui.music.sheetBottomProgress
import com.comfort.app.ui.music.sheetControlsAlpha
import com.comfort.app.ui.music.sheetEdgeProgress
import com.comfort.app.ui.music.sheetShadowElevationDp
import com.comfort.app.ui.music.shouldExpandSheet
import com.comfort.app.ui.viewer.ViewerOrigin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class PlayerOpenMode { COVER_FLIGHT, FIRST_FALLBACK, SLIDE_UP }

private val SheetEase = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** Single source of truth for the continuous Mini Player <-> Now Playing morphing sheet. */
@Stable
internal class PlayerSheetController(private val scope: CoroutineScope) {
    val progress = Animatable(0f)
    var dragging by mutableStateOf(false)
    var draggingFromMini by mutableStateOf(false)
    var morphSuppressed by mutableStateOf(false)
    var openMode by mutableStateOf(PlayerOpenMode.SLIDE_UP)
    var targetOpen by mutableStateOf(false)

    val activeMorph: Boolean by derivedStateOf { isSheetMorphing(openMode, targetOpen) }

    private var settleJob: Job? = null
    private var dragProgress = 0f

    val canMorph: Boolean
        get() = CoverFlight.miniPlayerNext &&
            CoverFlight.miniBar != null &&
            CoverFlight.miniCover != null &&
            CoverFlight.sheetCover != null &&
            !morphSuppressed

    fun isSheetMorphing(playerOpenMode: PlayerOpenMode, playerTargetOpen: Boolean): Boolean =
        isSheetMorphActive(
            canMorph = canMorph,
            dragging = dragging,
            progress = progress.value,
            isSlideUpMode = playerOpenMode == PlayerOpenMode.SLIDE_UP,
            targetOpen = playerTargetOpen,
        )

    fun cancelSettle() {
        settleJob?.cancel()
        settleJob = null
    }

    fun onDragStart(fromMini: Boolean) {
        cancelSettle()
        dragProgress = progress.value
        dragging = true
        draggingFromMini = fromMini
    }

    fun onDragDelta(deltaY: Float, fallbackHeightPx: Float) {
        val travel = (CoverFlight.miniBar?.top?.takeIf { it > 1f } ?: fallbackHeightPx).coerceAtLeast(1f)
        dragProgress = (dragProgress - deltaY / travel).coerceIn(0f, 1f)
        val next = dragProgress
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (dragging) progress.snapTo(next)
        }
    }

    fun onDragEnd(
        velocityY: Float,
        wasOpen: Boolean,
        velocityThresholdPx: Float,
        reducedMotion: Boolean,
        onTargetChange: (Boolean) -> Unit,
    ) {
        dragging = false
        draggingFromMini = false
        val expand = shouldExpandSheet(dragProgress, velocityY, wasOpen, velocityThresholdPx)
        openMode = PlayerOpenMode.SLIDE_UP
        targetOpen = expand
        onTargetChange(expand)
        animateTo(expand, reducedMotion)
    }

    fun onDragCancel(wasOpen: Boolean, reducedMotion: Boolean) {
        dragging = false
        draggingFromMini = false
        animateTo(wasOpen, reducedMotion)
    }

    fun animateTo(open: Boolean, reducedMotion: Boolean, onDone: (() -> Unit)? = null) {
        cancelSettle()
        val target = if (open) 1f else 0f
        val dist = abs(target - progress.value)
        val baseMs = if (reducedMotion) 180f else if (open) 360f else 350f
        val durationMs = if (reducedMotion) 180 else (baseMs * dist).roundToInt().coerceIn(180, 360)
        settleJob = scope.launch {
            progress.animateTo(
                targetValue = target,
                animationSpec = tween(durationMillis = durationMs, easing = SheetEase),
            )
            onDone?.invoke()
        }
    }
}

@Composable
internal fun rememberPlayerSheetController(): PlayerSheetController {
    val scope = rememberCoroutineScope()
    return remember(scope) { PlayerSheetController(scope) }
}

private class MorphSheetShape(
    private val progress: () -> Float,
    private val cornerPx: Float,
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val mini = CoverFlight.miniBar ?: return Outline.Rectangle(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
        val p = progress().coerceIn(0f, 1f)
        val edgeT = sheetEdgeProgress(p)
        val bottomT = sheetBottomProgress(p)
        val top = lerp(mini.top, 0f, p)
        val bottom = lerp(mini.bottom, size.height, bottomT)
        val left = lerp(mini.left, 0f, edgeT)
        val right = lerp(mini.right, size.width, edgeT)
        val r = lerp(cornerPx, 0f, edgeT)
        return Outline.Rounded(
            RoundRect(
                left = left,
                top = top,
                right = right,
                bottom = bottom,
                cornerRadius = CornerRadius(r, r),
            ),
        )
    }
}

// Just above the navigation pill (or the bottom edge, beside a rail), on every page.
@Composable
internal fun BoxScope.MainMiniPlayerHost(
    showMiniPlayer: Boolean,
    showNowPlaying: Boolean,
    playerDragged: Boolean,
    miniPlayerNext: Boolean,
    miniPlayerByPage: Boolean,
    useNavRail: Boolean,
    selectedTab: Int,
    outgoingTab: Int?,
    tabBack: BackRevealState,
    sheetController: PlayerSheetController,
    rootHeightPx: () -> Float,
    reducedMotion: Boolean,
    velocityThresholdPx: Float,
    onOpen: () -> Unit,
    onDragTargetChange: (Boolean) -> Unit,
) {
    val morphingNow = sheetController.activeMorph
    AnimatedVisibility(
        // Also under Now Playing while it's dragged down towards it, or riding on top during morph.
        visible = showMiniPlayer || (morphingNow && miniPlayerNext) || (showNowPlaying && playerDragged && miniPlayerNext),
        // Shown by the page: it fades in with the page itself (the alpha below), nothing of its own.
        // Or there at once under the closing player, when its cover flies into this one.
        enter = if (miniPlayerByPage || showNowPlaying || morphingNow || CoverFlight.flight != null) EnterTransition.None
            else slideInVertically { it } + fadeIn(),
        // Gone at once: it has already faded with the page (the alpha below). A fade of its own,
        // started as the page change ended, brought it back at full for a moment first.
        exit = if (miniPlayerByPage || showNowPlaying || morphingNow) ExitTransition.None
            else slideOutVertically { it } + fadeOut(),
        modifier = Modifier
            .zIndex(if (morphingNow) 2f else 0f)
            .align(Alignment.BottomCenter)
            .padding(
                start = if (useNavRail) 80.dp else 0.dp,
                bottom = navBarOnlyClearance() - if (useNavRail) 0.dp else 8.dp,
            )
            .padding(horizontal = 16.dp)
            .widthIn(max = CONTENT_MAX_WIDTH)
            // Library-only (miniPlayerByPage): it fades with the Library page, frame for frame, as
            // Home is opened or a back swipe drags it — it stayed up over Home for ~200 ms before,
            // since the page counts as left only once that transition is over.
            // Read as it's drawn: in the frame the page change lands, it's no longer the Library
            // and draws nothing, though it's only removed in the next frame (it flashed back).
            // Leaving the Library for another tab (Settings): that page fades in over it, so this
            // fades out as it does, rather than going before the Library has.
            .graphicsLayer {
                if (miniPlayerByPage && !sheetController.activeMorph) alpha = when {
                    selectedTab == 1 -> tabBack.frontAlpha.value
                    outgoingTab == 1 -> 1f - tabBack.frontAlpha.value
                    else -> 0f
                }
            },
    ) {
        val boundsReady = (transition.currentState == EnterExitState.Visible &&
            transition.targetState == EnterExitState.Visible) || CoverFlight.flight != null
        MiniPlayer(
            onOpen = onOpen,
            morphProgress = { sheetController.progress.value },
            isMorphing = { sheetController.activeMorph },
            canRecordBounds = boundsReady,
            onDragStart = {
                if (sheetController.canMorph) {
                    sheetController.onDragStart(fromMini = true)
                } else {
                    onOpen()
                }
            },
            onDragDelta = { deltaY ->
                if (sheetController.dragging && sheetController.draggingFromMini) {
                    sheetController.onDragDelta(deltaY, rootHeightPx())
                }
            },
            onDragEnd = { velocityY ->
                if (sheetController.dragging && sheetController.draggingFromMini) {
                    sheetController.onDragEnd(
                        velocityY = velocityY,
                        wasOpen = false,
                        velocityThresholdPx = velocityThresholdPx,
                        reducedMotion = reducedMotion,
                        onTargetChange = onDragTargetChange,
                    )
                }
            },
            onDragCancel = {
                if (sheetController.dragging && sheetController.draggingFromMini) {
                    sheetController.onDragCancel(wasOpen = false, reducedMotion = reducedMotion)
                }
            },
        )
    }
}

// The music player's full screen, over everything. Pre-composed once a song is loaded (after
// a short idle delay so cold startup on Home stays fast) and kept warm while hidden — opening
// then skips the ~100ms composition/lyrics/SmallBlur stall and morphs smoothly from the Mini Player.
@Composable
internal fun MainNowPlayingOverlay(
    showNowPlaying: Boolean,
    music: MusicState,
    playerOpenMode: PlayerOpenMode,
    playerReducedMotion: Boolean,
    sheetController: PlayerSheetController,
    rootHeightPx: () -> Float,
    velocityThresholdPx: Float,
    isMediaViewerOpen: () -> Boolean,
    awaitIdleForPrewarm: suspend () -> Unit,
    onPlayerOpenModeChange: (PlayerOpenMode) -> Unit,
    onPlayerSettledChange: (Boolean) -> Unit,
    onPlayerDraggedChange: (Boolean) -> Unit,
    onDragTargetChange: (Boolean) -> Unit,
    onCloseNowPlaying: () -> Unit,
) {
    val latestShowNowPlaying by rememberUpdatedState(showNowPlaying)
    val latestMusic by rememberUpdatedState(music)
    val latestPlayerOpenMode by rememberUpdatedState(playerOpenMode)
    val latestPlayerReducedMotion by rememberUpdatedState(playerReducedMotion)
    val latestIsMediaViewerOpen by rememberUpdatedState(isMediaViewerOpen)
    val latestAwaitIdleForPrewarm by rememberUpdatedState(awaitIdleForPrewarm)

    var playerPrewarmed by remember { mutableStateOf(false) }
    // Pre-warm NowPlayingScreen once a song is loaded, or once the app is idle after launch,
    // waiting until no tab switch or Library scroll is in flight so it never stalls Library.
    LaunchedEffect(music.song != null) {
        if (music.song != null && !playerPrewarmed) {
            delay(350)
            latestAwaitIdleForPrewarm()
            playerPrewarmed = true
        }
    }
    LaunchedEffect(Unit) {
        if (!playerPrewarmed) {
            delay(1_300)
            latestAwaitIdleForPrewarm()
            playerPrewarmed = true
        }
    }
    val playerOpenProgress = sheetController.progress
    var playerClosingWithFlight by remember { mutableStateOf(false) }
    val playerTargetOpen = showNowPlaying && music.song != null
    SideEffect {
        sheetController.openMode = playerOpenMode
        sheetController.targetOpen = playerTargetOpen
    }

    LaunchedEffect(playerTargetOpen, music.song == null) {
        if (music.song == null) {
            sheetController.cancelSettle()
            sheetController.dragging = false
            sheetController.draggingFromMini = false
            sheetController.targetOpen = false
            playerOpenProgress.snapTo(0f)
            return@LaunchedEffect
        }
        if (sheetController.dragging) return@LaunchedEffect
        if (playerTargetOpen) {
            playerClosingWithFlight = false
            playerPrewarmed = true
            when (latestPlayerOpenMode) {
                PlayerOpenMode.COVER_FLIGHT -> {
                    sheetController.cancelSettle()
                    try {
                        // Hold cleanly at p = 0 (cover sitting pixel-matched over the tapped card)
                        // until sheetCover is measured and two consecutive frames land on time
                        // (capped at 150 ms) so cold first-song setup never eats the lift-off frames.
                        var last = withFrameNanos { it }
                        val holdUntil = last + 150_000_000L
                        var onTime = 0
                        while ((CoverFlight.sheetCover == null || onTime < 2) && last < holdUntil) {
                            val now = withFrameNanos { it }
                            onTime = if (now - last < 20_000_000L) onTime + 1 else 0
                            last = now
                        }
                        if (CoverFlight.sheetCover != null && CoverFlight.openingFlight != null) {
                            playerOpenProgress.animateTo(
                                targetValue = 1f,
                                animationSpec = tween(
                                    durationMillis = 440,
                                    easing = FastOutSlowInEasing,
                                ),
                            ) {
                                CoverFlight.openingProgress = value
                            }
                        } else {
                            CoverFlight.finishOpen()
                            if (!latestIsMediaViewerOpen()) ViewerOrigin.closed()
                            onPlayerOpenModeChange(PlayerOpenMode.FIRST_FALLBACK)
                            playerOpenProgress.animateTo(
                                targetValue = 1f,
                                animationSpec = tween(
                                    durationMillis = if (latestPlayerReducedMotion) 180 else 340,
                                    easing = SheetEase,
                                ),
                            )
                        }
                    } finally {
                        CoverFlight.finishOpen()
                        if (!latestIsMediaViewerOpen()) ViewerOrigin.closed()
                    }
                }
                PlayerOpenMode.FIRST_FALLBACK -> {
                    sheetController.cancelSettle()
                    CoverFlight.finishOpen()
                    withFrameNanos { it }
                    playerOpenProgress.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = if (latestPlayerReducedMotion) 180 else 340,
                            easing = SheetEase,
                        ),
                    )
                }
                PlayerOpenMode.SLIDE_UP -> {
                    if (playerOpenProgress.value < 1f) {
                        sheetController.animateTo(open = true, reducedMotion = latestPlayerReducedMotion)
                    }
                }
            }
        } else if (playerOpenProgress.value > 0f) {
            CoverFlight.finishOpen()
            if (!latestIsMediaViewerOpen()) ViewerOrigin.closed()
            val withFlight = CoverFlight.flight != null && !sheetController.canMorph
            playerClosingWithFlight = withFlight
            if (withFlight) {
                sheetController.cancelSettle()
                playerOpenProgress.animateTo(0f, tween(160))
                playerClosingWithFlight = false
                onPlayerDraggedChange(false)
            } else {
                sheetController.animateTo(open = false, reducedMotion = latestPlayerReducedMotion) {
                    playerClosingWithFlight = false
                    onPlayerDraggedChange(false)
                }
            }
        }
    }

    // Register synchronous snapshot-backed providers so CoverFlightOverlay, MiniPlayer,
    // and NowPlayingScreen always switch on/off on the exact same frame (zero 1-frame flicker).
    DisposableEffect(sheetController) {
        CoverFlight.morphProgressProvider = { sheetController.progress.value }
        CoverFlight.morphingProvider = { sheetController.activeMorph }
        onDispose {
            CoverFlight.morphProgressProvider = null
            CoverFlight.morphingProvider = null
        }
    }

    val playerActive by remember {
        derivedStateOf {
            (latestShowNowPlaying && latestMusic.song != null) ||
                sheetController.dragging ||
                playerOpenProgress.value > 0f ||
                sheetController.activeMorph
        }
    }
    val settledNow by remember {
        derivedStateOf {
            (latestShowNowPlaying && latestMusic.song != null) &&
                !sheetController.dragging &&
                playerOpenProgress.value >= 1f
        }
    }
    SideEffect { onPlayerSettledChange(settledNow) }

    if (playerPrewarmed || (music.song != null && playerActive)) {
        val isCoverFlightOpen = playerOpenMode == PlayerOpenMode.COVER_FLIGHT && playerTargetOpen && !settledNow
        val isSheetMorph = sheetController.activeMorph
        val density = LocalDensity.current
        val controlsRisePx = with(density) { 24.dp.toPx() }
        val morphControlsRisePx = with(density) { 16.dp.toPx() }
        val morphCornerPx = with(density) { 20.dp.toPx() }
        val morphShape = remember(morphCornerPx) { MorphSheetShape({ sheetController.progress.value }, morphCornerPx) }
        val miniSurfaceColor = MaterialTheme.colorScheme.surfaceContainerHigh

        Box(
            modifier = Modifier
                .zIndex(1f)
                .fillMaxSize()
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    if (!playerActive) {
                        layout(0, 0) {}
                    } else {
                        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                    }
                }
                .graphicsLayer {
                    val p = playerOpenProgress.value
                    when {
                        isSheetMorph -> {
                            alpha = 1f
                            translationY = 0f
                            shape = morphShape
                            clip = true
                            shadowElevation = sheetShadowElevationDp(p).dp.toPx()
                        }
                        playerClosingWithFlight -> {
                            alpha = p
                            translationY = 0f
                            clip = false
                            shadowElevation = 0f
                        }
                        playerOpenMode == PlayerOpenMode.COVER_FLIGHT && playerTargetOpen -> {
                            alpha = 1f
                            translationY = 0f
                            clip = false
                            shadowElevation = 0f
                        }
                        playerOpenMode == PlayerOpenMode.FIRST_FALLBACK && playerTargetOpen -> {
                            alpha = p
                            translationY = if (playerReducedMotion) 0f else (1f - p) * 36.dp.toPx()
                            clip = false
                            shadowElevation = 0f
                        }
                        else -> {
                            alpha = 1f
                            translationY = (1f - p) * size.height
                            clip = false
                            shadowElevation = 0f
                        }
                    }
                }
                .then(if (isSheetMorph) Modifier.background(miniSurfaceColor) else Modifier),
        ) {
            NowPlayingScreen(
                onClose = {
                    CoverFlight.finishOpen()
                    if (!latestIsMediaViewerOpen()) ViewerOrigin.closed()
                    if (sheetController.canMorph) {
                        sheetController.openMode = PlayerOpenMode.SLIDE_UP
                        sheetController.targetOpen = false
                        onPlayerOpenModeChange(PlayerOpenMode.SLIDE_UP)
                        onCloseNowPlaying()
                    } else {
                        // Fallback when Mini Player isn't coming back (or lyrics/queue open).
                        if (CoverFlight.miniPlayerNext) CoverFlight.start(latestMusic.song)
                        onCloseNowPlaying()
                    }
                },
                showing = playerTargetOpen || sheetController.dragging,
                active = playerActive,
                settled = settledNow,
                onDragged = onPlayerDraggedChange,
                openInPlace = (playerOpenMode != PlayerOpenMode.SLIDE_UP && playerTargetOpen) || isSheetMorph,
                backdropAlpha = {
                    when {
                        isSheetMorph -> sheetBackdropAlpha(playerOpenProgress.value)
                        isCoverFlightOpen -> openBackdropAlpha(playerOpenProgress.value)
                        else -> 1f
                    }
                },
                controlsAlpha = {
                    when {
                        isSheetMorph -> sheetControlsAlpha(playerOpenProgress.value)
                        isCoverFlightOpen -> openControlsAlpha(playerOpenProgress.value)
                        else -> 1f
                    }
                },
                controlsOffsetY = {
                    when {
                        isSheetMorph && !playerReducedMotion -> (1f - sheetControlsAlpha(playerOpenProgress.value)) * morphControlsRisePx
                        isCoverFlightOpen && !playerReducedMotion -> (1f - openControlsAlpha(playerOpenProgress.value)) * controlsRisePx
                        else -> 0f
                    }
                },
                canMorphToMini = { sheetController.canMorph },
                onSheetDragStart = {
                    sheetController.openMode = PlayerOpenMode.SLIDE_UP
                    onPlayerOpenModeChange(PlayerOpenMode.SLIDE_UP)
                    sheetController.onDragStart(fromMini = false)
                },
                onSheetDragDelta = { deltaY ->
                    sheetController.onDragDelta(deltaY, rootHeightPx())
                },
                onSheetDragEnd = { velocityY ->
                    sheetController.onDragEnd(
                        velocityY = velocityY,
                        wasOpen = true,
                        velocityThresholdPx = velocityThresholdPx,
                        reducedMotion = latestPlayerReducedMotion,
                        onTargetChange = onDragTargetChange,
                    )
                },
                onSheetDragCancel = {
                    sheetController.onDragCancel(wasOpen = true, reducedMotion = latestPlayerReducedMotion)
                },
                onMorphSuppressedChange = { suppressed ->
                    sheetController.morphSuppressed = suppressed
                },
            )
        }
    }
}
