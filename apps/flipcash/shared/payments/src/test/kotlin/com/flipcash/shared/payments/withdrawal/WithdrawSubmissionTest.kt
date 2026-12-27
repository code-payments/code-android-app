package com.flipcash.shared.payments.withdrawal

import com.flipcash.analytics.AnalyticsEvent
import com.flipcash.analytics.PeopleCounter
import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.TransferEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.analytics.analytics
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.usdf
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/** Q32: each withdrawal reaches the shipped `Withdrawal` event once, from the call that settled it. */
class WithdrawSubmissionTest {
    private val executor = mockk<WithdrawalExecutor> {
        coEvery { acknowledge(any(), "review", 1L, any()) } answers {
            arg<() -> Unit>(3).invoke()
            true
        }
        coEvery { kept(any()) } returns StoredWithdrawal.Available(attempt = null, results = emptyList())
    }
    private val events = mutableListOf<AnalyticsEvent>()
    private val analytics = object : FlipcashAnalytics {
        override fun track(event: AnalyticsEvent) {
            events += event
        }

        override fun increment(counter: PeopleCounter, amount: Double) = Unit
    }
    private val owner = mockk<AccountCluster>(relaxed = true) {
        every { authorityPublicKey } returns PublicKey(List(32) { 1 })
    }
    private val authorization = mockk<WithdrawalAuthorization>(relaxed = true)
    private val submission = submission(executor)

    /** Nothing here swipes: [WithdrawLifetimeTest] has the scope and the signed-in account. */
    private fun submission(executor: WithdrawalExecutor, analytics: FlipcashAnalytics = this.analytics) =
        WithdrawSubmission(executor, analytics, mockk(relaxed = true), CoroutineScope(Job()))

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
        startedAtMillis = 1L,
        firstReport = firstReport,
    )

    private fun sent(firstReport: Boolean) =
        WithdrawalOutcome.Sent(amount, receipt, startedAtMillis = 1L, firstReport = firstReport)

    @Test
    fun `a sent swipe reports success once`() = runTest {
        coEvery { executor.submit(authorization, owner, 1L) } returns sent(firstReport = true)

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
        coEvery { executor.status(owner, "review") } returnsMany listOf(
            WithdrawalOutcome.Pending(1L),
            sent(firstReport = true),
            sent(firstReport = false),
        )

        submission.submit(authorization, owner, 1L)
        submission.checkStatus(owner, "review")
        assertEquals(emptyList(), events)

        submission.checkStatus(owner, "review")
        submission.checkStatus(owner, "review")

        assertEquals(listOf(TransferEvents.withdrawal(AnalyticsState.SUCCESS, amount.analytics, null)), events)
    }

    @Test
    fun `an outcome already reported is not reported again`() = runTest {
        coEvery { executor.status(owner, "review") } returnsMany listOf(
            failed(firstReport = false),
            sent(firstReport = false),
            WithdrawalOutcome.Idle,
        )

        repeat(3) { submission.checkStatus(owner, "review") }

        assertEquals(emptyList(), events)
    }

    @Test
    fun `seen names the swipe whose outcome was shown, and only an outcome can be`() = runTest {
        coEvery { executor.seen(any(), any(), any()) } returns true

        submission.seen(owner, sent(firstReport = false))
        submission.seen(owner, failed(firstReport = false))
        submission.seen(owner, WithdrawalOutcome.Pending(1L))
        submission.seen(owner, WithdrawalOutcome.Idle)

        coVerify(exactly = 2) { executor.seen(owner, "review", 1L) }
        coVerify(exactly = 2) { executor.seen(any(), any(), any()) }
    }

    @Test
    fun `an outcome kept by a process that died before anyone had it is reported once and returned until seen`() = runTest {
        val store = KeptResults(WithdrawalResult(reviewed(), startedAtMillis = 1L))
        val submission = { submission(WithdrawalExecutor(transport, store)) }

        val first = assertIs<WithdrawalOutcome.Sent>(submission().reconcile(owner))
        // It died again before a screen showed it.
        val second = assertIs<WithdrawalOutcome.Sent>(submission().reconcile(owner))
        assertEquals("review", second.receipt.authorizationId)
        assertEquals(first.receipt, second.receipt)
        assertEquals(1, events.size)

        submission().seen(owner, second)

        assertEquals(WithdrawalOutcome.Idle, submission().reconcile(owner))
        assertEquals(1, events.size)
    }

    @Test
    fun `an outcome analytics didn't take is reported by the next process`() = runTest {
        val store = KeptResults(WithdrawalResult(reviewed(), startedAtMillis = 1L))
        val broken = object : FlipcashAnalytics {
            override fun track(event: AnalyticsEvent) = error("process died")
            override fun increment(counter: PeopleCounter, amount: Double) = Unit
        }

        assertFailsWith<IllegalStateException> {
            submission(WithdrawalExecutor(transport, store), broken).reconcile(owner)
        }
        submission(WithdrawalExecutor(transport, store)).reconcile(owner)

        assertEquals(1, events.size)
    }

    /** Only says who is signed in: these outcomes are already kept, so anything else it is asked fails. */
    private val transport = mockk<WithdrawalTransport> {
        every { activeAccount() } answers { owner.withdrawalAccount }
    }

    private fun reviewed() = WithdrawalAuthorization(
        id = "review",
        account = owner.withdrawalAccount,
        currency = CurrencyCode.CAD,
        amountMicros = 8_000_000,
        fx = 2.0,
        grossUsdMicros = 4_000_000,
        feeUsdMicros = 500_000,
        dollarsUsdMicros = 4_000_000,
        sells = emptyList(),
        destination = PublicKey(List(32) { 22 }),
        destinationOwner = PublicKey(List(32) { 21 }),
    )

    /** What a dead process left behind: [result], and no attempt. */
    private class KeptResults(private var result: WithdrawalResult) : WithdrawalStore {
        override suspend fun read(account: String) = StoredWithdrawal.Available(attempt = null, results = listOf(result))
        override suspend fun replace(
            account: String,
            expected: WithdrawalAttempt?,
            next: WithdrawalAttempt,
            lag: (List<WithdrawalLagSale>) -> List<WithdrawalLagSale>,
        ) = false
        override suspend fun allowFunding(account: String, attempt: WithdrawalAttempt) = false
        override suspend fun letGo(account: String, attempt: WithdrawalAttempt) = null
        override suspend fun replaceLag(
            account: String,
            expected: List<WithdrawalLagSale>,
            next: List<WithdrawalLagSale>,
        ) = false
        override suspend fun finish(
            account: String,
            expected: WithdrawalAttempt?,
            result: WithdrawalResult,
            lag: (List<WithdrawalLagSale>) -> List<WithdrawalLagSale>,
        ) = false
        override suspend fun mark(
            account: String,
            authorizationId: String,
            startedAtMillis: Long,
            delivery: WithdrawalDelivery,
        ): Boolean {
            result = when (delivery) {
                WithdrawalDelivery.Reported -> result.copy(reported = true)
                WithdrawalDelivery.Seen -> result.copy(seen = true)
            }
            return true
        }
    }
}
