package com.flipcash.shared.payments.withdrawal

import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Await
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Submit
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.GetPendingSwapsError
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A pending read that stops a withdrawal (an entry the app can't decode, a failed fetch) must never leave a kept
 * attempt that a later swipe, a relaunch, or a status check can start from. The guards, in the executor:
 *
 * - the read is `check()`'s `transport.pendingSwaps`, which runs before a sale or the send is recorded or called;
 * - a sale and the send are written to the store (`recorded`, in `NonCancellable`) before the call that can move money,
 *   so a kept record that says a sale was dispatched is on disk before the call, and one that was never dispatched
 *   has no such state;
 * - only `submitLocked` runs the loop, so `status` and `reconcile` never start a sale or a send.
 *
 * These pin that: they pass on the shipped executor and fail if one of those guards goes. They are not written
 * red-first; the mutations are in the commit's report.
 */
@RunWith(RobolectricTestRunner::class)
class WithdrawalPendingBlockTest {

    private val accountKey = PublicKey(List(32) { 1 })
    private val account = accountKey.base58()
    private val owner = mockk<AccountCluster>(relaxed = true) { every { authorityPublicKey } returns accountKey }
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })

    private val byId = listOf(7, 8).map { n -> Mint(List(32) { n.toByte() }) }.sortedBy { it.base58() }
    private val jeffy = byId[0]
    private val mock = byId[1]

    private val server = FakeWithdrawalTransport(account)
    private val signed = SignedWithdrawalTransport(server, owner)
    private val store = InMemoryWithdrawalStore()
    private var executor = WithdrawalExecutor(signed, store, trust = { true })

    private val undecodable = GetPendingSwapsError.Undecodable(1)

    private fun hold(mint: Mint, quarks: Long) {
        server.pools[mint] = FakeWithdrawalTransport.Pool(mint, REVIEWED_SUPPLY, 100)
        server.serverTokens[mint] = quarks
    }

    private suspend fun review(amount: Long): WithdrawalAuthorization {
        val authorizer = WithdrawalAuthorizer(signed, store)
        val card = authorizer.review(owner, server.verifiedRate!!.currency).getOrThrow()
        return authorizer.authorize(owner, card, amount, destination, destinationOwner).getOrThrow()
    }

    /** Two sales and a little Dollars. */
    private suspend fun reviewTwoSales(): WithdrawalAuthorization {
        server.fee = 250_000
        server.serverDollars = 6_000
        hold(jeffy, 5_000_000_000_000)
        hold(mock, 20_000_000_000_000)
        val authorization = review(8_420_000)
        assertEquals(2, authorization.sells.size)
        return authorization
    }

    private suspend fun reviewOneSale(): WithdrawalAuthorization {
        server.fee = 250_000
        server.serverDollars = 0
        hold(jeffy, 5_000_000_000_000)
        val authorization = review(4_000_000)
        assertEquals(1, authorization.sells.size)
        return authorization
    }

    private fun relaunch() {
        executor = WithdrawalExecutor(signed, store, trust = { true })
    }

    private fun assertNothingMoved() {
        assertEquals(emptyList(), server.sells, "no sale was made")
        assertEquals(emptyList(), server.withdrawals, "nothing was sent")
        assertEquals(emptyList(), signed.signedSells + signed.signedSends + signed.signedFundings, "nothing was signed")
    }

    // region 1-3: the read fails before anything is recorded

    @Test
    fun `an unreadable pending entry stops the first swipe, and a second swipe stops the same way with nothing kept`() = runTest {
        val authorization = reviewTwoSales()
        server.pendingLookupError = undecodable

        repeat(2) { n ->
            val outcome = assertIs<WithdrawalOutcome.Failed>(executor.submit(authorization, owner, SWIPE + n), "swipe $n")
            assertEquals(WithdrawalFailure.PreSend, outcome.failure)
            assertEquals(WithdrawalScreen.NothingSent, outcome.screen)
            assertEquals(0, outcome.completedSells)
            assertIs<GetPendingSwapsError.Undecodable>(outcome.cause)
            assertNull(store.attempts[account], "nothing is kept that a later swipe could resume")
        }
        assertNothingMoved()
    }

    @Test
    fun `a failed pending fetch on the second swipe stops it the same way, with the retry cause`() = runTest {
        val authorization = reviewTwoSales()
        server.pendingLookupError = undecodable
        assertIs<WithdrawalOutcome.Failed>(executor.submit(authorization, owner, SWIPE))

        server.pendingLookupError = IOException("offline")
        val second = assertIs<WithdrawalOutcome.Failed>(executor.submit(authorization, owner, SWIPE + 1))

        assertEquals(WithdrawalScreen.NothingSent, second.screen)
        assertIs<IOException>(second.cause)
        assertNull(store.attempts[account])
        assertNothingMoved()
    }

    @Test
    fun `after a relaunch the block holds, status and reconcile start nothing, and a swipe once it clears goes through`() = runTest {
        val authorization = reviewTwoSales()
        server.pendingLookupError = undecodable
        assertIs<WithdrawalOutcome.Failed>(executor.submit(authorization, owner, SWIPE))

        relaunch()
        server.pendingLookupError = null
        // The block has cleared, but nothing starts without a swipe.
        executor.status(owner, authorization.id)
        executor.reconcile(owner)
        assertNothingMoved()
        assertNull(store.attempts[account])

        relaunch()
        server.pendingLookupError = undecodable
        val blocked = assertIs<WithdrawalOutcome.Failed>(executor.submit(authorization, owner, SWIPE + 1))
        assertEquals(WithdrawalScreen.NothingSent, blocked.screen)
        assertNothingMoved()

        server.pendingLookupError = null
        assertIs<WithdrawalOutcome.Sent>(executor.submit(authorization, owner, SWIPE + 2))
        assertEquals(2, server.sells.map { it.from }.distinct().size)
        assertEquals(1, server.withdrawals.size)
    }

    // endregion

    // region 4: a mixed withdrawal, the read after the first sale

    @Test
    fun `an unreadable entry before the second sale keeps the first sale as a partial conversion, and nothing more is started`() = runTest {
        val authorization = reviewTwoSales()
        // The first read passes; once a sale has gone, the entry can't be read. The lookup that proves the first sale
        // tolerates it (the direct read found the swap), so the block lands on the read before the second sale.
        server.onPending = { if (server.sells.isNotEmpty()) server.pendingLookupError = undecodable }

        val first = assertIs<WithdrawalOutcome.Failed>(executor.submit(authorization, owner, SWIPE))
        assertEquals(1, server.sells.size, "only the first sale was made")
        assertEquals(1, first.completedSells)
        assertEquals(WithdrawalScreen.PartialConversion, first.screen)
        assertIs<GetPendingSwapsError.Undecodable>(first.cause)
        assertEquals(emptyList(), server.withdrawals)
        assertNull(store.attempts[account], "the result is final, so no attempt is kept to resume")

        // The same swipe again, a new swipe, a relaunch and a status check with the block cleared: nothing else starts.
        server.onPending = {}
        server.pendingLookupError = null
        val replayed = executor.submit(authorization, owner, SWIPE)
        assertIs<WithdrawalOutcome.Failed>(replayed)
        assertEquals(WithdrawalScreen.PartialConversion, replayed.screen)
        val later = assertIs<WithdrawalOutcome.Failed>(executor.submit(authorization, owner, SWIPE + 1), "a new swipe")
        assertEquals(WithdrawalScreen.PartialConversion, later.screen)
        relaunch()
        executor.status(owner, authorization.id)
        executor.reconcile(owner)
        assertEquals(1, server.sells.size, "no second sale without a fresh review")
        assertEquals(emptyList(), server.withdrawals)
        assertEquals(emptyList(), signed.signedSends)
    }

    // endregion

    // region 5: a sale that may have landed still blocks, and is never replaced

    @Test
    fun `a sale that may have landed keeps its record through an unreadable entry, a second swipe and a relaunch`() = runTest {
        val authorization = reviewOneSale()
        server.sellScripts += Submit.Unanswered(landed = true, await = Await.Hang)
        server.getSwapMissing = true
        server.pendingLookupError = undecodable

        // The first read passes only once; the sale is recorded and sent, and its lookup can't be answered.
        server.onPending = { if (server.sells.isNotEmpty()) server.pendingLookupError = undecodable else server.pendingLookupError = null }
        val first = assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization, owner, SWIPE))
        assertIs<GetPendingSwapsError.Undecodable>(first.cause, "the last look is what stopped it")
        val kept = store.attempts.getValue(account)
        assertEquals(WithdrawalSellState.Dispatched, kept.sells.single().state)
        assertEquals(1, server.sells.size)

        repeat(2) { n ->
            assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization, owner, SWIPE + 1 + n))
            assertEquals(kept, store.attempts[account], "the record is not replaced")
            relaunch()
        }
        assertEquals(kept, store.attempts[account])
        assertEquals(1, server.sells.size, "the sale is never started again")
        assertEquals(emptyList(), server.withdrawals)

        // A fresh review does not replace it either.
        val again = executor.submit(review(4_000_000), owner, SWIPE + 5)
        assertIs<WithdrawalOutcome.Pending>(again)
        assertEquals(kept, store.attempts[account])
        assertEquals(1, server.sells.size)
    }

    // endregion

    // region 6: a record that can't prove nothing started stays as it is

    @Test
    fun `an installed build's record with a sale in flight, and a store that can't be read, both keep blocking`() = runTest {
        val authorization = reviewOneSale()
        server.sellScripts += Submit.Unanswered(landed = true, await = Await.Hang)
        server.getSwapMissing = true
        server.pendingMissing = true
        assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization, owner, SWIPE))
        val installed = WithdrawalCodec.attempt(installedRecord(store.attempts.getValue(account)))
        assertEquals(WithdrawalTerms.Untagged, installed.authorization.terms)
        store.attempts[account] = installed
        relaunch()

        server.pendingMissing = false
        server.pendingLookupError = undecodable
        repeat(2) { n ->
            assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization, owner, SWIPE + 1 + n))
            assertEquals(installed, store.attempts[account], "the installed build's record is kept as it is")
        }
        assertEquals(1, server.sells.size)

        store.unreadable = IOException("record unreadable")
        val unreadable = assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization, owner, SWIPE + 9))
        assertTrue(unreadable.cause != null)
        store.unreadable = null
        assertEquals(installed, store.attempts[account])
        assertEquals(1, server.sells.size)
        assertEquals(emptyList(), server.withdrawals)
    }

    // endregion

    private companion object {
        const val SWIPE = 1_700_000_000_000L
        const val REVIEWED_SUPPLY = 500_000_000_000_000L
    }
}
