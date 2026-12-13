package com.getcode.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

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

        /**
         * A palette from [colors] in the order of [Tones], or null unless there are exactly
         * thirteen and every one is opaque. Derived roles are drawn as the palette gives them, so a
         * translucent tone would blend with whatever is under it and its contrast couldn't be held.
         */
        fun of(colors: List<Color>): AccentPalette? =
            if (colors.size == Tones.size && colors.all { it.alpha == 1f }) {
                AccentPalette(colors.toList())
            } else {
                null
            }
    }
}

/**
 * The accent roles for one appearance, derived from [palette] by the tonal rules and repaired to
 * their contrast minimums, or the fixed blue column for [isDark] when the repair fails.
 *
 * Pure: no Android types, no platform reads.
 */
fun deriveAccentRoles(palette: AccentPalette, isDark: Boolean): AccentRoleSet =
    traceAccentRoles(palette, isDark).roles

/** A derived role and the tone it starts from in each appearance. */
internal enum class AccentRole(val lightTone: Int, val darkTone: Int) {
    Container(lightTone = 40, darkTone = 80),
    Content(lightTone = 100, darkTone = 20),
    SentFill(lightTone = 90, darkTone = 30),
    SentInset(lightTone = 95, darkTone = 20),
    SentText(lightTone = 10, darkTone = 90),
    SentMuted(lightTone = 30, darkTone = 80),
    PillFill(lightTone = 90, darkTone = 20),
    PillRing(lightTone = 40, darkTone = 80),
    PillCount(lightTone = 30, darkTone = 80),
    StripFill(lightTone = 90, darkTone = 30),
    StripRing(lightTone = 40, darkTone = 80),
    ;

    fun tone(isDark: Boolean): Int = if (isDark) darkTone else lightTone
}

/** What a role is measured against: another role, or a fixed ground under it. */
internal sealed interface AccentBackdrop {
    data class Of(val role: AccentRole) : AccentBackdrop

    /** The page: white in light; `#121212` and `#000000` in dark, where the lower ratio counts. */
    data object Page : AccentBackdrop

    /** The quick-reaction strip's surface: white in light, `#303030` in dark. */
    data object StripSurface : AccentBackdrop
}

/** One contrast pair: [role] must reach [minimum] against [against]. */
internal data class AccentPair(
    val role: AccentRole,
    val against: AccentBackdrop,
    val minimum: Double,
)

/** The pairs, in the order the repair walks them. */
internal val AccentPairs: List<AccentPair> = listOf(
    AccentPair(AccentRole.Container, AccentBackdrop.Of(AccentRole.Content), TextContrast),
    AccentPair(AccentRole.Container, AccentBackdrop.Page, GraphicContrast),
    AccentPair(AccentRole.SentText, AccentBackdrop.Of(AccentRole.SentFill), TextContrast),
    AccentPair(AccentRole.SentText, AccentBackdrop.Of(AccentRole.SentInset), TextContrast),
    AccentPair(AccentRole.SentMuted, AccentBackdrop.Of(AccentRole.SentFill), TextContrast),
    AccentPair(AccentRole.SentMuted, AccentBackdrop.Of(AccentRole.SentInset), TextContrast),
    AccentPair(AccentRole.PillRing, AccentBackdrop.Of(AccentRole.PillFill), GraphicContrast),
    AccentPair(AccentRole.PillRing, AccentBackdrop.Page, GraphicContrast),
    AccentPair(AccentRole.PillCount, AccentBackdrop.Of(AccentRole.PillFill), TextContrast),
    AccentPair(AccentRole.StripRing, AccentBackdrop.Of(AccentRole.StripFill), GraphicContrast),
    AccentPair(AccentRole.StripRing, AccentBackdrop.StripSurface, GraphicContrast),
)

/** The repair moved [role] from tone [fromTone] to [toTone]. */
internal data class AccentRepair(val role: AccentRole, val fromTone: Int, val toTone: Int)

/**
 * How one appearance's roles were reached: the repairs made, and the pair that sent the set to the
 * fixed blue column, if one did. When [failedPair] is set, [roles] is the blue column and
 * [repairs] holds the moves made before it failed.
 */
internal data class AccentDerivation(
    val roles: AccentRoleSet,
    val repairs: List<AccentRepair>,
    val failedPair: AccentPair?,
)

/**
 * [deriveAccentRoles] with its working shown. Walks [AccentPairs] in order; when a pair is under its
 * minimum, moves the pair's first role one tone at a time away from what it is measured against
 * (darker if it is the darker of the two, lighter otherwise) and keeps the first tone that passes.
 * When the ladder ends first, or the move breaks a pair already walked, the whole appearance falls
 * back to the blue column.
 */
internal fun traceAccentRoles(palette: AccentPalette, isDark: Boolean): AccentDerivation {
    val tones = AccentRole.entries.associateWith { it.tone(isDark) }.toMutableMap()
    fun color(role: AccentRole): Color = palette.tone(tones.getValue(role))
    fun grounds(pair: AccentPair): List<Color> = when (val against = pair.against) {
        is AccentBackdrop.Of -> listOf(color(against.role))
        AccentBackdrop.Page -> if (isDark) DarkPageGrounds else LightPageGrounds
        AccentBackdrop.StripSurface -> if (isDark) DarkStripGrounds else LightStripGrounds
    }
    fun passes(pair: AccentPair): Boolean =
        grounds(pair).all { contrastRatio(color(pair.role), it) >= pair.minimum }

    val repairs = mutableListOf<AccentRepair>()
    val blue = if (isDark) BlueDarkRoles else BlueLightRoles
    AccentPairs.forEachIndexed { index, pair ->
        if (passes(pair)) return@forEachIndexed
        val fromTone = tones.getValue(pair.role)
        val start = color(pair.role)
        val ground = grounds(pair).minBy { contrastRatio(start, it) }
        val step = if (relativeLuminance(start) < relativeLuminance(ground)) -1 else 1
        var at = AccentPalette.Tones.indexOf(fromTone) + step
        while (at in AccentPalette.Tones.indices) {
            tones[pair.role] = AccentPalette.Tones[at]
            if (passes(pair)) break
            at += step
        }
        if (at !in AccentPalette.Tones.indices) {
            return AccentDerivation(blue, repairs.toList(), failedPair = pair)
        }
        repairs += AccentRepair(pair.role, fromTone, AccentPalette.Tones[at])
        val broken = AccentPairs.subList(0, index).firstOrNull { !passes(it) }
        if (broken != null) return AccentDerivation(blue, repairs.toList(), failedPair = broken)
    }

    val container = color(AccentRole.Container)
    val content = color(AccentRole.Content)
    val sentText = color(AccentRole.SentText)
    val sentMuted = color(AccentRole.SentMuted)
    val roles = AccentRoleSet(
        container = container,
        content = content,
        textContainer = container,
        textContent = content,
        sentFill = color(AccentRole.SentFill),
        sentInset = color(AccentRole.SentInset),
        sentText = sentText,
        sentMuted = sentMuted,
        pillFill = color(AccentRole.PillFill),
        pillRing = color(AccentRole.PillRing),
        pillCount = color(AccentRole.PillCount),
        stripFill = color(AccentRole.StripFill),
        stripRing = color(AccentRole.StripRing),
        quoteSnippet = sentMuted,
        quoteAmount = sentText,
        quoteToken = sentMuted,
    )
    return AccentDerivation(roles, repairs.toList(), failedPair = null)
}

/** WCAG 2.x contrast of two opaque colours, read at 8 bits per channel and left unrounded. */
internal fun contrastRatio(a: Color, b: Color): Double {
    val la = relativeLuminance(a) + 0.05
    val lb = relativeLuminance(b) + 0.05
    return max(la, lb) / min(la, lb)
}

/** WCAG 2.x relative luminance of [color]'s 8-bit sRGB channels; alpha is ignored. */
internal fun relativeLuminance(color: Color): Double {
    val argb = color.toArgb()
    fun linear(shift: Int): Double {
        val c = ((argb shr shift) and 0xFF) / 255.0
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
}

private const val TextContrast = 4.5
private const val GraphicContrast = 3.0

// The grounds the spec measures against. In dark a role must pass on both page greys.
private val LightPageGrounds = listOf(White)
private val DarkPageGrounds = listOf(Color(0xFF121212), Color(0xFF000000))
private val LightStripGrounds = listOf(White)
private val DarkStripGrounds = listOf(Color(0xFF303030))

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
