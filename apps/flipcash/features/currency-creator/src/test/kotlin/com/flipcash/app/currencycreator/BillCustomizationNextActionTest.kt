package com.flipcash.app.currencycreator

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.theme.AccentRoles
import com.getcode.theme.LocalAccentRoles
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Bill Customization's "Next" (spec C8) is a text label, so it wears the accent text pair, not the
 * glyph pair the Groups + wears, and the blue text pair when no wallpaper roles are provided.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class BillCustomizationNextActionTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun show(roles: AccentRoles? = TestRoles, onClick: () -> Unit = {}) {
        composeRule.setContent {
            FlipcashPreview(showBackground = true) {
                // FlipcashPreview is always dark; follow the `+night` qualifier instead.
                FlipcashTheme(darkTheme = isSystemInDarkTheme()) {
                    val provided = roles ?: LocalAccentRoles.current
                    CompositionLocalProvider(LocalAccentRoles provides provided) {
                        BillCustomizationNextAction(onClick = onClick)
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `Next wears the accent text pair`() = assertNextWearsTextPair(dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun `Next wears the dark accent text pair in dark`() = assertNextWearsTextPair(dark = true)

    private fun assertNextWearsTextPair(dark: Boolean) {
        show()

        val roles = TestRoles.forAppearance(dark)
        val fill = nextFill()
        assertTrue(close(roles.textContainer, fill), "Next fill ${hex(fill)}, wanted ${hex(roles.textContainer.toArgb())}")
        assertFalse(close(roles.container, fill), "Next took the glyph fill ${hex(fill)}")
        assertTrue(anyPixel(roles.textContent), "no label pixel near ${hex(roles.textContent.toArgb())}")
    }

    @Test
    fun `Next falls back to the blue text pair`() {
        show(roles = null)

        val blue = AccentRoles.Blue.light.textContainer
        assertTrue(close(blue, nextFill()), "Next fill ${hex(nextFill())}, wanted ${hex(blue.toArgb())}")
    }

    @Test
    fun `tapping Next fires its action`() {
        var clicks = 0
        show(onClick = { clicks++ })

        composeRule.onNodeWithText("Next").performClick()
        assertEquals(1, clicks)
    }

    private fun bitmap(): Bitmap {
        val root: View = composeRule.activity.findViewById(android.R.id.content)
        return Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
    }

    /** The capsule's fill, read just inside its leading edge, clear of the label. */
    private fun nextFill(): Int {
        val bounds = composeRule.onNodeWithText("Next").fetchSemanticsNode().boundsInRoot
        return bitmap().getPixel((bounds.left + 6f).roundToInt(), bounds.center.y.roundToInt())
    }

    private fun anyPixel(colour: Color): Boolean {
        val bounds = composeRule.onNodeWithText("Next").fetchSemanticsNode().boundsInRoot
        val bitmap = bitmap()
        return (bounds.left.roundToInt() until bounds.right.roundToInt()).any { x ->
            (bounds.top.roundToInt() until bounds.bottom.roundToInt()).any { y -> close(colour, bitmap.getPixel(x, y)) }
        }
    }

    private fun close(expected: Color, actual: Int): Boolean {
        val e = expected.toArgb()
        return listOf(16, 8, 0).all { shift -> abs((e shr shift and 0xFF) - (actual shr shift and 0xFF)) <= 8 }
    }

    private fun hex(argb: Int) = "#%08X".format(argb)

    private companion object {
        /** Distinct fills for the glyph and text pairs in each appearance, unlike any theme colour. */
        val TestRoles = AccentRoles(
            light = AccentRoles.Blue.light.copy(
                container = Color(0xFFC0306A),
                content = Color(0xFFFFF4E0),
                textContainer = Color(0xFF2E8B57),
                textContent = Color(0xFFF2F2F2),
            ),
            dark = AccentRoles.Blue.dark.copy(
                container = Color(0xFFE86A9A),
                content = Color(0xFF3A0A1E),
                textContainer = Color(0xFF6FD39A),
                textContent = Color(0xFF101820),
            ),
        )
    }
}
