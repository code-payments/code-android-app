package com.flipcash.shared.payments.withdrawal

import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Submit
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
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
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

    private fun newExecutor() = WithdrawalExecutor(signed, store, trust = { true })

    private fun hold(mint: Mint, quarks: Long, feeBps: Int = 100) {
        server.pools[mint] = FakeWithdrawalTransport.Pool(mint, REVIEWED_SUPPLY, feeBps)
        server.serverTokens[mint] = quarks
    }

    private fun supply(mint: Mint, quarks: Long) {
        server.pools.getValue(mint).supply = quarks
    }

    private suspend fun card() = WithdrawalAuthorizer(signed).review(owner, server.verifiedRate!!.currency).getOrThrow()

    private suspend fun review(amount: Long): WithdrawalAuthorization =
        WithdrawalAuthorizer(signed).authorize(owner, card(), amount, destination, destinationOwner).getOrThrow()

    private suspend fun submit(authorization: WithdrawalAuthorization, at: Long = SWIPE) =
        executor.submit(authorization, owner, at)

    private fun kept(): WithdrawalAttempt = store.attempts.getValue(account)

    /** `price-conversion-fees-just-under-half-a-cent`: two sales whose fees are 52,228 and 32,762, shown as $0.08. */
    private suspend fun reviewTwoSales(): WithdrawalAuthorization {
        server.fee = 250_000
        server.serverDollars = 6_000
        hold(jeffy, 5_000_000_000_000)
        hold(mock, 20_000_000_000_000)
        val authorization = review(8_420_000)
        assertEquals(
            listOf(
                AuthorizedSell(jeffy, 5_000_000_000_000, 5_170_571, 100, 5_222_799),
                AuthorizedSell(mock, 3_136_180_710_848, 3_243_429, 100, 3_276_191),
            ),
            authorization.sells,
        )
        assertEquals(84_990, authorization.sells.sumOf { it.feeUsdMicros!! })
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

    // region What is held to the review

    /** The whole amount sold isn't on the review, so it may show a cent more when each figure that is there doesn't. */
    @Test
    fun `a gross that shows a cent more is still sent when every reviewed figure shows the same`() = runTest {
        for (move in listOf("before the swipe", "at dispatch")) {
            val wallet = WithdrawalFinalPriceTest()
            val server = wallet.server
            val signed = wallet.signed
            server.fee = 250_000
            wallet.hold(jeffy, 500 * TOKEN)
            wallet.hold(mock, 2_000 * TOKEN)
            val authorization = wallet.review(8_130_000)
            assertEquals(listOf(5_222_799L, 2_989_322L), authorization.sells.map { it.soldUsdMicros })
            assertEquals(listOf(52_228L, 29_893L), authorization.sells.map { it.feeUsdMicros })

            val rise = suspend { server.pools.values.forEach { it.supply = REVIEWED_SUPPLY + 400 * TOKEN } }
            if (move == "at dispatch") signed.onDispatch = rise else rise()
            val sent = assertIs<WithdrawalOutcome.Sent>(wallet.submit(authorization), move)

            // $8.21 is now $8.22, while the rows still show $5.22, $2.99 and a conversion fee of $0.08.
            assertEquals(
                listOf(5_224_632L, 2_990_371L),
                signed.signedSells.map { it.localFiat.nativeAmount.quarks },
                move,
            )
            assertEquals(8_130_000, server.withdrawals.single().grossUsdMicros, move)
            assertEquals(250_000, server.withdrawals.single().feeUsdMicros, move)
            assertEquals(7_880_000, sent.receipt.netUsdMicros, move)
        }
    }

    // endregion

    // region Later sales are held to what earlier ones were charged

    /**
     * `approve-conversion-fees-cross-a-cent`, one sale at a time. The first is charged 52,236 rather than the
     * 52,228 reviewed, which leaves no room for the second's 32,768: together they show $0.09.
     */
    @Test
    fun `a second sale is held to the fee the first was charged, not the one reviewed`() = runTest {
        for (created in listOf(false, true)) {
            WithdrawalFinalPriceTest().secondSaleStops(created)
        }
    }

    private suspend fun secondSaleStops(created: Boolean) {
        val what = if (created) "created" else "new"
        val authorization = reviewTwoSales()
        val before = first(created, authorization)
        val records = mutableListOf<WithdrawalAttempt>()
        store.afterReplace = { records += it }
        signed.onDispatch = { if (server.serverTokens.getValue(jeffy) > 0) supply(jeffy, FIRST_SUPPLY) }
        server.onAwait = { supply(mock, SECOND_SUPPLY) }

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization), what)

        val exceeded = assertIs<WithdrawalError.SellExceedsReview>(failed.cause, what)
        assertEquals(mock to ReviewFigure.ConversionFee, exceeded.from to exceeded.figure, what)
        assertEquals(WithdrawalScreen.PartialConversion, failed.screen, what)
        assertEquals(1, failed.completedSells, what)
        assertEquals(listOf(jeffy), server.sells.map { it.from }, what)
        assertEquals(if (created) 1 else 0, server.funded.size, "$what paid")
        assertEquals(emptyList(), signed.signedSends, what)
        assertEquals(emptyList(), server.withdrawals, what)
        assertEquals(emptyMap(), store.attempts, what)
        val charged = records.last().sells.single()
        assertEquals(52_236, charged.feeUsdMicros, what)
        val paid = if (created) signed.signedFundings.single() else signed.signedSells.single()
        assertEquals(charged.soldUsdMicros, paid.localFiat.nativeAmount.quarks, "$what signed as kept")
        if (before != null) assertEquals(before.swapId to before.fundingIntentId, charged.swapId to charged.fundingIntentId)
    }

    /** The same second move with the first sale charged as reviewed shows $0.08, so both go out. */
    @Test
    fun `a second sale that leaves the conversion fee as it was shown is sent`() = runTest {
        val authorization = reviewTwoSales()
        server.onAwait = { supply(mock, SECOND_SUPPLY) }

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertEquals(listOf(jeffy, mock), server.sells.map { it.from })
        assertEquals(8_420_000, server.withdrawals.single().grossUsdMicros)
    }

    @Test
    fun `a second currency that changes as the first sale goes out stops the first`() = runTest {
        val authorization = reviewTwoSales()
        // Only the second's fee moves. Its rate is above the one reviewed.
        signed.onDispatch = { server.pools.getValue(mock).feeBps = 101 }

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        assertEquals(mock, assertIs<WithdrawalError.SellChanged>(failed.cause).from)
        assertEquals(WithdrawalScreen.StaleRate, failed.screen)
        assertEquals(0, failed.completedSells)
        assertNothingSigned("second changed")
        assertEquals(emptyMap(), store.attempts)
    }

    @Test
    fun `a second currency that changes leaves a created first sale unpaid`() = runTest {
        val authorization = reviewTwoSales()
        val record = leaveCreated(authorization)
        signed.onDispatch = { server.pools.getValue(mock).feeBps = 101 }

        assertStillCreated(record, submit(authorization), "second changed")
    }

    // endregion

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
    fun `a final price that can't be kept sells nothing and stays pending under its ids`() = runTest {
        val authorization = reviewTwoSales()
        signed.onDispatch = { store.failWrites = true }

        val pending = assertIs<WithdrawalOutcome.Pending>(submit(authorization))

        assertIs<WithdrawalError.NotKept>(pending.cause)
        assertNothingSigned("not kept")
        val record = kept().sells.single()
        assertEquals(jeffy to 5_000_000_000_000, record.from to record.quarks)

        // The ids may stand for a sale nobody can account for, so they are looked for and never sent again.
        store.failWrites = false
        signed.onDispatch = {}
        executor = newExecutor()
        assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1))
        assertNothingSigned("not kept, asked again")
        assertEquals(record, kept().sells.single())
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

    /** The answer to the first sale is lost. A new process finds it, and still holds the second to what it cost. */
    @Test
    fun `a lost answer and a restart keep the fee the first sale was charged`() = runTest {
        val authorization = reviewTwoSales()
        signed.onDispatch = { supply(jeffy, FIRST_SUPPLY) }
        server.sellScripts += Submit.Unanswered(landed = true, await = FakeWithdrawalTransport.Await.Hang)

        assertIs<WithdrawalOutcome.Pending>(submit(authorization))

        val record = kept().sells.single()
        assertEquals(52_236, record.feeUsdMicros)
        assertEquals(record.soldUsdMicros, signed.signedSells.single().localFiat.nativeAmount.quarks)

        executor = newExecutor()
        server.finalize(record.swapId)
        supply(mock, SECOND_SUPPLY)
        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization, SWIPE + 1))

        assertEquals(ReviewFigure.ConversionFee, assertIs<WithdrawalError.SellExceedsReview>(failed.cause).figure)
        assertEquals(WithdrawalScreen.PartialConversion, failed.screen)
        assertEquals(1, failed.completedSells)
        assertEquals(listOf(record.swapId), server.sells.map { it.swapId })
        assertEquals(emptyList(), server.withdrawals)
    }

    /** Nothing says what the finished sale was charged, and the reviewed fee isn't an answer, so nothing more goes out. */
    @Test
    fun `a finished sale with no record of its fee holds the rest as pending`() = runTest {
        val authorization = reviewTwoSales()
        server.sellScripts += Submit.Unanswered(landed = true, await = FakeWithdrawalTransport.Await.Hang)
        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        val lost = kept().let { it.copy(sells = listOf(it.sells.single().copy(soldUsdMicros = null))) }
        store.attempts[account] = lost
        server.finalize(lost.sells.single().swapId)
        executor = newExecutor()

        repeat(2) { again ->
            val pending = assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1 + again))
            assertEquals(jeffy, assertIs<WithdrawalError.SellFeeUnknown>(pending.cause).from)
        }

        val record = kept().sells.single()
        assertEquals(lost.sells.single().swapId to null, record.swapId to record.soldUsdMicros)
        assertEquals(1, server.sells.size)
        assertEquals(emptyList(), server.withdrawals)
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
            supply(jeffy, FIRST_SUPPLY * 2)
        }
        assertIs<WithdrawalOutcome.Failed>(submit(authorization))
        assertEquals(1, dispatches)
        assertNothingSigned("stopped")
        val stopped = ids.single()

        signed.onDispatch = {}
        supply(jeffy, FIRST_SUPPLY)
        val again = review(8_420_000)
        assertIs<WithdrawalOutcome.Sent>(submit(again, SWIPE + 1))
        assertTrue(server.sells.none { it.swapId == stopped.swapId || it.fundingIntentId == stopped.fundingIntentId })
        assertEquals(8_420_000, server.withdrawals.single().grossUsdMicros)
    }

    // endregion

    // region Six decimals go over the wire

    /**
     * CA$5.2149996 shows as 5.21, and in the six decimals that are signed it is 5.215000, which shows as 5.22.
     * It stops before it is sold, or paid for.
     */
    @Test
    fun `a worth the signed decimals would show as more is never sold`() = runTest {
        for (moved in MISSTATED_SUPPLIES) {
            val what = "at $moved"
            val new = WithdrawalFinalPriceTest()
            val authorization = new.reviewCad()
            new.signed.onDispatch = { new.supply(new.jeffy, moved) }
            val failed = assertIs<WithdrawalOutcome.Failed>(new.submit(authorization), what)
            val misstated = assertIs<WithdrawalError.SellMisstated>(failed.cause, what)
            assertEquals(521L to 522L, misstated.checkedUnits to misstated.signedUnits, what)
            assertEquals(WithdrawalScreen.StaleRate, failed.screen, what)
            assertEquals(0, failed.completedSells, what)
            new.assertNothingSigned(what)
            assertEquals(emptyMap(), new.store.attempts, what)

            val created = WithdrawalFinalPriceTest()
            val approved = created.reviewCad()
            val record = created.leaveCreated(approved)
            created.supply(created.jeffy, moved)
            repeat(2) { again ->
                val cause = created.assertStillCreated(record, created.submit(approved, SWIPE + again), "$what created")
                assertIs<WithdrawalError.SellMisstated>(cause, "$what created")
            }
        }
    }

    @Test
    fun `a worth the signed decimals show the same is sold, and a created one paid for`() = runTest {
        val new = WithdrawalFinalPriceTest()
        val authorization = new.reviewCad()
        new.signed.onDispatch = { new.supply(new.jeffy, MATCHING_SUPPLY) }
        assertIs<WithdrawalOutcome.Sent>(new.submit(authorization))
        assertEquals(1, new.signed.signedSells.size)

        val created = WithdrawalFinalPriceTest()
        val approved = created.reviewCad()
        val record = created.leaveCreated(approved)
        created.supply(created.jeffy, MATCHING_SUPPLY)
        assertIs<WithdrawalOutcome.Sent>(created.submit(approved))
        assertEquals(listOf(record.sells.single().fundingIntentId), created.server.funded)
        assertEquals(1, created.server.sells.size)
        assertEquals(
            new.signed.signedSells.single().localFiat.nativeAmount,
            created.signed.signedFundings.single().localFiat.nativeAmount,
        )
    }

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

    // endregion

    // region The amount typed

    /** The Dollars behind a typed amount are whole micros, and what they are worth can be a hair off it. */
    @Test
    fun `a send from Dollars signs the amount typed, new or created`() = runTest {
        val typed = listOf(
            Rate(1.0, CurrencyCode.USD) to 2_010_000L,
            Rate(1.2, CurrencyCode.CAD) to 310_000L,
            Rate(1.4, CurrencyCode.CAD) to 10_000_000L,
            Rate(157.25, CurrencyCode.JPY) to 1_200_000_000L,
        )
        for ((rate, amount) in typed) {
            for (created in listOf(false, true)) {
                val what = "${rate.currency} $amount created=$created"
                val wallet = WithdrawalFinalPriceTest()
                val server = wallet.server
                server.verifiedRate = rate
                server.fee = 250_000
                server.serverDollars = 20_000_000
                val authorization = wallet.review(amount)
                assertEquals(amount, authorization.amountMicros, what)
                assertEquals(authorization.grossUsdMicros - 250_000, authorization.netUsdMicros, "$what one flat fee")
                if (created) {
                    server.withdrawScripts += Submit.LeftCreated(SwapError.Timeout())
                    server.fundError = IOException("offline")
                    assertIs<WithdrawalOutcome.Pending>(wallet.submit(authorization), what)
                    server.fundError = null
                    wallet.signed.signedFundings.clear()
                }

                val sent = assertIs<WithdrawalOutcome.Sent>(wallet.submit(authorization), what)

                assertEquals(authorization.netUsdMicros, sent.receipt.netUsdMicros, what)
                assertEquals(1, server.withdrawals.size, what)
                val wire = (if (created) wallet.signed.signedFundings else wallet.signed.signedSends).single()
                assertEquals(amount, wire.localFiat.nativeAmount.quarks, "$what native")
                assertEquals(rate.currency, wire.localFiat.nativeAmount.currencyCode, "$what currency")
                assertEquals(authorization.grossUsdMicros, wire.localFiat.underlyingTokenAmount.quarks, "$what quarks")
                assertNotNull(wire.verifiedState, "$what proof")
            }
        }
    }

    // endregion

    private companion object {
        const val SWIPE = 1_700_000_000_000L
        const val TOKEN = 10_000_000_000L
        const val REVIEWED_SUPPLY = 500_000_000_000_000L

        /** Where the first sale's fee is 52,236. */
        const val FIRST_SUPPLY = 501_500_000_000_000L

        /** Where the second sale's fee is 32,768. */
        const val SECOND_SUPPLY = 502_000_000_000_000L

        const val MATCHING_SUPPLY = 500_001_000_000_000L
        val MISSTATED_SUPPLIES = listOf(500_002_182_684_788L, 500_003_055_759_122L)
    }
}
