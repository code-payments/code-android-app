package com.flipcash.shared.payments.withdrawal

import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Submit
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.core.errors.SwapError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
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
 * Prices that move between the last check and the signature, through the production authorizer, executor and
 * transport. What is signed is what the record says, later sales are held to it, and a price that breaks the
 * review stops before anything goes out. Only the server and the store are fakes.
 */
@RunWith(RobolectricTestRunner::class)
class WithdrawalFinalPriceTest {

    private val accountKey = PublicKey(List(32) { 1 })
    private val account = accountKey.base58()
    private val owner = mockk<AccountCluster>(relaxed = true) {
        every { authorityPublicKey } returns accountKey
    }
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })

    // Balances worth the same fund in id order, so the ids are given out in it.
    private val byId = listOf(7, 8).map { n -> Mint(List(32) { n.toByte() }) }.sortedBy { it.base58() }
    private val jeffy = byId[0]
    private val mock = byId[1]

    private val server = FakeWithdrawalTransport(account)
    private val signed = SignedWithdrawalTransport(server, owner)
    private val store = InMemoryWithdrawalStore()
    private var executor = newExecutor()

    private fun newExecutor() = WithdrawalExecutor(signed, store)

    private fun hold(mint: Mint, quarks: Long, feeBps: Int = 100) {
        server.pools[mint] = FakeWithdrawalTransport.Pool(mint, REVIEWED_SUPPLY, feeBps)
        server.serverTokens[mint] = quarks
    }

    private fun supply(mint: Mint, quarks: Long) {
        server.pools.getValue(mint).supply = quarks
    }

    private suspend fun card() = WithdrawalAuthorizer(signed, store).review(owner, server.verifiedRate!!.currency).getOrThrow()

    private suspend fun review(amount: Long): WithdrawalAuthorization =
        WithdrawalAuthorizer(signed, store).authorize(owner, card(), amount, destination, destinationOwner).getOrThrow()

    private suspend fun submit(authorization: WithdrawalAuthorization, at: Long = SWIPE) =
        executor.submit(authorization, owner, at)

    private fun kept(): WithdrawalAttempt = store.attempts.getValue(account)

    /** `price-conversion-fees-just-under-half-a-cent`: two sales whose fees are 52,228 and 31,913, shown as $0.08. */
    private suspend fun reviewTwoSales(): WithdrawalAuthorization {
        server.fee = 250_000
        server.serverDollars = 6_000
        hold(jeffy, 5_000_000_000_000)
        hold(mock, 20_000_000_000_000)
        val authorization = review(8_420_000)
        assertEquals(
            listOf(
                AuthorizedSell(jeffy, 5_000_000_000_000, 5_170_571, 100, 5_222_799),
                AuthorizedSell(mock, 3_054_809_247_429, 3_159_288, 100, 3_191_201),
            ),
            authorization.sells,
        )
        assertEquals(84_141, authorization.sells.sumOf { it.feeUsdMicros!! })
        return authorization
    }

    /** Leaves the first sale CREATED on the server and unpaid, as a lost connection would. Returns its record. */
    private suspend fun leaveCreated(authorization: WithdrawalAuthorization): WithdrawalAttempt {
        server.sellScripts += Submit.LeftCreated(SwapError.Timeout())
        server.fundError = IOException("offline")
        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        server.fundError = null
        assertEquals(SwapState.CREATED, server.swaps.values.single().view.state)
        signed.signedFundings.clear()
        return kept()
    }

    /** Sends the first sale, as a new swap or by paying for one the server already holds CREATED. */
    private suspend fun first(created: Boolean, authorization: WithdrawalAuthorization): WithdrawalSellRecord? =
        if (created) leaveCreated(authorization).sells.single() else null

    private fun assertNothingSigned(what: String) {
        assertEquals(emptyList(), signed.signedSells + signed.signedSends + signed.signedFundings, "$what signed")
        assertEquals(emptyList(), server.sells, "$what sold")
        assertEquals(emptyList(), server.withdrawals, "$what sent")
        assertEquals(emptyList(), server.funded, "$what paid")
    }

    /** That a swap left CREATED is still that, unpaid, and kept under the same ids with the figures it had. */
    private fun assertStillCreated(record: WithdrawalAttempt, outcome: WithdrawalOutcome, what: String): Throwable? {
        val pending = assertIs<WithdrawalOutcome.Pending>(outcome, what)
        val swap = server.swaps.values.single()
        assertEquals(SwapState.CREATED, swap.view.state, what)
        assertEquals(record.sells.last().swapId, swap.view.id, "$what id")
        assertEquals(record, kept(), "$what record")
        assertEquals(1, server.sells.size, "$what sold once")
        assertEquals(emptyList(), signed.signedFundings, "$what signed")
        assertEquals(emptyList(), server.funded, "$what paid")
        assertEquals(emptyList(), server.withdrawals, "$what sent")
        return pending.cause
    }

    // region The record of the final price

    @Test
    fun `the final price is kept under the same ids before the sale goes out`() = runTest {
        for (created in listOf(false, true)) WithdrawalFinalPriceTest().keptBeforeDispatch(created)
    }

    private suspend fun keptBeforeDispatch(created: Boolean) {
        val what = if (created) "created" else "new"
        val authorization = reviewTwoSales()
        val before = first(created, authorization)
        val calls = mutableListOf<Pair<WithdrawalSellRecord, Int>>()
        store.afterReplace = { next ->
            val out = if (created) signed.signedFundings.size else signed.signedSells.size
            next.sells.singleOrNull()?.let { calls += it to out }
        }
        signed.onDispatch = { supply(jeffy, FIRST_SUPPLY) }

        submit(authorization)

        val (final, out) = calls.first { (record, _) -> record.feeUsdMicros == 52_236L }
        assertEquals(0, out, "$what was signed before it was kept")
        assertEquals(WithdrawalSellState.Dispatched, final.state, what)
        val ids = before ?: calls.first().first
        assertEquals(ids.swapId to ids.fundingIntentId, final.swapId to final.fundingIntentId, "$what ids")
        assertEquals(5_000_000_000_000, final.quarks, what)
        assertEquals(final.swapId, server.sells.first().swapId, what)
    }

    @Test
    fun `a final price that can't be kept sells nothing, and its swap is let go once that can be kept`() = runTest {
        val authorization = reviewTwoSales()
        signed.onDispatch = { store.failWrites = true }

        val pending = assertIs<WithdrawalOutcome.Pending>(submit(authorization))

        assertIs<WithdrawalError.NotKept>(pending.cause)
        assertNothingSigned("not kept")
        val record = kept().sells.single()
        assertEquals(jeffy to 5_000_000_000_000, record.from to record.quarks)

        // Nothing was signed under the ids and the server doesn't have them, so they are given up and never sent again.
        store.failWrites = false
        signed.onDispatch = {}
        executor = newExecutor()
        assertIs<WithdrawalOutcome.Failed>(submit(authorization, SWIPE + 1))
        assertNothingSigned("not kept, asked again")
        assertNull(store.attempts[account])
    }

    @Test
    fun `a final price that can't be kept leaves a created sale unpaid`() = runTest {
        val authorization = reviewTwoSales()
        val record = leaveCreated(authorization)
        signed.onDispatch = {
            supply(jeffy, FIRST_SUPPLY)
            store.failWrites = true
        }

        assertStillCreated(record, submit(authorization), "not kept")
    }

    /** Another writer got there first: its record stays as it is, and nothing is sent on the strength of the old one. */
    @Test
    fun `a record changed since the last check is never written over`() = runTest {
        for (created in listOf(false, true)) WithdrawalFinalPriceTest().neverWrittenOver(created)
    }

    private suspend fun neverWrittenOver(created: Boolean) {
        val what = if (created) "created" else "new"
        val authorization = reviewTwoSales()
        first(created, authorization)
        var newer: WithdrawalAttempt? = null
        signed.onDispatch = {
            newer = kept().copy(startedAtMillis = SWIPE + 5)
            store.attempts[account] = newer!!
        }

        assertIs<WithdrawalOutcome.Pending>(submit(authorization), what)

        assertEquals(newer, kept(), what)
        assertEquals(emptyList(), signed.signedSells.drop(if (created) 1 else 0), what)
        assertEquals(emptyList(), signed.signedFundings, what)
        assertEquals(emptyList(), server.withdrawals, what)
    }

    /** A stopped sale is over: the same approval starts again under new ids, at the price there is then. */
    @Test
    fun `a sale stopped at dispatch isn't retried, and a fresh one gets its own ids`() = runTest {
        val authorization = reviewTwoSales()
        val ids = mutableListOf<WithdrawalSellRecord>()
        store.afterReplace = { next -> next.sells.firstOrNull()?.let { ids += it } }
        var dispatches = 0
        signed.onDispatch = {
            dispatches++
            server.pools.getValue(jeffy).feeBps = 101
        }
        assertIs<WithdrawalOutcome.Failed>(submit(authorization))
        assertEquals(1, dispatches)
        assertNothingSigned("stopped")
        val stopped = ids.single()

        signed.onDispatch = {}
        server.pools.getValue(jeffy).feeBps = 100
        supply(jeffy, FIRST_SUPPLY)
        val again = review(8_420_000)
        assertIs<WithdrawalOutcome.Sent>(submit(again, SWIPE + 1))
        assertTrue(server.sells.none { it.swapId == stopped.swapId || it.fundingIntentId == stopped.fundingIntentId })
        assertTrue(server.withdrawals.single().grossUsdMicros in 8_335_800..8_420_000)
    }

    // endregion

    /** All of a balance worth CA$5.21, topped up from Dollars. */
    private suspend fun reviewCad(): WithdrawalAuthorization {
        server.verifiedRate = Rate(1.2, CurrencyCode.CAD)
        server.fee = 250_000
        server.serverDollars = 1_000_000
        hold(jeffy, 4_160_295_888_778, feeBps = 0)
        val authorization = review(card().ceilingMicros())
        assertEquals(listOf(4_160_295_888_778), authorization.sells.map { it.quarks })
        return authorization
    }

    // region A funding that may have been paid at an earlier price

    /**
     * Leaves the first sale signed at a fee of 52,236 with its answer lost, still CREATED to every lookup, and
     * puts the price back to the reviewed 52,228.
     */
    private suspend fun loseFirstFunding(authorization: WithdrawalAuthorization): WithdrawalSellRecord {
        signed.onDispatch = { supply(jeffy, FIRST_SUPPLY) }
        server.sellScripts += Submit.LeftCreated(SwapError.Timeout())
        signed.onFund = { Result.failure(IOException("lost")) }
        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        val record = kept().sells.single()
        assertEquals(52_236, record.feeUsdMicros)
        assertEquals(SwapState.CREATED, server.swaps.values.single().view.state)
        signed.onDispatch = { }
        supply(jeffy, REVIEWED_SUPPLY)
        return record
    }

    /** The retry's first sale is kept at its dearer fee, and the second goes out beside it under the send's own ids. */
    private fun assertSecondSaleSent(record: WithdrawalSellRecord, outcome: WithdrawalOutcome, what: String) {
        assertIs<WithdrawalOutcome.Sent>(outcome, what)
        assertEquals(listOf(jeffy, mock), server.sells.map { it.from }, "$what sold")
        assertEquals(record.swapId, server.sells.first().swapId, "$what first kept")
        assertTrue(record.fundingIntentId in signed.fundingIntents, "$what first paid under its ids")
        assertEquals(1, server.withdrawals.size, "$what sent")
    }

    @Test
    fun `a retry the server already has keeps the higher fee it may have been paid at`() = runTest {
        for (restart in listOf(false, true)) {
            val what = "restart=$restart"
            val wallet = WithdrawalFinalPriceTest()
            val authorization = wallet.reviewTwoSales()
            val record = wallet.loseFirstFunding(authorization)
            if (restart) wallet.executor = wallet.newExecutor()
            val records = mutableListOf<WithdrawalAttempt>()
            wallet.store.afterReplace = { records += it }
            wallet.signed.onFund = { Result.failure(ALREADY_EXISTS) }
            wallet.server.onAwait = { wallet.supply(wallet.mock, SECOND_SUPPLY) }

            wallet.assertSecondSaleSent(record, wallet.submit(authorization, SWIPE + 1), what)

            assertTrue(records.first { it.sells.isNotEmpty() }.sells.first().feeUsdMicros == 52_236L, what)
        }
    }

    @Test
    fun `a retry cut off once signed leaves the higher fee on record`() = runTest {
        val authorization = reviewTwoSales()
        val record = loseFirstFunding(authorization)
        signed.onFund = { awaitCancellation() }
        val cutOff = launch { submit(authorization, SWIPE + 1) }
        runCurrent()
        assertEquals(2, signed.signedFundings.size)
        cutOff.cancelAndJoin()

        assertEquals(record, kept().sells.single())

        executor = newExecutor()
        server.finalize(record.swapId)
        supply(mock, SECOND_SUPPLY)
        assertSecondSaleSent(record, submit(authorization, SWIPE + 2), "cut off")
    }

    @Test
    fun `a retry at a higher price is kept before it goes out`() = runTest {
        val authorization = reviewTwoSales()
        val before = leaveCreated(authorization).sells.single()
        assertEquals(52_228, before.feeUsdMicros)
        var atDispatch: Long? = null
        signed.onDispatch = { supply(jeffy, FIRST_SUPPLY) }
        signed.onFund = {
            atDispatch = kept().sells.single().feeUsdMicros
            Result.failure(IOException("lost"))
        }

        assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1))

        assertEquals(52_236, atDispatch)
        val record = kept().sells.single()
        assertEquals(before.swapId to before.fundingIntentId, record.swapId to record.fundingIntentId)
        assertEquals(52_236, record.feeUsdMicros)
    }

    /** Nothing says what the lost funding was signed at, and today's quote isn't an answer. */
    @Test
    fun `an unpaid sale with no usable record of its fee is left unpaid under its ids`() = runTest {
        for ((what, spoil) in SPOILED_FEES) {
            val wallet = WithdrawalFinalPriceTest()
            val authorization = wallet.reviewTwoSales()
            wallet.leaveCreated(authorization)
            val spoiled = wallet.kept().let { it.copy(sells = listOf(spoil(it.sells.single()))) }
            wallet.store.attempts[wallet.account] = spoiled
            wallet.executor = wallet.newExecutor()

            val cause = wallet.assertStillCreated(spoiled, wallet.submit(authorization, SWIPE + 1), what)

            assertEquals(wallet.jeffy, assertIs<WithdrawalError.SellFeeUnknown>(cause, what).from, what)
        }
    }

    /**
     * Once the sale is proven on record, a stopped attempt is otherwise let go by a status check or a new
     * swipe. This one's ids are all that can still settle what it was charged.
     */
    @Test
    fun `nothing lets go of a finished only sale with no usable record of its fee`() = runTest {
        for ((what, spoil) in SPOILED_FEES) {
            for (proven in listOf(false, true)) {
                val wallet = WithdrawalFinalPriceTest()
                val authorization = wallet.reviewCad()
                wallet.loseOnlySale(authorization)
                wallet.server.finalize(wallet.kept().sells.single().swapId)
                val newer = wallet.review(500_000)
                val state = if (proven) WithdrawalSellState.Proven else WithdrawalSellState.Dispatched
                val spoiled = wallet.spoil { spoil(it).copy(state = state) }

                val last = spoiled.sells.single()
                wallet.assertHeld(last, wallet.executor.status(owner, authorization.id), "$what $state status")
                wallet.assertHeld(last, wallet.executor.reconcile(owner), "$what $state reconcile")
                wallet.assertHeld(last, wallet.submit(newer, SWIPE + 1), "$what $state new swipe")
                assertEquals(spoiled, wallet.kept(), "$what $state only read")
            }
        }
    }

    @Test
    fun `a created send is paid only when every sale before it has a usable fee`() = runTest {
        for ((what, spoil) in SPOILED_FEES + ("as signed" to { it })) {
            val wallet = WithdrawalFinalPriceTest()
            val server = wallet.server
            val authorization = wallet.reviewCad()
            wallet.leaveSendCreated(authorization)
            val record = wallet.spoil(spoil)
            wallet.executor = wallet.newExecutor()

            val outcome = wallet.submit(authorization, SWIPE + 1)

            assertEquals(1, server.sells.size, what)
            assertEquals(1, server.withdrawals.size, "$what one send")
            if (what == "as signed") {
                assertIs<WithdrawalOutcome.Sent>(outcome, what)
                assertEquals(listOf(record.withdrawal!!.fundingIntentId), server.funded, what)
                continue
            }
            val pending = assertIs<WithdrawalOutcome.Pending>(outcome, what)
            assertEquals(wallet.jeffy, assertIs<WithdrawalError.SellFeeUnknown>(pending.cause, what).from, what)
            assertEquals(record, wallet.kept(), what)
            assertEquals(emptyList(), server.funded, "$what paid")
            assertEquals(emptyList(), wallet.signed.signedFundings, "$what signed")
        }
    }

    /** Sells the only balance and loses the answer. Returns its record. */
    private suspend fun loseOnlySale(authorization: WithdrawalAuthorization): WithdrawalSellRecord {
        server.sellScripts += Submit.Unanswered(landed = true, await = FakeWithdrawalTransport.Await.Hang)
        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        return kept().sells.single()
    }

    /** Runs the sale, then leaves the send CREATED on the server and unpaid. */
    private suspend fun leaveSendCreated(authorization: WithdrawalAuthorization) {
        server.withdrawScripts += Submit.LeftCreated(SwapError.Timeout())
        server.fundError = IOException("offline")
        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        server.fundError = null
        assertEquals(WithdrawalSellState.Proven, kept().sells.single().state)
        signed.signedFundings.clear()
    }

    /** Rewrites the fee of the only sale on record. */
    private fun spoil(change: (WithdrawalSellRecord) -> WithdrawalSellRecord): WithdrawalAttempt =
        kept().let { it.copy(sells = listOf(change(it.sells.single()))) }.also { store.attempts[account] = it }

    /** That nothing followed [sale], which is still kept under its ids and as it was recorded. */
    private fun assertHeld(sale: WithdrawalSellRecord, outcome: WithdrawalOutcome, what: String) {
        val pending = assertIs<WithdrawalOutcome.Pending>(outcome, what)
        assertEquals(sale.from, assertIs<WithdrawalError.SellFeeUnknown>(pending.cause, what).from, what)
        assertEquals(sale, kept().sells.single().copy(state = sale.state), "$what record")
        assertEquals(listOf(sale.swapId), server.sells.map { it.swapId }, "$what sold once")
        assertEquals(emptyList(), server.withdrawals, "$what sent")
        assertEquals(emptyList(), signed.signedSends, "$what signed")
    }

    // endregion

    private companion object {
        const val SWIPE = 1_700_000_000_000L
        const val REVIEWED_SUPPLY = 500_000_000_000_000L

        /** Where the first sale's fee is 52,236. */
        const val FIRST_SUPPLY = 501_500_000_000_000L

        /** Where the second sale's fee is 32,768. */
        const val SECOND_SUPPLY = 502_000_000_000_000L

        val ALREADY_EXISTS = SubmitIntentError.StaleState(listOf("intent already exists"))

        val SPOILED_FEES = mapOf<String, (WithdrawalSellRecord) -> WithdrawalSellRecord>(
            "missing" to { it.copy(soldUsdMicros = null) },
            "negative fee" to { it.copy(soldUsdMicros = it.proceedsUsdMicros - 1) },
            "negative worth" to { it.copy(soldUsdMicros = -1, proceedsUsdMicros = -2) },
            "wrapped" to { it.copy(soldUsdMicros = Long.MIN_VALUE) },
            "too big to add up" to { it.copy(soldUsdMicros = Long.MAX_VALUE, proceedsUsdMicros = 0) },
            "one short of that" to { it.copy(soldUsdMicros = Long.MAX_VALUE - 1, proceedsUsdMicros = 0) },
        )
    }
}
