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
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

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

    private suspend fun card() = WithdrawalAuthorizer(signed, store).review(owner, server.verifiedRate!!.currency).getOrThrow()

    private suspend fun review(amount: Long): WithdrawalAuthorization =
        WithdrawalAuthorizer(signed, store).authorize(owner, card(), amount, destination, destinationOwner).getOrThrow()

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

    /** The rate is the reviewed one, whichever way it moves and however little, or nothing is sent. */
    @Test
    fun `a send at any rate but the reviewed one is refused, new or created`() = runTest {
        for ((amount, moved) in RATE_MOVES) {
            for (created in listOf(false, true)) {
                val what = "$amount at $moved created=$created"
                val wallet = WithdrawalFinalPriceTest()
                val server = wallet.server
                server.verifiedRate = Rate(1.4, CurrencyCode.CAD)
                server.fee = 250_000
                server.serverDollars = 90_000_000
                val authorization = wallet.review(amount)
                if (created) {
                    server.withdrawScripts += Submit.LeftCreated(SwapError.Timeout())
                    server.fundError = IOException("offline")
                    assertIs<WithdrawalOutcome.Pending>(wallet.submit(authorization), what)
                    server.fundError = null
                    wallet.signed.signedFundings.clear()
                    wallet.signed.signedSends.clear()
                }
                val record = wallet.store.attempts[wallet.account]
                wallet.moveRate(moved)

                val outcome = wallet.submit(authorization, SWIPE + 1)

                if (created) {
                    assertIs<WithdrawalOutcome.Pending>(outcome, what)
                    assertEquals(SwapState.CREATED, server.swaps.values.single().view.state, what)
                    assertEquals(emptyList(), server.funded, "$what paid")
                } else {
                    val failed = assertIs<WithdrawalOutcome.Failed>(outcome, what)
                    assertEquals(WithdrawalFailure.StaleRate to WithdrawalScreen.StaleRate, failed.failure to failed.screen, what)
                    assertEquals(emptyList(), server.withdrawals, "$what sent")
                }
                assertEquals(record, wallet.store.attempts[wallet.account], "$what record")
                assertEquals(emptyList(), wallet.signed.signedSends + wallet.signed.signedFundings, "$what signed")
            }
        }
    }

    @Test
    fun `a rate that moves as the send goes out signs nothing`() = runTest {
        for ((amount, moved) in RATE_MOVES) {
            val what = "$amount at $moved"
            val wallet = WithdrawalFinalPriceTest()
            wallet.server.verifiedRate = Rate(1.4, CurrencyCode.CAD)
            wallet.server.fee = 250_000
            wallet.server.serverDollars = 90_000_000
            val authorization = wallet.review(amount)
            wallet.signed.onDispatch = { wallet.moveRate(moved) }

            val failed = assertIs<WithdrawalOutcome.Failed>(wallet.submit(authorization), what)

            assertEquals(WithdrawalFailure.StaleRate to WithdrawalScreen.StaleRate, failed.failure to failed.screen, what)
            wallet.assertNothingSigned(what)
            assertEquals(emptyMap(), wallet.store.attempts, what)
        }
    }

    @Test
    fun `a rate that moves after the last sale holds back the send, new or created`() = runTest {
        for (moved in listOf(1.2000001, 1.19)) {
            for (created in listOf(false, true)) {
                val what = "$moved created=$created"
                val wallet = WithdrawalFinalPriceTest()
                val server = wallet.server
                val authorization = wallet.reviewCad()
                if (created) {
                    server.withdrawScripts += Submit.LeftCreated(SwapError.Timeout())
                    server.fundError = IOException("offline")
                    assertIs<WithdrawalOutcome.Pending>(wallet.submit(authorization), what)
                    server.fundError = null
                    val record = wallet.kept()
                    wallet.signed.signedFundings.clear()
                    wallet.moveRate(moved)

                    assertIs<WithdrawalOutcome.Pending>(wallet.submit(authorization, SWIPE + 1), what)

                    assertEquals(record, wallet.kept(), what)
                    assertEquals(emptyList(), server.funded, "$what paid")
                    assertEquals(emptyList(), wallet.signed.signedFundings, "$what signed")
                } else {
                    server.onAwait = { wallet.moveRate(moved) }

                    val failed = assertIs<WithdrawalOutcome.Failed>(wallet.submit(authorization), what)

                    assertEquals(WithdrawalScreen.PartialConversion to 1, failed.screen to failed.completedSells, what)
                    assertEquals(emptyList(), server.withdrawals, "$what sent")
                    assertEquals(emptyList(), wallet.signed.signedSends, "$what signed")
                }
                assertEquals(1, server.sells.size, "$what sold once")
            }
        }
    }

    // endregion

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

    /** 52,236 + 32,768 = 85,004 shows as $0.09 where $0.08 was reviewed. The retry's 52,228 would hide it. */
    private fun assertSecondSaleStopped(record: WithdrawalSellRecord, outcome: WithdrawalOutcome, what: String) {
        val failed = assertIs<WithdrawalOutcome.Failed>(outcome, what)
        val exceeded = assertIs<WithdrawalError.SellExceedsReview>(failed.cause, what)
        assertEquals(mock to ReviewFigure.ConversionFee, exceeded.from to exceeded.figure, what)
        assertEquals(WithdrawalScreen.PartialConversion to 1, failed.screen to failed.completedSells, what)
        assertEquals(listOf(record.swapId), server.sells.map { it.swapId }, "$what sold")
        assertEquals(setOf(record.fundingIntentId), signed.fundingIntents.toSet(), "$what one funding")
        assertEquals(emptyList(), server.withdrawals, "$what sent")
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

            wallet.assertSecondSaleStopped(record, wallet.submit(authorization, SWIPE + 1), what)

            assertEquals(2, wallet.signed.signedFundings.size, what)
            assertEquals(1, wallet.server.funded.size, what)
            assertTrue(records.all { it.sells.single().feeUsdMicros == 52_236L }, what)
            assertEquals(emptyMap(), wallet.store.attempts, what)
        }
    }

    @Test
    fun `a retry whose answer is lost too keeps the higher fee, across a restart`() = runTest {
        for (restart in listOf(false, true)) {
            val what = "restart=$restart"
            val wallet = WithdrawalFinalPriceTest()
            val authorization = wallet.reviewTwoSales()
            val record = wallet.loseFirstFunding(authorization)

            assertIs<WithdrawalOutcome.Pending>(wallet.submit(authorization, SWIPE + 1), what)

            assertEquals(2, wallet.signed.signedFundings.size, "$what one retry for one swipe")
            assertEquals(record, wallet.kept().sells.single(), what)

            if (restart) wallet.executor = wallet.newExecutor()
            wallet.server.finalize(record.swapId)
            wallet.supply(wallet.mock, SECOND_SUPPLY)
            wallet.assertSecondSaleStopped(record, wallet.submit(authorization, SWIPE + 2), what)
            assertEquals(2, wallet.signed.signedFundings.size, "$what paid again")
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
        assertSecondSaleStopped(record, submit(authorization, SWIPE + 2), "cut off")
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

    /** 52,236 + 32,762 = 84,998 still shows as $0.08. */
    @Test
    fun `the higher fee of a retried sale lets the rest go when the review still covers it`() = runTest {
        val authorization = reviewTwoSales()
        loseFirstFunding(authorization)
        signed.onFund = { Result.failure(ALREADY_EXISTS) }

        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))

        assertEquals(listOf(jeffy, mock), server.sells.map { it.from })
        assertEquals(1, server.withdrawals.size)
    }

    /**
     * The first sale may already be paid at 52,236, and the second now takes 32,768: 85,004 shows as $0.09.
     * Today's 52,228 would make it 84,996, which shows as the $0.08 reviewed. Paying again under the same ids
     * would only finish a sale the rest can't follow, so it isn't paid.
     */
    @Test
    fun `a retry isn't paid once the next sale no longer fits beside the higher fee`() = runTest {
        for (move in listOf("before the retry", "at dispatch")) {
            for (restart in listOf(false, true)) {
                val what = "$move restart=$restart"
                val wallet = WithdrawalFinalPriceTest()
                val authorization = wallet.reviewTwoSales()
                wallet.loseFirstFunding(authorization)
                val record = wallet.kept()
                wallet.signed.signedFundings.clear()
                wallet.signed.onFund = { Result.success(Unit) }
                if (restart) wallet.executor = wallet.newExecutor()
                var dispatches = 0
                if (move == "before the retry") wallet.supply(wallet.mock, SECOND_SUPPLY)
                wallet.signed.onDispatch = {
                    dispatches++
                    wallet.supply(wallet.mock, SECOND_SUPPLY)
                }

                repeat(2) { again ->
                    val outcome = wallet.submit(authorization, SWIPE + 1 + again)
                    val cause = wallet.assertStillCreated(record, outcome, what)
                    assertEquals(
                        ReviewFigure.ConversionFee,
                        assertIs<WithdrawalError.SellExceedsReview>(cause, what).figure,
                        what,
                    )
                }

                assertEquals(52_236, wallet.kept().sells.single().feeUsdMicros, what)
                assertEquals(if (move == "at dispatch") 1 else 0, dispatches, "$what reached dispatch")
            }
        }
    }

    /** Only the higher of a sale's own two fees counts: 52,228 + 32,768 = 84,996 shows as $0.08. */
    @Test
    fun `a retry never signed at more than the review is paid beside the same next sale`() = runTest {
        val authorization = reviewTwoSales()
        val record = leaveCreated(authorization).sells.single()
        assertEquals(52_228, record.feeUsdMicros)
        supply(mock, SECOND_SUPPLY)

        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))

        assertEquals(listOf(record.fundingIntentId), server.funded)
        assertEquals(record.proceedsUsdMicros + 52_228, signed.signedFundings.single().localFiat.nativeAmount.quarks)
        assertEquals(listOf(jeffy, mock), server.sells.map { it.from })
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

    @Test
    fun `a finished sale whose recorded fee can't be right holds the rest as pending`() = runTest {
        for ((what, spoil) in SPOILED_FEES) {
            val wallet = WithdrawalFinalPriceTest()
            val authorization = wallet.reviewTwoSales()
            wallet.server.sellScripts +=
                Submit.Unanswered(landed = true, await = FakeWithdrawalTransport.Await.Hang)
            assertIs<WithdrawalOutcome.Pending>(wallet.submit(authorization), what)
            val spoiled = wallet.kept().sells.single().let(spoil)
            wallet.store.attempts[wallet.account] = wallet.kept().copy(sells = listOf(spoiled))
            wallet.server.finalize(spoiled.swapId)

            val pending = assertIs<WithdrawalOutcome.Pending>(wallet.submit(authorization, SWIPE + 1), what)

            assertEquals(wallet.jeffy, assertIs<WithdrawalError.SellFeeUnknown>(pending.cause, what).from, what)
            val record = wallet.kept().sells.single()
            assertEquals(spoiled.swapId to spoiled.fundingIntentId, record.swapId to record.fundingIntentId, what)
            assertEquals(1, wallet.server.sells.size, what)
            assertEquals(emptyList(), wallet.server.withdrawals, what)
        }
    }

    /** A sale reviewed at no fee leaves a single recorded figure nothing to be added to. */
    @Test
    fun `an unpaid only sale with no usable record of its fee is left unpaid under its ids`() = runTest {
        for ((what, spoil) in SPOILED_FEES) {
            val wallet = WithdrawalFinalPriceTest()
            val authorization = wallet.reviewCad()
            wallet.leaveCreated(authorization)
            val spoiled = wallet.spoil(spoil)
            wallet.executor = wallet.newExecutor()

            val cause = wallet.assertStillCreated(spoiled, wallet.submit(authorization, SWIPE + 1), what)

            assertEquals(wallet.jeffy, assertIs<WithdrawalError.SellFeeUnknown>(cause, what).from, what)
        }
    }

    /** With no sale left there is still a send, and finalised Dollars say nothing about the fee they came out of. */
    @Test
    fun `a finished only sale with no usable record of its fee holds the send as pending`() = runTest {
        for ((what, spoil) in SPOILED_FEES) {
            val wallet = WithdrawalFinalPriceTest()
            val authorization = wallet.reviewCad()
            wallet.loseOnlySale(authorization)
            val spoiled = wallet.spoil(spoil).sells.single()
            wallet.server.finalize(spoiled.swapId)
            wallet.executor = wallet.newExecutor()

            repeat(2) { again ->
                wallet.assertHeld(spoiled, wallet.submit(authorization, SWIPE + 1 + again), what)
            }
        }
    }

    /**
     * Once the sale is proven on record, a stopped attempt is otherwise let go by a status check, a new swipe
     * or the pause. This one's ids are all that can still settle what it was charged.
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
                if (!proven) continue
                wallet.executor = WithdrawalExecutor(wallet.signed, wallet.store, trust = { false })
                wallet.assertHeld(last, wallet.submit(authorization, SWIPE + 2), "$what paused")
            }
        }
    }

    /** Only a damaged record has these. They stop or hold, rather than wrap round to a fee that fits. */
    @Test
    fun `reviewed fees too big to add up sell nothing, and hold what was already sent`() = runTest {
        for (created in listOf(false, true)) {
            val wallet = WithdrawalFinalPriceTest()
            val authorization = wallet.reviewTwoSales()
            if (created) wallet.leaveCreated(authorization)
            val damaged = authorization.copy(
                sells = authorization.sells.map { it.copy(soldUsdMicros = Long.MAX_VALUE, proceedsUsdMicros = 0) },
            )
            if (created) {
                val record = wallet.kept().copy(authorization = damaged)
                wallet.store.attempts[wallet.account] = record
                assertIs<WithdrawalError.SellFeeUnknown>(
                    wallet.assertStillCreated(record, wallet.submit(damaged, SWIPE + 1), "created"),
                )
            } else {
                val failed = assertIs<WithdrawalOutcome.Failed>(wallet.submit(damaged))
                assertIs<WithdrawalError.ReviewOutdated>(failed.cause)
                assertEquals(WithdrawalScreen.StaleRate to 0, failed.screen to failed.completedSells)
                wallet.assertNothingSigned("new")
            }
        }
    }

    @Test
    fun `a fee too big to show counts as showing more`() {
        val rate = Rate(20_000.0, CurrencyCode.CAD)
        assertTrue(rate.showsMore(0, Long.MAX_VALUE))
        assertTrue(rate.showsMore(0, 1))
        assertFalse(rate.showsMore(1, 1))
    }

    @Test
    fun `a finished only sale with its fee on record lets the send go`() = runTest {
        val authorization = reviewCad()
        val record = loseOnlySale(authorization)
        server.finalize(record.swapId)
        executor = newExecutor()

        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))

        assertEquals(listOf(record.swapId), server.sells.map { it.swapId })
        assertEquals(1, server.withdrawals.size)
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

    /** The server's final word on the send stands, whatever the record says about the sale before it. */
    @Test
    fun `a send the server finished is sent even with no usable fee before it`() = runTest {
        for ((what, spoil) in SPOILED_FEES) {
            val wallet = WithdrawalFinalPriceTest()
            val authorization = wallet.reviewCad()
            wallet.leaveSendCreated(authorization)
            wallet.server.finalize(wallet.spoil(spoil).withdrawal!!.swapId)

            assertIs<WithdrawalOutcome.Sent>(wallet.submit(authorization, SWIPE + 1), what)

            assertEquals(emptyList(), wallet.signed.signedFundings, what)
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

    private fun moveRate(fx: Double) {
        signed.now += 1.seconds
        server.verifiedRate = Rate(fx, server.verifiedRate!!.currency)
    }

    private companion object {
        const val SWIPE = 1_700_000_000_000L
        const val TOKEN = 10_000_000_000L
        const val REVIEWED_SUPPLY = 500_000_000_000_000L

        /** Where the first sale's fee is 52,236. */
        const val FIRST_SUPPLY = 501_500_000_000_000L

        /** Where the second sale's fee is 32,768. */
        const val SECOND_SUPPLY = 502_000_000_000_000L

        const val MATCHING_SUPPLY = 500_001_000_000_000L
        val ALREADY_EXISTS = SubmitIntentError.StaleState(listOf("intent already exists"))

        /** A typed amount and where 1.40 goes. The second pair needs the same Dollars at both rates. */
        val RATE_MOVES = listOf(
            100_000_000L to 1.41,
            10_000_000L to 1.4000001,
            100_000_000L to 1.39,
            10_000_000L to 1.3999999,
        )

        val SPOILED_FEES = mapOf<String, (WithdrawalSellRecord) -> WithdrawalSellRecord>(
            "missing" to { it.copy(soldUsdMicros = null) },
            "negative fee" to { it.copy(soldUsdMicros = it.proceedsUsdMicros - 1) },
            "negative worth" to { it.copy(soldUsdMicros = -1, proceedsUsdMicros = -2) },
            "wrapped" to { it.copy(soldUsdMicros = Long.MIN_VALUE) },
            "too big to add up" to { it.copy(soldUsdMicros = Long.MAX_VALUE, proceedsUsdMicros = 0) },
            "one short of that" to { it.copy(soldUsdMicros = Long.MAX_VALUE - 1, proceedsUsdMicros = 0) },
            "more than was reviewed" to { it.copy(proceedsUsdMicros = 0) },
        )
        val MISSTATED_SUPPLIES = listOf(500_002_182_684_788L, 500_003_055_759_122L)
    }
}
