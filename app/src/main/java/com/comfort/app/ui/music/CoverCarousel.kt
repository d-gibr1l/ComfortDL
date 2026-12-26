package com.comfort.app.ui.music

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import coil.imageLoader
import coil.size.Precision
import com.comfort.app.music.MusicPlayer
import com.comfort.app.music.MusicState
import com.comfort.app.music.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** Pure play-order neighbor lookup for `(previous, next)` items, honoring shuffle order and
 * repeat-all wrap-around. */
internal fun <T> adjacentInOrder(
    queue: List<Pair<Int, T>>,
    currentIndex: Int,
    hasPrevious: Boolean,
    hasNext: Boolean,
    wrap: Boolean,
): Pair<T?, T?> {
    if (queue.isEmpty()) return null to null
    val pos = queue.indexOfFirst { it.first == currentIndex }
    if (pos < 0) return null to null
    val canWrap = wrap && queue.size > 1
    val prev = when {
        !hasPrevious -> null
        pos > 0 -> queue[pos - 1].second
        canWrap -> queue.last().second
        else -> null
    }
    val next = when {
        !hasNext -> null
        pos + 1 < queue.size -> queue[pos + 1].second
        canWrap -> queue.first().second
        else -> null
    }
    return prev to next
}

/** Returns `(previousSong, nextSong)` in play order (honoring shuffle and repeat-all wrap-around)
 * so the cover can preload and crossfade straight into the real neighboring artwork. */
internal fun adjacentSongs(state: MusicState): Pair<Song?, Song?> =
    adjacentInOrder(
        queue = state.queue,
        currentIndex = state.index,
        hasPrevious = state.hasPrevious,
        hasNext = state.hasNext,
        wrap = state.repeatMode == Player.REPEAT_MODE_ALL,
    )

/** Smooth damped horizontal nudge (in pixels) for a finger drag of [dragPx]:
 * shifts gently up to [maxNudgePx] without ever sliding the cover off-screen. */
internal fun coverNudgePx(dragPx: Float, maxNudgePx: Float): Float {
    if (dragPx == 0f || maxNudgePx <= 0f) return 0f
    val a = abs(dragPx)
    val mag = maxNudgePx * (a / (a + maxNudgePx * 1.8f))
    return if (dragPx > 0f) mag else -mag
}

/** Subtle depth scale while the cover is nudged sideways (`0f..1f` normalized nudge):
 * breathes gently down to `0.98f` at full nudge and settles back to `1f` at center. */
internal fun coverNudgeScale(nudgeFraction: Float): Float =
    1f - 0.02f * abs(nudgeFraction).coerceIn(0f, 1f)

private val CoverCornerShape = RoundedCornerShape(20.dp)
private val CoverMaxElevation = 24.dp
private val CoverMaxNudge = 42.dp
private val CoverBlockedNudge = 14.dp
private const val CrossfadeDurationMs = 240
private const val CoverDecodeSizePx = 1024
// Opaque dark backing inside the rounded cover card so synced lyric lines reaching up behind the
// cover can never bleed through during a decode or resize.
private val CoverCardBacking = Color(0xFF141418)

/** Stable visual card entry so crossfading keeps each [CoverImage] composable and GPU texture
 * alive without reloading mid-fade, even when two adjacent queue entries are copies of one song. */
private data class DeckCard(val id: Long, val song: Song?)

/**
 * Album cover switcher for Now Playing using a subtle horizontal nudge and inner crossfade:
 * - Both normal drags and fast flicks gently nudge the cover sideways (never sliding off-screen)
 *   and spring cleanly back to dead-center while the artwork blends smoothly into the next cover.
 * - Crossfade alpha is applied strictly *inside* the clipped rounded card, never on the
 *   shadow-casting container, so the 24dp drop shadow never clips or flickers.
 */
/** True when the device has proper modern haptics (amplitude control or crisp click primitives,
 * not just a basic on/off buzz motor) and system touch/haptic feedback is enabled. Devices without
 * proper haptics use the full-slide [SlidingCoverCarousel] instead of the subtle nudge. */
internal fun deviceHasHaptics(context: Context): Boolean {
    val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    } ?: return false
    if (!vibrator.hasVibrator()) return false
    val hasProperHaptics = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
            vibrator.hasAmplitudeControl() ||
                vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ->
            vibrator.hasAmplitudeControl()
        else -> false
    }
    if (!hasProperHaptics) return false
    return runCatching {
        @Suppress("DEPRECATION")
        Settings.System.getInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0
    }.getOrDefault(true)
}

@Composable
internal fun CoverCarousel(
    coverScale: Float,
    settled: Boolean,
    coverBackdrop: Boolean,
    horizontalPadding: Dp,
    clipHorizontallyToBounds: Boolean,
    coverModifier: Modifier = Modifier,
    onCoverPositioned: (LayoutCoordinates) -> Unit,
    modifier: Modifier = Modifier,
    displayState: MusicState = MusicPlayer.state.collectAsState().value,
) {
    val context = LocalContext.current
    val useNudge = remember(context) { deviceHasHaptics(context) }
    if (!useNudge) {
        SlidingCoverCarousel(
            coverScale = coverScale,
            settled = settled,
            coverBackdrop = coverBackdrop,
            horizontalPadding = horizontalPadding,
            clipHorizontallyToBounds = clipHorizontallyToBounds,
            coverModifier = coverModifier,
            onCoverPositioned = onCoverPositioned,
            modifier = modifier,
            displayState = displayState,
        )
        return
    }
    val liveState by MusicPlayer.state.collectAsState()
    val state = displayState
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val (livePrev, liveNext) = remember(liveState.queue, liveState.index, liveState.hasPrevious, liveState.hasNext, liveState.repeatMode) {
        adjacentSongs(liveState)
    }

    // Preload adjacent covers — plus any live song waiting behind a return-catch-up hold — quietly
    // once the player has settled so swiping, skipping, or returning to the app crossfades on
    // frame 0 with zero blink.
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
                    .size(CoverDecodeSizePx)
                    .precision(Precision.INEXACT)
                    .memoryCacheKey("cover:${neighbor.id}:$CoverDecodeSizePx")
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

    var nextDeckId by remember { mutableLongStateOf(2L) }
    fun newCard(song: Song?) = DeckCard(nextDeckId++, song)

    var centerCard by remember { mutableStateOf(DeckCard(1L, state.song)) }
    var outgoingCard by remember { mutableStateOf<DeckCard?>(null) }
    var shownPlayId by remember { mutableIntStateOf(state.playId) }
    // When a swipe pre-promotes the neighbor cover before Media3 finishes emitting the new state,
    // remember that target so LaunchedEffect syncs silently instead of double-fading.
    var swipeTargetSongId by remember { mutableStateOf<String?>(null) }
    // Completed once the incoming centerCard's image is ready to draw, so outgoingCard never clears
    // before the new cover is painted (preventing blank/lyrics bleed-through on uncached skips).
    var centerReady by remember { mutableStateOf(CompletableDeferred(Unit)) }

    val nudgePx = remember { Animatable(0f) }
    // Replaced synchronously with Animatable(0f) on each crossfade so frame 0 of a new cover
    // always draws at alpha 0f instead of flashing at 1f for one frame before snapTo(0f) runs.
    var crossfadeAlpha by remember { mutableStateOf(Animatable(1f)) }
    var nudgeJob by remember { mutableStateOf<Job?>(null) }
    var fadeJob by remember { mutableStateOf<Job?>(null) }

    val latestState by rememberUpdatedState(state)
    val latestPrev by rememberUpdatedState(livePrev)
    val latestNext by rememberUpdatedState(liveNext)

    val thresholdPx = with(density) { 52.dp.toPx() }
    val flingVelocityPx = with(density) { 450.dp.toPx() }
    val maxNudgePx = with(density) { CoverMaxNudge.toPx() }
    val blockedNudgePx = with(density) { CoverBlockedNudge.toPx() }
    val maxElevationPx = with(density) { CoverMaxElevation.toPx() }
    // Impulse velocity (px/s) used when a quick flick or button skip triggers a subtle nudge.
    val buttonKickVelocityPx = with(density) { 560.dp.toPx() }
    val maxKickVelocityPx = with(density) { 920.dp.toPx() }

    fun startCrossfade(toSong: Song?, kickVelocityPx: Float) {
        val prev = centerCard
        if (prev.song?.id != toSong?.id) {
            if (outgoingCard == null || (centerReady.isCompleted && crossfadeAlpha.value >= 0.4f)) {
                outgoingCard = prev
            }
            centerCard = newCard(toSong)
            // Always wait for AsyncImage's own onSuccess before fading in or dropping outgoingCard,
            // so even a 1-frame painter bind never exposes the dark card backing.
            val ready = CompletableDeferred<Unit>()
            centerReady = ready
            val anim = Animatable(0f)
            crossfadeAlpha = anim
            fadeJob?.cancel()
            fadeJob = scope.launch {
                try {
                    withTimeoutOrNull(250L) { ready.await() }
                    anim.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(durationMillis = CrossfadeDurationMs, easing = FastOutSlowInEasing),
                    )
                } finally {
                    if (crossfadeAlpha === anim) outgoingCard = null
                }
            }
        }
        nudgeJob?.cancel()
        nudgeJob = scope.launch {
            nudgePx.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = 0.86f,
                    stiffness = 380f,
                    visibilityThreshold = 0.5f,
                ),
                initialVelocity = kickVelocityPx.coerceIn(-maxKickVelocityPx, maxKickVelocityPx),
            )
        }
    }

    // Non-swipe song changes (Next/Previous buttons, auto-advance, queue picks, notification)
    // and catching up if a rapid swipe happened faster than Media3 updated its state.
    LaunchedEffect(state.playId, state.song?.id) {
        val target = state.song
        if (centerCard.song == null || target == null) {
            centerCard = if (centerCard.song?.id == target?.id) centerCard.copy(song = target) else newCard(target)
            outgoingCard = null
            shownPlayId = state.playId
            swipeTargetSongId = null
            fadeJob?.cancel()
            crossfadeAlpha = Animatable(1f)
            nudgePx.snapTo(0f)
            return@LaunchedEffect
        }
        if (state.playId == shownPlayId) {
            if (centerCard.song?.id != target.id) centerCard = centerCard.copy(song = target)
            return@LaunchedEffect
        }
        if (swipeTargetSongId != null && target.id == swipeTargetSongId) {
            // The swipe already crossfaded into this exact song; just sync metadata silently.
            centerCard = centerCard.copy(song = target)
            shownPlayId = state.playId
            swipeTargetSongId = null
            return@LaunchedEffect
        }
        swipeTargetSongId = null
        shownPlayId = state.playId
        val kick = if (state.forward) -buttonKickVelocityPx else buttonKickVelocityPx
        startCrossfade(target, kickVelocityPx = kick)
    }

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
                                val goNext = (totalX < -thresholdPx || (velocityPx < -flingVelocityPx && totalX < 0f)) && s.hasNext
                                val goPrev = !goNext && (totalX > thresholdPx || (velocityPx > flingVelocityPx && totalX > 0f)) && s.hasPrevious

                                if (goNext || goPrev) {
                                    haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                    val targetSong = if (goNext) latestNext else latestPrev
                                    // If the user flicked fast before nudging far, add a subtle
                                    // directional kick so flicks and drags share the same gentle
                                    // nudge-and-settle feel; if already nudged out by a drag,
                                    // glide smoothly straight back to center.
                                    val currentNudge = nudgePx.value
                                    val kick = when {
                                        goNext && currentNudge > -maxNudgePx * 0.45f ->
                                            minOf(velocityPx * 0.35f, -buttonKickVelocityPx)
                                        goPrev && currentNudge < maxNudgePx * 0.45f ->
                                            maxOf(velocityPx * 0.35f, buttonKickVelocityPx)
                                        else -> 0f
                                    }
                                    if (targetSong != null && targetSong.id != centerCard.song?.id) {
                                        swipeTargetSongId = targetSong.id
                                        startCrossfade(targetSong, kickVelocityPx = kick)
                                    } else {
                                        // Rapid repeat swipe before Media3 emitted new neighbors:
                                        // nudge smoothly now; LaunchedEffect will crossfade once the
                                        // new song arrives a few ms later.
                                        swipeTargetSongId = null
                                        nudgeJob?.cancel()
                                        nudgeJob = scope.launch {
                                            nudgePx.animateTo(
                                                targetValue = 0f,
                                                animationSpec = spring(
                                                    dampingRatio = 0.86f,
                                                    stiffness = 380f,
                                                    visibilityThreshold = 0.5f,
                                                ),
                                                initialVelocity = kick.coerceIn(-maxKickVelocityPx, maxKickVelocityPx),
                                            )
                                        }
                                    }
                                    if (goNext) MusicPlayer.next() else MusicPlayer.previousSong()
                                } else {
                                    nudgeJob?.cancel()
                                    nudgeJob = scope.launch {
                                        nudgePx.animateTo(
                                            targetValue = 0f,
                                            animationSpec = spring(
                                                dampingRatio = 0.84f,
                                                stiffness = 460f,
                                                visibilityThreshold = 0.5f,
                                            ),
                                        )
                                    }
                                }
                                released = true
                                break
                            }
                            dx += step.x
                            dy += step.y
                            if (!dragging) {
                                // Vertical drag belongs to NowPlayingContent (close / queue).
                                if (abs(dy) > slop && abs(dy) >= abs(dx)) break
                                if (abs(dx) > slop && abs(dx) > abs(dy)) {
                                    dragging = true
                                    nudgeJob?.cancel()
                                } else continue
                            }
                            change.consume()
                            val s = latestState
                            val hasTarget = (dx < 0f && s.hasNext) || (dx > 0f && s.hasPrevious)
                            val targetNudge = coverNudgePx(dx, if (hasTarget) maxNudgePx else blockedNudgePx)
                            scope.launch { nudgePx.snapTo(targetNudge) }
                        }
                    } finally {
                        if (dragging && !released) {
                            nudgeJob?.cancel()
                            nudgeJob = scope.launch {
                                nudgePx.animateTo(
                                    0f,
                                    spring(dampingRatio = 0.84f, stiffness = 460f, visibilityThreshold = 0.5f),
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

        var primaryCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
        LaunchedEffect(nudgePx.isRunning, side, coverScale) {
            if (!nudgePx.isRunning && abs(nudgePx.value) < 0.5f) {
                primaryCoords?.takeIf { it.isAttached }?.let(onCoverPositioned)
            }
        }

        Box(
            modifier = Modifier
                .size(side)
                .graphicsLayer {
                    translationX = nudgePx.value
                    // Keep alpha strictly 1f (or 0f during CoverFlight) on the shadow-casting
                    // container so HWUI never clips the 24dp drop shadow along a hard line.
                    alpha = if (CoverFlight.coverOut) 0f else 1f
                }
                .then(coverModifier)
                .scale(coverScale)
                .onGloballyPositioned { coords ->
                    primaryCoords = coords
                    if (abs(nudgePx.value) < 0.5f) onCoverPositioned(coords)
                }
                .graphicsLayer {
                    val nudgeFrac = (nudgePx.value / maxNudgePx.coerceAtLeast(1f)).coerceIn(-1f, 1f)
                    val depthScale = coverNudgeScale(nudgeFrac)
                    scaleX = depthScale
                    scaleY = depthScale
                    shadowElevation = if (CoverFlight.coverOut) 0f else maxElevationPx
                    shape = CoverCornerShape
                    clip = false
                },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CoverCornerShape)
                    .background(CoverCardBacking),
            ) {
                // Render outgoing and incoming covers in ONE single keyed loop so promoting
                // centerCard -> outgoingCard moves the exact live AsyncImage composable in place
                // without disposing & recreating it (which caused a 1-frame black flash).
                val activeReady = centerReady
                val layers = buildList(2) {
                    outgoingCard?.let { add(it to false) }
                    add(centerCard to true)
                }
                for ((card, isIncoming) in layers) {
                    key(card.id) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = if (isIncoming) crossfadeAlpha.value else 1f },
                        ) {
                            CoverImage(
                                card.song,
                                blurred = false,
                                fixedSizePx = CoverDecodeSizePx,
                                onLoaded = if (isIncoming) ({ activeReady.complete(Unit) }) else null,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
        }
    }
}
