package com.getcode.theme.bleed

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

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
