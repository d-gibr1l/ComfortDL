package com.comfort.app.ui.viewer

import androidx.compose.ui.res.stringResource
import com.comfort.app.R
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/** The filmstrip's height plus the gap under it: what a video's controls move up by over it. */
val FILMSTRIP_SPACE: Dp = 64.dp

/**
 * Horizontal translation and alpha for a [Filmstrip] as the pager drags past its first (`rel < 0`)
 * or last (`rel > lastIndex`) item so the strip leaves live with the outgoing picture and returns
 * cleanly if the swipe is cancelled.
 */
internal data class FilmstripEdgeExit(
    val translationX: Float,
    val alpha: Float,
)

internal fun filmstripEdgeExit(
    relativePosition: Float,
    lastIndex: Int,
    stripWidthPx: Float,
    reducedMotion: Boolean = false,
): FilmstripEdgeExit {
    val maxIdx = lastIndex.coerceAtLeast(0).toFloat()
    val overshoot = when {
        relativePosition < 0f -> relativePosition
        relativePosition > maxIdx -> relativePosition - maxIdx
        else -> 0f
    }
    if (overshoot == 0f) return FilmstripEdgeExit(0f, 1f)
    val tx = if (reducedMotion) 0f else -overshoot * stripWidthPx
    val alpha = (1f - abs(overshoot) * 1.15f).coerceIn(0f, 1f)
    return FilmstripEdgeExit(tx, alpha)
}

// Comfort's own look: 40 x 48 previews, the current one 64 x 56 and outlined.
private val THUMB_WIDTH = 40.dp
private val THUMB_HEIGHT = 48.dp
private val CURRENT_WIDTH = 64.dp
private val CURRENT_HEIGHT = 56.dp
private val THUMB_GAP = 4.dp

/**
 * A carousel's files as a strip of small previews above the toolbar, moving as Samsung's Gallery's
 * does: the current one (wider, outlined) always in the middle, the strip sliding along with the
 * page as it's swiped ([position], fractional between pages), the wider one passing from one
 * preview to the next on the way. Dragging the strip scrolls it, the one in the middle becoming
 * the page ([onScrub], a tick on each); let go, it glides on and settles on one. Tapping one goes
 * to it ([onPick]) and the strip slides it to the middle. A play mark on a video.
 */
@Composable
fun Filmstrip(
    items: List<GalleryItem>,
    /** Where the pages are in [items]: 1.5 is half way from the second to the third. */
    position: () -> Float,
    onPick: (GalleryItem) -> Unit,
    modifier: Modifier = Modifier,
    onScrub: (GalleryItem) -> Unit = onPick,
    /** A preview leaving (its file deleted): it fades and closes up as [leavingProgress] goes to 1. */
    leavingId: String? = null,
    leavingProgress: () -> Float = { 0f },
) {
    val context = LocalContext.current
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val latestItems by androidx.compose.runtime.rememberUpdatedState(items)
    val latestOnScrub by androidx.compose.runtime.rememberUpdatedState(onScrub)
    val latestPosition by androidx.compose.runtime.rememberUpdatedState(position)
    // The strip's own place while it's dragged or gliding; otherwise it follows the pages.
    var ownPlace by remember { mutableStateOf<Float?>(null) }
    val last = (items.size - 1).coerceAtLeast(0)
    fun place(): Float = (ownPlace ?: latestPosition()).coerceIn(0f, last.toFloat())

    val density = LocalDensity.current
    val thumbW = with(density) { THUMB_WIDTH.toPx() }
    val thumbH = with(density) { THUMB_HEIGHT.toPx() }
    val currentW = with(density) { CURRENT_WIDTH.toPx() }
    val currentH = with(density) { CURRENT_HEIGHT.toPx() }
    val gap = with(density) { THUMB_GAP.toPx() }
    val pitch = thumbW + gap

    BoxWithConstraints(modifier.fillMaxWidth().height(56.dp)) {
        val stripWidth = constraints.maxWidth
        // Only the previews that can be on screen are composed (a big gallery has hundreds).
        val reach = (stripWidth / pitch / 2f).toInt() + 2
        val shown by remember(items.size, reach) {
            derivedStateOf {
                val c = place().roundToInt()
                (c - reach).coerceAtLeast(0)..(c + reach).coerceAtMost(last)
            }
        }
        var lastScrubbed by remember { mutableStateOf(-1) }
        var glide by remember { mutableStateOf<Job?>(null) }
        // A tap: a neighbour slides in as a swipe would (the strip following the page); one further
        // off is shown at once and the strip glides over to it on its own. Paging through every
        // one in between, each loading its picture on the way, wasn't smooth.
        fun tapTo(index: Int, item: GalleryItem) {
            val from = place()
            if (abs(index - from) <= 1.01f) {
                onPick(item)
                return
            }
            glide?.cancel()
            ownPlace = from
            lastScrubbed = index
            latestOnScrub(item)
            glide = scope.launch {
                val self = coroutineContext[Job]
                try {
                    Animatable(from).animateTo(
                        index.toFloat(),
                        androidx.compose.animation.core.tween(420, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                    ) { ownPlace = value }
                } finally {
                    if (glide === self) { ownPlace = null; glide = null }
                }
            }
        }
        // The one outlined: the nearest to the middle.
        val outlined by remember { derivedStateOf { place().roundToInt() } }
        fun scrubTo(index: Int) {
            val i = index.coerceIn(0, last)
            if (i == lastScrubbed) return
            lastScrubbed = i
            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
            latestItems.getOrNull(i)?.let(latestOnScrub)
        }

        Layout(
            content = {
                for (index in shown) {
                    val item = items.getOrNull(index) ?: continue
                    key(item.id) {
                        val shape = RoundedCornerShape(8.dp)
                        val leaving = item.id == leavingId
                        Box(
                            modifier = Modifier
                                .then(if (leaving) Modifier.graphicsLayer {
                                    val t = leavingProgress()
                                    alpha = 1f - t
                                    scaleX = 1f - 0.5f * t
                                    scaleY = 1f - 0.5f * t
                                } else Modifier)
                                .clip(shape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .then(if (index == outlined) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
                                .clickable { tapTo(index, item) },
                        ) {
                            // One already in memory (loaded ahead, see filmstripRequest) is drawn at
                            // once: AsyncImage shows even a memory hit a frame or two late, so a
                            // post swiped to had its whole strip blink grey (recorded).
                            val inMemory = remember(item.id) {
                                coil.Coil.imageLoader(context).memoryCache
                                    ?.get(coil.memory.MemoryCache.Key(com.comfort.app.util.filmstripCacheKey(item.id)))
                                    ?.bitmap?.asImageBitmap()
                            }
                            if (inMemory != null) {
                                androidx.compose.foundation.Image(
                                    bitmap = inMemory,
                                    contentDescription = stringResource(R.string.item_x_2, index + 1),
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else AsyncImage(
                                model = filmstripRequest(context, item),
                                contentDescription = stringResource(R.string.item_x_2, index + 1),
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            if (item.isVideo) {
                                Icon(
                                    Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.align(Alignment.BottomStart).padding(2.dp).size(14.dp),
                                )
                            }
                        }
                    }
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(items.size, pitch) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        // A touch stops a glide where it is.
                        val wasGliding = glide?.isActive == true
                        glide?.cancel()
                        glide = null
                        if (wasGliding) ownPlace = place()
                        val tracker = VelocityTracker()
                        tracker.addPosition(down.uptimeMillis, down.position)
                        var startPlace = place()
                        var dx = 0f
                        var dragging = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            tracker.addPosition(change.uptimeMillis, change.position)
                            dx += change.positionChange().x
                            if (!dragging && abs(dx) > viewConfiguration.touchSlop) {
                                dragging = true
                                startPlace = place()
                                dx = 0f
                                lastScrubbed = startPlace.roundToInt()
                            }
                            if (dragging) {
                                change.consume()
                                // A little past either end, as a scroll gives.
                                val p = (startPlace - dx / pitch).coerceIn(-0.4f, last + 0.4f)
                                ownPlace = p
                                scrubTo(p.roundToInt())
                            }
                        }
                        // A plain tap is the preview's own (its click has already run by now, and
                        // may have started a glide of its own): only a drag, or a touch that just
                        // stopped a glide, settles the strip here.
                        if (!dragging && (!wasGliding || glide != null)) return@awaitEachGesture
                        val from = ownPlace
                        if (from == null) return@awaitEachGesture
                        // Let go (or a glide stopped by a touch): on to the one it settles on.
                        val velocity = if (dragging) -tracker.calculateVelocity().x / pitch else 0f
                        val target = exponentialDecay<Float>(frictionMultiplier = 2f)
                            .calculateTargetValue(from, velocity)
                            .roundToInt().coerceIn(0, last).toFloat()
                        glide = scope.launch {
                            val self = coroutineContext[Job]
                            try {
                                Animatable(from).animateTo(
                                    target,
                                    spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow),
                                    initialVelocity = velocity,
                                ) {
                                    ownPlace = value
                                    scrubTo(value.roundToInt())
                                }
                                scrubTo(target.roundToInt())
                            } finally {
                                // Back to following the pages, unless a touch took over.
                                if (glide === self) { ownPlace = null; glide = null }
                            }
                        }
                    }
                },
        ) { measurables, constraints ->
            val p = place()
            val first = shown.first
            // How much of "the current one" each preview is (1 for it, passing on as pages move).
            fun grown(i: Int) = (1f - abs(i - p)).coerceIn(0f, 1f)
            // The leaving one's share of the strip, closing up (the others meet over it).
            val leavingAt = leavingId?.let { id -> items.indexOfFirst { it.id == id } } ?: -1
            val closing = if (leavingAt >= 0) leavingProgress().coerceIn(0f, 1f) else 0f
            fun share(i: Int) = if (i == leavingAt) 1f - closing else 1f
            val widths = FloatArray(measurables.size) { thumbW + (currentW - thumbW) * grown(first + it) }
            val centers = FloatArray(measurables.size)
            var x = 0f
            for (k in widths.indices) {
                val w = widths[k] * share(first + k)
                centers[k] = x + w / 2f
                x += w + gap * share(first + k)
            }
            fun centerOf(i: Int) = centers[(i - first).coerceIn(0, centers.lastIndex.coerceAtLeast(0))]
            val lo = floor(p).toInt().coerceIn(first, shown.last)
            val hi = (lo + 1).coerceAtMost(shown.last)
            val pCenter = if (centers.isEmpty()) 0f else centerOf(lo) + (centerOf(hi) - centerOf(lo)) * (p - lo)
            val shift = constraints.maxWidth / 2f - pCenter
            val placeables = measurables.mapIndexed { k, m ->
                val w = widths[k].roundToInt()
                val h = (thumbH + (currentH - thumbH) * grown(first + k)).roundToInt()
                m.measure(Constraints.fixed(w, h))
            }
            layout(constraints.maxWidth, constraints.maxHeight) {
                placeables.forEachIndexed { k, pl ->
                    val left = (centers[k] - widths[k] / 2f + shift).roundToInt()
                    pl.place(left, (constraints.maxHeight - pl.height) / 2)
                }
            }
        }
    }
}

/** A filmstrip preview's request: thumbnail-sized, so served from the system's own thumbnail
 * cache. The viewer loads the neighbouring posts' ahead with it (the same key), so their strip is
 * ready when one is swiped to. */
internal fun filmstripRequest(context: android.content.Context, item: GalleryItem): ImageRequest =
    ImageRequest.Builder(context).data(item.uri).size(192)
        .memoryCacheKey(com.comfort.app.util.filmstripCacheKey(item.id))
        .build()
