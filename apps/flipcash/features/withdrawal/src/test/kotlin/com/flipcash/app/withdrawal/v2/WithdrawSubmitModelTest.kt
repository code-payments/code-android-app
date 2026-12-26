package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.payments.withdrawal.WithdrawalHolding
import com.flipcash.shared.payments.withdrawal.WithdrawalScreen
import com.flipcash.shared.payments.withdrawal.ExecutableStatus
import com.flipcash.shared.payments.withdrawal.WithdrawalAuthorization
import com.flipcash.shared.payments.withdrawal.WithdrawalError
import com.flipcash.shared.payments.withdrawal.WithdrawalExecutor
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalOutcome
import com.getcode.opencode.model.financial.CurrencyCode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * D2/D3 on the model, without a device: a fee-only refusal (flat fee, a pool's sell fee, or a flat fee that
 * can't be read) must end on 3.6 and nowhere else. 3.6 is the retry line over the warning, a swipe that is
 * off until fresh terms land, and no tray, no sale and no send.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WithdrawSubmitModelTest {
    private val reviewed = inputs(flatFeeMicros = 250_000)
    private val fresh = inputs(flatFeeMicros = 500_000)
    private val confirmation = confirm(reviewed)

    private fun confirm(inputs: WithdrawalFundingInputs, amountMicros: Long = 3_000_000) =
        ReviewConfirmation(mockk(relaxed = true) { every { this@mockk.amountMicros } returns amountMicros }, inputs)

    private fun inputs(flatFeeMicros: Long, poolBps: Int? = null) = WithdrawalFundingInputs(
        currency = CurrencyCode.USD,
        minorDigits = 2,
        flatFeeMicros = flatFeeMicros,
        balances = listOfNotNull(
            dollars(4_000_000),
            poolBps?.let { token("jeffy", 6_000_000, feeBps = it) },
        ),
        usdRate = AT_PAR,
    )

    private class Rig(
        val gateway: SplitGateway,
        val calls: MutableList<String>,
        val model: WithdrawSubmitModel,
    )

    /**
     * The model runs on its own job over the test scheduler, so that [advanceUntilIdle] drives it (a task of
     * the test's background scope doesn't count as work), and the job ends with the test.
     */
    private fun rig(
        test: kotlinx.coroutines.test.TestScope,
        clock: () -> Long,
        authorize: Result<WithdrawalAuthorization>,
        refreshed: WithdrawalFundingInputs = fresh,
    ): Rig {
        val job = kotlinx.coroutines.Job()
        test.backgroundScope.coroutineContext[kotlinx.coroutines.Job]!!.invokeOnCompletion { job.cancel() }
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.test.StandardTestDispatcher(test.testScheduler) + job)
        val calls = mutableListOf<String>()
        val gateway = splitGateway()
        coEvery { gateway.authorize(any(), any()) } answers { calls += "authorize"; authorize }
        coEvery { gateway.refresh(any()) } answers { calls += "refresh"; Result.success(refreshed) }
        val model = WithdrawSubmitModel(
            scope = scope,
            gateway = gateway,
            currency = CurrencyCode.USD,
            onHold = { calls += "hold" },
            onFresh = { calls += "fresh:${it.flatFeeMicros}" },
            onRearm = { calls += "rearm:${it.flatFeeMicros}" },
            clock = clock,
        )
        return Rig(gateway, calls, model)
    }

    private fun assertOnlyThreePointSix(rig: Rig) {
        val s = rig.model.state.value
        assertEquals(SubmitPhase.Idle, s.phase)
        assertEquals(SwipeSignal.Rest, s.signal)
        assertNull(s.tray, "no tray")
        assertTrue(s.retryNotice, "the retry line shows")
        assertFalse(s.showsSubmitting)
        assertFalse(s.checking)
        coVerify(exactly = 0) { rig.gateway.submit(any(), any()) }
    }

    @Test
    fun `a flat fee that moved ends on 3_6 with the retry line, fresh terms and nothing sent`() = runTest {
        val rig = rig(this, { testScheduler.currentTime }, Result.failure(WithdrawalError.ReviewOutdated("fee")))
        rig.model.onConfirm(confirmation)
        runCurrent()

        // The failing beat: red X, shaking, the retry line up, and never "Submitting withdrawal…" or a dimmed card.
        val beat = rig.model.state.value
        assertEquals(SubmitPhase.Failed, beat.phase)
        assertEquals(SwipeSignal.Failure, beat.signal)
        assertTrue(beat.retryNotice)
        assertFalse(beat.showsSubmitting)
        assertTrue(beat.holdsQuote, "the swipe can't be armed during the beat")

        advanceTimeBy(WithdrawSubmitModel.SHAKE_MILLIS + 1)
        runCurrent()
        assertOnlyThreePointSix(rig)
        // The review is held after the shake and only then given the fresh terms.
        assertEquals(listOf("authorize", "refresh", "hold", "refresh", "fresh:500000"), rig.calls)
    }

    @Test
    fun `a flat fee that can't be read ends on 3_6 and not on a rate tray`() = runTest {
        val rig = rig(this, { testScheduler.currentTime }, Result.failure(WithdrawalError.FeeUnavailable()))
        rig.model.onConfirm(confirmation)
        advanceUntilIdle()

        assertOnlyThreePointSix(rig)
        // Nothing says the terms moved, so the reviewed terms come back armed as a rearm, never as a refresh.
        assertEquals(listOf("authorize", "hold", "rearm:250000"), rig.calls)
        assertTrue(rig.model.state.value.retryNotice)
        assertFalse(rig.model.state.value.showsSubmitting)
        assertEquals(null, rig.model.state.value.tray)
    }

    /** A real review wired to the submit model the way the flow wires it, with [rearmed] choosing how reviewed terms return. */
    private class Wired(
        val review: WithdrawReviewModel,
        val calls: MutableList<String>,
        val model: WithdrawSubmitModel,
        val seen: MutableList<ReviewState>,
    )

    private fun wire(test: kotlinx.coroutines.test.TestScope, viaRefresh: Boolean): Wired {
        val job = kotlinx.coroutines.Job()
        test.backgroundScope.coroutineContext[kotlinx.coroutines.Job]!!.invokeOnCompletion { job.cancel() }
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.test.StandardTestDispatcher(test.testScheduler) + job)
        val feed = kotlinx.coroutines.flow.MutableSharedFlow<WithdrawalFundingInputs?>(extraBufferCapacity = 4)
        val start = inputs(250_000, poolBps = 100)
        val review = WithdrawReviewModel(scope, "ADDRESS", 8_000_000, start, feed)
        val calls = mutableListOf<String>()
        val gateway = splitGateway()
        coEvery { gateway.authorize(any(), any()) } answers { calls += "authorize"; Result.failure(WithdrawalError.FeeUnavailable()) }
        val model = WithdrawSubmitModel(
            scope = scope,
            gateway = gateway,
            currency = CurrencyCode.USD,
            onHold = review::hold,
            onFresh = { feed.tryEmit(it) },
            onRearm = if (viaRefresh) ({ feed.tryEmit(it); Unit }) else review::rearm,
            clock = { test.testScheduler.currentTime },
        )
        val seen = mutableListOf<ReviewState>()
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { review.state.collect { seen += it } }
        return Wired(review, calls, model, seen)
    }

    @Test
    fun `R2-2 an unreadable fee re-arms the same terms with no Updating or Updated pill, and the next swipe asks again`() = runTest {
        val w = wire(this, viaRefresh = false)
        val reviewedInputs = inputs(250_000, poolBps = 100)
        assertTrue(w.review.onConfirm(w.review.state.value.generation))
        w.model.onConfirm(ReviewConfirmation(w.review.state.value, reviewedInputs))
        advanceUntilIdle()
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + WithdrawReviewModel.UPDATED_PILL_MILLIS + 1)
        runCurrent()

        assertTrue(w.seen.none { it.pill != QuotePill.None }, "no pill: ${w.seen.map { it.pill }}")
        assertTrue(w.seen.none { it.phase == ReviewPhase.Refreshing })
        assertTrue(w.model.state.value.retryNotice, "3.6")
        assertEquals(ReviewPhase.Ready, w.review.state.value.phase)
        // A new gesture reads the fee again before anything is signed.
        assertTrue(w.review.onConfirm(w.review.state.value.generation))
        w.model.onConfirm(ReviewConfirmation(w.review.state.value, reviewedInputs))
        advanceUntilIdle()
        assertEquals(2, w.calls.count { it == "authorize" })
    }

    @Test
    fun `R2-2 control - the reviewed terms returned as a refresh do show Updating`() = runTest {
        val w = wire(this, viaRefresh = true)
        w.review.onConfirm(w.review.state.value.generation)
        w.model.onConfirm(ReviewConfirmation(w.review.state.value, inputs(250_000, poolBps = 100)))
        advanceUntilIdle()
        advanceTimeBy(WithdrawReviewModel.DEFAULT_REFRESH_MILLIS + WithdrawReviewModel.UPDATED_PILL_MILLIS + 1)
        runCurrent()
        assertTrue(w.seen.any { it.pill == QuotePill.Updating }, "the old path shows the pill")
    }

    @Test
    fun `a pool sell fee that rose 100 to 101 bps ends on 3_6, not on a tray, and shows the new pricing`() = runTest {
        val before = inputs(250_000, poolBps = 100)
        val after = inputs(250_000, poolBps = 101)
        val rig = rig(
            this,
            { testScheduler.currentTime },
            Result.failure(WithdrawalError.ReviewOutdated("funding")),
            refreshed = after,
        )
        rig.model.onConfirm(confirm(before, 8_000_000))
        advanceUntilIdle()

        assertOnlyThreePointSix(rig)
        // The refusal read the pool once to classify it, and the review reads it again after the beat.
        assertEquals(listOf("authorize", "refresh", "hold", "refresh", "fresh:250000"), rig.calls)
    }

    @Test
    fun `a balance that fell ends on the balance tray, not on a fee change`() = runTest {
        // A balance that moved while the review was open: the funding changed, a pool fee did not.
        val before = inputs(250_000, poolBps = 100)
        val rig = rig(
            this,
            { testScheduler.currentTime },
            Result.failure(WithdrawalError.ReviewOutdated("funding")),
            refreshed = inputs(250_000, poolBps = 100).copy(balances = listOf(dollars(3_000_000), token("jeffy", 6_000_000))),
        )
        rig.model.onConfirm(confirm(before, 8_000_000))
        advanceUntilIdle()

        val s = rig.model.state.value
        assertEquals(SubmitTray.BalanceChanged, s.tray)
        assertFalse(s.retryNotice)
        coVerify(exactly = 0) { rig.gateway.submit(any(), any()) }
    }

    @Test
    fun `a fresh swipe clears the retry line and nothing submits before it`() = runTest {
        val rig = rig(this, { testScheduler.currentTime }, Result.failure(WithdrawalError.ReviewOutdated("fee")))
        rig.model.onConfirm(confirmation)
        advanceUntilIdle()
        assertTrue(rig.model.state.value.retryNotice)
        coVerify(exactly = 0) { rig.gateway.submit(any(), any()) }

        // The next swipe on fresh terms starts over: Submitting, with no retry line.
        coEvery { rig.gateway.authorize(any(), any()) } coAnswers { Result.success(mockk<WithdrawalAuthorization>(relaxed = true)) }
        coEvery { rig.gateway.submit(any(), any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        rig.model.onConfirm(confirm(fresh))
        runCurrent()
        val s = rig.model.state.value
        assertEquals(SubmitPhase.Submitting, s.phase)
        assertTrue(s.showsSubmitting)
        assertFalse(s.retryNotice)
    }

    @Test
    fun `the swipe is off for a failed refresh and no authorize runs again by itself`() = runTest {
        val rig = rig(this, { testScheduler.currentTime }, Result.failure(WithdrawalError.ReviewOutdated("fee")))
        coEvery { rig.gateway.refresh(any()) } coAnswers { rig.calls += "refresh"; Result.failure(IllegalStateException("offline")) }
        rig.model.onConfirm(confirmation)
        advanceUntilIdle()

        // The review was held and never given terms, so it can't arm the swipe.
        assertEquals(listOf("authorize", "refresh", "hold", "refresh"), rig.calls)
        assertEquals(1, rig.calls.count { it == "authorize" })
    }

    @Test
    fun `the thirty second wall clock does not run on a swipe that already failed`() = runTest {
        val rig = rig(this, { testScheduler.currentTime }, Result.failure(WithdrawalError.ReviewOutdated("fee")))
        rig.model.onConfirm(confirmation)
        advanceTimeBy(WithdrawalExecutor.STILL_PROCESSING_MILLIS + 1_000)
        runCurrent()
        assertNull(rig.model.state.value.tray)
        assertTrue(rig.model.state.value.retryNotice)
    }

    @Test
    fun `a pool fee comparison names only a moved sell fee`() {
        val before = inputs(250_000, poolBps = 100)
        assertTrue(inputs(250_000, poolBps = 101).onlyPoolFeesChangedFrom(before))
        assertFalse(inputs(250_000, poolBps = 100).onlyPoolFeesChangedFrom(before), "an unchanged fee is not a change")
        assertFalse(inputs(500_000, poolBps = 101).onlyPoolFeesChangedFrom(before), "the flat fee moved too")
        assertFalse(
            before.copy(balances = listOf(dollars(3_000_000), token("jeffy", 6_000_000, feeBps = 101)))
                .onlyPoolFeesChangedFrom(before),
            "a balance moved too",
        )
    }

    /** The tray a swipe on [on] for [amountMicros] ends on when authorizing fails with [error] and the read says [now]. */
    private fun kotlinx.coroutines.test.TestScope.refusal(
        error: WithdrawalError,
        now: WithdrawalFundingInputs,
        on: WithdrawalFundingInputs = reviewed,
        amountMicros: Long = 3_000_000,
    ): SubmitState {
        val rig = rig(this, { testScheduler.currentTime }, Result.failure(error), refreshed = now)
        rig.model.onConfirm(confirm(on, amountMicros))
        advanceUntilIdle()
        coVerify(exactly = 0) { rig.gateway.submit(any(), any()) }
        return rig.model.state.value
    }

    private fun tenDollars(flatFeeMicros: Long, dollarsMicros: Long = 10_000_000) =
        inputs(flatFeeMicros).copy(balances = listOf(dollars(dollarsMicros)))

    @Test
    fun `R2-1 a fee that rose while Dollars fell from 10 to 5 ends on the balance tray, not a stranded 3_6`() = runTest {
        // Review $10 with $10 Dollars and a $0.25 fee. Before the swipe: fee $0.50, Dollars $5.00.
        val s = refusal(
            WithdrawalError.ReviewOutdated("fee"),
            now = tenDollars(flatFeeMicros = 500_000, dollarsMicros = 5_000_000),
            on = tenDollars(flatFeeMicros = 250_000),
            amountMicros = 10_000_000,
        )
        assertEquals(SubmitTray.BalanceChanged, s.tray)
        assertFalse(s.retryNotice, "4.3b, not the 3.6 retry line")
    }

    @Test
    fun `R2-1 a fee that rose alone with the amount at the full balance stays on 3_6`() = runTest {
        // The discriminating row: the flat fee is taken out of the amount, so it never lowers the ceiling.
        val rig = rig(
            this,
            { testScheduler.currentTime },
            Result.failure(WithdrawalError.ReviewOutdated("fee")),
            refreshed = tenDollars(flatFeeMicros = 500_000),
        )
        rig.model.onConfirm(confirm(tenDollars(flatFeeMicros = 250_000), 10_000_000))
        advanceUntilIdle()
        assertOnlyThreePointSix(rig)
    }

    @Test
    fun `R2-1 a fee refusal with Dollars down from 10 to 9 is a changed balance, though the amount is still funded`() = runTest {
        val rig = rig(
            this,
            { testScheduler.currentTime },
            Result.failure(WithdrawalError.ReviewOutdated("fee")),
            refreshed = tenDollars(flatFeeMicros = 500_000, dollarsMicros = 9_000_000),
        )
        rig.model.onConfirm(confirm(tenDollars(flatFeeMicros = 250_000), 3_000_000))
        advanceUntilIdle()
        // Less is held of what the plan spends, so this is a changed balance and not 3.6.
        assertEquals(SubmitTray.BalanceChanged, rig.model.state.value.tray)
        coVerify(exactly = 0) { rig.gateway.submit(any(), any()) }
    }

    @Test
    fun `a fee that grew past the amount opens 2_10 with the new fee`() = runTest {
        val s = refusal(WithdrawalError.ReviewOutdated("fee"), now = inputs(3_500_000))
        assertEquals(SubmitTray.FeeExceedsAmount, s.tray)
        assertEquals(3_500_000, s.flatFeeMicros)
        assertFalse(s.doneOnly, "Dollars 4.00 still covers a larger amount")
    }

    @Test
    fun `a fee past everything held leaves only Done on 2_10`() = runTest {
        val s = refusal(WithdrawalError.ReviewOutdated("fee"), now = inputs(4_000_000))
        assertEquals(SubmitTray.FeeExceedsAmount, s.tray)
        assertTrue(s.doneOnly)
    }

    @Test
    fun `a plan under a minimum with the fee covered is not 2_10`() = runTest {
        val s = refusal(WithdrawalError.Unplannable(ExecutableStatus.BelowMinimum, null), now = reviewed)
        assertEquals(SubmitTray.RateUnavailable, s.tray)
    }

    @Test
    fun `a swipe held for an earlier sale's Dollars ends on 4_3d, not a changed rate, fee or balance`() = runTest {
        // The read after it says the balance fell, which would be 3.6 for any other refusal.
        val s = refusal(WithdrawalError.CreditLag(), now = tenDollars(250_000, dollarsMicros = 1_000_000), amountMicros = 8_000_000)
        assertEquals(SubmitTray.PartialConversion, s.tray)
    }

    @Test
    fun `a plan over what is held is a changed balance`() = runTest {
        val s = refusal(WithdrawalError.Unplannable(ExecutableStatus.OverCeiling, null), now = reviewed)
        assertEquals(SubmitTray.BalanceChanged, s.tray)
    }

    @Test
    fun `a pool that moved with every balance as it was is a rate, not a balance`() = runTest {
        val before = inputs(250_000, poolBps = 100)
        // The same tokens, now worth half: the pool moved under them.
        val moved = WithdrawalHolding.token("jeffy", 6_000_000, LinearPricing(quarksPerMicro = 2))!!
        val after = before.copy(balances = listOf(dollars(4_000_000), moved))
        val s = refusal(WithdrawalError.ReviewOutdated("funding"), now = after, on = before, amountMicros = 6_000_000)
        assertEquals(SubmitTray.RateUnavailable, s.tray)
    }

    @Test
    fun `Review Again after a partial conversion plans the card again, once`() = runTest {
        val replanned = mutableListOf<WithdrawalFundingInputs>()
        val offered = mutableListOf<WithdrawalFundingInputs>()
        val job = kotlinx.coroutines.Job()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.test.StandardTestDispatcher(testScheduler) + job)
        val gateway = splitGateway()
        val dollarsNow = inputs(250_000).copy(balances = listOf(dollars(9_000_000)))
        coEvery { gateway.authorize(any(), any()) } returns Result.success(mockk<WithdrawalAuthorization>(relaxed = true))
        coEvery { gateway.refresh(any()) } returns Result.success(dollarsNow)
        coEvery { gateway.submit(any(), any()) } returns mockk<WithdrawalOutcome.Failed>(relaxed = true) {
            every { screen } returns WithdrawalScreen.PartialConversion
            every { completedSells } returns 1
        }
        val model = WithdrawSubmitModel(
            scope = scope,
            gateway = gateway,
            currency = CurrencyCode.USD,
            onHold = {},
            onFresh = { offered += it },
            onReplan = { replanned += it },
            clock = { testScheduler.currentTime },
        )
        model.onConfirm(confirm(inputs(250_000, poolBps = 100), 8_000_000))
        advanceUntilIdle()
        assertEquals(SubmitTray.PartialConversion, model.state.value.tray)
        assertTrue(replanned.isEmpty(), "the card keeps its kind until it is asked for")

        model.onTryAgain()
        advanceUntilIdle()
        assertNull(model.state.value.tray)
        assertEquals(listOf(dollarsNow), replanned)
        coVerify(exactly = 1) { gateway.submit(any(), any()) }
        job.cancel()
    }
}
