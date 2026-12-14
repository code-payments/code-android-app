package com.flipcash.shared.chat.ui

import androidx.compose.ui.graphics.Color
import com.getcode.theme.AccentPalette
import com.getcode.theme.AccentRoleSet
import com.getcode.theme.AccentRoles
import com.getcode.theme.fixtures.amber.AmberTones
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** The spec's amber palette, T0 to T100. */
private val Amber = requireNotNull(AccentPalette.of(AmberTones.map { Color(it) }))

/**
 * The spec's amber vectors as an [AccentRoles]: V1 (light) and V2 (dark), each role read from the
 * tone the spec's table names for it, as the design boards C1, C2, S1 and S2 read them back. Mapped
 * by hand rather than through `deriveAccentRoles`, so these tests check the chat surfaces' wiring
 * whatever the resolver does. Blue is not enough for that: it equals the shipped tokens at most
 * sites, so a site that ignores the roles still passes under it.
 */
internal val AmberRoles = AccentRoles(
    // V1, light.
    light = AccentRoleSet(
        container = Amber.tone(40),
        content = Amber.tone(100),
        textContainer = Amber.tone(40),
        textContent = Amber.tone(100),
        sentFill = Amber.tone(90),
        sentInset = Amber.tone(95),
        sentText = Amber.tone(10),
        sentMuted = Amber.tone(30),
        pillFill = Amber.tone(90),
        pillRing = Amber.tone(40),
        pillCount = Amber.tone(30),
        stripFill = Amber.tone(90),
        stripRing = Amber.tone(40),
    ),
    // V2, dark.
    dark = AccentRoleSet(
        container = Amber.tone(80),
        content = Amber.tone(20),
        textContainer = Amber.tone(80),
        textContent = Amber.tone(20),
        sentFill = Amber.tone(30),
        sentInset = Amber.tone(20),
        sentText = Amber.tone(90),
        sentMuted = Amber.tone(80),
        pillFill = Amber.tone(20),
        pillRing = Amber.tone(80),
        pillCount = Amber.tone(80),
        stripFill = Amber.tone(30),
        stripRing = Amber.tone(80),
    ),
)

/** WCAG 2.x contrast ratio of two opaque colours. */
internal fun contrastRatio(a: Color, b: Color): Double {
    val la = wcagLuminance(a)
    val lb = wcagLuminance(b)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
}

private fun wcagLuminance(c: Color): Double {
    fun linear(v: Float): Double = v.toDouble().let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
    return 0.2126 * linear(c.red) + 0.7152 * linear(c.green) + 0.0722 * linear(c.blue)
}

/** HSV hue in degrees. */
internal fun Color.hueDegrees(): Float {
    val mx = max(red, max(green, blue))
    val mn = min(red, min(green, blue))
    val d = mx - mn
    if (d == 0f) return 0f
    val h = when (mx) {
        red -> ((green - blue) / d).mod(6f)
        green -> (blue - red) / d + 2f
        else -> (red - green) / d + 4f
    }
    return h * 60f
}

/** The shorter way round the hue circle between two hues, in degrees. */
internal fun hueDistance(a: Float, b: Float): Float {
    val d = abs(a - b).mod(360f)
    return min(d, 360f - d)
}

/** Whether two colours are within [tolerance] (0..255) on every 8-bit channel. */
internal fun Color.near(other: Color, tolerance: Int): Boolean =
    abs(red - other.red) * 255 <= tolerance &&
        abs(green - other.green) * 255 <= tolerance &&
        abs(blue - other.blue) * 255 <= tolerance
