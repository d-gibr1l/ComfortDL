package com.comfort.app.ui.main

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

// The Library grid's pinch: change tile size.

/** Pinch: one [onStep] per gesture, +1 for spreading the fingers past [threshold] (bigger tiles),
 * -1 for pinching in. Reports a live damped [onPreviewScale] (`scale`, vertical `pivotFraction`)
 * while two fingers are moving so the grid responds immediately under the fingers instead of
 * snapping abruptly, and [onPinchEnd] when fingers lift so the caller can spring back to 1f.
 * Only two-finger movement is consumed, so one finger still scrolls. */
fun Modifier.pinchSteps(
    onStep: (Int) -> Unit,
    canStep: (Int) -> Boolean = { true },
    onPreviewScale: (scale: Float, pivotFractionY: Float) -> Unit = { _, _ -> },
    onPinchEnd: () -> Unit = {},
    threshold: Float = 1.20f,
): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var zoom = 1f
        var stepped = false
        var hadTwoFingers = false
        var pivotY = 0.5f
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pressedCount = event.changes.count { it.pressed }
            if (pressedCount >= 2) {
                if (!hadTwoFingers) {
                    hadTwoFingers = true
                    val centroid = event.calculateCentroid(useCurrent = false)
                    if (centroid.y.isFinite() && size.height > 0) {
                        pivotY = (centroid.y / size.height.toFloat()).coerceIn(0.15f, 0.85f)
                    }
                }
                zoom *= event.calculateZoom()
                event.changes.forEach { it.consume() }
                if (!stepped) {
                    val dir = if (zoom >= 1f) +1 else -1
                    val maxStretch = if (canStep(dir)) 0.12f else 0.04f
                    val progress = ((zoom - 1f) / (threshold - 1f)).coerceIn(-1f, 1f)
                    onPreviewScale(1f + progress * maxStretch, pivotY)
                    if (zoom >= threshold) {
                        stepped = true
                        onStep(+1)
                    } else if (zoom <= 1f / threshold) {
                        stepped = true
                        onStep(-1)
                    }
                }
            } else if (hadTwoFingers) {
                hadTwoFingers = false
                if (!stepped) onPinchEnd()
            }
            if (event.changes.none { it.pressed }) break
        }
        if (hadTwoFingers && !stepped) onPinchEnd()
    }
}

/** The grid's three tile sizes: (target row height, minimum tile width, maximum row height), each
 * a fraction of the grid's width. 1 is the default. */
val LIBRARY_GRID_SIZES = listOf(
    Triple(0.4f, 0.2f, 0.42f),
    Triple(0.62f, 0.3f, 0.6f),
    Triple(0.95f, 0.45f, 0.9f),
)
