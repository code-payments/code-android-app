package com.getcode.ui.components.tray

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.getcode.navigation.scenes.LocalTraySheetDismissLock
import com.getcode.theme.DesignSystem
import com.getcode.theme.SwipeMetrics
import com.getcode.ui.components.SwipeControlFailure
import com.getcode.ui.components.SwipeRetry
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * UI tests for tray swipe actions: real finger drag through failure -> retry -> success, plus
 * in-flight locking of the X button, `LocalTraySendInFlight`, and `LocalTraySheetDismissLock`.
 */
@RunWith(RobolectricTestRunner::class)
class TraySwipeUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `swiping through failure shows Try Again and a second swipe completes`() {
        var attempts = 0
        var completions = 0

        composeRule.setContent {
            DesignSystem {
                Tray(
                    title = "Send Invite to @carol?",
                    onClose = {},
                    actions = listOf(
                        TrayAction.swipe(
                            title = "Swipe to Invite",
                            retry = SwipeRetry("Try Again", "Couldn't send invite. Try again."),
                            testTag = "tray_swipe",
                            action = {
                                attempts += 1
                                if (attempts == 1) throw SwipeControlFailure()
                            },
                            completion = { completions += 1 },
                        ),
                    ),
                )
            }
        }
        composeRule.waitForIdle()

        // First real finger drag: fails with SwipeControlFailure and relabels to "Try Again".
        dragSwipeToEnd("tray_swipe")
        composeRule.mainClock.advanceTimeBy(SwipeMetrics.FailureHoldMillis + 500L)
        composeRule.waitForIdle()

        assertEquals(1, attempts)
        assertEquals(0, completions)
        composeRule.onNodeWithText("Try Again").assertIsDisplayed()

        // Second real finger drag: succeeds, holds check 1s, runs completion.
        dragSwipeToEnd("tray_swipe")
        composeRule.mainClock.advanceTimeBy(SwipeMetrics.SuccessHoldMillis + 500L)
        composeRule.waitForIdle()

        assertEquals(2, attempts)
        assertEquals(1, completions)
    }

    @Test
    fun `an in-flight swipe locks the sheet, disables the X, and unlocks on dispose`() {
        val gate = CompletableDeferred<Unit>()
        var dismissLocked = false
        var sendInFlightObserved = false
        var closes = 0
        var showTray by mutableStateOf(true)

        composeRule.setContent {
            DesignSystem {
                CompositionLocalProvider(
                    LocalTraySheetDismissLock provides { dismissLocked = it },
                ) {
                    if (showTray) {
                        Tray(
                            title = "Send Invite to @carol?",
                            onClose = { closes += 1 },
                            actions = listOf(
                                TrayAction.swipe(
                                    title = "Swipe to Invite",
                                    testTag = "tray_swipe",
                                    action = { gate.await() },
                                ),
                            ),
                        ) {
                            sendInFlightObserved = LocalTraySendInFlight.current
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertFalse(dismissLocked)
        assertFalse(sendInFlightObserved)

        // Commit swipe; action suspends on gate.
        dragSwipeToEnd("tray_swipe")
        composeRule.waitForIdle()

        assertTrue(dismissLocked, "sheet dismiss lock should be active while swipe sends")
        assertTrue(sendInFlightObserved, "LocalTraySendInFlight should be true while swipe sends")
        composeRule.onNodeWithContentDescription("Close").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Close").performClick()
        assertEquals(0, closes)

        // Disposing the tray mid-send must release the sheet dismiss lock.
        showTray = false
        composeRule.waitForIdle()
        assertFalse(dismissLocked, "sheet dismiss lock must clear when tray is disposed")

        gate.complete(Unit)
    }

    private fun dragSwipeToEnd(tag: String) {
        composeRule.onNodeWithTag(tag).performTouchInput {
            val y = centerY
            val startX = left + width * 0.1f
            val endX = right - width * 0.05f
            down(Offset(startX, y))
            val steps = 10
            for (i in 1..steps) {
                advanceEventTime(16L)
                val x = startX + (endX - startX) * (i / steps.toFloat())
                moveTo(Offset(x, y))
            }
            up()
        }
    }
}
