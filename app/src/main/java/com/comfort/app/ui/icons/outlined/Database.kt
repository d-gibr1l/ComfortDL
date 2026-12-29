package com.comfort.app.ui.icons.outlined

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.materialIcon
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path

/** Stacked-cylinder Database icon (Material Symbols Outlined) used for the Library's Storage
 * breakdown button. */
public val Icons.Outlined.Database: ImageVector
    get() {
        if (_database != null) {
            return _database!!
        }
        _database = materialIcon(name = "Outlined.Database") {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Top ellipse
                moveTo(4f, 6.5f)
                arcTo(8f, 2.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 20f, 6.5f)
                arcTo(8f, 2.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 4f, 6.5f)
                // Left wall -> bottom arc -> right wall
                moveTo(4f, 6.5f)
                verticalLineTo(17.5f)
                arcTo(8f, 2.8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 20f, 17.5f)
                verticalLineTo(6.5f)
                // Middle divider arc
                moveTo(4f, 12f)
                arcTo(8f, 2.8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 20f, 12f)
            }
        }
        return _database!!
    }

private var _database: ImageVector? = null
