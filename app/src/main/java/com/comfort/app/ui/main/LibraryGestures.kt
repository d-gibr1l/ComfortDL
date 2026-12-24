package com.comfort.app.ui.main

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.ln

// The Library grid's pinch: continuous Samsung Gallery-style cross-morph between tile sizes.

/** Continuous two-finger pinch gesture driving a signed progress in `-1f..+1f` (`+1f` = spread to
 * bigger tiles, `-1f` = pinch to smaller tiles). When progress reaches `±1f` and [canStep] allows
 * another level, [onCommitStep] fires immediately and the zoom accumulator resets so the user can
 * smoothly pinch across multiple grid sizes in a single continuous gesture without lifting fingers.
 * When fingers lift, [onRelease] receives the current progress so the caller can spring to `±1f`
 * (commit) or `0f` (cancel). Only two-finger movement is consumed, so one finger still scrolls. */
fun Modifier.pinchSteps(
    enabled: () -> Boolean = { true },
    canStep: (Int) -> Boolean,
    onProgress: (progress: Float, pivotFractionY: Float) -> Unit,
    onCommitStep: (step: Int) -> Unit,
    onRelease: (finalProgress: Float) -> Unit,
    stepRatio: Float = 1.45f,
): Modifier = composed {
    val currentEnabled by rememberUpdatedState(enabled)
    val currentCanStep by rememberUpdatedState(canStep)
    val currentOnProgress by rememberUpdatedState(onProgress)
    val currentOnCommitStep by rememberUpdatedState(onCommitStep)
    val currentOnRelease by rememberUpdatedState(onRelease)
    pointerInput(stepRatio) {
        val logStep = ln(stepRatio.toDouble()).toFloat().coerceAtLeast(0.05f)
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var zoom = 1f
            var hadTwoFingers = false
            var pivotY = 0.5f
            var lastProgress = 0f
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressedCount = event.changes.count { it.pressed }
                if (pressedCount >= 2 && currentEnabled()) {
                    if (!hadTwoFingers) {
                        hadTwoFingers = true
                        zoom = 1f
                        lastProgress = 0f
                        val centroid = event.calculateCentroid(useCurrent = false)
                        if (centroid.y.isFinite() && size.height > 0) {
                            pivotY = (centroid.y / size.height.toFloat()).coerceIn(0.18f, 0.82f)
                        }
                    }
                    val delta = event.calculateZoom()
                    if (delta.isFinite() && delta > 0f) {
                        zoom = (zoom * delta).coerceIn(0.25f, 4f)
                    }
                    event.changes.forEach { it.consume() }

                    val rawProgress = ln(zoom.toDouble()).toFloat() / logStep
                    val dir = if (rawProgress >= 0f) +1 else -1
                    if (currentCanStep(dir)) {
                        if (rawProgress >= 1f) {
                            currentOnCommitStep(+1)
                            zoom = (zoom / stepRatio).coerceAtLeast(1f)
                            lastProgress = (ln(zoom.toDouble()).toFloat() / logStep).coerceIn(0f, 1f)
                            currentOnProgress(lastProgress, pivotY)
                        } else if (rawProgress <= -1f) {
                            currentOnCommitStep(-1)
                            zoom = (zoom * stepRatio).coerceAtMost(1f)
                            lastProgress = (ln(zoom.toDouble()).toFloat() / logStep).coerceIn(-1f, 0f)
                            currentOnProgress(lastProgress, pivotY)
                        } else {
                            lastProgress = rawProgress.coerceIn(-1f, 1f)
                            currentOnProgress(lastProgress, pivotY)
                        }
                    } else {
                        // At min/max boundary: subtle damped resistance instead of moving to another level.
                        lastProgress = (rawProgress * 0.18f).coerceIn(-0.18f, 0.18f)
                        currentOnProgress(lastProgress, pivotY)
                    }
                } else if (hadTwoFingers) {
                    hadTwoFingers = false
                    currentOnRelease(lastProgress)
                    lastProgress = 0f
                    zoom = 1f
                }
                if (event.changes.none { it.pressed }) break
            }
            if (hadTwoFingers) {
                currentOnRelease(lastProgress)
            }
        }
    }
}

/** The grid's three tile sizes: (target row height, minimum tile width, maximum row height), each
 * a fraction of the grid's width. 1 is the default. Spaced so every zoom step genuinely changes
 * tile count and width even for 16:9 hero videos and portrait pairs. */
val LIBRARY_GRID_SIZES = listOf(
    Triple(0.28f, 0.16f, 0.30f),
    Triple(0.46f, 0.24f, 0.48f),
    Triple(0.85f, 0.42f, 0.85f),
)
