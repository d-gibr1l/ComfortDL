// Material Symbols "save_clock" (outlined, weight 400), Apache 2.0, from Google's icon font
// release; the older icon library doesn't have it.
package com.comfort.app.ui.icons.outlined

import androidx.compose.material.icons.Icons
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Saved links ("Save for later"): a disk with a clock. */
public val Icons.Outlined.SaveClock: ImageVector
    get() {
        _saveClock?.let { return it }
        return ImageVector.Builder(
            name = "Outlined.SaveClock",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 960f,
            viewportHeight = 960f,
        ).apply {
            // The symbol's viewBox starts at y = -960.
            addGroup(translationY = 960f)
            addPath(pathData = addPathNodes(SAVE_CLOCK_PATH), fill = SolidColor(Color.Black))
            clearGroup()
        }.build().also { _saveClock = it }
    }

private var _saveClock: ImageVector? = null

private const val SAVE_CLOCK_PATH = "M200-200v-560 203-3 360Zm0 80q-33 0-56.5-23.5T120-200v-560q0-33 23.5-56.5T200-840h480l160 160v147q-19-9-39-15t-41-9v-89L646-760H200v560h252q7 22 16.5 42t22.5 38H200Zm242-126q-1-9-1.5-17.5T440-281q0-54 20-104t58-89q-9-3-18.5-4.5T480-480q-50 0-85 35t-35 85q0 39 22.5 70.5T442-246Zm136.5 107.5Q520-197 520-280t58.5-141.5Q637-480 720-480t141.5 58.5Q920-363 920-280t-58.5 141.5Q803-80 720-80t-141.5-58.5ZM740-288v-112h-40v128l87 87 28-28-75-75ZM240-560h360v-160H240v160Z"
