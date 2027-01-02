package com.comfort.app.ui.music

import com.comfort.app.theme.SheetDragController
import com.comfort.app.theme.fillBelow
import com.comfort.app.theme.shouldDismissSheet
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The player's sheets (its ⋮ menu, Music settings, Sleep timer, Speed and pitch, Song properties),
 * drawn inside the player's own screen. Material's ModalBottomSheet opens a window of its own for
 * each, and on a low-end phone (a Galaxy A22) building that window took ~170-200 ms on the first
 * frame, then 65-80 ms frames while it slid up.
 *
 * A sheet is put up by composing [InWindowSheet] where it's wanted; the [PlayerSheetHost] at the
 * top of the player's screen draws the one put up last, over a dimmed backdrop. A tap outside,
 * Back, or a drag down on it calls its onDismiss.
 */
@Stable
internal class PlayerSheetHost {
    internal class Entry {
        var onDismiss: () -> Unit by mutableStateOf({})
        var content: @Composable ColumnScope.() -> Unit by mutableStateOf({})
    }

    internal val entries = mutableStateListOf<Entry>()
    val top: Entry? get() = entries.lastOrNull()
}

internal val LocalPlayerSheets = staticCompositionLocalOf<PlayerSheetHost?> { null }

/** Provides a [PlayerSheetHost] to [content] and draws its sheets over it. */
@Composable
internal fun PlayerSheetHost(content: @Composable () -> Unit) {
    val host = remember { PlayerSheetHost() }
    CompositionLocalProvider(LocalPlayerSheets provides host) {
        Box(Modifier.fillMaxSize()) {
            content()
            SheetLayer(host)
        }
    }
}

/** Puts up a sheet with [content] while this is composed; [onDismiss] is asked to take it down. */
@Composable
internal fun InWindowSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val host = LocalPlayerSheets.current ?: return
    val entry = remember { PlayerSheetHost.Entry() }
    SideEffect {
        entry.onDismiss = onDismiss
        entry.content = content
    }
    DisposableEffect(entry) {
        entry.onDismiss = onDismiss
        entry.content = content
        host.entries.add(entry)
        onDispose { host.entries.remove(entry) }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun SheetLayer(host: PlayerSheetHost) {
    val top = host.top
    // The sheet going away is still drawn while it slides out.
    var shown by remember { mutableStateOf<PlayerSheetHost.Entry?>(null) }
    if (top != null && shown !== top) shown = top
    val visible = top != null
    // Predictive back: the sheet shrinks toward the bottom as Back is swiped (Material's sheets'
    // own look), closing once the swipe is let go; called off, it grows back.
    val backProgress = remember { Animatable(0f) }
    val backScope = rememberCoroutineScope()
    // The sheet the swipe is on: only it shrinks (and keeps that as it slides away). The swipe's
    // shrink was the top sheet's, whichever it was: closed onto the menu, the menu came in shrunk
    // and snapped whole, and the closing one jumped back to full size first.
    var swiped by remember { mutableStateOf<PlayerSheetHost.Entry?>(null) }
    // Closed by a back swipe: it's moving already, so it leaves on a decelerating curve. The
    // standard one barely moved for its first ~40 ms, which after a quick flick read as a hold
    // (recorded at 120 fps, every frame drawn on time).
    // Not state: read only when a sheet starts to leave. As state, flipping it recomposed the
    // sheets as one was handed over, and the closing one vanished for ~60 ms (recorded).
    val backClosing = remember { BooleanArray(1) }
    // Entry that was just glided completely off-screen by a drag-down gesture, so AnimatedVisibility
    // and sub-sheet pop-out don't replay a second slide-out animation on top of it.
    val dragDismissedEntry = remember { arrayOfNulls<PlayerSheetHost.Entry>(1) }
    // Each sheet's drag controller and measured height (shared with the scrim so dragging down
    // the sole sheet fades the backdrop in sync 1:1).
    val drags = remember { HashMap<PlayerSheetHost.Entry, SheetDragController>() }
    fun dragOf(e: PlayerSheetHost.Entry, from: Float = 0f) = drags.getOrPut(e) { SheetDragController(from) }
    val heights = remember { androidx.compose.runtime.mutableStateMapOf<PlayerSheetHost.Entry, Int>() }
    androidx.activity.compose.PredictiveBackHandler(enabled = visible) { events ->
        swiped = top
        try {
            events.collect { backProgress.snapTo(it.progress) }
            backClosing[0] = true
            top?.onDismiss?.invoke()
            // Its slide out starts from where the swipe left it, then it's whole again.
            backScope.launch { kotlinx.coroutines.delay(com.comfort.app.theme.SHEET_SOFT_EXIT_MS.toLong()); backProgress.snapTo(0f); backClosing[0] = false }
        } catch (e: CancellationException) {
            backScope.launch { backProgress.animateTo(0f, tween(160)) }
            throw e
        }
    }
    val scrim by animateFloatAsState(if (visible) 0.5f else 0f, tween(com.comfort.app.theme.SHEET_SOFT_EXIT_MS), label = "sheetScrim")
    if (scrim > 0f && !(top == null && dragDismissedEntry[0] === shown)) {
        // The dim over the player, drawn (no layer); fades smoothly 1:1 as the sole sheet is
        // dragged down. Only intercepts touches while a sheet is open so the player responds
        // right away once dismissed.
        val scrimTouchModifier = if (top != null) {
            Modifier
                .pointerInput(top) { detectTapGestures { top.onDismiss() } }
                .pointerInput(Unit) { detectDragGestures { change, _ -> change.consume() } }
        } else {
            Modifier
        }
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind {
                    val dragFactor = if (host.entries.size <= 1) {
                        val active = host.top ?: shown
                        val h = active?.let { heights[it]?.toFloat() }?.takeIf { it > 0f }
                        val off = active?.let { drags[it]?.offset } ?: 0f
                        if (h != null) (1f - off / h).coerceIn(0f, 1f) else 1f
                    } else {
                        1f
                    }
                    val alpha = scrim * dragFactor
                    if (alpha > 0f) drawRect(Color.Black.copy(alpha = alpha))
                }
                .then(scrimTouchModifier),
        )
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        val maxSheet = maxHeight * 0.9f
        val fullPx = constraints.maxHeight.toFloat()
        val density = LocalDensity.current
        val layerScope = rememberCoroutineScope()
        // A sheet closed back onto the one under it: it slides away from where it was, over it.
        var leaving by remember { mutableStateOf<PlayerSheetHost.Entry?>(null) }
        var lastTop by remember { mutableStateOf<PlayerSheetHost.Entry?>(null) }
        // One opened from another (Settings from the menu): it slides up over it, from below.
        val pushedEntry = top?.takeIf { lastTop != null && it !== lastTop && lastTop in host.entries }
        if (pushedEntry != null) dragOf(pushedEntry, from = fullPx)
        // Closed onto the one under it: drawn going from this very frame (unless already glided
        // completely off-screen by drag dismissal).
        val popped = lastTop?.takeIf {
            top != null && top !== it && it !in host.entries && dragDismissedEntry[0] !== it
        }
        val goingNow = popped ?: leaving
        // A sheet opened over another comes up with every sheet's bounce too (sheetOpenSpec).
        val pushSpec = com.comfort.app.theme.sheetOpenSpec<Float>()
        SideEffect {
            if (pushedEntry != null) {
                dragOf(pushedEntry).animatePushOpen(layerScope, pushSpec)
            }
            val was = lastTop
            if (was != null && top != null && top !== was && was !in host.entries) {
                if (dragDismissedEntry[0] === was) {
                    dragDismissedEntry[0] = null
                    drags.remove(was)
                    heights.remove(was)
                } else {
                    leaving = was
                    val d = dragOf(was)
                    val targetH = heights[was]?.toFloat()?.takeIf { it > 0f } ?: fullPx
                    d.animatePopOut(layerScope, targetH, fastOut = backClosing[0]) {
                        if (leaving === was) leaving = null
                        drags.remove(was)
                        heights.remove(was)
                    }
                }
            } else if (top != null && top !== dragDismissedEntry[0]) {
                dragDismissedEntry[0] = null
            }
            lastTop = top
            // Keep the closing sheet's drag controller while AnimatedVisibility slides it out so it
            // leaves from where the finger let go instead of jumping back up to 0 first.
            drags.keys.retainAll { it in host.entries || it === leaving || it === shown }
            heights.keys.retainAll { it in host.entries || it === leaving || it === shown }
        }
        val dragDismissedTop = !visible && dragDismissedEntry[0] === shown
        AnimatedVisibility(
            visible = visible,
            // Held off a moment: the first frame builds the sheet (up to ~150 ms on a Galaxy A22), and
            // a slide already running jumped ahead by that much. Started after it, it runs smooth.
            // With the bounce every sheet opens with (sheetOpenSpec), after that moment.
            enter = slideInVertically(com.comfort.app.theme.sheetOpenSpec(delayMillis = 48)) { it },
            // Already glided off-screen by drag: finish immediately with zero double-slide.
            // Back: speeding up as it goes, a clean "away" (it used to slow down at the end).
            exit = if (dragDismissedTop) {
                ExitTransition.None
            } else {
                slideOutVertically(com.comfort.app.theme.sheetSoftHideSpec()) { it }
            },
        ) {
            val entry = shown ?: return@AnimatedVisibility
            val drag = dragOf(entry)
            val exitOvershootPx = with(density) { 64.dp.toPx() }
            fun releaseSheet(velocityPx: Float) {
                val sheetHeight = heights[entry]?.toFloat()?.takeIf { it > 0f } ?: fullPx
                if (shouldDismissSheet(drag.offset, velocityPx, sheetHeight, density.density)) {
                    drag.animateDismiss(
                        scope = layerScope,
                        targetHeightPx = sheetHeight,
                        initialVelocity = velocityPx,
                        extraPx = exitOvershootPx,
                    ) {
                        dragDismissedEntry[0] = entry
                        entry.onDismiss()
                    }
                } else {
                    drag.animateToOpen(scope = layerScope, initialVelocity = velocityPx)
                }
            }
            // A sheet whose content scrolls (Music settings, Song properties): pulling down once
            // at the top moves the sheet 1:1 synchronously; pushing back up moves it back first;
            // letting go glides off-screen with carried velocity or springs smoothly back open.
            val pullDown = remember(entry, density) {
                object : NestedScrollConnection {
                    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                        if (available.y >= 0f || drag.offset <= 0f) return Offset.Zero
                        val used = maxOf(available.y, -drag.offset)
                        drag.dragBy(used)
                        return Offset(0f, used)
                    }

                    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                        if (available.y <= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
                        drag.dragBy(available.y)
                        return Offset(0f, available.y)
                    }

                    override suspend fun onPreFling(available: Velocity): Velocity {
                        if (drag.offset <= 0f) return Velocity.Zero
                        releaseSheet(available.y)
                        return available
                    }

                    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                        if (drag.offset > 0f && !drag.isAnimating) {
                            releaseSheet(0f)
                        }
                        return Velocity.Zero
                    }
                }
            }
            // Sheets of different heights, all resting on the bottom edge.
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
            // The sheet under this one, where it rests, all the while (drawn only while this one
            // moved, it showed above a shorter one, like Speed and pitch, as it slid up, then went).
            val below = host.entries.getOrNull(host.entries.indexOf(entry) - 1)
            // Darkened, as the player is behind the first sheet: the one on top stands out.
            // Darkened as the one on top comes up over it, and lighter again as it's pulled down.
            fun dimFor(over: PlayerSheetHost.Entry, offset: Float): Float {
                val h = heights[over]?.toFloat()?.takeIf { it > 0f } ?: return 0.5f
                return 0.5f * (1f - offset / h).coerceIn(0f, 1f)
            }
            val dragState = rememberDraggableState { d -> drag.dragBy(d) }
            // Every sheet in one keyed list: the one under, the one on top, and one closed back
            // onto it, sliding away over it. Each keeps its own composition whatever its part: drawn
            // from separate places, the menu was built afresh as it became the top one and the
            // closing one afresh as it left, two long frames (65 + 61 ms) that held a back flick
            // still and then jumped (recorded at 120 fps).
            val going = goingNow?.takeIf { it !== entry && drags[it] != null }
            for (e in listOfNotNull(below, entry, going)) {
                androidx.compose.runtime.key(e) {
                    val isTop = e === entry
                    val sheetModifier = when {
                        isTop -> Modifier
                            // Keep the modifier chain stable while dismissing so releasing a drag
                            // never rebuilds the sheet node; simply absorb touches while gliding out.
                            .pointerInput(drag) {
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        if (drag.dismissing) event.changes.forEach { it.consume() }
                                    }
                                }
                            }
                            // Its own taps stay on it (not the dim behind).
                            .pointerInput(Unit) { detectTapGestures { } }
                            // Dragged down by any part that doesn't scroll: glides off smoothly
                            // with velocity carryover, or springs softly back open.
                            .draggable(
                                orientation = Orientation.Vertical,
                                enabled = !drag.dismissing,
                                state = dragState,
                                onDragStarted = { drag.cancelAnimation() },
                                onDragStopped = { velocity -> releaseSheet(velocity) },
                            )
                            .nestedScroll(pullDown)
                        e === below -> Modifier
                            // The dimmed sheet underneath cannot be tapped or dragged while another
                            // sheet is open on top; tapping any exposed part dismisses the top sheet.
                            .pointerInput(entry) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    down.consume()
                                    val slop = viewConfiguration.touchSlop
                                    var moved = false
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        event.changes.forEach { it.consume() }
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) {
                                            if (!moved) entry.onDismiss()
                                            break
                                        }
                                        if ((change.position - down.position).getDistance() > slop) {
                                            moved = true
                                        }
                                    }
                                }
                            }
                            .clearAndSetSemantics {}
                        else -> Modifier
                            // A departing sheet sliding away ignores all touches.
                            .pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                    }
                                }
                            }
                            .clearAndSetSemantics {}
                    }
                    Box(sheetModifier) {
                        SheetSurface(
                            e, maxSheet,
                            when {
                                isTop -> { { drag.offset } }
                                e === going -> { { drags[e]?.offset ?: 0f } }
                                else -> { { 0f } }
                            },
                            if (e === swiped && e !== below) backProgress.value else 0f,
                            interactive = isTop,
                            onHeight = { heights[e] = it },
                            dim = when {
                                // Darkened as the one on top comes up over it, lighter as it's pulled down.
                                e === below -> { { dimFor(entry, drag.offset) } }
                                // Lighter again as one closed onto it goes.
                                isTop -> { { goingNow?.let { g -> drags[g]?.let { dimFor(g, it.offset) } } ?: 0f } }
                                else -> { { 0f } }
                            },
                        )
                    }
                }
            }
            }
        }
    }
}

/** One sheet: its handle and [entry]'s content, [offset] down from where it rests. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun SheetSurface(
    entry: PlayerSheetHost.Entry,
    maxSheet: androidx.compose.ui.unit.Dp,
    offset: () -> Float,
    backProgress: Float,
    interactive: Boolean,
    onHeight: (Int) -> Unit = {},
    dim: () -> Float = { 0f },
) {
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = maxSheet)
            .onSizeChanged { onHeight(it.height) }
            .offset { IntOffset(0, offset().roundToInt()) }
            .fillBelow(MaterialTheme.colorScheme.surfaceContainerLow)
            .graphicsLayer {
                val p = backProgress
                scaleX = 1f - 0.1f * p
                scaleY = 1f - 0.05f * p
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
            }
            .clip(com.comfort.app.theme.SheetTopShape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .then(if (interactive) Modifier.animateContentSize() else Modifier)
            .drawWithContent {
                drawContent()
                val d = dim()
                if (d > 0f) drawRect(Color.Black.copy(alpha = d))
            }
            .navigationBarsPadding(),
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { BottomSheetDefaults.DragHandle() }
        entry.content(this)
    }
}
