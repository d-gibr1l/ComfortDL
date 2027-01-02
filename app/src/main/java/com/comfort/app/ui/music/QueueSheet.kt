package com.comfort.app.ui.music

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.media3.common.Player
import com.comfort.app.R
import com.comfort.app.music.MusicPlayer
import com.comfort.app.music.Song
import com.comfort.app.theme.HeaderFontFamily
import com.comfort.app.ui.icons.rounded.DragHandle
import com.comfort.app.ui.icons.rounded.PlaylistRemove
import com.comfort.app.ui.icons.rounded.Repeat
import com.comfort.app.ui.icons.rounded.RepeatOne
import com.comfort.app.ui.icons.rounded.Shuffle
import com.comfort.app.ui.icons.rounded.SkipNext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlin.math.abs
import kotlin.math.round

private val ROW_HEIGHT = 72.dp
private val ROW_SHAPE = RoundedCornerShape(16.dp)
private val AUTO_SCROLL_EDGE_ZONE = 64.dp
private val AUTO_SCROLL_MAX_SPEED = 900.dp // per second at full edge depth
private val AUTO_SCROLL_PULL_ARM = 8.dp
private val HANDLE_HIT_WIDTH = 64.dp
private const val QUEUE_SWIPE_POSITIONAL_FRACTION = 0.22f
private val QUEUE_SWIPE_MAX_THRESHOLD = 88.dp
private val QUEUE_SWIPE_MIN_FLICK_DISTANCE = 18.dp

/** Slow-drag distance threshold for queue row swipes: ~22% of row width, capped so wide screens
 * never require dragging halfway across the screen. */
internal fun queueSwipePositionalThresholdPx(totalDistancePx: Float, maxThresholdPx: Float): Float =
    minOf(totalDistancePx * QUEUE_SWIPE_POSITIONAL_FRACTION, maxThresholdPx).coerceAtLeast(1f)

/** Guard against accidental micro-jitters while letting fast flicks register without requiring
 * the user to drag halfway across the row. */
internal fun queueSwipeShouldConfirm(slidPx: Float, minFlickDistancePx: Float): Boolean =
    slidPx >= minFlickDistancePx

/**
 * Whether row [rowPos] should render in the dimmed "already played" state (above the currently
 * playing track), accounting for live drag positions so surrounding cards smoothly darken as the
 * active track moves below them and brighten as it moves above them.
 */
internal fun isRowPlayedDuringDrag(
    rowPos: Int,
    isCurrentTrack: Boolean,
    currentPos: Int,
    draggingActive: Boolean,
    dragStart: Int,
    dragTarget: Int,
): Boolean {
    if (isCurrentTrack || currentPos < 0) return false
    if (!draggingActive) return rowPos < currentPos
    val effectiveRowPos = when {
        rowPos == dragStart -> dragTarget
        rowPos in (dragStart + 1)..dragTarget -> rowPos - 1
        rowPos in dragTarget until dragStart -> rowPos + 1
        else -> rowPos
    }
    val effectiveCurrentPos = when {
        currentPos == dragStart -> dragTarget
        currentPos in (dragStart + 1)..dragTarget -> currentPos - 1
        currentPos in dragTarget until dragStart -> currentPos + 1
        else -> currentPos
    }
    return effectiveRowPos < effectiveCurrentPos
}

/**
 * Target queue index for moving the track at [fromPos] so it plays immediately after [currentPos]
 * via Media3 `moveMediaItem(from, to)` / `list.add(to, list.removeAt(from))`.
 *
 * Returns `null` if [fromPos] is the currently playing track, already directly next, or any index
 * is out of bounds.
 */
internal fun playNextTargetIndex(fromPos: Int, currentPos: Int, queueSize: Int): Int? {
    if (queueSize <= 1) return null
    if (fromPos !in 0 until queueSize || currentPos !in 0 until queueSize) return null
    if (fromPos == currentPos || fromPos == currentPos + 1) return null
    return if (fromPos > currentPos + 1) currentPos + 1 else currentPos
}

/**
 * Edge-zone auto-scroll velocity (px/sec) for a pointer at [pointerY] inside a viewport of height
 * [viewportHeight]. Negative scrolls up (toward item 0), positive scrolls down, 0 is the idle
 * middle zone. Short viewports clamp the effective edge zone so top and bottom zones never overlap.
 */
internal fun edgeAutoScrollSpeed(
    pointerY: Float,
    viewportHeight: Float,
    topInset: Float,
    bottomInset: Float,
    edgeZonePx: Float,
    maxSpeedPxPerSec: Float,
): Float {
    val usableHeight = viewportHeight - topInset - bottomInset
    if (usableHeight <= 0f || edgeZonePx <= 0f || maxSpeedPxPerSec <= 0f) return 0f
    val edge = minOf(edgeZonePx, usableHeight * 0.35f)
    val topZoneEnd = topInset + edge
    val bottomZoneStart = viewportHeight - bottomInset - edge
    return when {
        pointerY < topZoneEnd -> {
            val intensity = ((topZoneEnd - pointerY) / edge).coerceIn(0f, 1f)
            -intensity * maxSpeedPxPerSec
        }
        pointerY > bottomZoneStart -> {
            val intensity = ((pointerY - bottomZoneStart) / edge).coerceIn(0f, 1f)
            intensity * maxSpeedPxPerSec
        }
        else -> 0f
    }
}

/** Clamps a raw vertical drag offset so the dragged item stays within `[0, itemCount - 1]`. */
internal fun clampDragOffset(dragStart: Int, rawOffsetPx: Float, rowHeightPx: Float, itemCount: Int): Float {
    if (itemCount <= 0 || rowHeightPx <= 0f) return 0f
    val minOffset = -dragStart * rowHeightPx
    val maxOffset = (itemCount - 1 - dragStart) * rowHeightPx
    return rawOffsetPx.coerceIn(minOffset, maxOffset)
}

/** Target row index for a dragged item starting at [dragStart] shifted by [dragOffsetPx]. */
internal fun computeDragTarget(dragStart: Int, dragOffsetPx: Float, rowHeightPx: Float, itemCount: Int): Int {
    if (itemCount <= 0) return -1
    if (rowHeightPx <= 0f) return dragStart.coerceIn(0, itemCount - 1)
    return (dragStart + round(dragOffsetPx / rowHeightPx).toInt()).coerceIn(0, itemCount - 1)
}

/** Moves the element at [from] to [to] (matching Media3 `moveMediaItem` semantics). */
internal fun <T> moveQueueItem(items: List<T>, from: Int, to: Int): List<T> {
    if (from == to || from !in items.indices || to !in items.indices) return items
    return items.toMutableList().also { it.add(to, it.removeAt(from)) }
}

private fun queueItemKeys(rows: List<Pair<Int, Song>>): List<String> {
    val seen = HashMap<String, Int>(rows.size)
    return rows.map { (_, song) ->
        val n = seen.merge(song.id, 1, Int::plus)!!
        "${song.id}#$n"
    }
}

/**
 * The queue, from Now Playing (its queue button, or a swipe up), dark over the player's own
 * backdrop: "Up next" with how many songs are left, shuffle and repeat, then the song on as a lit
 * card, the songs already played (faded) above it and those to come below. A tap plays one, the
 * handle drags one to a new place (with shuffle off: a shuffled order is the player's own), a
 * swipe left takes one out, a swipe right moves one to play next, and Clear leaves only the song
 * on.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
/** [headerScrolls]: "Up next", shuffle and repeat scroll away with the songs (landscape, short on height). */
internal fun QueuePanel(headerScrolls: Boolean = false) {
    val state by MusicPlayer.state.collectAsState()
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val isRtl = layoutDirection == LayoutDirection.Rtl
    val rowHeightPx = with(density) { ROW_HEIGHT.toPx() }
    val edgeZonePx = with(density) { AUTO_SCROLL_EDGE_ZONE.toPx() }
    val maxAutoScrollSpeedPx = with(density) { AUTO_SCROLL_MAX_SPEED.toPx() }
    val edgePullArmPx = with(density) { AUTO_SCROLL_PULL_ARM.toPx() }
    val handleHitWidthPx = with(density) { HANDLE_HIT_WIDTH.toPx() }
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val navBarBottomPx by rememberUpdatedState(with(density) { navBarBottom.toPx() })
    val haptics = LocalHapticFeedback.current

    // The rows as shown: the player's queue, kept as is while a row is dragged. The dragged row
    // stays in its slot (drawn in a floating overlay under the finger so auto-scrolling past its
    // original slot never disposes the gesture or hides the card) and the rows it passes slide
    // aside; the queue is reordered once, on drop.
    // Held only from a drag/move's start until the player has the new order: [heldRows] over
    // [heldFrom]. Once the player's queue is no longer [heldFrom], it's shown as is in the same
    // frame so the "playing" highlight never flashes on the wrong song.
    var heldRows by remember { mutableStateOf<List<Pair<Int, Song>>?>(null) }
    var heldFrom by remember { mutableStateOf<List<Pair<Int, Song>>?>(null) }
    var dragging by remember { mutableStateOf<Int?>(null) }
    var dragStart by remember { mutableIntStateOf(0) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var dragStartItemTopY by remember { mutableFloatStateOf(0f) }
    var dragFingerStartY by remember { mutableFloatStateOf(0f) }
    var totalFingerDeltaY by remember { mutableFloatStateOf(0f) }
    var scrollDeltaY by remember { mutableFloatStateOf(0f) }
    var livePointerY by remember { mutableFloatStateOf(0f) }
    var lastHapticTarget by remember { mutableIntStateOf(-1) }
    var startedInTopZone by remember { mutableStateOf(false) }
    var startedInBottomZone by remember { mutableStateOf(false) }
    var leftTopZone by remember { mutableStateOf(true) }
    var leftBottomZone by remember { mutableStateOf(true) }
    var listHeightPx by remember { mutableFloatStateOf(0f) }
    var listWidthPx by remember { mutableFloatStateOf(0f) }

    // Suppress LazyColumn placement animation across a drag-drop commit (and the subsequent
    // MusicPlayer.move queue sync) because surrounding cards were ALREADY shifted into their new
    // visual positions during the drag — letting animateItem() re-animate them caused a visible jump.
    var suppressDropPlacement by remember { mutableStateOf(false) }
    var dropPlacementGen by remember { mutableIntStateOf(0) }
    LaunchedEffect(dropPlacementGen) {
        if (dropPlacementGen > 0) {
            withFrameNanos {}
            withFrameNanos {}
            suppressDropPlacement = false
        }
    }

    // Smooth settle animation for the dropped (or cancelled) card gliding into its target slot.
    var settleKey by remember { mutableStateOf<String?>(null) }
    var settleInitialOffset by remember { mutableFloatStateOf(0f) }
    var settleGen by remember { mutableIntStateOf(0) }
    var settleStartedGen by remember { mutableIntStateOf(0) }
    val settleAnim = remember { Animatable(0f) }
    LaunchedEffect(settleGen) {
        if (settleKey != null && abs(settleInitialOffset) > 0.5f) {
            settleAnim.snapTo(settleInitialOffset)
            settleStartedGen = settleGen
            settleAnim.animateTo(
                0f,
                spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
            )
        }
        settleKey = null
    }

    // A function, not a value: pointer and swipe handlers read the live rows through it.
    fun shownRows() = heldRows?.takeIf { dragging != null || state.queue == heldFrom } ?: state.queue
    val rows = shownRows()
    LaunchedEffect(state.queue) {
        if (dragging == null && state.queue != heldFrom) {
            heldRows = null
            heldFrom = null
        }
    }

    val headerOffset = if (headerScrolls) 1 else 0
    // Where the song on is, once (not per row).
    val currentPos = remember(rows, state.index) { rows.indexOfFirst { it.first == state.index } }
    val keys = remember(rows) { queueItemKeys(rows) }
    val upcoming = if (currentPos >= 0) rows.size - currentPos - 1 else rows.size
    val dragTarget by remember(rowHeightPx, rows.size) {
        androidx.compose.runtime.derivedStateOf {
            if (dragging == null) -1 else computeDragTarget(dragStart, dragOffset, rowHeightPx, rows.size)
        }
    }
    val reorderable = !state.shuffle
    // Opens on the song on (the played ones above it, a scroll up).
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = currentPos.coerceAtLeast(0) + headerOffset)

    // Frame-timed edge-zone auto-scroll while dragging a queue row near the top or bottom edge.
    LaunchedEffect(dragging != null, density) {
        if (dragging == null) return@LaunchedEffect
        var lastFrameNanos = 0L
        while (dragging != null) {
            val dtSec = withFrameNanos { frameNanos ->
                val dt = if (lastFrameNanos == 0L) 0f else ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                lastFrameNanos = frameNanos
                dt
            }
            if (dragging == null || dtSec <= 0f) continue
            val speedPerSec = edgeAutoScrollSpeed(
                pointerY = livePointerY,
                viewportHeight = listHeightPx,
                topInset = 0f,
                bottomInset = navBarBottomPx,
                edgeZonePx = edgeZonePx,
                maxSpeedPxPerSec = maxAutoScrollSpeedPx,
            )
            val allowUp = speedPerSec < 0f && (!startedInTopZone || leftTopZone || totalFingerDeltaY <= -edgePullArmPx)
            val allowDown = speedPerSec > 0f && (!startedInBottomZone || leftBottomZone || totalFingerDeltaY >= edgePullArmPx)
            val effectiveSpeed = when {
                allowUp && listState.canScrollBackward -> speedPerSec
                allowDown && listState.canScrollForward -> speedPerSec
                else -> 0f
            }
            if (effectiveSpeed != 0f) {
                val consumed = listState.scrollBy(effectiveSpeed * dtSec)
                if (consumed != 0f) {
                    scrollDeltaY += consumed
                    val currentCount = shownRows().size
                    val clamped = clampDragOffset(dragStart, dragOffset + consumed, rowHeightPx, currentCount)
                    dragOffset = clamped
                    val newTarget = computeDragTarget(dragStart, clamped, rowHeightPx, currentCount)
                    if (newTarget != lastHapticTarget) {
                        lastHapticTarget = newTarget
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    }
                }
            }
        }
    }

    val header: @Composable () -> Unit = {
        Box(Modifier.fillMaxWidth().padding(top = 10.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(width = 32.dp, height = 4.dp).clip(RoundedCornerShape(2.dp)).background(Ink.copy(alpha = 0.35f)))
        }
        // "Up next" and how many, Clear; then shuffle and repeat.
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.queue_up_next), style = MaterialTheme.typography.titleLarge.copy(fontFamily = HeaderFontFamily), fontWeight = FontWeight.Bold, color = Ink)
                Text(
                    pluralStringResource(R.plurals.queue_songs_count, upcoming, upcoming),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = HeaderFontFamily),
                    color = Ink.copy(alpha = 0.6f),
                )
            }
            if (state.count > 1) {
                // A pill with an icon, as Now Playing's Queue one: plain text was easy to miss.
                FilledTonalButton(
                    onClick = MusicPlayer::clearQueue,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = Ink.copy(alpha = 0.16f),
                        contentColor = Ink,
                    ),
                    contentPadding = PaddingValues(start = 14.dp, end = 18.dp),
                    modifier = Modifier.padding(end = 12.dp),
                    shape = com.comfort.app.theme.ContinuousCapsuleShape,
                ) {
                    Icon(Icons.Rounded.PlaylistRemove, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.search_clear), fontFamily = HeaderFontFamily, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ModeChip(
                selected = state.shuffle,
                label = stringResource(R.string.shuffle),
                icon = Icons.Rounded.Shuffle,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                    MusicPlayer.toggleShuffle()
                },
            )
            val repeatDescription = stringResource(
                when (state.repeatMode) {
                    Player.REPEAT_MODE_ONE -> R.string.repeat_this_song
                    Player.REPEAT_MODE_ALL -> R.string.repeat_all
                    else -> R.string.repeat_off
                }
            )
            ModeChip(
                selected = state.repeatMode != Player.REPEAT_MODE_OFF,
                label = stringResource(R.string.queue_repeat),
                icon = if (state.repeatMode == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                description = repeatDescription,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                    MusicPlayer.cycleRepeat()
                },
            )
        }
    }

    // List-level handle drag detector so auto-scrolling the dragged item's original slot off-screen
    // never cancels the active gesture.
    val dragModifier = if (!reorderable) Modifier else Modifier.pointerInput(headerScrolls, isRtl, density) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val widthPx = listWidthPx
            if (widthPx <= 0f) return@awaitEachGesture
            val inHandle = if (isRtl) {
                down.position.x <= handleHitWidthPx
            } else {
                down.position.x >= widthPx - handleHitWidthPx
            }
            if (!inHandle) return@awaitEachGesture

            val initialLayout = listState.layoutInfo
            val hitItem = initialLayout.visibleItemsInfo.firstOrNull { item ->
                val top = item.offset - initialLayout.viewportStartOffset
                down.position.y >= top && down.position.y < top + item.size
            } ?: return@awaitEachGesture

            val initialRows = shownRows()
            val initialRowPos = hitItem.index - headerOffset
            if (initialRowPos !in initialRows.indices) return@awaitEachGesture
            val itemQueueIndex = initialRows[initialRowPos].first
            val fallbackItemTopY = (hitItem.offset - initialLayout.viewportStartOffset).toFloat()

            // Claim vertical drags from the handle before LazyColumn/SwipeToDismissBox hit touchSlop,
            // while letting clearly horizontal swipes fall through to SwipeToDismissBox.
            val slop = viewConfiguration.touchSlop * 0.75f
            var started = false
            var finishedCleanly = false
            var lastFingerY = down.position.y
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) {
                        if (started) {
                            change.consume()
                            finishedCleanly = true
                        }
                        break
                    }
                    if (!started) {
                        val dx = change.position.x - down.position.x
                        val dy = change.position.y - down.position.y
                        if (dx * dx + dy * dy < slop * slop) continue
                        if (abs(dx) > abs(dy) * 1.5f) {
                            return@awaitEachGesture
                        }
                        val latestRows = shownRows()
                        val livePos = latestRows.indexOfFirst { it.first == itemQueueIndex }
                        if (livePos !in latestRows.indices) return@awaitEachGesture

                        started = true
                        change.consume()
                        val liveLayout = listState.layoutInfo
                        val liveItem = liveLayout.visibleItemsInfo.firstOrNull { it.index == livePos + headerOffset }
                        val liveTopY = liveItem?.let { (it.offset - liveLayout.viewportStartOffset).toFloat() } ?: fallbackItemTopY

                        val usableHeight = listHeightPx - navBarBottomPx
                        val effEdge = if (usableHeight > 0f) minOf(edgeZonePx, usableHeight * 0.35f) else 0f
                        startedInTopZone = down.position.y < effEdge
                        startedInBottomZone = usableHeight > 0f && down.position.y > usableHeight - effEdge
                        leftTopZone = !startedInTopZone
                        leftBottomZone = !startedInBottomZone

                        settleKey = null
                        heldFrom = state.queue
                        heldRows = latestRows
                        dragStart = livePos
                        dragStartItemTopY = liveTopY
                        dragFingerStartY = change.position.y
                        lastFingerY = change.position.y
                        totalFingerDeltaY = 0f
                        scrollDeltaY = 0f
                        livePointerY = change.position.y
                        dragOffset = 0f
                        lastHapticTarget = livePos
                        dragging = itemQueueIndex
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    } else {
                        change.consume()
                        val py = change.position.y
                        val dy = py - lastFingerY
                        lastFingerY = py
                        livePointerY = py
                        totalFingerDeltaY = py - dragFingerStartY

                        val usableHeight = listHeightPx - navBarBottomPx
                        val effEdge = if (usableHeight > 0f) minOf(edgeZonePx, usableHeight * 0.35f) else 0f
                        if (py >= effEdge) leftTopZone = true
                        if (usableHeight > 0f && py <= usableHeight - effEdge) leftBottomZone = true

                        val currentRows = shownRows()
                        val clamped = clampDragOffset(dragStart, dragOffset + dy, rowHeightPx, currentRows.size)
                        dragOffset = clamped
                        val newTarget = computeDragTarget(dragStart, clamped, rowHeightPx, currentRows.size)
                        if (newTarget != lastHapticTarget) {
                            lastHapticTarget = newTarget
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        }
                    }
                }
            } finally {
                if (started && dragging != null) {
                    val from = dragStart
                    val current = shownRows()
                    if (finishedCleanly && from in current.indices) {
                        val to = computeDragTarget(from, dragOffset, rowHeightPx, current.size)
                        val residual = dragOffset - (to - from) * rowHeightPx
                        val anchorIndex = listState.firstVisibleItemIndex
                        val anchorOffset = listState.firstVisibleItemScrollOffset
                        val moved = to != from && to in current.indices
                        val newRows = if (moved) moveQueueItem(current, from, to) else null
                        val targetList = newRows ?: current
                        val targetPos = if (moved) to else from
                        settleKey = queueItemKeys(targetList).getOrNull(targetPos)
                        settleInitialOffset = residual
                        settleGen++

                        heldRows = newRows
                        if (!moved) heldFrom = null
                        if (moved) {
                            suppressDropPlacement = true
                            dropPlacementGen++
                        }
                        dragging = null
                        dragOffset = 0f
                        scrollDeltaY = 0f
                        totalFingerDeltaY = 0f

                        if (moved) {
                            // Keep the viewport anchored by index/offset so moving the first
                            // visible item (such as the currently playing track) down never
                            // makes LazyColumn jump to follow its key.
                            listState.requestScrollToItem(anchorIndex, anchorOffset)
                            MusicPlayer.move(from, to)
                        }
                        haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                    } else {
                        val residual = dragOffset
                        if (from in current.indices && abs(residual) > 0.5f) {
                            settleKey = queueItemKeys(current).getOrNull(from)
                            settleInitialOffset = residual
                            settleGen++
                        }
                        dragging = null
                        dragOffset = 0f
                        scrollDeltaY = 0f
                        totalFingerDeltaY = 0f
                        heldRows = null
                        heldFrom = null
                    }
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (!headerScrolls) header()
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .onSizeChanged {
                    listWidthPx = it.width.toFloat()
                    listHeightPx = it.height.toFloat()
                }
                .then(dragModifier),
        ) {
            LazyColumn(
                state = listState,
                userScrollEnabled = dragging == null,
                // Clears the navigation bar at the end.
                contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp + navBarBottom),
                modifier = Modifier.fillMaxSize(),
            ) {
                // Keyed by the song (and which copy, for one queued twice), not its place in the
                // queue: a reorder renumbers the places, and every row below was rebuilt (its
                // cover reloading: a flicker on drop).
                if (headerScrolls) item(key = "queue_header") { Column { header() } }
                itemsIndexed(rows, key = { pos, _ -> keys[pos] }) { pos, (index, song) ->
                    val rowKey = keys[pos]
                    val isDragged = dragging == index
                    val isSettling = dragging == null && rowKey == settleKey
                    // A row the dragged one passes moves a slot up or down out of its way.
                    val shift = when {
                        dragging == null || isDragged -> 0f
                        pos in (dragStart + 1)..dragTarget -> -rowHeightPx
                        pos in dragTarget until dragStart -> rowHeightPx
                        else -> 0f
                    }
                    val shown by animateFloatAsState(
                        shift,
                        animationSpec = if (dragging == null) snap() else spring(stiffness = 600f),
                        label = "queueShift",
                    )
                    val settleY = if (isSettling) {
                        if (settleStartedGen == settleGen) settleAnim.value else settleInitialOffset
                    } else 0f

                    val playNextTarget = if (!reorderable || dragging != null) {
                        null
                    } else {
                        playNextTargetIndex(pos, currentPos, rows.size)
                    }
                    // Keep animateItem always attached; disable placementSpec only during drag and
                    // its immediate drop commit so surrounding rows never jump after a drag reorder,
                    // while swipe-left removal and swipe-right Play next animate smoothly.
                    val itemAnimModifier = Modifier.animateItem(
                        fadeInSpec = androidx.compose.animation.core.tween(180),
                        placementSpec = if (dragging != null || suppressDropPlacement) {
                            null
                        } else {
                            spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow,
                            )
                        },
                        fadeOutSpec = androidx.compose.animation.core.tween(180),
                    )
                    val rowPlayed = isRowPlayedDuringDrag(
                        rowPos = pos,
                        isCurrentTrack = index == state.index,
                        currentPos = currentPos,
                        draggingActive = dragging != null,
                        dragStart = dragStart,
                        dragTarget = dragTarget,
                    )

                    QueueRow(
                        song = song,
                        played = rowPlayed,
                        current = index == state.index,
                        dragged = false,
                        isPlaying = state.isPlaying,
                        onClick = { MusicPlayer.playAt(index) },
                        showHandle = reorderable,
                        // Swipe left to remove a song (not the one playing, and not while dragging).
                        onRemove = if (index == state.index || dragging != null) null else ({ MusicPlayer.removeAt(index) }),
                        // Swipe right to move a song directly after the currently playing track.
                        onPlayNext = if (playNextTarget == null) null else ({
                            val current = shownRows()
                            val from = current.indexOfFirst { it.first == index }
                            val curPos = current.indexOfFirst { it.first == state.index }
                            val to = playNextTargetIndex(from, curPos, current.size)
                            if (to != null && to != from) {
                                val anchorIndex = listState.firstVisibleItemIndex
                                val anchorOffset = listState.firstVisibleItemScrollOffset
                                heldFrom = state.queue
                                heldRows = moveQueueItem(current, from, to)
                                listState.requestScrollToItem(anchorIndex, anchorOffset)
                                MusicPlayer.move(from, to)
                            }
                        }),
                        modifier = itemAnimModifier
                            .then(if (isSettling) Modifier.zIndex(1f) else Modifier)
                            .graphicsLayer {
                                // Original slot stays hidden while the floating overlay draws the dragged card.
                                alpha = if (isDragged) 0f else 1f
                                translationY = when {
                                    isDragged -> 0f
                                    dragging != null -> shown
                                    isSettling -> settleY
                                    else -> 0f
                                }
                            },
                    )
                }
            }

            // Floating overlay for the dragged row: stays glued under the finger even when
            // edge auto-scroll moves its original slot completely out of the viewport.
            val draggedRow = dragging?.let { dragIdx -> rows.getOrNull(dragStart)?.takeIf { it.first == dragIdx } }
            if (draggedRow != null) {
                val (dragIdx, dragSong) = draggedRow
                val overlayPlayed = if (dragIdx != state.index && currentPos >= 0) {
                    val newCurrent = currentPos -
                        (if (dragStart < currentPos && dragTarget >= currentPos) 1 else 0) +
                        (if (dragStart > currentPos && dragTarget <= currentPos) 1 else 0)
                    dragTarget < newCurrent
                } else false
                val draggedVisualTopY = dragStartItemTopY + dragOffset - scrollDeltaY
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .zIndex(2f)
                        .graphicsLayer { translationY = draggedVisualTopY }
                        .padding(horizontal = 12.dp, vertical = 3.dp),
                ) {
                    QueueRowContent(
                        song = dragSong,
                        played = overlayPlayed,
                        current = dragIdx == state.index,
                        dragged = true,
                        isPlaying = state.isPlaying,
                        onClick = {},
                        showHandle = reorderable,
                        onRemove = null,
                        onPlayNext = null,
                    )
                }
            }
        }
    }
}

/** Shuffle or repeat, as a chip under "Up next": white when on. */
@Composable
private fun ModeChip(selected: Boolean, label: String, icon: ImageVector, onClick: () -> Unit, description: String? = null) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, fontFamily = HeaderFontFamily) },
        leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp)) },
        shape = RoundedCornerShape(50),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Ink.copy(alpha = 0.08f),
            labelColor = Ink.copy(alpha = 0.85f),
            iconColor = Ink.copy(alpha = 0.85f),
            selectedContainerColor = Ink,
            selectedLabelColor = Paper,
            selectedLeadingIconColor = Paper,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = Ink.copy(alpha = 0.25f),
            selectedBorderWidth = 0.dp,
        ),
        modifier = if (description != null) Modifier.semantics { contentDescription = description } else Modifier,
    )
}

@Composable
private fun QueueRow(
    song: Song,
    played: Boolean,
    current: Boolean,
    dragged: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    showHandle: Boolean,
    modifier: Modifier = Modifier,
    /** Swiped left to remove (null: can't be — the song on or while dragging). */
    onRemove: (() -> Unit)? = null,
    /** Swiped right to move to play next (null: playing, already next, shuffled, or dragging). */
    onPlayNext: (() -> Unit)? = null,
) {
    // Always wrapped in QueueSwipeCard (directions simply switched on/off) so changing
    // eligibility as a drag starts/ends never rebuilds the row or reloads its cover.
    QueueSwipeCard(
        onRemove = onRemove,
        onPlayNext = onPlayNext,
        modifier = modifier.padding(horizontal = 12.dp, vertical = 3.dp),
        shape = ROW_SHAPE,
    ) {
        QueueRowContent(
            song = song,
            played = played,
            current = current,
            dragged = dragged,
            isPlaying = isPlaying,
            onClick = onClick,
            showHandle = showHandle,
            onRemove = onRemove,
            onPlayNext = onPlayNext,
        )
    }
}

/**
 * Bidirectional swipe wrapper dedicated to music queue rows:
 * - Swipe left ([SwipeToDismissBoxValue.EndToStart]): removes the track from the queue.
 * - Swipe right ([SwipeToDismissBoxValue.StartToEnd]): moves the track to play next and springs
 *   back to settled while `animateItem()` smoothly animates the card into the play-next slot.
 */
@Composable
private fun QueueSwipeCard(
    onRemove: (() -> Unit)?,
    onPlayNext: (() -> Unit)?,
    modifier: Modifier = Modifier,
    shape: Shape = ROW_SHAPE,
    content: @Composable () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val latestOnRemove by rememberUpdatedState(onRemove)
    val latestOnPlayNext by rememberUpdatedState(onPlayNext)
    val removed = remember { booleanArrayOf(false) }
    val playNextTriggered = remember { booleanArrayOf(false) }
    val density = LocalDensity.current
    val maxThresholdPx = with(density) { QUEUE_SWIPE_MAX_THRESHOLD.toPx() }
    val minFlickPx = with(density) { QUEUE_SWIPE_MIN_FLICK_DISTANCE.toPx() }
    val stateRef = remember { arrayOfNulls<SwipeToDismissBoxState>(1) }
    val dismissState = remember(density) {
        // confirmValueChange is intentionally used to veto short flicks and spring back Play Next.
        @Suppress("DEPRECATION")
        SwipeToDismissBoxState(
            initialValue = SwipeToDismissBoxValue.Settled,
            density = density,
            confirmValueChange = { value ->
                if (value != SwipeToDismissBoxValue.Settled) {
                    val slid = stateRef[0]?.let { runCatching { abs(it.requireOffset()) }.getOrNull() } ?: 0f
                    if (!queueSwipeShouldConfirm(slid, minFlickPx)) {
                        return@SwipeToDismissBoxState false
                    }
                }
                when (value) {
                    SwipeToDismissBoxValue.EndToStart -> {
                        val remove = latestOnRemove ?: return@SwipeToDismissBoxState false
                        if (!removed[0]) {
                            removed[0] = true
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                            remove()
                        }
                        true
                    }
                    SwipeToDismissBoxValue.StartToEnd -> {
                        val playNext = latestOnPlayNext ?: return@SwipeToDismissBoxState false
                        if (!playNextTriggered[0]) {
                            playNextTriggered[0] = true
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                            playNext()
                        }
                        // Return false so the card springs smoothly back to Settled while
                        // animateItem() slides it into the play-next slot.
                        false
                    }
                    SwipeToDismissBoxValue.Settled -> true
                }
            },
            positionalThreshold = { totalDistance ->
                queueSwipePositionalThresholdPx(totalDistance, maxThresholdPx)
            },
        )
    }
    stateRef[0] = dismissState

    val direction = dismissState.dismissDirection
    SideEffect {
        if (direction == SwipeToDismissBoxValue.Settled) {
            playNextTriggered[0] = false
        }
    }

    // Defensive reset if a duplicate-song key inherits a dismissed card state.
    if (dismissState.currentValue == SwipeToDismissBoxValue.EndToStart) {
        LaunchedEffect(dismissState) {
            delay(500L)
            removed[0] = false
            dismissState.snapTo(SwipeToDismissBoxValue.Settled)
        }
    }

    // Threshold haptics only while actively swiped, avoiding per-card observers during list flings.
    if ((onRemove != null || onPlayNext != null) && direction != SwipeToDismissBoxValue.Settled) {
        LaunchedEffect(dismissState) {
            snapshotFlow { dismissState.targetValue }
                .drop(1)
                .collect { target ->
                    haptics.performHapticFeedback(
                        if (target != SwipeToDismissBoxValue.Settled) {
                            HapticFeedbackType.GestureThresholdActivate
                        } else {
                            HapticFeedbackType.SegmentTick
                        }
                    )
                }
        }
    }

    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier,
        enableDismissFromStartToEnd = onPlayNext != null,
        enableDismissFromEndToStart = onRemove != null,
        backgroundContent = {
            if (direction != SwipeToDismissBoxValue.Settled) {
                val isRemove = direction == SwipeToDismissBoxValue.EndToStart
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .layout { measurable, constraints ->
                            // Reveal only the strip uncovered by the card (rows are see-through).
                            val slid = abs(runCatching { dismissState.requireOffset() }.getOrDefault(0f)).toInt()
                                .coerceIn(0, constraints.maxWidth)
                            val placeable = measurable.measure(constraints.copy(minWidth = slid, maxWidth = slid))
                            layout(constraints.maxWidth, placeable.height) {
                                val x = if (isRemove) constraints.maxWidth - slid else 0
                                placeable.placeRelative(x, 0)
                            }
                        }
                        .clip(shape)
                        .background(
                            if (isRemove) MaterialTheme.colorScheme.errorContainer
                            else MaterialTheme.colorScheme.primaryContainer
                        )
                        .padding(horizontal = 24.dp),
                    contentAlignment = if (isRemove) Alignment.CenterEnd else Alignment.CenterStart,
                ) {
                    if (isRemove) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = stringResource(R.string.sponsorblock_remove),
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    } else {
                        Icon(
                            Icons.Rounded.SkipNext,
                            contentDescription = stringResource(R.string.queue_up_next),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }
        },
    ) {
        content()
    }
}

@Composable
private fun QueueRowContent(
    song: Song,
    played: Boolean,
    current: Boolean,
    dragged: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    showHandle: Boolean,
    onRemove: (() -> Unit)?,
    onPlayNext: (() -> Unit)?,
) {
    val playedAlpha by animateFloatAsState(
        targetValue = if (played) 0.45f else 1f,
        animationSpec = androidx.compose.animation.core.tween(220),
        label = "queuePlayed",
    )
    val removeLabel = stringResource(R.string.sponsorblock_remove)
    val playNextLabel = stringResource(R.string.queue_up_next)
    val latestOnRemove by rememberUpdatedState(onRemove)
    val latestOnPlayNext by rememberUpdatedState(onPlayNext)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(ROW_HEIGHT - 6.dp)
            .then(if (dragged) Modifier.shadow(12.dp, ROW_SHAPE) else Modifier)
            .clip(ROW_SHAPE)
            .background(
                when {
                    // Lifted: solid, over the rows it passes. A grey of the player's own (#2E2E2E on
                    // the dark one), so its Ink text stays readable on the light player too.
                    dragged -> lerp(Paper, Ink, 0.18f)
                    // The song on: a lit card.
                    current -> Ink.copy(alpha = 0.14f)
                    else -> Color.Transparent
                }
            )
            .then(if (current) Modifier.border(1.dp, Ink.copy(alpha = 0.18f), ROW_SHAPE) else Modifier)
            .then(
                if (onRemove != null || onPlayNext != null) {
                    Modifier.semantics {
                        customActions = buildList {
                            if (onPlayNext != null) {
                                add(CustomAccessibilityAction(playNextLabel) {
                                    latestOnPlayNext?.invoke()
                                    true
                                })
                            }
                            if (onRemove != null) {
                                add(CustomAccessibilityAction(removeLabel) {
                                    latestOnRemove?.invoke()
                                    true
                                })
                            }
                        }
                    }
                } else Modifier
            )
            .clickable(onClick = onClick)
            .padding(start = 8.dp, end = 4.dp)
            // Already played: faded (eased, as a dragged song crosses the one on).
            .graphicsLayer { alpha = playedAlpha },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(50.dp).clip(RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
            CoverImage(song, blurred = false, modifier = Modifier.size(50.dp))
            // The song playing: bars over its cover (still while paused).
            if (current) {
                Box(Modifier.size(50.dp).background(Color.Black.copy(alpha = 0.45f)))
                PlayingBars(animating = isPlaying)
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                song.title,
                style = MaterialTheme.typography.bodyLarge.copy(fontFamily = HeaderFontFamily),
                fontWeight = if (current) FontWeight.Bold else FontWeight.Medium,
                color = Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            song.subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = Ink.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (showHandle) {
            Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.DragHandle, contentDescription = stringResource(R.string.drag_to_reorder), tint = Ink.copy(alpha = 0.55f))
            }
        }
    }
}

/** Three bars rising and falling over the playing song's cover (Auxio's playing indicator). */
@Composable
private fun PlayingBars(animating: Boolean) {
    val lifecycleState by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val foreground = lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
    // Paused or backgrounded: still bars, and no infinite animation ticking every frame.
    if (!animating || !foreground) {
        StaticBars(listOf(0.5f, 0.8f, 0.6f))
        return
    }
    val transition = rememberInfiniteTransition(label = "bars")
    val bar0 = transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(450, delayMillis = 0), RepeatMode.Reverse),
        label = "bar0",
    )
    val bar1 = transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(450, delayMillis = 180), RepeatMode.Reverse),
        label = "bar1",
    )
    val bar2 = transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(450, delayMillis = 90), RepeatMode.Reverse),
        label = "bar2",
    )
    val bottomOrigin = remember { androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f) }
    val barShape = remember { RoundedCornerShape(2.dp) }
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom, modifier = Modifier.height(18.dp)) {
        for (state in arrayOf(bar0, bar1, bar2)) {
            Box(
                Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .graphicsLayer {
                        transformOrigin = bottomOrigin
                        scaleY = state.value
                    }
                    .clip(barShape)
                    .background(Color.White),
            )
        }
    }
}

@Composable
private fun StaticBars(heights: List<Float>) {
    val barShape = remember { RoundedCornerShape(2.dp) }
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom, modifier = Modifier.height(18.dp)) {
        heights.forEach { h ->
            // White, not Ink: always over the cover darkened under them, on the light player too.
            Box(Modifier.width(4.dp).fillMaxHeight(h).clip(barShape).background(Color.White))
        }
    }
}
