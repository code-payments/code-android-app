package com.flipcash.app.withdrawal.v2

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.theme.DesignSystem
import com.getcode.theme.SwipeMetrics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The review's swipe commits money, so a drag in flight when the quote refreshes must not finish the
 * withdrawal against numbers the person never saw. These replay a finger: down on the thumb, drag, the
 * state flips under it, the finger keeps moving and lifts.
 */
@RunWith(RobolectricTestRunner::class)
class WithdrawReviewSwipeTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private fun readyState(): ReviewState {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val model = WithdrawReviewModel(
            scope = scope,
            address = "ADDRESS",
            amountMicros = 6_000_000,
            initial = WithdrawalFundingInputs(
                currency = CurrencyCode.USD,
                minorDigits = 2,
                flatFeeMicros = 250_000,
                balances = listOf(
                    dollars(4_000_000),
                    token("tok-a", 10_000_000),
                ),
                usdRate = AT_PAR,
            ),
            funding = MutableSharedFlow(),
        )
        return model.state.value.also { scope.cancel() }
    }

    private class Harness(initial: ReviewState) {
        var state by mutableStateOf(initial)
        val confirmedOn = mutableListOf<Int>()
        var submit by mutableStateOf(SubmitState())
        var taps = 0
        var backs = 0
        var leaves = 0
    }

    private fun show(harness: Harness) {
        composeTestRule.setContent {
            DesignSystem {
                WithdrawReviewContent(
                    state = harness.state,
                    onConfirm = { harness.confirmedOn += it },
                    onAccept = { harness.taps++ },
                    onShowBreakdown = { harness.taps++ },
                    onShowFeesInfo = { harness.taps++ },
                    onBack = { harness.backs++ },
                    onLeave = { harness.leaves++ },
                    submit = harness.submit,
                )
            }
        }
    }

    private val swipe get() = composeTestRule.onNodeWithContentDescription("Swipe to Withdraw")

    private fun TouchInjectionScope.thumb() = Offset(40.dp.toPx(), centerY)

    /** The thumb's travel: the track less its insets and the 84 dp thumb. */
    private fun TouchInjectionScope.travel(): Float =
        width - 8.dp.toPx() - SwipeMetrics.ThumbWidth.toPx()

    @Test
    fun `a full swipe from rest confirms once on the current generation`() {
        val harness = Harness(readyState())
        show(harness)

        swipe.performTouchInput {
            down(thumb())
            repeat(20) { moveBy(Offset(travel() * 0.06f, 0f), delayMillis = 16) }
            up()
        }
        composeTestRule.waitForIdle()

        assertEquals(listOf(harness.state.generation), harness.confirmedOn)
    }

    @Test
    fun `a drag in flight when the quote refreshes never confirms and needs a fresh gesture`() {
        val harness = Harness(readyState())
        val before = harness.state
        show(harness)

        swipe.performTouchInput {
            down(thumb())
            // About 60% of the way, then the quote starts refreshing under the finger.
            repeat(10) { moveBy(Offset(travel() * 0.06f, 0f), delayMillis = 16) }
        }
        harness.state = before.copy(
            phase = ReviewPhase.Refreshing,
            pill = QuotePill.Updating,
            generation = before.generation + 1,
        )
        composeTestRule.waitForIdle()
        swipe.assertIsNotEnabled()
        // The quote lands on the same finger; the swipe is armed again, but this drag is gone.
        harness.state = harness.state.copy(phase = ReviewPhase.Ready, pill = QuotePill.None)
        composeTestRule.waitForIdle()
        swipe.performTouchInput {
            // The finger carries on to the end of the track and lifts.
            repeat(10) { moveBy(Offset(travel() * 0.06f, 0f), delayMillis = 16) }
            up()
        }
        composeTestRule.waitForIdle()

        assertTrue(harness.confirmedOn.isEmpty(), "the interrupted drag confirmed on ${harness.confirmedOn}")
        swipe.assertIsEnabled()

        // A fresh gesture from rest on the new generation commits once.
        swipe.performTouchInput {
            down(thumb())
            repeat(20) { moveBy(Offset(travel() * 0.06f, 0f), delayMillis = 16) }
            up()
        }
        composeTestRule.waitForIdle()
        assertEquals(listOf(harness.state.generation), harness.confirmedOn)
    }

    @Test
    fun `3_5c shows Accept New Amount where the swipe was and nothing can be swiped`() {
        val harness = Harness(readyState())
        val before = harness.state
        harness.state = before.copy(
            phase = ReviewPhase.Dropped,
            drop = QuoteDrop(previousCents = before.receiveUsdcCents, newCents = before.receiveUsdcCents - 23),
            generation = before.generation + 1,
        )
        show(harness)

        composeTestRule.onNodeWithText("Accept New Amount").assertExists()
        composeTestRule.onNodeWithContentDescription("Swipe to Withdraw").assertDoesNotExist()
        assertTrue(harness.confirmedOn.isEmpty())
    }

    @Test
    fun `the swipe and the card's rows are off from the swipe until it is answered`() {
        val harness = Harness(readyState())
        harness.submit = SubmitState(phase = SubmitPhase.Submitting, signal = SwipeSignal.Loading)
        show(harness)
        val rows = composeTestRule.onAllNodes(hasClickAction() and hasRole(Role.Button) and isNotEnabled())
        val locked = rows.fetchSemanticsNodes().size
        assertTrue(locked >= 2, "the amount and conversion fee rows: $locked")
        repeat(locked) { rows[it].performClick() }
        composeTestRule.waitForIdle()
        assertEquals(0, harness.taps)

        harness.submit = SubmitState()
        composeTestRule.waitForIdle()
        assertEquals(0, rows.fetchSemanticsNodes().size, "the rows are back with the card")
    }

    @Test
    fun `back behind Still Processing leaves for Money, mid check too, and never opens an earlier screen`() {
        val harness = Harness(readyState())
        harness.submit = SubmitState(tray = SubmitTray.StillProcessing)
        show(harness)
        for ((presses, checking) in listOf(false, true).withIndex()) {
            harness.submit = harness.submit.copy(checking = checking)
            composeTestRule.waitForIdle()
            composeTestRule.runOnUiThread { composeTestRule.activity.onBackPressedDispatcher.onBackPressed() }
            composeTestRule.onNodeWithTag("action_back").performClick()
            composeTestRule.waitForIdle()
            assertEquals(2 * (presses + 1), harness.leaves, "system back and the bar's back, checking=$checking")
            assertEquals(0, harness.backs)
        }
    }

    @Test
    fun `back goes to the address before a swipe and nowhere while one is submitting`() {
        val harness = Harness(readyState())
        show(harness)
        composeTestRule.onNodeWithTag("action_back").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, harness.backs)

        harness.submit = SubmitState(phase = SubmitPhase.Submitting, signal = SwipeSignal.Loading)
        composeTestRule.waitForIdle()
        composeTestRule.runOnUiThread { composeTestRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeTestRule.onNodeWithTag("action_back").assertDoesNotExist()
        assertEquals(1, harness.backs)
        assertEquals(0, harness.leaves)
        assertTrue(!composeTestRule.activity.isFinishing, "the flow stays")
    }

    private fun hasRole(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)
}
