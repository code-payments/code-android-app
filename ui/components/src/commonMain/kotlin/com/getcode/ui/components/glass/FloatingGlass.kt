package com.getcode.ui.components.glass

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.getcode.theme.CodeTheme
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import com.getcode.theme.glassLift
import com.getcode.theme.glassRim

/**
 * Layout shared by the chrome that floats over the bottom of the screen: the navigation bar and the
 * toast that rises out of it.
 */
object FloatingChrome {
    /**
     * The inset from each screen edge. The design insets the bar 24pt (node 10642:1325), which keeps
     * each tab's pill wider than tall; 25 is the nearest fixed step. A toast takes the same inset, so
     * it is never wider than the bar.
     */
    val horizontalInset: Dp
        @Composable get() = CodeTheme.dimens.staticGrid.x5

    /**
     * The spring the floating chrome moves on: the tab bar's selected pill, and the selection bar
     * rising as the tab bar sinks. In iOS's terms a 0.31 s settle with no bounce; it is Compose's
     * `StiffnessMediumLow`, so the selection bar keeps pace with the list inset under the tab bar.
     */
    fun <T> slideSpring(visibilityThreshold: T? = null): SpringSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
        visibilityThreshold = visibilityThreshold,
    )
}

/**
 * The frosted "liquid glass" surface of the floating chrome, clipped to [shape].
 *
 * A wide blur of what lies beneath, plus a strong tint toward a grey lifted off the background at
 * high alpha (toward white in dark, toward `#787880` in light). Over empty or dark content it reads as a light frosted glass sitting
 * above the screen; over the vibrant cards the high alpha mutes their colour toward that same grey.
 * A faint rim (white in dark, black in light) gives the glass its edge.
 *
 * [hazeState] must belong to a `hazeSource` that does not contain this surface, or there is nothing
 * to blur. With no [hazeState] the surface is a near-opaque fill of the same tint.
 */
@Composable
fun Modifier.floatingGlass(
    hazeState: HazeState?,
    shape: Shape = CircleShape,
): Modifier {
    val backdrop = CodeTheme.colors.backgroundMain
    val glassTint = lerp(backdrop, CodeTheme.colors.glassLift, 0.18f)
    val fill = if (hazeState != null) {
        // The HazeBlurStyle builder is not a @Composable scope, so theme reads are hoisted above it.
        val liquidGlass = remember(backdrop, glassTint) {
            HazeBlurStyle {
                blurRadius(32.dp)
                backgroundColor(backdrop)
                colorEffects(listOf(HazeColorEffect.tint(glassTint.copy(alpha = 0.72f))))
            }
        }
        Modifier.hazeBlur(HazeInput.Sources(hazeState), liquidGlass)
    } else {
        Modifier.background(glassTint.copy(alpha = 0.9f), shape)
    }
    // `clip` must precede `hazeBlur` to bound the blur to the shape, not its bounding box.
    return this
        .clip(shape)
        .then(fill)
        .border(CodeTheme.dimens.border, CodeTheme.colors.glassRim, shape)
}
