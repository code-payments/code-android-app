package com.flipcash.shared.payments.withdrawal

import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Await
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Submit
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.GetSwapError
import com.getcode.opencode.model.core.errors.SwapError
import com.getcode.opencode.model.financial.usdc
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.opencode.utils.generate
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What it takes to count a sale's Dollars. */
class WithdrawalSettlementProofTest {

    private val accountKey = PublicKey(List(32) { 1 })
    private val account = accountKey.base58()
    private val owner = mockk<AccountCluster>(relaxed = true) {
        every { authorityPublicKey } returns accountKey
    }
    private val moony = Mint(List(32) { 7 })
    private val bits = Mint(List(32) { 9 })
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })

    private val transport = FakeWithdrawalTransport(account)
    private val store = InMemoryWithdrawalStore()
    private val executor = WithdrawalExecutor(transport, store)

    private suspend fun review(amount: Long): WithdrawalAuthorization {
        val authorizer = WithdrawalAuthorizer(transport, store)
        val card = authorizer.review(owner, transport.verifiedRate!!.currency).getOrThrow()
        return authorizer.authorize(owner, card, amount, destination, destinationOwner).getOrThrow()
    }

    /** $1 in Dollars and $9 of moony: $5 sells $4 of moony. */
    private suspend fun reviewOneSell(): WithdrawalAuthorization {
        transport.serverDollars = 1_000_000
        transport.hold(moony, 9_000_000)
        return review(5_000_000).also { assertEquals(1, it.sells.size) }
    }

    private suspend fun WithdrawalExecutor.submit(authorization: WithdrawalAuthorization, at: Long = SWIPE) =
        submit(authorization, owner, at)

    /** One sale is final on the server and kept as that, with nothing proven about its Dollars. */
    private suspend fun leaveFinalized(): WithdrawalAuthorization {
        val authorization = reviewOneSell()
        transport.onSell = { transport.vaultError = WithdrawalTransportError.UnusableAccounts("scripted") }
        assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization))
        transport.onSell = {}
        transport.vaultError = null
        assertEquals(WithdrawalSellState.Finalized, store.attempts.getValue(account).sells.single().state)
        return authorization
    }

    private fun assertOneSaleAndNoSend(where: String? = null) {
        assertEquals(1, transport.sells.size, where)
        assertEquals(emptyList(), transport.withdrawals, where)
        assertEquals(emptyList(), transport.funded, where)
    }

    /** Runs [read], which may look anything up but has to leave the record and the server as they were. */
    private suspend fun assertReadsOnly(where: String, read: suspend () -> Unit) {
        val attempts = store.attempts.toMap()
        val results = store.results.toMap()
        var writes = 0
        store.onReplace = { writes++ }
        val from = transport.events.size
        read()
        store.onReplace = {}
        assertEquals(0, writes, where)
        assertEquals(attempts, store.attempts, where)
        assertEquals(results, store.results, where)
        val requests = transport.events.drop(from)
        assertEquals(emptyList(), requests.filter { it in setOf("sell", "withdraw", "fund") }, where)
    }

    @Test
    fun `a sale settled by the old balance rule is not taken as proven`() = runTest {
        val authorization = leaveFinalized()
        val finalized = store.attempts.getValue(account)
        store.attempts[account] =
            finalized.copy(sells = finalized.sells.map { it.copy(state = WithdrawalSellState.Settled) })
        transport.vaultError = WithdrawalTransportError.UnusableAccounts("scripted")

        assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization))
        assertIs<WithdrawalOutcome.Pending>(executor.status(owner, authorization.id))
        assertOneSaleAndNoSend()

        transport.vaultError = null
        val from = transport.events.size
        assertIs<WithdrawalOutcome.Sent>(executor.submit(authorization))
        assertEquals(listOf("swap", "vaults"), transport.events.drop(from).take(2))
        assertEquals(1, transport.sells.size)
    }

    @Test
    fun `a swap that isn't exactly the sale proves nothing`() = runTest {
        val authorization = leaveFinalized()
        val kept = store.attempts.getValue(account)
        val swap = transport.swaps.getValue(transport.sells.single().swapId)
        val real = swap.view
        val others = mapOf(
            "not a reserve swap" to real.copy(reserve = false),
            "another id" to real.copy(id = SwapId.generate()),
            "another funding id" to real.copy(fundingIntentId = PublicKey.generate().bytes),
            "a quark less" to real.copy(swapQuarks = real.swapQuarks - 1),
            "a quark more" to real.copy(swapQuarks = real.swapQuarks + 1),
            "a fee" to real.copy(feeQuarks = 1),
            "another currency" to real.copy(from = bits),
            "paid in USDC" to real.copy(to = Mint.usdc),
            "paid to someone" to real.copy(withdrawalTo = destinationOwner),
        )

        for ((what, view) in others) {
            swap.view = view
            val from = transport.events.size
            val pending = assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization), what)
            assertIs<WithdrawalError.SwapMismatch>(pending.cause, what)
            assertIs<WithdrawalOutcome.Pending>(executor.status(owner, authorization.id), what)
            assertFalse("vaults" in transport.events.drop(from), what)
            assertEquals(kept, store.attempts[account], what)
        }

        swap.view = real
        assertOneSaleAndNoSend()
        assertIs<WithdrawalOutcome.Sent>(executor.submit(authorization))
    }

    @Test
    fun `a swap that doesn't read back as final proves nothing`() = runTest {
        val authorization = leaveFinalized()
        val swap = transport.swaps.getValue(transport.sells.single().swapId)

        swap.view = swap.view.copy(state = SwapState.SUBMITTING)
        val behind = assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization))
        assertIs<WithdrawalError.ProceedsUnproven>(behind.cause)
        swap.view = swap.view.copy(state = SwapState.FINALIZED)

        transport.getSwapMissing = true
        val missing = assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization))
        assertIs<GetSwapError.NotFound>(missing.cause)
        transport.getSwapMissing = false

        transport.swapLookupError = SwapError.Timeout()
        assertIs<SwapError.Timeout>(assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization)).cause)
        transport.swapLookupError = null

        assertOneSaleAndNoSend()
        assertIs<WithdrawalOutcome.Sent>(executor.submit(authorization))
    }

    @Test
    fun `a status check overlapping the vault read uses none of it`() = runTest {
        val authorization = reviewOneSell()
        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        transport.onVaults = {
            if (transport.sells.isNotEmpty()) {
                asked.complete(Unit)
                answer.await()
            }
        }
        val running = async { executor.submit(authorization) }
        asked.await()

        assertReadsOnly("overlapping") {
            assertIs<WithdrawalOutcome.Pending>(executor.status(owner, authorization.id))
            assertIs<WithdrawalOutcome.Pending>(executor.reconcile(owner))
            assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization, SWIPE + 1))
        }
        assertEquals(WithdrawalSellState.Finalized, store.attempts.getValue(account).sells.single().state)
        assertOneSaleAndNoSend()

        answer.complete(Unit)
        assertIs<WithdrawalOutcome.Sent>(running.await())
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a vault read that an account switch overlaps proves nothing`() = runTest {
        val authorization = leaveFinalized()
        val kept = store.attempts.getValue(account)
        transport.onVaults = { transport.account = "someone else" }

        val pending = assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization))

        assertIs<WithdrawalError.AccountChanged>(pending.cause)
        assertEquals(kept, store.attempts[account])
        assertOneSaleAndNoSend()
        transport.onVaults = {}
        transport.account = account
        assertIs<WithdrawalOutcome.Sent>(executor.submit(authorization))
    }

    @Test
    fun `a sale proven on relaunch is reported as a partial conversion, once, and never sent`() = runTest {
        val authorization = leaveFinalized()
        val from = transport.events.size

        val failed = assertIs<WithdrawalOutcome.Failed>(executor.reconcile(owner))

        assertEquals(authorization.id, failed.authorizationId)
        assertEquals(WithdrawalScreen.PartialConversion, failed.screen)
        assertEquals(1, failed.completedSells)
        assertEquals(listOf("swap", "vaults"), transport.events.drop(from))
        assertTrue(executor.acknowledge(owner, authorization.id, SWIPE) {})
        assertFalse(executor.acknowledge(owner, authorization.id, SWIPE) {})
        assertTrue(executor.seen(owner, authorization.id, SWIPE))
        assertEquals(WithdrawalOutcome.Idle, executor.reconcile(owner))

        val replayed = assertIs<WithdrawalOutcome.Failed>(executor.submit(authorization, SWIPE + 1))
        assertFalse(replayed.firstReport)
        assertOneSaleAndNoSend()
    }

    @Test
    fun `a send that fails after a proven sale is a partial conversion, and isn't retried`() = runTest {
        val authorization = reviewOneSell()
        transport.withdrawScripts += Submit.Accept(Await.Fail)

        val failed = assertIs<WithdrawalOutcome.Failed>(executor.submit(authorization))

        assertEquals(WithdrawalFailure.PostSend, failed.failure)
        assertEquals(WithdrawalScreen.PartialConversion, failed.screen)
        assertIs<WithdrawalOutcome.Failed>(executor.submit(authorization, SWIPE + 1))
        assertEquals(1, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
    }

    private companion object {
        const val SWIPE = 1_800_000_000_000L
    }
}
