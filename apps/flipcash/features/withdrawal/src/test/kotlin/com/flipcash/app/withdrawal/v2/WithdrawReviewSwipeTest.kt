package com.flipcash.app.withdrawal.v2

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.flipcash.shared.payments.withdrawal.WithdrawalBalance
import com.flipcash.shared.payments.withdrawal.WithdrawalFunding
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
    val composeTestRule = createComposeRule()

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
                    WithdrawalBalance(WithdrawalFunding.DOLLARS_ID, 4_000_000, null),
                    WithdrawalBalance("tok-a", 10_000_000, null),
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
    }

    private fun show(harness: Harness) {
        composeTestRule.setContent {
            DesignSystem {
                WithdrawReviewContent(
                    state = harness.state,
                    onConfirm = { harness.confirmedOn += it },
                    onAccept = {},
                    onShowBreakdown = {},
                    onShowFeesInfo = {},
                    onBack = {},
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
}
