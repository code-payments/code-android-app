package com.getcode.theme.bleed

import androidx.compose.ui.graphics.Color

/**
 * Gradient stops that fade a colour in along a smootherstep curve, so there is no visible band where
 * the ramp meets the flat colour the way a two-stop linear gradient shows one.
 */
object EasedStops {

    /**
     * Stops for `Brush.verticalGradient(*stops)` that take [color] from 0% opacity at [start] to 100%
     * at [end], both 0…1 along the gradient.
     */
    fun fade(color: Color, start: Float = 0f, end: Float = 1f, count: Int = 14): Array<Pair<Float, Color>> {
        val from = start.coerceIn(0f, 1f)
        val to = maxOf(end.coerceIn(0f, 1f), from + 0.001f)
        val stops = ArrayList<Pair<Float, Color>>(count + 3)
        if (from > 0f) stops += 0f to color.copy(alpha = 0f)
        for (index in 0..count) {
            val t = index.toDouble() / count
            stops += (from + (to - from) * t.toFloat()) to color.copy(alpha = color.alpha * smootherstep(t).toFloat())
        }
        if (to < 1f) stops += 1f to color
        return stops.toTypedArray()
    }

    /** The smootherstep ease of [t], clamped to 0…1. */
    fun smootherstep(t: Double): Double {
        val x = t.coerceIn(0.0, 1.0)
        return x * x * x * (x * (x * 6 - 15) + 10)
    }
}
