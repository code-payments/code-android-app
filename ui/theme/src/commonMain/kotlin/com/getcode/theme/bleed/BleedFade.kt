package com.getcode.theme.bleed

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/**
 * The melt from an image into its page: [color] from fully clear at the top of this element to
 * fully opaque at its bottom, along [EasedStops]' smootherstep in [stops] steps, so no band shows
 * where the ramp meets the page. Size it with [modifier]; iOS's `BleedFade`.
 *
 * Lay it a couple of dp past the image's bottom and sides, so no hairline of the image shows at
 * the seam.
 */
@Composable
fun BleedFade(color: Color, modifier: Modifier = Modifier, stops: Int = BleedFadeStops) {
    val brush = remember(color, stops) { Brush.verticalGradient(*EasedStops.fade(color, count = stops)) }
    Canvas(modifier) { drawRect(brush) }
}

/** The steps in iOS's melt. */
const val BleedFadeStops = 14
