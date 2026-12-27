package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.payments.withdrawal.WithdrawalAuthorization
import com.flipcash.shared.payments.withdrawal.WithdrawalError
import com.flipcash.shared.payments.withdrawal.WithdrawalExecutor
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalOutcome
import com.flipcash.shared.payments.withdrawal.WithdrawalScreen
import com.getcode.opencode.model.financial.CurrencyCode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * The submit and a Check Status read are open at once from 30 s on, and either may land first. One of them
 * ends the swipe: the other changes nothing on screen, plays nothing and sends nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WithdrawSubmitRaceTest {
    private val inputs = WithdrawalFundingInputs(
        currency = CurrencyCode.USD,
        minorDigits = 2,
        flatFeeMicros = 250_000,
        balances = listOf(dollars(4_000_000)),
        usdRate = AT_PAR,
    )

    private inner class Rig(test: TestScope) {
        val submit = CompletableDeferred<WithdrawalOutcome>()
        val status = CompletableDeferred<WithdrawalOutcome>()
        val authorization = CompletableDeferred<Result<WithdrawalAuthorization>>()
        val effects = mutableListOf<SubmitEffect>()
        val gateway = splitGateway()
        val model: WithdrawSubmitModel
        private val job = Job()

        /** The screen is left: the flow's scope ends while its reads are still out. */
        fun leave() = job.cancel()

        init {
            test.backgroundScope.coroutineContext[Job]!!.invokeOnCompletion { job.cancel() }
            val scope = CoroutineScope(StandardTestDispatcher(test.testScheduler) + job)
            coEvery { gateway.authorize(any(), any()) } coAnswers { authorization.await() }
            coEvery { gateway.submit(any(), any()) } coAnswers { submit.await() }
            coEvery { gateway.checkStatus(ID) } coAnswers { status.await() }
            coEvery { gateway.refresh(any()) } returns Result.success(inputs)
            model = WithdrawSubmitModel(
                scope = scope,
                gateway = gateway,
                currency = CurrencyCode.USD,
                onHold = {},
                onFresh = {},
                clock = { test.testScheduler.currentTime },
            )
            scope.launch { model.effects.collect { effects += it } }
        }

        val state get() = model.state.value
        val haptics get() = effects.count { it == SubmitEffect.SuccessHaptic }

        fun authorized() {
            authorization.complete(Result.success(mockk(relaxed = true) { every { id } returns ID }))
        }
    }

    private fun sent(): WithdrawalOutcome.Sent = mockk(relaxed = true) {
        every { receipt } returns mockk(relaxed = true) { every { authorizationId } returns ID }
    }

    private fun failed(on: WithdrawalScreen, because: Throwable? = null): WithdrawalOutcome.Failed = mockk(relaxed = true) {
        every { authorizationId } returns ID
        every { screen } returns on
        every { completedSells } returns 0
        every { balanceAtOrBelowFee } returns false
        every { cause } returns because
    }

    /** At 4.2 with the submit still out and one Check Status read open. */
    private fun TestScope.checking(): Rig {
        val rig = Rig(this)
        rig.authorized()
        rig.model.onConfirm(ReviewConfirmation(mockk(relaxed = true), inputs))
        advanceTimeBy(WithdrawalExecutor.STILL_PROCESSING_MILLIS + 1)
        runCurrent()
        assertEquals(SubmitTray.StillProcessing, rig.state.tray)
        rig.model.onCheckStatus()
        runCurrent()
        assertEquals(true, rig.state.checking)
        return rig
    }

    private fun TestScope.assertReceiptOnce(rig: Rig, first: WithdrawalOutcome.Sent) {
        assertSame(first.receipt, rig.state.receipt, "the receipt stays up")
        assertNull(rig.state.tray)
        assertEquals(0, rig.haptics, "confirmed from 4.2: no check, no haptic")
        rig.model.onPresented()
        rig.model.onPresented()
        advanceUntilIdle()
        coVerify(exactly = 1) { rig.gateway.seen(any()) }
        coVerify(exactly = 1) { rig.gateway.submit(any(), any()) }
    }

    @Test
    fun `the submit lands first, then the read finds the same send`() = runTest {
        val rig = checking()
        val first = sent()
        rig.submit.complete(first)
        runCurrent()
        rig.model.onPresented()
        rig.status.complete(sent())
        runCurrent()
        assertReceiptOnce(rig, first)
    }

    @Test
    fun `the read lands first, then the submit returns the same send`() = runTest {
        val rig = checking()
        val first = sent()
        rig.status.complete(first)
        runCurrent()
        rig.model.onPresented()
        rig.submit.complete(sent())
        runCurrent()
        assertReceiptOnce(rig, first)
    }

    @Test
    fun `a send found by the read is not replaced by a failure from the submit`() = runTest {
        val rig = checking()
        val first = sent()
        rig.status.complete(first)
        runCurrent()
        rig.submit.complete(failed(WithdrawalScreen.SendFailed))
        advanceUntilIdle()
        assertReceiptOnce(rig, first)
    }

    @Test
    fun `4_2 before the authorization returns looks nothing up, and the send still goes out after leaving`() = runTest {
        val rig = Rig(this)
        rig.model.onConfirm(ReviewConfirmation(mockk(relaxed = true), inputs))
        advanceTimeBy(WithdrawalExecutor.STILL_PROCESSING_MILLIS + 1)
        runCurrent()
        assertEquals(SubmitTray.StillProcessing, rig.state.tray)
        assertEquals(true, rig.state.backLeaves)
        rig.model.onCheckStatus()
        runCurrent()
        assertEquals(false, rig.state.checking)
        coVerify(exactly = 0) { rig.gateway.checkStatus(any()) }

        rig.model.onExit()
        runCurrent()
        assertEquals(listOf<SubmitEffect>(SubmitEffect.Exit), rig.effects.toList())

        // The send was the app's own work and goes on. The screen is gone, so nothing is drawn for it.
        rig.authorized()
        rig.submit.complete(sent())
        advanceUntilIdle()
        assertNull(rig.state.receipt)
        assertEquals(listOf<SubmitEffect>(SubmitEffect.Exit), rig.effects.toList())
        coVerify(exactly = 1) { rig.gateway.submit(any(), any()) }
        coVerify(exactly = 0) { rig.gateway.seen(any()) }
    }

    @Test
    fun `a swipe from a card that was left sends nothing`() = runTest {
        val rig = Rig(this)
        rig.authorized()
        rig.model.onExit()
        rig.model.onConfirm(ReviewConfirmation(mockk(relaxed = true), inputs))
        advanceUntilIdle()
        coVerify(exactly = 0) { rig.gateway.submit(any(), any()) }
        assertEquals(SubmitPhase.Idle, rig.state.phase)
    }

    /** One submit that ended on [screen], from the swipe. */
    private fun TestScope.ended(screen: WithdrawalScreen, because: Throwable? = null): Rig = Rig(this).also { rig ->
        rig.authorized()
        rig.model.onConfirm(ReviewConfirmation(mockk(relaxed = true), inputs))
        rig.submit.complete(failed(screen, because))
        advanceUntilIdle()
        coVerify(exactly = 1) { rig.gateway.submit(any(), any()) }
    }

    @Test
    fun `closing the pending tray returns to the review and submits nothing again`() = runTest {
        val rig = ended(WithdrawalScreen.NothingSent, WithdrawalError.OtherWithdrawalPending())
        assertEquals(SubmitTray.OtherTransactionPending, rig.state.tray)
        rig.model.onCancel()
        advanceUntilIdle()
        assertNull(rig.state.tray)
        assertEquals(SubmitPhase.Idle, rig.state.phase)
        coVerify(exactly = 1) { rig.gateway.submit(any(), any()) }
    }

    @Test
    fun `a submit that throws is unknown, so it is 4_2 and never a failure`() = runTest {
        val rig = Rig(this)
        rig.authorized()
        rig.submit.completeExceptionally(java.io.IOException("connection reset"))
        rig.model.onConfirm(ReviewConfirmation(mockk(relaxed = true), inputs))
        advanceUntilIdle()
        assertEquals(SubmitTray.StillProcessing, rig.state.tray)
        assertEquals(false, rig.state.retryNotice)
    }

    private companion object {
        const val ID = "authorization-1"
    }
}
