package com.flipcash.shared.payments.withdrawal

import com.flipcash.analytics.AnalyticsEvent
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Await
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Submit
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Two kinds of "again" that must stay apart. A person who swipes a second time after the first has
 * ended is a new withdrawal, with its own authorization, swap and funding. A status read, a restart
 * or a resume of the first is never a send. Both run the real executor on a server in memory.
 */
class WithdrawRepeatTest {
    private val transport = FakeWithdrawalTransport(owner.withdrawalAccount)
    private val store = InMemoryWithdrawalStore()
    private val session = MutableStateFlow(UserManager.State(cluster = owner))
    private val userManager = mockk<UserManager> { every { state } returns session }
    private val analytics = mockk<FlipcashAnalytics>(relaxed = true) {
        every { track(any<AnalyticsEvent>()) } answers { }
    }

    private fun TestScope.submission() = WithdrawSubmission(
        WithdrawalExecutor(transport, store, trust = { true }),
        analytics,
        userManager,
        CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
    )

    private suspend fun authorize(amount: Long, id: Byte): Result<WithdrawalAuthorization> {
        val authorizer = WithdrawalAuthorizer(transport, store)
        val inputs = authorizer.review(owner, CurrencyCode.USD).getOrThrow()
        return authorizer.authorize(owner, inputs, amount, PublicKey(List(32) { 22 }), PublicKey(List(32) { id }))
    }

    private suspend fun WithdrawSubmission.swipe(amount: Long, at: Long, onAuthorized: (String) -> Unit = {}) =
        withdraw(owner, Fiat(amount, CurrencyCode.USD), at, onAuthorized) { authorize(amount, 21) }

    @Test
    fun `a second swipe of the same amount after the first ended is a new withdrawal with its own ids and receipt`() = runTest {
        // $1 in Dollars and $9 elsewhere: the first $5 needs a sale, the second $5 does not.
        transport.serverDollars = 1_000_000
        transport.hold(Mint(List(32) { 7 }), 9_000_000)
        val submission = submission()

        val firstId = mutableListOf<String>()
        val first = submission.swipe(FIRST, at = 1_000L) { firstId += it }.getOrThrow()
        assertIs<WithdrawalOutcome.Sent>(first)
        assertEquals(1, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
        assertFalse(submission.blocks(owner))

        transport.serverDollars += FIRST // a deposit between the two gestures, so the same $5 is funded again
        val secondId = mutableListOf<String>()
        val second = submission.swipe(FIRST, at = 2_000L) { secondId += it }.getOrThrow()
        assertIs<WithdrawalOutcome.Sent>(second)

        // Two fresh gestures: one sale and two sends, none reused.
        assertEquals(1, transport.sells.size)
        val (sentFirst, sentSecond) = transport.withdrawals
        assertEquals(2, transport.withdrawals.size)
        assertNotEquals(sentFirst.swapId, sentSecond.swapId)
        assertNotEquals(sentFirst.fundingIntentId, sentSecond.fundingIntentId)
        assertNotEquals(transport.sells.single().swapId, sentFirst.swapId)
        assertNotEquals(transport.sells.single().swapId, sentSecond.swapId)
        assertNotEquals(transport.sells.single().fundingIntentId, sentFirst.fundingIntentId)
        assertNotEquals(transport.sells.single().fundingIntentId, sentSecond.fundingIntentId)

        // Each receipt belongs to its own attempt: its authorization, start and amount.
        assertEquals(firstId.single(), first.receipt.authorizationId)
        assertEquals(secondId.single(), second.receipt.authorizationId)
        assertNotEquals(first.receipt.authorizationId, second.receipt.authorizationId)
        assertEquals(1_000L, first.startedAtMillis)
        assertEquals(2_000L, second.startedAtMillis)
        assertEquals(FIRST, sentFirst.grossUsdMicros)
        assertEquals(FIRST, sentSecond.grossUsdMicros)
        assertEquals(sentFirst.feeUsdMicros, sentSecond.feeUsdMicros)
        assertEquals(sentFirst.grossUsdMicros - sentFirst.feeUsdMicros, first.receipt.netUsdMicros)
        assertEquals(sentSecond.grossUsdMicros - sentSecond.feeUsdMicros, second.receipt.netUsdMicros)
    }

    @Test
    fun `a status read held while the screen is left sends nothing, and a later look still finds the one send`() = runTest {
        transport.serverDollars = 10_000_000
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        val submission = submission()
        var id: String? = null
        assertIs<WithdrawalOutcome.Pending>(submission.swipe(FIRST, at = 1_000L) { id = it }.getOrThrow())
        assertEquals(1, transport.withdrawals.size)
        val sells = transport.sells.size
        val funded = transport.funded.size

        // Check Status starts and is held in the look-up; the screen is left before it answers.
        // Limit: the held read is cancelled, so no late reply lands here. This shows a read-only
        // path that started and was abandoned sends nothing; a reply landing late is covered by
        // WithdrawSubmitRaceTest "a status reply held while the screen is left ...". Analytics is not asserted.
        val held = CompletableDeferred<Unit>()
        transport.onSwapRead = { held.await() }
        val status = async(SupervisorJob()) { submission.checkStatus(owner, id!!) }
        runCurrent()
        assertTrue(status.isActive)
        status.cancel()
        runCurrent()

        // Nothing it did, held or abandoned, was a send.
        held.complete(Unit)
        transport.onSwapRead = {}
        assertTrue(submission.blocks(owner))
        advanceTimeBy(60_000)
        assertEquals(1, transport.withdrawals.size)
        assertEquals(sells, transport.sells.size)
        assertEquals(funded, transport.funded.size)
        assertTrue(submission.blocks(owner))

        // A new look, as a restart or a resume makes it, reads the same send and starts none.
        assertIs<WithdrawalOutcome.Pending>(submission.reconcile(owner))
        assertEquals(1, transport.withdrawals.size)

        transport.finalize(transport.withdrawals.single().swapId)
        val ended = submission.reconcile(owner)
        assertIs<WithdrawalOutcome.Sent>(ended)
        assertEquals(id, ended.receipt.authorizationId)
        assertEquals(1, transport.withdrawals.size)
        assertFalse(submission.blocks(owner))
    }

    private companion object {
        const val FIRST = 5_000_000L
        val owner: AccountCluster = mockk(relaxed = true) {
            every { authorityPublicKey } returns PublicKey(List(32) { 1 })
        }
    }
}
