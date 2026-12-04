package com.getcode.theme.bleed

import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The iOS app's own Bleed suite (`FlipcashTests/BleedPaletteTests.swift`): ten covers whose dark
 * page and control tint it pins, and the bounds it holds the light page to. A second check on the
 * port, independent of the generated fixtures.
 */
class BleedIosSuiteTest {

    private class Cover(val name: String, hex: Int, val darkBackground: BleedRgb, val darkControlTint: BleedRgb) {
        val rgb = BleedRgb(((hex shr 16) and 0xFF) / 255.0, ((hex shr 8) and 0xFF) / 255.0, (hex and 0xFF) / 255.0)
    }

    private val covers = listOf(
        Cover("navy", 0x1E2A4A, BleedRgb(0.016572175154691029, 0.047336197543280299, 0.18920150204773323), BleedRgb(0.084231090826810684, 0.14175717303743354, 0.31683897538310091)),
        Cover("sunset", 0xE07A3A, BleedRgb(0.34763713231356702, 0.14557464850887883, 0.0), BleedRgb(0.48491141226487228, 0.23865608510197689, 0.076148000559418033)),
        Cover("forest", 0x2F5D3A, BleedRgb(0.0, 0.14851712121259042, 0.0455444632418174), BleedRgb(0.0775326058730538, 0.2541994537425013, 0.12772068297737474)),
        Cover("rose", 0xE8A0B8, BleedRgb(0.4185169648871212, 0.13242612746860563, 0.25277207789999079), BleedRgb(0.56468718879308022, 0.21947721496598582, 0.35916880773018511)),
        Cover("night", 0x151515, BleedRgb(0.058802088014863023, 0.028110247336900658, 0.0023539884462891202), BleedRgb(0.15414855768298574, 0.11277336046281916, 0.054376784314334438)),
        Cover("sky", 0x7FB6E8, BleedRgb(0.0, 0.25278870323851205, 0.42541174680210564), BleedRgb(0.0875501040169471, 0.36300152151861148, 0.57256441996516683)),
        Cover("sand", 0xCDB894, BleedRgb(0.32542297992324426, 0.24084237104835149, 0.074714619442483671), BleedRgb(0.44752409746581884, 0.34484740989705887, 0.15157325477395908)),
        Cover("plum", 0x5B2A5E, BleedRgb(0.17455562236492236, 0.0, 0.18777721141422998), BleedRgb(0.2935757841401076, 0.081132902161967752, 0.30817319609636323)),
        Cover("nearBlack", 0x050505, BleedRgb(0.04323663359528352, 0.017520263178749843, 0.0), BleedRgb(0.13667079665082985, 0.095941034315598417, 0.041168422107146142)),
        Cover("nearWhite", 0xFAFAFA, BleedRgb(0.3734533328799633, 0.33154633968286457, 0.27557850895515568), BleedRgb(0.49195598271821778, 0.4413185599997122, 0.37379537533180762)),
    )

    @Test
    fun `the dark page and control tint match the values iOS pins`() {
        val mismatches = covers.flatMap { cover ->
            val palette = BleedPalette.of(cover.rgb, BleedSettings.Default, isDark = true)
            val page = palette.backgroundRgb!!
            listOfNotNull(
                "${cover.name} page: $page, iOS ${cover.darkBackground}".takeUnless { page.near(cover.darkBackground, 1e-7) },
                "${cover.name} control: ${palette.controlTint}, iOS ${cover.darkControlTint}".takeUnless { palette.controlTint.near(cover.darkControlTint) },
            )
        }
        assertTrue(mismatches.isEmpty(), mismatches.joinToString("\n"))
    }

    @Test
    fun `the light page stays inside the bounds iOS holds it to`() {
        val failures = covers.flatMap { cover ->
            val page = BleedPalette.of(cover.rgb, BleedSettings.Default, isDark = false).backgroundRgb!!
            val lab = OkLab.of(page)
            listOfNotNull(
                "${cover.name} lightness ${lab.l}".takeUnless { lab.l in (0.91 - GAMUT_SLACK)..(0.97 + GAMUT_SLACK) },
                "${cover.name} chroma ${lab.chroma}".takeUnless { lab.chroma <= 0.03 + GAMUT_SLACK },
                "${cover.name} ink contrast".takeUnless { BleedRgb.Black.contrast(page) >= 4.5 },
            )
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    private fun BleedRgb.near(other: BleedRgb, tolerance: Double) =
        abs(red - other.red) <= tolerance && abs(green - other.green) <= tolerance && abs(blue - other.blue) <= tolerance

    // A Compose colour holds each channel to the nearest 255th.
    private fun Color.near(other: BleedRgb) =
        abs(red - other.red) <= HALF_STEP && abs(green - other.green) <= HALF_STEP && abs(blue - other.blue) <= HALF_STEP

    private companion object {
        /** iOS's slack for the gamut search's clamp. */
        const val GAMUT_SLACK = 0.0005
        const val HALF_STEP = 0.5 / 255 + 1e-4
    }
}
