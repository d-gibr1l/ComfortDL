/*
 * Copyright 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// Copied from androidx.compose.material:material-icons-extended 1.7.8 (Apache 2.0), so the
// app carries only the icons it uses instead of the whole library (~2,000 classes).
package com.comfort.app.ui.icons.outlined

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.materialIcon
import androidx.compose.material.icons.materialPath
import androidx.compose.ui.graphics.vector.ImageVector

public val Icons.Outlined.GppBad: ImageVector
    get() {
        if (_gppBad != null) {
            return _gppBad!!
        }
        _gppBad = materialIcon(name = "Outlined.GppBad") {
            materialPath {
                moveTo(12.0f, 2.0f)
                lineTo(4.0f, 5.0f)
                verticalLineToRelative(6.09f)
                curveToRelative(0.0f, 5.05f, 3.41f, 9.76f, 8.0f, 10.91f)
                curveToRelative(4.59f, -1.15f, 8.0f, -5.86f, 8.0f, -10.91f)
                verticalLineTo(5.0f)
                lineTo(12.0f, 2.0f)
                close()
                moveTo(18.0f, 11.09f)
                curveToRelative(0.0f, 4.0f, -2.55f, 7.7f, -6.0f, 8.83f)
                curveToRelative(-3.45f, -1.13f, -6.0f, -4.82f, -6.0f, -8.83f)
                verticalLineToRelative(-4.7f)
                lineToRelative(6.0f, -2.25f)
                lineToRelative(6.0f, 2.25f)
                verticalLineTo(11.09f)
                close()
                moveTo(9.91f, 8.5f)
                lineTo(8.5f, 9.91f)
                lineTo(10.59f, 12.0f)
                lineTo(8.5f, 14.09f)
                lineToRelative(1.41f, 1.41f)
                lineTo(12.0f, 13.42f)
                lineToRelative(2.09f, 2.08f)
                lineToRelative(1.41f, -1.41f)
                lineTo(13.42f, 12.0f)
                lineToRelative(2.08f, -2.09f)
                lineTo(14.09f, 8.5f)
                lineTo(12.0f, 10.59f)
                lineTo(9.91f, 8.5f)
                close()
            }
        }
        return _gppBad!!
    }

private var _gppBad: ImageVector? = null
