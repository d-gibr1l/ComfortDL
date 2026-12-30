package com.comfort.app.ui.music

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.comfort.app.music.Song
import com.comfort.app.ui.viewer.ViewerOrigin
import kotlin.math.roundToInt

/**
 * Closing Now Playing: its cover shrinks into the mini player's, where the song carries on.
 *
 * As the player goes down (dragged, or closing), its cover goes down with it, shrinking and moving
 * across, so that it sits on the mini player's cover when the player is far enough down. Let go
 * far enough and the player carries on down until it does; not far enough and both go back up.
 *
 * The two covers say where they are on screen (window coordinates); the moving one is a copy drawn
 * over everything, and the real ones are hidden while it's out.
 */
internal object CoverFlight {
    /** Where Now Playing's big cover is at rest (not dragged), while it shows: not with the
     * lyrics or the queue up. */
    var sheetCover by mutableStateOf<Rect?>(null)

    /** Where the mini player's cover is (the last place it was seen): read as the moving cover is
     * drawn, so it lands where the mini player really is. */
    var miniCover by mutableStateOf<Rect?>(null)

    /** Resting window bounds of the mini player pill (recorded only while not morphing). */
    var miniBar by mutableStateOf<Rect?>(null)

    /** Synchronous providers backed by Compose snapshot state so MiniPlayer, NowPlaying,
     * and CoverFlightOverlay always switch morphing on/off on the exact same frame. */
    var morphProgressProvider: (() -> Float)? by mutableStateOf(null)
    var morphingProvider: (() -> Boolean)? by mutableStateOf(null)

    /** Live 0..1 progress of the unified Mini Player <-> Now Playing sheet morph. */
    val sheetMorphProgress: Float get() = morphProgressProvider?.invoke() ?: 0f

    /** True while the unified Mini Player <-> Now Playing sheet morph is active. */
    val morphing: Boolean get() = morphingProvider?.invoke() == true

    /** Whether the mini player will show once the player is closed (set by the screen holding
     * both): only then does the cover go to it. */
    var miniPlayerNext by mutableStateOf(false)

    /** The player's drag down, in pixels, while it's dragged with its cover showing; null otherwise. */
    var drag by mutableStateOf<(() -> Float)?>(null)

    /** The song whose cover is moving. */
    var song by mutableStateOf<Song?>(null)

    class Flight(val from: Rect) {
        val progress = Animatable(0f)
    }

    /** First-song opening flight from a tapped Library/Home thumbnail into Now Playing's cover. */
    class OpeningFlight(
        val itemId: String,
        val from: Rect,
        val topRadiusPx: Float,
        val bottomRadiusPx: Float,
        val picture: android.graphics.Bitmap?,
        val pictureSrc: android.graphics.RectF?,
        val visibleBottom: Float,
    )

    /** The flight under way after the player was closed, if any. */
    var flight by mutableStateOf<Flight?>(null)
        private set

    /** The opening flight under way when the first song lifts from its card/tile, if any. */
    var openingFlight by mutableStateOf<OpeningFlight?>(null)
        private set

    /** Shared 0..1 progress driven by MainScreen's playerOpenProgress during [openingFlight]. */
    var openingProgress by mutableFloatStateOf(0f)

    /** Whether a copy of the cover is out (being dragged, opening, morphing, or closing): the real ones are hidden. */
    val coverOut: Boolean get() = flight != null || openingFlight != null || dragging || morphing

    private val dragging: Boolean get() = drag != null && landingDrag() != null

    /** Arms an opening flight from a tapped card/tile's [ViewerOrigin.Look]. */
    fun startOpen(itemId: String, look: ViewerOrigin.Look): Boolean {
        if (look.rect.isEmpty) return false
        flight = null
        drag = null
        openingProgress = 0f
        openingFlight = OpeningFlight(
            itemId = itemId,
            from = look.rect,
            topRadiusPx = look.topRadius,
            bottomRadiusPx = look.bottomRadius,
            picture = look.picture?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 },
            pictureSrc = look.pictureSrc,
            visibleBottom = look.visibleBottom,
        )
        return true
    }

    fun finishOpen() {
        openingFlight = null
        openingProgress = 0f
    }

    /** Starts the flight into the mini player from where the cover is now (dragged or not). True
     * if one started. */
    fun start(current: Song?): Boolean {
        val from = (if (dragging) dragRect() else sheetCover) ?: return false
        if (current == null || from.isEmpty) return false
        openingFlight = null
        song = current
        flight = Flight(from)
        drag = null
        return true
    }

    fun landed(done: Flight) {
        if (flight === done) flight = null
    }

    /** How far the player has to go down for its cover to sit on the mini player's, or null if
     * the cover can't go there (not showing, or the mini player's place isn't known yet). */
    fun landingDrag(): Float? {
        if (!miniPlayerNext) return null
        val rest = sheetCover ?: return null
        val to = miniCover ?: return null
        return (to.top - rest.top).takeIf { it > 0f }
    }

    /** Where the dragged cover is: its top goes down with the player's; it shrinks slowly at first
     * and faster as it nears the mini player, staying centred until the end, when it moves across
     * onto the mini player's cover — there as the player gets that far down. */
    fun dragRect(): Rect? {
        val rest = sheetCover ?: return null
        val to = miniCover ?: return null
        val landing = landingDrag() ?: return null
        val y = (drag?.invoke() ?: 0f).coerceAtLeast(0f)
        val p = (y / landing).coerceIn(0f, 1f)
        val size = lerp(rest.width, to.width, p * p)
        val centerX = lerp(rest.center.x, to.center.x, p * p * p)
        val top = lerp(rest.top, to.top, p)
        return Rect(centerX - size / 2f, top, centerX + size / 2f, top + size)
    }


    /** How far the moving cover is from the big one (0) to the small one (1), for its corners. */
    fun shrink(rect: Rect): Float {
        val rest = sheetCover ?: flight?.from ?: return 0f
        val to = miniCover ?: return 0f
        val span = rest.width - to.width
        return if (span <= 0f) 1f else ((rest.width - rect.width) / span).coerceIn(0f, 1f)
    }

    internal fun shownRect(): Rect? {
        if (morphing) {
            val from = miniCover
            val to = sheetCover
            if (from != null && to != null && !from.isEmpty && !to.isEmpty) {
                return sheetCoverRect(from, to, sheetMorphProgress)
            }
        }
        flight?.let { f ->
            val to = miniCover ?: return f.from
            return lerp(f.from, to, f.progress.value)
        }
        return if (dragging) dragRect() else null
    }
}

// Material's emphasized curve, near the player's own opening slide.
private val FlightEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** Full Now Playing controls fade in during the final 35% of opening (and fade out first when closing). */
internal fun sheetControlsAlpha(progress: Float): Float =
    ((progress.coerceIn(0f, 1f) - 0.65f) / 0.35f).coerceIn(0f, 1f)

/** Mini Player text, buttons, and top progress bar fade out cleanly over the first 25% of opening. */
internal fun sheetMiniAlpha(progress: Float): Float =
    (1f - progress.coerceIn(0f, 1f) / 0.25f).coerceIn(0f, 1f)

/** Now Playing blurred/colored backdrop blends over the Mini Player surface over 0..0.25. */
internal fun sheetBackdropAlpha(progress: Float): Float =
    (progress.coerceIn(0f, 1f) / 0.25f).coerceIn(0f, 1f)

/** Side insets and pill corners un-round to full edge-to-edge width over 0..0.28. */
internal fun sheetEdgeProgress(progress: Float): Float =
    (progress.coerceIn(0f, 1f) / 0.28f).coerceIn(0f, 1f)

/** Mini Player drop shadow fades out as the pill expands edge-to-edge (and fades back in on settle). */
internal fun sheetShadowElevationDp(progress: Float): Float =
    lerp(6f, 0f, sheetEdgeProgress(progress))

/** Sheet bottom edge expands from miniBar.bottom to the bottom of the screen over 0..0.35. */
internal fun sheetBottomProgress(progress: Float): Float =
    (progress.coerceIn(0f, 1f) / 0.35f).coerceIn(0f, 1f)

/** Floating bottom navigation bar glides downward and fades out over 0..0.35. */
internal fun sheetNavExitProgress(progress: Float): Float =
    (progress.coerceIn(0f, 1f) / 0.35f).coerceIn(0f, 1f)

/** 1:1 linear interpolation of the album cover bounds from Mini Player to Now Playing. */
internal fun sheetCoverRect(miniCover: Rect, sheetCover: Rect, progress: Float): Rect =
    lerp(miniCover, sheetCover, progress.coerceIn(0f, 1f))

/** True while the Mini Player <-> Now Playing morph should own rendering (including frame 0 of tap-open and Back-close). */
internal fun isSheetMorphActive(
    canMorph: Boolean,
    dragging: Boolean,
    progress: Float,
    isSlideUpMode: Boolean,
    targetOpen: Boolean,
): Boolean {
    if (!canMorph) return false
    if (dragging) return true
    val p = progress.coerceIn(0f, 1f)
    val openingFromRest = isSlideUpMode && targetOpen && p < 1f
    val closingToRest = !targetOpen && p > 0f
    return openingFromRest || closingToRest
}

/** Decides whether releasing a sheet drag settles expanded (true) or collapsed to Mini Player (false). */
internal fun shouldExpandSheet(
    progress: Float,
    velocityYPxPerSec: Float,
    wasOpen: Boolean,
    velocityThresholdPx: Float,
): Boolean {
    if (velocityYPxPerSec < -velocityThresholdPx) return true
    if (velocityYPxPerSec > velocityThresholdPx) return false
    return if (wasOpen) progress >= 0.78f else progress >= 0.25f
}

/** Backdrop reveal alpha during a first-song cover-flight open: holds clear briefly while the
 * cover visibly lifts off its Library/Home card, then fades smoothly to full opacity as it lands. */
internal fun openBackdropAlpha(progress: Float): Float =
    ((progress.coerceIn(0f, 1f) - 0.12f) / 0.78f).coerceIn(0f, 1f)

/** Controls & top-bar reveal alpha during a first-song cover-flight open: stays clear while the
 * cover lifts and grows across the screen, then fades and rises cleanly into place as it lands. */
internal fun openControlsAlpha(progress: Float): Float =
    ((progress.coerceIn(0f, 1f) - 0.35f) / 0.60f).coerceIn(0f, 1f)

/** Interpolated cover bounds during a first-song opening flight. */
internal fun openCoverRect(from: Rect, to: Rect, progress: Float): Rect =
    lerp(from, to, progress.coerceIn(0f, 1f))

/** Interpolated `(topRadiusPx, bottomRadiusPx)` morphing the card's arch/square corners into
 * Now Playing's rounded square cover. */
internal fun openCornerRadiiPx(
    fromTopPx: Float,
    fromBottomPx: Float,
    toRadiusPx: Float,
    progress: Float,
): Pair<Float, Float> {
    val p = progress.coerceIn(0f, 1f)
    return lerp(fromTopPx, toRadiusPx, p) to lerp(fromBottomPx, toRadiusPx, p)
}

/** The moving cover, drawn over everything (after Now Playing and the fading Mini Player) while it's dragged, morphing, or flying. */
@Composable
internal fun CoverFlightOverlay(modifier: Modifier = Modifier) {
    val opening = CoverFlight.openingFlight
    if (opening != null) {
        val density = LocalDensity.current
        val targetCornerPx = with(density) { 20.dp.toPx() }
        val song = CoverFlight.song
        val pillHole = androidx.compose.runtime.remember { Path() }
        Box(
            modifier
                .fillMaxSize()
                .drawWithContent {
                    val pill = ViewerOrigin.navPill
                    val p = CoverFlight.openingProgress.coerceIn(0f, 1f)
                    if (pill != null && opening.visibleBottom.isFinite() && p < 1f && pill.top < size.height) {
                        // Cut out the exact rounded-pill contour of the floating nav bar (matching
                        // Media Viewer's withoutNavPill) so thumbnails tucked beside/behind the pill
                        // stay intact around its rounded ends and emerge cleanly from behind it.
                        // Hold locked on the pill until the backdrop is covering it, then slide away.
                        val backdrop = openBackdropAlpha(p)
                        val slideOut = ((backdrop - 0.55f) / 0.45f).coerceIn(0f, 1f)
                        val dy = (size.height - pill.top) * slideOut
                        com.comfort.app.theme.ContinuousCapsuleShape.writeToPath(
                            pill.translate(0f, dy),
                            pillHole,
                            insetPx = 1f,
                        )
                        clipPath(pillHole, ClipOp.Difference) {
                            this@drawWithContent.drawContent()
                        }
                    } else {
                        drawContent()
                    }
                },
        ) {
            Box(
                Modifier
                    .layout { measurable, _ ->
                        val p = CoverFlight.openingProgress.coerceIn(0f, 1f)
                        val target = CoverFlight.sheetCover
                        val rect = if (target != null && !target.isEmpty) {
                            openCoverRect(opening.from, target, p)
                        } else {
                            opening.from
                        }
                        val w = rect.width.roundToInt().coerceAtLeast(1)
                        val h = rect.height.roundToInt().coerceAtLeast(1)
                        val placeable = measurable.measure(Constraints.fixed(w, h))
                        layout(w, h) { placeable.place(rect.left.roundToInt(), rect.top.roundToInt()) }
                    }
                    .graphicsLayer {
                        val p = CoverFlight.openingProgress.coerceIn(0f, 1f)
                        val (topR, bottomR) = openCornerRadiiPx(
                            opening.topRadiusPx,
                            opening.bottomRadiusPx,
                            targetCornerPx,
                            p,
                        )
                        shape = RoundedCornerShape(
                            topStart = topR,
                            topEnd = topR,
                            bottomEnd = bottomR,
                            bottomStart = bottomR,
                        )
                        clip = true
                        shadowElevation = lerp(0f, 24f, p).dp.toPx()
                    },
            ) {
                val bmp = opening.picture?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
                if (bmp != null) {
                    val imageBmp = androidx.compose.runtime.remember(bmp) { bmp.asImageBitmap() }
                    val srcRect = opening.pictureSrc
                    Canvas(Modifier.fillMaxSize()) {
                        val p = CoverFlight.openingProgress.coerceIn(0f, 1f)
                        val dstW = size.width.roundToInt().coerceAtLeast(1)
                        val dstH = size.height.roundToInt().coerceAtLeast(1)
                        // Full-square center-crop of the bitmap at destination (matching ContentScale.Crop).
                        val side = minOf(bmp.width, bmp.height).toFloat()
                        val dstSrcL = (bmp.width - side) / 2f
                        val dstSrcT = (bmp.height - side) / 2f
                        val srcL = if (srcRect != null) lerp(srcRect.left, dstSrcL, p) else dstSrcL
                        val srcT = if (srcRect != null) lerp(srcRect.top, dstSrcT, p) else dstSrcT
                        val srcR = if (srcRect != null) lerp(srcRect.right, dstSrcL + side, p) else dstSrcL + side
                        val srcB = if (srcRect != null) lerp(srcRect.bottom, dstSrcT + side, p) else dstSrcT + side
                        val offX = srcL.roundToInt().coerceIn(0, (bmp.width - 1).coerceAtLeast(0))
                        val offY = srcT.roundToInt().coerceIn(0, (bmp.height - 1).coerceAtLeast(0))
                        val srcW = (srcR - srcL).roundToInt().coerceIn(1, (bmp.width - offX).coerceAtLeast(1))
                        val srcH = (srcB - srcT).roundToInt().coerceIn(1, (bmp.height - offY).coerceAtLeast(1))
                        drawImage(
                            image = imageBmp,
                            srcOffset = IntOffset(offX, offY),
                            srcSize = IntSize(srcW, srcH),
                            dstSize = IntSize(dstW, dstH),
                        )
                    }
                } else if (song != null) {
                    CoverImage(song, blurred = false, fixedSizePx = 1024, modifier = Modifier.fillMaxSize())
                }
            }
        }
        return
    }

    val flight = CoverFlight.flight
    if (flight != null) LaunchedEffect(flight) {
        // Most often it's already there (the player went down until it was): only the moment the
        // mini player takes a frame to show up in. From further, a flight of its own.
        val to = CoverFlight.miniCover
        val near = to != null && (flight.from.top - to.top).let { it * it } + (flight.from.left - to.left).let { it * it } < 64f
        flight.progress.animateTo(1f, tween(durationMillis = if (near) 60 else 380, easing = FlightEasing))
        CoverFlight.landed(flight)
    }
    // Kept loaded (and hidden, on the big cover) while there's a song, not only while it's out:
    // made as a drag started, it was blank for a frame or two while its picture loaded (a flicker).
    // Wait until sheetCover (or an active flight) has a real size — otherwise Coil would load at
    // 1x1 px while NowPlayingScreen is pre-warmed off-screen and stretch 1 pixel to 500x500 on drag.
    val song = CoverFlight.song ?: return
    if (CoverFlight.sheetCover == null && CoverFlight.flight == null) return
    Box(modifier.fillMaxSize()) {
        Box(
            Modifier
                .layout { measurable, _ ->
                    // The overlay is laid out over the whole window, so window coordinates place it.
                    val rect = CoverFlight.shownRect() ?: CoverFlight.sheetCover ?: Rect(0f, 0f, 1f, 1f)
                    val w = rect.width.roundToInt().coerceAtLeast(1)
                    val h = rect.height.roundToInt().coerceAtLeast(1)
                    val placeable = measurable.measure(Constraints.fixed(w, h))
                    layout(w, h) { placeable.place(rect.left.roundToInt(), rect.top.roundToInt()) }
                }
                .graphicsLayer {
                    // Shown in the same frame the real covers are hidden (they read coverOut too).
                    if (!CoverFlight.coverOut) {
                        alpha = 0f
                        return@graphicsLayer
                    }
                    alpha = 1f
                    if (CoverFlight.morphing) {
                        val p = CoverFlight.sheetMorphProgress.coerceIn(0f, 1f)
                        shape = RoundedCornerShape(lerp(12f, 20f, p).dp)
                        clip = true
                        shadowElevation = lerp(0f, 24f, p).dp.toPx()
                    } else {
                        val p = CoverFlight.shownRect()?.let { CoverFlight.shrink(it) } ?: 0f
                        // The big cover's 20 dp corners to the mini player's 12 dp, its shadow going.
                        shape = RoundedCornerShape(lerp(20f, 12f, p).dp)
                        clip = true
                        shadowElevation = lerp(24f, 0f, p).dp.toPx()
                    }
                },
        ) {
            CoverImage(song, blurred = false, fixedSizePx = 1024, modifier = Modifier.fillMaxSize())
        }
    }
}
