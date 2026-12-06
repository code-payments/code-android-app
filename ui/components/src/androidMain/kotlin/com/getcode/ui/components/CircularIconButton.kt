package com.getcode.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.getcode.ui.components.AppBarDefaults.IconSize
import androidx.compose.foundation.clickable
import com.getcode.theme.CodeTheme
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import com.getcode.theme.glassLift
import com.getcode.theme.glassRim

object CircularIconButtonDefaults {
    val ButtonSize: Dp
        @Composable get() = CodeTheme.dimens.staticGrid.x8
}

private val ButtonSize: Dp
    @Composable get() = CircularIconButtonDefaults.ButtonSize


/**
 * A circular icon button. A non-null [containerColor] draws a solid fill and takes precedence over
 * [hazeState]: the haze blur and glass rim are skipped.
 */
@Composable
fun CircularIconButton(
    modifier: Modifier = Modifier,
    imageSize: Dp = IconSize,
    buttonSize: Dp = ButtonSize,
    hazeState: HazeState? = null,
    containerColor: Color? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
    testTag: String? = null,
    content: @Composable (Dp) -> Unit,
) {
    // When a HazeState is supplied the button frosts whatever content scrolls beneath the app bar
    // (iOS "liquid glass"), matching the v2 nav pill; `clip` precedes `hazeBlur` so the blur is
    // bounded to the circle. Falls back to the flat translucent fill when no HazeState is supplied.
    // A solid containerColor replaces both the glass and the translucent fill: no haze, no rim.
    val fill = if (containerColor != null) {
        Modifier
            .background(containerColor, CircleShape)
            .clip(CircleShape)
    } else if (hazeState != null) {
        val backdrop = CodeTheme.colors.backgroundMain
        val glassBlurRadius = CodeTheme.dimens.grid.x4
        val glassTint = lerp(backdrop, CodeTheme.colors.glassLift, 0.18f)
        // The HazeBlurStyle builder is not a @Composable scope, so theme reads are hoisted above it.
        val liquidGlass = remember(glassBlurRadius, backdrop, glassTint) {
            HazeBlurStyle {
                blurRadius(glassBlurRadius)
                backgroundColor(backdrop)
                colorEffects(listOf(HazeColorEffect.tint(glassTint.copy(alpha = 0.72f))))
            }
        }
        Modifier
            .clip(CircleShape)
            .hazeBlur(HazeInput.Sources(hazeState), liquidGlass)
            .border(CodeTheme.dimens.border, CodeTheme.colors.glassRim, CircleShape)
    } else {
        Modifier
            .background(CodeTheme.colors.fillControl, CircleShape)
            .clip(CircleShape)
    }

    Box(
        modifier = modifier
            .size(buttonSize)
            .then(fill)
            .clickable(enabled = enabled) { onClick() }
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        content(imageSize)
    }
}