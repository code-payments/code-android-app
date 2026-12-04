package com.getcode.theme

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.text.Paragraph
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontListFontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.ResourceFont
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The bundled Roboto on Android: one variable file, pinned to a true wght instance at 400, 500 and
 * 600, which every type role draws with. Drawn with Android's real text stack, each weight is its
 * own instance, and a request above 600 draws the 600 instance rather than a synthesized bold.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class RobotoFamilyTest {

    private val fonts = (PlatformFonts.roboto as FontListFontFamily).fonts.map { it as ResourceFont }

    @Test
    fun `each weight is a wght instance of the variable file, upright and italic`() {
        assertEquals(
            listOf(FontStyle.Normal, FontStyle.Italic).flatMap { style ->
                listOf(400, 500, 600).map { Triple(style, it, R.font.roboto_variable) }
            },
            fonts.map { Triple(it.style, it.weight.weight, it.resId) },
        )
        fonts.forEach { font ->
            val axes = font.variationSettings.settings.associate { it.axisName to it.toVariationValue(null) }
            val italic = if (font.style == FontStyle.Italic) mapOf("ital" to 1f) else emptyMap()
            assertEquals(mapOf("wght" to font.weight.weight.toFloat()) + italic, axes, "$font")
        }
    }

    @Test
    fun `every content role draws in the bundled Roboto at 400, 500 or 600`() {
        codeTypography.roles().forEach { (name, style) ->
            assertEquals(PlatformFonts.roboto, style.fontFamily, name)
            assertTrue(style.fontWeight?.weight in setOf(400, 500, 600), "$name: ${style.fontWeight}")
        }
    }

    @Test
    fun `400, 500 and 600 draw distinct instances, heavier each step`() {
        val regular = draw(FontWeight.Normal)
        val medium = draw(FontWeight.Medium)
        val semiBold = draw(FontWeight.SemiBold)

        assertTrue(regular.width < medium.width && medium.width < semiBold.width, "widths ${listOf(regular, medium, semiBold).map { it.width }}")
        assertTrue(regular.ink < medium.ink && medium.ink < semiBold.ink, "ink ${listOf(regular, medium, semiBold).map { it.ink }}")
    }

    @Test
    fun `a bold request draws the 600 instance, not a synthesized bold`() {
        val semiBold = draw(FontWeight.SemiBold)
        val bold = draw(FontWeight.Bold)

        assertEquals(semiBold.width, bold.width)
        assertContentEquals(semiBold.alpha, bold.alpha)
    }

    @Test
    fun `a light request draws the 400 instance`() {
        assertContentEquals(draw(FontWeight.Normal).alpha, draw(FontWeight.Light).alpha)
    }

    @Test
    fun `italic draws the italic instance`() {
        assertFalse(draw(FontWeight.Normal).alpha.contentEquals(draw(FontWeight.Normal, FontStyle.Italic).alpha))
    }

    private class Drawn(val width: Float, val alpha: IntArray) {
        val ink: Long get() = alpha.fold(0L) { sum, a -> sum + a }
    }

    private fun draw(weight: FontWeight, style: FontStyle = FontStyle.Normal): Drawn {
        val paragraph = Paragraph(
            text = SAMPLE,
            style = TextStyle(
                fontFamily = PlatformFonts.roboto,
                fontWeight = weight,
                fontStyle = style,
                fontSize = 32.sp,
                color = Color.Black,
            ),
            constraints = Constraints(maxWidth = 4096),
            density = Density(1f),
            fontFamilyResolver = createFontFamilyResolver(RuntimeEnvironment.getApplication()),
        )
        val bitmap = ImageBitmap(ceil(paragraph.maxIntrinsicWidth).toInt() + 8, ceil(paragraph.height).toInt() + 8)
        paragraph.paint(Canvas(bitmap))
        val pixels = bitmap.toPixelMap()
        val alpha = IntArray(pixels.width * pixels.height) { (pixels[it % pixels.width, it / pixels.width].alpha * 255).toInt() }
        return Drawn(paragraph.maxIntrinsicWidth, alpha)
    }

    private companion object {
        const val SAMPLE = "Hamburgefonstiv \$1,234.56"
    }
}
