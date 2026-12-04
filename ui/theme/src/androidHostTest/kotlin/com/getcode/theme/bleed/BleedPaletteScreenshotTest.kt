package com.getcode.theme.bleed

import android.graphics.Bitmap
import androidx.compose.animation.core.EaseOut
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.text.Paragraph
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import com.getcode.theme.CodeDefaultColorScheme
import com.getcode.theme.PlatformFonts
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Bleed engine on Android's real graphics stack: it reads covers through `ImageBitmap`, and a
 * harness draws each fixture cover melting into its page with the palette's text, hairline and
 * control on it, in both appearances. The sheets go to `build/screenshots/` for review; the pixel
 * checks hold the page and the melt to the palette. No screen adopts the engine yet.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class BleedPaletteScreenshotTest {

    @Test
    fun `an Android bitmap extracts the colour iOS extracts`() {
        val mismatches = BleedFixtureCovers.imageBitmapFixtures.mapNotNull { fixture ->
            val bitmap = Bitmap.createBitmap(fixture.pixels, fixture.width, fixture.height, Bitmap.Config.ARGB_8888)
            fixture.mismatch(BleedColorExtractor.extractBlocking(bitmap.asImageBitmap())).also { bitmap.recycle() }
        }
        assertTrue(mismatches.isEmpty(), mismatches.joinToString("\n"))
    }

    @Test
    fun `a cover that can't be read in place is drawn down before it is copied`() {
        // Robolectric has no hardware bitmaps, so this drives the copy a hardware bitmap gets directly.
        val fixtures = BleedFixtures.imageExtractions.filter { it.width > BleedColorExtractor.READ_WIDTH }
        val mismatches = fixtures.mapNotNull { fixture ->
            val cover = Bitmap.createBitmap(fixture.pixels, fixture.width, fixture.height, Bitmap.Config.ARGB_8888)
            val copy = cover.softwareCopy(BleedColorExtractor.READ_WIDTH)
            cover.recycle()
            assertEquals(Bitmap.Config.ARGB_8888, copy.config)
            assertEquals(BleedColorExtractor.READ_WIDTH, copy.width)
            fixture.mismatch(BleedColorExtractor.extractBlocking(copy.asImageBitmap()))
        }
        assertTrue(fixtures.any { it.width * it.height >= 12_000_000 })
        assertTrue(mismatches.isEmpty(), mismatches.joinToString("\n"))
    }

    @Test
    fun `dark sheet`() = sheet(isDark = true)

    @Test
    fun `light sheet`() = sheet(isDark = false)

    private fun sheet(isDark: Boolean) {
        val covers = BleedFixtures.extractions.filter { it.exact }
        val image = ImageBitmap(COLUMNS * CARD_WIDTH, ((covers.size + COLUMNS - 1) / COLUMNS) * CARD_HEIGHT)
        val canvas = Canvas(image)
        val checks = mutableListOf<String>()
        covers.forEachIndexed { index, fixture ->
            val origin = Offset((index % COLUMNS) * CARD_WIDTH.toFloat(), (index / COLUMNS) * CARD_HEIGHT.toFloat())
            val cover = Bitmap.createBitmap(fixture.pixels, fixture.width, fixture.height, Bitmap.Config.ARGB_8888).asImageBitmap()
            val palette = BleedPalette.of(BleedColorExtractor.extractBlocking(cover)!!, BleedSettings.Default, isDark)
            card(canvas, origin, fixture.name, cover, palette)

            val pixels = image.toPixelMap()
            fun at(x: Int, y: Int) = pixels[origin.x.toInt() + x, origin.y.toInt() + y]
            if (!at(CARD_WIDTH - 4, CARD_HEIGHT - 4).near(palette.background)) {
                checks += "${fixture.name}: page ${at(CARD_WIDTH - 4, CARD_HEIGHT - 4)}, palette ${palette.background}"
            }
            // The right edge clears the text, which wraps 16 dp short of it.
            if (!at(CARD_WIDTH - 4, COVER_HEIGHT - 1).near(palette.background)) {
                checks += "${fixture.name}: melt ends ${at(CARD_WIDTH - 4, COVER_HEIGHT - 1)}, palette ${palette.background}"
            }
        }
        save(image, "bleed_palette_${if (isDark) "dark" else "light"}")
        assertTrue(checks.isEmpty(), checks.joinToString("\n"))
    }

    /**
     * The palette's states one cell at a time: the placeholder before a colour resolves, and three
     * covers in both appearances at font scale 1 and 2, laid out so larger text pushes the
     * hairline and control down rather than over them.
     */
    @Test
    fun `state cells`() {
        val covers = listOf("solidTeal", "whitePlate", "pinkNeon").map { name -> BleedFixtures.extractions.first { it.exact && it.name == name } }
        for (isDark in listOf(true, false)) for (fontScale in listOf(1f, 2f)) {
            val suffix = "${if (isDark) "dark" else "light"}_fs${fontScale.toInt()}"
            stateCell("bleed_state_placeholder_$suffix", "Resolving…", null, flipcashPlaceholder(isDark), fontScale)
            for (fixture in covers) {
                val cover = Bitmap.createBitmap(fixture.pixels, fixture.width, fixture.height, Bitmap.Config.ARGB_8888).asImageBitmap()
                val palette = BleedPalette.of(BleedColorExtractor.extractBlocking(cover)!!, BleedSettings.Default, isDark)
                stateCell("bleed_state_${fixture.name}_$suffix", fixture.name, cover, palette, fontScale)
            }
        }
    }

    /**
     * A page switching from one cached colour to another in place, frame by frame: A crossfades over
     * the 0.25 s ease-out a resolve uses; B cuts, as [ProvideBleedPalette] and iOS do.
     */
    @Test
    fun `cached switch frames`() {
        val (from, to) = listOf("solidTeal", "pinkNeon").map { name ->
            val fixture = BleedFixtures.extractions.first { it.exact && it.name == name }
            val cover = Bitmap.createBitmap(fixture.pixels, fixture.width, fixture.height, Bitmap.Config.ARGB_8888).asImageBitmap()
            cover to BleedPalette.of(BleedColorExtractor.extractBlocking(cover)!!, BleedSettings.Default, isDark = true)
        }
        stateCell("bleed_switch_before", "solidTeal", from.first, from.second, 1f)
        for (ms in listOf(0, 60, 125, 190, 250)) {
            val faded = BleedPalette.lerp(from.second, to.second, EaseOut.transform(ms / 250f))
            stateCell("bleed_switch_A_${ms}ms", "pinkNeon", to.first, faded, 1f)
            stateCell("bleed_switch_B_${ms}ms", "pinkNeon", to.first, to.second, 1f)
        }
    }

    /**
     * The placeholder the app draws: [BleedPalette.placeholder]'s mapping applied to the roles
     * FlipcashDarkColors and FlipcashLightColors set, since that theme module is out of reach here.
     */
    private fun flipcashPlaceholder(isDark: Boolean): BleedPalette {
        val ground = if (isDark) Color(0xFF121212) else Color.White
        val text = if (isDark) Color.White else Color.Black
        val secondary = if (isDark) Color(0xFF7B7B7B) else Color(0xFF606065)
        val placeholder = if (isDark) Color(0xFF4E4E4E) else Color(0xFFAAAAAE)
        return BleedPalette.placeholder(CodeDefaultColorScheme).copy(
            background = ground,
            primaryText = text,
            secondaryText = secondary,
            bodyText = text,
            secondaryStyle = BleedTextStyle(secondary),
            tertiaryStyle = BleedTextStyle(placeholder),
            bodyStyle = BleedTextStyle(text),
            controlSecondaryStyle = BleedTextStyle(secondary),
            hairline = if (isDark) Color(0x1AFFFFFF) else Color(0x4A3C3C43),
            controlTint = if (isDark) Color(0x0DFFFFFF) else Color(0x14747480),
            controlLabel = text,
            isDark = isDark,
        )
    }

    private fun stateCell(file: String, title: String, cover: ImageBitmap?, palette: BleedPalette, fontScale: Float) {
        val density = Density(1f, fontScale)
        val image = ImageBitmap(STATE_WIDTH, 1200)
        val canvas = Canvas(image)
        CanvasDrawScope().draw(density, LayoutDirection.Ltr, canvas, Size(STATE_WIDTH.toFloat(), 1200f)) {
            drawRect(palette.background)
            if (cover != null) {
                drawImage(cover, dstSize = IntSize(STATE_WIDTH, STATE_COVER), dstOffset = IntOffset.Zero, filterQuality = FilterQuality.None)
                drawRect(
                    Brush.verticalGradient(*EasedStops.fade(palette.background), startY = STATE_COVER - FADE_HEIGHT, endY = STATE_COVER.toFloat()),
                    topLeft = Offset(0f, STATE_COVER - FADE_HEIGHT),
                    size = Size(STATE_WIDTH.toFloat(), FADE_HEIGHT),
                )
            }
        }
        val width = STATE_WIDTH - 2 * PAD
        var y = STATE_COVER - 36f
        y += text(canvas, title, PAD, y, 20, FontWeight.SemiBold, BleedTextStyle(palette.primaryText), width, density)
        y += text(canvas, "1,204 members · secondary", PAD, y, 14, FontWeight.Normal, palette.secondaryStyle, width, density) + 6
        y += text(canvas, "Body copy sits on the page at 4.5:1, vibrant where it can be.", PAD, y, 14, FontWeight.Normal, palette.bodyStyle, width, density) + 2
        y += text(canvas, "Tertiary caption", PAD, y, 12, FontWeight.Normal, palette.tertiaryStyle, width, density) + 20
        val hairlineY = y
        y += 18
        val controlTop = y
        // Measure the control's text first so the control grows with it.
        val labelHeight = measure("Control label", 14, FontWeight.Medium, width - 24, density)
        val secondaryHeight = measure("Secondary on the control", 12, FontWeight.Normal, width - 24, density)
        val controlHeight = maxOf(52f, labelHeight + secondaryHeight + 16)
        CanvasDrawScope().draw(density, LayoutDirection.Ltr, canvas, Size(STATE_WIDTH.toFloat(), 1200f)) {
            drawLine(palette.hairline, Offset(PAD, hairlineY), Offset(STATE_WIDTH - PAD, hairlineY))
            drawRoundRect(palette.controlTint, topLeft = Offset(PAD, controlTop), size = Size(width, controlHeight), cornerRadius = CornerRadius(16f))
        }
        text(canvas, "Control label", PAD + 12, controlTop + 8, 14, FontWeight.Medium, BleedTextStyle(palette.controlLabel), width - 24, density)
        text(canvas, "Secondary on the control", PAD + 12, controlTop + 8 + labelHeight, 12, FontWeight.Normal, palette.controlSecondaryStyle, width - 24, density)
        val height = (controlTop + controlHeight + PAD).toInt()
        val cropped = Bitmap.createBitmap(image.asAndroidBitmap(), 0, 0, STATE_WIDTH, height)
        save(cropped.asImageBitmap(), file)
    }

    private fun measure(text: String, size: Int, weight: FontWeight, maxWidth: Float, density: Density): Float =
        paragraph(text, size, weight, maxWidth, density).height

    private fun paragraph(text: String, size: Int, weight: FontWeight, maxWidth: Float, density: Density) = Paragraph(
        text = text,
        style = TextStyle(fontFamily = PlatformFonts.roboto, fontWeight = weight, fontSize = size.sp),
        constraints = Constraints(maxWidth = maxWidth.toInt()),
        density = density,
        fontFamilyResolver = createFontFamilyResolver(RuntimeEnvironment.getApplication()),
    )

    private fun text(
        canvas: Canvas, text: String, x: Float, y: Float, size: Int, weight: FontWeight, style: BleedTextStyle, maxWidth: Float, density: Density,
    ): Float {
        val paragraph = paragraph(text, size, weight, maxWidth, density)
        canvas.save()
        canvas.translate(x, y)
        paragraph.paint(canvas, color = style.color, blendMode = style.blendMode)
        canvas.restore()
        return paragraph.height
    }

    /** A cover melting into its page, with each palette role drawn on the page and on a control. */
    private fun card(canvas: Canvas, origin: Offset, name: String, cover: ImageBitmap, palette: BleedPalette) {
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, canvas, Size(CARD_WIDTH.toFloat(), CARD_HEIGHT.toFloat())) {
            translate(origin.x, origin.y) {
                drawRect(palette.background)
                drawImage(
                    cover,
                    dstSize = IntSize(CARD_WIDTH, COVER_HEIGHT),
                    dstOffset = IntOffset.Zero,
                    filterQuality = FilterQuality.None,
                )
                drawRect(
                    Brush.verticalGradient(*EasedStops.fade(palette.background), startY = COVER_HEIGHT - FADE_HEIGHT, endY = COVER_HEIGHT.toFloat()),
                    topLeft = Offset(0f, COVER_HEIGHT - FADE_HEIGHT),
                    size = Size(CARD_WIDTH.toFloat(), FADE_HEIGHT),
                )
                drawLine(palette.hairline, Offset(PAD, HAIRLINE_Y), Offset(CARD_WIDTH - PAD, HAIRLINE_Y))
                drawRoundRect(
                    palette.controlTint,
                    topLeft = Offset(PAD, CONTROL_Y),
                    size = Size(CARD_WIDTH - 2 * PAD, 52f),
                    cornerRadius = CornerRadius(16f),
                )
            }
        }
        var y = origin.y + COVER_HEIGHT - 36f
        text(canvas, name, origin.x + PAD, y, 20, FontWeight.SemiBold, palette.primaryText).also { y += it }
        text(canvas, "1,204 members · secondary", origin.x + PAD, y, 14, FontWeight.Normal, palette.secondaryStyle).also { y += it + 6 }
        text(canvas, "Body copy sits on the page at 4.5:1, vibrant where it can be.", origin.x + PAD, y, 14, FontWeight.Normal, palette.bodyStyle).also { y += it + 2 }
        text(canvas, "Tertiary caption", origin.x + PAD, y, 12, FontWeight.Normal, palette.tertiaryStyle)
        text(canvas, "Control label", origin.x + PAD + 12, origin.y + CONTROL_Y + 8, 14, FontWeight.Medium, palette.controlLabel)
        text(canvas, "Secondary on the control", origin.x + PAD + 12, origin.y + CONTROL_Y + 27, 12, FontWeight.Normal, palette.controlSecondaryStyle)
    }

    private fun text(canvas: Canvas, text: String, x: Float, y: Float, size: Int, weight: FontWeight, color: Color): Float =
        text(canvas, text, x, y, size, weight, BleedTextStyle(color))

    /** Draws [text] at ([x], [y]) in [style], additively when it is vibrant, and returns its height. */
    private fun text(canvas: Canvas, text: String, x: Float, y: Float, size: Int, weight: FontWeight, style: BleedTextStyle): Float {
        val paragraph = Paragraph(
            text = text,
            style = TextStyle(fontFamily = PlatformFonts.roboto, fontWeight = weight, fontSize = size.sp),
            constraints = Constraints(maxWidth = (CARD_WIDTH - 2 * PAD).toInt()),
            density = Density(1f),
            fontFamilyResolver = createFontFamilyResolver(RuntimeEnvironment.getApplication()),
        )
        canvas.save()
        canvas.translate(x, y)
        paragraph.paint(canvas, color = style.color, blendMode = style.blendMode)
        canvas.restore()
        return paragraph.height
    }

    private fun Color.near(other: Color) =
        abs(red - other.red) <= 2 / 255f && abs(green - other.green) <= 2 / 255f && abs(blue - other.blue) <= 2 / 255f

    private fun save(image: ImageBitmap, name: String) {
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val COLUMNS = 5
        const val CARD_WIDTH = 220
        const val CARD_HEIGHT = 420
        const val COVER_HEIGHT = 200
        const val FADE_HEIGHT = 110f
        const val PAD = 16f
        const val HAIRLINE_Y = 318f
        const val CONTROL_Y = 336f
        const val STATE_WIDTH = 300
        const val STATE_COVER = 180
    }
}
