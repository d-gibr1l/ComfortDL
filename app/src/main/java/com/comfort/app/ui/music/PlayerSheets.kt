package com.comfort.app.ui.music

import com.comfort.app.theme.fillBelow
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onSizeChanged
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
    androidx.activity.compose.PredictiveBackHandler(enabled = visible) { events ->
        swiped = top
        try {
            events.collect { backProgress.snapTo(it.progress) }
            backClosing[0] = true
            top?.onDismiss?.invoke()
            // Its slide out starts from where the swipe left it, then it's whole again.
            backScope.launch { kotlinx.coroutines.delay(220); backProgress.snapTo(0f); backClosing[0] = false }
        } catch (e: kotlinx.coroutines.CancellationException) {
            backScope.launch { backProgress.animateTo(0f, tween(160)) }
            throw e
        }
    }
    val scrim by animateFloatAsState(if (visible) 0.5f else 0f, tween(220), label = "sheetScrim")
    if (scrim > 0f) {
        // The dim over the player, drawn (no layer); it takes every touch, a tap closing the sheet.
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind { drawRect(Color.Black.copy(alpha = scrim)) }
                .pointerInput(top) { detectTapGestures { top?.onDismiss?.invoke() } }
                .pointerInput(Unit) { detectDragGestures { change, _ -> change.consume() } },
        )
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        val maxSheet = maxHeight * 0.9f
        val fullPx = constraints.maxHeight.toFloat()
        val layerScope = rememberCoroutineScope()
        // Each sheet's drag down, kept per sheet: the one under the top one is drawn where it rests
        // while the top one is pulled down or goes (it wasn't drawn at all: the player showed
        // through, and the menu then jumped back in once the top one had closed).
        val drags = remember { HashMap<PlayerSheetHost.Entry, Animatable<Float, androidx.compose.animation.core.AnimationVector1D>>() }
        fun dragOf(e: PlayerSheetHost.Entry, from: Float = 0f) = drags.getOrPut(e) { Animatable(from) }
        // Each sheet's height, for the dim on the one under it as it comes up and goes.
        val heights = remember { androidx.compose.runtime.mutableStateMapOf<PlayerSheetHost.Entry, Int>() }
        // A sheet closed back onto the one under it: it slides away from where it was, over it.
        var leaving by remember { mutableStateOf<PlayerSheetHost.Entry?>(null) }
        var lastTop by remember { mutableStateOf<PlayerSheetHost.Entry?>(null) }
        // One opened from another (Settings from the menu): it slides up over it, from below.
        val pushed = top != null && lastTop != null && top !== lastTop && lastTop in host.entries
        if (pushed && top != null) dragOf(top, from = fullPx)
        // Closed onto the one under it: drawn going from this very frame (it was only marked so
        // after it, and vanished for a few frames, then came back and slid away).
        val popped = lastTop?.takeIf { top != null && top !== it && it !in host.entries }
        val goingNow = popped ?: leaving
        // A sheet opened over another comes up with every sheet's bounce too (sheetOpenSpec).
        val pushSpec = com.comfort.app.theme.sheetOpenSpec<Float>()
        SideEffect {
            if (pushed && top != null) dragOf(top).let { d -> layerScope.launch { d.animateTo(0f, pushSpec) } }
            val was = lastTop
            if (was != null && top != null && top !== was && was !in host.entries) {
                leaving = was
                val d = dragOf(was)
                layerScope.launch {
                    d.animateTo(fullPx, if (backClosing[0]) tween(220, easing = androidx.compose.animation.core.FastOutLinearInEasing) else tween(220))
                    if (leaving === was) leaving = null
                    drags.remove(was)
                }
            }
            lastTop = top
            drags.keys.retainAll { it in host.entries || it === leaving }
        }
        AnimatedVisibility(
            visible = visible,
            // Held off a moment: the first frame builds the sheet (up to ~150 ms on a Galaxy A22), and
            // a slide already running jumped ahead by that much. Started after it, it runs smooth.
            // With the bounce every sheet opens with (sheetOpenSpec), after that moment.
            enter = slideInVertically(com.comfort.app.theme.sheetOpenSpec(delayMillis = 48)) { it },
            // Back: speeding up as it goes, a clean "away" (it used to slow down at the end).
            exit = slideOutVertically(if (backClosing[0]) tween(200, easing = androidx.compose.animation.core.FastOutLinearInEasing) else tween(200)) { it },
        ) {
            val entry = shown ?: return@AnimatedVisibility
            val scope = rememberCoroutineScope()
            val drag = dragOf(entry)
            // As the download preview sheet: closed only once pulled this far down, however fast; a
            // flick (or a scroll that ran into it) springs back.
            val dismissAfter = with(LocalDensity.current) { 160.dp.toPx() }
            // A sheet whose content scrolls (Music settings): a pull down once it's at its top moves
            // the sheet, a push back up moves it back first, and letting go far enough closes it
            // (the list took every drag before, so it couldn't be pulled down).
            val pullDown = remember(entry) {
                object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
                    override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                        if (available.y >= 0f || drag.value <= 0f) return androidx.compose.ui.geometry.Offset.Zero
                        val used = maxOf(available.y, -drag.value)
                        scope.launch { drag.snapTo(drag.value + used) }
                        return androidx.compose.ui.geometry.Offset(0f, used)
                    }

                    override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                        if (available.y <= 0f || source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput) return androidx.compose.ui.geometry.Offset.Zero
                        scope.launch { drag.snapTo(drag.value + available.y) }
                        return androidx.compose.ui.geometry.Offset(0f, available.y)
                    }

                    override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                        if (drag.value <= 0f) return androidx.compose.ui.unit.Velocity.Zero
                        if (drag.value >= dismissAfter) entry.onDismiss() else drag.animateTo(0f)
                        return available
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
            val dragState = rememberDraggableState { d -> scope.launch { drag.snapTo((drag.value + d).coerceAtLeast(0f)) } }
            // Every sheet in one keyed list: the one under, the one on top, and one closed back
            // onto it, sliding away over it. Each keeps its own composition whatever its part: drawn
            // from separate places, the menu was built afresh as it became the top one and the
            // closing one afresh as it left, two long frames (65 + 61 ms) that held a back flick
            // still and then jumped (recorded at 120 fps).
            val going = goingNow?.takeIf { it !== entry && drags[it] != null }
            for (e in listOfNotNull(below, entry, going)) {
                androidx.compose.runtime.key(e) {
                    val isTop = e === entry
                    Box(
                        if (!isTop) Modifier else Modifier
                            // Its own taps stay on it (not the dim behind).
                            .pointerInput(Unit) { detectTapGestures { } }
                            // Dragged down by any part that doesn't scroll: far enough, it closes.
                            .draggable(
                                orientation = Orientation.Vertical,
                                state = dragState,
                                onDragStopped = { _ ->
                                    if (drag.value >= dismissAfter) entry.onDismiss() else drag.animateTo(0f)
                                },
                            )
                            .nestedScroll(pullDown),
                    ) {
                        SheetSurface(
                            e, maxSheet,
                            when {
                                isTop -> { { drag.value } }
                                e === going -> { { drags[e]?.value ?: 0f } }
                                else -> { { 0f } }
                            },
                            if (e === swiped && e !== below) backProgress.value else 0f,
                            interactive = isTop,
                            onHeight = { heights[e] = it },
                            dim = when {
                                // Darkened as the one on top comes up over it, lighter as it's pulled down.
                                e === below -> { { dimFor(entry, drag.value) } }
                                // Lighter again as one closed onto it goes.
                                isTop -> { { goingNow?.let { g -> drags[g]?.let { dimFor(g, it.value) } } ?: 0f } }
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
            .fillBelow(MaterialTheme.colorScheme.surfaceContainer)
            .graphicsLayer {
                val p = backProgress
                scaleX = 1f - 0.1f * p
                scaleY = 1f - 0.05f * p
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
            }
            .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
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
