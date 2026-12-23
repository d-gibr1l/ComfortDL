/*

// Pinch, double-tap and drag zoom for the viewer's pages.
 * Ported from Photon Gallery (https://github.com/Bn5prS/Photon_Gallery), GPL-3.0, like Comfort.
 * Adapted for Comfort: package, imports and the pieces Photon's app provides that Comfort doesn't
 * (see the notes where they were changed).
 */
package com.comfort.app.ui.viewer


import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures


import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.composed
import kotlinx.coroutines.launch

/** The viewer's zoom: pinch, double-tap and pan (with a fling) a page's [scale] and offsets, for a
 * photo and a video alike. Before the page's graphicsLayer, so the pointer events arrive in layout
 * space (see the photo's note). A single tap is [onTap]; [onScaleChange] hears the scale when the
 * page goes in or out of being zoomed (the pager and swipe-to-dismiss are off while zoomed). */
internal fun Modifier.viewerZoom(
    scale: androidx.compose.runtime.MutableFloatState,
    offsetX: androidx.compose.runtime.MutableFloatState,
    offsetY: androidx.compose.runtime.MutableFloatState,
    animJob: androidx.compose.runtime.MutableState<kotlinx.coroutines.Job?>,
    scope: kotlinx.coroutines.CoroutineScope,
    currentScale: () -> Float,
    onScaleChange: (Float) -> Unit,
    onZoomIn: () -> Unit,
    onTap: () -> Unit,
    // A video page's sides (VideoSideControls): a double-tap or a hold on the left or right third
    // goes there instead of zooming, while not zoomed in. Null on a photo.
    side: VideoSideControls? = null,
    // True while a tap can only mean one thing (the info sheet's open: a tap closes it): [onTap]
    // runs as the finger lifts, without waiting out the double-tap window first, and a second
    // tap close behind doesn't zoom.
    tapAtOnce: () -> Boolean = { false },
    // Width / height of the fitted photo or video, when known: double-tapping the empty black
    // letterbox/pillarbox bars outside the media won't zoom in.
    mediaAspectRatio: () -> Float? = { null },
): Modifier = composed {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    this
    .pointerInput(side) {
        if (side == null) return@pointerInput
        val lockThresholdPx = 56.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var anchorY = Float.NaN
            var lockedDuringGesture = false
            while (true) {
                val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                if (side.holding) {
                    if (anchorY.isNaN()) anchorY = change.position.y
                    val dy = change.position.y - anchorY
                    // Consume drags while holding speed so dragging down to lock never triggers
                    // the viewer's swipe-to-dismiss gesture.
                    change.consume()
                    if (!lockedDuringGesture && dy >= lockThresholdPx) {
                        lockedDuringGesture = true
                        side.speedLocked = true
                    }
                }
            }
        }
    }
    .pointerInput(side) {
        // -1 left third, 1 right third, 0 the middle.
        fun sideOf(x: Float) = when {
            x < size.width / 3f -> -1
            x > size.width * 2f / 3f -> 1
            else -> 0
        }
        var held = false
        var tappedEarly = false
        detectTapGestures(
            onTap = {
                if (tappedEarly) tappedEarly = false else onTap()
            },
            onPress = {
                if (tryAwaitRelease() && !held && tapAtOnce()) {
                    tappedEarly = true
                    onTap()
                }
                if (held) {
                    held = false
                    side?.holding = false
                    if (side?.speedLocked != true) {
                        side?.hold?.invoke(false)
                    }
                }
            },
            onLongPress = if (side == null) null else { position ->
                // Not with the info card up (tapAtOnce): a press on the video there is to close
                // it, and holding sped the video up behind the card.
                if (scale.floatValue <= 1f && sideOf(position.x) != 0 && !tapAtOnce()) {
                    // Holding a side again while speed is locked releases the lock on lift
                    // (unless dragged down again to re-lock).
                    side.speedLocked = false
                    held = true
                    side.holding = true
                    side.hold(true)
                }
            },
            onDoubleTap = { centroid ->
                if (tappedEarly) {
                    tappedEarly = false
                    return@detectTapGestures
                }
                val tapped = sideOf(centroid.x)
                if (side != null && tapped != 0 && scale.floatValue <= 1f) {
                    side.skip(tapped, VideoSettings.skipSeconds.value)
                    return@detectTapGestures
                }
                val composableW = size.width.toFloat()
                val composableH = size.height.toFloat()
                if (scale.floatValue <= 1f && !isInsideFittedMedia(centroid, composableW, composableH, mediaAspectRatio())) {
                    return@detectTapGestures
                }
                animJob.value?.cancel()
                animJob.value = scope.launch {
                    if (scale.floatValue > 1f) {
                        // Zoom out to fit
                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.GestureThresholdActivate)
                        onScaleChange(1f)
                        launch { androidx.compose.animation.core.animate(scale.floatValue, 1f, animationSpec = MotionTokens.gentleSpring()) { v, _ -> scale.floatValue = v } }
                        launch { androidx.compose.animation.core.animate(offsetX.floatValue, 0f, animationSpec = MotionTokens.gentleSpring()) { v, _ -> offsetX.floatValue = v } }
                        launch { androidx.compose.animation.core.animate(offsetY.floatValue, 0f, animationSpec = MotionTokens.gentleSpring()) { v, _ -> offsetY.floatValue = v } }
                    } else {
                        // Zoom in to tapped point
                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
                        val targetScale = 3.5f
                        onScaleChange(targetScale)
                        val targetX = -(centroid.x - composableW / 2f) * (targetScale - 1)
                        val targetY = -(centroid.y - composableH / 2f) * (targetScale - 1)
                        val (maxX, maxY) = fittedMediaPanBounds(composableW, composableH, mediaAspectRatio(), targetScale)
                        launch { androidx.compose.animation.core.animate(scale.floatValue, targetScale, animationSpec = MotionTokens.gentleSpring()) { v, _ -> scale.floatValue = v } }
                        launch { androidx.compose.animation.core.animate(offsetX.floatValue, targetX.coerceIn(-maxX, maxX), animationSpec = MotionTokens.gentleSpring()) { v, _ -> offsetX.floatValue = v } }
                        launch { androidx.compose.animation.core.animate(offsetY.floatValue, targetY.coerceIn(-maxY, maxY), animationSpec = MotionTokens.gentleSpring()) { v, _ -> offsetY.floatValue = v } }
                    }
                }
            }
        )
    }
    .pointerInput(Unit) {
        // Unified gesture handler: pinch-zoom, pan
        awaitEachGesture {
            val firstDown = awaitFirstDown(requireUnconsumed = false)
            val downTime = System.currentTimeMillis()
            val downPosition = firstDown.position

            var shouldStartZoomPan = scale.floatValue > 1f
            if (!shouldStartZoomPan) {
                // Wait to see if a second finger is placed down (pinch-to-zoom)
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.changes.any { it.isConsumed }) break
                    if (event.changes.size > 1) {
                        shouldStartZoomPan = true
                        break
                    }
                    if (!event.changes.any { it.pressed }) break
                }
            }

            if (shouldStartZoomPan) {
                var accumulatedZoom = 1f
                var accumulatedPan = Offset.Zero
                var pastTouchSlop = false
                val touchSlop = viewConfiguration.touchSlop
                val composableW = size.width.toFloat()
                val composableH = size.height.toFloat()
                val velocityTracker = VelocityTracker()
                var maxPointerCount = 0

                while (true) {
                    val event = awaitPointerEvent()
                    if (event.changes.any { it.isConsumed }) break

                    val pressedCount = event.changes.count { it.pressed }
                    maxPointerCount = maxOf(maxPointerCount, pressedCount)

                    if (pressedCount == 1) {
                        event.changes.firstOrNull { it.pressed }
                            ?.let { velocityTracker.addPointerInputChange(it) }
                    }

                    val zoomChange = event.calculateZoom()
                    val panChange = event.calculatePan()

                    if (!pastTouchSlop) {
                        accumulatedZoom *= zoomChange
                        accumulatedPan += panChange
                        val centroidSize = event.calculateCentroidSize(useCurrent = false)
                        val zoomMotion = kotlin.math.abs(1 - accumulatedZoom) * centroidSize
                        val panMotion = accumulatedPan.getDistance()
                        if (zoomMotion > touchSlop || panMotion > touchSlop) {
                            pastTouchSlop = true
                        }
                    }

                    if (pastTouchSlop && scale.floatValue <= 1.05f && maxPointerCount == 1) {
                        break
                    }

                    if (pastTouchSlop && (zoomChange != 1f || panChange != Offset.Zero)) {
                        val centroid = event.calculateCentroid(useCurrent = false)
                        animJob.value?.cancel()
                        val prevScale = scale.floatValue
                        val newScale = (prevScale * zoomChange).coerceIn(1f, 20f)
                        if ((prevScale > 1.01f && newScale <= 1.001f) || (prevScale < 19.9f && newScale >= 19.99f)) {
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
                        }

                        if (newScale > 1.05f && currentScale() <= 1.05f) {
                            onScaleChange(newScale)
                        } else if (newScale <= 1.05f && currentScale() > 1.05f) {
                            onScaleChange(newScale)
                        }

                        val (maxX, maxY) = fittedMediaPanBounds(composableW, composableH, mediaAspectRatio(), newScale)

                        val focalX = centroid.x - composableW / 2f
                        val focalY = centroid.y - composableH / 2f
                        val effectiveZoom = newScale / scale.floatValue
                        var newOffsetX = (offsetX.floatValue - focalX) * effectiveZoom + focalX + panChange.x
                        var newOffsetY = (offsetY.floatValue - focalY) * effectiveZoom + focalY + panChange.y

                        newOffsetX = newOffsetX.coerceIn(-maxX, maxX)
                        newOffsetY = newOffsetY.coerceIn(-maxY, maxY)

                        scale.floatValue = newScale
                        offsetX.floatValue = newOffsetX
                        offsetY.floatValue = newOffsetY

                        if (newScale > 1f) {
                            val hittingLeft = newOffsetX >= maxX && panChange.x > 0
                            val hittingRight = newOffsetX <= -maxX && panChange.x < 0
                            if (!hittingLeft && !hittingRight) {
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        }
                    }

                    if (!event.changes.any { it.pressed }) break
                }

                // The controls hide once the fingers are up, not during the pinch: hiding them
                // there (the system bars, the backdrop, the controls all animating at once) made
                // the pinch stutter.
                if (scale.floatValue > 1.02f) onZoomIn()

                if (pastTouchSlop && scale.floatValue > 1.05f && maxPointerCount == 1) {
                    val velocity = velocityTracker.calculateVelocity()
                    val (currentMaxX, currentMaxY) = fittedMediaPanBounds(composableW, composableH, mediaAspectRatio(), scale.floatValue)
                    val flingFactor = 0.4f
                    val targetFlingX = (offsetX.floatValue + velocity.x * flingFactor)
                        .coerceIn(-currentMaxX, currentMaxX)
                    val targetFlingY = (offsetY.floatValue + velocity.y * flingFactor)
                        .coerceIn(-currentMaxY, currentMaxY)
                    animJob.value?.cancel()
                    animJob.value = scope.launch {
                        launch {
                            androidx.compose.animation.core.animate(
                                initialValue = offsetX.floatValue,
                                targetValue = targetFlingX,
                                initialVelocity = velocity.x,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessVeryLow
                                )
                            ) { v, _ -> offsetX.floatValue = v }
                        }
                        launch {
                            androidx.compose.animation.core.animate(
                                initialValue = offsetY.floatValue,
                                targetValue = targetFlingY,
                                initialVelocity = velocity.y,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessVeryLow
                                )
                            ) { v, _ -> offsetY.floatValue = v }
                        }
                    }
                }
            }
        }
    }
}

/** Fitted (ContentScale.Fit) width and height of media with [mediaAspectRatio] (width / height)
 * inside a [containerW] × [containerH] viewport. Falls back to the full container when unknown. */
internal fun fittedMediaSize(
    containerW: Float,
    containerH: Float,
    mediaAspectRatio: Float?,
): Pair<Float, Float> {
    if (mediaAspectRatio == null || !mediaAspectRatio.isFinite() || mediaAspectRatio <= 0f) {
        return containerW to containerH
    }
    if (containerW <= 0f || containerH <= 0f) return containerW to containerH
    val containerAspect = containerW / containerH
    return if (mediaAspectRatio > containerAspect) {
        containerW to (containerW / mediaAspectRatio)
    } else {
        (containerH * mediaAspectRatio) to containerH
    }
}

/** Maximum horizontal and vertical pan offsets at [scale] so the zoomed media stays centered on
 * any axis where it is still smaller than the viewport and stops strictly at its own edges once
 * larger — preventing empty black letterbox/pillarbox space from being dragged across the screen. */
internal fun fittedMediaPanBounds(
    containerW: Float,
    containerH: Float,
    mediaAspectRatio: Float?,
    scale: Float,
): Pair<Float, Float> {
    val (mediaW, mediaH) = fittedMediaSize(containerW, containerH, mediaAspectRatio)
    val maxX = ((mediaW * scale - containerW) / 2f).coerceAtLeast(0f)
    val maxY = ((mediaH * scale - containerH) / 2f).coerceAtLeast(0f)
    return maxX to maxY
}

/** Whether [point] lies inside the centered [ContentScale.Fit] media rectangle of aspect ratio
 * [mediaAspectRatio] (width / height) inside a [containerW] × [containerH] viewport. Returns true
 * when the aspect ratio isn't known yet so double-tap zoom still works while loading. */
internal fun isInsideFittedMedia(
    point: Offset,
    containerW: Float,
    containerH: Float,
    mediaAspectRatio: Float?,
): Boolean {
    if (mediaAspectRatio == null || !mediaAspectRatio.isFinite() || mediaAspectRatio <= 0f) return true
    if (containerW <= 0f || containerH <= 0f) return true
    val (mediaW, mediaH) = fittedMediaSize(containerW, containerH, mediaAspectRatio)
    val left = (containerW - mediaW) / 2f
    val top = (containerH - mediaH) / 2f
    return point.x in left..(left + mediaW) && point.y in top..(top + mediaH)
}
