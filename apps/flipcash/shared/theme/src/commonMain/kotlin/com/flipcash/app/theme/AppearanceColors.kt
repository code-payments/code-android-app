package com.flipcash.app.theme

import androidx.compose.ui.graphics.Color
import com.getcode.theme.ColorScheme

// Colours a feature needs that no role carries exactly. Each keeps the value the dark design was
// drawn with and takes, in light, the role iOS solved the same surface to (iOS keeps these beside
// their screens as `Color(light:dark:)`). They live here because features may not name a literal.

/** White50's alpha, so a caption that drew in White50 keeps its exact dark value. */
private const val HalfAlpha = 0x80 / 255f

/**
 * Quiet text or a glyph: [ColorScheme.textMain] at [darkAlpha] in dark, as designed, and
 * [ColorScheme.textSecondary] in light, where black at half strength falls short of 4.5:1 on white.
 */
fun ColorScheme.textMuted(darkAlpha: Float = HalfAlpha): Color =
    if (isDark) textMain.copy(alpha = darkAlpha) else textSecondary

/**
 * A translucent hairline no role matches exactly: white at [darkAlpha] in dark, and
 * [ColorScheme.rowSeparator] in light, where a faint white edge disappears on the page.
 */
fun ColorScheme.hairline(darkAlpha: Float): Color =
    if (isDark) textMain.copy(alpha = darkAlpha) else rowSeparator

/**
 * The tint a frosted card lays over its blur (the pinned version card): #1C1C1D at 62% in dark,
 * white at 80% in light (iOS `versionCardGlassTint`).
 */
val ColorScheme.frostedCardTint: Color
    get() = if (isDark) Color(0xFF1C1C1D).copy(alpha = 0.62f) else Color.White.copy(alpha = 0.8f)

/**
 * A slider's resting thumb: white in both appearances, like the system's; its shadow carries it on
 * a light page.
 */
val ColorScheme.sliderThumb: Color
    get() = Color.White
