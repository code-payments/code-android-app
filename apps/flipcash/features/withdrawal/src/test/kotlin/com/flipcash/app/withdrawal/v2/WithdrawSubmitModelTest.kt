package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.payments.withdrawal.WithdrawalScreen
import com.flipcash.shared.payments.withdrawal.WithdrawalAuthorization
import com.flipcash.shared.payments.withdrawal.WithdrawalError
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalOutcome
import com.getcode.opencode.model.financial.CurrencyCode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
