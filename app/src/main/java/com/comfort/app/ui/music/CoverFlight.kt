package com.comfort.app.ui.music

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.comfort.app.music.Song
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

    /** The flight under way after the player was closed, if any. */
    var flight by mutableStateOf<Flight?>(null)
        private set

    /** Whether a copy of the cover is out (being dragged or flying): the real ones are hidden. */
    val coverOut: Boolean get() = flight != null || dragging

    private val dragging: Boolean get() = drag != null && landingDrag() != null

    /** Starts the flight into the mini player from where the cover is now (dragged or not). True
     * if one started. */
    fun start(current: Song?): Boolean {
        val from = (if (dragging) dragRect() else sheetCover) ?: return false
        if (current == null || from.isEmpty) return false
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
        flight?.let { f ->
            val to = miniCover ?: return f.from
            return lerp(f.from, to, f.progress.value)
        }
        return if (dragging) dragRect() else null
    }
}

// Material's emphasized curve, near the player's own opening slide.
private val FlightEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** The moving cover, drawn over everything (after Now Playing) while it's dragged or flying. */
@Composable
internal fun CoverFlightOverlay() {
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
    Box(Modifier.fillMaxSize()) {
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
                    alpha = if (CoverFlight.coverOut) 1f else 0f
                    val p = CoverFlight.shownRect()?.let { CoverFlight.shrink(it) } ?: 0f
                    // The big cover's 20 dp corners to the mini player's 12 dp, its shadow going.
                    shape = RoundedCornerShape(lerp(20f, 12f, p).dp)
                    clip = true
                    shadowElevation = lerp(24f, 0f, p).dp.toPx()
                },
        ) {
            CoverImage(song, blurred = false, modifier = Modifier.fillMaxSize())
        }
    }
}
