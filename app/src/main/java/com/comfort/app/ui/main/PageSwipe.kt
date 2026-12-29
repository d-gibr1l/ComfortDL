package com.comfort.app.ui.main

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

// A flick this fast (page widths per second) turns the page however short it was (a quick
// flick barely moves it before the finger's off); slower, it settles to the nearest page.
internal const val FLING_WIDTHS_PER_SECOND = 0.6f
internal const val FLING_MIN_PROGRESS = 0.02f
internal const val SETTLE_STIFFNESS = 320f
internal const val SETTLE_VISIBILITY_THRESHOLD = 0.0005f

// How far past the touch slop an ordinary swipe has to go before the page takes it: the page's
// own sideways gestures start at one slop, so they always get the swipe first. When catching a
// page that is already mid-settle, a smaller threshold keeps consecutive fast flicks instant.
private const val TAKE_AFTER_SLOPS = 1.5f
private const val CATCH_TAKE_SLOPS = 0.45f

/**
 * Decides which page a released swipe settles onto along the continuous page track.
 * [pageVelocity] is positive when moving toward higher page indices (flicking left in LTR).
 */
internal fun resolveSwipeTarget(
    scrollPos: Float,
    dragStartPos: Float,
    maxDragAbs: Float,
    pageVelocity: Float,
    pageCount: Int,
    cancelled: Boolean,
    dragAnchorPage: Int,
    caughtFromSettle: Boolean,
    caughtTarget: Int?,
): Int {
    val maxPage = (pageCount - 1).coerceAtLeast(0)
    if (cancelled) {
        return (if (caughtFromSettle) caughtTarget ?: scrollPos.roundToInt() else dragAnchorPage)
            .coerceIn(0, maxPage)
    }
    val dragDelta = scrollPos - dragStartPos
    val canFling = maxDragAbs > FLING_MIN_PROGRESS
    if (canFling && pageVelocity > FLING_WIDTHS_PER_SECOND) {
        val nextFromPos = floor(scrollPos + 1e-4f).toInt() + 1
        val target = if (caughtFromSettle && caughtTarget != null && scrollPos < caughtTarget && dragDelta > 0f) {
            maxOf(nextFromPos, caughtTarget + 1)
        } else {
            nextFromPos
        }
        return target.coerceIn(0, maxPage)
    }
    if (canFling && pageVelocity < -FLING_WIDTHS_PER_SECOND) {
        val prevFromPos = ceil(scrollPos - 1e-4f).toInt() - 1
        val target = if (caughtFromSettle && caughtTarget != null && scrollPos > caughtTarget && dragDelta < 0f) {
            minOf(prevFromPos, caughtTarget - 1)
        } else {
            prevFromPos
        }
        return target.coerceIn(0, maxPage)
    }
    return scrollPos.roundToInt().coerceIn(0, maxPage)
}

/**
 * For a critically damped spring (dampingRatio = 1f), an inward velocity above
 * sqrt(stiffness) * |remaining| overshoots past the page edge and bounces back.
 * Clamping only the inward speed keeps fast flicks snappy while guaranteeing a
 * monotonic, silky deceleration into rest.
 */
internal fun clampSettleVelocity(remaining: Float, rawVelocity: Float, stiffness: Float): Float {
    val maxInwardSpeed = sqrt(stiffness) * abs(remaining)
    return when {
        remaining > 0f && rawVelocity > maxInwardSpeed -> maxInwardSpeed
        remaining < 0f && rawVelocity < -maxInwardSpeed -> -maxInwardSpeed
        else -> rawVelocity
    }
}

/**
 * Swiping sideways between pages — the main ones (Home, Library, Queue, Settings, in that order),
 * and the Queue's status filters (Running, In Queue, ...): the pages ride on one continuous
 * horizontal track ([scrollPos]) so fast consecutive flicks glide seamlessly across multiple pages
 * with zero teleport, zero stale-index flash, and zero intermediate tab commits.
 *
 * Who gets a sideways swipe is decided where it starts:
 * - on a swipe-to-remove card ([pageSwipeEdges]), its middle removes the card and its outer
 *   strips (the thumbnail and the ⋮ menu columns) turn the page — taken before the card sees it;
 * - anywhere else, the page turns only if nothing on it wanted the drag first: a row that
 *   scrolls sideways, a slider, a list scrolling up and down all keep their gestures.
 * Taps on the nav bar and Back keep their own transitions; this only adds the swipe.
 *
 * Pages run along the line of text, like the nav bar's buttons: the next one is to the right, or to
 * the left in a right-to-left language. Only [pageSwipeLayer] and [pageSwipeArea] deal in screen
 * pixels, through [dir].
 */
@Stable
class PageSwipeState internal constructor(
    private val scope: CoroutineScope,
    private val current: State<Int>,
    private val pageCount: State<Int>,
    private val allowed: State<Boolean>,
    private val onSettled: State<(Int) -> Unit>,
    // A new swipe may catch the settling of the one before without snapping it (see [catchSettle]).
    private val quickSwipes: Boolean = false,
) {
    /** Continuous page coordinate in [0f, (pageCount - 1).toFloat()]. Read only inside draw/layout
     * closures ([drawPosition] / [pageSwipeLayer]), never in composition, so 120Hz drags and
     * settles trigger zero recompositions. */
    internal var scrollPos by mutableFloatStateOf(0f)

    /** 1, or -1 in a right-to-left language: screen pixels times this are along the line. */
    internal var dir by mutableFloatStateOf(1f)

    /** Monotonically expanded range of pages involved in the active swipe or settle; null at rest.
     * Only changes at swipe start, end, or when crossing into a new page index, never per frame. */
    var activeRange by mutableStateOf<IntRange?>(null)
        private set

    val isActive: Boolean
        get() = activeRange != null

    val involvedPages: IntRange
        get() = activeRange ?: IntRange.EMPTY

    /** Non-null while dragging or settling (holds the latest targeted/neighbor page); null at rest. */
    var neighbor by mutableStateOf<Int?>(null)
        private set

    /** The page a swipe let go is settling onto, from the moment it's let go (or preserved while
     * catching a settle so the nav bar highlight glides forward smoothly without twitching back);
     * null otherwise. */
    var landing by mutableStateOf<Int?>(null)
        private set

    /** Set by a page while it needs sideways drags for itself (Library while selecting). */
    var blocked by mutableStateOf(false)

    /** Pointers that came down in a card's page-turning strips (see [pageSwipeEdges]). */
    internal val edgeDowns = mutableSetOf<PointerId>()

    /** Backwards-compatible fraction relative to the active starting page. */
    internal val offset: Float
        get() = if (activeRange != null) activeCurrent() - scrollPos else 0f

    // After finishSettle() commits a swipe, Compose may not have recomposed `current` yet; keep
    // the committed page live until `current` catches up so back-to-back swipes never read a stale
    // page index.
    private var committedFrom: Int = -1
    private var committedPage: Int? = null

    private var settleJob: Job? = null
    private var settleTarget: Int? = null
    private var caughtFromSettle: Boolean = false
    private var caughtTarget: Int? = null
    private var dragStartPos: Float = 0f
    private var dragAnchorPage: Int = 0
    private var maxDragAbs: Float = 0f
    private var dragging: Boolean = false

    private fun activeCurrent(): Int {
        val committed = committedPage
        return if (committed != null && current.value == committedFrom) committed else current.value
    }

    /** Whether [page] is part of the continuous strip currently being moved or settled. */
    fun involves(page: Int): Boolean = activeRange?.let { page in it } == true

    /**
     * The continuous position used in draw/layout layers. While active, returns the live [scrollPos]
     * so stale Compose `selected` values never cause a 1-frame jump.
     */
    internal fun drawPosition(selected: Int): Float {
        if (activeRange != null) return scrollPos
        val committed = committedPage
        if (committed != null && selected == committedFrom) return committed.toFloat()
        return selected.toFloat()
    }

    internal fun canStart(): Boolean = allowed.value && !blocked && (activeRange == null || caughtFromSettle)

    /**
     * A finger down while the last swipe is still settling: with [quickSwipes], pauses the spring
     * at the exact live [scrollPos] without snapping or committing an intermediate page, so the
     * next drag or flick continues smoothly right from under the finger.
     */
    internal fun catchSettle(): Boolean {
        if (!quickSwipes || !allowed.value || blocked) return false
        val activeTarget = settleTarget ?: return false
        settleJob?.cancel()
        settleJob = null
        caughtFromSettle = true
        caughtTarget = activeTarget
        settleTarget = null
        return true
    }

    /** Resumes a caught settle if the touch ended without taking a drag (tap, vertical scroll, etc.). */
    internal fun resumeCaughtSettle() {
        if (!caughtFromSettle || dragging) return
        val maxPage = (pageCount.value - 1).coerceAtLeast(0)
        val target = (caughtTarget ?: scrollPos.roundToInt()).coerceIn(0, maxPage)
        caughtFromSettle = false
        caughtTarget = null
        startSettle(target, pageVelocity = 0f)
    }

    internal fun canMoveIn(alignedDx: Float): Boolean {
        val maxPage = (pageCount.value - 1).coerceAtLeast(0)
        if (maxPage <= 0) return false
        if (caughtFromSettle) return true
        val cur = activeCurrent()
        return (alignedDx < 0f && cur < maxPage) || (alignedDx > 0f && cur > 0)
    }

    internal fun beginDrag(initialAlignedDx: Float) {
        val maxPage = (pageCount.value - 1).coerceAtLeast(0)
        if (!caughtFromSettle) {
            val cur = activeCurrent().coerceIn(0, maxPage)
            scrollPos = cur.toFloat()
            dragAnchorPage = cur
            val initialNeighbor = (if (initialAlignedDx < 0f) cur + 1 else cur - 1).coerceIn(0, maxPage)
            activeRange = minOf(cur, initialNeighbor)..maxOf(cur, initialNeighbor)
            neighbor = initialNeighbor
            landing = null
            committedFrom = -1
            committedPage = null
        } else {
            dragAnchorPage = scrollPos.roundToInt().coerceIn(0, maxPage)
            expandVisibleBounds(includePage = caughtTarget)
        }
        dragStartPos = scrollPos
        maxDragAbs = 0f
        dragging = true
    }

    /** Moves the track by [screenFraction] (`dx * dir / width`, negative when dragging left in LTR). */
    internal fun dragBy(screenFraction: Float) {
        if (!dragging) return
        val maxPage = (pageCount.value - 1).coerceAtLeast(0)
        scrollPos = (scrollPos - screenFraction).coerceIn(0f, maxPage.toFloat())
        maxDragAbs = maxOf(maxDragAbs, abs(scrollPos - dragStartPos))
        expandVisibleBounds(includePage = null)
    }

    /** The finger lifted: settles cleanly onto the target page with clamped inward velocity. */
    internal fun release(screenVelocity: Float, cancelled: Boolean = false) {
        if (!dragging) return
        dragging = false
        val pageVelocity = if (cancelled) 0f else -screenVelocity
        val targetPage = resolveSwipeTarget(
            scrollPos = scrollPos,
            dragStartPos = dragStartPos,
            maxDragAbs = maxDragAbs,
            pageVelocity = pageVelocity,
            pageCount = pageCount.value,
            cancelled = cancelled,
            dragAnchorPage = dragAnchorPage,
            caughtFromSettle = caughtFromSettle,
            caughtTarget = caughtTarget,
        )
        caughtFromSettle = false
        caughtTarget = null
        startSettle(targetPage, pageVelocity)
    }

    /** Interrupts any active drag or settle and smoothly glides to [targetPage] along the
     * continuous track (used when Back is pressed before a page swipe finishes settling). */
    fun redirectTo(targetPage: Int) {
        if (activeRange == null) return
        settleJob?.cancel()
        settleJob = null
        dragging = false
        caughtFromSettle = false
        caughtTarget = null
        startSettle(targetPage, pageVelocity = 0f)
    }

    private fun startSettle(targetPage: Int, pageVelocity: Float) {
        val maxPage = (pageCount.value - 1).coerceAtLeast(0)
        val clampedTarget = targetPage.coerceIn(0, maxPage)
        settleTarget = clampedTarget
        landing = if (clampedTarget != current.value) clampedTarget else null
        expandVisibleBounds(includePage = clampedTarget)
        if (neighbor != clampedTarget) neighbor = clampedTarget
        val targetValue = clampedTarget.toFloat()
        val remaining = targetValue - scrollPos
        val settleVelocity = clampSettleVelocity(remaining, pageVelocity, SETTLE_STIFFNESS)
        if (abs(remaining) < SETTLE_VISIBILITY_THRESHOLD && abs(settleVelocity) < 0.05f) {
            finishSettle(clampedTarget)
            return
        }
        var job: Job? = null
        job = scope.launch(start = CoroutineStart.LAZY) {
            animate(
                initialValue = scrollPos,
                targetValue = targetValue,
                initialVelocity = settleVelocity,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = SETTLE_STIFFNESS,
                    visibilityThreshold = SETTLE_VISIBILITY_THRESHOLD,
                ),
            ) { value, _ ->
                if (settleJob === job) scrollPos = value
            }
            if (settleJob === job) finishSettle(clampedTarget)
        }
        settleJob = job
        job.start()
    }

    private fun finishSettle(targetPage: Int) {
        settleJob = null
        settleTarget = null
        caughtFromSettle = false
        caughtTarget = null
        dragging = false
        // One snapshot, so no frame shows the new page selected but still shifted aside.
        Snapshot.withMutableSnapshot {
            scrollPos = targetPage.toFloat()
            if (targetPage != current.value || (committedPage != null && committedPage != targetPage)) {
                committedFrom = current.value
                committedPage = targetPage
                onSettled.value(targetPage)
            } else {
                committedFrom = -1
                committedPage = null
            }
            activeRange = null
            neighbor = null
            landing = null
        }
    }

    private fun expandVisibleBounds(includePage: Int?) {
        val maxPage = (pageCount.value - 1).coerceAtLeast(0)
        var lo = floor(scrollPos).toInt().coerceIn(0, maxPage)
        var hi = ceil(scrollPos).toInt().coerceIn(0, maxPage)
        if (includePage != null) {
            val inc = includePage.coerceIn(0, maxPage)
            lo = minOf(lo, inc)
            hi = maxOf(hi, inc)
        }
        val existing = activeRange
        if (existing != null) {
            lo = minOf(lo, existing.first)
            hi = maxOf(hi, existing.last)
        }
        val nextRange = lo..hi
        if (activeRange != nextRange) {
            activeRange = nextRange
        }
        val nextNeighbor = (includePage ?: if (scrollPos >= dragStartPos) hi else lo).coerceIn(0, maxPage)
        if (neighbor != nextNeighbor) {
            neighbor = nextNeighbor
        }
    }
}

@Composable
fun rememberPageSwipeState(current: Int, allowed: Boolean, pageCount: Int = 3, quickSwipes: Boolean = false, onSettled: (Int) -> Unit): PageSwipeState {
    val scope = rememberCoroutineScope()
    val currentState = rememberUpdatedState(current)
    val pageCountState = rememberUpdatedState(pageCount)
    val allowedState = rememberUpdatedState(allowed)
    val onSettledState = rememberUpdatedState(onSettled)
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    return remember { PageSwipeState(scope, currentState, pageCountState, allowedState, onSettledState, quickSwipes) }
        .also { it.dir = if (rtl) -1f else 1f }
}

/** The page swipe the content belongs to (the main pages', or the Queue's filters'), for the
 * swipe-to-remove cards' page-turning strips; null where there's none. */
val LocalPageSwipe = staticCompositionLocalOf<PageSwipeState?> { null }

/** Where [page] sits while a swipe moves it: its offset along the continuous page track. */
fun Modifier.pageSwipeLayer(state: PageSwipeState, page: Int, selected: Int): Modifier =
    graphicsLayer { translationX = (page - state.drawPosition(selected)) * size.width * state.dir }

/**
 * Takes sideways swipes over the pages. Watches each gesture until it's clearly sideways —
 * [TAKE_AFTER_SLOPS] touch slops across from rest (or [CATCH_TAKE_SLOPS] when catching a settling
 * page), more than it moved up or down — and then takes it if it started in a card's page-turning
 * strip, was caught mid-settle, or if nothing on the page has used it by then. From then on every
 * move is the page's, consumed before anything under it.
 */
fun Modifier.pageSwipeArea(state: PageSwipeState): Modifier = pointerInput(state) {
    val slop = viewConfiguration.touchSlop
    awaitEachGesture {
        // Cards add to this as they see the same down, after this (they're further in).
        state.edgeDowns.clear()
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val wasCaught = state.catchSettle()
        if (!state.canStart()) {
            if (wasCaught) state.resumeCaughtSettle()
            return@awaitEachGesture
        }
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var dx = 0f
        var dy = 0f
        var dragTaken = false
        val takeSlops = if (wasCaught) CATCH_TAKE_SLOPS else TAKE_AFTER_SLOPS
        try {
            while (!dragTaken) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                if (event.changes.count { it.pressed } > 1) return@awaitEachGesture
                if (!change.pressed) {
                    // Lifted before any move carried it far enough to take: a very fast flick does
                    // most of its distance in the lift itself (one move, or none, then the up), and
                    // was simply dropped. Clearly sideways and past the same distance, it turns the
                    // page, at the speed it was flicked.
                    val step = change.positionChangeIgnoreConsumed()
                    val flickX = dx + step.x
                    val flickY = dy + step.y
                    val systemCancelled = change.isConsumed || change.uptimeMillis == change.previousUptimeMillis
                    if (!systemCancelled && abs(flickX) > slop * takeSlops && abs(flickX) > abs(flickY) && state.canMoveIn(flickX * state.dir)) {
                        val width = size.width.toFloat().coerceAtLeast(1f)
                        tracker.addPointerInputChange(change)
                        // Down and up alone (no move between) give the tracker nothing to measure:
                        // then it's the whole distance over the whole time.
                        val tracked = tracker.calculateVelocity().x
                        val elapsed = (change.uptimeMillis - down.uptimeMillis).coerceAtLeast(1L)
                        val velocity = if (tracked != 0f) tracked else flickX * 1000f / elapsed
                        dragTaken = true
                        state.beginDrag(flickX * state.dir)
                        state.dragBy(flickX * state.dir / width)
                        state.release(velocity * state.dir / width)
                    }
                    return@awaitEachGesture
                }
                val step = change.positionChangeIgnoreConsumed()
                dx += step.x
                dy += step.y
                tracker.addPointerInputChange(change)
                if (abs(dy) > slop && abs(dy) >= abs(dx)) return@awaitEachGesture
                if (wasCaught || down.id in state.edgeDowns) {
                    val threshold = slop * if (wasCaught) CATCH_TAKE_SLOPS else 1f
                    if (abs(dx) > threshold && abs(dx) > abs(dy) && state.canMoveIn(dx * state.dir)) {
                        dragTaken = true
                        change.consume()
                        break
                    }
                    continue
                }
                // Everything else: this same move once the page has had it.
                val after = awaitPointerEvent(PointerEventPass.Main)
                val mine = after.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                if (mine.isConsumed) return@awaitEachGesture
                if (abs(dx) > slop * TAKE_AFTER_SLOPS && state.canMoveIn(dx * state.dir)) {
                    dragTaken = true
                    mine.consume()
                    break
                }
            }
        } finally {
            if (wasCaught && !dragTaken) state.resumeCaughtSettle()
        }
        state.beginDrag(dx * state.dir)
        val width = size.width.toFloat().coerceAtLeast(1f)
        // The distance it took to be taken counts too: a flick taken on one long move then lifted
        // otherwise stayed at 0 and snapped back, however fast.
        state.dragBy(dx * state.dir / width)
        var cancelled = true
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                    // Compose turns a cancelled gesture into a release of its own: already
                    // consumed, at the same time as the event before. A real lift is neither.
                    cancelled = change.isConsumed || change.uptimeMillis == change.previousUptimeMillis
                    if (!cancelled) tracker.addPointerInputChange(change)
                    break
                }
                // With the moves Android batched into this event (its history), not just the
                // newest: when bringing in the next page stalls a frame (the Queue's Errored list,
                // say), the moves arrive batched, and without them the lift looked like the finger
                // had stopped — velocity 0, so a quick flick snapped back.
                tracker.addPointerInputChange(change)
                state.dragBy(change.positionChangeIgnoreConsumed().x * state.dir / width)
                change.consume()
            }
        } finally {
            // Also here when the gesture ended any other way (this handler cancelled): back.
            state.release(tracker.calculateVelocity().x * state.dir / width, cancelled)
        }
    }
}

/** On a swipe-to-remove card: a touch landing within [zone] of either side (the thumbnail and ⋮
 * columns) turns the page instead of removing the card. Only marks the touch; [pageSwipeArea]
 * decides once it's clearly sideways, and takes it before the card can. */
fun Modifier.pageSwipeEdges(state: PageSwipeState, zone: Dp = 80.dp): Modifier = pointerInput(state) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val z = zone.toPx()
        if (down.position.x < z || down.position.x > size.width - z) state.edgeDowns.add(down.id)
    }
}
