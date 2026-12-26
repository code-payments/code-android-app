package com.flipcash.shared.payments.withdrawal

import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Await
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Submit
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.GetSwapError
import com.getcode.opencode.model.core.errors.SwapError
import com.getcode.opencode.model.financial.usdc
import com.getcode.opencode.model.financial.usdf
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
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** What it takes to count a sale's Dollars, and what is refused while no server is vouched for. */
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
    private val attested = WithdrawalExecutor(transport, store, trust = { true })

    /** Built as the app builds it, with the trust the app provides and nothing overridden. */
    private val shipped = WithdrawalExecutor(
        transport,
        store,
        WithdrawalSettlementTrustModule.provideWithdrawalSettlementTrust(),
    )

    /** A server nobody vouches for. The app never gets this trust. */
    private val unattested = WithdrawalExecutor(transport, store, trust = WithdrawalSettlementTrust.Unattested)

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

    /** $2 in Dollars, $3 of moony and $10 of bits: $8 needs two sales. */
    private suspend fun reviewTwoSells(): WithdrawalAuthorization {
        transport.serverDollars = 2_000_000
        transport.hold(moony, 3_000_000)
        transport.hold(bits, 10_000_000)
        return review(8_000_000).also { assertEquals(2, it.sells.size) }
    }

    private suspend fun WithdrawalExecutor.submit(authorization: WithdrawalAuthorization, at: Long = SWIPE) =
        submit(authorization, owner, at)

    /** One sale is final on the server and kept as that, with nothing proven about its Dollars. */
    private suspend fun leaveFinalized(): WithdrawalAuthorization {
        val authorization = reviewOneSell()
        transport.onSell = { transport.vaultError = WithdrawalTransportError.UnusableAccounts("scripted") }
        assertIs<WithdrawalOutcome.Pending>(attested.submit(authorization))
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

    // region As shipped

    @Test
    fun `the app ships attested, so a withdrawal that needs a sale is available`() {
        assertSame(
            WithdrawalSettlementTrust.Attested,
            WithdrawalSettlementTrustModule.provideWithdrawalSettlementTrust(),
        )
        assertTrue(WithdrawalSettlementTrustModule.provideWithdrawalSettlementTrust().attested())
        assertEquals(WithdrawalAvailability.All, shipped.availability())
        assertEquals(WithdrawalAvailability.All, WithdrawalExecutor(transport, store).availability())
    }

    @Test
    fun `as shipped, a mixed withdrawal is allowed and sends exactly once`() = runTest {
        val authorization = reviewTwoSells()

        assertIs<WithdrawalOutcome.Sent>(shipped.submit(authorization))

        assertEquals(2, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
        assertEquals(8_000_000, transport.withdrawals.single().grossUsdMicros)
        assertEquals(2, transport.events.count { it == "swap" }, "each sale is read back as final before it counts")

        // The same review again, and a restart, send nothing more.
        assertIs<WithdrawalOutcome.Sent>(shipped.submit(authorization))
        assertIs<WithdrawalOutcome.Sent>(WithdrawalExecutor(transport, store).submit(authorization))
        assertEquals(2, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `as shipped, a sale is still proven before it funds a send`() = runTest {
        val authorization = reviewOneSell()
        transport.onSell = { transport.vaultError = WithdrawalTransportError.UnusableAccounts("scripted") }

        assertIs<WithdrawalOutcome.Pending>(shipped.submit(authorization))

        assertEquals(1, transport.sells.size)
        assertEquals(emptyList(), transport.withdrawals)
        assertEquals(WithdrawalSellState.Finalized, store.attempts.getValue(account).sells.single().state)
    }

    // endregion

    // region Paused, for a server nobody vouches for

    @Test
    fun `no trust vouched for leaves withdrawals that need a sale paused`() {
        assertFalse(WithdrawalSettlementTrust.Unattested.attested())
        assertEquals(WithdrawalAvailability.DollarsOnly, unattested.availability())
        assertEquals(WithdrawalAvailability.All, attested.availability())
    }

    @Test
    fun `a paused withdrawal stops before its first sale`() = runTest {
        val authorization = reviewTwoSells()

        val failed = assertIs<WithdrawalOutcome.Failed>(unattested.submit(authorization))

        assertIs<WithdrawalError.ConversionsPaused>(failed.cause)
        assertEquals(WithdrawalScreen.NothingSent, failed.screen)
        assertEquals(0, failed.completedSells)
        assertNull(store.attempts[account])
        assertEquals(emptyList(), transport.sells)
        assertEquals(emptyList(), transport.withdrawals)
        assertEquals(2_000_000, transport.serverDollars)
    }

    @Test
    fun `a Dollars-only withdrawal is sent while sales are paused, without asking for vaults`() = runTest {
        transport.serverDollars = 10_000_000
        transport.hold(moony, 9_000_000)
        transport.vaultError = WithdrawalTransportError.UnusableAccounts("scripted")
        val authorization = review(5_000_000)
        assertEquals(emptyList(), authorization.sells)

        assertIs<WithdrawalOutcome.Sent>(unattested.submit(authorization))

        assertFalse("vaults" in transport.events)
        assertEquals(emptyList(), transport.sells)
        assertEquals(5_000_000, transport.withdrawals.single().grossUsdMicros)
    }

    @Test
    fun `a Dollars-only send left created is still paid for while sales are paused`() = runTest {
        transport.serverDollars = 10_000_000
        val authorization = review(5_000_000)
        transport.withdrawScripts += Submit.LeftCreated(SwapError.Timeout())
        transport.fundError = SwapError.Timeout()
        assertIs<WithdrawalOutcome.Pending>(unattested.submit(authorization))
        transport.fundError = null

        assertIs<WithdrawalOutcome.Sent>(unattested.submit(authorization))

        assertEquals(1, transport.funded.size)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a sale or send left created is not paid for while sales are paused`() = runTest {
        for (send in listOf(false, true)) {
            store.attempts.clear()
            val sales = transport.sells.size
            val sends = transport.withdrawals.size
            val authorization = reviewOneSell()
            (if (send) transport.withdrawScripts else transport.sellScripts) += Submit.LeftCreated(SwapError.Timeout())
            transport.fundError = SwapError.Timeout()
            assertIs<WithdrawalOutcome.Pending>(attested.submit(authorization))
            transport.fundError = null
            val kept = store.attempts.getValue(account)
            assertEquals(send, kept.withdrawal != null)

            repeat(2) {
                val pending = assertIs<WithdrawalOutcome.Pending>(unattested.submit(authorization, SWIPE + 1 + it))
                assertIs<WithdrawalError.ConversionsPaused>(pending.cause)
                assertEquals(SWIPE, pending.startedAtMillis)
            }

            assertEquals(kept, store.attempts[account])
            assertEquals(emptyList(), transport.funded)
            assertEquals(sales + 1, transport.sells.size)
            assertEquals(sends + if (send) 1 else 0, transport.withdrawals.size)
            // Left as it is on the server, so the next case isn't refused for a withdrawal in flight.
            transport.swaps.clear()
        }
    }

    @Test
    fun `a finalised sale stays pending while sales are paused, whatever the Dollars do`() = runTest {
        val authorization = leaveFinalized()
        val kept = store.attempts.getValue(account)
        val before = transport.serverDollars

        // Exactly the $4 the sale is owed, from somewhere else, and then the sale's own Dollars going.
        for (held in listOf(before, before + 4_000_000, before - 4_000_000, 0L)) {
            transport.serverDollars = held
            val pending = assertIs<WithdrawalOutcome.Pending>(unattested.submit(authorization, SWIPE + 1), "$held")
            assertIs<WithdrawalError.ProceedsUnproven>(pending.cause, "$held")
            assertReadsOnly("$held") {
                assertIs<WithdrawalOutcome.Pending>(unattested.status(owner, authorization.id), "$held")
                assertIs<WithdrawalOutcome.Pending>(unattested.reconcile(owner), "$held")
            }
            assertEquals(kept, store.attempts[account], "$held")
            assertOneSaleAndNoSend("$held")
        }
    }

    @Test
    fun `a sale settled by the old balance rule is not taken as proven`() = runTest {
        val authorization = leaveFinalized()
        val finalized = store.attempts.getValue(account)
        store.attempts[account] =
            finalized.copy(sells = finalized.sells.map { it.copy(state = WithdrawalSellState.Settled) })

        assertIs<WithdrawalOutcome.Pending>(unattested.submit(authorization))
        assertIs<WithdrawalOutcome.Pending>(unattested.status(owner, authorization.id))
        assertOneSaleAndNoSend()

        val from = transport.events.size
        assertIs<WithdrawalOutcome.Sent>(attested.submit(authorization))
        assertEquals(listOf("swap", "vaults"), transport.events.drop(from).take(2))
        assertEquals(1, transport.sells.size)
    }

    // endregion

    // region The proof

    @Test
    fun `the vaults are asked for after the server says the sale is final`() = runTest {
        assertIs<WithdrawalOutcome.Sent>(attested.submit(reviewTwoSells()))

        val sales = transport.events.withIndex().filter { it.value == "sell" }.map { it.index }
        assertEquals(2, sales.size)
        for (sale in sales) {
            assertEquals(listOf("sell", "await", "swap", "vaults"), transport.events.drop(sale).take(4))
            // And before it, so the sale isn't made into a vault the server doesn't track. For the second sale that
            // read is the first one's proving read, which the check before it uses.
            assertTrue("vaults" in transport.events.take(sale).takeLastWhile { it != "sell" })
        }
    }

    @Test
    fun `vaults that aren't tracked before the sale sell nothing`() = runTest {
        for (missing in listOf(moony, Mint.usdf)) {
            val authorization = reviewOneSell()
            transport.omitted += missing
            val failed = assertIs<WithdrawalOutcome.Failed>(attested.submit(authorization))
            assertIs<WithdrawalTransportError.UnusableAccounts>(failed.cause)
            assertEquals(WithdrawalScreen.NothingSent, failed.screen)
            transport.omitted.clear()
        }
        assertEquals(emptyList(), transport.sells)
        assertEquals(emptyList(), transport.withdrawals)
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
            val pending = assertIs<WithdrawalOutcome.Pending>(attested.submit(authorization), what)
            assertIs<WithdrawalError.SwapMismatch>(pending.cause, what)
            assertIs<WithdrawalOutcome.Pending>(attested.status(owner, authorization.id), what)
            assertFalse("vaults" in transport.events.drop(from), what)
            assertEquals(kept, store.attempts[account], what)
        }

        swap.view = real
        assertOneSaleAndNoSend()
        assertIs<WithdrawalOutcome.Sent>(attested.submit(authorization))
    }

    @Test
    fun `a swap that doesn't read back as final proves nothing`() = runTest {
        val authorization = leaveFinalized()
        val swap = transport.swaps.getValue(transport.sells.single().swapId)

        swap.view = swap.view.copy(state = SwapState.SUBMITTING)
        val behind = assertIs<WithdrawalOutcome.Pending>(attested.submit(authorization))
        assertIs<WithdrawalError.ProceedsUnproven>(behind.cause)
        swap.view = swap.view.copy(state = SwapState.FINALIZED)

        transport.getSwapMissing = true
        val missing = assertIs<WithdrawalOutcome.Pending>(attested.submit(authorization))
        assertIs<GetSwapError.NotFound>(missing.cause)
        transport.getSwapMissing = false

        transport.swapLookupError = SwapError.Timeout()
        assertIs<SwapError.Timeout>(assertIs<WithdrawalOutcome.Pending>(attested.submit(authorization)).cause)
        transport.swapLookupError = null

        assertOneSaleAndNoSend()
        assertIs<WithdrawalOutcome.Sent>(attested.submit(authorization))
    }

    @Test
    fun `a balance list from before the sale neither proves it nor holds it back`() = runTest {
        val authorization = reviewOneSell()
        // Every list from here on is the one from before the sale.
        transport.onSell = { transport.lag = Int.MAX_VALUE }
        transport.lagAfterSale = Int.MAX_VALUE
        var shown = -1L
        transport.onWithdraw = { shown = transport.shownDollars }

        assertIs<WithdrawalOutcome.Sent>(attested.submit(authorization))

        assertEquals(1_000_000, shown)
        assertEquals(1, transport.sells.size)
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
        val running = async { attested.submit(authorization) }
        asked.await()

        assertReadsOnly("overlapping") {
            assertIs<WithdrawalOutcome.Pending>(attested.status(owner, authorization.id))
            assertIs<WithdrawalOutcome.Pending>(attested.reconcile(owner))
            assertIs<WithdrawalOutcome.Pending>(attested.submit(authorization, SWIPE + 1))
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

        val pending = assertIs<WithdrawalOutcome.Pending>(attested.submit(authorization))

        assertIs<WithdrawalError.AccountChanged>(pending.cause)
        assertEquals(kept, store.attempts[account])
        assertOneSaleAndNoSend()
        transport.onVaults = {}
        transport.account = account
        assertIs<WithdrawalOutcome.Sent>(attested.submit(authorization))
    }

    // endregion

    // region Pending and recovery

    @Test
    fun `a sale that settles after a restart keeps its ids and is sold once`() = runTest {
        val authorization = reviewOneSell()
        transport.sellScripts += Submit.Accept(Await.Hang)
        assertIs<WithdrawalOutcome.Pending>(attested.submit(authorization))
        val record = store.attempts.getValue(account).sells.single()
        assertEquals(transport.sells.single().swapId, record.swapId)
        assertEquals(transport.sells.single().fundingIntentId, record.fundingIntentId)

        val restarted = WithdrawalExecutor(transport, store, trust = { true })
        assertReadsOnly("in flight") {
            assertIs<WithdrawalOutcome.Pending>(restarted.status(owner, authorization.id))
            assertIs<WithdrawalOutcome.Pending>(restarted.reconcile(owner))
        }
        assertIs<WithdrawalOutcome.Pending>(restarted.submit(authorization, SWIPE + 1))
        assertEquals(record, store.attempts.getValue(account).sells.single())

        transport.finalize(record.swapId)
        val sent = assertIs<WithdrawalOutcome.Sent>(restarted.submit(authorization, SWIPE + 2))
        assertEquals(SWIPE, sent.startedAtMillis)
        assertEquals(1, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `Check Status that finds the sale final but its vaults unusable writes nothing`() = runTest {
        val authorization = reviewOneSell()
        transport.sellScripts += Submit.Accept(Await.Hang)
        assertIs<WithdrawalOutcome.Pending>(attested.submit(authorization))
        transport.finalize(transport.sells.single().swapId)
        transport.vaultError = WithdrawalTransportError.UnusableAccounts("scripted")

        assertReadsOnly("vaults unusable") {
            repeat(3) {
                val pending = assertIs<WithdrawalOutcome.Pending>(attested.status(owner, authorization.id))
                assertIs<WithdrawalTransportError.UnusableAccounts>(pending.cause)
                assertIs<WithdrawalOutcome.Pending>(attested.reconcile(owner))
            }
        }
        assertEquals(WithdrawalSellState.Dispatched, store.attempts.getValue(account).sells.single().state)
    }

    @Test
    fun `a sale proven on relaunch is reported as a partial conversion, once, and never sent`() = runTest {
        val authorization = leaveFinalized()
        val from = transport.events.size

        val failed = assertIs<WithdrawalOutcome.Failed>(attested.reconcile(owner))

        assertEquals(authorization.id, failed.authorizationId)
        assertEquals(WithdrawalScreen.PartialConversion, failed.screen)
        assertEquals(1, failed.completedSells)
        assertEquals(listOf("swap", "vaults"), transport.events.drop(from))
        assertTrue(attested.acknowledge(owner, authorization.id, SWIPE) {})
        assertFalse(attested.acknowledge(owner, authorization.id, SWIPE) {})
        assertTrue(attested.seen(owner, authorization.id, SWIPE))
        assertEquals(WithdrawalOutcome.Idle, attested.reconcile(owner))

        val replayed = assertIs<WithdrawalOutcome.Failed>(attested.submit(authorization, SWIPE + 1))
        assertFalse(replayed.firstReport)
        assertOneSaleAndNoSend()
    }

    @Test
    fun `a send that fails after a proven sale is a partial conversion, and isn't retried`() = runTest {
        val authorization = reviewOneSell()
        transport.withdrawScripts += Submit.Accept(Await.Fail)

        val failed = assertIs<WithdrawalOutcome.Failed>(attested.submit(authorization))

        assertEquals(WithdrawalFailure.PostSend, failed.failure)
        assertEquals(WithdrawalScreen.PartialConversion, failed.screen)
        assertIs<WithdrawalOutcome.Failed>(attested.submit(authorization, SWIPE + 1))
        assertEquals(1, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
    }

    // endregion

    private companion object {
        const val SWIPE = 1_800_000_000_000L
    }
}
