package com.getcode.ui.components.tray

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertTrue

/**
 * On steps with no icon the header's title fades from one step's to the next. A back gesture seeks
 * that fade by fraction, so it has to be linear while scrubbing: an effects spring seeked the same way
 * has all but finished a few percent into the gesture, and the old title vanished under the finger.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrayHeaderScrubTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private enum class Step { Education, Address }

    private lateinit var flow: TrayFlow<Step>

    private fun back(block: androidx.activity.OnBackPressedDispatcher.() -> Unit) {
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.block() }
    }

    private fun event(progress: Float) = BackEventCompat(0f, 0f, progress, BackEventCompat.EDGE_LEFT)

    /** How much the pixels in [region] differ from the region's commonest colour: the title's ink. */
    private fun ink(region: Rect): Float {
        val pixels = composeRule.onNodeWithTag(CARD).captureToImage().toPixelMap()
        val xs = region.left.toInt().coerceAtLeast(0) until region.right.toInt().coerceAtMost(pixels.width)
        val ys = region.top.toInt().coerceAtLeast(0) until region.bottom.toInt().coerceAtMost(pixels.height)
        val samples = xs.flatMap { x -> ys.map { y -> pixels[x, y] } }
        val ground = samples.groupingBy { it }.eachCount().maxBy { it.value }.key
        return samples.sumOf { p ->
            (abs(p.red - ground.red) + abs(p.green - ground.green) + abs(p.blue - ground.blue)).toDouble()
        }.toFloat()
    }

    @Test
    fun `a back scrub fades the header title with the finger`() {
        composeRule.setContent {
            DesignSystem {
                flow = rememberTrayFlow(Step.Education)
                TrayStack(
                    flow = flow,
                    onClose = {},
                    modifier = Modifier.testTag(CARD),
                    actions = { step ->
                        when (step) {
                            Step.Education -> listOf(TrayAction("Next") { flow.push(Step.Address) })
                            Step.Address -> listOf(TrayAction("Confirm") {})
                        }
                    },
                    // No icons: the header shows these titles, and a change between them only fades.
                    headerTitle = { if (it == Step.Education) "E" else "Address header title" },
                ) { step ->
                    TrayPage(title = null, message = "Message for ${step.name}")
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Next").performClick()
        composeRule.waitForIdle()

        // Past the short title's end, only the long one draws.
        val short = composeRule.onNodeWithText("E", useUnmergedTree = true).fetchSemanticsNodeOrNull()
        val long = composeRule.onNodeWithText("Address header title", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val region = long.copy(left = long.left + long.width / 2)
        assertTrue(short == null, "the first step's title has left")
        val settled = ink(region)
        assertTrue(settled > 0f, "the header title was not drawn")

        composeRule.mainClock.autoAdvance = false
        back { dispatchOnBackStarted(event(0f)) }
        // A small progress seeks about a sixth of the way through the transition.
        back { dispatchOnBackProgressed(event(0.05f)) }
        composeRule.mainClock.advanceTimeBy(2_000)
        val scrubbed = ink(region)

        back { dispatchOnBackCancelled() }
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.mainClock.autoAdvance = true

        // Linear, the old title still holds most of its ink; a seeked spring has faded it to a ghost.
        assertTrue(
            scrubbed > settled * 0.5f && scrubbed < settled,
            "old title's ink $scrubbed early in the scrub, $settled at rest",
        )
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.fetchSemanticsNodeOrNull() =
        runCatching { fetchSemanticsNode() }.getOrNull()

    private companion object {
        const val CARD = "tray"
    }
}
