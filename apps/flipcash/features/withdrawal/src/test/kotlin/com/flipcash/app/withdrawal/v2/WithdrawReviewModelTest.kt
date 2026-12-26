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
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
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
    fun `a mixed amount opens a mixed review ready to swipe`() = runTest {
        val rig = Rig(this, inputs(), 6_000_000)
        assertEquals(ReviewCard.Mixed, rig.state.card)
        assertEquals(ReviewPhase.Ready, rig.state.phase)
        assertTrue(rig.state.canSwipe && rig.state.showsWarning && !rig.state.showsAccept)
        // The amount entered is what leaves the balance: the 1% sale fee on the $2.00 sold and the
        // flat fee both come out of it.
        assertEquals(20_000L, rig.state.conversionFeeMicros)
        assertEquals(6_000_000 - 250_000 - 20_000, rig.state.receiveMicros)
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

    @Test
    fun `a rise lands as 3_5b and the pill clears after two seconds`() = runTest {
        val rig = Rig(this, inputs(), 6_000_000)
        val before = rig.state.receiveUsdcCents
        rig.emit(inputs(flat = 200_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        val landed = rig.state
        assertEquals(ReviewPhase.Ready, landed.phase)
        assertEquals(QuotePill.Updated, landed.pill)
        assertEquals(6_000_000 - 200_000 - 20_000, landed.receiveMicros)
        assertEquals(578L, landed.receiveUsdcCents)
        assertEquals(before, landed.rollFromUsdcCents)
        assertTrue(landed.canSwipe)
        advanceTimeBy(1_999)
        assertEquals(QuotePill.Updated, rig.state.pill)
        advanceTimeBy(2)
        assertEquals(QuotePill.None, rig.state.pill)
        assertNull(rig.state.rollFromUsdcCents)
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
    fun `nine cents down on 969 is 3_5b and ten cents is 3_5c, whatever the micros underneath`() = runTest {
        val within = tenDollarRig(this)
        // 9.60 receives 960 cents: 9 down, under 1% of 969 (9.69 cents).
        within.emit(ten(340_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Ready, within.state.phase)
        assertEquals(QuotePill.Updated, within.state.pill)
        assertEquals(960L, within.state.receiveUsdcCents)
        within.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()

        val past = tenDollarRig(this)
        // 9.59 receives 959 cents: 10 down, past 9.69 cents.
        past.emit(ten(350_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Dropped, past.state.phase)
        assertEquals(QuoteDrop(previousCents = 969, newCents = 959), past.state.drop)
        assertTrue(past.state.showsAccept && !past.state.showsWarning && !past.state.canSwipe)
        past.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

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
    fun `sub-cent movement is measured on the cents shown, rounding half up`() = runTest {
        // From 9.00 (900 cents), 8.905 is a tie that rounds up to 891, so it is still exactly 1% down.
        val tie = tenDollarRig(this, flat = 940_000)
        tie.emit(ten(1_035_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(891L, tie.state.receiveUsdcCents)
        assertEquals(ReviewPhase.Ready, tie.state.phase)
        tie.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()

        // One micro under the tie rounds down to 890: past 1%.
        val under = tenDollarRig(this, flat = 940_000)
        under.emit(ten(1_035_001))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(890L, under.state.receiveUsdcCents)
        assertEquals(ReviewPhase.Dropped, under.state.phase)
        under.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()

        // A change that moves the micros but not the cents shown is not a change at all.
        val same = tenDollarRig(this, flat = 940_000)
        same.emit(ten(942_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(900L, same.state.receiveUsdcCents)
        assertEquals(ReviewPhase.Ready, same.state.phase)
        same.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `CA 300 at 1_40 less CA 0_70 and the sale fee receives 212_36 USDC and a rate move alone can drop it`() = runTest {
        fun cad(flat: Long, rate: Rational) = WithdrawalFundingInputs(
            CurrencyCode.CAD, 2, flat,
            listOf(dollars(100_000_000, rate), token("tok-a", 1_000_000_000, rate)),
            rate,
        )
        val rig = Rig(this, cad(700_000, AT_1_40), 300_000_000)
        assertEquals(CurrencyCode.CAD, rig.state.currency)
        // CA$200 of the token sells at 1%, so CA$2.00 of fee comes out of the amount as well as the flat fee.
        // The sale is priced in whole USDF quarks, the fee rounds up there (1,428,572 of 142,857,143), and
        // 2,000,000.8 display micros is a figure the vectors leave unpinned (`shown`: truncating and half-up
        // differ), so the display receive is held to a micro. The USDC shown is pinned:
        // 214,285,714 - 1,428,572 - 500,000 = 212,357,142 quarks, 21,236 cents.
        assertTrue(kotlin.math.abs(rig.state.receiveMicros - 297_300_000L) <= 1L)
        assertEquals(21_236L, rig.state.receiveUsdcCents)

        // The fiat receive is unchanged; only the rate moved, 1.40 -> 1.45: 205.03 USDC, 3.5% down.
        rig.emit(cad(700_000, Rational.parse("1.45")!!))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertTrue(kotlin.math.abs(rig.state.receiveMicros - 297_300_000L) <= 1L)
        assertEquals(ReviewPhase.Dropped, rig.state.phase)
        assertEquals(QuoteDrop(previousCents = 21_236, newCents = 20_503), rig.state.drop)
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `the USDC shown is what is signed, not the CAD net converted`() = runTest {
        // CA$107.65 at 1.3737 is 78_364_999.6 USD micros, so it signs 78_365_000 less 500_000: 77_865_000,
        // a half cent that reads $77.87.
        val inputs = WithdrawalFundingInputs(
            currency = CurrencyCode.CAD,
            minorDigits = 2,
            flatFeeMicros = 686_850,
            balances = listOf(dollars(200_000_000, Rational.parse("1.3737")!!)),
            usdRate = Rational.parse("1.3737")!!,
            flatFeeUsdMicros = 500_000,
        )
        val rig = Rig(this, inputs, 107_650_000)

        assertEquals(77_865_000L, inputs.signedNetUsdMicros(inputs.plan(107_650_000)))
        assertEquals(7_787L, rig.state.receiveUsdcCents)
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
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
    fun `a drop stays locked through unavailable and back`() = runTest {
        val rig = tenDollarRig(this)
        rig.emit(ten(445_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Dropped, rig.state.phase)
        rig.feed.emit(null)
        assertEquals(ReviewPhase.Unavailable, rig.state.phase)
        assertFalse(rig.model.onConfirm(rig.state.generation))
        rig.emit(ten(250_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Dropped, rig.state.phase)
        assertFalse(rig.model.onConfirm(rig.state.generation))
        assertTrue(rig.confirmations.isEmpty())
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `missing funding makes the review unavailable instead of guessing a rate`() = runTest {
        val rig = tenDollarRig(this)
        rig.feed.emit(null)
        assertEquals(ReviewPhase.Unavailable, rig.state.phase)
        assertFalse(rig.state.canSwipe)
        assertFalse(rig.model.onConfirm(rig.state.generation))
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `after accepting, a small move is 3_5b against the accepted cents and the swipe is fresh`() = runTest {
        val rig = tenDollarRig(this)
        rig.emit(ten(445_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        val dropGeneration = rig.state.generation
        rig.model.onAccept()
        assertNotEquals(dropGeneration, rig.state.generation)
        assertFalse(rig.model.onConfirm(dropGeneration))
        // 950 accepted -> 949 is a cent down.
        rig.emit(ten(450_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Ready, rig.state.phase)
        assertEquals(QuotePill.Updated, rig.state.pill)
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `a drop of two cents on one dollar is 3_5c`() = runTest {
        val rig = Rig(
            this,
            WithdrawalFundingInputs(
                CurrencyCode.USD, 2, 0,
                listOf(dollars(100_000), token("tok-a", 20_000_000)), AT_PAR
            ),
            1_000_000,
        )
        assertEquals(ReviewCard.Mixed, rig.state.card)
        rig.emit(
            WithdrawalFundingInputs(
                CurrencyCode.USD, 2, 20_000,
                listOf(dollars(100_000), token("tok-a", 20_000_000)), AT_PAR
            ),
        )
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Dropped, rig.state.phase)
        assertEquals(QuoteDrop(99, 97), rig.state.drop)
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
        // 0.5% back up from the dropped value, still more than 1% under the 9.69 baseline.
        rig.emit(ten(400_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Dropped, rig.state.phase)
        assertEquals(QuoteDrop(969, 954), rig.state.drop)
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
        assertEquals(10_000_000 - 445_000 - 60_000, s.receiveMicros)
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
        assertEquals(10_000_000 - 200_000 - 60_000, rig.state.receiveMicros)
        rig.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun `a plan that stops being sendable or flips card makes the review unavailable`() = runTest {
        val rig = Rig(this, inputs(), 6_000_000)
        // Dollars shrink and the balance can no longer cover it: not sendable.
        rig.emit(
            WithdrawalFundingInputs(
                CurrencyCode.USD, 2, 250_000,
                listOf(dollars(1_000_000), token("tok-a", 1_000_000)), AT_PAR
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
                listOf(dollars(9_000_000), token("tok-a", 10_000_000)), AT_PAR
            ),
        )
        assertEquals(ReviewPhase.Unavailable, flip.state.phase)
        flip.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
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
    fun `a hold after a drop landed keeps the drop and its Accept through the next periodic emission`() = runTest {
        val rig = tenDollarRig(this)
        rig.emit(ten(445_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Dropped, rig.state.phase)
        rig.model.hold()
        assertFalse(rig.state.canSwipe)
        rig.emit(ten(445_000))
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + 1)
        assertEquals(ReviewPhase.Dropped, rig.state.phase)
        assertEquals(QuoteDrop(969, 950), rig.state.drop)
        assertTrue(rig.state.showsAccept)
        assertTrue(rig.confirmations.isEmpty())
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
    fun `a Dollars-only hold re-arms on fresh terms as a new gesture with no pill or Accept`() = runTest {
        val rig = Rig(this, inputs(), 3_000_000)
        val armed = rig.state.generation
        rig.model.hold()
        assertFalse(rig.state.canSwipe)
        assertFalse(rig.model.onConfirm(armed))
        // A 25 -> 50 cent flat fee: the numbers update quietly, 3.6 only, never 3.5 or 3.5c.
        rig.emit(inputs(flat = 500_000))
        assertEquals(ReviewPhase.Ready, rig.state.phase)
        assertEquals(QuotePill.None, rig.state.pill)
        assertFalse(rig.state.showsAccept)
        assertNull(rig.state.drop)
        assertTrue(rig.state.generation > armed)
        assertFalse(rig.model.onConfirm(armed), "the swipe that began on the refused terms cannot submit")
        assertTrue(rig.model.onConfirm(rig.state.generation))
        assertEquals(inputs(flat = 500_000), rig.confirmations.single().inputs)
        stop(rig)
    }

    @Test
    fun `replanning after a conversion turns a mixed card into a Dollars-only one with nothing left to sell`() = runTest {
        val rig = Rig(this, inputs(), 6_000_000)
        val sold = inputs().copy(balances = listOf(dollars(9_000_000)))
        rig.model.hold()
        rig.model.replan(sold)
        assertEquals(ReviewCard.DollarsOnly, rig.state.card)
        assertEquals(ReviewPhase.Ready, rig.state.phase)
        assertEquals(QuotePill.None, rig.state.pill)
        assertEquals(0L, rig.state.conversionFeeMicros)
        assertTrue(rig.state.canSwipe)
        assertTrue(rig.model.onConfirm(rig.state.generation))
        assertEquals(sold, rig.confirmations.single().inputs)
        stop(rig)
    }

    @Test
    fun `an outdated-funding replan onto an estimate no lower arms the new card at rest`() = runTest {
        val rig = Rig(this, inputs(), 6_000_000)
        val swiped = rig.state
        val landed = inputs().copy(balances = listOf(dollars(9_000_000)))
        rig.model.hold()
        rig.model.replan(landed, honorDrop = true)
        assertEquals(ReviewCard.DollarsOnly, rig.state.card)
        assertEquals(ReviewPhase.Ready, rig.state.phase)
        assertTrue(rig.state.receiveUsdcCents >= swiped.receiveUsdcCents)
        assertTrue(rig.state.canSwipe && rig.state.generation > swiped.generation)
        assertTrue(rig.model.onConfirm(rig.state.generation))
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
    fun `replanning onto less than the amount leaves the swipe off`() = runTest {
        val rig = Rig(this, inputs(), 6_000_000)
        rig.model.replan(inputs().copy(balances = listOf(dollars(5_000_000))))
        assertEquals(ReviewPhase.Unavailable, rig.state.phase)
        assertFalse(rig.state.canSwipe)
        stop(rig)
    }

    @Test
    fun `R2-2 a rearm after a hold re-arms a mixed card with no Updating or Updated pill`() = runTest {
        val rig = tenDollarRig(this)
        val reviewed = ten(250_000)
        val seen = mutableListOf<ReviewState>()
        rig.scope.launch { rig.model.state.collect { seen += it } }
        val before = rig.state
        rig.model.hold()
        assertFalse(rig.state.canSwipe)
        val held = rig.state.generation

        rig.model.rearm(reviewed)
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + WithdrawReviewModel.UPDATED_PILL_MILLIS + 1)

        assertEquals(ReviewPhase.Ready, rig.state.phase)
        assertTrue(rig.state.canSwipe)
        assertTrue(rig.state.generation > held, "a new gesture from rest")
        assertEquals(before.receiveMicros, rig.state.receiveMicros)
        assertTrue(seen.none { it.pill != QuotePill.None }, "no pill was ever emitted: ${seen.map { it.pill }}")
        assertTrue(seen.none { it.phase == ReviewPhase.Refreshing })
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
