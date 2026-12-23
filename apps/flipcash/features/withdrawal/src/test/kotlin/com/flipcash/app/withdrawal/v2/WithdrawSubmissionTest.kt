package com.flipcash.app.withdrawal.v2

import com.flipcash.analytics.AnalyticsEvent
import com.flipcash.analytics.PeopleCounter
import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.TransferEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.analytics.analytics
import com.flipcash.shared.payments.withdrawal.WithdrawalAuthorization
import com.flipcash.shared.payments.withdrawal.WithdrawalExecutor
import com.flipcash.shared.payments.withdrawal.WithdrawalFailure
import com.flipcash.shared.payments.withdrawal.WithdrawalOutcome
import com.flipcash.shared.payments.withdrawal.WithdrawalReceipt
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.usdf
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Q32: each withdrawal reaches the shipped `Withdrawal` event once, from the call that settled it. */
class WithdrawSubmissionTest {
    private val executor = mockk<WithdrawalExecutor>()
    private val events = mutableListOf<AnalyticsEvent>()
    private val analytics = object : FlipcashAnalytics {
        override fun track(event: AnalyticsEvent) {
            events += event
        }

        override fun increment(counter: PeopleCounter, amount: Double) = Unit
    }
    private val owner = mockk<AccountCluster>(relaxed = true)
    private val authorization = mockk<WithdrawalAuthorization>(relaxed = true)
    private val submission = WithdrawSubmission(executor, analytics)

    private val amount = LocalFiat(
        underlyingTokenAmount = Fiat(4_000_000, CurrencyCode.USD),
        nativeAmount = Fiat(8_000_000, CurrencyCode.CAD),
        rate = Rate(2.0, CurrencyCode.CAD),
        mint = Mint.usdf,
    )
    private val receipt = WithdrawalReceipt(
        authorizationId = "review",
        netUsdMicros = 3_500_000,
        netUsdcCents = 350,
        destination = PublicKey(List(32) { 22 }),
        destinationOwner = PublicKey(List(32) { 21 }),
    )
    private val cause = IllegalStateException("refused")

    private fun failed(firstReport: Boolean) = WithdrawalOutcome.Failed(
        authorizationId = "review",
        failure = WithdrawalFailure.PreSend,
        completedSells = 0,
        balanceAtOrBelowFee = false,
        amount = amount,
        cause = cause,
        firstReport = firstReport,
    )

    @Test
    fun `a sent swipe reports success once`() = runTest {
        coEvery { executor.submit(authorization, owner, 1L) } returns WithdrawalOutcome.Sent(amount, receipt, firstReport = true)

        submission.submit(authorization, owner, 1L)

        assertEquals(listOf(TransferEvents.withdrawal(AnalyticsState.SUCCESS, amount.analytics, null)), events)
    }

    @Test
    fun `a failed swipe reports failure with its cause once`() = runTest {
        coEvery { executor.submit(authorization, owner, 1L) } returns failed(firstReport = true)

        submission.submit(authorization, owner, 1L)

        assertEquals(
            listOf(TransferEvents.withdrawal(AnalyticsState.FAILURE, amount.analytics, cause.analytics)),
            events,
        )
    }

    @Test
    fun `a pending swipe reports nothing, and the Check Status that settles it reports once`() = runTest {
        coEvery { executor.submit(authorization, owner, 1L) } returns WithdrawalOutcome.Pending(1L)
        coEvery { executor.status(owner) } returnsMany listOf(
            WithdrawalOutcome.Pending(1L),
            WithdrawalOutcome.Sent(amount, receipt, firstReport = true),
            WithdrawalOutcome.Sent(amount, receipt, firstReport = false),
        )

        submission.submit(authorization, owner, 1L)
        submission.checkStatus(owner)
        assertEquals(emptyList(), events)

        submission.checkStatus(owner)
        submission.checkStatus(owner)

        assertEquals(listOf(TransferEvents.withdrawal(AnalyticsState.SUCCESS, amount.analytics, null)), events)
    }

    @Test
    fun `an outcome already reported is not reported again`() = runTest {
        coEvery { executor.status(owner) } returnsMany listOf(
            failed(firstReport = false),
            WithdrawalOutcome.Sent(amount, receipt, firstReport = false),
            WithdrawalOutcome.Idle,
        )

        repeat(3) { submission.checkStatus(owner) }

        assertEquals(emptyList(), events)
    }
}
