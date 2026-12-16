package com.comfort.app.theme

import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * How every sheet opens: the spring a Material bottom sheet opens with (the theme's default
 * spatial motion), so the app's own sheets — the viewer's ⓘ details, the share screen's, the
 * download sheet's panels, the player's — come up with the same small bounce as the others
 * (asked for). It goes a little past where the sheet rests and settles back; see [fillBelow].
 */
@Composable
fun <T> sheetOpenSpec(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.defaultSpatialSpec()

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
