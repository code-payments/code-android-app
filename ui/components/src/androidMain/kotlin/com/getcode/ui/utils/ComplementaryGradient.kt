package com.getcode.ui.utils

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.getcode.model.ID
import com.getcode.utils.sha512
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

private val resultMap: MutableMap<ID, Triple<Color, Color, Color>> = mutableMapOf()

fun generateComplementaryColorPalette(identifier: ID): Triple<Color, Color, Color>? {
    val hash = runCatching { identifier.toByteArray().sha512() }.getOrNull() ?: return null
    return resultMap.getOrPutIfNonNull(identifier) {
        generateGradientColors(hash.toList())
    }
}

/**
 * A person's name colour in the light appearance: the palette's middle stop, darkened by
 * [readableOnLightGround]. Null when [generateComplementaryColorPalette] is.
 */
fun generateLightNameColor(identifier: ID): Color? =
    generateComplementaryColorPalette(identifier)?.second?.readableOnLightGround()

/**
 * This colour darkened until it reads on the light grounds a name sits on: scaled by 0.85 per step
 * in gamma sRGB until it holds 4.5:1 against #CFCFCF, or ten steps have run. Scaling keeps the hue,
 * so a person stays the same colour across appearances. iOS's `ComplementaryPalette.lightNameRGB`.
 */
fun Color.readableOnLightGround(): Color {
    val (r, g, b) = darkenedForLightGround(red.toDouble(), green.toDouble(), blue.toDouble())
    // colour-literal: built from computed components, not a literal
    return Color(red = r.toFloat(), green = g.toFloat(), blue = b.toFloat(), alpha = alpha)
}

/** [readableOnLightGround]'s arithmetic on unrounded channels, as iOS runs it. */
internal fun darkenedForLightGround(red: Double, green: Double, blue: Double): DoubleArray {
    val ground = relativeLuminance(LIGHT_NAME_GROUND, LIGHT_NAME_GROUND, LIGHT_NAME_GROUND)
    var r = red
    var g = green
    var b = blue
    var steps = 0
    while (contrast(relativeLuminance(r, g, b), ground) < NAME_MINIMUM_CONTRAST && steps < NAME_MAX_STEPS) {
        r *= LIGHT_NAME_DARKEN
        g *= LIGHT_NAME_DARKEN
        b *= LIGHT_NAME_DARKEN
        steps++
    }
    return doubleArrayOf(r, g, b)
}

/**
 * This colour lifted until it reads on the dark, opaque [ground] a name is drawn on: each step moves
 * every gamma sRGB channel 15% of the way to white, until it holds [minimum]:1 against [ground] or
 * ten steps have run. A colour that already holds [minimum] comes back unchanged. The dark counterpart
 * of [readableOnLightGround], for a ground the palette's raw stop was not chosen against, such as a
 * quote panel inside a dark sent bubble. [minimum] is 4.5 for text and 3 for a rule or glyph.
 */
fun Color.readableOnDarkGround(ground: Color, minimum: Double = NAME_MINIMUM_CONTRAST): Color {
    val (r, g, b) = liftedForDarkGround(
        red.toDouble(), green.toDouble(), blue.toDouble(),
        relativeLuminance(ground.red.toDouble(), ground.green.toDouble(), ground.blue.toDouble()),
        minimum,
    )
    // colour-literal: built from computed components, not a literal
    return Color(red = r.toFloat(), green = g.toFloat(), blue = b.toFloat(), alpha = alpha)
}

/** [readableOnDarkGround]'s arithmetic on unrounded channels, against a ground of luminance [ground]. */
internal fun liftedForDarkGround(
    red: Double,
    green: Double,
    blue: Double,
    ground: Double,
    minimum: Double = NAME_MINIMUM_CONTRAST,
): DoubleArray {
    var r = red
    var g = green
    var b = blue
    var steps = 0
    while (contrast(relativeLuminance(r, g, b), ground) < minimum && steps < NAME_MAX_STEPS) {
        r = 1.0 - (1.0 - r) * LIGHT_NAME_DARKEN
        g = 1.0 - (1.0 - g) * LIGHT_NAME_DARKEN
        b = 1.0 - (1.0 - b) * LIGHT_NAME_DARKEN
        steps++
    }
    return doubleArrayOf(r, g, b)
}

/** sRGB #CFCFCF: a grey just under the darkest light ground a name is drawn on. */
private const val LIGHT_NAME_GROUND = 0xCF / 255.0
/** The share of a channel's distance to black (light) or to white (dark) kept per step. */
private const val LIGHT_NAME_DARKEN = 0.85
internal const val NAME_MINIMUM_CONTRAST = 4.5
private const val NAME_MAX_STEPS = 10

/** WCAG contrast ratio of two relative luminances. */
internal fun contrast(a: Double, b: Double): Double = (max(a, b) + 0.05) / (min(a, b) + 0.05)

/** WCAG relative luminance of gamma sRGB channels in 0..1. */
internal fun relativeLuminance(r: Double, g: Double, b: Double): Double {
    fun linear(c: Double) = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    return 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)
}

private fun generateGradientColors(bytes: List<Byte>): Triple<Color, Color, Color> {
    // Calculate relative luminance for contrast ratio
    fun Color.contrastRatioWithWhite(): Float {
        val whiteLuminance = 1f // White's relative luminance is 1
        val colorLuminance = this.luminance()
        return if (whiteLuminance > colorLuminance) {
            (whiteLuminance + 0.05f) / (colorLuminance + 0.05f)
        } else {
            (colorLuminance + 0.05f) / (whiteLuminance + 0.05f)
        }
    }

    // Adjust color to meet contrast requirements
    fun Color.ensureReadableWithWhite(): Color {
        var adjustedColor = this
        var attempts = 0
        // WCAG AA requires contrast ratio of 4.5:1 for normal text
        while (adjustedColor.contrastRatioWithWhite() < 4.5f && attempts < 10) {
            // Darken the color by reducing its value in HSV
            adjustedColor = Color.hsv(
                hue = adjustedColor.hue,
                saturation = adjustedColor.saturation,
                value = (adjustedColor.value() * 0.9f).coerceIn(0f, 1f)
            )
            attempts++
        }
        return adjustedColor
    }

    // Generate base colors as before
    val hue = (bytes.take(3).fold(0) { acc, byte ->
        acc + byte.toUByte().toInt()
    } % 360).toFloat()

    val saturation = 0.75f
    val baseValue = 0.85f
    val valueVariation = (bytes[3].toUByte().toInt() % 10) / 100f
    val hueShift = 20f

    fun boundValue(value: Float) = value.coerceIn(0f, 1f)

    val startColor = Color.hsv(
        hue = hue,
        saturation = boundValue(saturation),
        value = boundValue(baseValue - valueVariation)
    )

    val middleColor = Color.hsv(
        hue = (hue + hueShift) % 360f,
        saturation = boundValue(saturation * 0.95f),
        value = boundValue(baseValue)
    )

    // Generate end color and ensure it meets contrast requirements
    val endColor = Color.hsv(
        hue = (hue + hueShift * 2) % 360f,
        saturation = boundValue(saturation * 0.9f),
        value = boundValue(baseValue + valueVariation)
    ).ensureReadableWithWhite()

    return Triple(startColor, middleColor, endColor)
}