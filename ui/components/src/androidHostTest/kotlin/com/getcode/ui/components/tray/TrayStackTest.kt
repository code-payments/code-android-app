package com.getcode.ui.components.tray

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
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

/** The X and back: a step back from step two on, a close on the root, and no X when undismissable. */
@RunWith(RobolectricTestRunner::class)
class TrayStackTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private enum class Step { Education, Address }

    private lateinit var flow: TrayFlow<Step>
    private var closes = 0

    private fun show(dismissable: Boolean = true) {
        composeRule.setContent {
            DesignSystem {
                flow = rememberTrayFlow(Step.Education)
                TrayStack(
                    flow = flow,
                    onClose = if (dismissable) {
                        { closes++ }
                    } else null,
                    actions = { step ->
                        when (step) {
                            Step.Education -> listOf(TrayAction("Next") { flow.push(Step.Address) })
                            Step.Address -> listOf(TrayAction("Confirm") {})
                        }
                    },
                    icon = { TrayIcon.Central(com.getcode.util.resources.icons.CentralIcon.lock) },
                ) { step ->
                    TrayPage(title = step.name, message = "Message for ${step.name}")
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `the X on the root closes the tray`() {
        show()

        composeRule.onNodeWithContentDescription("Close").performClick()

        assertEquals(1, closes)
        assertEquals(Step.Education, flow.current)
    }

    @Test
    fun `the X on step two goes back a step`() {
        show()
        composeRule.onNodeWithText("Next").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Address").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.waitForIdle()

        assertEquals(Step.Education, flow.current)
        assertEquals(0, closes)
    }

    @Test
    fun `system back on step two goes back a step`() {
        show()
        composeRule.onNodeWithText("Next").performClick()
        composeRule.waitForIdle()

        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()

        assertEquals(Step.Education, flow.current)
    }

    @Test
    fun `a tap just outside the X's circle still hits it`() {
        show()
        val circle = composeRule.onNodeWithContentDescription("Close").getBoundsInRoot()

        composeRule.onRoot().performTouchInput {
            val x = (circle.left - 5.dp).toPx()
            val y = ((circle.top + circle.bottom) / 2).toPx()
            click(Offset(x, y))
        }
        composeRule.waitForIdle()

        assertEquals(1, closes)
    }

    @Test
    fun `TalkBack reaches the X after the page and actions`() {
        show()

        val index = composeRule.onNodeWithContentDescription("Close")
            .fetchSemanticsNode().config[SemanticsProperties.TraversalIndex]
        assertEquals(1f, index)
    }

    @Test
    fun `an undismissable tray shows no X on its root`() {
        show(dismissable = false)

        composeRule.onNodeWithContentDescription("Close").assertDoesNotExist()
    }
}
