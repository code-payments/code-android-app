package com.getcode.ui.components.tray

import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.getcode.theme.DesignSystem
import com.getcode.ui.components.button.FlipcashButtonStyle
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The action bar's order, styles and the side-by-side or stacked layout (iOS's `TrayActionLayout`). */
// Native graphics: text measures at its real width, which decides side by side or stacked.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrayActionTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `the secondary sits left of the primary whatever order they are given in`() {
        val ordered = TrayAction.ordered(
            listOf(TrayAction("Share") {}, TrayAction("Don't Share", TrayAction.Role.Secondary) {}),
        )
        assertEquals(listOf("Don't Share", "Share"), ordered.map { it.title })
    }

    @Test
    fun `a destructive action takes the primary's place and draws red`() {
        val destructive = TrayAction("Log Out", TrayAction.Role.Destructive) {}
        val primary = TrayAction("Share") {}
        val secondary = TrayAction("Cancel", TrayAction.Role.Secondary) {}

        assertEquals(primary.slot, destructive.slot)
        assertEquals(listOf("Cancel", "Log Out"), TrayAction.ordered(listOf(destructive, secondary)).map { it.title })
        assertEquals(FlipcashButtonStyle.Destructive, destructive.buttonStyle)
        assertEquals(FlipcashButtonStyle.Filled, primary.buttonStyle)
        assertEquals(FlipcashButtonStyle.Subtle, secondary.buttonStyle)
    }

    @Test
    fun `two short titles sit side by side at equal widths`() {
        show(width = 300, "Cancel", "Leave")

        val secondary = composeRule.onNodeWithTag("secondary").getBoundsInRoot()
        val primary = composeRule.onNodeWithTag("primary").getBoundsInRoot()
        assertEquals(secondary.top, primary.top)
        assertTrue(secondary.right < primary.left, "secondary is not left of primary")
        assertEquals(secondary.right - secondary.left, primary.right - primary.left)
        assertEquals(TrayMetrics.ActionGap, primary.left - secondary.right)
    }

    @Test
    fun `a title that won't fit its half stacks the bar with the primary on top`() {
        show(width = 300, "Cancel", "Continue to Withdrawal Confirmation")

        val secondary = composeRule.onNodeWithTag("secondary").getBoundsInRoot()
        val primary = composeRule.onNodeWithTag("primary").getBoundsInRoot()
        assertEquals(secondary.left, primary.left)
        assertEquals(TrayMetrics.ActionGap, secondary.top - primary.bottom)
        assertEquals(300.dp, primary.right - primary.left)
    }

    @Test
    fun `a loading action does not call its click`() {
        var clicks = 0
        composeRule.setContent {
            DesignSystem {
                TrayActionBar(
                    listOf(TrayAction("Send", isLoading = true, testTag = "primary") { clicks++ }),
                    Modifier.width(300.dp),
                )
            }
        }
        composeRule.onNodeWithTag("primary").performClick()
        composeRule.waitForIdle()

        assertEquals(0, clicks)
    }

    private fun show(width: Int, secondary: String, primary: String) {
        composeRule.setContent {
            DesignSystem {
                TrayActionBar(
                    listOf(
                        TrayAction(primary, testTag = "primary") {},
                        TrayAction(secondary, TrayAction.Role.Secondary, testTag = "secondary") {},
                    ),
                    Modifier.width(width.dp),
                )
            }
        }
        composeRule.waitForIdle()
    }
}
