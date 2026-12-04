package com.getcode.ui.components.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import com.getcode.theme.CodeTheme

/**
 * The tonal surface of the chrome that floats over the bottom of the screen (the navigation bar and
 * its search button), clipped to [shape]: an opaque `backgroundSecondary` fill with no blur, which
 * reads the same on every API level, and a hairline `rowSeparator` rim that keeps its edge on a
 * light screen, where the fill alone barely parts from `backgroundMain`. It replaces
 * [floatingGlass] on the navigation bar (redesign plan §0: tonal, not glass).
 */
@Composable
fun Modifier.floatingSurface(shape: Shape = CircleShape): Modifier = this
    .clip(shape)
    .background(CodeTheme.colors.backgroundSecondary, shape)
    .border(CodeTheme.dimens.border, CodeTheme.colors.rowSeparator, shape)
