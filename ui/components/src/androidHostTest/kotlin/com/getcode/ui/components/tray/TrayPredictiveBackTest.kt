package com.getcode.ui.components.tray

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A change of step runs M3's shared axis X, and a predictive back gesture mid-flow scrubs it:
 * replayed as the system sends it, start, progress, then cancel or commit.
 */
@RunWith(RobolectricTestRunner::class)
class TrayPredictiveBackTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private enum class Step { Education, Address, Review }

    private lateinit var flow: TrayFlow<Step>

    private fun show(message: (Step) -> String = { "Message for ${it.name}" }) {
        composeRule.setContent {
            DesignSystem {
                flow = rememberTrayFlow(Step.Education)
                TrayStack(
                    flow = flow,
                    onClose = {},
                    actions = { step ->
                        when (step) {
                            Step.Education -> listOf(TrayAction("Next") { flow.push(Step.Address) })
                            Step.Address -> listOf(TrayAction("Confirm") {})
                            Step.Review -> listOf(TrayAction("Done") {})
                        }
                    },
                    icon = { TrayIcon.Central(com.getcode.util.resources.icons.CentralIcon.lock) },
                ) { step ->
                    TrayPage(title = step.name, message = message(step))
                }
            }
        }
        composeRule.waitForIdle()
    }

    // Where the text is laid out, in px. Bounds are clipped to the page's scroller, so they don't follow
    // a page sliding past its edge.
    private fun left(text: String): Float =
        composeRule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.x

    private fun top(text: String): Float =
        composeRule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y

    private fun exists(text: String): Boolean =
        composeRule.onAllNodesWithTextCount(text) > 0

    private fun androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>.onAllNodesWithTextCount(text: String): Int =
        onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes().size

    private fun back(block: androidx.activity.OnBackPressedDispatcher.() -> Unit) {
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.block() }
    }

    /** Steps the paused clock a frame at a time until [done], then one more so the page has moved once. */
    private fun framesUntil(done: () -> Boolean) {
        repeat(20) {
            if (done()) return composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()
        }
        error("never happened")
    }

    /** Lets every animation settle on the paused clock. */
    private fun settle() = composeRule.mainClock.advanceTimeBy(2_000)

    private fun event(progress: Float) = BackEventCompat(0f, 0f, progress, BackEventCompat.EDGE_LEFT)

    @Test
    fun `a step forward arrives from the end and a step back from the start`() {
        show()
        val settled = left("Education")

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithText("Next").performClick()
        framesUntil { exists("Address") }
        assertTrue(left("Address") > settled, "forward: Address at ${left("Address")}, settles at $settled")
        composeRule.mainClock.advanceTimeBy(2_000)

        composeRule.onNodeWithContentDescription("Back").performClick()
        framesUntil { exists("Education") }
        assertTrue(left("Education") < settled, "back: Education at ${left("Education")}, settles at $settled")
        composeRule.mainClock.autoAdvance = true
    }

    /**
     * Goes to Address and back by [goBack], and returns where [page] and the actions are on each of
     * the first frames after [page] appears: the motion of the step, springs or scrub specs alike.
     */
    private fun trace(page: String = "Education", goBack: () -> Unit): List<Pair<Float, Float>> {
        composeRule.mainClock.autoAdvance = true
        composeRule.onNodeWithText("Next").performClick()
        composeRule.waitForIdle()
        assertEquals(Step.Address, flow.current)
        composeRule.mainClock.autoAdvance = false
        goBack()
        var waited = 0
        while (!exists(page)) {
            check(++waited < 20) { "$page never came in" }
            composeRule.mainClock.advanceTimeByFrame()
        }
        return List(12) {
            composeRule.mainClock.advanceTimeByFrame()
            left(page) to top(listOf("Confirm", "Next", "Done").first(::exists))
        }.also { settle() }
    }

    @Test
    fun `a back with no progress moves the way the X does`() {
        show { if (it == Step.Address) List(3) { "A taller page." }.joinToString("\n") else "Short." }

        val x = trace { composeRule.onNodeWithContentDescription("Back").performClick() }
        // Three-button navigation, and back below Android 14, send no progress at all.
        val pressed = trace { back { onBackPressed() } }
        // A swipe let go before its first progress event.
        val flicked = trace { back { dispatchOnBackStarted(event(0f)); onBackPressed() } }

        assertEquals(x, pressed, "a back press with no progress")
        assertEquals(x, flicked, "a gesture let go before any progress")
        composeRule.mainClock.autoAdvance = true
    }

    @Test
    fun `a step pushed mid-gesture moves the way a plain push does`() {
        show()

        val plain = trace(page = "Review") { composeRule.runOnUiThread { flow.push(Step.Review) } }
        back { onBackPressed() }
        settle()
        assertEquals(Step.Address, flow.current)
        back { onBackPressed() }
        settle()
        assertEquals(Step.Education, flow.current)

        val midGesture = trace(page = "Review") {
            back { dispatchOnBackStarted(event(0f)) }
            back { dispatchOnBackProgressed(event(0.3f)) }
            settle()
            assertTrue(exists("Education"), "the scrub is under way")
            composeRule.runOnUiThread { flow.push(Step.Review) }
        }
        back { dispatchOnBackCancelled() }
        settle()

        assertEquals(Step.Review, flow.current)
        assertEquals(plain.map { it.first }, midGesture.map { it.first }, "the pushed page's slide")
        composeRule.mainClock.autoAdvance = true
    }

    @Test
    fun `a cancelled scrub springs back, then a committed one goes back a step`() {
        show()
        val settled = left("Education")
        composeRule.onNodeWithText("Next").performClick()
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false

        // Partway: the previous page is coming in from the start, the step has not changed.
        back { dispatchOnBackStarted(event(0f)) }
        back { dispatchOnBackProgressed(event(0.2f)) }
        settle()
        assertTrue(exists("Education"), "the previous page shows under the scrub")
        val early = left("Education")
        back { dispatchOnBackProgressed(event(0.4f)) }
        settle()
        val later = left("Education")
        // A spring seeked by fraction lands near home early; the page has to keep tracking the finger.
        assertTrue(early < later && later < settled, "scrubbed page at $early then $later, settles at $settled")
        assertEquals(Step.Address, flow.current)

        back { dispatchOnBackCancelled() }
        settle()
        assertEquals(Step.Address, flow.current)
        assertTrue(!exists("Education"), "the previous page leaves once the cancel settles")
        composeRule.onNodeWithText("Address").assertIsDisplayed()

        // The second gesture after a cancel: a stuck fraction would show here.
        back { dispatchOnBackStarted(event(0f)) }
        back { dispatchOnBackProgressed(event(0.5f)) }
        settle()
        assertTrue(exists("Education"))
        back { onBackPressed() }
        settle()

        assertEquals(Step.Education, flow.current)
        assertTrue(!exists("Address"), "the old page leaves once the back settles")
        assertEquals(settled, left("Education"))
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
    }
    @Test
    fun `a scrub between pages of different heights moves the card's height with the finger`() {
        show { if (it == Step.Address) List(6) { "A taller page." }.joinToString("\n") else "Short." }
        // The actions sit under the page, so their top tracks the page region's height.
        val short = top("Next")
        composeRule.onNodeWithText("Next").performClick()
        composeRule.waitForIdle()
        val tall = top("Confirm")
        assertTrue(tall > short, "the taller page pushes the actions down: $short then $tall")
        composeRule.mainClock.autoAdvance = false

        back { dispatchOnBackStarted(event(0f)) }
        back { dispatchOnBackProgressed(event(0.4f)) }
        settle()
        // A size that snapped would take the short page's height as soon as the gesture started.
        val scrubbed = top("Confirm")
        assertTrue(scrubbed < tall && scrubbed > short, "actions at $scrubbed mid-scrub, between $tall and $short")

        back { dispatchOnBackCancelled() }
        settle()
        assertEquals(tall, top("Confirm"))
        composeRule.mainClock.autoAdvance = true
    }
}
