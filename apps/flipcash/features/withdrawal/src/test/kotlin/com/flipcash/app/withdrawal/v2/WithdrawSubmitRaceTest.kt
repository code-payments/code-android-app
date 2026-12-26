package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.payments.withdrawal.WithdrawalAuthorization
import com.flipcash.shared.payments.withdrawal.WithdrawalError
import com.flipcash.shared.payments.withdrawal.WithdrawalExecutor
import com.flipcash.shared.payments.withdrawal.WithdrawalTransportError
import com.getcode.opencode.model.core.errors.GetPendingSwapsError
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue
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
    fun `a submit that gives up waiting does not cover a receipt with 4_2`() = runTest {
        val rig = checking()
        val first = sent()
        rig.status.complete(first)
        runCurrent()
        rig.submit.complete(WithdrawalOutcome.Pending(0L))
        runCurrent()
        assertReceiptOnce(rig, first)
    }

    @Test
    fun `a status reply held while the screen is left changes nothing and sends nothing when it lands`() = runTest {
        val rig = checking()
        val shown = rig.state
        val effectsBefore = rig.effects.toList()

        rig.leave()
        runCurrent()
        // Both held calls answer after the screen is gone, as a Sent, the worst thing they could say.
        rig.status.complete(sent())
        rig.submit.complete(sent())
        advanceUntilIdle()

        assertEquals(shown, rig.state, "no receipt, tray or error appears for a screen that was left")
        assertNull(rig.state.receipt)
        assertEquals(effectsBefore, rig.effects.toList())
        assertEquals(0, rig.haptics)
        coVerify(exactly = 1) { rig.gateway.authorize(any(), any()) }
        coVerify(exactly = 1) { rig.gateway.submit(any(), any()) }
        coVerify(exactly = 1) { rig.gateway.checkStatus(ID) }
        coVerify(exactly = 0) { rig.gateway.seen(any()) }
        coVerify(exactly = 0) { rig.gateway.refresh(any()) }
    }

    @Test
    fun `a read that found nothing yet does not touch a receipt`() = runTest {
        val rig = checking()
        rig.submit.complete(sent())
        runCurrent()
        val shown = rig.state
        rig.status.complete(WithdrawalOutcome.Pending(0L))
        advanceUntilIdle()
        assertEquals(shown, rig.state)
    }

    @Test
    fun `a failure tray that was answered does not come back when the other call lands`() = runTest {
        val rig = checking()
        rig.status.complete(failed(WithdrawalScreen.SendFailed))
        runCurrent()
        assertEquals(SubmitTray.SendFailed, rig.state.tray)
        rig.model.onTryAgain()
        runCurrent()
        rig.submit.complete(failed(WithdrawalScreen.SendFailed))
        advanceUntilIdle()
        assertNull(rig.state.tray)
        coVerify(exactly = 1) { rig.gateway.submit(any(), any()) }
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
    fun `4_2 comes back when there is nothing to look up yet`() = runTest {
        val rig = Rig(this)
        rig.model.onConfirm(ReviewConfirmation(mockk(relaxed = true), inputs))
        advanceTimeBy(WithdrawalExecutor.STILL_PROCESSING_MILLIS + 1)
        runCurrent()
        val before = rig.state
        assertEquals(SubmitTray.StillProcessing, before.tray)
        rig.model.onCheckStatus()
        runCurrent()
        assertEquals(before.copy(trayEpoch = before.trayEpoch + 1), rig.state)
        coVerify(exactly = 0) { rig.gateway.checkStatus(any()) }
    }

    @Test
    fun `a send inside 30 s holds the check for a second and plays one haptic`() = runTest {
        val rig = Rig(this)
        rig.authorized()
        rig.model.onConfirm(ReviewConfirmation(mockk(relaxed = true), inputs))
        runCurrent()
        val first = sent()
        rig.submit.complete(first)
        runCurrent()
        assertEquals(SwipeSignal.Success, rig.state.signal)
        assertNull(rig.state.receipt)
        advanceTimeBy(WithdrawSubmitModel.SUCCESS_HOLD_MILLIS - 1)
        runCurrent()
        assertNull(rig.state.receipt)
        advanceTimeBy(2)
        runCurrent()
        assertSame(first.receipt, rig.state.receipt)
        assertEquals(1, rig.haptics)
    }

    private fun TestScope.submitting(): Rig {
        val rig = Rig(this)
        rig.authorized()
        rig.model.onConfirm(ReviewConfirmation(mockk(relaxed = true), inputs))
        runCurrent()
        return rig
    }

    @Test
    fun `time away counts towards the thirty seconds`() = runTest {
        val rig = submitting()
        advanceTimeBy(10_000)
        rig.model.onBackground()
        advanceTimeBy(25_000)
        runCurrent()
        assertNull(rig.state.tray, "nothing is drawn while away")

        rig.model.onForeground()
        runCurrent()
        assertEquals(SubmitTray.StillProcessing, rig.state.tray)
        rig.status.complete(WithdrawalOutcome.Pending(0, null))
        runCurrent()
        assertEquals(SubmitTray.StillProcessing, rig.state.tray)
        coVerify(exactly = 1) { rig.gateway.submit(any(), any()) }
    }

    @Test
    fun `back before thirty seconds keeps loading on the first swipe's clock`() = runTest {
        val rig = submitting()
        advanceTimeBy(5_000)
        rig.model.onBackground()
        advanceTimeBy(15_000)
        rig.model.onForeground()
        rig.status.complete(WithdrawalOutcome.Pending(0, null))
        runCurrent()
        assertNull(rig.state.tray)
        assertEquals(SwipeSignal.Loading, rig.state.signal)
        advanceTimeBy(9_000)
        runCurrent()
        assertNull(rig.state.tray, "29 s")
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(SubmitTray.StillProcessing, rig.state.tray)
    }

    @Test
    fun `a send that lands while away is a receipt on return with no haptic`() = runTest {
        val rig = submitting()
        rig.model.onBackground()
        val first = sent()
        rig.submit.complete(first)
        runCurrent()
        rig.model.onForeground()
        runCurrent()
        assertReceiptOnce(rig, first)
    }

    @Test
    fun `a send found by the look-up on return is a receipt with no haptic`() = runTest {
        val rig = submitting()
        rig.model.onBackground()
        rig.model.onForeground()
        val first = sent()
        rig.status.complete(first)
        runCurrent()
        rig.submit.complete(sent())
        runCurrent()
        assertReceiptOnce(rig, first)
    }

    @Test
    fun `leaving during the check's hold comes back to the receipt with no second haptic`() = runTest {
        val rig = submitting()
        val first = sent()
        rig.submit.complete(first)
        runCurrent()
        assertEquals(1, rig.haptics)
        rig.model.onBackground()
        assertSame(first.receipt, rig.state.receipt)
        rig.model.onForeground()
        advanceUntilIdle()
        assertEquals(1, rig.haptics)
        coVerify(exactly = 0) { rig.gateway.checkStatus(any()) }
        coVerify(exactly = 1) { rig.gateway.submit(any(), any()) }
    }

    @Test
    fun `the card takes no live quote from the swipe until a verified read lands`() = runTest {
        val rig = submitting()
        assertFalse(rig.model.admitsLive(inputs), "submitting")
        advanceTimeBy(WithdrawalExecutor.STILL_PROCESSING_MILLIS + 1)
        runCurrent()
        assertFalse(rig.model.admitsLive(inputs), "still processing")

        val read = CompletableDeferred<Result<WithdrawalFundingInputs>>()
        coEvery { rig.gateway.refresh(any()) } coAnswers { read.await() }
        rig.submit.complete(failed(WithdrawalScreen.SendFailed))
        runCurrent()
        assertEquals(SubmitTray.SendFailed, rig.state.tray)
        rig.model.onCancel()
        assertFalse(rig.model.admitsLive(inputs), "refused, and the read is still out")
        read.complete(Result.success(inputs))
        runCurrent()
        assertTrue(rig.model.admitsLive(inputs))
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

    /**
     * The route is leaving, not the scope: the view model outlives the screen, so every held call can still
     * answer. [Rig.leave] cancels the scope and never reaches this guard.
     */
    private fun TestScope.leftWhileChecking(): Pair<Rig, SubmitState> {
        val rig = checking()
        val shown = rig.state
        rig.model.onExit()
        runCurrent()
        assertEquals(listOf<SubmitEffect>(SubmitEffect.Exit), rig.effects.toList(), "one exit")
        // The held calls were not stopped by leaving: both are still open.
        coVerify(exactly = 1) { rig.gateway.submit(any(), any()) }
        coVerify(exactly = 1) { rig.gateway.checkStatus(ID) }
        return rig to shown
    }

    private fun TestScope.assertNothingForTheGoneScreen(rig: Rig, shown: SubmitState) {
        assertEquals(shown, rig.state, "no receipt, tray or notice appears for a screen that was left")
        assertNull(rig.state.receipt)
        assertEquals(listOf<SubmitEffect>(SubmitEffect.Exit), rig.effects.toList(), "still the one exit, no haptic")
        assertEquals(0, rig.haptics)
        coVerify(exactly = 1) { rig.gateway.authorize(any(), any()) }
        coVerify(exactly = 1) { rig.gateway.submit(any(), any()) }
        coVerify(exactly = 1) { rig.gateway.checkStatus(ID) }
        coVerify(exactly = 0) { rig.gateway.seen(any()) }
        coVerify(exactly = 0) { rig.gateway.refresh(any()) }
    }

    @Test
    fun `leaving through Done with the scope alive, a late Sent draws no receipt`() = runTest {
        val (rig, shown) = leftWhileChecking()
        rig.status.complete(sent())
        rig.submit.complete(sent())
        advanceUntilIdle()
        assertNothingForTheGoneScreen(rig, shown)
    }

    @Test
    fun `leaving through Done with the scope alive, a late failure opens no tray`() = runTest {
        val (rig, shown) = leftWhileChecking()
        rig.status.complete(failed(WithdrawalScreen.SendFailed))
        rig.submit.complete(failed(WithdrawalScreen.BalanceChanged))
        advanceUntilIdle()
        assertNothingForTheGoneScreen(rig, shown)
    }

    @Test
    fun `leaving through Done with the scope alive, a late nothing-yet answer does not re-show 4_2`() = runTest {
        val (rig, shown) = leftWhileChecking()
        rig.status.complete(WithdrawalOutcome.Pending(0L))
        rig.submit.complete(WithdrawalOutcome.Pending(0L))
        advanceUntilIdle()
        assertNothingForTheGoneScreen(rig, shown)
        assertEquals(shown.trayEpoch, rig.state.trayEpoch, "the tray does not come back over Money")
    }

    @Test
    fun `leaving through Done with the scope alive, a late failure that needs a fresh read reads nothing`() = runTest {
        val (rig, shown) = leftWhileChecking()
        rig.submit.complete(failed(WithdrawalScreen.NothingSent))
        rig.status.complete(failed(WithdrawalScreen.FeeExceedsAmount))
        advanceUntilIdle()
        assertNothingForTheGoneScreen(rig, shown)
    }

    @Test
    fun `leaving through Done with the scope alive, returning to the app looks nothing up`() = runTest {
        val rig = submitting()
        rig.model.onBackground()
        rig.model.onExit()
        rig.model.onForeground()
        rig.status.complete(sent())
        rig.submit.complete(sent())
        advanceUntilIdle()
        assertNull(rig.state.receipt)
        assertEquals(listOf<SubmitEffect>(SubmitEffect.Exit), rig.effects.toList())
        assertEquals(0, rig.haptics)
        coVerify(exactly = 0) { rig.gateway.checkStatus(any()) }
        coVerify(exactly = 0) { rig.gateway.seen(any()) }
        coVerify(exactly = 1) { rig.gateway.submit(any(), any()) }
    }

    @Test
    fun `leaving more than once is one exit`() = runTest {
        val (rig, _) = leftWhileChecking()
        rig.model.onExit()
        rig.model.onExit()
        runCurrent()
        assertEquals(listOf<SubmitEffect>(SubmitEffect.Exit), rig.effects.toList())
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
    fun `each end the executor names opens its own screen`() = runTest {
        val trays = mapOf(
            WithdrawalScreen.StillProcessing to SubmitTray.StillProcessing,
            WithdrawalScreen.PartialConversion to SubmitTray.PartialConversion,
            WithdrawalScreen.StaleRate to SubmitTray.RateUnavailable,
            WithdrawalScreen.BalanceChanged to SubmitTray.BalanceChanged,
            WithdrawalScreen.FeeExceedsAmount to SubmitTray.FeeExceedsAmount,
            WithdrawalScreen.SendFailed to SubmitTray.SendFailed,
        )
        for ((screen, tray) in trays) assertEquals(tray, ended(screen).state.tray, screen.name)

        val nothingSent = ended(WithdrawalScreen.NothingSent).state
        assertNull(nothingSent.tray)
        assertEquals(true, nothingSent.retryNotice)
        // Sent is an outcome of its own; a failure can't name it.
        assertEquals(WithdrawalScreen.entries.toSet() - WithdrawalScreen.Sent, trays.keys + WithdrawalScreen.NothingSent)
    }

    @Test
    fun `a swipe stopped by a pending transaction opens its tray and not the retry notice`() = runTest {
        val causes = listOf(
            WithdrawalError.OtherWithdrawalPending(),
            GetPendingSwapsError.Undecodable(1),
            WithdrawalTransportError.UnreadablePendingSwap("destination owner"),
        )
        for (cause in causes) {
            val state = ended(WithdrawalScreen.NothingSent, cause).state
            assertEquals(SubmitTray.OtherTransactionPending, state.tray, cause::class.simpleName)
            assertEquals(false, state.retryNotice, cause::class.simpleName)
        }
    }

    @Test
    fun `a swipe stopped by a pending list that could not be fetched keeps the retry notice`() = runTest {
        for (cause in listOf(java.io.IOException("connection reset"), GetPendingSwapsError.Other(RuntimeException("x")))) {
            val state = ended(WithdrawalScreen.NothingSent, cause).state
            assertNull(state.tray, cause::class.simpleName)
            assertEquals(true, state.retryNotice, cause::class.simpleName)
        }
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
