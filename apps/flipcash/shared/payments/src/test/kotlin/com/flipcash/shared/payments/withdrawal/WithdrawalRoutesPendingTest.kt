package com.flipcash.shared.payments.withdrawal

import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Await
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Submit
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Dollars → More → Withdraw ([LegacyWithdrawalGuard]) and the Withdraw v2 flow ([WithdrawalExecutor]) are two
 * routes to the same server-side stablecoin swap, and both decide from the same `GetPendingSwaps` listing.
 * These run both over one [FakeWithdrawalTransport] to show that a withdrawal created by either route blocks
 * the other.
 *
 * The fake lists what the real service lists for a Dollars → USDC withdrawal to an owner: a USDF → USDC swap
 * with that owner as `withdrawalTo`. That the legacy `withdrawUsdf` creates the same swap shape is the
 * assumption these tests rest on; the decode of the real response is covered by `LegacyWithdrawalGuardTest`
 * and `WithdrawalPendingDecodeTest`. The list only covers swaps awaiting a client action, so none of this makes
 * a send atomic.
 */
class WithdrawalRoutesPendingTest {

    private val accountKey = PublicKey(List(32) { 1 })
    private val account = accountKey.base58()
    private val owner = mockk<AccountCluster>(relaxed = true) {
        every { authorityPublicKey } returns accountKey
    }
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })
    private val unrelatedOwner = PublicKey(List(32) { 30 })

    private val transport = FakeWithdrawalTransport(account)
    private val store = InMemoryWithdrawalStore()
    private val executor = WithdrawalExecutor(transport, store, trust = { true })
    private val guard = LegacyWithdrawalGuard(transport)

    private suspend fun review(amount: Long = 5_000_000, toOwner: PublicKey = destinationOwner): WithdrawalAuthorization {
        transport.serverDollars = 10_000_000
        val authorizer = WithdrawalAuthorizer(transport, store)
        val inputs = authorizer.review(owner, transport.verifiedRate!!.currency).getOrThrow()
        return authorizer.authorize(owner, inputs, amount, destination, toOwner).getOrThrow()
    }

    private suspend fun money(at: Long, amount: Long = 5_000_000, toOwner: PublicKey = destinationOwner) =
        executor.submit(review(amount, toOwner), owner, at)

    private fun listed(
        id: Byte,
        state: SwapState,
        net: Long = 4_500_000,
        to: PublicKey = destinationOwner,
    ) = SwapView(
        SwapId(List(32) { id }), state, to, Mint.usdf, Mint.usdc, swapQuarks = net, feeQuarks = 500_000,
    )

    private fun assertMoneyBlocked(outcome: WithdrawalOutcome, cause: Class<out Throwable>) {
        val failed = assertIs<WithdrawalOutcome.Failed>(outcome)
        assertEquals(WithdrawalFailure.PreSend, failed.failure)
        assertEquals(WithdrawalScreen.NothingSent, failed.screen)
        assertTrue(cause.isInstance(failed.cause), "cause: ${failed.cause}")
    }

    // region A Money withdrawal blocks the legacy route

    @Test
    fun `a Money withdrawal that is still listed blocks the legacy route for any amount, and not another address`() = runTest {
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        assertIs<WithdrawalOutcome.Pending>(money(SWIPE))
        assertEquals(1, transport.withdrawals.size)

        // Legacy has no amount in its check: the listed 4.50 blocks a send of anything.
        val blocked = guard.check(owner, destinationOwner)
        assertIs<WithdrawalError.OtherWithdrawalPending>(blocked.exceptionOrNull())
        assertTrue(guard.check(owner, unrelatedOwner).isSuccess)
    }

    // endregion

    // region A legacy withdrawal blocks the Money route

    @Test
    fun `a legacy withdrawal that is listed blocks Money for any amount and sends nothing`() = runTest {
        listOf(SwapState.CREATED, SwapState.FUNDED).forEachIndexed { index, state ->
            transport.foreignPending.clear()
            transport.foreignPending += listed((3 + index).toByte(), state, net = 9_500_000)

            val outcome = money(SWIPE + index, amount = 5_000_000)

            assertMoneyBlocked(outcome, WithdrawalError.OtherWithdrawalPending::class.java)
            assertEquals(emptyList(), transport.withdrawals, "$state")
            assertEquals(emptyList(), transport.sells, "$state")
        }
    }

    @Test
    fun `a legacy withdrawal to another address does not block Money`() = runTest {
        transport.foreignPending += listed(3, SwapState.FUNDED, to = unrelatedOwner)

        assertIs<WithdrawalOutcome.Sent>(money(SWIPE))
        assertEquals(1, transport.withdrawals.size)
    }

    // endregion

    // region Both routes read the same list

    @Test
    fun `one listing blocks both routes and one clearing frees both, with nothing sent by clearing alone`() = runTest {
        transport.foreignPending += listed(3, SwapState.FUNDED)

        assertIs<WithdrawalError.OtherWithdrawalPending>(guard.check(owner, destinationOwner).exceptionOrNull())
        assertMoneyBlocked(money(SWIPE), WithdrawalError.OtherWithdrawalPending::class.java)

        transport.foreignPending.clear()

        // Clearing is an event on the server. Neither route starts anything because of it.
        assertEquals(emptyList(), transport.withdrawals)
        assertEquals(emptyList(), transport.sells)

        // A fresh confirmation on either route passes the check; Money then sends once.
        assertTrue(guard.check(owner, destinationOwner).isSuccess)
        assertIs<WithdrawalOutcome.Sent>(money(SWIPE + 1))
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `an unreadable list blocks both routes`() = runTest {
        transport.pendingLookupError = IOException("offline")

        assertEquals("offline", guard.check(owner, destinationOwner).exceptionOrNull()?.message)
        assertMoneyBlocked(money(SWIPE), IOException::class.java)
        assertEquals(emptyList(), transport.withdrawals)
    }

    @Test
    fun `another account's listing blocks neither route`() = runTest {
        transport.pendingByAccount[PublicKey(List(32) { 2 }).base58()] =
            mutableListOf(listed(3, SwapState.FUNDED))

        assertTrue(guard.check(owner, destinationOwner).isSuccess)
        assertIs<WithdrawalOutcome.Sent>(money(SWIPE))
        assertEquals(listOf(account), transport.pendingReaders.distinct())
    }

    // endregion

    private companion object {
        const val SWIPE = 1_700_000_000_000L
    }
}
