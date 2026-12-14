package com.flipcash.app.myaccount.internal.appearance

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.flipcash.app.appsettings.AppearanceOverride
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.theme.AccentRoleSet
import com.getcode.theme.CodeTheme
import com.getcode.theme.accentRoles
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.test.assertTrue

/**
 * The Appearance preview with "Use device colors" off draws the fixed blue reaction pill. Parity
 * measured its count at 4.19:1 and its ring at 2.90:1 in light, and the count at 3.93:1 in dark,
 * because the translucent pill fill sat on the row ground instead of the page. This reads the pixels
 * the tray actually draws: the composited pill fill, the preview ground beside the pill, the solid
 * ring and the count glyph, and holds them to spec's 4.5:1 for the count and 3:1 for the ring.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class AppearancePreviewContrastTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `light fixed blue preview pill meets its contrast minimums`() = assertPillContrast(dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun `dark fixed blue preview pill meets its contrast minimums`() = assertPillContrast(dark = true)

    private fun assertPillContrast(dark: Boolean) {
        lateinit var roles: AccentRoleSet
        composeRule.setContent {
            FlipcashTheme(darkTheme = dark) {
                roles = CodeTheme.accentRoles
                AppearanceTrayCard(
                    theme = AppearanceOverride.System,
                    deviceColors = false,
                    deviceColorsSupported = true,
                    onThemeSelected = {},
                    onDeviceColorsChanged = {},
                    canSave = false,
                    onSave = {},
                    onClose = {},
                )
            }
        }
        composeRule.waitForIdle()

        val bitmap = capture()
        val area = composeRule.onNodeWithTag(AppearancePreviewTag).fetchSemanticsNode().boundsInRoot
        val xs = area.left.roundToInt() until area.right.roundToInt()
        val ys = area.top.roundToInt() until area.bottom.roundToInt()

        // The ring is the only solid pillRing in the preview; its extent is the pill.
        val ring = roles.pillRing.toArgb()
        val ringPixels = xs.flatMap { x -> ys.filter { y -> near(ring, bitmap.getPixel(x, y), 3) }.map { x to it } }
        assertTrue(ringPixels.isNotEmpty(), "no ${hex(ring)} ring pixel in the preview")
        val left = ringPixels.minOf { it.first }
        val right = ringPixels.maxOf { it.first }
        val top = ringPixels.minOf { it.second }
        val bottom = ringPixels.maxOf { it.second }
        val cy = (top + bottom) / 2

        val ringDrawn = ringPixels.minBy { abs(it.first - left) + abs(it.second - cy) }
            .let { (x, y) -> bitmap.getPixel(x, y) }
        // Inside the ring, before the label's 8dp inset; outside the pill, on the preview ground.
        val fill = bitmap.getPixel(left + 8, cy)
        val page = bitmap.getPixel(left - 6, cy)
        // The count is the last glyph: the pixel in the pill's trailing 40% that stands out most.
        val countXs = (left + (right - left) * 3 / 5) until right - 4
        val countYs = top + 4 until bottom - 4
        val count = countXs.flatMap { x -> countYs.map { y -> bitmap.getPixel(x, y) } }
            .maxBy { contrast(it, fill) }

        val countRatio = contrast(count, fill)
        val ringOnFill = contrast(ringDrawn, fill)
        val ringOnPage = contrast(ringDrawn, page)
        println(
            "${if (dark) "dark" else "light"}: count ${hex(count)} on fill ${hex(fill)} %.2f; ".format(countRatio) +
                "ring ${hex(ringDrawn)} on fill %.2f, on page ${hex(page)} %.2f".format(ringOnFill, ringOnPage),
        )

        assertTrue(near(roles.pillCount.toArgb(), count, 24), "count drew ${hex(count)}, not pillCount ${hex(roles.pillCount.toArgb())}")
        assertTrue(countRatio >= 4.5, "count ${hex(count)} on ${hex(fill)} is %.2f:1, needs 4.5:1".format(countRatio))
        assertTrue(ringOnFill >= 3.0, "ring ${hex(ringDrawn)} on ${hex(fill)} is %.2f:1, needs 3:1".format(ringOnFill))
        assertTrue(ringOnPage >= 3.0, "ring ${hex(ringDrawn)} on ${hex(page)} is %.2f:1, needs 3:1".format(ringOnPage))
    }

    private fun capture(): Bitmap {
        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        return bitmap
    }

    private fun near(expected: Int, actual: Int, tolerance: Int): Boolean =
        listOf(16, 8, 0).all { shift -> abs((expected shr shift and 0xFF) - (actual shr shift and 0xFF)) <= tolerance }

    /** WCAG 2.x from 8-bit sRGB, compared unrounded. */
    private fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun luminance(argb: Int): Double {
        fun channel(shift: Int): Double {
            val c = (argb shr shift and 0xFF) / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    private fun hex(argb: Int) = "#%06X".format(argb and 0xFFFFFF)
}
