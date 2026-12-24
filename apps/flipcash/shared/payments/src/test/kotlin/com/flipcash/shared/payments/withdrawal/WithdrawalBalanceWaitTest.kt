package com.flipcash.shared.payments.withdrawal

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.SwapError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * After every sale is proven final, a Dollars balance that is short is read again before the withdrawal gives up:
 * up to 20 more reads, 1 s apart. The case names are shared with iOS. They run the real authorizer and executor
 * over the file-backed store the app uses, with the pause between reads injected so no test sleeps.
 */
class WithdrawalBalanceWaitTest {

    private fun cluster(key: PublicKey) = mockk<AccountCluster>(relaxed = true) {
        every { authorityPublicKey } returns key
    }

    private val accountKey = PublicKey(List(32) { 1 })
    private val account = accountKey.base58()
    private val owner = cluster(accountKey)
    private val moony = Mint(List(32) { 7 })
    private val bits = Mint(List(32) { 9 })
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })

    private val dir: File = createTempDirectory("withdrawal-balance-wait").toFile()
    private val fake = FakeWithdrawalTransport(account)
    private val session = SessionTransport(fake, owner)
    /** The intervals the executor waited, in order. */
    private val pauses = mutableListOf<Duration>()
    private var onPause: suspend (Int) -> Unit = {}
    private val pausing = WithdrawalPause { interval ->
        pauses += interval
        onPause(pauses.size)
    }

    private var process: Job = SupervisorJob()
    private var store = openStore()
    private var executor = newExecutor()

    /** Who is signed in is whichever cluster is [current]: another one, even of the same account, is a new session. */
    private class SessionTransport(
        private val fake: FakeWithdrawalTransport,
        var current: AccountCluster?,
    ) : WithdrawalTransport by fake {
        override fun isSignedIn(owner: AccountCluster): Boolean = current === owner
    }

    private fun openStore(): WithdrawalStore = DataStoreWithdrawalStore(
        PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + process),
            produceFile = { File(dir, "attempts.preferences_pb") },
        ),
    )

    private fun newExecutor() = WithdrawalExecutor(session, store, trust = { true }, pause = pausing)

    /** Ends the process and starts another on the same file. */
    private suspend fun recreateProcess() {
        process.cancelAndJoin()
        process = SupervisorJob()
        store = openStore()
        executor = newExecutor()
    }

    @AfterTest
    fun cleanUp() {
        runBlocking { process.cancelAndJoin() }
        dir.deleteRecursively()
    }

    private suspend fun card() = WithdrawalAuthorizer(fake).review(owner, fake.verifiedRate!!.currency)

    private suspend fun review(amount: Long) =
        WithdrawalAuthorizer(fake)
            .authorize(owner, card().getOrThrow(), amount, destination, destinationOwner)
            .getOrThrow()

    private suspend fun submit(authorization: WithdrawalAuthorization, at: Long = SWIPE) =
        executor.submit(authorization, owner, at)

    private suspend fun stored() = assertIs<StoredWithdrawal.Available>(store.read(account))

    /** $1 in Dollars and $9 of moony: $5 sells $4 of moony. */
    private suspend fun reviewOneSell(): WithdrawalAuthorization {
        fake.serverDollars = 1_000_000
        fake.hold(moony, 9_000_000)
        return review(5_000_000).also { assertEquals(1, it.sells.size) }
    }

    /** $2 in Dollars, $3 of moony and $10 of bits: $8 needs two sales. */
    private suspend fun reviewTwoSells(): WithdrawalAuthorization {
        fake.serverDollars = 2_000_000
        fake.hold(moony, 3_000_000)
        fake.hold(bits, 10_000_000)
        return review(8_000_000).also { assertEquals(2, it.sells.size) }
    }

    private fun assertNeverWaited() = assertEquals(emptyList(), pauses)

    // region the wait

    @Test
    fun `balance_wait_short_then_covered_one_send`() = runTest {
        val authorization = reviewOneSell()
        // The proof read and the check before the send both still show the Dollars from before the sale, and so
        // does the first read of the wait. The second shows them.
        fake.vaultLagAfterSale = 3

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertEquals(List(2) { 1.seconds }, pauses)
        assertEquals(1, fake.sells.size)
        assertEquals(1, fake.withdrawals.size)
        assertEquals(5_000_000, fake.withdrawals.single().grossUsdMicros)
        assertNull(stored().attempt)
    }

    @Test
    fun `balance_wait_short_throughout_existing_outcome_no_send`() = runTest {
        val authorization = reviewOneSell()
        fake.vaultLagAfterSale = Int.MAX_VALUE

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        // Today's outcome, after 20 more reads a second apart.
        assertIs<WithdrawalError.DollarsShort>(failed.cause)
        assertEquals(WithdrawalScreen.PartialConversion, failed.screen)
        assertEquals(1, failed.completedSells)
        assertEquals(List(20) { 1.seconds }, pauses)
        assertEquals(1, fake.sells.size)
        assertEquals(emptyList(), fake.withdrawals)
        assertNull(stored().attempt)
        // Asking again ends the same way at once, without selling or waiting more.
        assertIs<WithdrawalOutcome.Failed>(submit(authorization, SWIPE + 1))
        assertEquals(20, pauses.size)
        assertEquals(1, fake.sells.size)
    }

    @Test
    fun `balance_wait_two_sales`() = runTest {
        val authorization = reviewTwoSells()
        // Each sale's Dollars show up two reads late: after the first and again after the second.
        fake.vaultLagAfterSale = 2

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertEquals(List(2) { 1.seconds }, pauses)
        assertEquals(2, fake.sells.size)
        assertEquals(1, fake.withdrawals.size)
        assertEquals(8_000_000, fake.withdrawals.single().grossUsdMicros)
    }

    @Test
    fun `balance_wait_all_sold_zero_dollars_covered`() = runTest {
        // Nothing left but what the sale brings in, so a vault that is behind shows no money at all and the
        // plan is at or below the fee before it is short of Dollars.
        fake.hold(moony, 5_000_000)
        val authorization = review(card().getOrThrow().ceilingMicros())
        assertEquals(1, authorization.sells.size)
        fake.vaultLagAfterSale = 3

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertEquals(List(2) { 1.seconds }, pauses)
        assertEquals(1, fake.sells.size)
        assertEquals(1, fake.withdrawals.size)
    }

    @Test
    fun `balance_wait_all_sold_zero_dollars_short_throughout`() = runTest {
        fake.hold(moony, 5_000_000)
        val authorization = review(card().getOrThrow().ceilingMicros())
        fake.vaultLagAfterSale = Int.MAX_VALUE

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        assertEquals(1, failed.completedSells)
        assertEquals(List(20) { 1.seconds }, pauses)
        assertEquals(1, fake.sells.size)
        assertEquals(emptyList(), fake.withdrawals)
    }

    // endregion

    // region the session ends while it waits

    private fun endsWhileWaiting(end: () -> Unit) = runTest {
        val authorization = reviewOneSell()
        fake.vaultLagAfterSale = Int.MAX_VALUE
        var readsWhenItEnded = -1
        onPause = {
            if (it == 1) {
                readsWhenItEnded = fake.vaultReads
                end()
            }
        }

        val outcome = assertIs<WithdrawalOutcome.Pending>(submit(authorization))

        assertIs<WithdrawalError.AccountChanged>(outcome.cause)
        // The first wait is the last: nothing is read after the session ended, and nothing is sent.
        assertEquals(1, pauses.size)
        assertEquals(readsWhenItEnded, fake.vaultReads)
        assertEquals(1, fake.sells.size)
        assertEquals(emptyList(), fake.withdrawals)
        assertEquals(emptyList(), fake.funded)
    }

    @Test
    fun `balance_wait_logout_stops`() = endsWhileWaiting { session.current = null }

    @Test
    fun `balance_wait_account_switch_stops`() =
        endsWhileWaiting { session.current = cluster(PublicKey(List(32) { 2 })) }

    @Test
    fun `balance_wait_same_account_sign_in_stops`() =
        // The same account again is a new session, as everywhere else.
        endsWhileWaiting { session.current = cluster(accountKey) }

    @Test
    fun `balance_wait_funding_a_created_send`() = runTest {
        val authorization = reviewOneSell()
        fake.withdrawScripts += FakeWithdrawalTransport.Submit.LeftCreated(SwapError.Timeout())
        fake.fundError = IOException("offline")
        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        fake.fundError = null
        assertEquals(1, fake.withdrawals.size)
        assertEquals(emptyList(), fake.funded)

        // On the way back the vaults are behind the sale for two reads.
        fake.staleVaults(usdMicros = 1_000_000, reads = 2)
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))

        assertEquals(List(2) { 1.seconds }, pauses)
        assertEquals(1, fake.sells.size)
        assertEquals(1, fake.withdrawals.size)
        assertEquals(1, fake.funded.size)
    }

    // endregion

    // region a relaunch while it waits

    @Test
    fun `balance_wait_resume_no_resell_no_double_submit`() = runTest {
        val authorization = reviewOneSell()
        fake.vaultLagAfterSale = Int.MAX_VALUE
        val waiting = CompletableDeferred<Unit>()
        onPause = {
            waiting.complete(Unit)
            awaitCancellation()
        }
        val run = launch { submit(authorization) }
        waiting.await()

        // The process dies in the middle of the wait. What it kept says the sale is final and proven.
        run.cancelAndJoin()
        val kept = assertNotNull(stored().attempt)
        assertEquals(listOf(WithdrawalSellState.Proven), kept.sells.map { it.state })
        assertNull(kept.withdrawal)
        assertEquals(1, fake.sells.size)
        assertEquals(emptyList(), fake.withdrawals)

        recreateProcess()
        onPause = {}
        fake.settleVaults()
        pauses.clear()

        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))

        assertNeverWaited()
        assertEquals(1, fake.sells.size)
        assertEquals(1, fake.withdrawals.size)
        assertEquals(5_000_000, fake.withdrawals.single().grossUsdMicros)
    }

    @Test
    fun `balance_wait_resume_still_short_waits_again_without_new_sale`() = runTest {
        val authorization = reviewOneSell()
        fake.vaultLagAfterSale = Int.MAX_VALUE
        val waiting = CompletableDeferred<Unit>()
        onPause = {
            waiting.complete(Unit)
            awaitCancellation()
        }
        val run = launch { submit(authorization) }
        waiting.await()
        run.cancelAndJoin()

        recreateProcess()
        pauses.clear()
        onPause = {}

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization, SWIPE + 1))

        assertIs<WithdrawalError.DollarsShort>(failed.cause)
        assertEquals(List(20) { 1.seconds }, pauses)
        assertEquals(1, fake.sells.size)
        assertEquals(emptyList(), fake.withdrawals)
    }

    // endregion

    // region a rise in the balance is not a proof

    @Test
    fun `balance_wait_rise_without_proof_never_funds`() = runTest {
        val authorization = reviewOneSell()
        // The sale is final and kept as that, with nothing proven about its Dollars.
        fake.onSell = { fake.vaultError = WithdrawalTransportError.UnusableAccounts("scripted") }
        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        fake.onSell = {}
        fake.vaultError = null
        val swap = fake.swaps.getValue(fake.sells.single().swapId)
        val final = swap.view

        // The balances can be read now, and Dollars well above the whole debit turn up, from a deposit or from
        // anywhere. GetSwap still doesn't say FINALIZED for exactly this sale, so none of it counts.
        val notProof = mapOf(
            "not final yet" to final.copy(state = SwapState.SUBMITTING),
            "a quark less" to final.copy(swapQuarks = final.swapQuarks - 1),
        )
        for ((what, view) in notProof) {
            swap.view = view
            for (held in listOf(5_000_000L, 7_000_000L, 50_000_000L)) {
                fake.serverDollars = held
                assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1), "$what, $held")
                recreateProcess()
                assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 2), "$what, $held, restarted")
            }
        }

        assertNeverWaited()
        assertEquals(1, fake.sells.size)
        assertEquals(emptyList(), fake.withdrawals)
        assertEquals(emptyList(), fake.funded)
        assertEquals(listOf(WithdrawalSellState.Finalized), assertNotNull(stored().attempt).sells.map { it.state })

        // The proof is what lets it through: the same balances, with GetSwap answering for exactly this sale.
        swap.view = final
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 3))
        assertEquals(1, fake.sells.size)
        assertEquals(1, fake.withdrawals.size)
    }

    // endregion

    // region what waiting can't fix

    @Test
    fun `balance_wait_unfixable_shortage_no_wait`() = runTest {
        val authorization = reviewOneSell()
        // The wallet is behind, and the fee changed too: no amount of waiting makes up for the fee.
        fake.vaultLagAfterSale = Int.MAX_VALUE
        fake.onSell = { fake.fee = 600_000 }

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        assertIs<WithdrawalError.FeeChanged>(failed.cause)
        assertNeverWaited()
        assertEquals(1, fake.sells.size)
        assertEquals(emptyList(), fake.withdrawals)
    }

    @Test
    fun `balance_wait_unfixable_rate_change_no_wait`() = runTest {
        val authorization = reviewOneSell()
        fake.vaultLagAfterSale = Int.MAX_VALUE
        fake.onSell = { fake.verifiedRate = Rate(1.01, CurrencyCode.USD) }

        assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        assertNeverWaited()
        assertEquals(1, fake.sells.size)
        assertEquals(emptyList(), fake.withdrawals)
    }

    @Test
    fun `balance_wait_unfixable_fee_above_balance_no_wait`() = runTest {
        val authorization = reviewOneSell()
        // The fee now exceeds everything held, so the plan is under it before the Dollars are even compared.
        fake.vaultLagAfterSale = Int.MAX_VALUE
        fake.onSell = { fake.fee = 100_000_000 }

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        assertEquals(true, failed.balanceAtOrBelowFee)
        assertNeverWaited()
        assertEquals(emptyList(), fake.withdrawals)
    }

    @Test
    fun `balance_wait_unfixable_rate_collapse_no_wait`() = runTest {
        val authorization = reviewOneSell()
        // At this rate every balance is under half a minor unit, so the plan is empty for a different reason.
        fake.vaultLagAfterSale = Int.MAX_VALUE
        fake.onSell = { fake.verifiedRate = Rate(0.001, CurrencyCode.USD) }

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        assertEquals(true, failed.balanceAtOrBelowFee)
        assertNeverWaited()
        assertEquals(emptyList(), fake.withdrawals)
    }

    @Test
    fun `balance_wait_not_before_any_sale`() = runTest {
        // Short before anything was sold: a shortage the sale hasn't touched ends at once, as before.
        val authorization = reviewOneSell()
        fake.serverDollars = 500_000

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        assertIs<WithdrawalError.DollarsShort>(failed.cause)
        assertEquals(0, failed.completedSells)
        assertNeverWaited()
        assertEquals(emptyList(), fake.sells)
    }

    // endregion

    private companion object {
        const val SWIPE = 1_700_000_000_000L
    }
}
