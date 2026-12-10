package com.getcode.ui.components.bars

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.AnnotatedString
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarCheckbox
import com.getcode.manager.BottomBarManager
import com.getcode.manager.BottomBarManager.BottomBarButtonStyle
import com.getcode.manager.BottomBarManager.BottomBarMessage
import com.getcode.manager.BottomBarManager.BottomBarMessageType
import com.getcode.theme.DesignSystem
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [BottomBarContainer] draws [BottomBarManager]'s messages as trays and keeps the manager's
 * contract: the message leaves the manager on the tap, the action runs once, `onClose` hears the
 * selection once the tray is down, `timeoutSeconds` still times out, and a message the manager
 * drops goes down with no callback.
 */
@RunWith(RobolectricTestRunner::class)
class BottomBarContainerTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val closes = mutableListOf<Int>()

    @Before
    fun setUp() = BottomBarManager.clear()

    @After
    fun tearDown() = BottomBarManager.clear()

    private var screenTaps = 0

    private fun host() {
        composeRule.setContent {
            DesignSystem {
                Box(Modifier.fillMaxSize()) {
                    Text("Screen", Modifier.clickable { screenTaps++ })
                    BottomBarContainer(rememberBarManager().barMessages)
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun show(message: BottomBarMessage) {
        BottomBarManager.showMessage(message)
        composeRule.waitForIdle()
    }

    private fun confirm(
        onLeave: () -> Unit = {},
        isDismissible: Boolean = true,
        timeoutSeconds: Int? = null,
        onTimeout: () -> Unit = {},
    ) = BottomBarMessage(
        title = "Leave Chat?",
        subtitle = "You won't get new messages from this chat.",
        actions = listOf(BottomBarAction("Leave", testTag = "leave", onClick = onLeave)),
        showCancel = true,
        type = BottomBarMessageType.DESTRUCTIVE,
        isDismissible = isDismissible,
        timeoutSeconds = timeoutSeconds,
        onTimeout = onTimeout,
        onClose = { closes += it.index },
    )

    @Test
    fun `an action runs once, leaves the manager at once and reports its index once the tray is down`() {
        var leaves = 0
        host()
        show(confirm(onLeave = { leaves++ }))
        composeRule.onNodeWithText("Leave Chat?").assertIsDisplayed()

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("leave").performClick()

        assertEquals(1, leaves)
        assertEquals(emptyList(), BottomBarManager.messages.value)
        assertEquals(emptyList(), closes, "onClose waits for the tray to go down")

        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals(listOf(0), closes)
        composeRule.onNodeWithText("Leave Chat?").assertDoesNotExist()
    }

    /**
     * The second tap lands on the sheet as it starts down and catches it, interrupting the slide;
     * the tray must still go down, and the action must not run again.
     */
    @Test
    fun `a second tap while the tray closes neither repeats the action nor strands the tray`() {
        var leaves = 0
        host()
        show(confirm(onLeave = { leaves++ }))

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("leave").performClick()
        composeRule.onNodeWithTag("leave").performClick()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertEquals(1, leaves)
        assertEquals(listOf(0), closes)
        composeRule.onNodeWithText("Leave Chat?").assertDoesNotExist()
    }

    @Test
    fun `Cancel closes with no selection`() {
        host()
        show(confirm())

        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(-1), closes)
    }

    @Test
    fun `the X closes with no selection`() {
        host()
        show(confirm())

        composeRule.onNodeWithContentDescription("Close").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(-1), closes)
        composeRule.onNodeWithText("Leave Chat?").assertDoesNotExist()
    }

    @Test
    fun `back closes a dismissible tray with no selection`() {
        host()
        show(confirm())

        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()

        assertEquals(listOf(-1), closes)
    }

    @Test
    fun `an undismissable tray has no X and stays up through back`() {
        host()
        show(confirm(isDismissible = false))

        composeRule.onNodeWithContentDescription("Close").assertDoesNotExist()
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Leave Chat?").assertIsDisplayed()
        assertEquals(emptyList(), closes)
    }

    @Test
    fun `a dismissible tray with showClose false has no X and still closes on back`() {
        host()
        show(confirm().copy(showClose = false))

        composeRule.onNodeWithContentDescription("Close").assertDoesNotExist()
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()

        assertEquals(listOf(-1), closes)
        composeRule.onNodeWithText("Leave Chat?").assertDoesNotExist()
    }

    @Test
    fun `a timed message times out through onTimeout, not onClose`() {
        var timeouts = 0
        host()
        show(confirm(timeoutSeconds = 2, onTimeout = { timeouts++ }))

        composeRule.mainClock.advanceTimeBy(2_500)
        composeRule.waitForIdle()

        assertEquals(1, timeouts)
        assertEquals(emptyList(), closes)
        assertEquals(emptyList(), BottomBarManager.messages.value)
        composeRule.onNodeWithText("Leave Chat?").assertDoesNotExist()
    }

    @Test
    fun `a timed message waits for the accessibility timeout the user asked for`() {
        var timeouts = 0
        val tenTimesLonger = object : AccessibilityManager {
            override fun calculateRecommendedTimeoutMillis(
                originalTimeoutMillis: Long,
                containsIcons: Boolean,
                containsText: Boolean,
                containsControls: Boolean,
            ): Long = originalTimeoutMillis * 10
        }
        composeRule.setContent {
            DesignSystem {
                CompositionLocalProvider(LocalAccessibilityManager provides tenTimesLonger) {
                    BottomBarContainer(rememberBarManager().barMessages)
                }
            }
        }
        composeRule.waitForIdle()
        show(confirm(timeoutSeconds = 2, onTimeout = { timeouts++ }))

        composeRule.mainClock.advanceTimeBy(2_500)
        composeRule.waitForIdle()
        assertEquals(0, timeouts)
        composeRule.onNodeWithText("Leave Chat?").assertIsDisplayed()

        composeRule.mainClock.advanceTimeBy(18_000)
        composeRule.waitForIdle()
        assertEquals(1, timeouts)
        composeRule.onNodeWithText("Leave Chat?").assertDoesNotExist()
    }

    @Test
    fun `a message the manager drops goes down with no callback`() {
        host()
        show(confirm())

        BottomBarManager.clear()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Leave Chat?").assertDoesNotExist()
        assertEquals(emptyList(), closes)
    }

    @Test
    fun `the next message rises once the first is down`() {
        host()
        show(confirm())
        BottomBarManager.showError(title = "Something Went Wrong", message = "Please try again.")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Something Went Wrong").assertDoesNotExist()

        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Something Went Wrong").assertIsDisplayed()
        composeRule.onNodeWithText("OK").assertIsDisplayed()
    }

    @Test
    fun `the checkbox starts unchecked and reports each change`() {
        val changes = mutableListOf<Boolean>()
        host()
        show(
            BottomBarMessage(
                title = "Open Link?",
                actions = listOf(BottomBarAction("Open")),
                showCancel = true,
                type = BottomBarMessageType.INFO,
                checkbox = BottomBarCheckbox("Don't ask again") { changes += it },
            )
        )

        composeRule.onNodeWithTag(BottomBarCheckboxTestTag).assertIsOff().performClick()
        composeRule.onNodeWithTag(BottomBarCheckboxTestTag).assertIsOn().performClick()

        assertEquals(listOf(true, false), changes)
    }

    @Test
    fun `a card action is an option row that acts and closes with its index`() {
        var picked = ""
        host()
        show(
            BottomBarMessage(
                title = "Add Money With",
                actions = listOf(
                    card("Debit Card") { picked = "card" },
                    card("Phantom") { picked = "phantom" },
                ),
                showCancel = false,
                type = BottomBarMessageType.DEFAULT,
                onClose = { closes += it.index },
            )
        )

        composeRule.onNodeWithTag("Phantom").performClick()
        composeRule.waitForIdle()

        assertEquals("phantom", picked)
        assertEquals(listOf(1), closes)
    }

    @Test
    fun `a system OK reports no selection`() {
        host()
        show(
            BottomBarMessage(
                title = "Sent",
                actions = listOf(BottomBarAction.Ok),
                showCancel = false,
                type = BottomBarMessageType.SUCCESS,
                onClose = { closes += it.index },
            )
        )

        composeRule.onNodeWithText("OK").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(-1), closes)
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }



    @Test
    fun `a tray without a scrim leaves the screen behind it live`() {
        host()
        show(confirm(isDismissible = false).copy(showScrim = false))

        composeRule.onNodeWithText("Screen").performClick()

        assertEquals(1, screenTaps)
        composeRule.onNodeWithText("Leave Chat?").assertIsDisplayed()
    }

    @Test
    fun `a scrimmed tray keeps the screen behind it out of reach`() {
        host()
        show(confirm(isDismissible = false))

        composeRule.onNodeWithText("Screen").performClick()

        assertEquals(0, screenTaps)
    }

    private fun card(title: String, onClick: () -> Unit) = BottomBarAction(
        text = AnnotatedString(title),
        inlineContentMap = emptyMap(),
        style = BottomBarButtonStyle.Filled,
        testTag = title,
        content = { Text(title) },
        onClick = onClick,
    )
}
