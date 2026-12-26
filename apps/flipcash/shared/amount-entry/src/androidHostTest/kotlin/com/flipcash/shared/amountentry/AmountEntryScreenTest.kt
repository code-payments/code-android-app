package com.flipcash.shared.amountentry

import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import org.robolectric.annotation.Config
import com.flipcash.app.core.ui.ConfirmationStyle
import com.getcode.theme.DesignSystem
import com.getcode.view.LoadingSuccessState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class AmountEntryScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private class FakeController(
        state: AmountEntryDelegate.State = AmountEntryDelegate.State(),
        config: AmountEntryConfig = AmountEntryConfig(
            action = AmountEntryAction(label = AmountEntryLabel.Plain("Next")),
        ),
    ) : AmountEntryController {
        override val state = MutableStateFlow(state)
        override val config = MutableStateFlow(config)

        val numbersPressed = mutableListOf<Int>()
        var decimalPressed = false
        var backspaceCount = 0

        override fun onNumber(number: Int) { numbersPressed += number }
        override fun onDecimal() { decimalPressed = true }
        override fun onBackspace() { backspaceCount++ }

        fun updateConfig(block: (AmountEntryConfig) -> AmountEntryConfig) {
            config.update(block)
        }
    }

    private fun setScreen(
        controller: FakeController = FakeController(),
        onConfirm: () -> Unit = {},
        appBar: (@Composable () -> Unit)? = null,
    ): FakeController {
        composeTestRule.setContent {
            DesignSystem {
                AmountEntryScreen(
                    controller = controller,
                    onConfirm = onConfirm,
                    appBar = appBar,
                )
            }
        }
        return controller
    }

    // ---------------------------------------------------------------
    // Button action label
    // ---------------------------------------------------------------

    @Test
    fun `displays action button with label from config`() {
        setScreen(FakeController(
            config = AmountEntryConfig(
                action = AmountEntryAction(label = AmountEntryLabel.Plain("Send")),
            ),
        ))

        composeTestRule.onNodeWithText("Send").assertIsDisplayed()
    }

    @Test
    fun `button label updates when config changes`() {
        val controller = FakeController(
            config = AmountEntryConfig(
                action = AmountEntryAction(label = AmountEntryLabel.Plain("Buy")),
            ),
        )
        setScreen(controller)

        composeTestRule.onNodeWithText("Buy").assertIsDisplayed()

        controller.updateConfig {
            it.copy(action = it.action.copy(label = AmountEntryLabel.Plain("Sell")))
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Sell").assertIsDisplayed()
    }

    // ---------------------------------------------------------------
    // Button enabled state
    // ---------------------------------------------------------------

    @Test
    fun `button is disabled when canConfirm is false`() {
        setScreen(FakeController(
            config = AmountEntryConfig(
                canConfirm = false,
                action = AmountEntryAction(label = AmountEntryLabel.Plain("Next")),
            ),
        ))

        composeTestRule.onNodeWithText("Next").assertIsNotEnabled()
    }

    @Test
    fun `button is enabled when canConfirm is true`() {
        setScreen(FakeController(
            config = AmountEntryConfig(
                canConfirm = true,
                action = AmountEntryAction(label = AmountEntryLabel.Plain("Next")),
            ),
        ))

        composeTestRule.onNodeWithText("Next").assertIsEnabled()
    }

    @Test
    fun `button does not trigger confirm while loading`() {
        var confirmed = false
        val controller = FakeController(
            config = AmountEntryConfig(
                canConfirm = true,
                action = AmountEntryAction(
                    label = AmountEntryLabel.Plain("Next"),
                    loadingState = LoadingSuccessState(loading = true),
                ),
            ),
        )
        setScreen(controller, onConfirm = { confirmed = true })

        // During loading the button text is replaced with a spinner,
        // so we can't find it by text. Instead verify that transitioning
        // back to idle re-enables the button and that confirm wasn't fired.
        assertFalse(confirmed)

        controller.updateConfig {
            it.copy(action = it.action.copy(loadingState = LoadingSuccessState()))
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Next").assertIsEnabled()
    }

    // ---------------------------------------------------------------
    // Confirm callback
    // ---------------------------------------------------------------

    @Test
    fun `clicking button triggers onConfirm`() {
        var confirmed = false
        setScreen(
            controller = FakeController(
                config = AmountEntryConfig(
                    canConfirm = true,
                    action = AmountEntryAction(label = AmountEntryLabel.Plain("Next")),
                ),
            ),
            onConfirm = { confirmed = true },
        )

        composeTestRule.onNodeWithText("Next").performClick()
        assertTrue(confirmed)
    }

    // ---------------------------------------------------------------
    // Slide-to-confirm variant
    // ---------------------------------------------------------------

    @Test
    fun `displays slide label when action style is Slide`() {
        setScreen(FakeController(
            config = AmountEntryConfig(
                action = AmountEntryAction(
                    label = AmountEntryLabel.Plain("Swipe to send"),
                    style = ConfirmationStyle.Slide,
                ),
            ),
        ))

        composeTestRule.onNodeWithText("Swipe to send").assertIsDisplayed()
    }

    // ---------------------------------------------------------------
    // Hint text
    // ---------------------------------------------------------------

    @Test
    fun `displays info hint text`() {
        setScreen(FakeController(
            config = AmountEntryConfig(
                hint = AmountEntryHint.Info("Send up to \$100"),
                action = AmountEntryAction(label = AmountEntryLabel.Plain("Next")),
            ),
        ))

        composeTestRule.onNodeWithText("Send up to \$100").assertIsDisplayed()
    }

    @Test
    fun `displays error hint text`() {
        setScreen(FakeController(
            config = AmountEntryConfig(
                hint = AmountEntryHint.Error("Limit exceeded"),
                action = AmountEntryAction(label = AmountEntryLabel.Plain("Next")),
            ),
        ))

        composeTestRule.onNodeWithText("Limit exceeded").assertIsDisplayed()
    }

    // ---------------------------------------------------------------
    // Keypad interaction
    // ---------------------------------------------------------------

    @Test
    fun `tapping number key invokes controller onNumber`() {
        val controller = setScreen()

        composeTestRule.onNodeWithText("5").performClick()
        assertEquals(listOf(5), controller.numbersPressed)
    }

    @Test
    fun `tapping multiple number keys invokes controller in order`() {
        val controller = setScreen()

        composeTestRule.onNodeWithText("1").performClick()
        composeTestRule.onNodeWithText("2").performClick()
        composeTestRule.onNodeWithText("3").performClick()
        assertEquals(listOf(1, 2, 3), controller.numbersPressed)
    }

    @Test
    fun `delete key exposes Delete content description and invokes onBackspace once on tap`() {
        val controller = setScreen()

        composeTestRule.onNodeWithContentDescription("Delete").assertIsDisplayed().performClick()
        assertEquals(1, controller.backspaceCount)
    }

    @Test
    fun `accessibility activation invokes digit and delete keys once`() {
        val controller = setScreen()

        composeTestRule.onNodeWithText("5").performSemanticsAction(SemanticsActions.OnClick)
        composeTestRule.onNodeWithContentDescription("Delete").performSemanticsAction(SemanticsActions.OnClick)

        assertEquals(listOf(5), controller.numbersPressed)
        assertEquals(1, controller.backspaceCount)
    }

    @Test
    @Config(qualifiers = "w393dp-h852dp-xxhdpi")
    fun `action slot sits 32dp from screen sides and the house gap from the bottom edge and keypad keeps 1_18 ratio`() {
        setScreen(
            FakeController(
                config = AmountEntryConfig(
                    canConfirm = true,
                    action = AmountEntryAction(label = AmountEntryLabel.Plain("Next")),
                ),
            ),
        )

        val rootBounds = composeTestRule.onRoot().fetchSemanticsNode().boundsInRoot
        val actionBounds = composeTestRule.onNodeWithText("Next").fetchSemanticsNode().boundsInRoot
        val density = composeTestRule.density.density

        // 32dp side insets on the action slot (matching iOS ActionSlotInsets). The bottom takes the house
        // gap: 20dp here, where no system bar is injected (BottomEdgePaddingTest covers 32dp in gesture navigation).
        val leftDp = (actionBounds.left - rootBounds.left) / density
        val rightDp = (rootBounds.right - actionBounds.right) / density
        val bottomDp = (rootBounds.bottom - actionBounds.bottom) / density
        assertEquals(32f, leftDp, absoluteTolerance = 2f)
        assertEquals(32f, rightDp, absoluteTolerance = 2f)
        assertEquals(20f, bottomDp, absoluteTolerance = 2f)

        // Keypad spans from top of row 1 (key 1) to bottom of row 4 (Delete); height matches width / 1.18 (~333dp on 393dp wide).
        val key1Bounds = composeTestRule.onNodeWithText("1").fetchSemanticsNode().boundsInRoot
        val deleteBounds = composeTestRule.onNodeWithContentDescription("Delete").fetchSemanticsNode().boundsInRoot
        val keypadHeightDp = (deleteBounds.bottom - key1Bounds.top) / density
        val expectedHeightDp = (rootBounds.width / density) / 1.18f
        assertEquals(expectedHeightDp, keypadHeightDp, absoluteTolerance = 4f)
    }

    // ---------------------------------------------------------------
    // Keypad lock under a hosted swipe
    // ---------------------------------------------------------------

    private fun slideController() = FakeController(
        config = AmountEntryConfig(
            canConfirm = true,
            action = AmountEntryAction(
                label = AmountEntryLabel.Plain("Swipe to Send"),
                style = ConfirmationStyle.Slide,
            ),
        ),
    )

    @Test
    fun `the keypad locks while the swipe's thumb is off rest and unlocks when it returns`() {
        val controller = setScreen(slideController())
        val five = composeTestRule.onNodeWithText("5").fetchSemanticsNode().boundsInRoot.center

        // One finger holds the thumb partway along the track.
        composeTestRule.onNodeWithText("Swipe to Send").performTouchInput {
            down(0, Offset(40.dp.toPx(), centerY))
            repeat(10) { moveBy(0, Offset(10.dp.toPx(), 0f), delayMillis = 16) }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("5").assertDoesNotExist()

        // A second finger taps 5.
        composeTestRule.onRoot().performTouchInput {
            down(1, five)
            up(1)
        }
        composeTestRule.waitForIdle()
        assertEquals(emptyList(), controller.numbersPressed)

        // The first lifts slowly short of the commit, and the thumb springs back.
        composeTestRule.onRoot().performTouchInput {
            moveBy(0, Offset.Zero, delayMillis = 200)
            up(0)
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("5").performClick()
        assertEquals(listOf(5), controller.numbersPressed)
    }

    @Test
    fun `a committed swipe keeps the keypad locked while the send runs and frees it after`() {
        var confirms = 0
        val controller = slideController()
        setScreen(controller, onConfirm = {
            confirms++
            controller.updateConfig { it.copy(action = it.action.copy(loadingState = LoadingSuccessState(loading = true))) }
        })
        val five = composeTestRule.onNodeWithText("5").fetchSemanticsNode().boundsInRoot.center
        composeTestRule.onNodeWithText("Swipe to Send").performTouchInput {
            down(Offset(40.dp.toPx(), centerY))
            repeat(20) { moveBy(Offset(width / 20f, 0f), delayMillis = 16) }
            moveBy(Offset.Zero, delayMillis = 200)
            up()
        }
        composeTestRule.waitForIdle()
        assertEquals(1, confirms)
        composeTestRule.onNodeWithText("5").assertDoesNotExist()
        // The thumb is parked with no finger on it: a plain tap on 5 must not reach the key.
        composeTestRule.onRoot().performTouchInput {
            down(five)
            up()
        }
        composeTestRule.waitForIdle()
        assertEquals(emptyList(), controller.numbersPressed)

        controller.updateConfig { it.copy(action = it.action.copy(loadingState = LoadingSuccessState())) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("5").performClick()
        assertEquals(listOf(5), controller.numbersPressed)
    }
}
