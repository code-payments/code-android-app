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

package com.flipcash.app.myaccount.internal.settings

import androidx.compose.material.icons.materialIcon
import androidx.compose.material.icons.materialPath
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Material's Outlined Contrast: a circle with its left half filled, iOS's `circle.lefthalf.filled`.
 * Copied here, as `ui/core` copies Palette, so Settings needn't pull in the extended icon set.
 */
internal val AppearanceIcon: ImageVector by lazy {
    materialIcon(name = "Outlined.Contrast") {
        // Even-odd cuts the right half out of the disc, whatever the subpaths' winding.
        materialPath(pathFillType = PathFillType.EvenOdd) {
            moveTo(12.0f, 22.0f)
            curveToRelative(5.52f, 0.0f, 10.0f, -4.48f, 10.0f, -10.0f)
            reflectiveCurveTo(17.52f, 2.0f, 12.0f, 2.0f)
            reflectiveCurveTo(2.0f, 6.48f, 2.0f, 12.0f)
            reflectiveCurveTo(6.48f, 22.0f, 12.0f, 22.0f)
            close()
            moveTo(13.0f, 4.07f)
            curveToRelative(3.94f, 0.49f, 7.0f, 3.85f, 7.0f, 7.93f)
            reflectiveCurveToRelative(-3.05f, 7.44f, -7.0f, 7.93f)
            verticalLineTo(4.07f)
            close()
        }
    }
}
