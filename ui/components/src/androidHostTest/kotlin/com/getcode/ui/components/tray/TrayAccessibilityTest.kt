package com.getcode.ui.components.tray

import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.getcode.theme.DesignSystem
import com.getcode.util.resources.icons.CentralIcon
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import kotlin.test.assertEquals

/**
 * TalkBack names a tray by its step's title and lands on that title, and the step a tray is on
 * survives recreation.
 */
@RunWith(RobolectricTestRunner::class)
class TrayAccessibilityTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private enum class Step { Education, Address, Untitled, Headed }

    private lateinit var flow: TrayFlow<Step>

    private fun touchExploration(on: Boolean) {
        val manager = composeRule.activity.getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(on)
        shadowOf(manager).setTouchExplorationEnabled(on)
    }

    @androidx.compose.runtime.Composable
    private fun DemoTray() {
        flow = rememberTrayFlow(Step.Education)
        TrayStack(
            flow = flow,
            onClose = {},
            actions = { step ->
                when (step) {
                    Step.Education -> listOf(TrayAction("Next") { flow.push(Step.Address) })
                    else -> emptyList()
                }
            },
            icon = { step -> if (step == Step.Headed) null else TrayIcon.Central(CentralIcon.lock) },
            headerTitle = { step -> if (step == Step.Headed) "Header Title" else null },
        ) { step ->
            when (step) {
                Step.Untitled, Step.Headed -> TrayPage(title = null, message = "No title here")
                else -> TrayPage(title = step.name, message = "Message for ${step.name}")
            }
        }
    }

    private fun paneTitle(): String = composeRule
        .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle))
        .fetchSemanticsNode().config[SemanticsProperties.PaneTitle]

    private fun show() {
        composeRule.setContent { DesignSystem { DemoTray() } }
        composeRule.waitForIdle()
    }

    @Test
    fun `the card's pane title is the page title`() {
        show()

        assertEquals("Education", paneTitle())
    }

    @Test
    fun `the card's pane title is the header title when the header shows one`() {
        show()
        composeRule.runOnUiThread { flow.push(Step.Headed) }
        composeRule.waitForIdle()

        assertEquals("Header Title", paneTitle())
    }

    @Test
    fun `a step with no title names the card Dialog`() {
        show()
        composeRule.runOnUiThread { flow.push(Step.Untitled) }
        composeRule.waitForIdle()

        assertEquals("Dialog", paneTitle())
    }

    @Test
    fun `with TalkBack on the tray's title takes focus when it appears and on each step`() {
        touchExploration(on = true)
        show()

        composeRule.onNodeWithText("Education").assertIsFocused()

        composeRule.onNodeWithText("Next").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Address").assertIsFocused()

        composeRule.runOnUiThread { flow.push(Step.Headed) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Header Title").assertIsFocused()
    }

    @Test
    fun `with TalkBack off the title takes no focus`() {
        touchExploration(on = false)
        show()

        composeRule.onNodeWithText("Education").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Focused))
    }

    @Test
    fun `the step survives recreation`() {
        val restoration = StateRestorationTester(composeRule)
        restoration.setContent { DesignSystem { DemoTray() } }
        composeRule.onNodeWithText("Next").performClick()
        composeRule.waitForIdle()

        restoration.emulateSavedInstanceStateRestore()

        assertEquals(listOf(Step.Education, Step.Address), flow.path)
        assertEquals(TrayFlow.Direction.Forward, flow.direction)
        composeRule.onNodeWithText("Address").assertExists()
    }

    @Test
    fun `a one-step tray composes with a step that can't be saved`() {
        composeRule.setContent {
            DesignSystem { Tray(title = "One Step", actions = emptyList(), onClose = {}) }
        }

        composeRule.onNodeWithText("One Step").assertExists()
    }

    @Test
    fun `a flow on a step that can't be saved survives recreation at its root`() {
        val restoration = StateRestorationTester(composeRule)
        var unsaved: TrayFlow<Any>? = null
        restoration.setContent {
            val f = rememberTrayFlow<Any>(root = Unit)
            unsaved = f
        }
        unsaved!!.push(Any())
        composeRule.waitForIdle()

        restoration.emulateSavedInstanceStateRestore()

        assertEquals(listOf<Any>(Unit), unsaved!!.path)
    }
}
