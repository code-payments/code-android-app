package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.payments.withdrawal.WithdrawalBalance
import com.flipcash.shared.payments.withdrawal.WithdrawalFunding
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.getcode.opencode.model.financial.CurrencyCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WithdrawReviewModelTest {

    private val dollars = WithdrawalFunding.DOLLARS_ID

    /** Dollars 4.00 and a 10.00 balance: a 6.00 withdrawal is mixed, a 3.00 one is Dollars-only. */
    private fun inputs(flat: Long = 250_000) = WithdrawalFundingInputs(
        currency = CurrencyCode.USD,
        minorDigits = 2,
        flatFeeMicros = flat,
        balances = listOf(
            WithdrawalBalance(dollars, 4_000_000, null),
            WithdrawalBalance("tok-a", 10_000_000, null),
        ),
    )

    private class Rig(test: TestScope, initial: WithdrawalFundingInputs, amount: Long) {
        val feed = MutableSharedFlow<WithdrawalFundingInputs?>()
        val scope = CoroutineScope(UnconfinedTestDispatcher(test.testScheduler) + SupervisorJob())
        val model = WithdrawReviewModel(scope, "ADDRESS", amount, initial, feed)
        val confirmations = mutableListOf<ReviewConfirmation>()
        val state get() = model.state.value

        init {
            scope.launch { model.confirmed.collect { confirmations += it } }
        }

        suspend fun emit(inputs: WithdrawalFundingInputs) = feed.emit(inputs)
    }

    @Test
    fun `a mixed amount opens a mixed review ready to swipe`() = runTest {
        val rig = Rig(this, inputs(), 6_000_000)
        assertEquals(ReviewCard.Mixed, rig.state.card)
        assertEquals(ReviewPhase.Ready, rig.state.phase)
        assertTrue(rig.state.canSwipe && rig.state.showsWarning && !rig.state.showsAccept)
        // Receive is the entered amount less the flat fee, whatever the conversion fees are.
        assertEquals(6_000_000 - 250_000, rig.state.receiveMicros)
        assertTrue(rig.state.conversionFeeMicros > 0)
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `a Dollars-only amount opens a Dollars-only review and never refreshes`() = runTest {
        val rig = Rig(this, inputs(), 3_000_000)
        assertEquals(ReviewCard.DollarsOnly, rig.state.card)
        assertEquals(0L, rig.state.conversionFeeMicros)
        rig.emit(inputs(flat = 300_000))
        assertEquals(ReviewPhase.Ready, rig.state.phase)
        assertEquals(QuotePill.None, rig.state.pill)
        assertEquals(3_000_000 - 300_000, rig.state.receiveMicros)
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `a real change shows 3_5 with the previous estimate kept and the swipe off`() = runTest {
        val rig = Rig(this, inputs(), 6_000_000)
        val before = rig.state
        rig.emit(inputs(flat = 260_000))
        val s = rig.state
        assertEquals(ReviewPhase.Refreshing, s.phase)
        assertEquals(QuotePill.Updating, s.pill)
        assertEquals(before.receiveMicros, s.receiveMicros)
        assertFalse(s.canSwipe)
        assertNotEquals(before.generation, s.generation)
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `an unchanged emission does not refresh`() = runTest {
        val rig = Rig(this, inputs(), 6_000_000)
        rig.emit(inputs())
        assertEquals(ReviewPhase.Ready, rig.state.phase)
        assertEquals(QuotePill.None, rig.state.pill)
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `a rise lands as 3_5b and the pill clears after two seconds`() = runTest {
        val rig = Rig(this, inputs(), 6_000_000)
        val before = rig.state.receiveMicros
        rig.emit(inputs(flat = 200_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        val landed = rig.state
        assertEquals(ReviewPhase.Ready, landed.phase)
        assertEquals(QuotePill.Updated, landed.pill)
        assertEquals(6_000_000 - 200_000, landed.receiveMicros)
        assertEquals(before, landed.rollFromMicros)
        assertTrue(landed.canSwipe)
        advanceTimeBy(1_999)
        assertEquals(QuotePill.Updated, rig.state.pill)
        advanceTimeBy(2)
        assertEquals(QuotePill.None, rig.state.pill)
        assertNull(rig.state.rollFromMicros)
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    /** 10.00 withdrawn on a 2.50 flat fee receives 9.75; 1% of that is 97_500 micros. */
    private fun tenDollarRig(test: TestScope) = Rig(
        test,
        WithdrawalFundingInputs(
            CurrencyCode.USD, 2, 250_000,
            listOf(WithdrawalBalance(dollars, 4_000_000, null), WithdrawalBalance("tok-a", 20_000_000, null)),
        ),
        10_000_000,
    )

    private fun ten(flat: Long) = WithdrawalFundingInputs(
        CurrencyCode.USD, 2, flat,
        listOf(WithdrawalBalance(dollars, 4_000_000, null), WithdrawalBalance("tok-a", 20_000_000, null)),
    )

    @Test
    fun `exactly 1 percent down is still 3_5b`() = runTest {
        val rig = tenDollarRig(this)
        rig.emit(ten(347_500))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Ready, rig.state.phase)
        assertEquals(QuotePill.Updated, rig.state.pill)
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `one micro past 1 percent is 3_5c with the callout numbers`() = runTest {
        val rig = tenDollarRig(this)
        rig.emit(ten(347_501))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        val s = rig.state
        assertEquals(ReviewPhase.Dropped, s.phase)
        assertEquals(QuoteDrop(previousMicros = 9_750_000, newMicros = 9_652_499), s.drop)
        assertTrue(s.showsAccept && !s.showsWarning && !s.canSwipe)
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `a drop of two cents on one dollar is 3_5c`() = runTest {
        val rig = Rig(
            this,
            WithdrawalFundingInputs(
                CurrencyCode.USD, 2, 0,
                listOf(WithdrawalBalance(dollars, 100_000, null), WithdrawalBalance("tok-a", 20_000_000, null)),
            ),
            1_000_000,
        )
        assertEquals(ReviewCard.Mixed, rig.state.card)
        rig.emit(
            WithdrawalFundingInputs(
                CurrencyCode.USD, 2, 20_000,
                listOf(WithdrawalBalance(dollars, 100_000, null), WithdrawalBalance("tok-a", 20_000_000, null)),
            ),
        )
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Dropped, rig.state.phase)
        assertEquals(QuoteDrop(1_000_000, 980_000), rig.state.drop)
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `nothing can be submitted on 3_5c, while refreshing, or on a stale generation`() = runTest {
        val rig = tenDollarRig(this)
        val ready = rig.state.generation
        rig.emit(ten(400_000))
        assertFalse(rig.model.onConfirm(ready))
        assertFalse(rig.model.onConfirm(rig.state.generation))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Dropped, rig.state.phase)
        assertFalse(rig.model.onConfirm(rig.state.generation))
        assertFalse(rig.model.onConfirm(ready))
        assertTrue(rig.confirmations.isEmpty())
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `a drag begun before a refresh cannot commit after it lands`() = runTest {
        val rig = Rig(this, inputs(), 6_000_000)
        val dragGeneration = rig.state.generation
        rig.emit(inputs(flat = 200_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertTrue(rig.state.canSwipe)
        assertFalse(rig.model.onConfirm(dragGeneration))
        assertTrue(rig.model.onConfirm(rig.state.generation))
        assertEquals(1, rig.confirmations.size)
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `an unaccepted drop stays the baseline so a small rise cannot launder it`() = runTest {
        val rig = tenDollarRig(this)
        // 2% down: 3_5c.
        rig.emit(ten(445_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Dropped, rig.state.phase)
        // 0.5% back up from the dropped value, still more than 1% under the 9.75 baseline.
        rig.emit(ten(400_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Dropped, rig.state.phase)
        assertEquals(QuoteDrop(9_750_000, 9_600_000), rig.state.drop)
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `accepting returns to 3_4 with the new estimate and a swipe at rest`() = runTest {
        val rig = tenDollarRig(this)
        rig.emit(ten(445_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        val dropGeneration = rig.state.generation
        rig.model.onAccept()
        val s = rig.state
        assertEquals(ReviewPhase.Ready, s.phase)
        assertEquals(10_000_000 - 445_000, s.receiveMicros)
        assertEquals(QuotePill.None, s.pill)
        assertNull(s.drop)
        assertTrue(s.canSwipe && s.showsWarning)
        assertNotEquals(dropGeneration, s.generation)
        assertTrue(rig.model.onConfirm(s.generation))
        // The accepted estimate is the new baseline.
        rig.emit(ten(450_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Ready, rig.state.phase)
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `a second change mid refresh heads for the newest plan and lands once`() = runTest {
        val rig = tenDollarRig(this)
        rig.emit(ten(300_000))
        advanceTimeBy(300)
        rig.emit(ten(200_000))
        advanceTimeBy(300)
        assertEquals(ReviewPhase.Refreshing, rig.state.phase)
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS)
        assertEquals(ReviewPhase.Ready, rig.state.phase)
        assertEquals(10_000_000 - 200_000, rig.state.receiveMicros)
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `a plan that stops being sendable or flips card makes the review unavailable`() = runTest {
        val rig = Rig(this, inputs(), 6_000_000)
        // Dollars shrink and the balance can no longer cover it: not sendable.
        rig.emit(
            WithdrawalFundingInputs(
                CurrencyCode.USD, 2, 250_000,
                listOf(WithdrawalBalance(dollars, 1_000_000, null), WithdrawalBalance("tok-a", 1_000_000, null)),
            ),
        )
        assertEquals(ReviewPhase.Unavailable, rig.state.phase)
        assertFalse(rig.state.canSwipe)
        assertFalse(rig.model.onConfirm(rig.state.generation))
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()

        val flip = Rig(this, inputs(), 6_000_000)
        // Dollars grow past the amount: Dollars-only now.
        flip.emit(
            WithdrawalFundingInputs(
                CurrencyCode.USD, 2, 250_000,
                listOf(WithdrawalBalance(dollars, 9_000_000, null), WithdrawalBalance("tok-a", 10_000_000, null)),
            ),
        )
        assertEquals(ReviewPhase.Unavailable, flip.state.phase)
        flip.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }
}
