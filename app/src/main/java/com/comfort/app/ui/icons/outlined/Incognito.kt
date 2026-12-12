package com.comfort.app.ui.icons.outlined

import androidx.compose.material.icons.Icons
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Private browsing's usual sign: a hat over a pair of glasses. Drawn for Comfort (the icon
 * library has none). */
public val Icons.Outlined.Incognito: ImageVector
    get() {
        _incognito?.let { return it }
        return ImageVector.Builder(
            name = "Outlined.Incognito",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            // The hat's crown and brim.
            path(fill = SolidColor(Color.Black)) {
                moveTo(7.4f, 3.2f)
                lineTo(16.6f, 3.2f)
                curveTo(17.1f, 3.2f, 17.5f, 3.5f, 17.6f, 4.0f)
                lineTo(18.9f, 9.6f)
                lineTo(5.1f, 9.6f)
                lineTo(6.4f, 4.0f)
                curveTo(6.5f, 3.5f, 6.9f, 3.2f, 7.4f, 3.2f)
                close()
                moveTo(2.8f, 10.6f)
                lineTo(21.2f, 10.6f)
                curveTo(21.7f, 10.6f, 22.0f, 10.9f, 22.0f, 11.4f)
                curveTo(22.0f, 11.9f, 21.7f, 12.2f, 21.2f, 12.2f)
                lineTo(2.8f, 12.2f)
                curveTo(2.3f, 12.2f, 2.0f, 11.9f, 2.0f, 11.4f)
                curveTo(2.0f, 10.9f, 2.3f, 10.6f, 2.8f, 10.6f)
                close()
            }
            // The glasses: two rings and the bridge between them.
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(3.8f, 17.2f)
                arcToRelative(3.2f, 3.2f, 0f, true, true, 6.4f, 0f)
                arcToRelative(3.2f, 3.2f, 0f, true, true, -6.4f, 0f)
                close()
                moveTo(13.8f, 17.2f)
                arcToRelative(3.2f, 3.2f, 0f, true, true, 6.4f, 0f)
                arcToRelative(3.2f, 3.2f, 0f, true, true, -6.4f, 0f)
                close()
                moveTo(10.2f, 16.6f)
                curveTo(11.3f, 15.9f, 12.7f, 15.9f, 13.8f, 16.6f)
            }
        }.build().also { _incognito = it }
    }

private var _incognito: ImageVector? = null
