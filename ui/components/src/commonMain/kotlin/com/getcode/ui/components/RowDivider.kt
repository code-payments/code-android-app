package com.getcode.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection

/**
 * Draws a list row's hairline divider along its bottom edge, from [start] in from the leading edge
 * to [endInset] in from the trailing edge, mirrored in right-to-left layouts. Nothing is drawn
 * while [show] is false. [start] is read in the draw phase only, so an animated indent redraws the
 * line without recomposing the row.
 */
fun Modifier.rowDivider(
    color: Color,
    endInset: Dp,
    show: Boolean = true,
    start: () -> Dp,
): Modifier = drawWithContent {
    drawContent()
    if (!show) return@drawWithContent
    val startPx = start().toPx()
    val endPx = size.width - endInset.toPx()
    val y = size.height - 0.5f
    val rtl = layoutDirection == LayoutDirection.Rtl
    drawLine(
        color = color,
        start = Offset(if (rtl) size.width - startPx else startPx, y),
        end = Offset(if (rtl) size.width - endPx else endPx, y),
        // A hairline: one physical pixel at any density, as iOS's 1 / displayScale.
        strokeWidth = Stroke.HairlineWidth,
    )
}
