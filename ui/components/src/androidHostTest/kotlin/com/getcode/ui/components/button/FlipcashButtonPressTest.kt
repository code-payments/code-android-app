package com.getcode.ui.components.button

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.getcode.theme.CodeTheme
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val ButtonTag = "button"

/** A pressed button morphs from its capsule toward M3's pressed corner, and back on release. */
@RunWith(RobolectricTestRunner::class)
// captureToImage draws the node, which needs the native graphics.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FlipcashButtonPressTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    /**
     * Whether the fill reaches 6px in from the top-left corner. A 56px capsule's 28px corner leaves
     * that point outside; M3's 12dp pressed corner takes it in. The reference is the fill beside it
     * at mid height, which the capsule covers either way, so the press's state layer tints both.
     */
    private fun cornerFilled(): Boolean {
        val pixels = composeTestRule.onNodeWithTag(ButtonTag).captureToImage().toPixelMap()
        return pixels[6, 6].isNear(pixels[6, pixels.height / 2])
    }

    private fun Color.isNear(other: Color) =
        abs(red - other.red) < 0.02f && abs(green - other.green) < 0.02f &&
            abs(blue - other.blue) < 0.02f && abs(alpha - other.alpha) < 0.02f

    @Test
    fun `a press squares the capsule's corners and a release rounds them again`() {
        composeTestRule.setContent {
            DesignSystem {
                // The default scheme fills the button white on a near-white window, so a dark backdrop shows the corners.
                Box(Modifier.background(CodeTheme.colors.backgroundMain).testTag(ButtonTag)) {
                    FlipcashButton("Next", Modifier.width(200.dp)) {}
                }
            }
        }
        composeTestRule.waitForIdle()
        assertFalse(cornerFilled(), "a capsule at rest")

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.onNodeWithText("Next").performTouchInput { down(center) }
        composeTestRule.mainClock.advanceTimeBy(1_000)
        assertTrue(cornerFilled(), "squared while held")

        composeTestRule.onNodeWithText("Next").performTouchInput { up() }
        composeTestRule.mainClock.advanceTimeBy(1_000)
        assertFalse(cornerFilled(), "a capsule again after release")
        composeTestRule.mainClock.autoAdvance = true
    }
}
