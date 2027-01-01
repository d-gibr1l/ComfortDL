package com.comfort.app.ui.main

import androidx.compose.ui.input.pointer.pointerInput
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.pow
import kotlin.math.roundToInt

/** Shared plumbing for every "this screen/overlay goes away on back, revealing the page under it"
 * spot in the app (Download Queue over the current tab, a tab back to Home, a Settings sub-screen
 * back to the root list).
 *
 * The back swipe is Android's own back between screens ("cross-screen"), picked on the phone
 * on 2026-11-29 over J2K's parallax slide (used before), Material's shared axis, its full-screen
 * shrink and a cross-fade:
 *  - while swiping, the page in front shrinks to 90% with rounded corners and follows the finger
 *    (12% of its width early on, up to 25% at the end of a long swipe); the page behind waits at 90%, 20% of a width to the left and
 *    darker, drifting toward its place;
 *  - on release the front page slides off to the right while the page behind grows into place
 *    and brightens, over 300 ms (FastOutSlowIn: a quick flick doesn't leap);
 *  - a cancelled gesture eases everything back.
 * Opening a page, and an on-screen back button, play the full-width parallax slide (see
 * [BackRevealState.animateEnter]). Left and right are for a left-to-right language: in a
 * right-to-left one it all mirrors, as pages there open from the left.
 *
 * Callers apply [Modifier.predictiveBackReveal] to the page in front and
 * [Modifier.predictiveBackBehind] to the page it reveals, and must keep that page composed
 * underneath. While a page is covered and nothing is happening, the page behind is drawn at
 * alpha 0 — it's fully hidden anyway, so this also saves drawing it. */
@Stable
class BackRevealState internal constructor(
    private val scope: CoroutineScope,
    private val onBack: State<() -> Unit>,
) {
    // Fractions of the page width / plain alphas — read only in the draw phase (see modifiers).
    /** 1, or -1 in a right-to-left language: the x values below times this are screen pixels. */
    internal var dir by androidx.compose.runtime.mutableFloatStateOf(1f)

    internal val frontX = Animatable(0f)
    internal val frontAlpha = Animatable(1f)
    internal val behindX = Animatable(-BEHIND_OFFSET)
    internal val behindAlpha = Animatable(0f)
    internal val shadow = Animatable(0f)
    // The page behind darkened as the one in front slides over it (the parallax push).
    internal val behindDim = Animatable(0f)
    // The pages' scale during a back swipe, and how round their corners are (0-1).
    internal val frontScale = Animatable(1f)
    internal val behindScale = Animatable(1f)
    internal val corner = Animatable(0f)
    /** How round the corners are, on screen, at [corner] 1: the screen's own corners (a page the
     * size of the screen looks unchanged), or 32 dp where the phone doesn't say. Set as a gesture
     * starts (rememberBackRevealState). */
    internal var cornerPx by androidx.compose.runtime.mutableFloatStateOf(0f)
    /** Multiplier applied to [screenCornerPx] when a swipe starts (1f for every standard screen;
     * callers that want rounder predictive-back corners can raise it on their own state). */
    internal var cornerScale: Float = 1f
    /** When true, [closeInstead] keeps the front page where the back swipe left it while [closeInto]
     * fades it out in place (matching ComicReaderHost), instead of springing frontX/scale back first. */
    internal var vanishInPlace: Boolean = false
    // The one transition in progress (open, back, a gesture's finish/cancel). Starting another
    // cancels it first, and every transition ends in a consistent state (fully open, fully back or
    // at rest) — so the newest action always wins. This replaced a "finishing" flag: a back
    // gesture that ended while it was set (e.g. started during the Queue's opening animation) was
    // ignored after it had already moved the pages, leaving the Queue frozen ~90% opaque over the
    // page behind (reported live, 2026-09-24).
    private var running: Job? = null

    /** A back swipe, or its finish or cancel, is on. Only then does it darken the app behind its
     * page (BackBackdrop): a swipe whose finish was cut short (another transition taking over) left
     * its page behind shrunk and dimmed, and the whole app's background stayed grey (reported). */
    internal var inBack by androidx.compose.runtime.mutableStateOf(false)
        private set
    // True once a back gesture or back button has committed and is playing its exit animation.
    // Disables this layer's PredictiveBackHandler immediately so a quick second back swipe
    // passes through to the next screen below instead of cancelling this commit and re-dismissing
    // the same page.
    internal var committing by androidx.compose.runtime.mutableStateOf(false)
        private set
    // Which back swipe [inBack] is for: a finish cut short by a new swipe must not end the new one.
    private var backRun = 0

    private fun settleBack(block: suspend CoroutineScope.() -> Unit) = startExclusive(block)

    /** A page is coming in (animateEnter): it takes no taps until it's there. Its back arrow (top
     * left) slid in under a finger still tapping the button that opened it (the Library's Queue
     * button, top right), and the tap sent it straight back (reported). */
    internal var entering = false
        private set

    /** The page behind is showing (a back gesture or its animation): the page in front has to
     * paint its own background over it. Includes [inBack], [frontScale] < 1f, and [behindDim] > 0f
     * so cancelling a gesture never drops the front page's background a frame before its shrink/dim
     * finishes. Read in a draw phase, it redraws as this changes. */
    val revealing: Boolean
        get() = behindAlpha.value > 0f || inBack || frontScale.value < 1f || behindDim.value > 0f

    /** A transition (open, back, a back gesture) is on: the pages aren't at rest. Read from the
     * animated values themselves, so it's right however the transition started or ended. */
    val busy: Boolean
        get() = frontX.isRunning || frontAlpha.isRunning || behindAlpha.isRunning ||
            frontX.value != 0f || frontAlpha.value != 1f

    private fun startExclusive(block: suspend CoroutineScope.() -> Unit) {
        running?.cancel()
        val run = backRun
        // Atomic: one cancelled before it began still runs its end below.
        running = scope.launch(start = kotlinx.coroutines.CoroutineStart.ATOMIC) {
            try {
                coroutineScope { block() }
            } finally {
                // However it ended (done, or cut short by the next), a back swipe it followed is
                // over: the values a swipe moves are put back if they weren't. Not when a newer
                // swipe has begun since.
                if (inBack && run == backRun) {
                    withContext(kotlinx.coroutines.NonCancellable) {
                        if (behindScale.value < 1f || frontScale.value < 1f) {
                            frontScale.snapTo(1f); behindScale.snapTo(1f); behindDim.snapTo(0f); corner.snapTo(0f)
                        }
                    }
                    inBack = false
                }
            }
        }
    }

    /** An on-screen back button: the same transition as releasing a back swipe, from the start.
     * [slide] false: a plain crossfade, no sideways movement (switching tabs). */
    fun animateBack(slide: Boolean = true) {
        committing = true
        startExclusive {
            try {
                if (slide && closeInstead()) return@startExclusive
                if (slide) slideBack() else commit(slide = false)
            } finally {
                committing = false
            }
        }
    }

    /**
     * Another way to close, in place of the slide (the media viewer shrinking back into its
     * thumbnail): asked at each back, it gives the animation to run, or null to slide as usual.
     * Runs from wherever a back swipe left the page, which eases back to rest meanwhile.
     */
    var closeInto: (() -> (suspend () -> Unit)?)? = null

    private suspend fun closeInstead(): Boolean {
        val close = closeInto?.invoke() ?: return false
        if (vanishInPlace) {
            val spec = tween<Float>(200, easing = STANDARD)
            coroutineScope {
                launch { behindX.animateTo(0f, spec) }
                launch { behindScale.animateTo(1f, spec) }
                launch { behindDim.animateTo(0f, spec) }
                launch { shadow.animateTo(0f, spec) }
                close()
            }
            onBack.value()
            toRest()
            return true
        }
        val spec = tween<Float>(CLOSE_INTO_MS, easing = STANDARD)
        coroutineScope {
            launch { frontX.animateTo(0f, spec) }
            launch { frontAlpha.animateTo(1f, spec) }
            launch { frontScale.animateTo(1f, spec) }
            launch { corner.animateTo(0f, spec) }
            launch { behindScale.animateTo(1f, spec) }
            launch { behindDim.animateTo(0f, spec) }
            launch { shadow.animateTo(0f, spec) }
            close()
        }
        onBack.value()
        toRest()
        return true
    }

    /** Opens the page in front — J2K's push, the mirror of its back: the new page comes in from
     * 20% to the right while fading in, and the page behind slides 20% left while fading out, over
     * 200ms. [change] is what makes the new page appear; it runs after the starting values are
     * set, in the same frame, so the page never shows for a frame at rest first.
     * [behindVisible] is false when the page behind is already hidden (switching between two
     * pages that both sit on top of it, e.g. Library to Settings), so only the new page moves.
     * [slide] false: a plain crossfade, no sideways movement (switching tabs). */
    fun animateEnter(behindVisible: Boolean = true, slide: Boolean = true, onFinished: () -> Unit = {}, change: () -> Unit) {
        committing = false
        startExclusive {
            entering = true
            try {
                frontX.snapTo(if (slide) 1f else 0f)
                frontAlpha.snapTo(if (slide) 1f else 0f)
                behindX.snapTo(0f)
                behindAlpha.snapTo(if (behindVisible) 1f else 0f)
                shadow.snapTo(0f)
                change()
                withFrameNanos { }
                if (slide) {
                    // The parallax push: the new page in over the whole width from the right; the
                    // one behind drifts a third of the way left and darkens. No shadow on the
                    // page's edge: it read as a thick border between the two (reported).
                    val spec = tween<Float>(SLIDE_MS, easing = SLIDE_EASING)
                    coroutineScope {
                        launch { frontX.animateTo(0f, spec) }
                        if (behindVisible) {
                            launch { behindX.animateTo(-PARALLAX_X, spec) }
                            launch { behindDim.animateTo(PARALLAX_DIM, spec) }
                        }
                    }
                    // At rest behind the page, hidden, where the back gesture expects it.
                    behindAlpha.snapTo(0f)
                    behindDim.snapTo(0f)
                    shadow.snapTo(0f)
                    behindX.snapTo(-BEHIND_OFFSET)
                } else {
                    val spec = tween<Float>(ENTER_MS, easing = DECELERATE)
                    coroutineScope {
                        launch { frontAlpha.animateTo(1f, spec) }
                        launch { behindAlpha.animateTo(0f, spec) }
                    }
                }
            } finally {
                entering = false
                onFinished()
            }
        }
    }

    internal suspend fun track(progress: Float) {
        // A gesture takes over from whatever was animating (an opening still in progress, say).
        running?.cancel()
        running = null
        if (!inBack) { backRun++; inBack = true }
        // Android's own back between screens (cross-screen, picked on the phone over the parallax
        // slide, Material's shared axis, its full-screen shrink and a cross-fade, 2026-11-29): both
        // pages small with round corners, the one in front following the finger, the one behind
        // waiting at the left, darker.
        val p = progress.coerceIn(0f, 1f)
        frontScale.snapTo(1f - FRONT_SHRINK * p)
        // Round almost at once: the first few percent of the swipe take the corners to the
        // screen's own (they were square at the start and only 24 dp at the end, reported).
        val c = (p / CORNER_RAMP).coerceAtMost(1f)
        corner.snapTo(1f - (1f - c) * (1f - c))
        // 12% of the width early on, as a quick flick sees it, then on to 35% by the end of a long
        // swipe (the extra grows with p³, so a flick moves as it did).
        frontX.snapTo(p * FRONT_DRAG + p * p * p * (FRONT_REACH - FRONT_DRAG))
        behindScale.snapTo(0.9f)
        behindX.snapTo(-BEHIND_OFFSET + 0.08f * p)
        behindAlpha.snapTo(1f)
        behindDim.snapTo(0.3f * (1f - 0.5f * p))
    }

    /** The gesture was completed: always go back, from wherever the pages are now. Runs in this
     * state's own scope, not the gesture handler's — see [cancelGesture]. */
    internal fun finishFromGesture() {
        committing = true
        settleBack {
            try {
                if (!closeInstead()) commit()
            } finally {
                committing = false
            }
        }
    }

    /** The gesture was abandoned: always ease back to rest. This is called from the handler's
     * catch of the gesture's cancellation, i.e. inside a coroutine that's already cancelled —
     * animating there failed instantly and left the pages wherever the finger let go (the Queue
     * stuck half-transparent over Library after a swipe that wasn't completed, reported live
     * twice). So it animates in this state's own scope instead. */
    internal fun cancelGesture() {
        settleBack {
            val spec = tween<Float>(CANCEL_MS, easing = DECELERATE)
            launch { frontX.animateTo(0f, spec) }
            launch { frontAlpha.animateTo(1f, spec) }
            launch { behindX.animateTo(-BEHIND_OFFSET, spec) }
            launch { behindAlpha.animateTo(0f, spec) }
            launch { shadow.animateTo(0f, spec) }
            launch { frontScale.animateTo(1f, spec) }
            launch { behindScale.animateTo(1f, spec) }
            launch { corner.animateTo(0f, spec) }
            launch { behindDim.animateTo(0f, spec) }
        }
    }

    /** A back button: [animateEnter]'s parallax push in reverse — the page off to the right,
     * the one behind coming back from a third of the way left and brightening. */
    private suspend fun slideBack() {
        frontAlpha.snapTo(1f)
        behindX.snapTo(-PARALLAX_X)
        behindAlpha.snapTo(1f)
        behindDim.snapTo(PARALLAX_DIM)
        shadow.snapTo(0f)
        val spec = tween<Float>(SLIDE_MS, easing = SLIDE_EASING)
        coroutineScope {
            launch { frontX.animateTo(1f, spec) }
            launch { behindX.animateTo(0f, spec) }
            launch { behindDim.animateTo(0f, spec) }
        }
        onBack.value()
        frontX.snapTo(0f)
        frontAlpha.snapTo(1f)
        behindX.snapTo(-BEHIND_OFFSET)
        behindAlpha.snapTo(0f)
        behindDim.snapTo(0f)
    }

    private suspend fun commit(slide: Boolean = true) {
        if (slide) {
            // From wherever the gesture left them: the front page off to the right, the one behind
            // growing into place. FastOutSlowIn starts gently, so a quick flick doesn't leap.
            val spec = tween<Float>(COMMIT_MS, easing = STANDARD)
            coroutineScope {
                launch { frontX.animateTo(1.05f, spec) }
                launch { behindX.animateTo(0f, spec) }
                launch { behindScale.animateTo(1f, spec) }
                launch { behindAlpha.animateTo(1f, spec) }
                launch { behindDim.animateTo(0f, spec) }
                launch { corner.animateTo(0f, spec) }
            }
        } else {
            // Switching tabs: a plain crossfade.
            val spec = tween<Float>(FADE_MS, easing = DECELERATE)
            coroutineScope {
                launch { frontAlpha.animateTo(0f, spec) }
                launch { behindAlpha.animateTo(1f, spec) }
            }
        }
        // The state change and the reset below land in the same recomposition, so the page
        // behind (now the visible page) is already back to identity when the front one goes.
        onBack.value()
        toRest()
    }

    private suspend fun toRest() {
        frontX.snapTo(0f); frontAlpha.snapTo(1f); frontScale.snapTo(1f)
        behindX.snapTo(-BEHIND_OFFSET); behindAlpha.snapTo(0f); behindScale.snapTo(1f); behindDim.snapTo(0f)
        shadow.snapTo(0f); corner.snapTo(0f)
    }

    private companion object {
        const val FRONT_DRAG = 0.12f
        // The swipe's progress by which the corners are fully round.
        const val CORNER_RAMP = 0.06f
        // How far a long swipe takes the page in front, and how much it shrinks (to 85%): raised
        // from 25% and 90% (user, 2026-12-01) for a back that follows the finger further.
        const val FRONT_REACH = 0.35f
        const val FRONT_SHRINK = 0.15f
        const val BEHIND_OFFSET = 0.2f
        const val COMMIT_MS = 300
        const val CLOSE_INTO_MS = 300
        const val FADE_MS = 150
        const val CANCEL_MS = 150
        // FastOutSlowIn: eases in, so the first frame isn't a leap.
        val STANDARD = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)
        // LinearOutSlowIn — CrossFadeChangeHandler's own fallback when there's no fling velocity.
        val DECELERATE = CubicBezierEasing(0f, 0f, 0.2f, 1f)
        // Push: CrossFadeChangeHandler's 200ms with the Animator default interpolator
        // (AccelerateDecelerate, approximated as a cubic).
        const val ENTER_FROM_X = 0.2f
        const val ENTER_MS = 200
        // The full-width slide (opening a page, a back button): Material's standard curve. The
        // emphasized one did most of the distance in the first few frames: it read as a snap.
        const val SLIDE_MS = 400
        val SLIDE_EASING = CubicBezierEasing(0.2f, 0f, 0f, 1f)
        // How far the page behind drifts, and how dark it gets, as one slides over it.
        const val PARALLAX_X = 0.3f
        // Light: darker, it read as a heavy grey over a light theme.
        const val PARALLAX_DIM = 0.2f
        val ACCELERATE_DECELERATE = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)
    }
}

/** Every back state on screen, so the window's root can go dark behind a shrunk page
 * ([backdropShowing]): the pages don't reach under the navigation bar, where the root's own
 * light background showed as a strip. */
object BackBackdrop {
    internal val states = androidx.compose.runtime.mutableStateListOf<BackRevealState>()

    /** The active shrinking back-swipe state, if any (read in a draw phase). */
    internal val activeState: BackRevealState?
        get() = states.firstOrNull { it.inBack && it.behindScale.value < 1f }

    /** How dark the page behind a back swipe is while it's shrunk, 0 when none is (read in a
     * draw phase, it redraws as that changes): the root around it is darkened as much, so it's the
     * page's colour. */
    val dim: Float
        get() = activeState?.behindDim?.value ?: 0f
}

@Composable
fun rememberBackRevealState(enabled: Boolean, onBack: () -> Unit): BackRevealState {
    val scope = rememberCoroutineScope()
    val currentOnBack = rememberUpdatedState(onBack)
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val state = remember { BackRevealState(scope, currentOnBack) }.also { it.dir = if (rtl) -1f else 1f }
    androidx.compose.runtime.DisposableEffect(state) {
        BackBackdrop.states += state
        onDispose { BackBackdrop.states -= state }
    }
    val view = androidx.compose.ui.platform.LocalView.current
    PredictiveBackHandler(enabled = enabled && !state.committing) { gestureProgress ->
        state.cornerPx = screenCornerPx(view) * state.cornerScale
        try {
            gestureProgress.collect { backEvent -> state.track(backEvent.progress) }
            // Gesture completed (finger lifted past the commit threshold).
            state.finishFromGesture()
        } catch (e: CancellationException) {
            state.cancelGesture()
        }
    }
    return state
}

/** The screen's corner radius in pixels (the phone's rounded display), or 32 dp where it's unknown. */
private fun screenCornerPx(view: android.view.View): Float {
    val px = if (android.os.Build.VERSION.SDK_INT >= 31) {
        view.rootWindowInsets?.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT)?.radius ?: 0
    } else 0
    return if (px > 0) px.toFloat() else 32f * view.resources.displayMetrics.density
}

/** The page in front: slides right and fades, with J2K's soft shadow along its left edge (drawn
 * just outside its bounds, inside its own layer so it moves and fades with it). */
fun Modifier.predictiveBackReveal(state: BackRevealState): Modifier = this
    // Taps on the page while it's still coming in go nowhere (BackRevealState.entering).
    .pointerInput(state) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                if (state.entering) event.changes.forEach { it.consume() }
            }
        }
    }
    .graphicsLayer {
        translationX = state.frontX.value * size.width * state.dir
        alpha = state.frontAlpha.value
        scaleX = state.frontScale.value
        scaleY = state.frontScale.value
        val r = state.corner.value
        if (r > 0f) {
            // In the layer's own (unscaled) size: divided by the scale, it's [cornerPx] on screen.
            shape = androidx.compose.foundation.shape.RoundedCornerShape(state.cornerPx * r / state.frontScale.value)
            clip = true
        }
    }
    .drawBehind {
        val s = state.shadow.value
        if (s > 0f) {
            val width = 16.dp.toPx()
            val shadow = listOf(Color.Transparent, Color.Black.copy(alpha = 0.33f * s))
            if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) {
                // Along the right edge instead, darkest at the page.
                drawRect(
                    brush = Brush.horizontalGradient(shadow.reversed(), startX = size.width, endX = size.width + width),
                    topLeft = Offset(size.width, 0f),
                    size = Size(width, size.height),
                )
            } else {
                drawRect(
                    brush = Brush.horizontalGradient(shadow, startX = -width, endX = 0f),
                    topLeft = Offset(-width, 0f),
                    size = Size(width, size.height),
                )
            }
        }
    }

/** The page revealed underneath, while [active] (a page is actually on top of it): trails the
 * front page from the left and fades in as it goes. Inactive, it's left untouched — it's then
 * simply the visible page. */
fun Modifier.predictiveBackBehind(state: BackRevealState, active: Boolean): Modifier = composed {
    val backdrop = androidx.compose.material3.MaterialTheme.colorScheme.background
    if (!active) {
        Modifier
    } else {
        // Around the page while it's shrunk: the page's own colour (the background, darkened as
        // the page is), opaque, so whatever is under it (a layer's own background, the window's)
        // doesn't show as a lighter frame. BackBackdrop does the same below the navigation bar.
        Modifier.drawBehind {
            val scale = state.behindScale.value
            if (scale < 1f) {
                // The background under all of it (a page that draws none, Home's, shows it
                // through, dimmed once by the page's own dim below), and the dim only around the
                // shrunk page: under it too, it was dimmed twice and looked darker than around it.
                drawRect(backdrop)
                val dim = state.behindDim.value
                if (dim > 0f) {
                    val w = size.width * scale
                    val h = size.height * scale
                    val left = (size.width - w) / 2f + state.behindX.value * size.width * state.dir
                    val top = (size.height - h) / 2f
                    val r = state.cornerPx * state.corner.value.coerceAtLeast(0.5f)
                    val around = androidx.compose.ui.graphics.Path().apply {
                        fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
                        addRect(androidx.compose.ui.geometry.Rect(Offset.Zero, size))
                        addRoundRect(androidx.compose.ui.geometry.RoundRect(left, top, left + w, top + h, androidx.compose.ui.geometry.CornerRadius(r)))
                    }
                    drawPath(around, Color.Black.copy(alpha = dim))
                }
            }
        }.graphicsLayer {
            translationX = state.behindX.value * size.width * state.dir
            alpha = state.behindAlpha.value
            scaleX = state.behindScale.value
            scaleY = state.behindScale.value
            if (state.behindScale.value < 1f) {
                shape = androidx.compose.foundation.shape.RoundedCornerShape(state.cornerPx * state.corner.value.coerceAtLeast(0.5f) / state.behindScale.value)
                clip = true
            }
        }.drawWithContent {
            drawContent()
            val dim = state.behindDim.value
            if (dim > 0f) drawRect(Color.Black.copy(alpha = dim))
        }
    }
}
