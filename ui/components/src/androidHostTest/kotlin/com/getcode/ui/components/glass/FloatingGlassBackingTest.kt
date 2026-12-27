package com.getcode.ui.components.glass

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
import com.getcode.theme.DesignSystem
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonStyle
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

private const val BackdropTag = "backdrop"
private val Backdrop = Color.Magenta

/** The glass behind a pinned button follows its capsule and leaves the pressed shape whole. */
@RunWith(RobolectricTestRunner::class)
// captureToImage draws the node, which needs the native graphics.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FloatingGlassBackingTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    /** 6px in from the top-left corner: outside a capsule, inside an 8dp or a pressed 12dp corner. */
    private fun corner(): Color =
        composeTestRule.onNodeWithTag(BackdropTag).captureToImage().toPixelMap()[6, 6]

    private fun setButton(enabled: Boolean) = composeTestRule.setContent {
        DesignSystem {
            Box(Modifier.background(Backdrop).testTag(BackdropTag)) {
                FloatingGlassBacking(hazeState = null) {
                    FlipcashButton("Save", Modifier.width(200.dp), enabled = enabled) {}
                }
            }
        }
    }

    @Test
    fun `no glass shows past the corners of a disabled button`() {
        setButton(enabled = false)
        assertEquals(Backdrop, corner())
    }

    @Test
    fun `a press still squares the button's corners`() {
        setButton(enabled = true)
        assertEquals(Backdrop, corner(), "a capsule at rest")

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.onNodeWithText("Save").performTouchInput { down(center) }
        composeTestRule.mainClock.advanceTimeBy(1_000)
        assertNotEquals(Backdrop, corner(), "squared while held")
    }

    @Test
    fun `a translucent button under its own glass stays a capsule while held`() {
        composeTestRule.setContent {
            DesignSystem {
                Box(Modifier.background(Backdrop).testTag(BackdropTag)) {
                    FlipcashButton(
                        "Cash",
                        Modifier.width(200.dp).floatingGlass(hazeState = null),
                        style = FlipcashButtonStyle.Subtle,
                    ) {}
                }
            }
        }
        assertEquals(Backdrop, corner(), "a capsule at rest")

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.onNodeWithText("Cash").performTouchInput { down(center) }
        composeTestRule.mainClock.advanceTimeBy(1_000)
        assertEquals(Backdrop, corner(), "still a capsule while held")
    }
}
