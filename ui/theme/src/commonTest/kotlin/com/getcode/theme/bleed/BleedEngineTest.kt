package com.getcode.theme.bleed

import androidx.compose.ui.graphics.Color
import com.getcode.theme.CodeDefaultColorScheme
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Kotlin Bleed engine against fixtures generated from the iOS engine
 * (`scripts/bleed-fixtures/generate.sh`): the same pixels give the same colour, and the same colour
 * gives the same palette in both appearances.
 */
class BleedEngineTest {

    @Test
    fun `a cover sampled 1-to-1 extracts the colour iOS extracts`() =
        assertMatchesIos(BleedFixtures.extractions.filter { it.exact })

    @Test
    fun `a downscaled cover extracts within a step of iOS`() =
        // Android box-filters the strip where Core Graphics interpolates, so the sample differs
        // slightly; the cluster it settles on does not.
        assertMatchesIos(BleedFixtures.extractions.filter { !it.exact && it.alpha == "opaque" })

    @Test
    fun `a translucent cover composites over black as iOS draws it`() =
        assertMatchesIos(BleedFixtures.extractions.filter { it.alpha != "opaque" })

    @Test
    fun `an empty image has no colour`() {
        assertNull(BleedColorExtractor.extract(IntArray(0), 0, 0))
        assertNull(BleedColorExtractor.extract(IntArray(4), 4, 4))
    }

    @Test
    fun `every palette matches iOS in both appearances`() {
        val mismatches = mutableListOf<String>()
        for (fixture in BleedFixtures.palettes) {
            val settings = BleedFixtureCovers.settings.getValue(fixture.settings)
            val base = BleedRgb(fixture.base[0], fixture.base[1], fixture.base[2])
            val palette = BleedPalette.of(base, settings, fixture.isDark)
            val label = "${fixture.name} (${if (fixture.isDark) "dark" else "light"}, ${fixture.settings})"

            fun check(role: String, actual: Color, expected: FloatArray) {
                if (!actual.near(expected)) mismatches += "$label $role: ${actual.rgba()}, iOS ${expected.toList()}"
            }
            fun check(role: String, actual: BleedTextStyle, expected: Style) {
                check(role, actual.color, expected.rgba)
                if (actual.vibrant != expected.vibrant) mismatches += "$label $role vibrant: ${actual.vibrant}, iOS ${expected.vibrant}"
            }

            if (!palette.backgroundRgb!!.near(fixture.background, 1e-9)) {
                mismatches += "$label background: ${palette.backgroundRgb}, iOS ${fixture.background.toList()}"
            }
            check("primaryText", palette.primaryText, fixture.primaryText)
            check("secondaryText", palette.secondaryText, fixture.secondaryText)
            check("bodyText", palette.bodyText, fixture.bodyText)
            check("secondaryStyle", palette.secondaryStyle, fixture.secondaryStyle)
            check("tertiaryStyle", palette.tertiaryStyle, fixture.tertiaryStyle)
            check("bodyStyle", palette.bodyStyle, fixture.bodyStyle)
            check("controlSecondaryStyle", palette.controlSecondaryStyle, fixture.controlSecondaryStyle)
            check("hairline", palette.hairline, fixture.hairline)
            check("controlTint", palette.controlTint, fixture.controlTint)
            check("controlLabel", palette.controlLabel, fixture.controlLabel)
            assertEquals(fixture.isDark, palette.isDark)
            assertTrue(palette.isResolved)
        }
        assertTrue(mismatches.isEmpty(), "${mismatches.size} mismatches:\n" + mismatches.joinToString("\n"))
    }

    @Test
    fun `the dark page carries white text at 4·5 to 1 and the light page carries ink`() {
        val bases = BleedFixtures.palettes.map { BleedRgb(it.base[0], it.base[1], it.base[2]) }.distinct()
        for (base in bases) {
            val dark = BleedPalette.of(base, BleedSettings.Default, isDark = true).backgroundRgb!!
            val light = BleedPalette.of(base, BleedSettings.Default, isDark = false).backgroundRgb!!
            assertTrue(dark.contrast(BleedRgb.White) >= 4.5, "dark $base → $dark")
            assertTrue(light.contrast(BleedRgb.Black) >= 4.5, "light $base → $light")
        }
    }

    @Test
    fun `smootherstep matches iOS`() {
        for ((t, expected) in BleedFixtures.smootherstep) {
            assertEquals(expected, EasedStops.smootherstep(t), 1e-15, "t = $t")
        }
    }

    @Test
    fun `eased stops ramp from clear to the colour over the range`() {
        val color = Color(0.2f, 0.4f, 0.6f)
        val full = EasedStops.fade(color)
        assertEquals(15, full.size)
        assertEquals(0f to 0f, full.first().first to full.first().second.alpha)
        assertEquals(1f to 1f, full.last().first to full.last().second.alpha)
        assertTrue(full.toList().zipWithNext().all { (a, b) -> a.first < b.first && a.second.alpha <= b.second.alpha })

        val inset = EasedStops.fade(color, start = 0.25f, end = 0.75f, count = 4)
        assertEquals(listOf(0f, 0.25f, 0.375f, 0.5f, 0.625f, 0.75f, 1f), inset.map { it.first })
        assertEquals(0f, inset[1].second.alpha)
        assertEquals(color, inset.last().second)
    }

    @Test
    fun `the placeholder is the scheme's own page`() {
        val placeholder = BleedPalette.placeholder(CodeDefaultColorScheme)
        assertEquals(false, placeholder.isResolved)
        assertEquals(CodeDefaultColorScheme.backgroundMain, placeholder.background)
        assertEquals(CodeDefaultColorScheme.textPlaceholder, placeholder.tertiaryStyle.color)
    }

    @Test
    fun `lerp lands on its ends`() {
        val from = BleedPalette.of(BleedRgb(0.9, 0.2, 0.1), BleedSettings.Default, isDark = true)
        val to = BleedPalette.of(BleedRgb(0.1, 0.3, 0.9), BleedSettings.Default, isDark = true)
        assertEquals(from.background, BleedPalette.lerp(from, to, 0f).background)
        assertEquals(to, BleedPalette.lerp(from, to, 1f))
    }

    private fun assertMatchesIos(fixtures: List<ExtractionFixture>) {
        assertTrue(fixtures.isNotEmpty())
        val mismatches = fixtures.mapNotNull { it.mismatch(BleedColorExtractor.extract(it.pixels, it.width, it.height)) }
        assertTrue(mismatches.isEmpty(), mismatches.joinToString("\n"))
    }

    private fun BleedRgb.near(expected: DoubleArray, tolerance: Double) =
        abs(red - expected[0]) <= tolerance && abs(green - expected[1]) <= tolerance && abs(blue - expected[2]) <= tolerance

    private fun Color.rgba() = listOf(red, green, blue, alpha)

    private fun Color.near(expected: FloatArray) = rgba().zip(expected.toList()).all { (a, b) -> abs(a - b) <= COLOR_TOLERANCE }

    private companion object {
        /**
         * A Compose sRGB colour packs each channel into 8 bits, so it holds iOS's value to the
         * nearest 255th. That still tells the 0.02 opacity steps (five 255ths) apart.
         */
        const val COLOR_TOLERANCE = 0.5f / 255 + 1e-4f
    }
}
