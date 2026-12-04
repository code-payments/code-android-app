package com.getcode.theme.bleed

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * OKLab / OKLCH (Björn Ottosson), a perceptual space where lightness and chroma behave, so the
 * palette can clamp lightness and scale saturation without hue shifts or muddy results.
 */
internal data class OkLab(val l: Double, val a: Double, val b: Double) {

    /** The distance from neutral gray. */
    val chroma: Double
        get() = sqrt(a * a + b * b)

    /** The hue in degrees, 0…360. */
    val hue: Double
        get() {
            val degrees = atan2(b, a) * 180 / PI
            return if (degrees < 0) degrees + 360 else degrees
        }

    /** Whether the colour fits inside sRGB. */
    val isInGamut: Boolean
        get() {
            val rgb = linearRgb()
            return rgb.all { it >= -0.0001 && it <= 1.0001 }
        }

    /** The colour as sRGB, with chroma reduced (lightness and hue kept) until it fits the gamut. */
    fun gamutMapped(): BleedRgb {
        var mapped = this
        if (!mapped.isInGamut) {
            val hue = hue
            var low = 0.0
            var high = chroma
            repeat(18) {
                val mid = (low + high) / 2
                if (lch(l, mid, hue).isInGamut) low = mid else high = mid
            }
            mapped = lch(l, low, hue)
        }
        val rgb = mapped.linearRgb()
        return BleedRgb(
            red = BleedRgb.encoded(rgb[0].coerceIn(0.0, 1.0)),
            green = BleedRgb.encoded(rgb[1].coerceIn(0.0, 1.0)),
            blue = BleedRgb.encoded(rgb[2].coerceIn(0.0, 1.0)),
        )
    }

    /** Linear-light sRGB components, which fall outside 0…1 when the colour is out of gamut. */
    private fun linearRgb(): DoubleArray {
        val lms0 = (l + 0.3963377774 * a + 0.2158037573 * b).pow(3)
        val lms1 = (l - 0.1055613458 * a - 0.0638541728 * b).pow(3)
        val lms2 = (l - 0.0894841775 * a - 1.2914855480 * b).pow(3)
        return doubleArrayOf(
            4.0767416621 * lms0 - 3.3077115913 * lms1 + 0.2309699292 * lms2,
            -1.2684380046 * lms0 + 2.6097574011 * lms1 - 0.3413193965 * lms2,
            -0.0041960863 * lms0 - 0.7034186147 * lms1 + 1.7076147010 * lms2,
        )
    }

    companion object {
        /** The colour of linear-light sRGB components. */
        fun fromLinear(red: Double, green: Double, blue: Double): OkLab {
            val lms0 = cbrt(0.4122214708 * red + 0.5363325363 * green + 0.0514459929 * blue)
            val lms1 = cbrt(0.2119034982 * red + 0.6806995451 * green + 0.1073969566 * blue)
            val lms2 = cbrt(0.0883024619 * red + 0.2817188376 * green + 0.6299787005 * blue)
            return OkLab(
                l = 0.2104542553 * lms0 + 0.7936177850 * lms1 - 0.0040720468 * lms2,
                a = 1.9779984951 * lms0 - 2.4285922050 * lms1 + 0.4505937099 * lms2,
                b = 0.0259040371 * lms0 + 0.7827717662 * lms1 - 0.8086757660 * lms2,
            )
        }

        /** The colour of a gamma-encoded sRGB value. */
        fun of(rgb: BleedRgb): OkLab = fromLinear(
            BleedRgb.linear(rgb.red),
            BleedRgb.linear(rgb.green),
            BleedRgb.linear(rgb.blue),
        )

        /** A colour from OKLCH coordinates, with [hue] in degrees. */
        fun lch(lightness: Double, chroma: Double, hue: Double): OkLab {
            val radians = hue * PI / 180
            return OkLab(lightness, chroma * cos(radians), chroma * sin(radians))
        }
    }
}
