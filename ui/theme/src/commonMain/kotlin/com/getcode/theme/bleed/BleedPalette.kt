package com.getcode.theme.bleed

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.getcode.theme.ColorScheme
import com.getcode.theme.LocalCodeColors
import java.math.BigDecimal
import kotlin.math.max
import kotlin.math.min

/**
 * Colours for content that sits on an image's Bleed colour: the page (deep in dark, a pale tint in
 * light) plus text and control colours chosen for contrast on it. Read it with [BleedPalette.current]
 * inside a [ProvideBleedPalette] subtree.
 */
@Immutable
@ConsistentCopyVisibility
data class BleedPalette internal constructor(
    /** The page fill: the image's bottom-edge colour, deep enough for white text in dark and pale enough for ink in light. */
    val background: Color,
    /** Primary text on [background]: white in dark, ink in light. */
    val primaryText: Color,
    /** Secondary text as a flat colour, for runs that can't take a blend mode; prefer [secondaryStyle]. */
    val secondaryText: Color,
    /** Paragraph text as a flat colour; prefer [bodyStyle]. */
    val bodyText: Color,
    /** Secondary text on the page, vibrant where it keeps 3:1, else flat at 4.5:1. */
    val secondaryStyle: BleedTextStyle,
    /** Quieter labels than secondary, such as a caption under a value; vibrant or flat, at least 3:1. */
    val tertiaryStyle: BleedTextStyle,
    /** Paragraph text on the page; vibrant or flat, at least 4.5:1. */
    val bodyStyle: BleedTextStyle,
    /** Secondary text on a surface filled with [controlTint], solved against the tint rather than the page. */
    val controlSecondaryStyle: BleedTextStyle,
    /** Hairlines and dividers on [background]. */
    val hairline: Color,
    /** A tint of [background] a step off the page (lifted in dark, darkened in light) for cards and pills over it. */
    val controlTint: Color,
    /** The label colour for controls filled with [controlTint]. */
    val controlLabel: Color,
    /** Whether the palette was built for the dark appearance, which content on the page renders in. */
    val isDark: Boolean,
    /** The resolved page colour; `null` for the placeholder. */
    internal val backgroundRgb: BleedRgb?,
) {
    /** Whether the palette was derived from an image rather than being the placeholder. */
    val isResolved: Boolean
        get() = backgroundRgb != null

    companion object {

        /** The palette of the nearest [ProvideBleedPalette], or the placeholder for the current scheme outside one. */
        val current: BleedPalette
            @Composable
            @ReadOnlyComposable
            get() = LocalBleedPalette.current ?: placeholder(LocalCodeColors.current)

        /**
         * The palette while an image's colour is still being computed, or when there is no image: the
         * app's own page and text colours from [colors].
         */
        fun placeholder(colors: ColorScheme): BleedPalette = BleedPalette(
            background = colors.backgroundMain,
            primaryText = colors.textMain,
            secondaryText = colors.textSecondary,
            bodyText = colors.textMain,
            secondaryStyle = BleedTextStyle(colors.textSecondary),
            tertiaryStyle = BleedTextStyle(colors.textPlaceholder),
            bodyStyle = BleedTextStyle(colors.textMain),
            controlSecondaryStyle = BleedTextStyle(colors.textSecondary),
            hairline = colors.rowSeparator,
            controlTint = colors.backgroundRow,
            controlLabel = colors.textMain,
            isDark = colors.isDark,
            backgroundRgb = null,
        )

        /** Builds the palette for an extracted Bleed colour in the dark or the light appearance. */
        internal fun of(base: BleedRgb, settings: BleedSettings, isDark: Boolean): BleedPalette =
            if (isDark) dark(base, settings) else light(base, settings)

        /** Each colour [fraction] of the way from [start] to [stop]. */
        internal fun lerp(start: BleedPalette, stop: BleedPalette, fraction: Float): BleedPalette = BleedPalette(
            background = lerp(start.background, stop.background, fraction),
            primaryText = lerp(start.primaryText, stop.primaryText, fraction),
            secondaryText = lerp(start.secondaryText, stop.secondaryText, fraction),
            bodyText = lerp(start.bodyText, stop.bodyText, fraction),
            secondaryStyle = BleedTextStyle.lerp(start.secondaryStyle, stop.secondaryStyle, fraction),
            tertiaryStyle = BleedTextStyle.lerp(start.tertiaryStyle, stop.tertiaryStyle, fraction),
            bodyStyle = BleedTextStyle.lerp(start.bodyStyle, stop.bodyStyle, fraction),
            controlSecondaryStyle = BleedTextStyle.lerp(start.controlSecondaryStyle, stop.controlSecondaryStyle, fraction),
            hairline = lerp(start.hairline, stop.hairline, fraction),
            controlTint = lerp(start.controlTint, stop.controlTint, fraction),
            controlLabel = lerp(start.controlLabel, stop.controlLabel, fraction),
            isDark = stop.isDark,
            backgroundRgb = stop.backgroundRgb,
        )

        /** The deep page under white text. */
        private fun dark(base: BleedRgb, settings: BleedSettings): BleedPalette {
            val background = adjustedBackground(base, settings)
            val text = BleedRgb.White
            val onBackground = textStyles(text, background, settings)
            // Controls: a lifted pill with a touch more chroma, unless that would drop the label
            // below 4.5:1, in which case the pill moves the other way.
            val tint = controlTint(OkLab.of(background), text)
            // Text on a surface filled with that tint is solved against the tint, not the page.
            val onTint = textStyles(text, tint, settings)
            return BleedPalette(
                background = background.color,
                primaryText = text.color,
                secondaryText = onBackground.flatSecondary.color,
                bodyText = onBackground.flatBody.color,
                secondaryStyle = onBackground.secondary,
                tertiaryStyle = onBackground.tertiary,
                bodyStyle = onBackground.body,
                controlSecondaryStyle = onTint.secondary,
                hairline = text.color.copy(alpha = DARK_HAIRLINE_OPACITY),
                controlTint = tint.color,
                controlLabel = text.color,
                isDark = true,
                backgroundRgb = background,
            )
        }

        /** The pale page under ink: flat text only, since an additive blend could only wash it out. */
        private fun light(base: BleedRgb, settings: BleedSettings): BleedPalette {
            val background = adjustedLightBackground(base, settings)
            val text = BleedRgb.Black
            val onBackground = lightTextStyles(text, background)
            val tint = lightControlTint(OkLab.of(background))
            val onTint = lightTextStyles(text, tint)
            return BleedPalette(
                background = background.color,
                primaryText = text.color,
                secondaryText = onBackground.flatSecondary.color,
                bodyText = onBackground.flatBody.color,
                secondaryStyle = onBackground.secondary,
                tertiaryStyle = onBackground.tertiary,
                bodyStyle = onBackground.body,
                controlSecondaryStyle = onTint.secondary,
                hairline = text.color.copy(alpha = LIGHT_HAIRLINE_OPACITY),
                controlTint = tint.color,
                controlLabel = text.color,
                isDark = false,
                backgroundRgb = background,
            )
        }

        private class TextStyles(
            val secondary: BleedTextStyle,
            val tertiary: BleedTextStyle,
            val body: BleedTextStyle,
            val flatSecondary: BleedTextStyle,
            val flatBody: BleedTextStyle,
        )

        /**
         * The text styles for [text] on [surface]: vibrant where it stays legible (3:1 for secondary
         * and tertiary metadata, 4.5:1 for body paragraphs), else flat at the lowest opacity that does.
         */
        private fun textStyles(text: BleedRgb, surface: BleedRgb, settings: BleedSettings): TextStyles {
            val flatSecondary = flat(text, flatOpacity(text, surface, SECONDARY_OPACITY_FLOOR, minimumContrast = 4.5))
            val flatTertiary = flat(text, flatOpacity(text, surface, TERTIARY_OPACITY_FLOOR, minimumContrast = 3.0))
            val flatBody = flat(text, flatOpacity(text, surface, BODY_OPACITY_FLOOR, step = 0.05, minimumContrast = 4.5))

            var vibrantSecondary: BleedTextStyle? = null
            var vibrantTertiary: BleedTextStyle? = null
            var vibrantBody: BleedTextStyle? = null
            if (settings.vibrantText) {
                val opacity = settings.vibrantOpacity
                vibrantSecondary = vibrantStyle(text, surface, sequenceOf(opacity), minimumContrast = 3.0)
                // Tertiary starts quieter than secondary and climbs back toward it until it reads.
                vibrantTertiary = vibrantStyle(
                    text,
                    surface,
                    strideUntil(opacity * VIBRANT_TERTIARY_SCALE, opacity, 0.02) + opacity,
                    minimumContrast = 3.0,
                )
                // Body copy starts a step above secondary and climbs until it reaches 4.5:1.
                vibrantBody = vibrantStyle(
                    text,
                    surface,
                    strideThrough(min(opacity + VIBRANT_BODY_LIFT, 1.0), 1.0, 0.02),
                    minimumContrast = 4.5,
                )
            }
            return TextStyles(
                secondary = vibrantSecondary ?: flatSecondary,
                tertiary = vibrantTertiary ?: flatTertiary,
                body = vibrantBody ?: flatBody,
                flatSecondary = flatSecondary,
                flatBody = flatBody,
            )
        }

        /** Flat [text] styles on a light [surface], each at the lowest opacity from its floor that keeps its contrast. */
        private fun lightTextStyles(text: BleedRgb, surface: BleedRgb): TextStyles {
            val secondary = flat(text, flatOpacity(text, surface, LIGHT_SECONDARY_OPACITY_FLOOR, minimumContrast = 4.5))
            val tertiary = flat(text, flatOpacity(text, surface, TERTIARY_OPACITY_FLOOR, minimumContrast = 3.0))
            val body = flat(text, flatOpacity(text, surface, BODY_OPACITY_FLOOR, step = 0.05, minimumContrast = 4.5))
            return TextStyles(secondary, tertiary, body, flatSecondary = secondary, flatBody = body)
        }

        private fun flat(text: BleedRgb, opacity: Double) = BleedTextStyle(text.color.copy(alpha = opacity.toFloat()))

        /**
         * The lowest opacity from [floor] up (in [step]s) at which [text] keeps [minimumContrast]
         * against [background] when composited normally; 1 if none does.
         */
        private fun flatOpacity(
            text: BleedRgb,
            background: BleedRgb,
            floor: Double,
            step: Double = 0.02,
            minimumContrast: Double,
        ): Double = strideThrough(floor, 1.0, step).firstOrNull { opacity ->
            background.blended(text, opacity).contrast(background) >= minimumContrast
        } ?: 1.0

        /**
         * Vibrant [text] at the first of [opacities] whose effective colour, the additive result on
         * [background], keeps [minimumContrast]; `null` if none does.
         */
        private fun vibrantStyle(
            text: BleedRgb,
            background: BleedRgb,
            opacities: Sequence<Double>,
            minimumContrast: Double,
        ): BleedTextStyle? = opacities
            .firstOrNull { background.plusLighter(text, it).contrast(background) >= minimumContrast }
            ?.let { BleedTextStyle(text.color.copy(alpha = it.toFloat()), vibrant = true) }

        private fun controlTint(lab: OkLab, text: BleedRgb): BleedRgb {
            val step = 0.1
            for (delta in doubleArrayOf(step, -step * 0.8)) {
                val candidate = OkLab.lch(
                    lightness = (lab.l + delta).coerceIn(0.0, 1.0),
                    chroma = lab.chroma * 1.15,
                    hue = lab.hue,
                ).gamutMapped()
                if (candidate.contrast(text) >= 4.5) return candidate
            }
            return OkLab.lch(lab.l, lab.chroma * 1.15, lab.hue).gamutMapped()
        }

        /** The light page's card and pill surface: the page a step darker, its hue and chroma kept. */
        private fun lightControlTint(lab: OkLab): BleedRgb =
            OkLab.lch(max(lab.l - LIGHT_CONTROL_DARKENING, 0.0), lab.chroma, lab.hue).gamutMapped()

        /**
         * The chroma and hue of an extracted colour with a near-neutral drifted to a gentle warm
         * neutral, blended in a/b space so a cool gray drifts straight to warm instead of swinging
         * through pink. The same in both appearances.
         */
        private fun warmedChromaAndHue(lab: OkLab, settings: BleedSettings): Pair<Double, Double> {
            var chroma = lab.chroma
            var hue = lab.hue
            if (settings.neutralWarmth > 0 && chroma < NEUTRAL_CHROMA_THRESHOLD) {
                val neutrality = 1 - chroma / NEUTRAL_CHROMA_THRESHOLD
                val amount = min(1.0, neutrality * settings.neutralWarmth)
                val warm = OkLab.lch(lab.l, 0.022 * settings.neutralWarmth, WARM_NEUTRAL_HUE)
                val blended = OkLab(
                    l = lab.l,
                    a = lab.a + (warm.a - lab.a) * amount,
                    b = lab.b + (warm.b - lab.b) * amount,
                )
                chroma = blended.chroma
                hue = blended.hue
            }
            return chroma to hue
        }

        /**
         * The deep page for an extracted colour: near-neutrals warmed, lightness pulled toward the
         * dark target, chroma boosted under a lightness-aware ceiling.
         */
        internal fun adjustedBackground(base: BleedRgb, settings: BleedSettings): BleedRgb {
            val lab = OkLab.of(base)
            val (warmedChroma, hue) = warmedChromaAndHue(lab, settings)
            // Lightness moves only part of the way to the target: the page must continue the image
            // tonally or the seam shows as a fog band.
            var lightness = lab.l + (settings.lightnessDark - lab.l) * settings.lightnessPull.coerceIn(0.0, 1.0)
            // Guard rails: deep enough for white text and to hand off into the dark page.
            lightness = lightness.coerceIn(0.12, 0.55)
            // Saturation, with a loose lightness-aware ceiling so deep tones don't turn neon.
            val chroma = min(warmedChroma * settings.saturation, 0.06 + 0.4 * lightness)
            return OkLab.lch(lightness, chroma, hue).gamutMapped()
        }

        /**
         * The light page for an extracted colour: near-neutrals warmed as on the dark page, lightness
         * pulled toward the light target and held in its range, chroma scaled under a flat ceiling so
         * the page reads as a tint of the image rather than a colour.
         */
        internal fun adjustedLightBackground(base: BleedRgb, settings: BleedSettings): BleedRgb {
            val lab = OkLab.of(base)
            val (warmedChroma, hue) = warmedChromaAndHue(lab, settings)
            val range = settings.lightnessRangeLight
            val pulled = lab.l + (settings.lightnessLight - lab.l) * settings.lightnessPullLight.coerceIn(0.0, 1.0)
            val lightness = min(max(pulled, range.start), range.endInclusive)
            val chroma = min(warmedChroma * settings.saturationLight, settings.chromaCeilingLight)
            return OkLab.lch(lightness, chroma, hue).gamutMapped()
        }

        /**
         * Swift's floating-point stride value: `start + index·step` rounded once, as its fused
         * multiply-add does, so the opacity ladders end exactly where iOS's do.
         */
        private fun strideValue(start: Double, step: Double, index: Int): Double =
            BigDecimal(start).add(BigDecimal(step).multiply(BigDecimal(index))).toDouble()

        /** `stride(from:through:by:)` for a positive [step]. */
        private fun strideThrough(from: Double, through: Double, step: Double): Sequence<Double> =
            generateSequence(0) { it + 1 }.map { strideValue(from, step, it) }.takeWhile { it <= through }

        /** `stride(from:to:by:)` for a positive [step]. */
        private fun strideUntil(from: Double, until: Double, step: Double): Sequence<Double> =
            generateSequence(0) { it + 1 }.map { strideValue(from, step, it) }.takeWhile { it < until }

        /** The warm hue near-neutral images drift to, so a white plate or gray stone reads as a soft taupe. */
        private const val WARM_NEUTRAL_HUE = 75.0
        private const val NEUTRAL_CHROMA_THRESHOLD = 0.04
        private const val SECONDARY_OPACITY_FLOOR = 0.72
        /** Tertiary is held to 3:1 rather than 4.5:1. */
        private const val TERTIARY_OPACITY_FLOOR = 0.5
        private const val BODY_OPACITY_FLOOR = 0.8
        /** Vibrant tertiary text starts at this fraction of the vibrant secondary opacity. */
        private const val VIBRANT_TERTIARY_SCALE = 0.75
        /** Vibrant body text starts this much above the vibrant secondary opacity. */
        private const val VIBRANT_BODY_LIFT = 0.1
        private const val DARK_HAIRLINE_OPACITY = 0.18f
        private const val LIGHT_SECONDARY_OPACITY_FLOOR = 0.65
        private const val LIGHT_HAIRLINE_OPACITY = 0.1f
        /** How much darker than the light page, in OKLab lightness, its cards and pills are. */
        private const val LIGHT_CONTROL_DARKENING = 0.04
    }
}

/** The palette [ProvideBleedPalette] provides; `null` outside one. Read it through [BleedPalette.current]. */
val LocalBleedPalette = compositionLocalOf<BleedPalette?> { null }
