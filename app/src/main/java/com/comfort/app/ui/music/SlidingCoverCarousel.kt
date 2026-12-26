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
    displayState: com.comfort.app.music.MusicState = MusicPlayer.state.collectAsState().value,
) {
    val liveState by MusicPlayer.state.collectAsState()
    val state = displayState
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val (livePrev, liveNext) = remember(state.queue, state.index, state.hasPrevious, state.hasNext, state.repeatMode) {
        adjacentSongs(state)
    }

    LaunchedEffect(liveState.song?.id, livePrev?.id, liveNext?.id, settled, coverBackdrop) {
        if (!settled) return@LaunchedEffect
        val loader = context.imageLoader
        val targets = listOfNotNull(
            liveState.song?.takeIf { it.id != state.song?.id },
            livePrev,
            liveNext,
        )
        for (neighbor in targets) {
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
                        .size(48)
                        .precision(Precision.INEXACT)
                        .allowHardware(false)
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
    /** Looks up `(prev, next)` for [songId] directly from [s.queue] (in play order) so rapid
     * consecutive swipes always have the real next/prev cards ready even before Media3 IPC replies. */
    fun neighborsOf(s: com.comfort.app.music.MusicState, songId: String?): Pair<Song?, Song?> {
        if (songId == null || s.queue.isEmpty()) return null to null
        val pos = s.queue.indexOfFirst { it.second.id == songId }
        if (pos < 0) return adjacentSongs(s)
        val wrap = s.repeatMode == androidx.media3.common.Player.REPEAT_MODE_ALL && s.queue.size > 1
        val prev = when {
            pos > 0 -> s.queue[pos - 1].second
            wrap -> s.queue.last().second
            else -> null
        }
        val next = when {
            pos + 1 < s.queue.size -> s.queue[pos + 1].second
            wrap -> s.queue.first().second
            else -> null
        }
        return prev to next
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
                    var liveFrac = offsetFrac.value

                    fun promoteInFlightIfNeeded(s: com.comfort.app.music.MusicState) {
                        if (!swipeInFlight) return
                        swipeJob?.cancel()
                        val dir = swipeCommitDir
                        val oldCenter = centerCard
                        val incoming = if (dir > 0) nextCard else prevCard
                        centerCard = when {
                            incoming != null -> incoming
                            s.song != null -> newCard(s.song)
                            else -> centerCard
                        }
                        val (pSong, nSong) = neighborsOf(s, centerCard.song?.id)
                        prevCard = if (dir > 0 && pSong?.id == oldCenter.song?.id) oldCenter.copy(song = pSong) else syncNeighbor(null, pSong)
                        nextCard = if (dir < 0 && nSong?.id == oldCenter.song?.id) oldCenter.copy(song = nSong) else syncNeighbor(null, nSong)
                        swipeTargetSongId = centerCard.song?.id
                        swipeInFlight = false
                        swipeCommitDir = 0
                        liveFrac = (offsetFrac.value + dir.toFloat()).coerceIn(-1.15f, 1.15f)
                        scope.launch { offsetFrac.snapTo(liveFrac) }
                    }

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
                                val s = latestState
                                if (!dragging && swipeInFlight) {
                                    promoteInFlightIfNeeded(s)
                                }
                                val tracked = tracker.calculateVelocity().x
                                val elapsed = (change.uptimeMillis - down.uptimeMillis).coerceAtLeast(1L)
                                val velocityPx = if (tracked != 0f) tracked else totalX * 1000f / elapsed
                                val cardStep = stepPx.coerceAtLeast(size.width.toFloat().coerceAtLeast(1f))
                                val curOffPx = liveFrac * cardStep
                                val velocityFrac = (velocityPx / cardStep).coerceIn(-3.5f, 3.5f)
                                val goNext = (curOffPx < -thresholdPx || (velocityPx < -flingVelocityPx && totalX < 0f)) && nextCard?.song != null
                                val goPrev = !goNext && (curOffPx > thresholdPx || (velocityPx > flingVelocityPx && totalX > 0f)) && prevCard?.song != null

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
                                                    dampingRatio = 0.92f,
                                                    stiffness = 380f,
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
                                                val (pSong, nSong) = neighborsOf(cur, centerCard.song?.id)
                                                prevCard = if (goNext && pSong?.id == oldCenter.song?.id) oldCenter.copy(song = pSong) else syncNeighbor(null, pSong)
                                                nextCard = if (!goNext && nSong?.id == oldCenter.song?.id) oldCenter.copy(song = nSong) else syncNeighbor(null, nSong)
                                                swipeTargetSongId = null
                                            } else if (targetCard != null) {
                                                centerCard = targetCard
                                                val (pSong, nSong) = neighborsOf(cur, targetCard.song?.id)
                                                prevCard = if (goNext && pSong?.id == oldCenter.song?.id) oldCenter.copy(song = pSong) else syncNeighbor(null, pSong)
                                                nextCard = if (!goNext && nSong?.id == oldCenter.song?.id) oldCenter.copy(song = nSong) else syncNeighbor(null, nSong)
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
                                            initialVelocity = velocityFrac.coerceIn(-3.5f, 3.5f),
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
                                        promoteInFlightIfNeeded(latestState)
                                    } else {
                                        swipeJob?.cancel()
                                        outgoingCard = null
                                        liveFrac = offsetFrac.value
                                    }
                                } else continue
                            }
                            change.consume()
                            val cardStep = stepPx.coerceAtLeast(size.width.toFloat().coerceAtLeast(1f))
                            val byFrac = step.x / cardStep
                            val blocked = (liveFrac + byFrac < 0f && nextCard?.song == null) ||
                                (liveFrac + byFrac > 0f && prevCard?.song == null)
                            liveFrac = (liveFrac + if (blocked) byFrac * 0.25f else byFrac).coerceIn(-1.15f, 1.15f)
                            scope.launch { offsetFrac.snapTo(liveFrac) }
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
