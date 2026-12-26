package com.flipcash.shared.payments.withdrawal

import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Submit
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A sell whose swap the server started (StartSwap accepted) and whose funding it then refused for good, so the
 * swap stays CREATED in the pending list. Nothing may sell those tokens a second time under new ids while the
 * first swap is still the server's: a later swipe funds the kept swap under its kept ids, or waits for it.
 */
abstract class RefusedSellScenarios(private val refusal: Throwable) {

    private val accountKey = PublicKey(List(32) { 1 })
    private val account = accountKey.base58()
    private val owner = mockk<AccountCluster>(relaxed = true) {
        every { authorityPublicKey } returns accountKey
    }
    private val moony = Mint(List(32) { 7 })
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })

    private val transport = FakeWithdrawalTransport(account)
    private val store = InMemoryWithdrawalStore()
    private var executor = WithdrawalExecutor(transport, store, trust = { true })

    /** What a new process has: the server, the wallet and the file, and nothing the executor remembered. */
    private fun relaunch() {
        executor = WithdrawalExecutor(transport, store, trust = { true })
    }

    /** $1 in Dollars and $9 of moony: $5 sells $4 of moony and then sends. */
    private suspend fun review(): WithdrawalAuthorization {
        val authorizer = WithdrawalAuthorizer(transport, store)
        val inputs = authorizer.review(owner, transport.verifiedRate!!.currency).getOrThrow()
        return authorizer.authorize(owner, inputs, 5_000_000, destination, destinationOwner).getOrThrow()
    }

    private suspend fun submit(authorization: WithdrawalAuthorization, at: Long) =
        executor.submit(authorization, owner, at)

    private fun world() {
        transport.serverDollars = 1_000_000
        transport.hold(moony, 9_000_000)
    }

    /** The first swipe: the sell's StartSwap is accepted and its funding refused with [refusal], now and after. */
    private suspend fun refusedFirstSwipe(): WithdrawalAuthorization {
        world()
        val authorization = review()
        transport.sellScripts += Submit.LeftCreated(refusal)
        transport.fundError = refusal
        val first = submit(authorization, SWIPE)
        assertIs<WithdrawalOutcome.Pending>(first, "first swipe over $refusal")
        // The one swap the server holds, CREATED in the pending list, with its sell written down first.
        assertEquals(1, transport.sells.size)
        assertEquals(listOf(SwapState.CREATED), transport.pendingSwaps(owner).getOrThrow().map { it.state })
        assertEquals(WithdrawalSellState.Dispatched, store.attempts[account]?.sells?.single()?.state)
        assertEquals(emptyList(), transport.funded)
        return authorization
    }

    private fun assertOneSale(kept: FakeWithdrawalTransport.Sold) {
        assertEquals(1, transport.sells.size, "the same tokens were sold again: ${transport.sells}")
        assertEquals(kept, transport.sells.single())
    }

    // region The same review

    @Test
    fun `a refused sell is funded again under its kept ids by the next swipe of the same review`() = runTest {
        val authorization = refusedFirstSwipe()
        val kept = transport.sells.single()

        // Still refused: another swipe asks again about the same swap and sells nothing new.
        assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1), "second swipe over $refusal")
        assertOneSale(kept)
        assertEquals(emptyList(), transport.withdrawals)

        // The server takes the funding now: the kept swap is the one funded, and the send follows.
        transport.fundError = null
        val sent = submit(authorization, SWIPE + 2)
        assertIs<WithdrawalOutcome.Sent>(sent, "third swipe over $refusal")
        assertOneSale(kept)
        assertEquals(listOf(kept.fundingIntentId), transport.funded.take(1), "funded under the kept ids")
        assertEquals(1, transport.withdrawals.size)
        assertNull(store.attempts[account])
    }

    @Test
    fun `a refused sell that is funded later is finished by the next swipe of the same review`() = runTest {
        val authorization = refusedFirstSwipe()
        val kept = transport.sells.single()
        // The funding landed after all, and the swap settled.
        transport.finalize(kept.swapId)

        val sent = submit(authorization, SWIPE + 1)
        assertIs<WithdrawalOutcome.Sent>(sent, "swipe over $refusal after the funding landed")
        assertOneSale(kept)
        assertEquals(emptyList(), transport.funded, "nothing funded twice")
        assertEquals(1, transport.withdrawals.size)
    }

    // endregion

    // region A new review

    @Test
    fun `a new review over a refused sell that is still created sells nothing and keeps the swap`() = runTest {
        refusedFirstSwipe()
        val kept = transport.sells.single()
        val next = review()

        val outcome = submit(next, SWIPE + 10)

        assertOneSale(kept)
        assertEquals(emptyList(), transport.withdrawals)
        assertEquals(emptyList(), transport.funded)
        assertIs<WithdrawalOutcome.Pending>(outcome, "new review over $refusal: $outcome")
        // Not a result of the new review the screen could be stuck on: nothing of it is recorded as ended.
        assertNotNull(store.attempts[account], "the kept attempt is still held")
        assertEquals(SwapState.CREATED, transport.swaps.getValue(kept.swapId).view.state)
    }

    @Test
    fun `a new review over a refused sell that is funded later ends the old attempt and sells nothing again`() = runTest {
        refusedFirstSwipe()
        val kept = transport.sells.single()
        transport.finalize(kept.swapId)
        val next = review()

        val outcome = submit(next, SWIPE + 10)

        assertOneSale(kept)
        assertEquals(emptyList(), transport.withdrawals)
        assertEquals(emptyList(), transport.funded)
        assertIs<WithdrawalOutcome.Failed>(outcome, "new review over $refusal: $outcome")
        assertNull(store.attempts[account], "the old attempt ended, so nothing holds the screen")
    }

    // endregion

    // region The server lets go of the kept swap

    /**
     * Funding stays refused and a new review waits on the kept swap. Then [release] is what the server does to it,
     * and the next fresh review has to go through with one sale that finishes: the kept swap was never funded, so
     * it is not that sale.
     */
    private suspend fun assertFreshReviewGoesThroughOnceTheServerLetsGo(release: (SwapId) -> Unit) {
        refusedFirstSwipe()
        val kept = transport.sells.single()
        val waiting = review()
        assertIs<WithdrawalOutcome.Pending>(submit(waiting, SWIPE + 10), "new review over $refusal while it is created")

        release(kept.swapId)
        // The swipe that finds it gone may still be answered as the old review's; what counts is what comes next.
        val finding = submit(waiting, SWIPE + 11)
        assertTrue(finding !is WithdrawalOutcome.Pending, "still pending after the server let go of the swap: $finding")

        val fresh = review()
        val outcome = submit(fresh, SWIPE + 12)

        assertIs<WithdrawalOutcome.Sent>(outcome, "fresh review over $refusal after the server let go: $outcome")
        assertEquals(2, transport.sells.size, "the refused sale and one new sale: ${transport.sells}")
        assertEquals(kept, transport.sells.first())
        assertEquals(1, transport.withdrawals.size)
        assertEquals(emptyList(), transport.funded.filter { it == kept.fundingIntentId }, "the kept swap was never funded")
        assertEquals(
            2,
            transport.swaps.values.count { it.view.state == SwapState.FINALIZED },
            "one sale and one send finalised: ${transport.swaps.values.map { it.view.state }}",
        )
        assertNull(store.attempts[account])
    }

    @Test
    fun `a fresh review goes through once the server cancels the kept swap`() = runTest {
        assertFreshReviewGoesThroughOnceTheServerLetsGo { id ->
            transport.swaps.getValue(id).let { it.view = it.view.copy(state = SwapState.CANCELLED) }
        }
    }

    @Test
    fun `a fresh review goes through once the kept swap fails`() = runTest {
        assertFreshReviewGoesThroughOnceTheServerLetsGo { id -> transport.fail(id) }
    }

    // endregion

    // region After a restart and with kept records that can't be read

    @Test
    fun `a relaunch after a refused sell starts nothing and the same review funds the kept swap`() = runTest {
        val authorization = refusedFirstSwipe()
        val kept = transport.sells.single()

        relaunch()
        assertIs<WithdrawalOutcome.Pending>(executor.status(owner, authorization.id))
        assertIs<WithdrawalOutcome.Pending>(submit(review(), SWIPE + 10))
        assertOneSale(kept)

        transport.fundError = null
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 11))
        assertOneSale(kept)
        assertEquals(listOf(kept.fundingIntentId), transport.funded.take(1))
    }

    @Test
    fun `a record that can't be read keeps blocking any swipe`() = runTest {
        val authorization = refusedFirstSwipe()
        val kept = transport.sells.single()

        val next = review()
        store.unreadable = IllegalStateException("tag this build doesn't know")
        assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1))
        assertIs<WithdrawalOutcome.Pending>(submit(next, SWIPE + 2))
        assertOneSale(kept)
        assertEquals(emptyList(), transport.funded)
        assertTrue(transport.withdrawals.isEmpty())
    }

    // endregion

    protected companion object {
        const val SWIPE = 1_700_000_000_000L
    }
}

class RefusedSellDeniedTest : RefusedSellScenarios(SubmitIntentError.Denied(listOf("denied")))

class RefusedSellInvalidIntentTest : RefusedSellScenarios(SubmitIntentError.InvalidIntent(listOf("invalid intent")))

class RefusedSellSignatureTest : RefusedSellScenarios(SubmitIntentError.Signature(listOf("bad signature")))

class RefusedSellStaleStateTest : RefusedSellScenarios(SubmitIntentError.StaleState(listOf("stale verified state")))
