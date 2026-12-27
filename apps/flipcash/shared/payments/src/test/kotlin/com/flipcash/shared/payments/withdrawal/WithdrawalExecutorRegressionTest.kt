package com.flipcash.shared.payments.withdrawal

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Await
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Submit
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.SwapError
import com.getcode.opencode.model.financial.usdf
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import kotlin.test.fail

/**
 * The red-team probes on 78c46c83e2, one region each. They run the real authorizer and executor over the
 * file-backed store the app uses, so a new process reads back exactly what the last one wrote.
 */
class WithdrawalExecutorRegressionTest {

    private val accountKey = PublicKey(List(32) { 1 })
    private val account = accountKey.base58()
    private val otherAccount = PublicKey(List(32) { 2 }).base58()
    private val owner = mockk<AccountCluster>(relaxed = true) {
        every { authorityPublicKey } returns accountKey
    }
    private val moony = Mint(List(32) { 7 })
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })
    private val elsewhere = PublicKey(List(32) { 30 })

    private val dir: File = createTempDirectory("withdrawal-probes").toFile()
    private val transport = FakeWithdrawalTransport(account)
    private var process: Job = SupervisorJob()
    /** Moved on by a test that models a later swipe, so a sale released earlier no longer holds a review back. */
    private var nowMillis = 1_000_000L
    private val clock = WithdrawalClock { nowMillis }

    private var store = openStore()
    private var executor = newExecutor()

    private fun openStore() = HookedStore(
        DataStoreWithdrawalStore(
            PreferenceDataStoreFactory.create(
                scope = CoroutineScope(Dispatchers.IO + process),
                produceFile = { File(dir, "attempts.preferences_pb") },
            ),
            file = { File(dir, "attempts.preferences_pb") },
        ),
    )

    private fun newExecutor() = WithdrawalExecutor(transport, store, clock = clock)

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

    /** The real file, with a hook on each side of a write of the attempt. */
    private class HookedStore(private val file: WithdrawalStore) : WithdrawalStore by file {
        var before: suspend (WithdrawalAttempt) -> Unit = {}
        var after: suspend (WithdrawalAttempt) -> Unit = {}

        override suspend fun replace(
            account: String,
            expected: WithdrawalAttempt?,
            next: WithdrawalAttempt,
            lag: (List<WithdrawalLagSale>) -> List<WithdrawalLagSale>,
        ): Boolean {
            before(next)
            return file.replace(account, expected, next, lag).also { after(next) }
        }
    }

    private suspend fun stored() = assertIs<StoredWithdrawal.Available>(store.read(account))

    private suspend fun card() = WithdrawalAuthorizer(transport, store, clock).review(owner, transport.verifiedRate!!.currency)

    private suspend fun authorize(card: WithdrawalFundingInputs, amount: Long) =
        WithdrawalAuthorizer(transport, store, clock).authorize(owner, card, amount, destination, destinationOwner)

    private suspend fun review(amount: Long) = authorize(card().getOrThrow(), amount).getOrThrow()

    private suspend fun submit(authorization: WithdrawalAuthorization, at: Long = SWIPE) =
        executor.submit(authorization, owner, at)

    private suspend fun acknowledge(id: String, at: Long = SWIPE) = executor.acknowledge(owner, id, at) {}

    /** $1 in Dollars and $9 of moony: $5 sells $4 of moony. */
    private suspend fun reviewOneSell(): WithdrawalAuthorization {
        transport.serverDollars = 1_000_000
        transport.hold(moony, 9_000_000)
        return review(5_000_000).also { assertEquals(1, it.sells.size) }
    }

    private suspend fun reviewDollarsOnly(): WithdrawalAuthorization {
        transport.serverDollars = 10_000_000
        return review(5_000_000)
    }

    private fun assertNothingStarted() {
        assertEquals(emptyList(), transport.sells)
        assertEquals(emptyList(), transport.withdrawals)
        assertEquals(emptyList(), transport.funded)
    }

    // region 1: an authorization is sent once

    @Test
    fun `it stays sent after twenty more withdrawals and a new process`() = runTest {
        transport.serverDollars = 25_000_000
        val a = review(5_000_000)
        assertIs<WithdrawalOutcome.Sent>(submit(a, SWIPE))
        repeat(20) { index ->
            val at = SWIPE + 1 + index
            val next = review(1_000_000)
            assertIs<WithdrawalOutcome.Sent>(submit(next, at))
            acknowledge(next.id, at)
            executor.seen(owner, next.id, at)
        }
        assertEquals(0, transport.serverDollars)
        // Enough to pay for A again, so only the record stops it.
        transport.serverDollars = 25_000_000

        recreateProcess()
        for (at in listOf(SWIPE + 100, SWIPE + 101)) {
            val again = assertIs<WithdrawalOutcome.Sent>(submit(a, at))
            assertEquals(a.id, again.receipt.authorizationId)
        }

        assertEquals(21, transport.withdrawals.size)
        assertEquals(25_000_000, transport.serverDollars)
        assertEquals(21, stored().results.size)
    }

    // endregion

    // region 2: balances come from the server now, and a sale's Dollars have to be proven

    private suspend fun leaveSaleUnproven(): WithdrawalAuthorization {
        val authorization = reviewOneSell()
        blockVaultsAfterSale()
        assertIs<WithdrawalTransportError.UnusableAccounts>(
            assertIs<WithdrawalOutcome.Pending>(submit(authorization)).cause,
        )
        return authorization
    }

    private fun blockVaultsAfterSale() {
        transport.onSell = { transport.vaultError = WithdrawalTransportError.UnusableAccounts("scripted") }
    }

    private fun unblockVaults() {
        transport.onSell = {}
        transport.vaultError = null
    }

    @Test
    fun `a proven sale whose Dollars were spent elsewhere ends as a partial conversion`() = runTest {
        val authorization = leaveSaleUnproven()
        transport.serverDollars -= 500_000
        unblockVaults()

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        assertIs<WithdrawalError.DollarsShort>(failed.cause)
        assertEquals(WithdrawalScreen.PartialConversion, failed.screen)
        assertEquals(1, failed.completedSells)
        recreateProcess()
        repeat(2) { assertIs<WithdrawalOutcome.Failed>(submit(authorization, SWIPE + 1 + it)) }
        assertEquals(1, transport.sells.size)
        assertEquals(emptyList(), transport.withdrawals)
        assertNull(stored().attempt)
    }

    // endregion

    // region 4: a swap counts only if it is the one that was signed

    /** What a server record can get wrong, each on its own. */
    private val tampered: Map<String, (SwapView) -> SwapView> = mapOf(
        "one quark moved into the fee" to { it.copy(swapQuarks = it.swapQuarks - 1, feeQuarks = it.feeQuarks + 1) },
        "quarks" to { it.copy(swapQuarks = it.swapQuarks - 1) },
        "fee" to { it.copy(feeQuarks = it.feeQuarks + 1) },
        "source" to { it.copy(from = Mint(List(32) { 40 })) },
        "route" to { it.copy(to = Mint(List(32) { 41 })) },
        "funding id" to { it.copy(fundingIntentId = List(32) { 42 }) },
        "destination owner" to { it.copy(withdrawalTo = elsewhere) },
    )

    /** Leaves the last swap CREATED: started, and never paid for. */
    private suspend fun leaveCreated(authorization: WithdrawalAuthorization) {
        val script = Submit.LeftCreated(SwapError.Timeout())
        if (authorization.sells.isEmpty()) transport.withdrawScripts += script else transport.sellScripts += script
        transport.fundError = IOException("offline")
        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        transport.fundError = null
        assertEquals(SwapState.CREATED, transport.swaps.values.single().view.state)
        assertEquals(emptyList(), transport.funded)
    }

    private suspend fun assertCreatedNeedsAnExactMatch(authorization: WithdrawalAuthorization) {
        leaveCreated(authorization)
        val swap = transport.swaps.values.single()
        val genuine = swap.view
        for ((what, tamper) in tampered) {
            swap.view = tamper(genuine)
            for (outcome in listOf(submit(authorization), executor.status(owner, authorization.id))) {
                val pending = assertIs<WithdrawalOutcome.Pending>(outcome, what)
                assertIs<WithdrawalError.SwapMismatch>(pending.cause, what)
            }
            assertEquals(emptyList(), transport.funded, what)
        }
        // The same record untouched is paid for, so it was the mismatch that stopped the others.
        swap.view = genuine
        assertIs<WithdrawalOutcome.Sent>(submit(authorization))
        assertEquals(listOf(genuine.fundingIntentId), transport.funded)
    }

    @Test
    fun `a created sell is funded only if every field is the signed one`() = runTest {
        assertCreatedNeedsAnExactMatch(reviewOneSell())
    }

    @Test
    fun `a created send is funded only if every field is the signed one`() = runTest {
        assertCreatedNeedsAnExactMatch(reviewDollarsOnly())
    }

    @Test
    fun `a wrong record is refused from the wait and from a status check during it`() = runTest {
        for ((what, tamper) in tampered) {
            val before = transport.withdrawals.size
            transport.serverDollars = 10_000_000
            val authorization = review(5_000_000)
            lateinit var genuine: SwapView
            lateinit var during: WithdrawalOutcome
            transport.onAwait = {
                val swap = transport.swaps.getValue(transport.withdrawals.last().swapId)
                transport.finalize(swap.view.id)
                genuine = swap.view
                swap.view = tamper(genuine)
                during = executor.status(owner, authorization.id)
            }

            val pending = assertIs<WithdrawalOutcome.Pending>(submit(authorization), what)

            assertIs<WithdrawalError.SwapMismatch>(pending.cause, what)
            assertIs<WithdrawalOutcome.Pending>(during, what)
            transport.onAwait = {}
            transport.swaps.getValue(genuine.id).view = genuine
            assertIs<WithdrawalOutcome.Sent>(executor.status(owner, authorization.id), what)
            assertEquals(before + 1, transport.withdrawals.size, what)
        }
    }

    @Test
    fun `reads that disagree about the swap decide nothing`() = runTest {
        val authorization = reviewDollarsOnly()
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        val swap = transport.swaps.values.single()
        transport.finalize(swap.view.id)

        val conflicts = listOf(
            swap.view.copy(state = SwapState.FAILED),
            swap.view.copy(state = SwapState.FUNDED, withdrawalTo = elsewhere),
            // The funding id under another swap.
            swap.view.copy(id = SwapId(List(32) { 43 })),
        )
        for (conflict in conflicts) {
            transport.foreignPending.clear()
            transport.foreignPending += conflict
            for (outcome in listOf(submit(authorization), executor.status(owner, authorization.id))) {
                assertIs<WithdrawalError.SwapMismatch>(assertIs<WithdrawalOutcome.Pending>(outcome).cause)
            }
        }
        assertEquals(emptyList(), stored().results)
        assertEquals(1, transport.withdrawals.size)

        // A replica that is only behind agrees.
        transport.foreignPending.clear()
        transport.foreignPending += swap.view.copy(state = SwapState.FUNDED)
        assertIs<WithdrawalOutcome.Sent>(executor.status(owner, authorization.id))
    }

    // endregion

    // region 5: the account and the caller are checked at the call that moves money

    private fun switchAccount() {
        transport.account = otherAccount
    }

    private val WithdrawalAttempt.dispatching get() = sells.isNotEmpty() || withdrawal != null

    /** Every point after the last check at which someone else can have signed in. */
    private val switches: Map<String, () -> Unit> = mapOf(
        "before the write" to { store.before = { if (it.dispatching) switchAccount() } },
        "after the write" to { store.after = { if (it.dispatching) switchAccount() } },
        "at dispatch" to { transport.onDispatch = { switchAccount() } },
    )

    private fun clearHooks() {
        store.before = {}
        store.after = {}
        transport.onDispatch = {}
        transport.onPriceSell = {}
    }

    private suspend fun assertSwitchStartsNothing(authorization: WithdrawalAuthorization) {
        for ((where, switch) in switches) {
            switch()
            val pending = assertIs<WithdrawalOutcome.Pending>(submit(authorization), where)
            assertIs<WithdrawalError.AccountChanged>(pending.cause, where)
            assertNothingStarted()
            clearHooks()
            transport.account = account
        }
        // Nothing was sent, so nothing is waited for: it runs once its owner is back.
        assertIs<WithdrawalOutcome.Sent>(submit(authorization))
        assertEquals(1, transport.withdrawals.size)
        assertEquals(authorization.sells.size, transport.sells.size)
    }

    @Test
    fun `signing in as someone else starts no sell`() = runTest {
        assertSwitchStartsNothing(reviewOneSell())
    }

    @Test
    fun `signing in as someone else starts no send`() = runTest {
        assertSwitchStartsNothing(reviewDollarsOnly())
    }

    @Test
    fun `signing in as someone else after a sale sends nothing`() = runTest {
        val authorization = reviewOneSell()
        store.after = { if (it.withdrawal != null) switchAccount() }

        assertIs<WithdrawalError.AccountChanged>(assertIs<WithdrawalOutcome.Pending>(submit(authorization)).cause)
        assertEquals(1, transport.sells.size)
        assertEquals(emptyList(), transport.withdrawals)

        clearHooks()
        transport.account = account
        assertIs<WithdrawalOutcome.Sent>(submit(authorization))
        assertEquals(1, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
    }

    private suspend fun assertSwitchFundsNothing(authorization: WithdrawalAuthorization) {
        leaveCreated(authorization)
        var reached = 0
        transport.onDispatch = { reached++; switchAccount() }

        val pending = assertIs<WithdrawalOutcome.Pending>(submit(authorization))

        assertIs<WithdrawalError.AccountChanged>(pending.cause)
        assertEquals(1, reached)
        assertEquals(emptyList(), transport.funded)
        clearHooks()
        transport.account = account
        assertIs<WithdrawalOutcome.Sent>(submit(authorization))
        assertEquals(authorization.sells.size, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
        assertEquals(1, transport.funded.size)
    }

    @Test
    fun `signing in as someone else funds no created sell`() = runTest {
        assertSwitchFundsNothing(reviewOneSell())
    }

    @Test
    fun `signing in as someone else funds no created send`() = runTest {
        assertSwitchFundsNothing(reviewDollarsOnly())
    }

    private suspend fun CoroutineScope.assertCancelStartsNothing(authorization: WithdrawalAuthorization) {
        for (where in switches.keys) {
            var returned = false
            var reached = false
            val swipe = launch {
                val self = coroutineContext.job
                val cancel = { reached = true; self.cancel() }
                when (where) {
                    "before the write" -> store.before = { if (it.dispatching) cancel() }
                    "after the write" -> store.after = { if (it.dispatching) cancel() }
                    else -> transport.onDispatch = { cancel() }
                }
                submit(authorization)
                returned = true
            }
            swipe.join()
            assertTrue(reached, where)
            assertFalse(returned, where)
            assertNothingStarted()
            clearHooks()
        }
    }

    @Test
    fun `cancelling at any point before the call starts no sell`() = runTest {
        assertCancelStartsNothing(reviewOneSell())
    }

    @Test
    fun `cancelling at any point before the call starts no send`() = runTest {
        assertCancelStartsNothing(reviewDollarsOnly())
    }

    @Test
    fun `a swipe cancelled while its swap is written down leaves nothing to wait for`() = runTest {
        for (authorization in listOf(reviewDollarsOnly(), review(4_000_000))) {
            val swipe = launch {
                val self = coroutineContext.job
                store.before = { if (it.dispatching) self.cancel() }
                submit(authorization)
            }
            swipe.join()
            clearHooks()
            assertNull(stored().attempt?.withdrawal)
            assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))
        }
        assertEquals(2, transport.withdrawals.size)
    }

    // endregion

    // region 8: the safety correction's sequences, run together

    /** What only a sale's own answer could change: its record, its ids, and what the server was asked to do. */
    private suspend fun assertSaleHeld(kept: WithdrawalAttempt, where: String) {
        assertEquals(kept, stored().attempt, where)
        assertEquals(emptyList(), stored().results, where)
        assertEquals(kept.sells.map { it.swapId }, transport.sells.map { it.swapId }, where)
        assertEquals(kept.sells.map { it.fundingIntentId }, transport.sells.map { it.fundingIntentId }, where)
        assertEquals(emptyList(), transport.withdrawals, where)
    }

    @Test
    fun `an unrelated deposit during a $4 sale never lets go of it, across restarts and missing rows`() = runTest {
        val authorization = leaveSaleUnproven()
        val kept = assertNotNull(stored().attempt)
        val before = transport.serverDollars
        // The vaults have to answer for the sale to be proven.
        val unproven = listOf(
            true to emptySet(),
            false to setOf(moony),
            false to setOf(Mint.usdf),
            false to setOf(moony, Mint.usdf),
        )

        // Just under the old tolerance, just over it, a sale less its fee, and the proceeds to the micro.
        for (credit in listOf(3_959_999L, 3_960_000L, 3_980_000L, 4_000_000L)) {
            for ((blocked, missing) in unproven) {
                val where = "$credit credited, blocked $blocked, missing ${missing.size}"
                transport.serverDollars = before + credit
                transport.omitted.clear()
                // The second $5 is reviewed on Dollars that aren't the sale's, which is what sold twice.
                val second = review(5_000_000)
                transport.omitted += missing
                unblockVaults()
                if (blocked) transport.vaultError = WithdrawalTransportError.UnusableAccounts("scripted")
                recreateProcess()

                for (outcome in listOf(executor.reconcile(owner), executor.status(owner, authorization.id))) {
                    val pending = assertIs<WithdrawalOutcome.Pending>(outcome, where)
                    assertIs<WithdrawalTransportError.UnusableAccounts>(pending.cause, where)
                    assertEquals(SWIPE, pending.startedAtMillis, where)
                }
                assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1), where)
                assertIs<WithdrawalOutcome.Pending>(submit(second, SWIPE + 1), where)
                assertIs<WithdrawalOutcome.Pending>(executor.status(owner, second.id), where)
                assertSaleHeld(kept, where)
            }
        }

        // Only the proof finishes it.
        transport.omitted.clear()
        unblockVaults()
        recreateProcess()
        val sent = assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 2))
        assertEquals(SWIPE, sent.startedAtMillis)
        assertEquals(1, transport.sells.size)
        assertEquals(5_000_000, transport.withdrawals.single().grossUsdMicros)
        assertNull(stored().attempt)
    }

    @Test
    fun `a second withdrawal over an unresolved sale waits for it, and neither answers for the other`() = runTest {
        transport.serverDollars = 2_000_000
        transport.hold(moony, 9_000_000)
        val b = review(1_000_000)
        val a = review(5_000_000)
        blockVaultsAfterSale()
        assertIs<WithdrawalOutcome.Pending>(submit(a))
        val kept = assertNotNull(stored().attempt)

        repeat(2) {
            assertEquals(SWIPE, assertIs<WithdrawalOutcome.Pending>(submit(b, SWIPE + 1)).startedAtMillis)
            assertIs<WithdrawalOutcome.Pending>(executor.status(owner, b.id))
            assertIs<WithdrawalOutcome.Pending>(executor.status(owner, a.id))
            assertSaleHeld(kept, "round $it")
            recreateProcess()
        }

        unblockVaults()
        assertIs<WithdrawalOutcome.Sent>(submit(a))
        assertEquals(a.id, assertIs<WithdrawalOutcome.Sent>(executor.status(owner, a.id)).receipt.authorizationId)
        assertEquals(WithdrawalOutcome.Idle, executor.status(owner, b.id))
        // A spent the Dollars B was reviewed on: what is left no longer covers B's flat fee.
        val failed = assertIs<WithdrawalOutcome.Failed>(submit(b, SWIPE + 2))
        assertEquals(WithdrawalScreen.FeeExceedsAmount, failed.screen)
        assertEquals(1, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a send the server failed can be tried again under new ids`() = runTest {
        val authorization = reviewDollarsOnly()
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        val first = transport.withdrawals.single()
        // Until the server says so, the same swipe only waits.
        assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1))
        transport.fail(first.swapId)
        recreateProcess()

        val failed = assertIs<WithdrawalOutcome.Failed>(executor.status(owner, authorization.id))
        assertEquals(WithdrawalScreen.SendFailed, failed.screen)
        assertEquals(0, failed.completedSells)
        assertEquals(1, transport.withdrawals.size)
        assertNull(stored().attempt)

        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 2))
        assertEquals(2, transport.withdrawals.size)
        assertFalse(first.swapId == transport.withdrawals.last().swapId)
        assertFalse(first.fundingIntentId == transport.withdrawals.last().fundingIntentId)
        assertEquals(5_000_000, transport.serverDollars)
    }

    @Test
    fun `a send that failed after a conversion keeps the Dollars, and a new review sells nothing`() = runTest {
        for (ended in listOf(SwapState.FAILED, SwapState.CANCELLED)) {
            nowMillis += WithdrawalCreditLag.WINDOW_MS
            val sellsBefore = transport.sells.size
            val authorization = reviewOneSell()
            transport.withdrawScripts += Submit.Accept(Await.Hang)
            assertIs<WithdrawalOutcome.Pending>(submit(authorization))
            val swap = transport.swaps.getValue(transport.withdrawals.last().swapId)
            swap.view = swap.view.copy(state = ended)
            recreateProcess()

            val failed = assertIs<WithdrawalOutcome.Failed>(executor.status(owner, authorization.id), "$ended")
            assertEquals(WithdrawalScreen.PartialConversion, failed.screen)
            assertEquals(1, failed.completedSells)
            // The review that converted is finished with.
            assertIs<WithdrawalOutcome.Failed>(submit(authorization, SWIPE + 1))

            assertIs<WithdrawalOutcome.Sent>(submit(review(5_000_000), SWIPE + 2))
            assertEquals(sellsBefore + 1, transport.sells.size)
        }
        assertEquals(4, transport.withdrawals.size)
    }

    private fun WithdrawalAuthorization.withoutPoolFees() = copy(sells = sells.map { it.copy(sellFeeBps = null) })

    @Test
    fun `a sale reviewed without a pool fee sells nothing`() = runTest {
        val unknown = reviewOneSell().withoutPoolFees()

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(unknown))
        assertIs<WithdrawalError.SellChanged>(failed.cause)
        assertEquals(WithdrawalScreen.StaleRate, failed.screen)
        assertNothingStarted()
        assertNull(stored().attempt)
    }

    @Test
    fun `a created sale kept without its pool fee is never paid for`() = runTest {
        val known = reviewOneSell()
        val unknown = known.withoutPoolFees()
        leaveCreated(known)
        val attempt = assertNotNull(stored().attempt)
        assertTrue(store.replace(account, attempt, attempt.copy(authorization = unknown)))
        recreateProcess()
        assertIs<WithdrawalError.SellChanged>(assertIs<WithdrawalOutcome.Pending>(submit(unknown)).cause)
        assertEquals(emptyList(), transport.funded)
        assertEquals(1, transport.sells.size)
    }

    @Test
    fun `a sent withdrawal stays sent through later ones, a held sale and restarts`() = runTest {
        transport.serverDollars = 26_000_000
        val a = review(5_000_000)
        assertIs<WithdrawalOutcome.Sent>(submit(a))
        repeat(21) { index ->
            val at = SWIPE + 1 + index
            val next = review(1_000_000)
            assertIs<WithdrawalOutcome.Sent>(submit(next, at))
            acknowledge(next.id, at)
            executor.seen(owner, next.id, at)
        }
        val held = leaveSaleUnproven()
        transport.serverDollars += 4_000_000
        recreateProcess()

        assertEquals(a.id, assertIs<WithdrawalOutcome.Sent>(submit(a, SWIPE + 100)).receipt.authorizationId)
        assertEquals(a.id, assertIs<WithdrawalOutcome.Sent>(executor.status(owner, a.id)).receipt.authorizationId)
        assertIs<WithdrawalOutcome.Pending>(executor.status(owner, held.id))

        assertEquals(held.id, stored().attempt?.authorization?.id)
        assertEquals(22, transport.withdrawals.size)
        assertEquals(1, transport.sells.size)
    }

    // endregion

    private companion object {
        const val SWIPE = 1_700_000_000_000L
    }
}
