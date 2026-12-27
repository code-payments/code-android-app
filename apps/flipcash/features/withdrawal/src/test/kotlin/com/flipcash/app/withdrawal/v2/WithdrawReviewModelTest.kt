package com.flipcash.app.withdrawal.v2

import com.flipcash.app.tokens.Rational
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalHolding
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
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WithdrawReviewModelTest {

    /** Dollars 4.00 and a 10.00 balance: a 6.00 withdrawal is mixed, a 3.00 one is Dollars-only. */
    private fun inputs(flat: Long = 250_000) = WithdrawalFundingInputs(
        currency = CurrencyCode.USD,
        minorDigits = 2,
        flatFeeMicros = flat,
        balances = listOf(
            dollars(4_000_000),
            token("tok-a", 10_000_000),
        ),
        usdRate = AT_PAR,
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
    fun `more tokens behind the same figures needs a new swipe`() = runTest {
        fun priced(quarksPerMicro: Long) = WithdrawalFundingInputs(
            CurrencyCode.USD, 2, 250_000,
            listOf(
                dollars(4_000_000),
                WithdrawalHolding.token("tok-a", 10_000_000 * quarksPerMicro, LinearPricing(quarksPerMicro = quarksPerMicro))!!,
            ),
            AT_PAR,
        )
        val rig = Rig(this, priced(100), 6_000_000)
        val before = rig.state
        rig.emit(priced(101))
        assertEquals(ReviewPhase.Refreshing, rig.state.phase)
        assertFalse(rig.model.onConfirm(before.generation))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)

        val landed = rig.state
        fun figures(state: ReviewState) = state.legs.map { listOf(it.soldMicros, it.feeMicros, it.balanceMicros) }
        assertEquals(figures(before), figures(landed))
        assertEquals(before.receiveUsdcCents, landed.receiveUsdcCents)
        assertTrue(landed.legs.last().quarks!!.tokenQuarks!! > before.legs.last().quarks!!.tokenQuarks!!)
        assertEquals(ReviewPhase.Ready, landed.phase)
        assertFalse(rig.model.onConfirm(before.generation))
        assertTrue(rig.confirmations.isEmpty())
        assertTrue(rig.model.onConfirm(landed.generation))
        assertEquals(1, rig.confirmations.size)
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    /**
     * 10.00 withdrawn with 4.00 in Dollars sells 6.00 of the token at a 1% fee (0.06) and pays a
     * 2.50 flat fee, so it receives 9.69 (969 cents); 1% of that is 9.69 cents. Every receive in
     * these tests is 9.94 less the flat fee.
     */
    private fun tenDollarRig(test: TestScope, flat: Long = 250_000) = Rig(test, ten(flat), 10_000_000)

    private fun ten(flat: Long, rate: Rational = AT_PAR, currency: CurrencyCode = CurrencyCode.USD) =
        WithdrawalFundingInputs(
            currency, 2, flat,
            listOf(dollars(4_000_000), token("tok-a", 20_000_000)), rate
        )

    @Test
    fun `exactly 1 percent down is 3_5b and one cent more is 3_5c`() = runTest {
        // A 0.94 flat fee receives 9.00 (900 cents), so 1% is exactly 9 cents.
        val exact = tenDollarRig(this, flat = 940_000)
        exact.emit(ten(1_030_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(891L, exact.state.receiveUsdcCents)
        assertEquals(ReviewPhase.Ready, exact.state.phase)
        exact.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()

        val over = tenDollarRig(this, flat = 940_000)
        over.emit(ten(1_040_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(890L, over.state.receiveUsdcCents)
        assertEquals(ReviewPhase.Dropped, over.state.phase)
        over.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `a drop stays locked through a recovery inside 1 percent until it is accepted`() = runTest {
        val rig = tenDollarRig(this)
        rig.emit(ten(445_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Dropped, rig.state.phase)
        val generation = rig.state.generation
        // Back to 968 cents: within 1% of 969, but nobody accepted the 950.
        rig.emit(ten(260_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Dropped, rig.state.phase)
        assertEquals(QuoteDrop(969, 968), rig.state.drop)
        assertEquals(generation, rig.state.generation)
        assertTrue(rig.state.showsAccept && !rig.state.canSwipe)
        assertFalse(rig.model.onConfirm(rig.state.generation))
        assertTrue(rig.confirmations.isEmpty())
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

    // --- hold: a refused swipe must never re-arm stale terms, and a periodic refresh must not erase a drop ---

    private fun stop(rig: Rig) {
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `a periodic emission overlapping the shake keeps the 1 percent baseline and Accept after the hold`() = runTest {
        val rig = tenDollarRig(this)
        // The fee-change refresh starts landing a >1% drop (969 to 950) ...
        rig.emit(ten(445_000))
        assertEquals(ReviewPhase.Refreshing, rig.state.phase)
        val before = rig.state.generation
        // ... and the shake ends with a hold while it is still in flight.
        rig.model.hold()
        assertEquals(ReviewPhase.Unavailable, rig.state.phase)
        assertTrue(rig.state.generation > before)
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Unavailable, rig.state.phase, "a cancelled refresh must not land")
        assertFalse(rig.model.onConfirm(rig.state.generation))
        // The next periodic emission lands against the old baseline, so the drop is still a drop.
        rig.emit(ten(445_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Dropped, rig.state.phase)
        assertEquals(QuoteDrop(969, 950), rig.state.drop)
        assertTrue(rig.state.showsAccept && !rig.state.canSwipe)
        assertFalse(rig.model.onConfirm(rig.state.generation))
        // Only an explicit Accept re-arms it, on a fresh generation, and the swipe carries the shown inputs.
        val dropped = rig.state.generation
        rig.model.onAccept()
        assertEquals(ReviewPhase.Ready, rig.state.phase)
        assertTrue(rig.state.generation > dropped)
        assertTrue(rig.model.onConfirm(rig.state.generation))
        assertEquals(listOf(ten(445_000)), rig.confirmations.map { it.inputs })
        stop(rig)
    }

    @Test
    fun `a hold with no fresh terms never arms the swipe, and the old generation cannot submit`() = runTest {
        val rig = tenDollarRig(this)
        val armed = rig.state.generation
        rig.model.hold()
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS * 10)
        assertEquals(ReviewPhase.Unavailable, rig.state.phase)
        assertFalse(rig.state.canSwipe)
        assertFalse(rig.model.onConfirm(armed))
        assertFalse(rig.model.onConfirm(rig.state.generation))
        assertTrue(rig.confirmations.isEmpty())
        stop(rig)
    }

    @Test
    fun `an outdated-funding replan onto an estimate more than 1 percent lower shows 3_5c before any swipe`() = runTest {
        val rig = Rig(this, inputs(), 6_000_000)
        val swiped = rig.state
        val landed = inputs(flat = 400_000).copy(balances = listOf(dollars(9_000_000)))
        rig.model.hold()
        rig.model.replan(landed, honorDrop = true)
        assertEquals(ReviewCard.DollarsOnly, rig.state.card)
        assertEquals(ReviewPhase.Dropped, rig.state.phase)
        assertEquals(QuoteDrop(previousCents = swiped.receiveUsdcCents, newCents = rig.state.receiveUsdcCents), rig.state.drop)
        assertTrue(rig.state.receiveUsdcCents < swiped.receiveUsdcCents)
        assertFalse(rig.state.canSwipe)
        assertFalse(rig.model.onConfirm(rig.state.generation), "locked until Accept")

        rig.model.onAccept()
        assertEquals(ReviewPhase.Ready, rig.state.phase)
        assertTrue(rig.model.onConfirm(rig.state.generation))
        stop(rig)
    }

    @Test
    fun `R2-2 a rearm never lifts a 3_5c lock`() = runTest {
        val rig = tenDollarRig(this)
        rig.emit(ten(445_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Dropped, rig.state.phase)
        rig.model.hold()
        rig.model.rearm(ten(445_000))
        assertFalse(rig.state.canSwipe)
        assertFalse(rig.model.onConfirm(rig.state.generation))
        stop(rig)
    }

    @Test
    fun `R2-2 a rearm with inputs that no longer fit the card leaves the swipe off`() = runTest {
        val rig = tenDollarRig(this)
        rig.model.hold()
        // Dollars alone cannot fund a mixed amount: the card would change kind.
        rig.model.rearm(ten(250_000).copy(balances = listOf(dollars(1_000_000))))
        assertFalse(rig.state.canSwipe)
        assertEquals(ReviewPhase.Unavailable, rig.state.phase)
        stop(rig)
    }
}
