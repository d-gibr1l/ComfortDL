// The full lyrics, as Mixify draws them (https://github.com/MixifyTeam/Mixify, GPL-3.0, as Comfort
// is): its LyricsPanel, PanelVoice and SweptLyricLine (sharedUi/.../ui/player/PlayerLyrics.kt),
// with the sweep, the word lift, the held words' swell and bloom, the breaks' dots, the answering
// vocal, duet lanes, the staggered handover and the falloff. Adapted to Comfort's player: its ink
// (light or dark player), its type, pinch to zoom; without Mixify's translation, line picking and
// controls-hiding, which Comfort doesn't have.
package com.comfort.app.ui.music

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.comfort.app.music.Lyrics
import com.comfort.app.music.lyrics.CharGrowth
import com.comfort.app.music.lyrics.GrowingWord
import com.comfort.app.music.lyrics.LyricAlignment
import com.comfort.app.music.lyrics.LyricLine
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** How far back the part of the playing line that hasn't been sung yet is held. */
private const val UNSUNG_ALPHA = 0.45f

/** The bloom behind the line being sung, at its very strongest (scaled by each letter's own). */
private const val GLOW_ALPHA = 0.62f

/** How far the bloom spreads off a letter. */
private val GLOW_RADIUS = 9.dp

/** Room inside each copy of a line for the halo to spread into (the list gives it back). */
private val GLOW_ROOM = 10.dp

/** The answering vocal: smaller than the lead and a shade behind it. */
private val BACKING_FONT_SIZE = 23.sp
private val BACKING_LINE_HEIGHT = 29.sp
private const val BACKING_ALPHA = 0.72f
private const val BACKING_OPEN_MS = 400

/** Where a lyric line is in its own animation; see [PanelSweptLine]. */
private const val PHASE_BEFORE = 0
private const val PHASE_MOVING = 1
private const val PHASE_AFTER = 2

/** An instrumental break that is playing, so its fill is read off the clock. */
private const val GAP_RUNNING = -1f

/** How far ahead of its first word the answering voice starts to open. */
private const val BACKING_LEAD_MS = 250L
private const val BACKING_CLOSE_MS = 450
private val BACKING_RISE = 6.dp
private const val BACKING_REST_SCALE = 0.94f
private const val BACKING_FADE_LEAD = 1.6f

/** How far the sweep's leading edge fades out instead of ending on a cut. */
private val WIPE_FEATHER = 30.dp

/** How far the word being sung lifts off the line. */
private val WORD_RISE = 2.dp

/** The lane kept clear on the far side of a duet line. */
private val DUET_LANE = 44.dp

/** How tall a break stands while it is playing (nothing when it is not). */
private val GAP_ROW_HEIGHT = 40.dp
private val GAP_ROW_SPACING = 16.dp

/** How the stack falls away either side of the line being sung, by distance from it. */
private val LINE_FALLOFF_BLUR = arrayOf(0.dp, 1.dp, 1.dp, 1.7.dp, 2.4.dp)
private val LINE_FALLOFF_ALPHA_PHONE = floatArrayOf(1f, 0.74f, 0.6f, 0.48f, 0.4f, 0.34f)

/** What a line reads at while the list is being scrolled by hand. */
private const val BROWSING_ALPHA = 0.8f

/** The playing line sits at 1; the rest sit fractionally back from it. */
private const val INACTIVE_SCALE = 0.98f

/** A line under a finger dips, the way a button does. */
private const val PRESSED_SCALE = 0.96f

private val GAP_DOT_SIZE = 13.dp
private val GAP_DOT_GAP = 5.dp
private const val GAP_DOT_REST = 0.25f

/** A dot still to fill is this much of its full size. */
private const val GAP_DOT_REST_SIZE = 0.8f

/** How far a dot rises while it fills; a filled dot floats by about a third of it. */
private val GAP_DOT_LIFT = 4.dp

/** One slow float of the dots, up and down. */
private const val GAP_FLOAT_MS = 2_000f

/** The dots' colour as the singing is about to come back. */
private val GAP_DOT_GREY = Color(0xFF8E8E93)

private const val GAP_REST_SCALE = 0.76f

/** The curve every handover runs on: away quickly, in slowly and softly. */
private val LYRIC_EASING = CubicBezierEasing(0.41f, 0f, 0.12f, 0.99f)
private const val LYRIC_SETTLE_MS = 400


/**
 * The song position, ticking every frame (Mixify's rememberLyricClock): the player is asked
 * where it is a few times a second, and [LyricClock] runs on the frames in between, steered by
 * those readings rather than set by them. [seeks] changes on a jump the lyrics made themselves.
 */
@Composable
private fun rememberLyricClock(trackKey: Any, positionMs: Long, isPlaying: Boolean, seeks: Int): MutableLongState {
    // When this reading was taken: it reaches here with the recomposition it caused.
    val sampledAt = remember(positionMs) { System.nanoTime() }
    val reading = rememberUpdatedState(positionMs)
    val stamp = rememberUpdatedState(sampledAt)
    val jumps = rememberUpdatedState(seeks)
    val clock = remember(trackKey) { mutableLongStateOf(Snapshot.withoutReadObservation { positionMs }) }
    val engine = remember(trackKey) { LyricClock(clock.longValue) }
    if (!isPlaying) {
        LaunchedEffect(engine, positionMs) {
            engine.hold(positionMs, System.nanoTime() / 1_000_000.0)
            clock.longValue = positionMs
        }
    }
    // Only while the app is on screen: the loop asks for a frame on every frame.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val foreground = lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
    LaunchedEffect(engine, isPlaying, foreground) {
        if (!isPlaying || !foreground) return@LaunchedEffect
        engine.restart()
        while (true) {
            withFrameNanos { frameNanos ->
                val system = System.nanoTime()
                val now = if (abs(system - frameNanos) < SAME_CLOCK_NANOS) frameNanos else system
                clock.longValue = engine.frame(
                    nowMs = now / 1_000_000.0,
                    reportedMs = reading.value,
                    sampledAtMs = stamp.value / 1_000_000.0,
                    discontinuity = jumps.value.toLong(),
                )
            }
        }
    }
    return clock
}

/** A frame time this close to [System.nanoTime] is on the same clock. */
private const val SAME_CLOCK_NANOS = 250_000_000L

/** Lets a hand scroll stay in the list rather than pass on to what holds it (Mixify's keepScrollInList). */
private fun keepScrollInList(listState: LazyListState) = object : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset = available
    override suspend fun onPreFling(available: Velocity): Velocity =
        if (available.y > 0f && !listState.canScrollBackward) available else Velocity.Zero
    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity = available
}

private val FADE_TOP_COLORS = listOf(Color.Transparent, Color.Black)
private val FADE_BOTTOM_COLORS = listOf(Color.Black, Color.Transparent)

/** Softens the list where it meets what's above and below it. */
private fun Modifier.fadingEdges(topFade: Dp, bottomFade: Dp): Modifier = this
    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    .drawWithCache {
        val fade = topFade.toPx()
        val bottom = bottomFade.toPx()
        val topBrush = Brush.verticalGradient(FADE_TOP_COLORS, startY = 0f, endY = fade)
        val bottomBrush = Brush.verticalGradient(FADE_BOTTOM_COLORS, startY = size.height - bottom, endY = size.height)
        onDrawWithContent {
            drawContent()
            drawRect(topBrush, blendMode = BlendMode.DstIn)
            drawRect(bottomBrush, blendMode = BlendMode.DstIn)
        }
    }

/** Measured wider than its slot by [gutter] each side and placed back over it (the glow room). */
private fun Modifier.bleedHorizontally(gutter: Dp): Modifier = layout { measurable, constraints ->
    val extra = gutter.roundToPx() * 2
    val widened = if (constraints.hasBoundedWidth) {
        constraints.copy(minWidth = constraints.minWidth + extra, maxWidth = constraints.maxWidth + extra)
    } else {
        constraints
    }
    val placeable = measurable.measure(widened)
    val width = (placeable.width - extra).coerceAtLeast(0)
    layout(width, placeable.height) { placeable.place(-(placeable.width - width) / 2, 0) }
}


/**
 * Apple Music's lyrics view: big tight type, the playing line crisp and everything else falling
 * out of focus the further it is from it (blur on Android 12+; alpha carries it before).
 * Scrolling by hand clears the blur and suspends the following; it comes back once the sung
 * line is on screen again, or a few seconds after you stop.
 */
@Composable
internal fun LyricsPanel(
    lines: List<LyricLine>,
    trackKey: Any,
    positionMs: Long,
    isPlaying: Boolean,
    zoom: Float,
    onSeekToLine: (Long) -> Unit,
    modifier: Modifier = Modifier,
    /** The lead line's type size and line height (the backing vocal's in proportion). */
    textSize: androidx.compose.ui.unit.TextUnit = 34.sp,
    lineHeight: androidx.compose.ui.unit.TextUnit = 41.sp,
    /** Room above the line being sung. */
    topPadding: Dp = 40.dp,
    /** How tall the fade is where the list meets what's below it. */
    bottomFade: Dp = 28.dp,
    /** How much further up a sung line's lead voice travels (the lines under the cover: on behind
     * the cover, unfaded, while its answering voice stays under the cover until it closes). */
    liftFinished: Dp = 0.dp,
    /** The line being sung a third of the way down (the full lyrics), in place of [topPadding]; the
     * lines already sung fade out softly over the room above it rather than at a hard top edge. */
    anchorThird: Boolean = false,
    /** With [anchorThird]: a third of the height it has now, not of the tallest it's been (full-
     * screen lyrics growing out of the full lyrics: the sung line moves with the growing view). */
    anchorFollowsHeight: Boolean = false,
    /** Set: the lines under the cover. Nothing to scroll by hand, and a tap anywhere calls this
     * (opens the full lyrics) rather than playing from that line. */
    onTap: (() -> Unit)? = null,
) {
    var seeks by remember(trackKey) { mutableIntStateOf(0) }
    val clock = rememberLyricClock(trackKey, positionMs, isPlaying, seeks)
    val seekTo: (Long) -> Unit = { target -> seeks++; onSeekToLine(target) }
    val ink = Ink
    // A dark glow on a light player reads as a smudge, so the bloom is the dark player's.
    val glowing = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S && !LocalPlayerLight.current

    // Only a song that actually names a second voice is laid out as one.
    val duet = remember(lines) { lines.any { it.alignment == LyricAlignment.End } }
    val maxLineSpanMs = remember(lines) {
        lines.maxOfOrNull { (it.endMs - it.timeMs).coerceAtLeast(0L) } ?: 0L
    }
    // Keyed on the clock too: another provider's lyrics can be the very same lines (lrc.red,
    // BiniLyrics and BetterLyrics share Apple's), and kept on [lines] alone these went on reading
    // the clock of the lyrics before, stopped: the lit line stayed put while the words moved on.
    val activeRows by remember(lines, clock, maxLineSpanMs) {
        derivedStateOf { activeLyricRows(lines, clock.longValue, maxLineSpanMs) }
    }
    // Each row's height as last laid out, and the room below the anchor for the lines being sung:
    // for telling whether they all fit (anchorRow).
    val rowHeights = remember(lines) { androidx.compose.runtime.mutableStateMapOf<Int, Int>() }
    val roomPx = remember { mutableIntStateOf(Int.MAX_VALUE) }
    // The uppermost unfinished vocal owns the scroll anchor until its end.
    val scrollLine = activeRows.firstOrNull() ?: -1
    // Where the panel is heading, a beat ahead of the singing, so the words land under the eye;
    // and how far past that line's top, so every line being sung then is in view (anchorShift).
    val leadRows by remember(lines, clock, maxLineSpanMs) {
        derivedStateOf {
            val now = clock.longValue
            activeLyricRows(lines, now + scrollLead(lines, now), maxLineSpanMs)
        }
    }
    val leadLine = leadRows.firstOrNull() ?: -1
    // Each row's lead voice as laid out (its rows, not its answering voice's), and where in the row
    // it starts: for the row of it being sung. Not state: read with the clock, every frame.
    val leadLayouts = remember(lines) { HashMap<Int, TextLayoutResult>() }
    val leadTopPx = with(LocalDensity.current) { GLOW_ROOM.toPx() }
    // Only to the top of one of that line's rows, and never past the one being sung now: scrolled
    // to fit the whole line above the next, its row still being sung went up behind the cover.
    // Row by row as it's sung instead. Keyed on the clock: another provider's equal lines come
    // with a new one (see activeRows).
    val leadShift by remember(lines, clock) {
        derivedStateOf {
            val rows = leadRows
            val first = rows.firstOrNull() ?: return@derivedStateOf 0
            val needed = anchorShift(rows, rowHeights, roomPx.intValue)
            if (needed <= 0) return@derivedStateOf 0
            val layout = leadLayouts[first] ?: return@derivedStateOf 0
            val sungRow = sungCharOffset(lines[first], clock.longValue)
                ?.let { layout.getLineForOffset(it.coerceIn(0, (layout.layoutInput.text.length - 1).coerceAtLeast(0))) } ?: 0
            shiftToRow(needed, (1 until layout.lineCount).map { (leadTopPx + layout.getLineTop(it)).toInt() }, sungRow)
        }
    }
    val focusLine = if (leadLine >= 0) leadLine else scrollLine
    // Opened at the sung line: a fresh panel (the full lyrics, full-screen lyrics growing out of
    // them and back) showed the song's first lines for a frame before scrolling there.
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = focusLine.coerceIn(0, (lines.size - 1).coerceAtLeast(0)))
    val listViewport by remember(listState) { derivedStateOf { listState.layoutInfo.viewportSize.height } }
    val keepScroll = remember(listState) { keepScrollInList(listState) }
    var browsing by remember { mutableStateOf(false) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) browsing = true }
    }
    LaunchedEffect(listState, lines) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.index to it.size } }.collect { rows ->
            for ((index, height) in rows) if (rowHeights[index] != height) rowHeights[index] = height
        }
    }
    val currentLine by rememberUpdatedState(focusLine)
    val activeOnScreen by remember(listState) {
        derivedStateOf { listState.layoutInfo.visibleItemsInfo.any { it.index == currentLine } }
    }
    // Paused, a hand scroll sits wherever it was left.
    LaunchedEffect(browsing, activeOnScreen, listState.isScrollInProgress, isPlaying) {
        if (isPlaying && browsing && activeOnScreen && !listState.isScrollInProgress) {
            delay(600)
            browsing = false
        }
    }
    LaunchedEffect(browsing, listState.isScrollInProgress, isPlaying) {
        if (isPlaying && browsing && !listState.isScrollInProgress) {
            delay(5_000)
            browsing = false
        }
    }

    // The panel's own journey, so each row can work out how far behind it should be running.
    var run by remember(lines) { mutableStateOf(ScrollRun(0, 0f, LYRIC_SETTLE_MS)) }
    val since = remember(lines) { mutableFloatStateOf(0f) }
    LaunchedEffect(run.id) {
        if (run.id == 0) return@LaunchedEffect
        animate(0f, run.spanMs, animationSpec = tween(run.spanMs.toInt(), easing = LinearEasing)) { value, _ -> since.floatValue = value }
    }
    var placed by remember(trackKey) { mutableStateOf(false) }
    val focusShift = if (leadLine >= 0) leadShift else 0
    val currentShift by rememberUpdatedState(focusShift)
    // The line whose handover has finished: until then, a change of shift is left to it.
    // Per song, not per lyrics: another provider's lines at the same index need no new handover,
    // and reset with them the shift stayed off till the next line.
    var settledLine by remember(trackKey) { mutableIntStateOf(-1) }
    // A shift within the line (a row further on): a small scroll of its own, not a new handover.
    // As a key of the handover, every change (a row's height while its answering voice opens, one
    // a frame) started the whole run over, rows fanning out again each time.
    LaunchedEffect(focusShift, settledLine, browsing) {
        if (browsing || settledLine != focusLine || focusLine !in lines.indices) return@LaunchedEffect
        val visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusLine } ?: return@LaunchedEffect
        val distance = (visible.offset + focusShift).toFloat()
        if (abs(distance) >= 1f) listState.animateScrollBy(distance, tween(durationMillis = LYRIC_SETTLE_MS, easing = LYRIC_EASING))
    }
    LaunchedEffect(focusLine, browsing) {
        if (!browsing && focusLine >= 0 && focusLine in lines.indices) {
            snapshotFlow { listState.layoutInfo }.first { it.viewportSize.height > 0 }
            val visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusLine }
            when {
                !placed -> {
                    listState.scrollToItem(focusLine, currentShift)
                    placed = true
                }
                // On screen, the ordinary handover: the run-up's own duration and curve.
                visible != null -> {
                    val span = scrollLead(lines, clock.longValue).toInt()
                    val distance = (visible.offset + currentShift).toFloat()
                    run = ScrollRun(run.id + 1, distance, span)
                    listState.animateScrollBy(distance, tween(durationMillis = span, easing = LYRIC_EASING))
                }
                // Off screen (a seek, a long break scrolled past): the list's own staged scroll.
                else -> listState.animateScrollToItem(focusLine, currentShift)
            }
            settledLine = focusLine
        }
    }

    // Its height from its constraints, known in its first frame (the list's own size comes a frame
    // later: a fresh panel's sung line sat near the top for a frame, then dropped to its third).
    androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
    val viewportHeight = if (constraints.hasBoundedHeight) constraints.maxHeight else listViewport
    val density = LocalDensity.current
    // The tallest the view has been (per screen shape): as the lyrics close, the lines under the
    // cover open beneath and squeeze this view, and a third of the squeezed height jerked every
    // line up a row's height in one frame at the start of the switch back to the cover.
    val screenShape = androidx.compose.ui.platform.LocalConfiguration.current.let { it.screenWidthDp to it.screenHeightDp }
    var anchorHeight by remember(screenShape) { mutableIntStateOf(0) }
    if (viewportHeight > anchorHeight || (anchorFollowsHeight && viewportHeight > 0)) anchorHeight = viewportHeight
    val shownTopPadding = if (anchorThird && anchorHeight > 0) with(density) { (anchorHeight / 3).toDp() } else topPadding
    val topFade = if (anchorThird) shownTopPadding * 0.8f else 28.dp
    // What the lines being sung have below the anchor (see anchorRow): the view less the room
    // above the anchor and the fade at the bottom.
    val room = with(density) { viewportHeight - shownTopPadding.roundToPx() - bottomFade.roundToPx() }
    androidx.compose.runtime.SideEffect { if (viewportHeight > 0 && roomPx.intValue != room) roomPx.intValue = room }
    LazyColumn(
        state = listState,
        userScrollEnabled = onTap == null,
        modifier = Modifier
            .fillMaxSize()
            .bleedHorizontally(GLOW_ROOM)
            .nestedScroll(keepScroll)
            .fadingEdges(topFade, bottomFade),
        // Each row carries GLOW_ROOM of its own inset for the halo; the list hands it back.
        // Never below 0 (Compose throws): squeezed to almost nothing (the view shrinking as it
        // closes or as the timing steps come in), a third of it was less than the glow's room,
        // and the app crashed.
        contentPadding = PaddingValues(
            top = (shownTopPadding - GLOW_ROOM).coerceAtLeast(0.dp),
            bottom = (with(density) { viewportHeight.toDp() } * 0.8f).coerceAtLeast(0.dp),
        ),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        itemsIndexed(lines) { index, line ->
            val offset = if (scrollLine < 0) 0 else index - scrollLine
            val distance = abs(offset)
            val isActive = index in activeRows
            val falloff = LINE_FALLOFF_ALPHA_PHONE
            val step = distance.coerceAtMost(falloff.lastIndex)
            // Under the cover, a sung line keeps its sung look (no dimming, blur or shrinking)
            // and goes straight on behind the cover.
            val keepSung = liftFinished > 0.dp && offset < 0
            val blur by animateDpAsState(
                targetValue = if (browsing || isActive || keepSung) 0.dp else LINE_FALLOFF_BLUR[step.coerceAtMost(LINE_FALLOFF_BLUR.lastIndex)],
                animationSpec = tween(LYRIC_SETTLE_MS, easing = LYRIC_EASING),
                label = "lyricBlur",
            )
            val lineAlphaState = animateFloatAsState(
                targetValue = when {
                    isActive || keepSung -> 1f
                    browsing -> BROWSING_ALPHA
                    else -> falloff[step]
                },
                animationSpec = tween(LYRIC_SETTLE_MS, easing = LYRIC_EASING),
                label = "lyricAlpha",
            )
            if (line.isGap) {
                // A break counts itself out: three dots lighting in turn across the interlude.
                val until = lines.getOrNull(index + 1)?.timeMs ?: line.endMs
                val gapFill = remember(line, until, clock) {
                    derivedStateOf(structuralEqualityPolicy()) {
                        val now = clock.longValue
                        when {
                            now <= line.timeMs -> 0f
                            now >= until -> 1f
                            else -> GAP_RUNNING
                        }
                    }
                }
                // The row opens and closes with the break, so the list carries no dead space.
                val swell by animateFloatAsState(
                    targetValue = if (isActive) 1f else 0f,
                    animationSpec = tween(durationMillis = if (isActive) 400 else 350, easing = LYRIC_EASING),
                    label = "gapSwell",
                )
                Box(
                    contentAlignment = Alignment.CenterStart,
                    modifier = Modifier.height((GAP_ROW_HEIGHT + GAP_ROW_SPACING) * swell).clipToBounds(),
                ) {
                    Box(
                        modifier = Modifier
                            .blur(blur, BlurredEdgeTreatment.Unbounded)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(interactionSource = null, indication = null) { onTap?.invoke() ?: seekTo(line.timeMs) }
                            .padding(GLOW_ROOM)
                            .size(width = GAP_DOT_SIZE * 3 + GAP_DOT_GAP * 2, height = GAP_DOT_SIZE)
                            .graphicsLayer {
                                val grow = GAP_REST_SCALE + (1f - GAP_REST_SCALE) * swell
                                scaleX = grow
                                scaleY = grow
                                transformOrigin = TransformOrigin(0f, 0.5f)
                                alpha = lineAlphaState.value * swell
                            }
                            .drawBehind {
                                // Read off the clock only while the break plays (gapFill), so a
                                // paused song freezes the dots where they are, and a seek into the
                                // break puts the wave where that moment of it is.
                                val now = when (gapFill.value) {
                                    GAP_RUNNING -> clock.longValue
                                    0f -> line.timeMs
                                    else -> until
                                }
                                val radius = GAP_DOT_SIZE.toPx() / 2f
                                val stride = (GAP_DOT_SIZE + GAP_DOT_GAP).toPx()
                                val elapsed = now - line.timeMs
                                val span = until - line.timeMs
                                // Grey just before the singing comes back, as the next line takes over.
                                val color = androidx.compose.ui.graphics.lerp(ink, GAP_DOT_GREY, breathingGrey(elapsed, span))
                                val lift = GAP_DOT_LIFT.toPx()
                                // Settling just before the next line: the breathing and floating
                                // ease to a stop.
                                val calm = breathingCalm(elapsed, span)
                                repeat(GAP_DOTS) { dot ->
                                    val (fill, out) = breathingDot(dot, elapsed, span)
                                    // Moving as it fills, and on once it's full: it swells up while
                                    // filling, then lit dots breathe and float, a beat apart. A dot
                                    // still to fill waits at rest, still.
                                    val wave = (elapsed / GAP_FLOAT_MS + dot / GAP_DOTS.toFloat()) * 2f * Math.PI.toFloat()
                                    val filling = kotlin.math.sin(fill * Math.PI.toFloat())
                                    val breathe = 0.06f * kotlin.math.sin(wave) * fill * calm
                                    val scale = (GAP_DOT_REST_SIZE + (1f - GAP_DOT_REST_SIZE) * fill + 0.12f * filling + breathe) * out
                                    val dy = -lift * filling - lift * 0.4f * kotlin.math.sin(wave) * fill * calm
                                    drawCircle(
                                        color = color.copy(alpha = color.alpha * (GAP_DOT_REST + (1f - GAP_DOT_REST) * fill) * out),
                                        radius = radius * scale,
                                        center = Offset(radius + dot * stride, size.height / 2f + dy),
                                    )
                                }
                            }
                            .semantics { contentDescription = "Instrumental" },
                    )
                }
            } else {
                val alignEnd = duet && line.alignment == LyricAlignment.End
                val style = remember(textSize, lineHeight, zoom, alignEnd) {
                    TextStyle(
                        fontFamily = com.comfort.app.theme.HeaderFontFamily,
                        fontSize = textSize * zoom,
                        lineHeight = lineHeight * zoom,
                        fontWeight = FontWeight.ExtraBold,
                        textAlign = if (alignEnd) TextAlign.End else TextAlign.Start,
                        // Laid out for movement: glyphs placed at fractional pixels, so a word lifting
                        // a couple of dp glides rather than stepping a whole pixel at a time.
                        textMotion = androidx.compose.ui.text.style.TextMotion.Animated,
                    )
                }
                val leadVoiceStyle = remember(style, line.text, alignEnd, duet) {
                    voiceStyle(style, line.text, alignEnd, duet)
                }
                val sung = offset < 0
                // Rows behind the one being scrolled to fan out; the ones it leaves arrive together.
                val behind = if (run.delta >= 0f) index - focusLine else focusLine - index
                val staggerDelay = behind.coerceIn(0, STAGGER_STEPS) * STAGGER_FRACTION * run.durationMs
                val interaction = remember { MutableInteractionSource() }
                val pressed by interaction.collectIsPressedAsState()
                val scaleState = animateFloatAsState(
                    targetValue = when {
                        pressed -> PRESSED_SCALE
                        isActive || keepSung -> 1f
                        else -> INACTIVE_SCALE
                    },
                    animationSpec = tween(durationMillis = if (pressed) 120 else LYRIC_SETTLE_MS, easing = LYRIC_EASING),
                    label = "lyricScale",
                )
                // Apple's bloom on the line being sung, fading in and out with it.
                val glowState = animateFloatAsState(
                    targetValue = if (isActive && glowing) GLOW_ALPHA else 0f,
                    animationSpec = tween(durationMillis = 420),
                    label = "lyricGlow",
                )
                val glowProvider = remember(glowState) { { glowState.value } }
                val shape = Modifier
                    .fillMaxWidth()
                    .padding(start = if (duet && alignEnd) DUET_LANE else 0.dp, end = if (duet && !alignEnd) DUET_LANE else 0.dp)
                    .graphicsLayer {
                        val s = scaleState.value
                        scaleX = s
                        scaleY = s
                        transformOrigin = TransformOrigin(if (alignEnd) 1f else 0f, 0.5f)
                        alpha = lineAlphaState.value
                        // Held back against the list's own movement, so the rows fan out.
                        translationY = if (staggerDelay <= 0f) {
                            0f
                        } else {
                            val elapsed = since.floatValue
                            run.delta * (
                                LYRIC_EASING.transform((elapsed / run.durationMs).coerceIn(0f, 1f)) -
                                    LYRIC_EASING.transform(((elapsed - staggerDelay) / run.durationMs).coerceIn(0f, 1f))
                                )
                        }
                    }
                    .blur(blur, BlurredEdgeTreatment.Unbounded)
                    .clip(RoundedCornerShape(10.dp))
                    // No highlight box: a pressed line answers by shrinking a little (PRESSED_SCALE);
                    // the box stayed on the line after a tap.
                    .clickable(interactionSource = interaction, indication = null) { onTap?.invoke() ?: seekTo(line.timeMs) }
                // The answering voice is on screen only while it is being sung.
                val backingOpen = line.background?.let { backing ->
                    val due by remember(backing, clock) {
                        derivedStateOf {
                            val now = clock.longValue
                            now >= backing.timeMs - BACKING_LEAD_MS && now < backing.endMs
                        }
                    }
                    val wanted = if (backing.isWordSynced) due else isActive || index == focusLine
                    animateFloatAsState(
                        targetValue = if (wanted) 1f else 0f,
                        animationSpec = if (wanted) {
                            tween(BACKING_OPEN_MS, easing = LYRIC_EASING)
                        } else {
                            tween(BACKING_CLOSE_MS, delayMillis = if (index < focusLine) run.durationMs else 0, easing = FastOutSlowInEasing)
                        },
                        label = "backingOpen",
                    )
                }
                // Moves with the list's own scroll (same moment, length and easing), read in the draw
                // phase: started as the list heads on past this line (the lead), not once its singing
                // ends, which stopped it under the cover for a beat before it went on behind it.
                val passed = index < focusLine
                val lift = animateDpAsState(
                    targetValue = if (passed) liftFinished else 0.dp,
                    animationSpec = tween(if (passed) run.durationMs else LYRIC_SETTLE_MS, easing = LYRIC_EASING),
                    label = "leadLift",
                )
                // Under the cover, a sung line's answering voice fades out where it rests, rather
                // than closing down out of view. Only if it was open as the line was done: one
                // that never opened keeps closed (no room appearing for it).
                val backingFadeOnly = remember(keepSung) { keepSung && (backingOpen?.value ?: 0f) > 0.5f }
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Column(modifier = shape) {
                        PanelVoice(
                            line = line,
                            clock = clock,
                            onLayout = { leadLayouts[index] = it },
                            style = leadVoiceStyle,
                            isActive = isActive,
                            sung = sung,
                            browsing = browsing,
                            glowAlpha = glowProvider,
                            room = GLOW_ROOM,
                            alignEnd = alignEnd,
                            laneLocked = duet,
                            ink = ink,
                            modifier = Modifier.fillMaxWidth().then(
                                if (liftFinished > 0.dp) Modifier.graphicsLayer {
                                    translationY = -lift.value.toPx()
                                    // Gone once fully up behind the cover (unseen while it covers it): the
                                    // cover shrinks on pause and its sides showed the line's ends.
                                    alpha = if (passed && lift.value >= liftFinished) 0f else 1f
                                } else Modifier
                            ),
                        )
                        line.background?.let { backing ->
                            val cleanBacking = remember(backing) { backing.withoutBracketPunctuation() }
                            val backingVoiceStyle = remember(style, textSize, lineHeight, zoom, backing.text, alignEnd, duet) {
                                voiceStyle(
                                    style.copy(
                                        fontSize = textSize * (BACKING_FONT_SIZE.value / 34f) * zoom,
                                        lineHeight = lineHeight * (BACKING_LINE_HEIGHT.value / 41f) * zoom,
                                    ),
                                    backing.text,
                                    alignEnd,
                                    duet,
                                )
                            }
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .then(backingOpen?.let { Modifier.revealBacking(it, alignEnd, fadeOnly = backingFadeOnly) } ?: Modifier),
                            ) {
                                PanelVoice(
                                    line = cleanBacking,
                                    clock = clock,
                                    style = backingVoiceStyle,
                                    isActive = isActive,
                                    sung = sung,
                                    browsing = browsing,
                                    glowAlpha = ZERO_GLOW,
                                    room = 0.dp,
                                    alignEnd = alignEnd,
                                    laneLocked = duet,
                                    rise = false,
                                    ink = ink,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = GLOW_ROOM, end = GLOW_ROOM, bottom = GLOW_ROOM)
                                        .graphicsLayer { alpha = BACKING_ALPHA },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

private val ZERO_GLOW: () -> Float = { 0f }

/** One voice of a row in [LyricsPanel]: the lead, or the answering line drawn under it. */
@Composable
private fun PanelVoice(
    line: LyricLine,
    clock: MutableLongState,
    /** Its text as laid out, each time it is. */
    onLayout: ((TextLayoutResult) -> Unit)? = null,
    style: TextStyle,
    isActive: Boolean,
    sung: Boolean,
    browsing: Boolean,
    glowAlpha: () -> Float,
    room: Dp,
    alignEnd: Boolean,
    laneLocked: Boolean = false,
    rise: Boolean = true,
    ink: Color,
    modifier: Modifier = Modifier,
) {
    // The line being sung is in full ink; the others a shade behind it (Mixify tints them with the
    // sleeve's colour), faded across the handover.
    val color by animateColorAsState(
        targetValue = if (isActive) ink else ink.copy(alpha = 0.9f),
        label = "lyricLineColor",
    )
    if (line.isWordSynced) {
        // Every word-synced line goes through the sweep: sung ones are fully lit, coming ones not.
        val tail by animateFloatAsState(targetValue = if (sung) 1f else UNSUNG_ALPHA, label = "lyricTail")
        PanelSweptLine(
            line = line,
            clock = clock,
            style = style,
            dimAlpha = tail,
            modifier = modifier,
            glowAlpha = if (browsing) ZERO_GLOW else glowAlpha,
            glowRoom = room,
            feather = isActive && !browsing,
            rise = rise,
            alignEnd = alignEnd,
            laneLocked = laneLocked,
            color = color,
            onLayout = onLayout,
        )
    } else {
        // No word timings: the line lights whole, the moment it starts.
        val lit by animateFloatAsState(targetValue = if (sung || isActive) 1f else UNSUNG_ALPHA, label = "lyricLit")
        Text(
            text = line.text,
            style = style,
            color = color.copy(alpha = color.alpha * lit),
            onTextLayout = { onLayout?.invoke(it) },
            modifier = modifier.padding(room),
        )
    }
}

/** Opens the answering voice under its lead as [progress] runs from 0 to 1. */
private fun Modifier.revealBacking(progress: State<Float>, alignEnd: Boolean, fadeOnly: Boolean = false): Modifier = this
    .layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val open = progress.value
        // Just fading where it is: keeps its room, no slide or shrink (a sung line's answering
        // voice under the cover).
        if (fadeOnly) {
            return@layout layout(placeable.width, placeable.height) {
                placeable.placeWithLayer(0, 0) { alpha = open }
            }
        }
        val rise = BACKING_RISE.toPx()
        layout(placeable.width, (placeable.height * open).roundToInt()) {
            placeable.placeWithLayer(0, 0) {
                alpha = (open * BACKING_FADE_LEAD).coerceAtMost(1f)
                translationY = rise * (1f - open)
                val grow = BACKING_REST_SCALE + (1f - BACKING_REST_SCALE) * open
                scaleX = grow
                scaleY = grow
                transformOrigin = TransformOrigin(if (alignEnd) 1f else 0f, 0f)
            }
        }
    }

/** The answering vocal without the parentheses text-only sources wrap it in (display only). */
private fun LyricLine.withoutBracketPunctuation(): LyricLine = copy(
    text = text.replace("(", "").replace(")", "").trim(),
    words = words.mapNotNull { word -> word.withoutChars { it == '(' || it == ')' } },
)

/**
 * A lyric line with the sung part of it lit, the rest dimmed, and the boundary
 * travelling across the words in time with the vocal.
 *
 * Two copies of the same text stacked: a dim one and a bright one clipped to
 * whatever has been sung. Same string, same style, same constraints, so the
 * two lay out identically and the bright copy lands exactly on top of the dim
 * one. The alternative — colouring an AnnotatedString word by word — can only
 * change a whole word at a time, which turns the sweep into a flicker.
 *
 * The clip is recomputed in the draw phase, so a frame costs one clip and one
 * redraw of already-measured text.
 *
 * [glowAlpha] adds Apple's bloom: a third copy, blurred, behind the other two
 * and clipped to the letters of whatever word is being held. Blurring *after*
 * the clip rather than before is what makes the halo bleed out past the letter
 * it belongs to, which is the part that reads as light coming off a carried
 * note rather than a drop shadow sitting under the line.
 */
@Composable
private fun PanelSweptLine(
    line: LyricLine,
    clock: MutableLongState,
    style: TextStyle,
    dimAlpha: Float,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    glowAlpha: () -> Float = ZERO_GLOW,
    glowRadius: Dp = GLOW_RADIUS,
    glowRoom: Dp = 0.dp,
    feather: Boolean = false,
    rise: Boolean = true,
    alignEnd: Boolean = false,
    laneLocked: Boolean = false,
    /** What the words are set in — see [PanelVoice] for which lines differ. */
    color: Color = Color.White,
    onLayout: ((TextLayoutResult) -> Unit)? = null,
) {
    var layout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }

    // Filled in and read back a letter at a time inside the draw lambdas, and
    // shared by all three copies of the line — they draw one after another on
    // the same thread, so there is only ever one letter in hand. Held here
    // rather than allocated per frame: a held word is seven letters at the
    // outside, but this runs on every frame of every line that has one.
    val growth = remember { CharGrowth() }

    val density = LocalDensity.current
    val fullFeatherPx = remember(density) { with(density) { WIPE_FEATHER.toPx() } }
    val ltrFeatherBrush = remember(fullFeatherPx) {
        Brush.horizontalGradient(WIPE_FEATHER_COLORS, startX = 0f, endX = fullFeatherPx)
    }
    val rtlFeatherBrush = remember(fullFeatherPx) {
        Brush.horizontalGradient(WIPE_FEATHER_COLORS, startX = 0f, endX = -fullFeatherPx)
    }
    val showGlow by remember(glowAlpha) { derivedStateOf { glowAlpha() > 0.01f } }

    // Where this line is in its own animation — not started, moving, or done —
    // which changes three times a line rather than sixty times a second. The
    // draw passes below read the clock only while it says moving; on either
    // side they draw a position that looks identical to any other there (see
    // [LyricLine.animatesFromMs]), so a line nobody is singing never redraws.
    //
    // Read in draw, every line on screen used to redraw on every frame of
    // playback, and each line away from the playing one sits under a blur
    // that then had to be worked out again — most of the panel's frame, for a
    // picture that had not changed. Paused, nothing moved, which is why the
    // panel was smooth paused and slow playing.
    val phase = remember(line, clock) {
        derivedStateOf(structuralEqualityPolicy()) {
            val now = clock.longValue
            when {
                now < line.animatesFromMs -> PHASE_BEFORE
                now > line.animatesUntilMs -> PHASE_AFTER
                else -> PHASE_MOVING
            }
        }
    }
    val drawnAt: () -> Long = {
        when (phase.value) {
            PHASE_MOVING -> clock.longValue
            PHASE_BEFORE -> line.animatesFromMs - 1
            else -> line.animatesUntilMs + 1
        }
    }

    // Carried by every copy: identical insets keep them laying out identically,
    // and the inset is what gives the blurred copy's layer somewhere to put the
    // halo. Sits inside the blur and outside the draw lambdas, so text-layout
    // coordinates and draw coordinates still agree.
    //
    // Off unless asked for. Only the full panel can afford it — it takes the
    // space back off its own row spacing and content padding. Handed to the
    // one-line strip above the scrubber, where there is no glow to make room
    // for and nothing paying the space back, it just left the line sitting in
    // a pocket of air with the chevron pushed off it.
    val room = if (glowRoom > 0.dp) Modifier.padding(glowRoom) else Modifier

    // Sits outside [room] and outside the sweep, so what it moves is the
    // finished picture of the word — dim tail, lit head and all — rather than
    // one copy sliding out from under another. Carried by both copies from the
    // same arithmetic, which is what keeps them on top of each other.
    //
    // Off for the one-line strip above the scrubber ([rise] = false). The lift
    // belongs to a page of lyrics, where a word rising out of the line it sits
    // in is the thing being read; on a single line pinned between the credits
    // and the slider it has nothing to rise away from and reads as the strip
    // itself twitching.
    val riseAgainst: (Modifier) -> Modifier = { inner ->
        if (!rise) {
            inner
        } else {
            Modifier
                .drawWithContent {
                    val measured = layout
                    if (measured == null || line.words.isEmpty()) {
                        drawContent()
                    } else {
                        riseWith(
                            layout = measured,
                            line = line,
                            positionMs = drawnAt(),
                            inset = glowRoom.toPx(),
                            peak = WORD_RISE.toPx(),
                            growth = growth,
                        )
                    }
                }
                .then(inner)
        }
    }

    val sweep = Modifier.drawWithContent {
        val position = drawnAt()
        when {
            // Sung and done with: all of it is lit. Checked first so the lines
            // above and below the playing one — which are in this same state
            // for minutes at a time — cost a comparison per frame rather than
            // a walk of their words.
            position >= line.endMs -> drawContent()
            // Not started: nothing lit, the dim copy is the whole of it.
            position <= line.timeMs -> Unit
            else -> layout?.let {
                sweepTo(
                    layout = it,
                    revealedChars = line.revealedChars(position),
                    spans = line.sweepSpans,
                    feather = feather,
                    fullFeatherPx = fullFeatherPx,
                    ltrFeatherBrush = ltrFeatherBrush,
                    rtlFeatherBrush = rtlFeatherBrush,
                )
            }
        }
    }

    val right = remember(line.text, alignEnd, laneLocked) { alignsRight(line.text, alignEnd, laneLocked) }
    Box(
        modifier,
        contentAlignment = if (right) AbsoluteAlignment.TopRight else AbsoluteAlignment.TopLeft,
    ) {
        Text(
            text = line.text,
            style = style,
            color = color.copy(alpha = dimAlpha),
            maxLines = maxLines,
            overflow = overflow,
            onTextLayout = { layout = it; onLayout?.invoke(it) },
            modifier = riseAgainst(room),
        )
        if (showGlow) {
            Text(
                text = line.text,
                style = style,
                color = color,
                maxLines = maxLines,
                overflow = overflow,
                modifier = Modifier
                    .graphicsLayer { alpha = glowAlpha() }
                    .blur(glowRadius, BlurredEdgeTreatment.Unbounded)
                    .then(room)
                    // Each letter is masked to its own brightness with DstIn,
                    // which needs a layer of its own to erase into — against the
                    // backdrop it would take the artwork with it.
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        // Deliberately not the shared sweep: that lights
                        // everything sung so far, and this lights only the words
                        // being held. Most lines draw nothing here at all, which
                        // is the whole difference between this and a halo
                        // travelling under the highlight.
                        val measured = layout ?: return@drawWithContent
                        glowGrown(
                            layout = measured,
                            line = line,
                            positionMs = drawnAt(),
                            inset = glowRoom.toPx(),
                            peak = WORD_RISE.toPx(),
                            growth = growth,
                        )
                    },
            )
        }
        Text(
            text = line.text,
            style = style,
            color = color,
            maxLines = maxLines,
            overflow = overflow,
            // The feather erases into this layer, so the layer has to exist —
            // and only while it is being drawn. Every line carrying one would
            // put the whole panel through an offscreen buffer to soften an edge
            // that at most two of them have.
            modifier = riseAgainst(
                Modifier
                    .graphicsLayer {
                        compositingStrategy = if (feather) {
                            CompositingStrategy.Offscreen
                        } else {
                            CompositingStrategy.Auto
                        }
                    }
                    .then(room)
                    .then(sweep),
            ),
        )
    }
}

