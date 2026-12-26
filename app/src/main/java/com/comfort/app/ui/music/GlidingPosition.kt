package com.comfort.app.ui.music

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first

private const val GLIDE_MS = 900f
// Held at the old place a moment first: run at once, the glide was over behind the player's
// slide in (or the app's splash) before it could be seen.
internal const val GLIDE_DELAY_MS = 280L
private val GlideEasing = CubicBezierEasing(0.3f, 0f, 0.15f, 1f)

// When the app last came on screen (MainActivity.onStart): opened, or back from outside it.
@Volatile private var appStartedAt = 0L

internal fun markAppStarted() {
    appStartedAt = android.os.SystemClock.uptimeMillis()
}

// A player starting within this of the app coming on screen came with it (the app reopened with
// it showing, or back to it from outside); later, it was opened from inside the app.
private const val CAME_WITH_APP_MS = 1500L

/** Whether what's being composed now came up with the app (opened, or back from outside it). */
internal fun cameWithApp() = android.os.SystemClock.uptimeMillis() - appStartedAt < CAME_WITH_APP_MS

/** The playing position a player shows, from [live] (ms): the same as it, except when you come
 * back to the app — from outside it, or reopening it — when it glides there from where it was
 * instead of jumping. Not when a player is opened from inside the app: it's simply there (asked
 * for). The progress bar reads this; the lyrics don't (they ran through every line on the way,
 * a blur of lines): they follow the real position, and settle on its line (LyricsView). */
@Composable
internal fun rememberGlidingPosition(live: () -> Long): State<Long> {
    // Opened from inside the app: at the song's place from the start. Come up with the app (it
    // was reopened): from the start, gliding to it.
    val shown = remember {
        val withApp = cameWithApp()
        mutableLongStateOf(if (withApp) 0L else live())
    }
    // Bumped on each ON_START: the first one comes as the observer is added (the player opening).
    var glides by remember { mutableIntStateOf(0) }
    val away = remember { mutableStateOf(false) }
    // Blocks the old snapshotFlow collector from snapping `shown` to a fresh ON_START position
    // update (e.g. from repeatOnLifecycle) before LaunchedEffect(glides) restarts and glides.
    val pendingGlide = remember { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    away.value = false
                    // Only coming back to the app (the first ON_START also comes as the observer
                    // is added: the player opening, which glides only if the app just came up).
                    if (cameWithApp()) {
                        pendingGlide.value = true
                        glides++
                    } else {
                        pendingGlide.value = false
                    }
                }
                // Kept where it was while the app is away: what's drawn freezes then, and the glide
                // on coming back starts from it (followed on, it had already jumped by then).
                Lifecycle.Event.ON_STOP -> away.value = true
                else -> {}
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(glides) {
        if (glides > 0) {
            // From what was last drawn (frozen while the app was away) to the live position, which
            // keeps moving meanwhile: read every frame, so the glide ends right on it.
            val from = shown.longValue
            kotlinx.coroutines.delay(GLIDE_DELAY_MS)
            val start = withFrameNanos { it }
            while (!away.value) {
                val t = ((withFrameNanos { it } - start) / 1_000_000f / GLIDE_MS).coerceAtMost(1f)
                val to = live()
                shown.longValue = from + ((to - from) * GlideEasing.transform(t)).toLong()
                if (t >= 1f) break
            }
            pendingGlide.value = false
        }
        snapshotFlow { if (away.value || pendingGlide.value) null else live() }.collect { pos ->
            if (pos != null) shown.longValue = pos
        }
    }
    return shown
}

/**
 * A 0..1 progress fraction that smoothly glides to [target] when returning to the app (or
 * reopening it while background work is already in progress), instead of snapping straight there.
 *
 * While in the foreground between glides, live updates ease linearly over [liveSmoothMs] so
 * progress bars move continuously between ticks; reading `.value` inside a `progress = { ... }`
 * lambda avoids recomposing the enclosing card on every animation frame.
 */
@Composable
internal fun rememberGlidingFraction(
    target: Float,
    key: Any? = Unit,
    liveSmoothMs: Int = 300,
): State<Float> {
    val clamped = target.coerceIn(0f, 1f)
    val latestTarget = remember(key) { mutableFloatStateOf(clamped) }
    latestTarget.floatValue = clamped

    val shown = remember(key) {
        mutableFloatStateOf(if (cameWithApp()) 0f else clamped)
    }
    var glides by remember(key) { mutableIntStateOf(0) }
    val away = remember(key) { mutableStateOf(false) }
    val pendingGlide = remember(key) { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, key) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    away.value = false
                    if (cameWithApp()) {
                        pendingGlide.value = true
                        glides++
                    } else {
                        pendingGlide.value = false
                    }
                }
                Lifecycle.Event.ON_STOP -> away.value = true
                else -> {}
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(key, glides) {
        if (glides > 0) {
            val from = shown.floatValue
            kotlinx.coroutines.delay(GLIDE_DELAY_MS)
            if (!away.value && kotlin.math.abs(latestTarget.floatValue - from) >= 0.001f) {
                val start = withFrameNanos { it }
                while (!away.value) {
                    val t = ((withFrameNanos { it } - start) / 1_000_000f / GLIDE_MS).coerceAtMost(1f)
                    val to = latestTarget.floatValue
                    shown.floatValue = from + (to - from) * GlideEasing.transform(t)
                    if (t >= 1f) break
                }
            }
            pendingGlide.value = false
        }
        if (liveSmoothMs <= 0) {
            snapshotFlow { if (away.value || pendingGlide.value) null else latestTarget.floatValue }.collect { next ->
                if (next != null) shown.floatValue = next
            }
        } else {
            val anim = Animatable(shown.floatValue)
            snapshotFlow { if (away.value || pendingGlide.value) null else latestTarget.floatValue }.collectLatest { next ->
                if (next == null) return@collectLatest
                if (kotlin.math.abs(next - shown.floatValue) < 0.0005f) {
                    shown.floatValue = next
                    anim.snapTo(next)
                    return@collectLatest
                }
                anim.snapTo(shown.floatValue)
                anim.animateTo(
                    targetValue = next,
                    animationSpec = tween(durationMillis = liveSmoothMs, easing = LinearEasing),
                ) {
                    if (!away.value && !pendingGlide.value) shown.floatValue = value
                }
            }
        }
    }
    return shown
}

/**
 * Mirrors [live] ([com.comfort.app.music.MusicState]) while the app is on screen, but freezes the
 * displayed song and play/pause state on `ON_STOP` so returning to the app after the track changed
 * (or paused/resumed) in the background holds the last seen thumbnail/title briefly for
 * [GLIDE_DELAY_MS] and then plays the normal slide/crossfade/scale catch-up instead of having
 * already snapped while off-screen.
 */
@Composable
internal fun rememberReturnMusicState(
    live: com.comfort.app.music.MusicState,
    enabled: Boolean = true,
): com.comfort.app.music.MusicState {
    val latestLive = remember { mutableStateOf(live) }
    latestLive.value = live
    val latestEnabled = remember { mutableStateOf(enabled) }
    latestEnabled.value = enabled

    var held by remember { mutableStateOf<com.comfort.app.music.MusicState?>(null) }
    var returns by remember { mutableIntStateOf(0) }
    val away = remember { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current

    if (!enabled && held != null) {
        held = null
    }

    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    away.value = true
                    if (latestEnabled.value && latestLive.value.song != null) {
                        held = latestLive.value
                    }
                }
                Lifecycle.Event.ON_START -> {
                    away.value = false
                    val frozen = held
                    if (frozen != null && latestEnabled.value && cameWithApp()) {
                        val current = latestLive.value
                        val changed = current.song != null &&
                            (current.playId != frozen.playId || current.isPlaying != frozen.isPlaying)
                        if (changed) {
                            returns++
                        } else {
                            held = null
                        }
                    } else {
                        held = null
                    }
                }
                else -> {}
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(returns) {
        if (returns <= 0) return@LaunchedEffect
        val targetPlayId = latestLive.value.playId
        val targetPlaying = latestLive.value.isPlaying
        // Hold the frozen thumbnail/title just long enough for the app-open animation to finish,
        // matching the seekbar's GLIDE_DELAY_MS — unless the user interacts right away.
        kotlinx.coroutines.withTimeoutOrNull(GLIDE_DELAY_MS) {
            snapshotFlow {
                away.value ||
                    !latestEnabled.value ||
                    latestLive.value.song == null ||
                    latestLive.value.playId != targetPlayId ||
                    latestLive.value.isPlaying != targetPlaying
            }.first { it }
        }
        if (!away.value) {
            held = null
        }
    }

    val frozen = held
    if (!enabled || frozen == null || live.song == null) return live
    return frozen
}
