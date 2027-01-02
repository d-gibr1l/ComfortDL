package com.comfort.app.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.comfort.app.util.rememberIsReducedMotionEnabled
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.WeakHashMap
import kotlin.math.sqrt

// Unified drag-down and flick-down dismiss feel shared across every bottom sheet in the app:
// easier to flick down than the old 160dp no-flick standard sheets, yet firmer than the old
// 32dp / 650dp/s Music player sheets so incidental slips and list scrolls still spring back.
val SheetDismissDragThreshold: Dp = 136.dp
const val SheetDismissHeightFraction: Float = 0.38f
val SheetDismissFlingVelocity: Dp = 1100.dp
val SheetDismissFlingMinDrag: Dp = 56.dp
const val SheetDismissCancelUpVelocityDp: Float = -400f

private const val SHEET_RETURN_STIFFNESS = 420f
private const val SHEET_DISMISS_STIFFNESS = 380f

/** Shared soft downward exit duration for sheets closed via Back or tapping outside. */
const val SHEET_SOFT_EXIT_MS: Int = 240

/** Soft downward exit curve shared by all sheets when dismissed via Back or tapping outside. */
fun <T> sheetSoftHideSpec(): FiniteAnimationSpec<T> =
    tween(durationMillis = SHEET_SOFT_EXIT_MS, easing = FastOutLinearInEasing)

/**
 * Wraps [base] so Material 3's `ModalBottomSheet` (which wires `SheetState.hideMotionSpec` to
 * `motionScheme.fastEffectsSpec()`) glides down smoothly on Back and outside taps without
 * changing any other motion specs inside the sheet.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun softHideMotionScheme(base: MotionScheme): MotionScheme = object : MotionScheme {
    override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.74f, stiffness = 380f)
    override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = base.fastSpatialSpec()
    override fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = base.slowSpatialSpec()
    override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = base.defaultEffectsSpec()
    override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = sheetSoftHideSpec()
    override fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = base.slowEffectsSpec()
}

/**
 * Shared dialog shell with Comfort's continuous squircle corners ([DialogShape]) and a soft
 * spring-in / glide-down-and-fade-out exit whether dismissed via Back, tapping outside, or a
 * button calling the provided `close` callback.
 */
@Composable
fun SoftPopupDialog(
    onDismissRequest: () -> Unit,
    horizontalPadding: Dp = 24.dp,
    maxWidth: Dp = 400.dp,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    content: @Composable (close: (() -> Unit) -> Unit) -> Unit,
) {
    val reducedMotion = rememberIsReducedMotionEnabled()
    val scope = rememberCoroutineScope()
    val shown = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (reducedMotion) {
            shown.animateTo(1f, tween(120))
        } else {
            shown.animateTo(1f, spring(dampingRatio = 0.74f, stiffness = 380f))
        }
    }
    fun close(then: () -> Unit) {
        if (closing) return
        closing = true
        scope.launch {
            shown.animateTo(
                0f,
                tween(
                    durationMillis = if (reducedMotion) 90 else 200,
                    easing = FastOutLinearInEasing,
                ),
            )
            then()
        }
    }
    Dialog(
        onDismissRequest = { close(onDismissRequest) },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            dialogWindow?.setDimAmount(0f)
            dialogWindow?.setWindowAnimations(0)
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = shown.value.coerceIn(0f, 1f) }
                .background(Color.Black.copy(alpha = 0.55f))
                .clickable(interactionSource = null, indication = null) { close(onDismissRequest) },
        ) {
            Surface(
                shape = DialogShape,
                color = containerColor,
                modifier = Modifier
                    .padding(horizontal = horizontalPadding)
                    .fillMaxWidth()
                    .widthIn(max = maxWidth)
                    .graphicsLayer {
                        val t = shown.value
                        val motion = if (reducedMotion) 1f else t
                        scaleX = 0.88f + 0.12f * motion
                        scaleY = 0.88f + 0.12f * motion
                        translationY = (1f - motion) * 28.dp.toPx()
                        alpha = t.coerceIn(0f, 1f)
                    }
                    .clickable(interactionSource = null, indication = null) {},
            ) {
                content { then -> close(then) }
            }
        }
    }
}

/**
 * Shared action dialog matching Comfort's Clear cache confirmation popup:
 * circular tinted icon header, bold title, body content, and side-by-side pill action buttons
 * inside [SoftPopupDialog].
 */
@Composable
fun SoftActionDialog(
    onDismissRequest: () -> Unit,
    title: String,
    icon: ImageVector,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    maxWidth: Dp = 340.dp,
    dismissLabel: String? = null,
    confirmLabel: String? = null,
    confirmEnabled: Boolean = true,
    confirmIcon: ImageVector? = null,
    confirmContainerColor: Color = MaterialTheme.colorScheme.primary,
    confirmContentColor: Color = MaterialTheme.colorScheme.onPrimary,
    onConfirm: (() -> Unit)? = null,
    closeOnConfirm: Boolean = true,
    extraActions: (@Composable (close: (() -> Unit) -> Unit) -> Unit)? = null,
    body: @Composable ColumnScope.(close: (() -> Unit) -> Unit) -> Unit,
) {
    SoftPopupDialog(
        onDismissRequest = onDismissRequest,
        maxWidth = maxWidth,
    ) { close ->
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge.copy(fontFamily = HeaderFontFamily),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(14.dp))
            body(close)
            if (extraActions != null || dismissLabel != null || (confirmLabel != null && onConfirm != null)) {
                Spacer(Modifier.height(20.dp))
                if (extraActions != null) {
                    extraActions(close)
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (dismissLabel != null) {
                            FilledTonalButton(
                                onClick = { close(onDismissRequest) },
                                modifier = Modifier.weight(1f),
                                shape = ContinuousCapsuleShape,
                                contentPadding = PaddingValues(horizontal = 14.dp),
                            ) {
                                Text(
                                    text = dismissLabel,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (confirmLabel != null && onConfirm != null) {
                            Button(
                                onClick = { if (closeOnConfirm) close(onConfirm) else onConfirm() },
                                enabled = confirmEnabled,
                                modifier = Modifier.weight(1f),
                                shape = ContinuousCapsuleShape,
                                contentPadding = PaddingValues(horizontal = 14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = confirmContainerColor,
                                    contentColor = confirmContentColor,
                                ),
                            ) {
                                if (confirmIcon != null) {
                                    Icon(
                                        imageVector = confirmIcon,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(
                                    text = confirmLabel,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Distance in px a sheet must be pulled down to dismiss slowly (capped for short sheets). */
fun sheetDismissDistancePx(
    sheetHeightPx: Float,
    density: Float,
    maxDragDp: Float = SheetDismissDragThreshold.value,
): Float {
    val maxDist = maxDragDp * density
    return if (sheetHeightPx > 0f) {
        minOf(maxDist, sheetHeightPx * SheetDismissHeightFraction)
    } else {
        maxDist
    }
}

/**
 * Decides whether releasing a dragged bottom sheet should glide it off-screen to dismiss or
 * spring it smoothly back open.
 *
 * - A deliberate downward pull past `min(maxDragDp, 38% of sheet height)` dismisses unless the
 *   user reversed and flicked back upward (`<= -400 dp/s`).
 * - A deliberate downward flick (`>= 1100 dp/s`) after at least `56dp` of travel (or the sheet's
 *   distance cap, if shorter) also dismisses.
 */
fun shouldDismissSheet(
    offsetPx: Float,
    velocityPxPerSec: Float,
    sheetHeightPx: Float,
    density: Float,
    maxDragDp: Float = SheetDismissDragThreshold.value,
): Boolean {
    if (offsetPx <= 0f) return false
    val cancelUpVelocity = SheetDismissCancelUpVelocityDp * density
    if (velocityPxPerSec <= cancelUpVelocity) return false
    val distThreshold = sheetDismissDistancePx(sheetHeightPx, density, maxDragDp)
    val flingVelocity = SheetDismissFlingVelocity.value * density
    val flingMinDrag = minOf(SheetDismissFlingMinDrag.value * density, distThreshold)
    return offsetPx >= distThreshold || (velocityPxPerSec >= flingVelocity && offsetPx >= flingMinDrag)
}

/**
 * Synchronous 1:1 drag tracker + smooth velocity-carrying spring controller for custom bottom
 * sheets. Updates [offset] directly on the main thread during drags (no per-frame coroutine
 * launches) so pointer tracking never drops deltas or lags behind the finger.
 */
@Stable
class SheetDragController(initialOffset: Float = 0f) {
    /** Current vertical offset in px (`>= 0f` while dragging/dismissing; may briefly dip slightly
     * negative only during the initial bounce-open spring). Read only in draw/layout lambdas. */
    var offset by mutableFloatStateOf(initialOffset)
        private set

    /** True while gliding off-screen after a dismiss release (blocks accidental clicks). */
    var dismissing by mutableStateOf(false)
        private set

    private var animJob: Job? = null

    val isAnimating: Boolean
        get() = animJob?.isActive == true

    private class ExitReached : CancellationException()

    fun cancelAnimation() {
        animJob?.cancel()
        animJob = null
        dismissing = false
    }

    /** Immediately sets [offset] (cancelling any running animation), clamped to `>= 0f`. */
    fun snapTo(px: Float) {
        if (animJob != null) cancelAnimation()
        offset = px.coerceAtLeast(0f)
    }

    /** Moves the sheet synchronously by [deltaPx] along the vertical axis. */
    fun dragBy(deltaPx: Float) {
        if (animJob != null) cancelAnimation()
        offset = (offset + deltaPx).coerceAtLeast(0f)
    }

    /** Runs the bounce-open spring when a sheet opens or is pushed on top of another sheet. */
    fun animatePushOpen(scope: CoroutineScope, spec: AnimationSpec<Float>) {
        cancelAnimation()
        var job: Job? = null
        job = scope.launch(start = CoroutineStart.LAZY) {
            animate(initialValue = offset, targetValue = 0f, animationSpec = spec) { value, _ ->
                if (animJob === job) offset = value
            }
            if (animJob === job) {
                offset = 0f
                animJob = null
            }
        }
        animJob = job
        job.start()
    }

    /** Springs the sheet smoothly back to rest (`0f`) with clamped upward velocity (no bounce). */
    fun animateToOpen(scope: CoroutineScope, initialVelocity: Float = 0f) {
        cancelAnimation()
        val start = offset.coerceAtLeast(0f)
        if (start < 0.5f) {
            offset = 0f
            return
        }
        // Clamp upward velocity for critically damped return so it never overshoots above 0.
        val maxUpwardSpeed = sqrt(SHEET_RETURN_STIFFNESS) * start
        val clampedVelocity = initialVelocity.coerceAtLeast(-maxUpwardSpeed)
        var job: Job? = null
        job = scope.launch(start = CoroutineStart.LAZY) {
            animate(
                initialValue = start,
                targetValue = 0f,
                initialVelocity = clampedVelocity,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = SHEET_RETURN_STIFFNESS,
                    visibilityThreshold = 0.5f,
                ),
            ) { value, _ ->
                if (animJob === job) offset = value.coerceAtLeast(0f)
            }
            if (animJob === job) {
                offset = 0f
                animJob = null
            }
        }
        animJob = job
        job.start()
    }

    /**
     * Glides the sheet smoothly from its current [offset] right off the bottom edge
     * ([targetHeightPx]), carrying the finger's release [initialVelocity] with zero stop/hitch.
     * Aiming slightly past [targetHeightPx] by [extraPx] avoids an asymptotic slowdown at the
     * bottom pixel and finishes immediately once the sheet clears the screen.
     */
    fun animateDismiss(
        scope: CoroutineScope,
        targetHeightPx: Float,
        initialVelocity: Float,
        extraPx: Float,
        onFinished: () -> Unit,
    ) {
        cancelAnimation()
        dismissing = true
        val exitHeight = targetHeightPx.coerceAtLeast(1f)
        val start = offset.coerceAtLeast(0f)
        if (start >= exitHeight) {
            offset = exitHeight
            onFinished()
            return
        }
        val springTarget = exitHeight + extraPx.coerceAtLeast(1f)
        val carryVelocity = initialVelocity.coerceAtLeast(0f)
        var job: Job? = null
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                animate(
                    initialValue = start,
                    targetValue = springTarget,
                    initialVelocity = carryVelocity,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = SHEET_DISMISS_STIFFNESS,
                        visibilityThreshold = 1f,
                    ),
                ) { value, _ ->
                    if (animJob !== job) throw CancellationException()
                    if (value >= exitHeight) {
                        offset = exitHeight
                        throw ExitReached()
                    }
                    offset = value
                }
            } catch (_: ExitReached) {
                // Reached bottom edge cleanly.
            }
            if (animJob === job) {
                offset = exitHeight
                animJob = null
                onFinished()
            }
        }
        animJob = job
        job.start()
    }

    /** Slides a sheet out to [targetHeightPx] when dismissed via Back or scrim tap. */
    fun animatePopOut(
        scope: CoroutineScope,
        targetHeightPx: Float,
        fastOut: Boolean,
        onFinished: () -> Unit,
    ) {
        cancelAnimation()
        dismissing = true
        val exitHeight = targetHeightPx.coerceAtLeast(1f)
        var job: Job? = null
        job = scope.launch(start = CoroutineStart.LAZY) {
            animate(
                initialValue = offset,
                targetValue = exitHeight,
                animationSpec = tween(
                    durationMillis = SHEET_SOFT_EXIT_MS,
                    easing = if (fastOut) FastOutLinearInEasing else FastOutSlowInEasing,
                ),
            ) { value, _ ->
                if (animJob === job) offset = value
            }
            if (animJob === job) {
                offset = exitHeight
                animJob = null
                onFinished()
            }
        }
        animJob = job
        job.start()
    }
}

/** Tracks live release velocity and measured height for Material 3 [SheetState] instances so
 * `confirmValueChange` can apply the exact same [shouldDismissSheet] policy as custom sheets. */
@OptIn(ExperimentalMaterial3Api::class)
object SheetVelocityTracker {
    private data class Metrics(
        var lastVelocityPx: Float = 0f,
        var lastHeightPx: Float = 0f,
        var minDismissDragDp: Float = SheetDismissDragThreshold.value,
        var pointerDown: Boolean = false,
        var lastPointerUpUptimeMs: Long = 0L,
    )

    private val entries = WeakHashMap<SheetState, Metrics>()

    private fun entry(state: SheetState): Metrics = synchronized(entries) {
        entries.getOrPut(state) { Metrics() }
    }

    fun recordVelocity(state: SheetState, velocityPxPerSec: Float) {
        entry(state).lastVelocityPx = velocityPxPerSec
    }

    fun recordHeight(state: SheetState, heightPx: Float) {
        entry(state).lastHeightPx = heightPx
    }

    fun recordMinDismissDrag(state: SheetState, minDismissDragDp: Float) {
        entry(state).minDismissDragDp = minDismissDragDp
    }

    fun recordPointerDown(state: SheetState, down: Boolean) {
        synchronized(entries) {
            val m = entries.getOrPut(state) { Metrics() }
            m.pointerDown = down
            if (!down) m.lastPointerUpUptimeMs = android.os.SystemClock.uptimeMillis()
        }
    }

    fun isPointerDown(state: SheetState): Boolean = synchronized(entries) {
        entries[state]?.pointerDown == true
    }

    /** True while a finger is on the sheet or just lifted (so `confirmValueChange` fired by
     * `AnchoredDraggable`'s release can distinguish a drag from Back/scrim dismissal). */
    fun isDragActiveOrRecent(state: SheetState, windowMs: Long = 180L): Boolean = synchronized(entries) {
        val m = entries[state] ?: return false
        m.pointerDown || (android.os.SystemClock.uptimeMillis() - m.lastPointerUpUptimeMs) < windowMs
    }

    fun lastVelocity(state: SheetState): Float = synchronized(entries) {
        entries[state]?.lastVelocityPx ?: 0f
    }

    fun lastHeight(state: SheetState): Float = synchronized(entries) {
        entries[state]?.lastHeightPx ?: 0f
    }

    fun minDismissDragDp(state: SheetState): Float = synchronized(entries) {
        entries[state]?.minDismissDragDp ?: SheetDismissDragThreshold.value
    }
}

/**
 * Observes a Material 3 [SheetState]'s screen-space offset (`requireOffset()`) across each gesture
 * and records the vertical release velocity on `PointerEventPass.Initial` before `AnchoredDraggable`
 * calls `confirmValueChange` on `Main`.
 */
@OptIn(ExperimentalMaterial3Api::class)
fun Modifier.trackSheetDismissMetrics(sheetState: SheetState): Modifier = this
    .onSizeChanged { SheetVelocityTracker.recordHeight(sheetState, it.height.toFloat()) }
    .pointerInput(sheetState) {
        val tracker = VelocityTracker()
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var dragged = false
            tracker.resetTracking()
            SheetVelocityTracker.recordVelocity(sheetState, 0f)
            try {
                runCatching { sheetState.requireOffset() }.getOrNull()?.let { y ->
                    tracker.addPosition(down.uptimeMillis, Offset(0f, y))
                }
                while (true) {
                    val initial = awaitPointerEvent(PointerEventPass.Initial)
                    val initChange = initial.changes.firstOrNull { it.id == down.id } ?: break
                    if (!dragged && (initChange.position - down.position).getDistance() > slop) {
                        dragged = true
                        SheetVelocityTracker.recordPointerDown(sheetState, true)
                    }
                    if (!initChange.pressed) {
                        if (dragged) {
                            runCatching { sheetState.requireOffset() }.getOrNull()?.let { y ->
                                tracker.addPosition(initChange.uptimeMillis, Offset(0f, y))
                            }
                            SheetVelocityTracker.recordVelocity(sheetState, tracker.calculateVelocity().y)
                        }
                        break
                    }
                    val finalEvent = awaitPointerEvent(PointerEventPass.Final)
                    val finalChange = finalEvent.changes.firstOrNull { it.id == down.id } ?: break
                    runCatching { sheetState.requireOffset() }.getOrNull()?.let { y ->
                        tracker.addPosition(finalChange.uptimeMillis, Offset(0f, y))
                    }
                }
            } finally {
                if (dragged) SheetVelocityTracker.recordPointerDown(sheetState, false)
            }
        }
    }

/**
 * How every sheet opens: a consistent, subtly bouncy spring across every theme (including non-
 * Expressive themes where Material's `MotionScheme.standard().defaultSpatialSpec()` has virtually
 * zero overshoot). It goes a little past where the sheet rests and settles gently; see [fillBelow].
 */
@Composable
fun <T> sheetOpenSpec(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.74f, stiffness = 380f)

/** [sheetOpenSpec], started [delayMillis] later. */
@Composable
fun <T> sheetOpenSpec(delayMillis: Int): FiniteAnimationSpec<T> = DelayedSpec(sheetOpenSpec(), delayMillis)

/**
 * The sheet's colour carried on below its bottom edge, out of sight while it rests there. When
 * the opening bounce lifts a sheet a little past where it rests, this fills the gap that would
 * show under it. Before the sheet's own clip, after its offset (so it moves with it).
 */
fun Modifier.fillBelow(color: Color, depth: Dp = 160.dp): Modifier = drawBehind {
    drawRect(color, topLeft = Offset(0f, size.height - 1f), size = Size(size.width, depth.toPx()))
}

/** [spec] held still for [delayMillis] first: a spring can't be given a delay of its own. The
 * player's sheets wait a moment so their first frame is built before the slide runs. */
private class DelayedSpec<T>(private val spec: FiniteAnimationSpec<T>, private val delayMillis: Int) : FiniteAnimationSpec<T> {
    override fun <V : AnimationVector> vectorize(converter: TwoWayConverter<T, V>): VectorizedFiniteAnimationSpec<V> {
        val inner = spec.vectorize(converter)
        val delay = delayMillis * 1_000_000L
        return object : VectorizedFiniteAnimationSpec<V> {
            override fun getValueFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V =
                if (playTimeNanos < delay) initialValue
                else inner.getValueFromNanos(playTimeNanos - delay, initialValue, targetValue, initialVelocity)

            override fun getVelocityFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V =
                if (playTimeNanos < delay) initialVelocity
                else inner.getVelocityFromNanos(playTimeNanos - delay, initialValue, targetValue, initialVelocity)

            override fun getDurationNanos(initialValue: V, targetValue: V, initialVelocity: V): Long =
                delay + inner.getDurationNanos(initialValue, targetValue, initialVelocity)
        }
    }

    override fun equals(other: Any?) = other is DelayedSpec<*> && other.spec == spec && other.delayMillis == delayMillis
    override fun hashCode() = spec.hashCode() * 31 + delayMillis
}
