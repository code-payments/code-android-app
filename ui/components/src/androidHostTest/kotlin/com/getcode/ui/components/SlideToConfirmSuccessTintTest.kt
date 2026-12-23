package com.getcode.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.getcode.theme.CodeTheme
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The success check is `textMain` unless a caller passes [successTint]. Withdraw v2 passes the theme's
 * success colour; every other swipe must still draw the check as it always has. Read from the pixels of
 * the parked thumb, since the glyph's tint is not in the semantics.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SlideToConfirmSuccessTintTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var main: Color = Color.Unspecified
    private var success: Color = Color.Unspecified

    /** [tint] is read inside the composition, where the theme's colours exist; null leaves the default. */
    private fun show(tint: (@Composable () -> Color)? = null): PixelMap {
        composeTestRule.setContent {
            DesignSystem {
                main = CodeTheme.colors.textMain
                success = CodeTheme.colors.textSuccess
                Box(Modifier.width(320.dp)) {
                    val modifier = Modifier.testTag(TAG)
                    if (tint == null) {
                        SlideToConfirm(onConfirm = {}, modifier = modifier, isSuccess = true, label = "Swipe")
                    } else {
                        SlideToConfirm(
                            onConfirm = {},
                            modifier = modifier,
                            isSuccess = true,
                            successTint = tint(),
                            label = "Swipe",
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        return composeTestRule.onNodeWithTag(TAG).captureToImage().toPixelMap()
    }

    private fun PixelMap.count(of: Color, tolerance: Float = 0.08f): Int {
        var n = 0
        for (x in 0 until width) for (y in 0 until height) {
            val c = this[x, y]
            if (abs(c.red - of.red) <= tolerance && abs(c.green - of.green) <= tolerance && abs(c.blue - of.blue) <= tolerance) n++
        }
        return n
    }

    @Test
    fun `the check is textMain by default and nothing on the control is green`() {
        val pixels = show()
        assertTrue(pixels.count(main) > 0, "the default check is drawn in textMain")
        assertEquals(0, pixels.count(success), "no success green without the opt-in")
    }

    @Test
    fun `a caller that passes successTint gets a check in that colour`() {
        val pixels = show { CodeTheme.colors.textSuccess }
        assertTrue(pixels.count(success) > 0, "the opted-in check is drawn in the success colour")
    }

    private companion object {
        const val TAG = "swipe"
    }
}
