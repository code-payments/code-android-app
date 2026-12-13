package com.getcode.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * The accent colours for one appearance: the buttons and ring that carry the accent, the sent
 * bubble, the viewer's own reaction pill and the quick-reaction strip's highlighted entry.
 *
 * A surface takes the pair for what it is: a glyph button (`+`, `$`, the Money ring) draws
 * [container] / [content], a text button (Create group, the creator's `Next`) draws
 * [textContainer] / [textContent]. The two pairs are equal when derived from a wallpaper palette
 * and differ in the fixed blue set, where a white label needs a deeper blue than a glyph.
 *
 * Read through [CodeTheme.accentRoles]; never pick between sets at a call site.
 */
@Immutable
data class AccentRoleSet(
    /** A glyph button's fill and the Money avatar ring. */
    val container: Color,
    /** The glyph on [container]. */
    val content: Color,
    /** A text button's fill. */
    val textContainer: Color,
    /** The label on [textContainer]. */
    val textContent: Color,
    /** A sent bubble's fill. */
    val sentFill: Color,
    /** The ground of a quote panel and of a mention pill inside a sent bubble. */
    val sentInset: Color,
    /** Body text, links and a quoted amount in a sent bubble. */
    val sentText: Color,
    /** Muted text in a sent bubble: the Edited marker and the tombstone body. */
    val sentMuted: Color,
    /** The fill of a reaction pill the viewer added. */
    val pillFill: Color,
    /** The ring of a reaction pill the viewer added. */
    val pillRing: Color,
    /** The count of a reaction pill the viewer added. */
    val pillCount: Color,
    /** The fill of the quick-reaction strip's highlighted entry. */
    val stripFill: Color,
    /** The ring of the quick-reaction strip's highlighted entry. */
    val stripRing: Color,
    /** A quote panel's snippet and caption in a sent bubble, on [sentInset]. */
    val quoteSnippet: Color = sentMuted,
    /** A quoted cash amount in a sent bubble, on [sentInset]. */
    val quoteAmount: Color = sentText,
    /** A quoted token name in a sent bubble, on [sentInset]. */
    val quoteToken: Color = sentMuted,
)

/**
 * The resolved accent colours for both appearances. The theme resolver builds one immutable value
 * and [CodeTheme.accentRoles] returns the column for the appearance it is read in, so a surface
 * pinned to the dark scheme in a light app still reads [dark].
 */
@Immutable
data class AccentRoles(
    val light: AccentRoleSet,
    val dark: AccentRoleSet,
) {
    /** The column for the appearance [isDark] names. */
    fun forAppearance(isDark: Boolean): AccentRoleSet = if (isDark) dark else light

    companion object {
        /** The fixed blue set, light and dark. */
        val Blue: AccentRoles = AccentRoles(
            light = BlueLightRoles,
            dark = BlueDarkRoles,
        )

        /**
         * Both columns derived from [palette], each through [deriveAccentRoles]. A column the
         * repair can't save is the blue column for that appearance, so derived and blue roles
         * never mix within one appearance.
         */
        fun fromPalette(palette: AccentPalette): AccentRoles = AccentRoles(
            light = deriveAccentRoles(palette, isDark = false),
            dark = deriveAccentRoles(palette, isDark = true),
        )
    }
}

/**
 * The thirteen tones of one wallpaper accent palette, T0 to T100 in the order of [Tones]. Holds
 * Compose colours only, so derivation stays testable in common code.
 */
@Immutable
class AccentPalette private constructor(
    /** The tones, T0 to T100. */
    val tones: List<Color>,
) {

    /** The colour at tone [t], one of [Tones]. */
    fun tone(t: Int): Color {
        val index = Tones.indexOf(t)
        require(index >= 0) { "No tone T$t; tones are $Tones" }
        return tones[index]
    }

    override fun equals(other: Any?): Boolean = other is AccentPalette && other.tones == tones
    override fun hashCode(): Int = tones.hashCode()
    override fun toString(): String = "AccentPalette(${tones.joinToString()})"

    companion object {
        /** The tones a palette holds, in order. */
        val Tones: List<Int> = listOf(0, 10, 20, 30, 40, 50, 60, 70, 80, 90, 95, 99, 100)

        /** A palette from [colors] in the order of [Tones], or null unless there are exactly thirteen. */
        fun of(colors: List<Color>): AccentPalette? =
            if (colors.size == Tones.size) AccentPalette(colors.toList()) else null
    }
}

/**
 * The accent roles for one appearance, derived from [palette] by the tonal rules and repaired to
 * their contrast minimums, or the fixed blue column for [isDark] when the repair fails.
 *
 * Pure: no Android types, no platform reads.
 */
@Suppress("UNUSED_PARAMETER")
fun deriveAccentRoles(palette: AccentPalette, isDark: Boolean): AccentRoleSet {
    // Stub: the tonal rules and the runtime repair come next. Until then every palette resolves
    // to the blue column, which is also the repair's fallback.
    return if (isDark) BlueDarkRoles else BlueLightRoles
}

private val BlueLightRoles = AccentRoleSet(
    container = AccentBlueLight,
    content = White,
    textContainer = AccentBlueLightDeep,
    textContent = White,
    sentFill = AccentBlueLight.copy(alpha = 0.16f),
    sentInset = AccentBlueInk.copy(alpha = 0.10f),
    sentText = AccentBlueInk,
    sentMuted = AccentBlueInk.copy(alpha = 0.70f),
    pillFill = AccentBlueLight.copy(alpha = 0.10f),
    pillRing = AccentBlueLight,
    pillCount = AccentBlueLightDeep,
    stripFill = AccentBlueLight.copy(alpha = 0.10f),
    stripRing = AccentBlueLight,
    quoteSnippet = AccentBlueInk.copy(alpha = 0.70f),
    quoteAmount = AccentBlueInk.copy(alpha = 0.85f),
    quoteToken = AccentBlueInk.copy(alpha = 0.65f),
)

private val BlueDarkRoles = AccentRoleSet(
    container = AccentBlueDark,
    content = White,
    textContainer = AccentBlueDark,
    textContent = AccentBlueInk,
    sentFill = AccentBlueDark.copy(alpha = 0.32f),
    sentInset = AccentBlueDarkSentText.copy(alpha = 0.16f),
    sentText = AccentBlueDarkSentText,
    sentMuted = AccentBlueDarkSentText.copy(alpha = 0.60f),
    pillFill = AccentBlueDark.copy(alpha = 0.16f),
    pillRing = AccentBlueDark,
    pillCount = AccentBlueDarkPillCount,
    stripFill = AccentBlueDark.copy(alpha = 0.16f),
    stripRing = AccentBlueDark,
    // D1: snippet and token at 80% (shipped 60% and 35%), amount at 100% (shipped 75%).
    quoteSnippet = AccentBlueDarkSentText.copy(alpha = 0.80f),
    quoteAmount = AccentBlueDarkSentText,
    quoteToken = AccentBlueDarkSentText.copy(alpha = 0.80f),
)

/**
 * The accent roles the app theme resolved. Defaults to the fixed blue set, so previews and tests
 * outside the app theme draw blue.
 */
val LocalAccentRoles: ProvidableCompositionLocal<AccentRoles> =
    staticCompositionLocalOf { AccentRoles.Blue }

/**
 * The accent roles for the appearance this is read in: [CodeTheme.colors]' `isDark`, which is the
 * app's appearance or a surface's pinned scheme, never the OS appearance.
 */
val CodeTheme.accentRoles: AccentRoleSet
    @Composable get() = LocalAccentRoles.current.forAppearance(colors.isDark)
