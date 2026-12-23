package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.payments.withdrawal.WithdrawalAuthorization
import com.flipcash.shared.payments.withdrawal.WithdrawalError
import com.flipcash.shared.payments.withdrawal.WithdrawalExecutor
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalOutcome
import com.getcode.opencode.model.financial.CurrencyCode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
    private val confirmation = ReviewConfirmation(mockk(relaxed = true), reviewed)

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
        val gateway: WithdrawGateway,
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
        val gateway = mockk<WithdrawGateway>(relaxed = true)
        coEvery { gateway.authorize(any(), any()) } answers { calls += "authorize"; authorize }
        coEvery { gateway.refresh(any()) } answers { calls += "refresh"; Result.success(refreshed) }
        val model = WithdrawSubmitModel(
            scope = scope,
            gateway = gateway,
            currency = CurrencyCode.USD,
            onHold = { calls += "hold" },
            onFresh = { calls += "fresh:${it.flatFeeMicros}" },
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
        assertEquals(listOf("authorize", "hold", "refresh", "fresh:500000"), rig.calls)
    }

    @Test
    fun `a flat fee that can't be read ends on 3_6 and not on a rate tray`() = runTest {
        val rig = rig(this, { testScheduler.currentTime }, Result.failure(WithdrawalError.FeeUnavailable()))
        rig.model.onConfirm(confirmation)
        advanceUntilIdle()

        assertOnlyThreePointSix(rig)
        // Nothing says the terms moved, so the reviewed terms come back armed; no refresh gates them.
        assertEquals(listOf("authorize", "hold", "fresh:250000"), rig.calls)
        assertTrue(rig.model.state.value.retryNotice)
        assertFalse(rig.model.state.value.showsSubmitting)
        assertEquals(null, rig.model.state.value.tray)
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
        rig.model.onConfirm(ReviewConfirmation(mockk(relaxed = true), before))
        advanceUntilIdle()

        assertOnlyThreePointSix(rig)
        // The refusal read the pool once to classify it, and the review reads it again after the beat.
        assertEquals(listOf("authorize", "refresh", "hold", "refresh", "fresh:250000"), rig.calls)
    }

    @Test
    fun `funding that changed for any other reason is not a fee change`() = runTest {
        // A balance that moved while the review was open: the funding changed, a pool fee did not.
        val before = inputs(250_000, poolBps = 100)
        val rig = rig(
            this,
            { testScheduler.currentTime },
            Result.failure(WithdrawalError.ReviewOutdated("funding")),
            refreshed = inputs(250_000, poolBps = 100).copy(balances = listOf(dollars(3_000_000), token("jeffy", 6_000_000))),
        )
        rig.model.onConfirm(ReviewConfirmation(mockk(relaxed = true), before))
        advanceUntilIdle()

        val s = rig.model.state.value
        assertEquals(SubmitTray.RateUnavailable, s.tray)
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
        rig.model.onConfirm(ReviewConfirmation(mockk(relaxed = true), fresh))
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
        assertEquals(listOf("authorize", "hold", "refresh"), rig.calls)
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
}
