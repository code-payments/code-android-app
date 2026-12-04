package com.getcode.theme.bleed

import androidx.compose.runtime.Immutable

/**
 * The inputs of the Bleed palette for the dark and the light page. The defaults are the shared
 * tokens' `bleed.settings`, the values iOS tuned in the Recipes prototype for the dark page and its
 * "Tint" strength for the light one.
 */
@Immutable
data class BleedSettings(
    /** Scales the image's own chroma on the dark page, before the lightness-aware ceiling. */
    val saturation: Double = 1.2,
    /** The OKLab lightness the dark page is pulled toward. */
    val lightnessDark: Double = 0.1,
    /** How far toward [lightnessDark] the extracted colour moves, 0…1. */
    val lightnessPull: Double = 0.6,
    /** How strongly a near-neutral image drifts to a warm neutral, on both pages. */
    val neutralWarmth: Double = 1.0,
    /** Whether secondary, tertiary and body text on the dark page are vibrant (additive) rather than flat. */
    val vibrantText: Boolean = true,
    /** The opacity of vibrant secondary text. */
    val vibrantOpacity: Double = 0.6,
    /** Scales the image's own chroma on the light page, before [chromaCeilingLight]. */
    val saturationLight: Double = 0.8,
    /** The OKLab lightness the light page is pulled toward. */
    val lightnessLight: Double = 0.97,
    /** How far toward [lightnessLight] the extracted colour moves, 0…1. */
    val lightnessPullLight: Double = 0.7,
    /** The OKLab lightness the light page is held inside. */
    val lightnessRangeLight: ClosedFloatingPointRange<Double> = 0.91..0.97,
    /** The most chroma the light page keeps, so it reads as a tint of the image rather than a colour. */
    val chromaCeilingLight: Double = 0.03,
) {
    companion object {
        /** The tuned defaults. */
        val Default = BleedSettings()
    }
}
