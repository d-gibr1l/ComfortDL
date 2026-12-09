package com.comfort.app.ui.main

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.channels.Channel

/**
 * The Library & Queue lists' scroll motion, both drawing-only (nothing composed or laid out again,
 * read from the list's layout as each frame is drawn):
 * - [riseIn]: a card coming up from behind the bars at the bottom grows from 92% to full size,
 *   rises the last 24dp, held to at least 320 ms by a single shared [RiseClock] per list (zero
 *   per-row coroutines, snapshotFlows, or Animatables);
 * - [LocalThumbnailParallax]: a thumbnail's picture moves a little slower than its card, as if
 *   seen through it (ShapedThumbnail).
 */

/** Where the card sits on screen, -1 (top) to 1 (bottom), for the thumbnail's parallax; read as
 * it's drawn. Null outside the Library list (no parallax). */
internal val LocalThumbnailParallax = staticCompositionLocalOf<(() -> Float)?> { null }

/** [key]'s card's place in the list's viewport, -1 at the top edge to 1 at the bottom. */
internal fun LazyListState.viewportPosition(key: Any): Float {
    val info = layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.key == key } ?: return 0f
    val half = (info.viewportEndOffset - info.viewportStartOffset) / 2f
    if (half <= 0f) return 0f
    val centre = info.viewportStartOffset + half
    return ((item.offset + item.size / 2f - centre) / half).coerceIn(-1f, 1f)
}

/** How far [key]'s card has come up from behind the bars at the bottom: 0 at their top, 1 once
 * it's cleared a distance proportional to its own height (at least 160dp, or 90% of its height so
 * tall Queue cards still have a full, visible rise); null while it isn't on screen. */
internal fun LazyListState.riseProgress(
    key: Any,
    density: androidx.compose.ui.unit.Density,
    coveredBottom: androidx.compose.ui.unit.Dp? = null,
): Float? {
    val info = layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.key == key } ?: return null
    // The bars' top: where the list's bottom padding starts, unless [coveredBottom] says how much
    // of the bottom is really covered (padding kept clear of a button, no bar over it).
    val covered = coveredBottom?.let { with(density) { it.toPx() } } ?: info.afterContentPadding.toFloat()
    val edge = info.viewportEndOffset - covered + with(density) { 24.dp.toPx() }
    val distance = maxOf(with(density) { 160.dp.toPx() }, item.size * 0.9f)
    return ((edge - item.offset) / distance).coerceIn(0f, 1f)
}

private const val RISE_DURATION_NANOS = 320_000_000L
private const val RISE_UNSEEN = -1L
private const val RISE_DONE = -2L

/** Per-row state for [riseIn]: a single timestamp, no Compose State or coroutine. */
internal class RiseSlot {
    var startNanos: Long = RISE_UNSEEN
}

/**
 * One shared frame clock per [LazyListState]: sleeps at 0% CPU when idle, and ticks frames only
 * while at least one card is within its 320 ms rise window. Also tracks scroll direction so a fast
 * fling that carries a card past [riseProgress] == 1 in a single frame still triggers its rise,
 * while cards entering from the top or already visible on initial open never do.
 */
internal class RiseClock(val state: LazyListState) {
    var frameNanos by mutableLongStateOf(0L)
        private set

    private var activeUntilNanos = 0L
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private var lastIndex = -1
    private var lastOffset = -1
    private var scrollingDown = false

    fun isScrollingDown(): Boolean {
        val idx = state.firstVisibleItemIndex
        val off = state.firstVisibleItemScrollOffset
        if (lastIndex >= 0) {
            if (idx > lastIndex || (idx == lastIndex && off > lastOffset)) {
                scrollingDown = true
            } else if (idx < lastIndex || (idx == lastIndex && off < lastOffset)) {
                scrollingDown = false
            }
        }
        lastIndex = idx
        lastOffset = off
        return scrollingDown && state.isScrollInProgress
    }

    fun requestFramesUntil(endNanos: Long) {
        if (endNanos > activeUntilNanos) {
            activeUntilNanos = endNanos
            wake.trySend(Unit)
        }
    }

    suspend fun run() {
        for (signal in wake) {
            while (true) {
                val now = withFrameNanos { it }
                frameNanos = now
                if (now >= activeUntilNanos) break
            }
        }
    }
}

@Composable
internal fun rememberRiseClock(state: LazyListState): RiseClock {
    val clock = remember(state) { RiseClock(state) }
    LaunchedEffect(clock) { clock.run() }
    return clock
}

/**
 * [key]'s card rising in: it grows from 94% to full size and rises the last 16dp as it comes up
 * from behind the bottom bar, paced to at least 320 ms (ease-out) by [clock] — matching Library's
 * exact motion. Cards already past the bottom rise zone when first seen (entering from the top or
 * carried past in a single fast-fling frame) stay full width so they never dip in the sides. Pure
 * draw-phase ([graphicsLayer] only — zero per-row coroutines or recompositions).
 */
internal fun Modifier.riseIn(
    clock: RiseClock,
    key: Any,
    slot: RiseSlot,
    enabled: Boolean = true,
    // See riseProgress: null, the list's bottom padding.
    coveredBottom: androidx.compose.ui.unit.Dp? = null,
): Modifier {
    if (!enabled) return this
    return graphicsLayer {
        val state = clock.state
        val posP = state.riseProgress(key, this, coveredBottom) ?: return@graphicsLayer
        val now = System.nanoTime()

        if (slot.startNanos == RISE_UNSEEN) {
            if (posP < 1f) {
                slot.startNanos = now
                clock.requestFramesUntil(now + RISE_DURATION_NANOS)
            } else {
                slot.startNanos = RISE_DONE
                return@graphicsLayer
            }
        }

        if (slot.startNanos == RISE_DONE) return@graphicsLayer

        // Subscribe this draw pass to the shared clock while the card is still rising.
        @Suppress("UNUSED_VARIABLE")
        val tick = clock.frameNanos
        val elapsed = (now - slot.startNanos).coerceAtLeast(0L)
        if (elapsed >= RISE_DURATION_NANOS && posP >= 1f) {
            slot.startNanos = RISE_DONE
            return@graphicsLayer
        }
        val rawTimed = (elapsed.toFloat() / RISE_DURATION_NANOS).coerceIn(0f, 1f)
        val timedP = 1f - (1f - rawTimed) * (1f - rawTimed)
        val p = minOf(posP, timedP)
        if (p >= 1f) return@graphicsLayer
        val eased = 1f - (1f - p) * (1f - p)
        scaleX = 0.94f + 0.06f * eased
        scaleY = scaleX
        translationY = (1f - eased) * 16.dp.toPx()
        transformOrigin = TransformOrigin(0.5f, 1f)
    }
}
