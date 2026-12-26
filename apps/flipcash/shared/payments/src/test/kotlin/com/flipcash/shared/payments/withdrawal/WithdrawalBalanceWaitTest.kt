package com.flipcash.shared.payments.withdrawal

import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Await
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Submit
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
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
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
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

    /** Wall-clock time, moved by the tests of how long a released sale holds a review back. */
    private var nowMillis = SWIPE
    private val clock = WithdrawalClock { nowMillis }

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
        file = { File(dir, "attempts.preferences_pb") },
    )

    private fun newExecutor() = WithdrawalExecutor(session, store, trust = { true }, pause = pausing, clock = clock)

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

    private suspend fun card() = WithdrawalAuthorizer(fake, store, clock).review(owner, fake.verifiedRate!!.currency)

    private suspend fun review(amount: Long) =
        WithdrawalAuthorizer(fake, store, clock)
            .authorize(owner, card().getOrThrow(), amount, destination, destinationOwner)
            .getOrThrow()

    private suspend fun authorize(amount: Long) =
        WithdrawalAuthorizer(fake, store, clock)
            .authorize(owner, card().getOrThrow(), amount, destination, destinationOwner)

    private suspend fun submit(authorization: WithdrawalAuthorization, at: Long = SWIPE) =
        executor.submit(authorization, owner, at)

    private suspend fun stored() = assertIs<StoredWithdrawal.Available>(store.read(account))

    /** $1 in Dollars and $9 of moony: $5 sells $4 of moony. */
    private suspend fun reviewOneSell(): WithdrawalAuthorization {
        fake.serverDollars = 1_000_000
        heldMoonyBeforeSale = fake.hold(moony, 9_000_000)
        return review(5_000_000).also { assertEquals(1, it.sells.size) }
    }

    /** The moony quarks the server held before [reviewOneSell]'s sale. */
    private var heldMoonyBeforeSale = 0L

    /** $2 in Dollars, $3 of moony and $10 of bits: $8 needs two sales. */
    private suspend fun reviewTwoSells(): WithdrawalAuthorization {
        fake.serverDollars = 2_000_000
        fake.hold(moony, 3_000_000)
        fake.hold(bits, 10_000_000)
        return review(8_000_000).also { assertEquals(2, it.sells.size) }
    }

    private fun assertNeverWaited() = assertEquals(emptyList(), pauses)

    /** The reads of a swap since the last sale was made, the one that proved it included. */
    private fun FakeWithdrawalTransport.swapReadsAfterTheSale() =
        events.drop(events.lastIndexOf("sell")).count { it == "swap" }

    /** The reads of the vaults since the last sale was made, the one that proved it included. */
    private fun FakeWithdrawalTransport.vaultReadsAfterTheSale() =
        events.drop(events.lastIndexOf("sell")).count { it == "vaults" }

    // region the wait

    @Test
    fun `balance_wait_short_then_covered_one_send`() = runTest {
        val authorization = reviewOneSell()
        // Reads after the proof, as in the vector: the proving read is the first and is short, the next is short,
        // the third shows the Dollars.
        fake.vaultLagAfterSale = 2

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertEquals(List(2) { 1.seconds }, pauses)
        assertEquals(1, fake.sells.size)
        assertEquals(1, fake.withdrawals.size)
        assertEquals(5_000_000, fake.withdrawals.single().grossUsdMicros)
        assertNull(stored().attempt)
        // A send used what the sale paid; nothing of it is held back from a later review.
        assertNull(stored().results.single().heldSales)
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
        // The proving read is the first and 20 more follow: 21 in all, each one after a read of the sale's swap.
        assertEquals(21, fake.vaultReadsAfterTheSale())
        assertEquals(21, fake.swapReadsAfterTheSale())
        assertEquals(1, fake.sells.size)
        assertEquals(emptyList(), fake.withdrawals)
        assertNull(stored().attempt)
        // Asking again ends the same way at once, without selling or waiting more.
        assertIs<WithdrawalOutcome.Failed>(submit(authorization, SWIPE + 1))
        assertEquals(20, pauses.size)
        assertEquals(1, fake.sells.size)
    }

    @Test
    fun `balance_wait_short_throughout_later_swipe_over_delivered_balances_sells_nothing`() = runTest {
        val authorization = reviewOneSell()
        fake.vaultLagAfterSale = Int.MAX_VALUE
        assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        // The vaults caught up. A swipe reviewed over the delivered balances has nothing left to sell, and sends
        // once. The vector's "reads the kept sale" has no literal form here: the failed swipe cleared its attempt,
        // so the new one is a fresh withdrawal of what is now held.
        fake.settleVaults()
        val later = review(5_000_000)
        assertEquals(emptyList(), later.sells)
        assertIs<WithdrawalOutcome.Sent>(submit(later, SWIPE + 2))

        assertEquals(1, fake.sells.size)
        assertEquals(1, fake.withdrawals.size)
        assertEquals(5_000_000, fake.withdrawals.single().grossUsdMicros)
    }

    @Test
    fun `balance_wait_two_sales`() = runTest {
        val authorization = reviewTwoSells()
        // As in the vector: the proving read and the next are short, the third shows both sales' Dollars.
        fake.vaultLagAfterSale = 2

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertEquals(List(2) { 1.seconds }, pauses)
        assertEquals(2, fake.sells.size)
        assertEquals(1, fake.withdrawals.size)
        assertEquals(8_000_000, fake.withdrawals.single().grossUsdMicros)
        // After the second sale: the proving read, then two re-reads that each repeat the proof of both sales first.
        val afterLastSale = fake.events.drop(fake.events.lastIndexOf("sell"))
        val firstRead = afterLastSale.indexOf("vaults")
        val reRead = afterLastSale.drop(firstRead + 1)
        assertEquals(listOf("swap", "swap"), reRead.takeWhile { it != "vaults" }.filter { it == "swap" })
        assertEquals(2, reRead.count { it == "vaults" })
        assertEquals(4, reRead.count { it == "swap" })
    }

    @Test
    fun `balance_wait_all_sold_zero_dollars_covered`() = runTest {
        // Nothing left but what the sale brings in, so a vault that is behind shows no money at all and the
        // plan is at or below the fee before it is short of Dollars.
        fake.hold(moony, 5_000_000)
        val authorization = review(card().getOrThrow().ceilingMicros())
        assertEquals(1, authorization.sells.size)
        fake.vaultLagAfterSale = 2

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
        // A vault that is behind doesn't show the balance is at or below the fee, so the failure doesn't say so.
        assertEquals(false, failed.balanceAtOrBelowFee)
        assertEquals(1, fake.sells.size)
        assertEquals(emptyList(), fake.withdrawals)
    }

    @Test
    fun `covered_no_wait`() = runTest {
        val authorization = reviewOneSell()

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertNeverWaited()
        assertEquals(1, fake.withdrawals.size)
    }

    // endregion

    // region what the wait does and doesn't cover

    @Test
    fun `an unpriced balance next to a shortage a wait can fix still waits`() = runTest {
        fake.hold(moony, 5_000_000)
        val authorization = review(card().getOrThrow().ceilingMicros())
        fake.vaultLagAfterSale = Int.MAX_VALUE
        // A token nobody can price turns up after the sale. It may be worth more than the fee, but the vault that
        // is behind explains the shortage just as well, so the wait isn't skipped.
        val junk = Mint(List(32) { 5 })
        fake.onSell = {
            fake.pools[junk] = FakeWithdrawalTransport.Pool(junk, 1_000L, 0)
            fake.serverTokens[junk] = 10_000L
            fake.priceSellErrors[junk] = ComputeVerifiedFiatError.StaleRate()
        }

        assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        assertEquals(List(20) { 1.seconds }, pauses)
        assertEquals(emptyList(), fake.withdrawals)
    }

    @Test
    fun `nothing sold and a plan at or below the fee with the fee and rate unchanged does not wait`() = runTest {
        val authorization = reviewOneSell()
        // Everything held is now worth less than the fee, before any sale: no sale is behind a balance to wait for.
        fake.serverDollars = 0
        fake.hold(moony, 50_000)

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        assertEquals(0, failed.completedSells)
        assertEquals(true, failed.balanceAtOrBelowFee)
        assertNeverWaited()
        assertEquals(emptyList(), fake.sells)
        assertEquals(emptyList(), fake.withdrawals)
    }

    @Test
    fun `a withdrawal with no Dollars row reads the Dollars its sale paid, and sends`() = runTest {
        // The path after every sale is final, with the Dollars measured before it stored and no Dollars row planned
        // (heldDollars). A JVM test can't show the API 29 crash it once had; WithdrawalApiLevelTest does.
        fake.serverDollars = 0
        fake.hold(moony, 9_000_000)
        val authorization = review(5_000_000)
        assertEquals(1, authorization.sells.size)

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertEquals(1, fake.sells.size)
        assertEquals(1, fake.withdrawals.size)
    }

    @Test
    fun `the production pause really waits 20 seconds in virtual time`() = runTest {
        val authorization = reviewOneSell()
        fake.vaultLagAfterSale = Int.MAX_VALUE
        val real = WithdrawalExecutor(session, store, trust = { true }, pause = DelayingWithdrawalPause())

        val started = currentTime
        assertIs<WithdrawalOutcome.Failed>(real.submit(authorization, owner, SWIPE))

        assertEquals(20_000L, currentTime - started)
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

        // On the way back the vaults are behind the sale. Funding a swap that already exists doesn't spend the 20 s
        // wait: it stops pending at once, and the next swipe funds it once the vaults catch up.
        fake.staleVaults(usdMicros = 1_000_000, reads = 2)
        assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1))
        assertNeverWaited()
        assertEquals(emptyList(), fake.funded)

        fake.settleVaults()
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 2))

        assertNeverWaited()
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
    fun `balance_wait_rise_without_proof_never_funds_unproven_sale`() = runTest {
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

    @Test
    fun `balance_wait_rise_without_proof_never_funds`() = runTest {
        val authorization = reviewOneSell()
        // The proving read is short and the next shows Dollars that cover the send, as in the vector.
        fake.vaultLagAfterSale = 1
        // But on that second read the sale can no longer be read back as final under its terms.
        val swapViews = mutableListOf<SwapView>()
        onPause = {
            val swap = fake.swaps.getValue(fake.sells.single().swapId)
            swapViews += swap.view
            swap.view = swap.view.copy(state = SwapState.SUBMITTING)
        }

        val pending = assertIs<WithdrawalOutcome.Pending>(submit(authorization))

        assertIs<WithdrawalError.ProceedsUnproven>(pending.cause)
        // One wait, then a re-read that stopped at the proof: the covered balance was never read, let alone used.
        assertEquals(List(1) { 1.seconds }, pauses)
        assertEquals(1, fake.vaultReadsAfterTheSale())
        assertEquals(emptyList(), fake.withdrawals)
        assertEquals(emptyList(), fake.funded)
        assertEquals(1, fake.sells.size)
        // The sale is kept, not given up on and not sold again. Vector: failed after the delivery checks, which
        // Android has no loop for: it holds, and the next swipe reads the sale again.
        assertEquals(listOf(WithdrawalSellState.Proven), assertNotNull(stored().attempt).sells.map { it.state })

        fake.swaps.getValue(fake.sells.single().swapId).view = swapViews.single()
        onPause = {}
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))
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

        // Dollars are measured before the first sale, and with the sale's net they are far below the estimate.
        assertIs<WithdrawalError.QuoteDropped>(failed.cause)
        assertEquals(0, failed.completedSells)
        assertNeverWaited()
        assertEquals(emptyList(), fake.sells)
    }

    // endregion

    // region sales a withdrawal let go of

    /**
     * $1 in Dollars and $9 of moony, $5 asked for: one $4 sale. The vaults and the account list both show the
     * Dollars from before it for good, as they do when the server is slow to credit, so the wait runs out.
     */
    private suspend fun endedAfterTheSaleWithDollarsMissing(): WithdrawalOutcome.Failed {
        val authorization = reviewOneSell()
        fake.vaultLagAfterSale = Int.MAX_VALUE
        fake.lagAfterSale = Int.MAX_VALUE
        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))
        assertEquals(1, failed.completedSells)
        assertNull(stored().attempt)
        assertEquals(1, fake.sells.size)
        return failed
    }

    @Test
    fun `a new review over balances that still show the Dollars from before a released sale sells nothing`() = runTest {
        endedAfterTheSaleWithDollarsMissing()

        // The account list still shows $1 in Dollars next to the moony left: planned as is, it sells $4 of it again.
        val again = authorize(5_000_000)

        assertEquals(WithdrawalError.CreditLag().message, again.exceptionOrNull()?.message)
        assertIs<WithdrawalError.CreditLag>(again.exceptionOrNull())
        assertEquals(1, fake.sells.size)
    }

    @Test
    fun `the hold on a review survives the process`() = runTest {
        endedAfterTheSaleWithDollarsMissing()

        recreateProcess()

        assertIs<WithdrawalError.CreditLag>(authorize(5_000_000).exceptionOrNull())
        assertEquals(1, fake.sells.size)
    }

    @Test
    fun `the hold clears once the Dollars the sale paid are shown`() = runTest {
        endedAfterTheSaleWithDollarsMissing()
        assertIs<WithdrawalError.CreditLag>(authorize(5_000_000).exceptionOrNull())

        fake.lag = 0
        fake.settleVaults()
        val authorization = authorize(5_000_000).getOrThrow()

        // $5 is there now: nothing to sell, and one send.
        assertEquals(emptyList(), authorization.sells)
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))
        assertEquals(1, fake.sells.size)
    }

    @Test
    fun `the hold ends after a minute whatever the balances show`() = runTest {
        endedAfterTheSaleWithDollarsMissing()

        nowMillis += WithdrawalCreditLag.WINDOW_MS - 1
        assertIs<WithdrawalError.CreditLag>(authorize(5_000_000).exceptionOrNull())

        nowMillis += 1
        assertEquals(1, authorize(5_000_000).getOrThrow().sells.size)
    }

    @Test
    fun `a clock that steps back a few milliseconds after the result was kept does not drop the hold`() = runTest {
        endedAfterTheSaleWithDollarsMissing()

        nowMillis -= 5
        assertIs<WithdrawalError.CreditLag>(authorize(5_000_000).exceptionOrNull())
        assertEquals(1, fake.sells.size)
    }

    @Test
    fun `a clock that steps back 59 seconds keeps the hold, and up to the minute itself`() = runTest {
        endedAfterTheSaleWithDollarsMissing()

        nowMillis -= 59_000
        assertIs<WithdrawalError.CreditLag>(authorize(5_000_000).exceptionOrNull())

        nowMillis -= 1_000 // exactly a minute behind the write: still inside the window
        assertIs<WithdrawalError.CreditLag>(authorize(5_000_000).exceptionOrNull())
        assertEquals(1, fake.sells.size)
    }

    @Test
    fun `a clock that steps back more than a minute is taken as the account's, as on iOS`() = runTest {
        endedAfterTheSaleWithDollarsMissing()

        nowMillis -= WithdrawalCreditLag.WINDOW_MS + 1
        assertEquals(1, authorize(5_000_000).getOrThrow().sells.size)
    }

    @Test
    fun `a clock a minute or more ahead of the write ends the hold`() = runTest {
        endedAfterTheSaleWithDollarsMissing()

        nowMillis += WithdrawalCreditLag.WINDOW_MS + 60_000
        assertEquals(1, authorize(5_000_000).getOrThrow().sells.size)
    }

    @Test
    fun `a review over Dollars that have moved is not held back, even when it still sells`() = runTest {
        endedAfterTheSaleWithDollarsMissing()

        // The list catches up: $5 in Dollars is not the $1 the sale was made over, so it is taken as current,
        // and $8 asked for still needs $3 more from the moony left.
        fake.lag = 0
        val authorization = authorize(8_000_000).getOrThrow()

        assertEquals(1, authorization.sells.size)
    }

    @Test
    fun `a sale read back final leaves a credit-lag record, in the store and not in the result`() = runTest {
        endedAfterTheSaleWithDollarsMissing()

        val sale = stored().lagSales.single()
        assertEquals(SWIPE, sale.finalizedAtMs)
        assertEquals(1_000_000L, sale.dollarsBefore)
        assertEquals(false, sale.proven)
        assertEquals(false, sale.void)
        assertNotNull(sale.expectedDelivered)
        // This build stops writing the installed build's held row, or the sale would be counted twice.
        assertNull(stored().results.single().heldSales)
    }

    @Test
    fun `a sale a send settled is not recorded again when the withdrawal ends`() = runTest {
        val authorization = reviewOneSell()

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        // The send's write dropped the sale's record: its Dollars were funded. Ending must not write it back, or
        // the next review that sells would be held a minute for a sale already paid.
        assertEquals(emptyList(), stored().lagSales)
        assertEquals(1, fake.sells.size)
    }

    @Test
    fun `a review after a withdrawal that sent is not held for the sale it sent with`() = runTest {
        assertIs<WithdrawalOutcome.Sent>(submit(reviewOneSell()))

        // More moony to sell, Dollars at the balance the first review saw: it would be held if the record came back.
        fake.serverDollars = 1_000_000
        fake.hold(moony, 9_000_000)

        assertEquals(1, authorize(5_000_000).getOrThrow().sells.size)
    }

    @Test
    fun `a sale is still recorded when the withdrawal ends without a send`() = runTest {
        val authorization = reviewOneSell()
        // The Dollars are shown, so the sale proves final and the send is written down and gets as far as
        // dispatch; the fee is gone by then, so it never goes out and the withdrawal ends without a send.
        fake.onDispatch = { if (fake.sells.isNotEmpty()) fake.fee = null }

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        assertEquals(1, failed.completedSells)
        assertEquals(emptyList(), fake.withdrawals)
        assertEquals(1, stored().lagSales.size)
    }

    @Test
    fun `a deposit smaller than what the sale is owed does not end the hold, and neither does the sold token showing less`() = runTest {
        endedAfterTheSaleWithDollarsMissing()
        // A $2 deposit shows, but the sale's credit doesn't: $3 is short of the $1 plus the sale's proceeds.
        fake.shownDollars = 3_000_000
        fake.serverTokens[moony] = heldMoonyBeforeSale

        val held = authorize(5_000_000)

        assertIs<WithdrawalError.CreditLag>(held.exceptionOrNull())
        assertEquals(1, fake.sells.size)

        // The sold token showing less says nothing about the Dollars: it is the Dollars the hold waits for.
        fake.serverTokens[moony] = heldMoonyBeforeSale - 1
        assertIs<WithdrawalError.CreditLag>(authorize(5_000_000).exceptionOrNull())

        // The hold survives the process.
        recreateProcess()
        assertIs<WithdrawalError.CreditLag>(authorize(5_000_000).exceptionOrNull())
        assertEquals(1, fake.sells.size)
    }

    @Test
    fun `the hold on a deposit that hides the missing credit ends after a minute too`() = runTest {
        endedAfterTheSaleWithDollarsMissing()
        fake.shownDollars = 3_000_000

        nowMillis += WithdrawalCreditLag.WINDOW_MS - 1
        assertIs<WithdrawalError.CreditLag>(authorize(5_000_000).exceptionOrNull())

        nowMillis += 1
        assertEquals(1, authorize(5_000_000).getOrThrow().sells.size)
    }

    @Test
    fun `a sale is recorded when it is read back final, so a process that dies in the wait still leaves its hold`() = runTest {
        val authorization = reviewOneSell()
        fake.vaultLagAfterSale = Int.MAX_VALUE
        fake.lagAfterSale = Int.MAX_VALUE
        val waiting = CompletableDeferred<Unit>()
        onPause = {
            waiting.complete(Unit)
            awaitCancellation()
        }
        val run = launch { submit(authorization) }
        waiting.await()

        // Nothing has ended the swipe: no result, no finish. The record was written with the Finalized mark.
        assertEquals(emptyList(), stored().results)
        assertEquals(listOf(WithdrawalSellState.Proven), assertNotNull(stored().attempt).sells.map { it.state })
        assertEquals(1, stored().lagSales.size)
        run.cancelAndJoin()
    }

    @Test
    fun `a sale that only a read-only reconcile finds final still leaves its hold`() = runTest {
        fake.sellScripts += Submit.Accept(Await.Hang)
        val authorization = reviewOneSell()
        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        val sale = assertNotNull(stored().attempt).sells.single()
        assertEquals(WithdrawalSellState.Dispatched, sale.state)
        assertEquals(emptyList(), stored().lagSales)

        // The app was closed with the sale in flight. It finished on the server, but its Dollars are not shown.
        recreateProcess()
        fake.finalize(sale.swapId)
        fake.vaultLagAfterSale = Int.MAX_VALUE
        fake.lagAfterSale = Int.MAX_VALUE
        fake.lag = Int.MAX_VALUE
        assertIs<WithdrawalOutcome.Failed>(executor.reconcile(owner))
        assertEquals(1, stored().lagSales.size)

        assertIs<WithdrawalError.CreditLag>(authorize(5_000_000).exceptionOrNull())
        assertEquals(1, fake.sells.size)
    }

    @Test
    fun `a review that sells nothing is not held back`() = runTest {
        endedAfterTheSaleWithDollarsMissing()

        // $1 is all that is shown and it covers $1: no sale to repeat.
        assertEquals(emptyList(), authorize(1_000_000).getOrThrow().sells)
    }

    @Test
    fun `a read that fails in the wait, then a new swipe on balances that haven't caught up, sells nothing again`() = runTest {
        val authorization = reviewOneSell()
        fake.vaultLagAfterSale = Int.MAX_VALUE
        fake.lagAfterSale = Int.MAX_VALUE
        onPause = { if (it == 3) fake.vaultError = IOException("offline") }

        val pending = assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        assertNotNull(pending.cause)
        assertEquals(1, fake.sells.size)
        // Still the one attempt, with its proven sale.
        assertEquals(listOf(WithdrawalSellState.Proven), assertNotNull(stored().attempt).sells.map { it.state })

        // The read comes back, still short. The swipe that follows ends the earlier withdrawal first.
        fake.vaultError = null
        onPause = {}
        val failed = assertIs<WithdrawalOutcome.Failed>(executor.reconcile(owner))
        assertEquals(1, failed.completedSells)
        assertNull(stored().attempt)

        assertIs<WithdrawalError.CreditLag>(authorize(5_000_000).exceptionOrNull())
        assertEquals(1, fake.sells.size)
        assertEquals(emptyList(), fake.withdrawals)
    }

    @Test
    fun `killed in the wait, status and reconcile draw no outcome while it runs, and a new swipe afterwards sells nothing again`() = runTest {
        val authorization = reviewOneSell()
        fake.vaultLagAfterSale = Int.MAX_VALUE
        fake.lagAfterSale = Int.MAX_VALUE
        val waiting = CompletableDeferred<Unit>()
        onPause = {
            waiting.complete(Unit)
            awaitCancellation()
        }
        val run = launch { submit(authorization) }
        waiting.await()

        // The app's path to a new swipe asks first. The wait is still running: it is the one that ends it.
        assertIs<WithdrawalOutcome.Pending>(executor.status(owner, authorization.id))
        assertIs<WithdrawalOutcome.Pending>(executor.reconcile(owner))
        assertNotNull(stored().attempt)
        assertEquals(emptyList(), stored().results)

        run.cancelAndJoin()
        recreateProcess()
        onPause = {}
        pauses.clear()

        // Process death left the attempt behind. Reconciling only reads, can't wait, and so lets the sale go.
        assertEquals(1, assertIs<WithdrawalOutcome.Failed>(executor.reconcile(owner)).completedSells)
        assertNull(stored().attempt)

        // The balances are as stale as before.
        assertIs<WithdrawalError.CreditLag>(authorize(5_000_000).exceptionOrNull())
        assertEquals(1, fake.sells.size)
        assertEquals(emptyList(), fake.withdrawals)
    }

    // endregion

    // region a lookup that fails in the wait, after the sale was proven final

    /**
     * [reviewOneSell]'s sale is proven and the balances stay short, so the wait starts. The second re-read's [lookup]
     * (the pending-swaps list or the account list) then fails, and the withdrawal lets the sale go with what it held.
     * Nothing is sent and no second sale starts.
     */
    private suspend fun lookupFailsInTheWait(fail: () -> Unit, lookup: String): WithdrawalOutcome.Failed {
        val authorization = reviewOneSell()
        fake.vaultLagAfterSale = Int.MAX_VALUE
        fake.lagAfterSale = Int.MAX_VALUE
        onPause = { if (it == 2) fail() }

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        assertEquals(1, failed.completedSells)
        assertNotNull(failed.cause)
        // The wait ran two intervals, and the read that followed the second one is the lookup that failed.
        assertEquals(List(2) { 1.seconds }, pauses)
        assertEquals(lookup, fake.events.last())
        assertEquals(1, fake.events.count { it == "sell" })
        assertEquals(1, fake.sells.size)
        assertEquals(emptyList(), fake.withdrawals)
        assertEquals(0, fake.events.count { it == "withdraw" })
        assertNull(stored().attempt)

        assertEquals(WithdrawalFailure.PreSend, stored().results.single().failure)
        val sale = stored().lagSales.single()
        assertEquals(SWIPE, sale.finalizedAtMs)
        assertEquals(1_000_000L, sale.dollarsBefore)
        return failed
    }

    private fun failPendingSwaps() {
        fake.pendingLookupError = IOException("offline")
    }

    private fun failHoldings() {
        fake.refreshSucceeds = false
    }

    private fun recoverLookups() {
        fake.pendingLookupError = null
        fake.refreshSucceeds = true
    }

    @Test
    fun `a pending swaps lookup that fails in the wait lets the proven sale go with its hold, and the next review sells nothing`() = runTest {
        lookupFailsInTheWait(::failPendingSwaps, lookup = "pending")
        recoverLookups()

        // The lookups work again but the Dollars the sale paid are not shown yet.
        val again = authorize(5_000_000)

        assertEquals(WithdrawalError.CreditLag().message, again.exceptionOrNull()?.message)
        assertIs<WithdrawalError.CreditLag>(again.exceptionOrNull())
        assertEquals(1, fake.sells.size)
    }

    @Test
    fun `a holdings lookup that fails in the wait lets the proven sale go with its hold, and the next review sells nothing`() = runTest {
        val failed = lookupFailsInTheWait(::failHoldings, lookup = "refresh")
        assertIs<WithdrawalError.BalancesUnavailable>(failed.cause)
        recoverLookups()

        val again = authorize(5_000_000)

        assertEquals(WithdrawalError.CreditLag().message, again.exceptionOrNull()?.message)
        assertIs<WithdrawalError.CreditLag>(again.exceptionOrNull())
        assertEquals(1, fake.sells.size)
    }

    private suspend fun holdEnds(fail: () -> Unit, lookup: String) {
        lookupFailsInTheWait(fail, lookup)
        recoverLookups()

        nowMillis += WithdrawalCreditLag.WINDOW_MS - 1
        assertIs<WithdrawalError.CreditLag>(authorize(5_000_000).exceptionOrNull())

        // The minute is up with the balances still short: allowed again, and it plans the $4 sale a second time.
        nowMillis += 1
        assertEquals(1, authorize(5_000_000).getOrThrow().sells.size)

        // Inside the minute again, the list catching up ends it too: $5 is there, so there is nothing to sell.
        nowMillis = SWIPE
        assertIs<WithdrawalError.CreditLag>(authorize(5_000_000).exceptionOrNull())
        fake.lag = 0
        fake.settleVaults()
        assertEquals(emptyList(), authorize(5_000_000).getOrThrow().sells)
        assertEquals(1, fake.sells.size)
    }

    @Test
    fun `the hold left by a pending swaps lookup that failed in the wait ends after a minute, or once the Dollars are shown`() =
        runTest { holdEnds(::failPendingSwaps, lookup = "pending") }

    @Test
    fun `the hold left by a holdings lookup that failed in the wait ends after a minute, or once the Dollars are shown`() =
        runTest { holdEnds(::failHoldings, lookup = "refresh") }

    /**
     * The second sale's Dollars never show, but the first sale's do. The sale record keeps the balance each sale
     * was made over, so the hold has the Dollars the account list shows now (the first sale's credit alone) to
     * compare with, and a review that sells again is held back. A hold that kept only the balance from before
     * both sales would let it through.
     */
    @Test
    fun `a review over the first sale's Dollars alone is held back after a released second sale`() = runTest {
        val authorization = reviewTwoSells()
        val before = fake.serverDollars
        fake.onSell = {
            // The Dollars of the sale that just ran: shown at once for the first, never for the second.
            val lag = if (fake.sells.size == 1) 0 else Int.MAX_VALUE
            fake.vaultLagAfterSale = lag
            fake.lagAfterSale = lag
        }

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        assertEquals(2, failed.completedSells)
        assertEquals(2, fake.sells.size)
        // Every sale of a swipe is stamped with the Dollars the swipe was planned over.
        assertEquals(listOf(before, before), stored().lagSales.map { it.dollarsBefore })

        // The list shows the first sale's credit and not the second's: $8 asked for would sell again.
        val again = authorize(8_000_000)

        assertEquals(WithdrawalError.CreditLag().message, again.exceptionOrNull()?.message)
        assertIs<WithdrawalError.CreditLag>(again.exceptionOrNull())
        assertEquals(2, fake.sells.size)
    }

    // region a send marks the sales it was funded after

    private suspend fun sendWithEarlierSale(expected: Long): List<WithdrawalLagSale> {
        // A sale from a swipe 10 s ago, over $9: it was owed `expected` on top of that.
        val earlier = WithdrawalLagSale("earlier", SWIPE - 10_000, 9_000_000, expected)
        assertTrue(store.replaceLag(account, emptyList(), listOf(earlier)))
        fake.serverDollars = 10_000_000
        val authorization = review(5_000_000)
        assertEquals(emptyList(), authorization.sells)

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))
        assertEquals(1, fake.withdrawals.size)
        return stored().lagSales
    }

    @Test
    fun `a send funded with the Dollars an earlier sale was owed proves it, and the record goes`() = runTest {
        assertEquals(emptyList(), sendWithEarlierSale(expected = 1_000_000))
    }

    @Test
    fun `a send funded with less than an earlier sale was owed voids it, so it holds by time alone`() = runTest {
        val left = sendWithEarlierSale(expected = 1_000_001)

        assertEquals(listOf(true), left.map { it.void })
        assertEquals(listOf("earlier"), left.map { it.id })
    }

    // endregion

    private companion object {
        const val SWIPE = 1_700_000_000_000L
    }
}
