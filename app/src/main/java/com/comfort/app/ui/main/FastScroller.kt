package com.comfort.app.ui.main

import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.comfort.app.data.DownloadEntity
import com.comfort.app.theme.HeaderFontFamily
import com.comfort.app.util.MediaShape
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

private const val FAST_SCROLLER_HIDE_DELAY_MS = 1500L

/**
 * Material 3 / Google Photos-style fast scroller anchored along the right edge.
 *
 * Slides in automatically when the list scrolls (only if content is taller than ~2 viewports),
 * auto-hides after [FAST_SCROLLER_HIDE_DELAY_MS] of inactivity, excludes its live thumb rectangle
 * from Android's right-edge Back gesture while visible, and shows a floating label bubble with
 * subtle haptics while dragging.
 *
 * [fraction] is read inside layout/graphicsLayer phases so scrolling never recomposes the host.
 */
@Composable
internal fun FastScroller(
    fraction: () -> Float,
    scrollable: () -> Boolean,
    isScrolling: () -> Boolean,
    scrollActivityKey: () -> Any,
    onScrub: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** When true (e.g. Library scroll-to-top FAB), freezes the thumb where it is and fades it out
     * cleanly in place without rocketing upward or popping back in when the jump finishes. */
    fadeOutQuietly: Boolean = false,
    reducedMotion: Boolean = false,
    topPadding: Dp = 0.dp,
    bottomPadding: Dp = 0.dp,
    onScrubStart: () -> Unit = {},
    onScrubEnd: () -> Unit = {},
    bubbleLabel: (Float) -> String? = { null },
    hapticKey: (Float, String?) -> Any? = { _, label -> label },
) {
    val view = LocalView.current
    val density = LocalDensity.current

    val currentFraction by rememberUpdatedState(fraction)
    val currentScrollable by rememberUpdatedState(scrollable)
    val currentIsScrolling by rememberUpdatedState(isScrolling)
    val currentActivityKey by rememberUpdatedState(scrollActivityKey)
    val currentOnScrub by rememberUpdatedState(onScrub)
    val currentOnScrubStart by rememberUpdatedState(onScrubStart)
    val currentOnScrubEnd by rememberUpdatedState(onScrubEnd)
    val currentBubbleLabel by rememberUpdatedState(bubbleLabel)
    val currentHapticKey by rememberUpdatedState(hapticKey)

    var visible by remember { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var frozenFraction by remember { mutableStateOf<Float?>(null) }
    var quietFading by remember { mutableStateOf(false) }
    var trackHeightPx by remember { mutableIntStateOf(0) }
    var lastHapticBucket by remember { mutableStateOf<Any?>(null) }

    // Freeze the thumb in place synchronously on the very frame fadeOutQuietly engages so it never
    // chases a programmatic scroll-to-top while fading out.
    if (fadeOutQuietly && frozenFraction == null && (visible || isDragging)) {
        frozenFraction = (if (isDragging) dragFraction else currentFraction()).coerceIn(0f, 1f)
        quietFading = true
    }

    // Track scroll activity without recomposing the host screen: show immediately on scroll,
    // keep visible while scrolling or dragging, then fade out after 1.5 s of idle.
    LaunchedEffect(enabled, fadeOutQuietly) {
        if (!enabled) {
            visible = false
            isDragging = false
            return@LaunchedEffect
        }
        if (fadeOutQuietly) {
            visible = false
            isDragging = false
            return@LaunchedEffect
        }
        // After a quiet fade (scroll-to-top FAB), ignore brief non-scrolling metric ticks at the
        // top so the scroller doesn't pop back in on arrival — but if the user starts scrolling
        // again immediately (even during that window), show the scroller right away.
        val quietEndMs = if (quietFading) android.os.SystemClock.uptimeMillis() + 180L else 0L
        var seenInitial = false
        var initialKey: Any? = null
        snapshotFlow { Triple(currentIsScrolling(), currentActivityKey(), currentScrollable()) }
            .distinctUntilChanged()
            .collect { (scrolling, key, canScroll) ->
                if (!canScroll) {
                    if (!isDragging) visible = false
                    return@collect
                }
                if (scrolling) {
                    frozenFraction = null
                    quietFading = false
                    visible = true
                    seenInitial = true
                    initialKey = key
                    return@collect
                }
                if (!seenInitial) {
                    seenInitial = true
                    initialKey = key
                    return@collect
                }
                if (key != initialKey) {
                    if (quietFading && android.os.SystemClock.uptimeMillis() < quietEndMs) {
                        initialKey = key
                        return@collect
                    }
                    frozenFraction = null
                    quietFading = false
                    visible = true
                }
            }
    }

    LaunchedEffect(visible, isDragging, enabled, fadeOutQuietly) {
        if (!enabled || fadeOutQuietly || !visible || isDragging) return@LaunchedEffect
        snapshotFlow { Pair(currentIsScrolling(), currentActivityKey()) }
            .distinctUntilChanged()
            .collectLatest { (scrolling, _) ->
                if (!scrolling && !isDragging) {
                    delay(FAST_SCROLLER_HIDE_DELAY_MS)
                    if (!isDragging && !currentIsScrolling()) {
                        visible = false
                    }
                }
            }
    }

    val shown = enabled && !fadeOutQuietly && (visible || isDragging)
    val showProgress by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(durationMillis = if (shown) 140 else if (quietFading) 220 else 260),
        label = "fast-scroller-visibility",
    )
    LaunchedEffect(showProgress, fadeOutQuietly) {
        if (!fadeOutQuietly && showProgress <= 0.001f && frozenFraction != null) {
            frozenFraction = null
        }
    }
    val bubbleProgress by animateFloatAsState(
        targetValue = if (isDragging && enabled) 1f else 0f,
        animationSpec = tween(durationMillis = if (isDragging) 130 else 180),
        label = "fast-scroller-bubble",
    )

    val thumbWidth by animateDpAsState(
        targetValue = if (isDragging) 36.dp else 30.dp,
        animationSpec = tween(150),
        label = "fast-scroller-thumb-width",
    )
    val thumbHeight by animateDpAsState(
        targetValue = if (isDragging) 52.dp else 46.dp,
        animationSpec = tween(150),
        label = "fast-scroller-thumb-height",
    )
    val thumbContainerColor by animateColorAsState(
        targetValue = if (isDragging) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = tween(150),
        label = "fast-scroller-thumb-bg",
    )
    val thumbContentColor by animateColorAsState(
        targetValue = if (isDragging) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = tween(150),
        label = "fast-scroller-thumb-fg",
    )
    val thumbBorderColor by animateColorAsState(
        targetValue = if (isDragging) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        },
        animationSpec = tween(150),
        label = "fast-scroller-thumb-border",
    )

    val baseThumbHeightPx = with(density) { 48.dp.toPx() }
    val exclusionHalfHeightPx = with(density) { 40.dp.toPx() }

    fun displayedFraction(): Float =
        (frozenFraction ?: if (isDragging) dragFraction else currentFraction()).coerceIn(0f, 1f)

    fun thumbTopPx(availableHeightPx: Float): Float {
        val travel = (availableHeightPx - baseThumbHeightPx).coerceAtLeast(0f)
        return displayedFraction() * travel
    }

    // Keep the last non-blank bubble label while fading out on release.
    var activeLabel by remember { mutableStateOf<String?>(null) }
    if (isDragging) {
        val next = currentBubbleLabel(dragFraction)
        if (!next.isNullOrBlank()) activeLabel = next
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(top = topPadding, bottom = bottomPadding),
    ) {
        // Floating label bubble beside the thumb while scrubbing.
        if (bubbleProgress > 0.01f && !activeLabel.isNullOrBlank()) {
            val bubbleGapPx = with(density) { (thumbWidth + 14.dp).roundToPx() }
            Surface(
                shape = RoundedCornerShape(
                    topStart = 24.dp,
                    bottomStart = 24.dp,
                    topEnd = 24.dp,
                    bottomEnd = 6.dp,
                ),
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shadowElevation = 6.dp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        val trackH = trackHeightPx.toFloat().coerceAtLeast(baseThumbHeightPx)
                        val thumbCenterY = thumbTopPx(trackH) + baseThumbHeightPx / 2f
                        val y = (thumbCenterY - placeable.height / 2f)
                            .roundToInt()
                            .coerceIn(0, (trackH - placeable.height).toInt().coerceAtLeast(0))
                        layout(placeable.width, placeable.height) {
                            placeable.placeRelative(x = -bubbleGapPx, y = y)
                        }
                    }
                    .graphicsLayer {
                        alpha = bubbleProgress
                        if (!reducedMotion) {
                            val s = 0.86f + 0.14f * bubbleProgress
                            scaleX = s
                            scaleY = s
                            translationX = (1f - bubbleProgress) * 12.dp.toPx()
                        }
                    },
            ) {
                Text(
                    text = activeLabel.orEmpty(),
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFamily = HeaderFontFamily,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }

        // Right-edge track container for measuring height and gesture exclusion. Intentionally has
        // NO pointerInput of its own: a full-height pointerInput overlay above an AndroidView
        // (LibraryRecyclerList) wins Compose hit-testing even without consuming events, which
        // blocked card More (⋮) buttons and scrolling along the right edge.
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(48.dp)
                .onSizeChanged { trackHeightPx = it.height }
                .systemGestureExclusion { coords ->
                    if (!(enabled && (visible || isDragging)) || coords.size.height <= 0) {
                        Rect.Zero
                    } else {
                        val centerY = thumbTopPx(coords.size.height.toFloat()) + baseThumbHeightPx / 2f
                        val top = (centerY - exclusionHalfHeightPx).coerceAtLeast(0f)
                        val bottom = (centerY + exclusionHalfHeightPx).coerceAtMost(coords.size.height.toFloat())
                        Rect(0f, top, coords.size.width.toFloat(), bottom)
                    }
                },
        ) {
            if (showProgress > 0.01f) {
                Surface(
                    shape = RoundedCornerShape(
                        topStart = 24.dp,
                        bottomStart = 24.dp,
                        topEnd = 6.dp,
                        bottomEnd = 6.dp,
                    ),
                    color = thumbContainerColor,
                    border = BorderStroke(1.dp, thumbBorderColor),
                    shadowElevation = if (isDragging) 8.dp else 4.dp,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(width = thumbWidth, height = thumbHeight)
                        .graphicsLayer {
                            val trackH = trackHeightPx.toFloat().coerceAtLeast(baseThumbHeightPx)
                            val centerY = thumbTopPx(trackH) + baseThumbHeightPx / 2f
                            translationY = centerY - size.height / 2f
                            alpha = showProgress
                            if (!reducedMotion && !quietFading) {
                                translationX = (1f - showProgress) * (size.width + 4.dp.toPx())
                            }
                        },
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        val iconColor = thumbContentColor
                        Canvas(modifier = Modifier.size(width = 14.dp, height = 22.dp)) {
                            val cx = size.width / 2f
                            val halfW = size.width * 0.34f
                            val chevH = size.height * 0.17f
                            val stroke = Stroke(
                                width = 1.8.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round,
                            )
                            val upY = size.height * 0.35f
                            val upPath = Path().apply {
                                moveTo(cx - halfW, upY + chevH * 0.5f)
                                lineTo(cx, upY - chevH * 0.5f)
                                lineTo(cx + halfW, upY + chevH * 0.5f)
                            }
                            drawPath(upPath, color = iconColor, style = stroke)

                            val downY = size.height * 0.65f
                            val downPath = Path().apply {
                                moveTo(cx - halfW, downY - chevH * 0.5f)
                                lineTo(cx, downY + chevH * 0.5f)
                                lineTo(cx + halfW, downY - chevH * 0.5f)
                            }
                            drawPath(downPath, color = iconColor, style = stroke)
                        }
                    }
                }
            }

            // Compact hit target mounted ONLY over the visible thumb (and unmounted completely
            // once hidden) so the rest of the right edge passes every tap and scroll cleanly
            // through to the underlying RecyclerView / LazyGrid.
            if (shown) {
                var placedHitTopPx by remember { mutableFloatStateOf(0f) }
                var dragAnchorTopPx by remember { mutableFloatStateOf(0f) }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(width = 48.dp, height = 68.dp)
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            val trackH = trackHeightPx.toFloat().coerceAtLeast(baseThumbHeightPx)
                            val maxTop = (trackH - placeable.height).coerceAtLeast(0f)
                            val y = if (isDragging) {
                                dragAnchorTopPx.coerceIn(0f, maxTop)
                            } else {
                                val centerY = thumbTopPx(trackH) + baseThumbHeightPx / 2f
                                (centerY - placeable.height / 2f).coerceIn(0f, maxTop).also {
                                    placedHitTopPx = it
                                }
                            }
                            layout(placeable.width, placeable.height) {
                                placeable.placeRelative(0, y.roundToInt())
                            }
                        }
                        .pointerInput(enabled) {
                            if (!enabled) return@pointerInput
                            awaitEachGesture {
                                // Intercept on Initial pass when touching the visible thumb so neither
                                // the underlying list/RecyclerView nor PageSwipe can steal a drag.
                                val down = awaitFirstDown(
                                    requireUnconsumed = false,
                                    pass = PointerEventPass.Initial,
                                )
                                val trackH = trackHeightPx.toFloat()
                                if (trackH <= 0f || !currentScrollable()) return@awaitEachGesture

                                down.consume()
                                // Freeze the hit-target's layout Y for the duration of the drag so
                                // local pointer deltas stay exact while the visual thumb glides.
                                dragAnchorTopPx = placedHitTopPx
                                val travel = (trackH - baseThumbHeightPx).coerceAtLeast(1f)
                                val thumbCenterY = thumbTopPx(trackH) + baseThumbHeightPx / 2f
                                val downTrackY = dragAnchorTopPx + down.position.y
                                // Keep initial grab offset so touching slightly above/below center doesn't jump.
                                val touchOffsetY = downTrackY - thumbCenterY
                                var currentY = downTrackY
                                val initialFrac = ((currentY - touchOffsetY - baseThumbHeightPx / 2f) / travel).coerceIn(0f, 1f)

                                isDragging = true
                                visible = true
                                dragFraction = initialFrac
                                val startLabel = currentBubbleLabel(initialFrac)
                                if (!startLabel.isNullOrBlank()) activeLabel = startLabel
                                lastHapticBucket = currentHapticKey(initialFrac, startLabel)
                                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                currentOnScrubStart()
                                currentOnScrub(initialFrac)

                                try {
                                    val pointerId = down.id
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                        if (!change.pressed) {
                                            change.consume()
                                            break
                                        }
                                        val dy = change.positionChange().y
                                        change.consume()
                                        if (dy != 0f) {
                                            currentY += dy
                                            val nextFrac = ((currentY - touchOffsetY - baseThumbHeightPx / 2f) / travel).coerceIn(0f, 1f)
                                            if (nextFrac != dragFraction) {
                                                dragFraction = nextFrac
                                                currentOnScrub(nextFrac)
                                                val label = currentBubbleLabel(nextFrac)
                                                if (!label.isNullOrBlank()) activeLabel = label
                                                val bucket = currentHapticKey(nextFrac, label)
                                                if (bucket != null && bucket != lastHapticBucket) {
                                                    lastHapticBucket = bucket
                                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                                }
                                            }
                                        }
                                    }
                                } finally {
                                    isDragging = false
                                    currentOnScrubEnd()
                                }
                            }
                        },
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Geometry & scroll-mapping helpers (pure & unit-testable)
// ---------------------------------------------------------------------------

/** Exact integer-pixel row tops and total tile block height for a [JustifiedCell] layout. */
internal class GridGeometry(
    val rowTopsPx: IntArray,
    val totalTilesHeightPx: Int,
)

internal fun computeGridGeometry(
    cells: List<JustifiedCell>,
    gapPx: Int,
    density: Density,
): GridGeometry {
    if (cells.isEmpty()) return GridGeometry(IntArray(0), 0)
    val rowTopsPx = IntArray(cells.size)
    var yPx = 0
    var rowSpan = 0
    var rowHeightPx = 0
    for (i in cells.indices) {
        val cell = cells[i]
        val hPx = with(density) { cell.height.dp.roundToPx() }
        if (rowSpan > 0 && rowSpan + cell.span > JUSTIFIED_COLUMNS) {
            yPx += rowHeightPx + gapPx
            rowSpan = 0
            rowHeightPx = 0
        }
        rowTopsPx[i] = yPx
        rowSpan += cell.span
        if (hPx > rowHeightPx) rowHeightPx = hPx
        if (rowSpan >= JUSTIFIED_COLUMNS) {
            yPx += rowHeightPx + gapPx
            rowSpan = 0
            rowHeightPx = 0
        }
    }
    val totalHeight = if (rowSpan > 0) yPx + rowHeightPx else (yPx - gapPx).coerceAtLeast(0)
    return GridGeometry(rowTopsPx, totalHeight)
}

internal fun gridScrollFraction(
    gridState: LazyGridState,
    geometry: GridGeometry,
    headerPx: Float,
    gapPx: Int,
    bottomPaddingPx: Float,
): Float {
    val viewportPx = gridState.layoutInfo.viewportSize.height.toFloat()
    if (viewportPx <= 0f || geometry.rowTopsPx.isEmpty()) return 0f
    val totalPx = headerPx + gapPx + geometry.totalTilesHeightPx + bottomPaddingPx
    val maxScrollPx = (totalPx - viewportPx).coerceAtLeast(0f)
    if (maxScrollPx <= 1f) return 0f
    if (!gridState.canScrollForward) return 1f
    if (!gridState.canScrollBackward) return 0f

    val idx = gridState.firstVisibleItemIndex
    val offset = gridState.firstVisibleItemScrollOffset.toFloat()
    val currentPx = if (idx == 0) {
        offset
    } else {
        val cellIdx = (idx - 1).coerceIn(0, geometry.rowTopsPx.lastIndex)
        headerPx + gapPx + geometry.rowTopsPx[cellIdx] + offset
    }
    return (currentPx / maxScrollPx).coerceIn(0f, 1f)
}

internal fun gridIsScrollableEnough(
    gridState: LazyGridState,
    geometry: GridGeometry,
    headerPx: Float,
    gapPx: Int,
    bottomPaddingPx: Float,
): Boolean {
    val viewportPx = gridState.layoutInfo.viewportSize.height.toFloat()
    if (viewportPx <= 0f || geometry.rowTopsPx.isEmpty()) return false
    val totalPx = headerPx + gapPx + geometry.totalTilesHeightPx + bottomPaddingPx
    return totalPx > viewportPx * 2.0f
}

/** Maps a scrub [fraction] in 0..1 to a `(lazyGridItemIndex, scrollOffsetPx, dataCellIndex)` triple. */
internal fun gridScrubTarget(
    fraction: Float,
    geometry: GridGeometry,
    headerPx: Float,
    gapPx: Int,
    viewportPx: Float,
    bottomPaddingPx: Float,
): Triple<Int, Int, Int> {
    if (geometry.rowTopsPx.isEmpty()) return Triple(0, 0, 0)
    val clamped = fraction.coerceIn(0f, 1f)
    val totalPx = headerPx + gapPx + geometry.totalTilesHeightPx + bottomPaddingPx
    val maxScrollPx = (totalPx - viewportPx).coerceAtLeast(0f)
    if (clamped <= 0.001f || maxScrollPx <= 1f) return Triple(0, 0, 0)

    val targetY = clamped * maxScrollPx
    val tilesStart = headerPx + gapPx
    if (targetY < tilesStart) {
        return Triple(0, targetY.roundToInt().coerceAtLeast(0), 0)
    }
    val inTilesY = (targetY - tilesStart).coerceAtLeast(0f)
    // Binary search for the last cell whose rowTop <= inTilesY.
    var lo = 0
    var hi = geometry.rowTopsPx.lastIndex
    while (lo < hi) {
        val mid = (lo + hi + 1) ushr 1
        if (geometry.rowTopsPx[mid] <= inTilesY) lo = mid else hi = mid - 1
    }
    // Walk back to the first cell of that row so scrollToItem anchors on the row's start item.
    val rowTop = geometry.rowTopsPx[lo]
    var rowStart = lo
    while (rowStart > 0 && geometry.rowTopsPx[rowStart - 1] == rowTop) rowStart--
    val offsetPx = (inTilesY - rowTop).roundToInt().coerceAtLeast(0)
    val labelIdx = if (clamped >= 0.995f) geometry.rowTopsPx.lastIndex else rowStart
    return Triple(rowStart + 1, offsetPx, labelIdx)
}

/** Scroll fraction in 0..1 for a [LazyColumn] (with optional leading spacer/header items). */
internal fun lazyListScrollFraction(
    listState: LazyListState,
    headerItems: Int = 0,
): Float {
    val info = listState.layoutInfo
    val total = info.totalItemsCount
    if (total <= headerItems) return 0f
    if (!listState.canScrollForward) return 1f
    if (!listState.canScrollBackward) return 0f
    val visible = info.visibleItemsInfo
    if (visible.isEmpty()) return 0f

    val first = visible.first()
    val firstSize = first.size.coerceAtLeast(1)
    val firstProgress = listState.firstVisibleItemIndex +
        (listState.firstVisibleItemScrollOffset.toFloat() / firstSize).coerceIn(0f, 1f)

    // Estimate how many items fit in the viewport from visible data items.
    val viewportPx = (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(1)
    val dataVisible = visible.filter { it.index >= headerItems }
    val avgSize = if (dataVisible.isNotEmpty()) {
        (dataVisible.sumOf { it.size }.toFloat() / dataVisible.size + info.mainAxisItemSpacing).coerceAtLeast(1f)
    } else {
        (visible.sumOf { it.size }.toFloat() / visible.size).coerceAtLeast(1f)
    }
    val visibleCount = (viewportPx / avgSize).coerceAtLeast(1f)
    val maxIndex = (total - visibleCount).coerceAtLeast(1f)
    return (firstProgress / maxIndex).coerceIn(0f, 1f)
}

/** True when a [LazyColumn] has enough scrollable content (> ~2 screens) to warrant a fast scroller. */
internal fun lazyListIsScrollableEnough(
    listState: LazyListState,
    dataItemCount: Int,
    headerItems: Int = 0,
): Boolean {
    if (dataItemCount < 5) return false
    val info = listState.layoutInfo
    val viewportPx = (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(1)
    val visible = info.visibleItemsInfo
    if (visible.isEmpty()) return false
    val dataVisible = visible.filter { it.index >= headerItems }
    val avgSize = if (dataVisible.isNotEmpty()) {
        (dataVisible.sumOf { it.size }.toFloat() / dataVisible.size + info.mainAxisItemSpacing).coerceAtLeast(1f)
    } else {
        (visible.sumOf { it.size }.toFloat() / visible.size).coerceAtLeast(1f)
    }
    val headerSize = visible.firstOrNull { it.index < headerItems }?.size ?: 0
    val estimatedTotalPx = headerSize + dataItemCount * avgSize + info.afterContentPadding
    return estimatedTotalPx > viewportPx * 2.0f
}

/** Scrubs a [LazyColumn] smoothly to [fraction] (0..1). */
internal suspend fun LazyListState.scrubToFraction(
    fraction: Float,
    dataItemCount: Int,
    headerItems: Int = 0,
) {
    val total = headerItems + dataItemCount
    if (total <= 0) return
    val clamped = fraction.coerceIn(0f, 1f)
    if (clamped <= 0.002f) {
        scrollToItem(0, 0)
        return
    }
    if (clamped >= 0.998f) {
        scrollToItem((total - 1).coerceAtLeast(0), 100_000)
        return
    }
    val info = layoutInfo
    val viewportPx = (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(1)
    val dataVisible = info.visibleItemsInfo.filter { it.index >= headerItems }
    val avgSize = if (dataVisible.isNotEmpty()) {
        (dataVisible.sumOf { it.size }.toFloat() / dataVisible.size + info.mainAxisItemSpacing).coerceAtLeast(1f)
    } else {
        (viewportPx / 5f).coerceAtLeast(1f)
    }
    val visibleCount = (viewportPx / avgSize).coerceAtLeast(1f)
    val maxIndex = (total - visibleCount).coerceAtLeast(0f)
    val targetFloat = clamped * maxIndex
    val index = targetFloat.toInt().coerceIn(0, total - 1)
    val offsetPx = ((targetFloat - index) * avgSize).roundToInt().coerceAtLeast(0)
    scrollToItem(index, offsetPx)
}

// ---------------------------------------------------------------------------
// Floating bubble label formatters (pure & unit-testable)
// ---------------------------------------------------------------------------

/** Localized "Today" / "Yesterday" strings resolved from Android's [DateUtils]. */
@Composable
internal fun rememberRelativeDayLabels(): Pair<String, String> {
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    val locale = androidx.core.os.ConfigurationCompat.getLocales(config)[0]
    return remember(locale) {
        val now = System.currentTimeMillis()
        val today = DateUtils.getRelativeTimeSpanString(now, now, DateUtils.DAY_IN_MILLIS).toString()
        val yesterday = DateUtils.getRelativeTimeSpanString(
            now - DateUtils.DAY_IN_MILLIS,
            now,
            DateUtils.DAY_IN_MILLIS,
        ).toString()
        today to yesterday
    }
}

/** Smart date label for the Library fast-scroller bubble:
 * - Same calendar day -> [todayLabel] ("Today")
 * - Previous calendar day -> [yesterdayLabel] ("Yesterday")
 * - Same calendar year -> month + day ("Dec 14")
 * - Earlier year -> month + year ("Nov 2025")
 */
internal fun formatFastScrollDate(
    timestampMs: Long,
    nowMs: Long,
    todayLabel: String,
    yesterdayLabel: String,
    locale: Locale = Locale.getDefault(),
    timeZone: TimeZone = TimeZone.getDefault(),
    sameYearPattern: String? = null,
    otherYearPattern: String? = null,
): String {
    if (timestampMs <= 0L) return ""
    val target = Calendar.getInstance(timeZone, locale).apply { timeInMillis = timestampMs }
    val now = Calendar.getInstance(timeZone, locale).apply { timeInMillis = nowMs }
    val yest = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }

    val targetYear = target.get(Calendar.YEAR)
    val targetDay = target.get(Calendar.DAY_OF_YEAR)
    if (targetYear == now.get(Calendar.YEAR) && targetDay == now.get(Calendar.DAY_OF_YEAR)) {
        return todayLabel
    }
    if (targetYear == yest.get(Calendar.YEAR) && targetDay == yest.get(Calendar.DAY_OF_YEAR)) {
        return yesterdayLabel
    }
    val pattern = if (targetYear == now.get(Calendar.YEAR)) {
        sameYearPattern ?: DateFormat.getBestDateTimePattern(locale, "MMMd")
    } else {
        otherYearPattern ?: DateFormat.getBestDateTimePattern(locale, "MMMy")
    }
    val sdf = SimpleDateFormat(pattern, locale).apply { this.timeZone = timeZone }
    return sdf.format(Date(timestampMs))
}

internal fun formatFastScrollName(title: String, url: String): String {
    val raw = title.ifBlank { url }.trim()
    val first = raw.firstOrNull { it.isLetterOrDigit() } ?: return "#"
    return if (first.isLetter()) first.uppercaseChar().toString() else "#"
}

internal fun formatLibraryFastScrollLabel(
    item: DownloadEntity,
    sort: LibrarySort,
    nowMs: Long,
    todayLabel: String,
    yesterdayLabel: String,
    shape: MediaShape? = null,
    fileTypeLabel: (LibraryFileType) -> String = { it.name },
): String = when (sort.key) {
    LibrarySortKey.DATE -> formatFastScrollDate(item.libraryDate, nowMs, todayLabel, yesterdayLabel)
    LibrarySortKey.NAME -> formatFastScrollName(item.title, item.url)
    LibrarySortKey.SIZE -> formatFileSize(item.totalBytes)
    LibrarySortKey.FILE_TYPE -> fileTypeLabel(classifyLibraryFileType(item, shape))
}

internal fun formatPositionLabel(index: Int, total: Int, locale: Locale = Locale.getDefault()): String {
    if (total <= 0) return ""
    val nf = NumberFormat.getIntegerInstance(locale)
    val clamped = (index + 1).coerceIn(1, total)
    return "${nf.format(clamped)} / ${nf.format(total)}"
}

/** Haptic bucket for numeric position lists (Queue & Duplicates): ticks at first item, every 10
 * items, and last item so dragging feels crisp without buzzing on every pixel. */
internal fun positionHapticBucket(index: Int, total: Int): Int {
    if (total <= 1) return 0
    val clamped = index.coerceIn(0, total - 1)
    return when (clamped) {
        0 -> 0
        total - 1 -> -1
        else -> 1 + clamped / 10
    }
}
