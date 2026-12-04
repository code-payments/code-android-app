package com.getcode.theme.bleed

import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** A gamma-encoded sRGB colour (components 0…1), the currency of the Bleed engine. */
internal data class BleedRgb(val red: Double, val green: Double, val blue: Double) {

    /** The colour as a Compose [Color] in sRGB. */
    val color: Color
        get() = Color(red.unit(), green.unit(), blue.unit())

    /** WCAG relative luminance. */
    val relativeLuminance: Double
        get() = 0.2126 * linear(red) + 0.7152 * linear(green) + 0.0722 * linear(blue)

    /** WCAG contrast ratio against [other] (1…21). */
    fun contrast(other: BleedRgb): Double {
        val a = relativeLuminance + 0.05
        val b = other.relativeLuminance + 0.05
        return max(a, b) / min(a, b)
    }

    /** Source-over blend of [top] at [opacity] onto this colour, in gamma space as the compositor does it. */
    fun blended(top: BleedRgb, opacity: Double): BleedRgb = BleedRgb(
        red = red + (top.red - red) * opacity,
        green = green + (top.green - green) * opacity,
        blue = blue + (top.blue - blue) * opacity,
    )

    /**
     * [top] at [opacity] drawn onto this colour additively (per channel `D + a·S`, clamped): iOS's
     * plus-lighter, which Compose draws as `BlendMode.Plus`.
     */
    fun plusLighter(top: BleedRgb, opacity: Double): BleedRgb = BleedRgb(
        red = min(1.0, red + top.red * opacity),
        green = min(1.0, green + top.green * opacity),
        blue = min(1.0, blue + top.blue * opacity),
    )

    companion object {
        val White = BleedRgb(1.0, 1.0, 1.0)
        val Black = BleedRgb(0.0, 0.0, 0.0)

        /** The linear-light value of a gamma-encoded component. */
        fun linear(encoded: Double): Double =
            if (encoded <= 0.04045) encoded / 12.92 else ((encoded + 0.055) / 1.055).pow(2.4)

        /** The gamma-encoded value of a linear-light component. */
        fun encoded(linear: Double): Double =
            if (linear <= 0.0031308) linear * 12.92 else 1.055 * linear.pow(1 / 2.4) - 0.055

        private fun Double.unit(): Float = toFloat().coerceIn(0f, 1f)
    }
}
