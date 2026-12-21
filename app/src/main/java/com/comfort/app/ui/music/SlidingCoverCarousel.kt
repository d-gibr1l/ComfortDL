package com.comfort.app.ui.music

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.imageLoader
import coil.size.Precision
import com.comfort.app.music.MusicPlayer
import com.comfort.app.music.Song
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Visual depth scale for a sliding cover card at normalized distance [fraction]. */
internal fun coverCardScale(fraction: Float): Float =
    1f - 0.08f * abs(fraction).coerceIn(0f, 1.2f)

/** Elevation factor (0..1) softening the shadow smoothly as a card slides away from center. */
internal fun coverCardShadowFactor(fraction: Float): Float =
    (1f - 0.65f * abs(fraction).coerceIn(0f, 1f)).coerceIn(0.25f, 1f)

/** Horizontal center-to-center spacing between adjacent sliding cover slots. */
internal fun coverCarouselStepPx(
    maxWidthPx: Float,
    sidePx: Float,
    gapPx: Float,
    edgeMarginPx: Float,
): Float = maxOf(
    sidePx + gapPx,
    (maxWidthPx + sidePx) / 2f + edgeMarginPx,
).coerceAtLeast(1f)

private val SlideCoverCornerShape = RoundedCornerShape(20.dp)
private val SlideCoverCardGap = 20.dp
private val SlideCoverEdgeMargin = 12.dp
private val SlideCoverMaxElevation = 24.dp
private const val SlideCoverDecodeSizePx = 1024
private val SlideCoverCardBacking = Color(0xFF141418)

private data class SlideDeckCard(val id: Long, val song: Song?)

/** Full-card sliding album cover carousel used on devices without haptics (or with touch
 * feedback disabled), where the physical slide provides the primary visual confirmation of a
 * track switch instead of the haptic-backed subtle nudge + crossfade. */
@Composable
internal fun SlidingCoverCarousel(
    coverScale: Float,
    settled: Boolean,
    coverBackdrop: Boolean,
    horizontalPadding: Dp,
    clipHorizontallyToBounds: Boolean,
    coverModifier: Modifier = Modifier,
    onCoverPositioned: (LayoutCoordinates) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by MusicPlayer.state.collectAsState()
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val (livePrev, liveNext) = remember(state.queue, state.index, state.hasPrevious, state.hasNext, state.repeatMode) {
        adjacentSongs(state)
    }

    LaunchedEffect(livePrev?.id, liveNext?.id, settled, coverBackdrop) {
        if (!settled) return@LaunchedEffect
        val loader = context.imageLoader
        for (neighbor in listOfNotNull(livePrev, liveNext)) {
            val coverData = neighbor.cover ?: continue
            loader.enqueue(
                coil.request.ImageRequest.Builder(context)
                    .data(coverData)
                    .size(SlideCoverDecodeSizePx)
                    .precision(Precision.INEXACT)
                    .memoryCacheKey("cover:${neighbor.id}:$SlideCoverDecodeSizePx")
                    .placeholderMemoryCacheKey(neighbor.placeholderKey)
                    .build(),
            )
            if (coverBackdrop) {
                loader.enqueue(
                    coil.request.ImageRequest.Builder(context)
                        .data(coverData)
                        .transformations(SmallBlur)
                        .memoryCacheKey("backdrop:${neighbor.id}")
                        .build(),
                )
            }
        }
    }

    var nextDeckId by remember { mutableLongStateOf(4L) }
    fun newCard(song: Song?) = SlideDeckCard(nextDeckId++, song)
    fun syncNeighbor(existing: SlideDeckCard?, song: Song?): SlideDeckCard? = when {
        song == null -> null
        existing?.song?.id == song.id -> existing.copy(song = song)
        else -> newCard(song)
    }

    var centerCard by remember { mutableStateOf(SlideDeckCard(1L, state.song)) }
    var shownPlayId by remember { mutableIntStateOf(state.playId) }
    var prevCard by remember { mutableStateOf(livePrev?.let { SlideDeckCard(2L, it) }) }
    var nextCard by remember { mutableStateOf(liveNext?.let { SlideDeckCard(3L, it) }) }
    var outgoingCard by remember { mutableStateOf<Pair<SlideDeckCard, Int>?>(null) }

    val offsetFrac = remember { Animatable(0f) }
    var swipeJob by remember { mutableStateOf<Job?>(null) }
    var swipeInFlight by remember { mutableStateOf(false) }
    var swipeCommitDir by remember { mutableIntStateOf(0) }
    var swipeTargetSongId by remember { mutableStateOf<String?>(null) }
    var stepPx by remember { mutableFloatStateOf(0f) }

    val latestState by rememberUpdatedState(state)
    val latestPrev by rememberUpdatedState(livePrev)
    val latestNext by rememberUpdatedState(liveNext)

    LaunchedEffect(livePrev, liveNext, swipeInFlight) {
        if (!swipeInFlight && outgoingCard == null) {
            prevCard = syncNeighbor(prevCard, livePrev)
            nextCard = syncNeighbor(nextCard, liveNext)
        }
    }

    LaunchedEffect(state.playId, state.song?.id) {
        val target = state.song
        if (centerCard.song == null || target == null) {
            centerCard = if (centerCard.song?.id == target?.id) centerCard.copy(song = target) else newCard(target)
            shownPlayId = state.playId
            prevCard = syncNeighbor(prevCard, livePrev)
            nextCard = syncNeighbor(nextCard, liveNext)
            outgoingCard = null
            if (!swipeInFlight) offsetFrac.snapTo(0f)
            return@LaunchedEffect
        }
        if (state.playId == shownPlayId) {
            if (centerCard.song?.id != target.id) centerCard = centerCard.copy(song = target)
            return@LaunchedEffect
        }
        if (swipeInFlight) return@LaunchedEffect
        if (swipeTargetSongId != null && target.id == swipeTargetSongId) {
            centerCard = centerCard.copy(song = target)
            shownPlayId = state.playId
            prevCard = syncNeighbor(prevCard, livePrev)
            nextCard = syncNeighbor(nextCard, liveNext)
            swipeTargetSongId = null
            return@LaunchedEffect
        }
        swipeTargetSongId = null
        val prevDisplayed = centerCard
        val forward = state.forward
        val promoted = when {
            forward && nextCard?.song?.id == target.id -> nextCard!!.copy(song = target)
            !forward && prevCard?.song?.id == target.id -> prevCard!!.copy(song = target)
            else -> newCard(target)
        }
        centerCard = promoted
        shownPlayId = state.playId
        prevCard = if (forward && livePrev?.id == prevDisplayed.song?.id) prevDisplayed.copy(song = livePrev) else syncNeighbor(null, livePrev)
        nextCard = if (!forward && liveNext?.id == prevDisplayed.song?.id) prevDisplayed.copy(song = liveNext) else syncNeighbor(null, liveNext)
        if (stepPx <= 1f || prevDisplayed.song == null) {
            outgoingCard = null
            offsetFrac.snapTo(0f)
            return@LaunchedEffect
        }
        swipeJob?.cancel()
        outgoingCard = prevDisplayed to (if (forward) -1 else 1)
        offsetFrac.snapTo(if (forward) 1f else -1f)
        swipeJob = scope.launch {
            try {
                offsetFrac.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(
                        dampingRatio = 0.90f,
                        stiffness = 380f,
                        visibilityThreshold = 0.002f,
                    ),
                )
            } finally {
                outgoingCard = null
            }
        }
    }

    val thresholdPx = with(density) { 64.dp.toPx() }
    val flingVelocityPx = with(density) { 600.dp.toPx() }
    val gapPx = with(density) { SlideCoverCardGap.toPx() }
    val edgeMarginPx = with(density) { SlideCoverEdgeMargin.toPx() }
    val maxElevationPx = with(density) { SlideCoverMaxElevation.toPx() }

    BoxWithConstraints(
        modifier = modifier
            .then(
                if (clipHorizontallyToBounds) {
                    Modifier.drawWithContent {
                        clipRect(left = 0f, top = -size.height, right = size.width, bottom = size.height * 2f) {
                            this@drawWithContent.drawContent()
                        }
                    }
                } else Modifier,
            )
            .pointerInput(Unit) {
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    var dx = 0f
                    var dy = 0f
                    var dragging = false
                    var released = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            val step = change.positionChange()
                            tracker.addPointerInputChange(change)
                            if (!change.pressed) {
                                val totalX = dx + step.x
                                if (!dragging && (abs(totalX) <= slop || abs(totalX) <= abs(dy + step.y))) break
                                change.consume()
                                val tracked = tracker.calculateVelocity().x
                                val elapsed = (change.uptimeMillis - down.uptimeMillis).coerceAtLeast(1L)
                                val velocityPx = if (tracked != 0f) tracked else totalX * 1000f / elapsed
                                val s = latestState
                                val cardStep = stepPx.coerceAtLeast(size.width.toFloat().coerceAtLeast(1f))
                                val curOffPx = offsetFrac.value * cardStep
                                val velocityFrac = (velocityPx / cardStep).coerceIn(-6f, 6f)
                                val goNext = (curOffPx < -thresholdPx || (velocityPx < -flingVelocityPx && totalX < 0f)) && s.hasNext && nextCard?.song != null
                                val goPrev = !goNext && (curOffPx > thresholdPx || (velocityPx > flingVelocityPx && totalX > 0f)) && s.hasPrevious && prevCard?.song != null

                                swipeJob?.cancel()
                                if (goNext || goPrev) {
                                    val dir = if (goNext) 1 else -1
                                    val targetFrac = if (goNext) -1f else 1f
                                    val targetCard = if (goNext) nextCard else prevCard
                                    val beforePlayId = s.playId
                                    swipeInFlight = true
                                    swipeCommitDir = dir
                                    swipeTargetSongId = targetCard?.song?.id
                                    outgoingCard = null
                                    if (goNext) MusicPlayer.next() else MusicPlayer.previousSong()
                                    swipeJob = scope.launch {
                                        try {
                                            offsetFrac.animateTo(
                                                targetValue = targetFrac,
                                                animationSpec = spring(
                                                    dampingRatio = 0.90f,
                                                    stiffness = 460f,
                                                    visibilityThreshold = 0.002f,
                                                ),
                                                initialVelocity = velocityFrac,
                                            )
                                            val cur = latestState
                                            val oldCenter = centerCard
                                            if (cur.playId != beforePlayId && cur.song != null) {
                                                centerCard = if (targetCard != null && targetCard.song?.id == cur.song.id) {
                                                    targetCard.copy(song = cur.song)
                                                } else newCard(cur.song)
                                                shownPlayId = cur.playId
                                                prevCard = if (goNext && latestPrev?.id == oldCenter.song?.id) oldCenter.copy(song = latestPrev) else syncNeighbor(null, latestPrev)
                                                nextCard = if (!goNext && latestNext?.id == oldCenter.song?.id) oldCenter.copy(song = latestNext) else syncNeighbor(null, latestNext)
                                                swipeTargetSongId = null
                                            } else if (targetCard != null) {
                                                centerCard = targetCard
                                                prevCard = if (goNext) oldCenter else null
                                                nextCard = if (!goNext) oldCenter else null
                                            }
                                            offsetFrac.snapTo(0f)
                                        } finally {
                                            swipeInFlight = false
                                            swipeCommitDir = 0
                                        }
                                    }
                                } else {
                                    swipeJob = scope.launch {
                                        offsetFrac.animateTo(
                                            targetValue = 0f,
                                            animationSpec = spring(
                                                dampingRatio = 0.82f,
                                                stiffness = 480f,
                                                visibilityThreshold = 0.002f,
                                            ),
                                            initialVelocity = velocityFrac.coerceIn(-4f, 4f),
                                        )
                                    }
                                }
                                released = true
                                break
                            }
                            dx += step.x
                            dy += step.y
                            if (!dragging) {
                                if (abs(dy) > slop && abs(dy) >= abs(dx)) break
                                if (abs(dx) > slop && abs(dx) > abs(dy)) {
                                    dragging = true
                                    if (swipeInFlight) {
                                        swipeJob?.cancel()
                                        val dir = swipeCommitDir
                                        val cur = latestState
                                        val oldCenter = centerCard
                                        val incoming = if (dir > 0) nextCard else prevCard
                                        centerCard = when {
                                            cur.song != null && incoming?.song?.id == cur.song.id -> incoming.copy(song = cur.song)
                                            cur.song != null -> newCard(cur.song)
                                            incoming != null -> incoming
                                            else -> centerCard
                                        }
                                        shownPlayId = cur.playId
                                        prevCard = if (dir > 0 && latestPrev?.id == oldCenter.song?.id) oldCenter.copy(song = latestPrev) else syncNeighbor(null, latestPrev)
                                        nextCard = if (dir < 0 && latestNext?.id == oldCenter.song?.id) oldCenter.copy(song = latestNext) else syncNeighbor(null, latestNext)
                                        swipeInFlight = false
                                        swipeCommitDir = 0
                                        val shiftedFrac = offsetFrac.value + dir.toFloat()
                                        scope.launch { offsetFrac.snapTo(shiftedFrac) }
                                    } else {
                                        swipeJob?.cancel()
                                        outgoingCard = null
                                    }
                                } else continue
                            }
                            change.consume()
                            val s = latestState
                            val cardStep = stepPx.coerceAtLeast(size.width.toFloat().coerceAtLeast(1f))
                            val byFrac = step.x / cardStep
                            val curFrac = offsetFrac.value
                            val blocked = (curFrac + byFrac < 0f && (!s.hasNext || nextCard?.song == null)) ||
                                (curFrac + byFrac > 0f && (!s.hasPrevious || prevCard?.song == null))
                            val nextFrac = (curFrac + if (blocked) byFrac * 0.25f else byFrac).coerceIn(-1.15f, 1.15f)
                            scope.launch { offsetFrac.snapTo(nextFrac) }
                        }
                    } finally {
                        if (dragging && !released && !swipeInFlight) {
                            swipeJob = scope.launch {
                                offsetFrac.animateTo(
                                    0f,
                                    spring(dampingRatio = 0.82f, stiffness = 480f, visibilityThreshold = 0.002f),
                                )
                            }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val availW = (maxWidth - horizontalPadding * 2).coerceAtLeast(0.dp)
        val side = minOf(availW, maxHeight, 520.dp).coerceAtLeast(1.dp)
        val sidePx = with(density) { side.toPx() }
        val maxWidthPx = with(density) { maxWidth.toPx() }
        val currentStepPx = coverCarouselStepPx(
            maxWidthPx = maxWidthPx,
            sidePx = sidePx,
            gapPx = gapPx,
            edgeMarginPx = edgeMarginPx,
        )
        if (stepPx != currentStepPx) stepPx = currentStepPx

        var primaryCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
        LaunchedEffect(offsetFrac.isRunning, side, coverScale) {
            if (!offsetFrac.isRunning && abs(offsetFrac.value) < 0.001f) {
                primaryCoords?.takeIf { it.isAttached }?.let(onCoverPositioned)
            }
        }

        @Composable
        fun CoverCard(
            cardSong: Song?,
            slot: Int,
            isPrimaryCenter: Boolean,
        ) {
            if (cardSong == null && !isPrimaryCenter) return
            Box(
                modifier = Modifier
                    .size(side)
                    .graphicsLayer {
                        val frac = offsetFrac.value + slot.toFloat()
                        translationX = frac * currentStepPx
                        val hiddenByFlight = CoverFlight.coverOut
                        val offScreen = abs(frac) >= 1.35f
                        alpha = if (hiddenByFlight || offScreen) 0f else 1f
                    }
                    .then(if (isPrimaryCenter) coverModifier else Modifier)
                    .scale(coverScale)
                    .then(
                        if (isPrimaryCenter) {
                            Modifier.onGloballyPositioned { coords ->
                                primaryCoords = coords
                                if (abs(offsetFrac.value) < 0.001f) onCoverPositioned(coords)
                            }
                        } else Modifier,
                    )
                    .graphicsLayer {
                        val frac = offsetFrac.value + slot.toFloat()
                        val depthScale = coverCardScale(frac)
                        scaleX = depthScale
                        scaleY = depthScale
                        val hiddenByFlight = CoverFlight.coverOut
                        val offScreen = abs(frac) >= 1.35f
                        shadowElevation = if (hiddenByFlight || offScreen) 0f else maxElevationPx * coverCardShadowFactor(frac)
                        shape = SlideCoverCornerShape
                        clip = false
                    },
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(SlideCoverCornerShape)
                        .background(SlideCoverCardBacking),
                ) {
                    CoverImage(
                        cardSong,
                        blurred = false,
                        fixedSizePx = SlideCoverDecodeSizePx,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }

        val out = outgoingCard
        val deck = buildList(3) {
            if (out != null) {
                add(Triple(out.first, out.second, false))
            } else {
                prevCard?.let { add(Triple(it, -1, false)) }
                nextCard?.let { add(Triple(it, 1, false)) }
            }
            add(Triple(centerCard, 0, true))
        }
        for ((card, slot, isPrimaryCenter) in deck) {
            key(card.id) {
                CoverCard(cardSong = card.song, slot = slot, isPrimaryCenter = isPrimaryCenter)
            }
        }
    }
}
