package com.comfort.app.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

val Shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

val PillShape = RoundedCornerShape(50)

/** [base]'s corners on a short card, rounding less as the card gets taller: past [fullUntil] the
 * radius shrinks in proportion, down to [floor]. A long card with the theme's 32dp corners read as
 * a bubble (a settings section several engines tall). */
fun tallCardShape(
    base: androidx.compose.foundation.shape.CornerBasedShape,
    floor: androidx.compose.ui.unit.Dp = 20.dp,
    fullUntil: androidx.compose.ui.unit.Dp = 120.dp,
): androidx.compose.ui.graphics.Shape = object : androidx.compose.ui.graphics.Shape {
    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: androidx.compose.ui.unit.Density,
    ): androidx.compose.ui.graphics.Outline {
        val full = base.topStart.toPx(size, density)
        val scaled = full * (with(density) { fullUntil.toPx() } / size.height).coerceAtMost(1f)
        val radius = scaled.coerceAtLeast(minOf(full, with(density) { floor.toPx() }))
        return androidx.compose.ui.graphics.Outline.Rounded(
            androidx.compose.ui.geometry.RoundRect(
                androidx.compose.ui.geometry.Rect(androidx.compose.ui.geometry.Offset.Zero, size),
                androidx.compose.ui.geometry.CornerRadius(radius),
            ),
        )
    }
}

// Used only when AppTheme.EXPRESSIVE is the active theme (see Theme.kt's GalleryDLTheme) — M3
// Expressive pushes corners noticeably larger than the app's default scale: medium/large cover
// the spec's "32dp cards", extraLarge covers "about 40dp dialogs and sheets" (both AlertDialog
// and ModalBottomSheet read shapes.extraLarge by default).
val ExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(20.dp),
    medium = RoundedCornerShape(32.dp),
    large = RoundedCornerShape(32.dp),
    extraLarge = RoundedCornerShape(40.dp),
)

/** A pill whose round ends flow into its long sides (iOS's "continuous" capsule): from each side, the
 * curve bends gradually (its curvature rising from zero, a clothoid) over 30° before turning into
 * the half-height circle, and eases out again the same way. A plain pill's ends meet the sides
 * with a sudden change of curvature, which shows as a faint kink. Not meant as a clip: a clip to a
 * path costs a mask every frame (see the Library's thumbnails). */
object ContinuousCapsuleShape : androidx.compose.ui.graphics.Shape {
    // One end, from the top side round to the bottom, for a height of 1: x goes left from 0.
    internal val unitEnd: FloatArray = run {
        val steps = 64
        val turn = Math.toRadians(30.0)
        val ramp = 2 * turn // the clothoid's length, for a final radius of 1
        val total = 2 * ramp + (Math.PI - 2 * turn)
        fun heading(u: Double) = when {
            u <= ramp -> u * u / (2 * ramp)
            u <= total - ramp -> turn + (u - ramp)
            else -> (total - u).let { v -> Math.PI - v * v / (2 * ramp) }
        }
        val out = FloatArray((steps + 1) * 2)
        var x = 0.0
        var y = 0.0
        val du = total / steps
        for (i in 1..steps) {
            val p = heading((i - 0.5) * du)
            x -= Math.cos(p) * du
            y += Math.sin(p) * du
            out[i * 2] = x.toFloat()
            out[i * 2 + 1] = y.toFloat()
        }
        val height = y.toFloat()
        for (i in out.indices) out[i] /= height
        out
    }
    // How far an end reaches along the sides, in heights.
    internal val reach: Float = -(0 until unitEnd.size / 2).minOf { unitEnd[it * 2] }

    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: androidx.compose.ui.unit.Density,
    ): androidx.compose.ui.graphics.Outline {
        val h = size.height
        val w = size.width
        if (w < 2 * reach * h) return androidx.compose.ui.graphics.Outline.Rounded(
            androidx.compose.ui.geometry.RoundRect(0f, 0f, w, h, androidx.compose.ui.geometry.CornerRadius(minOf(w, h) / 2f))
        )
        val path = androidx.compose.ui.graphics.Path()
        writeToPath(androidx.compose.ui.geometry.Rect(0f, 0f, w, h), path)
        return androidx.compose.ui.graphics.Outline.Generic(path)
    }

    /** Writes this capsule's exact contour for [rect] into [out] (resetting [out] first).
     * Passing a small positive [insetPx] (e.g. `1f`) shrinks [rect] equally on all sides before
     * tracing the curve so a `ClipOp.Difference` cutout over an already-drawn pill lands inside
     * the pill's solid interior instead of leaving an anti-aliasing dark seam along its curve. */
    fun writeToPath(
        rect: androidx.compose.ui.geometry.Rect,
        out: androidx.compose.ui.graphics.Path,
        insetPx: Float = 0f,
    ) {
        out.reset()
        val l = rect.left + insetPx
        val t = rect.top + insetPx
        val r = rect.right - insetPx
        val b = rect.bottom - insetPx
        val w = r - l
        val h = b - t
        if (w <= 0f || h <= 0f) return
        if (w < 2 * reach * h) {
            out.addRoundRect(
                androidx.compose.ui.geometry.RoundRect(
                    l, t, r, b,
                    androidx.compose.ui.geometry.CornerRadius(minOf(w, h) / 2f),
                ),
            )
            return
        }
        val n = unitEnd.size / 2
        val left = l + reach * h
        val right = r - reach * h
        // Left end, top to bottom, then the right end (the left one turned half round).
        for (i in 0 until n) {
            val x = left + unitEnd[i * 2] * h
            val y = t + unitEnd[i * 2 + 1] * h
            if (i == 0) out.moveTo(x, y) else out.lineTo(x, y)
        }
        for (i in 0 until n) out.lineTo(right - unitEnd[i * 2] * h, b - unitEnd[i * 2 + 1] * h)
        out.close()
    }
}

/** [ContinuousCapsuleShape] standing up: round at the top and bottom, its width the diameter
 * (the seek bar's handle). */
object VerticalContinuousCapsuleShape : androidx.compose.ui.graphics.Shape {
    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: androidx.compose.ui.unit.Density,
    ): androidx.compose.ui.graphics.Outline {
        val w = size.width
        val h = size.height
        val unitEnd = ContinuousCapsuleShape.unitEnd
        val reach = ContinuousCapsuleShape.reach
        if (h < 2 * reach * w) return androidx.compose.ui.graphics.Outline.Rounded(
            androidx.compose.ui.geometry.RoundRect(0f, 0f, w, h, androidx.compose.ui.geometry.CornerRadius(minOf(w, h) / 2f))
        )
        // The lying capsule's path (its height w, its length h) with x and y swapped.
        val n = unitEnd.size / 2
        val path = androidx.compose.ui.graphics.Path()
        val top = reach * w
        for (i in 0 until n) {
            val along = top + unitEnd[i * 2] * w
            val across = unitEnd[i * 2 + 1] * w
            if (i == 0) path.moveTo(across, along) else path.lineTo(across, along)
        }
        for (i in 0 until n) path.lineTo(w - unitEnd[i * 2 + 1] * w, h - top - unitEnd[i * 2] * w)
        path.close()
        return androidx.compose.ui.graphics.Outline.Generic(path)
    }
}

/** A rounded rectangle ([from] corners) turning into [ContinuousCapsuleShape] as [progress] goes
 * 0 → 1: a selected chip's shape, animated. In between, its corners grow toward half the height. */
class CapsuleMorphShape(private val progress: Float, private val from: androidx.compose.ui.unit.Dp) : androidx.compose.ui.graphics.Shape {
    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: androidx.compose.ui.unit.Density,
    ): androidx.compose.ui.graphics.Outline {
        if (progress >= 0.999f) return ContinuousCapsuleShape.createOutline(size, layoutDirection, density)
        val start = with(density) { from.toPx() }
        val end = size.minDimension / 2f
        val r = start + (end - start) * progress.coerceIn(0f, 1f)
        return androidx.compose.ui.graphics.Outline.Rounded(
            androidx.compose.ui.geometry.RoundRect(0f, 0f, size.width, size.height, androidx.compose.ui.geometry.CornerRadius(r))
        )
    }
}

/** A rectangle with squircle corners (iOS's "continuous" corners): each corner is a superellipse
 * quarter that leaves the sides with no curvature at all, so the round grows out of the straight
 * edge instead of meeting it with a kink, as a plain [RoundedCornerShape]'s circle does. [radius]
 * reads like a rounded corner's: the curve reaches about 1.5 times as far along each side. */
class ContinuousRoundedRectShape(private val radius: androidx.compose.ui.unit.Dp) : androidx.compose.ui.graphics.Shape {
    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: androidx.compose.ui.unit.Density,
    ): androidx.compose.ui.graphics.Outline {
        val w = size.width
        val h = size.height
        val e = minOf(with(density) { radius.toPx() } * 1.5f, w / 2f, h / 2f)
        if (e <= 0f) return androidx.compose.ui.graphics.Outline.Rectangle(androidx.compose.ui.geometry.Rect(0f, 0f, w, h))
        val path = androidx.compose.ui.graphics.Path()
        // One corner, from its side to its top, as offsets inward from the corner point.
        val steps = 24
        val exp = 2.0 / 5.0 // a superellipse of degree 5
        val cs = FloatArray(steps + 1)
        val sn = FloatArray(steps + 1)
        for (i in 0..steps) {
            val t = i * Math.PI / 2 / steps
            cs[i] = (e * (1 - Math.pow(Math.cos(t), exp))).toFloat()
            sn[i] = (e * (1 - Math.pow(Math.sin(t), exp))).toFloat()
        }
        // Clockwise from the top-left corner's left side: (x, y) offsets turned for each corner.
        for (i in 0..steps) { val x = cs[i]; val y = sn[i]; if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
        for (i in 0..steps) path.lineTo(w - sn[i], cs[i])
        for (i in 0..steps) path.lineTo(w - cs[i], h - sn[i])
        for (i in 0..steps) path.lineTo(sn[i], h - cs[i])
        path.close()
        return androidx.compose.ui.graphics.Outline.Generic(path)
    }
}
