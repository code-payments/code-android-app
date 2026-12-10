package com.getcode.ui.components.tray

import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

/**
 * A step to a taller page grows the card on a spring, but the new page is laid out at its full height
 * at once. Until the surface catches up, the page reaches past the top of the actions, and it must be
 * clipped there rather than drawn over the buttons.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrayStepOverlapTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private enum class Step { Short, Tall }

    private lateinit var flow: TrayFlow<Step>

    private fun pixels(region: Rect): List<Int> {
        val map = composeRule.onNodeWithTag(CARD).captureToImage().toPixelMap()
        val xs = region.left.toInt().coerceAtLeast(0) until region.right.toInt().coerceAtMost(map.width)
        val ys = region.top.toInt().coerceAtLeast(0) until region.bottom.toInt().coerceAtMost(map.height)
        return xs.flatMap { x -> ys.map { y -> map.buffer[y * map.width + x] } }
    }

    /** The action's row, across the card's whole width. */
    private fun bar(): Rect {
        val label = composeRule.onNodeWithText(LABEL).fetchSemanticsNode().boundsInRoot
        return label.copy(left = 0f, right = Float.MAX_VALUE, top = label.top - 8f, bottom = label.bottom + 8f)
    }

    @Test
    fun `a step to a taller page never draws the page over the actions`() {
        composeRule.setContent {
            DesignSystem {
                flow = rememberTrayFlow(Step.Short)
                TrayStack(
                    flow = flow,
                    onClose = {},
                    modifier = Modifier.testTag(CARD),
                    // One label on both steps, so the action bar draws the same before and after.
                    actions = { listOf(TrayAction(LABEL) { flow.push(Step.Tall) }) },
                    headerTitle = { it.name },
                ) { step ->
                    val lines = if (step == Step.Short) 1 else 14
                    TrayPage(title = null, message = (1..lines).joinToString("\n") { "Line $it of ${step.name}" })
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        // Pushed directly rather than by a click, so no press ripple changes the button's pixels.
        composeRule.runOnUiThread { flow.push(Step.Tall) }
        // Every frame of the step: the page takes its new height at once, the surface grows after.
        val frames = (1..30).map {
            composeRule.mainClock.advanceTimeBy(16)
            it * 16 to pixels(bar())
        }

        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        val settled = pixels(bar())

        val changed = frames.map { (ms, during) -> ms to during.zip(settled).count { (a, b) -> a != b } }
        assertEquals(emptyList(), changed.filter { it.second > 0 }, "frames whose action row differs from at rest")
    }

    private companion object {
        const val CARD = "tray"
        const val LABEL = "Continue"
    }
}
