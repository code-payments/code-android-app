package com.getcode.theme.bleed

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.Modifier

/**
 * A text colour on the Bleed page: white in dark or ink in light, at the style's opacity, and whether
 * it is vibrant. Vibrant text draws additively ([BlendMode.Plus], iOS's plus-lighter), so the page's
 * colour shows through it. The blend only holds over the page itself: inside an offscreen layer it
 * composites against that layer, so draw such runs with the palette's flat colours instead.
 */
@Immutable
data class BleedTextStyle(
    /** The text colour at the style's opacity. */
    val color: Color,
    /** Whether the text draws additively over the page rather than source-over. */
    val vibrant: Boolean = false,
) {
    /** The blend mode to draw the text with. */
    val blendMode: BlendMode
        get() = if (vibrant) BlendMode.Plus else BlendMode.SrcOver

    internal companion object {
        fun lerp(start: BleedTextStyle, stop: BleedTextStyle, fraction: Float) = BleedTextStyle(
            color = lerp(start.color, stop.color, fraction),
            vibrant = if (fraction < 0.5f) start.vibrant else stop.vibrant,
        )
    }
}

/**
 * Composites this element onto the page with [style]'s blend mode: additively for a vibrant style,
 * so text (or a stroke) drawn in [BleedTextStyle.color] lets the page's colour through, and
 * unchanged otherwise. Only for content drawn straight onto the page or onto a surface the element
 * itself fills: an ancestor's offscreen layer (an alpha fade, a blur) makes the blend composite
 * against that layer instead.
 */
fun Modifier.bleedBlend(style: BleedTextStyle): Modifier =
    if (style.vibrant) graphicsLayer { blendMode = BlendMode.Plus } else this
