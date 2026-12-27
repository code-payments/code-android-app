package com.flipcash.shared.payments.withdrawal

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Await
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Submit
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.SwapError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.usdc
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
    private val bits = Mint(List(32) { 9 })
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
    private var trusted = true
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

    private fun newExecutor() = WithdrawalExecutor(transport, store, trust = { trusted }, clock = clock)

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

    /** $2 in Dollars, $3 of moony and $10 of bits: $8 needs two sales. */
    private suspend fun reviewTwoSells(): WithdrawalAuthorization {
        transport.serverDollars = 2_000_000
        transport.hold(moony, 3_000_000)
        transport.hold(bits, 10_000_000)
        return review(8_000_000).also { assertEquals(2, it.sells.size) }
    }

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
    fun `an authorization that was sent is never sent again, whatever came after it`() = runTest {
        transport.serverDollars = 25_000_000
        val a = review(5_000_000)
        val first = assertIs<WithdrawalOutcome.Sent>(submit(a, SWIPE))
        val b = review(2_000_000)
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        assertIs<WithdrawalOutcome.Pending>(submit(b, SWIPE + 1))

        val whilePending = assertIs<WithdrawalOutcome.Sent>(submit(a, SWIPE + 2))
        assertEquals(a.id, whilePending.receipt.authorizationId)
        assertEquals(b.id, stored().attempt?.authorization?.id)

        transport.finalize(transport.withdrawals.last().swapId)
        assertIs<WithdrawalOutcome.Sent>(executor.status(owner, b.id))
        for (at in listOf(SWIPE + 3, SWIPE + 4)) {
            assertEquals(first.receipt, assertIs<WithdrawalOutcome.Sent>(submit(a, at)).receipt)
        }

        assertEquals(2, transport.withdrawals.size)
        assertEquals(18_000_000, transport.serverDollars)
    }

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

    @Test
    fun `Dollars the account list leaves out are zero, not the last ones seen`() = runTest {
        val authorization = reviewDollarsOnly()
        transport.omitted += Mint.usdf

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        assertFalse(failed.failure == WithdrawalFailure.PostSend)
        assertNothingStarted()
    }

    @Test
    fun `Dollars left out of a mixed withdrawal sell nothing`() = runTest {
        transport.serverDollars = 4_000_000
        transport.hold(moony, 9_000_000)
        val authorization = review(8_000_000)
        transport.omitted += Mint.usdf

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        assertIs<WithdrawalTransportError.UnusableAccounts>(failed.cause)
        assertNothingStarted()
    }

    /** One sale is final on the server, and the vaults that would prove its Dollars can't be trusted. */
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
    fun `Dollars that move never stand in for a sale's`() = runTest {
        val authorization = leaveSaleUnproven()

        // A spend, then deposits short of, equal to and beyond the $4 the sale is owed.
        for (held in listOf(500_000L, 1_500_000L, 3_000_000L, 5_000_000L, 7_000_000L)) {
            transport.serverDollars = held
            assertIs<WithdrawalOutcome.Pending>(submit(authorization))
            assertIs<WithdrawalOutcome.Pending>(executor.status(owner, authorization.id))
            recreateProcess()
            assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        }

        assertEquals(1, transport.sells.size)
        assertEquals(emptyList(), transport.withdrawals)
    }

    @Test
    fun `a sale proven after a restart is sent on`() = runTest {
        val authorization = leaveSaleUnproven()
        recreateProcess()
        unblockVaults()

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertEquals(1, transport.sells.size)
        assertEquals(5_000_000, transport.withdrawals.single().grossUsdMicros)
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

    // region 3: what is signed is the card

    @Test
    fun `a reserve that moves between the card and the swipe is judged at the swipe, not at the card`() = runTest {
        for (moved in listOf(SUPPLY / 10 * 9, SUPPLY / 10 * 11)) {
            transport.serverDollars = 1_000_000
            transport.hold(moony, 3_000_000)
            transport.hold(bits, 10_000_000)
            val card = card().getOrThrow()
            transport.pools.getValue(moony).supply = moved

            // The authorizer carries the card's figures; the swipe's 1% check decides what a move is worth.
            assertNotNull(authorize(card, 8_000_000).getOrNull(), "supply $moved")
        }
    }

    @Test
    fun `a reserve that moves between the authorizer's own reads does not refuse the card`() = runTest {
        transport.serverDollars = 1_000_000
        transport.hold(moony, 3_000_000)
        transport.hold(bits, 10_000_000)
        val card = card().getOrThrow()
        // The rows are priced once each, then again as they are signed.
        var reads = 0
        transport.onPriceSell = {
            if (++reads == 3) transport.pools.values.forEach { it.supply = SUPPLY / 10 * 9 }
        }

        assertNotNull(authorize(card, 8_000_000).getOrNull())
    }

    @Test
    fun `a row sold whole is authorized at what the card said even when its reserve rises`() = runTest {
        transport.hold(moony, 3_000_000)
        val card = card().getOrThrow()
        // No partial row is left to notice that this one moved.
        var reads = 0
        transport.onPriceSell = {
            if (++reads == 2) transport.pools.getValue(moony).supply = SUPPLY / 10 * 11
        }

        val authorization = authorize(card, card.ceilingMicros()).getOrThrow()

        assertEquals(2, reads)
        assertEquals(card.plan(card.ceilingMicros()).legs.mapNotNull { it.quarks?.tokenQuarks }.sorted(), authorization.sells.map { it.quarks }.sorted())
    }

    @Test
    fun `a sell fee that appears after the first sale stops the second, whatever was deposited`() = runTest {
        val authorization = reviewTwoSells()
        transport.serverDollars += 1_000_000
        transport.onSell = { transport.pools.getValue(bits).feeBps = 100 }

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        val changed = assertIs<WithdrawalError.SellChanged>(failed.cause)
        assertEquals(0, changed.reviewedFeeBps)
        assertEquals(100, changed.currentFeeBps)
        assertEquals(WithdrawalScreen.PartialConversion, failed.screen)
        assertEquals(1, failed.completedSells)
        assertEquals(listOf(moony), transport.sells.map { it.from })
        assertEquals(emptyList(), transport.withdrawals)
    }

    @Test
    fun `a sell fee that appears before the swipe starts nothing, whatever was deposited`() = runTest {
        val authorization = reviewTwoSells()
        transport.serverDollars += 1_000_000
        transport.pools.getValue(bits).feeBps = 100

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        // Every sale left is checked before the first goes out, so the one that changed is named.
        val changed = assertIs<WithdrawalError.SellChanged>(failed.cause)
        assertEquals(bits, changed.from)
        assertEquals(0, changed.reviewedFeeBps)
        assertEquals(100, changed.currentFeeBps)
        assertEquals(WithdrawalScreen.StaleRate, failed.screen)
        assertNothingStarted()
    }

    @Test
    fun `a fee that hasn't loaded is not a free withdrawal`() = runTest {
        transport.serverDollars = 10_000_000
        val card = card().getOrThrow()
        val authorization = authorize(card, 5_000_000).getOrThrow()
        transport.fee = null

        assertIs<WithdrawalError.FeeUnavailable>(card().exceptionOrNull())
        assertIs<WithdrawalError.FeeUnavailable>(authorize(card, 5_000_000).exceptionOrNull())
        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))
        assertIs<WithdrawalError.FeeUnavailable>(failed.cause)
        assertNothingStarted()
    }

    @Test
    fun `a fee the server sets to zero is`() = runTest {
        transport.fee = 0

        assertIs<WithdrawalOutcome.Sent>(submit(reviewDollarsOnly()))

        assertEquals(0, transport.withdrawals.single().feeUsdMicros)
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
    fun `a final send that isn't the signed one is never a receipt`() = runTest {
        val authorization = reviewDollarsOnly()
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        val swap = transport.swaps.values.single()
        transport.finalize(swap.view.id)
        val genuine = swap.view

        for ((what, tamper) in tampered) {
            swap.view = tamper(genuine)
            val outcomes = listOf(
                submit(authorization),
                submit(authorization, SWIPE + 1),
                executor.status(owner, authorization.id),
                executor.reconcile(owner),
            )
            for (outcome in outcomes) assertIs<WithdrawalOutcome.Pending>(outcome, what)
            assertEquals(emptyList(), stored().results, what)
        }
        swap.view = genuine
        assertIs<WithdrawalOutcome.Sent>(executor.status(owner, authorization.id))
        assertEquals(1, transport.withdrawals.size)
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
    fun `signing in as someone else while a sell is priced starts nothing`() = runTest {
        val authorization = reviewOneSell()
        transport.onPriceSell = { switchAccount() }

        assertIs<WithdrawalError.AccountChanged>(assertIs<WithdrawalOutcome.Pending>(submit(authorization)).cause)

        assertNothingStarted()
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

    // region 6: the rate that is signed is the one that is proven now

    @Test
    fun `an amount reviewed at a rate that moved is never signed at either rate`() = runTest {
        transport.verifiedRate = Rate(1.40, CurrencyCode.CAD)
        transport.serverDollars = 100_000_000
        val card = card().getOrThrow()
        val authorization = authorize(card, 14_000_000).getOrThrow()
        transport.verifiedRate = Rate(1.45, CurrencyCode.CAD)

        assertIs<WithdrawalError.ReviewOutdated>(authorize(card, 14_000_000).exceptionOrNull())
        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))
        assertIs<WithdrawalError.ReviewOutdated>(failed.cause)
        assertNothingStarted()
    }

    // endregion

    // region 7: an outcome belongs to one authorization, and is kept until it is taken

    @Test
    fun `status never answers for one withdrawal with another's receipt`() = runTest {
        transport.serverDollars = 25_000_000
        val a = review(5_000_000)
        assertIs<WithdrawalOutcome.Sent>(submit(a))
        val b = review(2_000_000)

        assertEquals(WithdrawalOutcome.Idle, executor.status(owner, b.id))
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        assertIs<WithdrawalOutcome.Pending>(submit(b, SWIPE + 1))
        assertIs<WithdrawalOutcome.Pending>(executor.status(owner, b.id))
        assertEquals(a.id, assertIs<WithdrawalOutcome.Sent>(executor.status(owner, a.id)).receipt.authorizationId)

        transport.finalize(transport.withdrawals.last().swapId)
        assertEquals(b.id, assertIs<WithdrawalOutcome.Sent>(executor.status(owner, b.id)).receipt.authorizationId)
    }

    @Test
    fun `an outcome nobody took is there for the next process, and analytics gets it once`() = runTest {
        val authorization = reviewDollarsOnly()
        // The process dies between keeping the result and doing anything with it.
        assertTrue(assertIs<WithdrawalOutcome.Sent>(submit(authorization)).firstReport)
        recreateProcess()

        val recovered = assertIs<WithdrawalOutcome.Sent>(executor.reconcile(owner))
        assertEquals(authorization.id, recovered.receipt.authorizationId)
        assertEquals(SWIPE, recovered.startedAtMillis)
        assertTrue(recovered.firstReport)

        var tracked = 0
        assertTrue(executor.acknowledge(owner, authorization.id, SWIPE) { tracked++ })
        assertFalse(executor.acknowledge(owner, authorization.id, SWIPE) { tracked++ })
        assertEquals(1, tracked)
    }

    @Test
    fun `analytics that fails to take the event is offered it again`() = runTest {
        val authorization = reviewDollarsOnly()
        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        runCatching { executor.acknowledge(owner, authorization.id, SWIPE) { throw IOException("died") } }
        recreateProcess()

        assertTrue(assertIs<WithdrawalOutcome.Sent>(executor.reconcile(owner)).firstReport)
        assertTrue(acknowledge(authorization.id))
    }

    @Test
    fun `a tracked outcome no screen showed is still recovered, without a second event`() = runTest {
        val authorization = reviewDollarsOnly()
        assertIs<WithdrawalOutcome.Sent>(submit(authorization))
        acknowledge(authorization.id)
        recreateProcess()

        assertFalse(assertIs<WithdrawalOutcome.Sent>(executor.reconcile(owner)).firstReport)

        assertTrue(executor.seen(owner, authorization.id, SWIPE))
        recreateProcess()
        assertEquals(WithdrawalOutcome.Idle, executor.reconcile(owner))
        // Asking by name still answers.
        assertIs<WithdrawalOutcome.Sent>(executor.status(owner, authorization.id))
    }

    @Test
    fun `taking an earlier swipe's outcome leaves a later one's`() = runTest {
        val authorization = reviewDollarsOnly()
        transport.refreshSucceeds = false
        assertIs<WithdrawalOutcome.Failed>(submit(authorization, SWIPE))
        transport.refreshSucceeds = true
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))

        assertTrue(acknowledge(authorization.id, SWIPE))
        executor.seen(owner, authorization.id, SWIPE)
        recreateProcess()

        val later = assertIs<WithdrawalOutcome.Sent>(executor.reconcile(owner))
        assertEquals(SWIPE + 1, later.startedAtMillis)
        assertTrue(later.firstReport)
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
        // Without a server to trust, vaults that answer perfectly prove nothing. With one, they have to answer.
        val unproven = listOf(
            Triple(false, false, emptySet()),
            Triple(false, false, setOf(moony, Mint.usdf)),
            Triple(true, true, emptySet()),
            Triple(true, false, setOf(moony)),
            Triple(true, false, setOf(Mint.usdf)),
            Triple(true, false, setOf(moony, Mint.usdf)),
        )

        // Just under the old tolerance, just over it, a sale less its fee, and the proceeds to the micro.
        for (credit in listOf(3_959_999L, 3_960_000L, 3_980_000L, 4_000_000L)) {
            for ((attested, blocked, missing) in unproven) {
                val where = "$credit credited, attested $attested, blocked $blocked, missing ${missing.size}"
                transport.serverDollars = before + credit
                transport.omitted.clear()
                // The second $5 is reviewed on Dollars that aren't the sale's, which is what sold twice.
                val second = review(5_000_000)
                transport.omitted += missing
                unblockVaults()
                if (blocked) transport.vaultError = WithdrawalTransportError.UnusableAccounts("scripted")
                trusted = attested
                recreateProcess()

                for (outcome in listOf(executor.reconcile(owner), executor.status(owner, authorization.id))) {
                    val pending = assertIs<WithdrawalOutcome.Pending>(outcome, where)
                    if (attested) {
                        assertIs<WithdrawalTransportError.UnusableAccounts>(pending.cause, where)
                    } else {
                        assertIs<WithdrawalError.ProceedsUnproven>(pending.cause, where)
                    }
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
    fun `an unrelated deposit next to a proven sale only ever pays for the withdrawal that was signed`() = runTest {
        val authorization = leaveSaleUnproven()
        transport.serverDollars += 4_000_000
        unblockVaults()

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))

        assertEquals(1, transport.sells.size)
        assertEquals(5_000_000, transport.withdrawals.single().grossUsdMicros)
        // $1 and both $4s, less the one $5.
        assertTrue(transport.serverDollars in 4_000_000L..4_000_001L, "${transport.serverDollars}")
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

    /** What can change on the server between writing a swap down and sending it, and how to put it back. */
    private val drifts: Map<String, Pair<() -> Unit, () -> Unit>> = mapOf(
        "flat fee gone" to Pair({ transport.fee = null }, { transport.fee = 500_000 }),
        "flat fee up" to Pair({ transport.fee = 600_000 }, { transport.fee = 500_000 }),
        "rate" to Pair({ transport.verifiedRate = cad(1.45) }, { transport.verifiedRate = cad(1.40) }),
        "pool fee" to Pair(
            { transport.pools.values.forEach { it.feeBps = 100 } },
            { transport.pools.values.forEach { it.feeBps = 0 } },
        ),
    )

    @Test
    fun `a reserve one step lower needs more tokens behind the same cents, and the swipe still sends`() = runTest {
        fun cents(micros: Long) = (micros + 5_000) / 10_000
        transport.verifiedRate = cad(1.40)
        transport.serverDollars = 1_000_000
        transport.hold(moony, 9_000_000)
        val before = card().getOrThrow().plan(7_000_000)
        val authorization = review(7_000_000)

        transport.pools.values.forEach { it.supply = STEP_DOWN }

        val after = card().getOrThrow().plan(7_000_000)
        assertEquals(before.legs.map { cents(it.soldMicros) }, after.legs.map { cents(it.soldMicros) })
        assertEquals(before.legs.map { cents(it.feeMicros) }, after.legs.map { cents(it.feeMicros) })
        assertEquals(before.receiveMicros, after.receiveMicros)
        assertTrue(after.legs.last().quarks!!.tokenQuarks!! > before.legs.last().quarks!!.tokenQuarks!!)
        // Inside 1% of the estimate reviewed, the swipe goes on; `a reserve that falls past 1 percent starts no sell` (ExecutorTest) holds the other side.
        assertIs<WithdrawalOutcome.Sent>(submit(authorization))
    }

    /** The [drifts] that only a conversion can meet. */
    private val saleDrifts = setOf("pool fee")

    private fun cad(fx: Double) = Rate(fx, CurrencyCode.CAD)

    /** The points after the last check at which [change] can land. */
    private fun afterTheCheck(change: () -> Unit): Map<String, () -> Unit> = mapOf(
        "after the write" to { store.after = { if (it.dispatching) change() } },
        "at dispatch" to { transport.onDispatch = { change() } },
    )

    private suspend fun assertDriftStartsNothing(names: Set<String>, reviewed: suspend () -> WithdrawalAuthorization) {
        for ((what, drift) in drifts.filterKeys { it in names }) {
            for ((point, arrange) in afterTheCheck(drift.first)) {
                transport.verifiedRate = cad(1.40)
                val authorization = reviewed()
                arrange()

                val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization), "$what $point")

                val expected = if (what == "flat fee gone") WithdrawalScreen.NothingSent else WithdrawalScreen.StaleRate
                assertEquals(expected, failed.screen, "$what $point")
                assertNothingStarted()
                assertNull(stored().attempt, "$what $point")
                clearHooks()
                drift.second()
            }
        }
    }

    @Test
    fun `terms that change once a sell is written down sell nothing`() = runTest {
        assertDriftStartsNothing(drifts.keys) {
            transport.serverDollars = 1_000_000
            transport.hold(moony, 9_000_000)
            review(7_000_000).also { assertEquals(1, it.sells.size) }
        }
    }

    @Test
    fun `terms that change once a send is written down send nothing`() = runTest {
        assertDriftStartsNothing(drifts.keys - saleDrifts) {
            transport.serverDollars = 10_000_000
            review(7_000_000).also { assertEquals(0, it.sells.size) }
        }
    }

    @Test
    fun `terms that change once a second sell is written down end as a partial conversion, and are not retried`() = runTest {
        for ((what, drift) in drifts) {
            nowMillis += WithdrawalCreditLag.WINDOW_MS
            transport.verifiedRate = cad(1.40)
            transport.serverDollars = 2_000_000
            transport.hold(moony, 3_000_000)
            transport.hold(bits, 10_000_000)
            val authorization = review(11_200_000).also { assertEquals(2, it.sells.size) }
            val (sells, sends) = transport.sells.size to transport.withdrawals.size
            store.after = { if (it.sells.size == 2) drift.first() }

            val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization), what)
            assertEquals(WithdrawalScreen.PartialConversion, failed.screen, what)
            assertEquals(1, failed.completedSells, what)
            assertNull(stored().attempt, what)

            clearHooks()
            drift.second()
            recreateProcess()
            // The terms are back, and the review that converted is still finished with.
            assertIs<WithdrawalOutcome.Failed>(submit(authorization, SWIPE + 1), what)
            assertEquals(authorization.sells.take(1).map { it.quarks }, transport.sells.drop(sells).map { it.quarks }, what)
            assertEquals(sends, transport.withdrawals.size, what)
        }
    }

    private suspend fun assertDriftFundsNothing(names: Set<String>, authorization: WithdrawalAuthorization) {
        leaveCreated(authorization)
        val ids = transport.swaps.keys.toList()
        for ((what, drift) in drifts.filterKeys { it in names }) {
            // Before the checks, and after all of them.
            for (arrange in listOf(drift.first, { transport.onDispatch = { drift.first() } })) {
                arrange()
                recreateProcess()
                assertIs<WithdrawalOutcome.Pending>(submit(authorization), what)
                assertEquals(emptyList(), transport.funded, what)
                assertEquals(ids, transport.swaps.keys.toList(), what)
                clearHooks()
                drift.second()
            }
        }
        assertIs<WithdrawalOutcome.Sent>(submit(authorization))
        assertEquals(1, transport.funded.size)
        assertEquals(authorization.sells.size, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `terms that change before a created sell is paid for leave it unpaid`() = runTest {
        transport.verifiedRate = cad(1.40)
        transport.serverDollars = 1_000_000
        transport.hold(moony, 9_000_000)
        assertDriftFundsNothing(drifts.keys, review(7_000_000))
    }

    @Test
    fun `terms that change before a created send is paid for leave it unpaid`() = runTest {
        transport.verifiedRate = cad(1.40)
        transport.serverDollars = 10_000_000
        assertDriftFundsNothing(drifts.keys - saleDrifts, review(7_000_000))
    }

    @Test
    fun `a rate that moves once the send is written takes it back and sends nothing`() = runTest {
        transport.verifiedRate = cad(1.40)
        transport.serverDollars = 10_000_000
        val authorization = review(7_000_000)
        var writes = 0
        store.after = { if (it.withdrawal != null && writes++ == 0) transport.verifiedRate = cad(1.401) }

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        assertEquals(WithdrawalFailure.StaleRate to WithdrawalScreen.StaleRate, failed.failure to failed.screen)
        assertEquals(1, writes)
        assertEquals(emptyList(), transport.withdrawals)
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
    fun `a last sale signs exactly the quantity its row was priced at`() = runTest {
        transport.serverDollars = 1_065_049
        transport.hold(moony, 2_000_001, feeBps = 100)
        transport.hold(Mint(List(32) { 8 }), 2_000_001, feeBps = 100)
        transport.hold(bits, 9_000_000, feeBps = 100)
        val card = card().getOrThrow()
        // Sized as the fewest quarks whose exact value covers the share (B3), not in fiat.
        val row = assertNotNull(card.plan(8_000_000).legs.last().quarks)
        assertEquals(36_545_899_387, row.tokenQuarks)
        assertEquals(2_934_949, row.soldUsdMicros)
        assertEquals(2_905_599, row.deliveredUsdMicros)

        val sell = authorize(card, 8_000_000).getOrThrow().sells.last()

        assertEquals(row.tokenQuarks, sell.quarks)
        assertEquals(row.deliveredUsdMicros, sell.proceedsUsdMicros)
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

        /** A step of the curve is 100 tokens. */
        const val STEP_DOWN = SUPPLY - 1_000_000_000_000
    }
}
