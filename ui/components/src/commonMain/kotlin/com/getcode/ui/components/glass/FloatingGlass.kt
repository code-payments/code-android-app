package com.getcode.ui.components.glass

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.getcode.theme.CodeTheme
import com.getcode.theme.DesignSystem
import com.getcode.ui.components.button.FlipcashButton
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
     * The spec the floating chrome moves on: the tab bar sinking and rising, and the selection bar
     * rising as the tab bar sinks, with the chat list's inset under the tab bar. It is the theme's
     * M3 Expressive default spatial spring, so every piece that moves together reads it here and
     * keeps pace with the others. It settles with a slight overshoot, so a value it drives must
     * tolerate passing its target by a few percent.
     */
    @Composable
    fun <T> slideSpec(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.defaultSpatialSpec()

    /** The spec the floating chrome fades on: the theme's M3 Expressive default effects spring. */
    @Composable
    fun <T> fadeSpec(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.defaultEffectsSpec()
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

/**
 * Lays a capsule of [floatingGlass] behind a pinned button, [content], whose fill is opaque when
 * enabled and translucent when disabled, so the rows under it don't show through; iOS's
 * `.backed(by:)`.
 *
 * The glass is a sibling, not a modifier on the button: [floatingGlass] clips what it is applied to,
 * which would cut the button's pressed corners back to the capsule. A button that is translucent
 * while enabled takes [floatingGlass] itself, since its pressed corners would show past this glass.
 */
@Composable
fun FloatingGlassBacking(
    hazeState: HazeState?,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier) {
        Box(Modifier.matchParentSize().floatingGlass(hazeState))
        content()
    }
}

@Preview
@Composable
private fun FloatingGlassBackingPreview() {
    DesignSystem {
        Column(
            modifier = Modifier.background(CodeTheme.colors.backgroundMain).padding(CodeTheme.dimens.inset),
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
        ) {
            FloatingGlassBacking(hazeState = null) {
                FlipcashButton("Save", Modifier.fillMaxWidth()) {}
            }
            FloatingGlassBacking(hazeState = null) {
                FlipcashButton("Save", Modifier.fillMaxWidth(), enabled = false) {}
            }
        }
    }
}
