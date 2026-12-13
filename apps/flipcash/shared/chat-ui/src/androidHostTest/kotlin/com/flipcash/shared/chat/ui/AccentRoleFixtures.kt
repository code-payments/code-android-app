package com.flipcash.shared.chat.ui

import androidx.compose.ui.graphics.Color
import com.getcode.theme.AccentRoleSet
import com.getcode.theme.AccentRoles
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * The spec's amber vectors as an [AccentRoles]: V1 (light) and V2 (dark), every role as the design
 * boards C1, C2, S1 and S2 read them back. Built by hand rather than through `deriveAccentRoles`, so
 * these tests check the chat surfaces' wiring whatever the resolver does. Blue is not enough for that:
 * it equals the shipped tokens at most sites, so a site that ignores the roles still passes under it.
 */
internal val AmberRoles = AccentRoles(
    light = AccentRoleSet(
        container = Color(0xFF775A0B),
        content = Color(0xFFFFFFFF),
        textContainer = Color(0xFF775A0B),
        textContent = Color(0xFFFFFFFF),
        sentFill = Color(0xFFFFDF9E),
        sentInset = Color(0xFFFFEFD4),
        sentText = Color(0xFF261A00),
        sentMuted = Color(0xFF5B4300),
        pillFill = Color(0xFFFFDF9E),
        pillRing = Color(0xFF775A0B),
        pillCount = Color(0xFF5B4300),
        stripFill = Color(0xFFFFDF9E),
        stripRing = Color(0xFF775A0B),
    ),
    dark = AccentRoleSet(
        container = Color(0xFFE9C16C),
        content = Color(0xFF3F2E00),
        textContainer = Color(0xFFE9C16C),
        textContent = Color(0xFF3F2E00),
        sentFill = Color(0xFF5B4300),
        sentInset = Color(0xFF3F2E00),
        sentText = Color(0xFFFFDF9E),
        sentMuted = Color(0xFFE9C16C),
        pillFill = Color(0xFF3F2E00),
        pillRing = Color(0xFFE9C16C),
        pillCount = Color(0xFFE9C16C),
        stripFill = Color(0xFF5B4300),
        stripRing = Color(0xFFE9C16C),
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
