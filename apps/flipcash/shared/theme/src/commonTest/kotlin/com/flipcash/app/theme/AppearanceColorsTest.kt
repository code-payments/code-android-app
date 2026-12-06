package com.flipcash.app.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.flipcash.app.theme.internal.FlipcashDarkColors
import com.flipcash.app.theme.internal.FlipcashLightColors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The light sweep's colour pairs: each keeps, in dark, exactly the literal it replaced, so the dark
 * app does not move, and in light resolves to a role that reads on the light page.
 */
class AppearanceColorsTest {

    private val dark = FlipcashDarkColors
    private val light = FlipcashLightColors

    private fun hex(color: Color) = "#%08X".format(color.toArgb())

    private fun assertSame(expected: Color, actual: Color) =
        assertEquals(hex(expected), hex(actual))

    private fun contrast(foreground: Color, background: Color): Double {
        val fg = foreground.compositeOver(background).luminance() + 0.05
        val bg = background.luminance() + 0.05
        return maxOf(fg, bg) / minOf(fg, bg)
    }

    @Test
    fun `muted text keeps its dark literal`() {
        assertSame(Color(0x80FFFFFF), dark.textMuted())
        assertSame(Color.White.copy(alpha = 0.4f), dark.textMuted(darkAlpha = 0.4f))
        assertSame(Color(0x8CFFFFFF), dark.textMuted(darkAlpha = 0x8C / 255f))
    }

    @Test
    fun `muted text is secondary text in light and reads on the page and on a row`() {
        assertSame(light.textSecondary, light.textMuted())
        assertSame(light.textSecondary, light.textMuted(darkAlpha = 0.4f))
        val page = light.backgroundMain
        val row = light.backgroundRow.compositeOver(page)
        assertTrue(contrast(light.textMuted(), page) >= 4.5, "on the page")
        assertTrue(contrast(light.textMuted(), row) >= 4.5, "on a row")
    }

    @Test
    fun `hairlines keep their dark white and take the row separator in light`() {
        assertSame(Color.White.copy(alpha = 0.08f), dark.hairline(0.08f))
        assertSame(Color(0x33FFFFFF), dark.hairline(0.2f))
        assertSame(light.rowSeparator, light.hairline(0.08f))
        assertSame(light.rowSeparator, light.hairline(0.28f))
    }

    @Test
    fun `the frosted card tint keeps its dark value and frosts white in light`() {
        assertSame(Color(0xFF1C1C1D).copy(alpha = 0.62f), dark.frostedCardTint)
        assertSame(Color.White.copy(alpha = 0.8f), light.frostedCardTint)
    }

    @Test
    fun `the slots the sweep maps literals onto hold the literals' dark values`() {
        // White08, White10, White20 and the 10% border map onto these with no change in dark.
        assertSame(Color(0x14FFFFFF), dark.fillSubtle)
        assertSame(Color(0x1AFFFFFF), dark.fillControl)
        assertSame(Color(0x1AFFFFFF), dark.rowSeparator)
        assertSame(Color(0x33FFFFFF), dark.fillSelected)
        assertSame(Color(0xFF73EAA4), dark.textSuccess)
        // White05 (0x0C) moves to backgroundRow (0x0D), iOS's white at 5%: one step in 255.
        assertSame(Color(0x0DFFFFFF), dark.backgroundRow)
    }
}
