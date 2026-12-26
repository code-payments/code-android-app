package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.Rational
import com.flipcash.shared.payments.withdrawal.PricingVectors.feeBps
import com.flipcash.shared.payments.withdrawal.PricingVectors.longOrNull
import com.flipcash.shared.payments.withdrawal.PricingVectors.objects
import com.getcode.opencode.internal.extensions.fractionDigits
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
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/**
 * Runs `pricing_approvals`, `pricing_approval_sequences` and `pricing_sweep` of the shared vectors through the
 * production authorizer, executor and transport: what the review showed, what a swipe on it signs and what the
 * receipt says have to agree, and a swipe that would push any figure past the review has to stop before anything
 * is signed.
 */
@RunWith(RobolectricTestRunner::class)
class WithdrawalPricingApprovalTest {

    private val accountKey = PublicKey(List(32) { 1 })
    private val owner = mockk<AccountCluster>(relaxed = true) {
        every { authorityPublicKey } returns accountKey
    }
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })

    /** Mints in the order the vectors' ids sort in, since balances worth the same fund in id order. */
    private val mints: Map<String, Mint> = listOf("bits", "jeffy", "mock", "speck", "whale")
        .zip((7..11).map { n -> Mint(List(32) { n.toByte() }) }.sortedBy { it.base58() })
        .toMap()

    /** [transport] is the server; [signed] is the shipped transport in front of it. */
    private class Wallet(
        val transport: FakeWithdrawalTransport,
        val signed: SignedWithdrawalTransport,
        val store: InMemoryWithdrawalStore,
        val executor: WithdrawalExecutor,
    )

    private fun wallet(transport: FakeWithdrawalTransport): Wallet {
        val signed = SignedWithdrawalTransport(transport, owner)
        val store = InMemoryWithdrawalStore()
        return Wallet(transport, signed, store, WithdrawalExecutor(signed, store, trust = { true }))
    }

    private fun wallet(rate: Rate, fee: Long, dollars: Long, sources: List<JSONObject>): Wallet {
        val transport = FakeWithdrawalTransport(accountKey.base58())
        transport.verifiedRate = rate
        transport.fee = fee
        transport.serverDollars = dollars
        transport.show(sources)
        return wallet(transport)
    }

    private fun mint(id: String): Mint = mints.getValue(id)

    /** Puts [sources] on the server: their reserves and fees, and with [tokens] what is held of each. */
    private fun FakeWithdrawalTransport.show(sources: List<JSONObject>, tokens: Boolean = true) {
        pools.clear()
        if (tokens) serverTokens.clear()
        for (source in sources) {
            val mint = mint(source.getString("id"))
            pools[mint] = FakeWithdrawalTransport.Pool(mint, source.getLong("supply_quarks"), source.feeBps())
            if (tokens) serverTokens[mint] = source.getLong("token_quarks")
        }
    }

    private suspend fun Wallet.review(): WithdrawalFundingInputs =
        WithdrawalAuthorizer(signed, store).review(owner, transport.verifiedRate!!.currency).getOrThrow()

    private suspend fun Wallet.authorize(card: WithdrawalFundingInputs, amount: Long): Result<WithdrawalAuthorization> =
        WithdrawalAuthorizer(signed, store).authorize(owner, card, amount, destination, destinationOwner)

    /** Reviews [amount] and approves it, checking that every figure approved is the one on the card. */
    private suspend fun Wallet.approve(
        amount: Long,
        what: String,
        card: WithdrawalFundingInputs? = null,
    ): WithdrawalAuthorization {
        val card = card ?: review()
        val authorization = authorize(card, amount).getOrElse { throw AssertionError("$what isn't approved", it) }
        val rows = card.plan(amount).legs.map { it to assertNotNull(it.quarks) }
        assertEquals(
            rows.filter { (leg, _) -> leg.conversion }.map { (leg, row) ->
                AuthorizedSell(Mint(leg.source), row.tokenQuarks!!, row.deliveredUsdMicros, leg.sellFeeBps, row.soldUsdMicros)
            },
            authorization.sells,
            "$what sells",
        )
        assertEquals(
            rows.filter { (leg, _) -> !leg.conversion }.sumOf { (_, row) -> row.soldUsdMicros },
            authorization.dollarsUsdMicros,
            "$what Dollars",
        )
        val cardPlan = card.plan(amount)
        assertEquals(cardPlan.signed!!.sendUsdMicros, authorization.grossUsdMicros, "$what send")
        assertEquals(card.signedNetUsdMicros(cardPlan), authorization.netUsdMicros, "$what net")
        // Q45 compares the card's cents.
        assertEquals(card.signedNetCents(cardPlan), authorization.netUsdcCents, "$what cents")
        return authorization
    }

    private suspend fun Wallet.submit(authorization: WithdrawalAuthorization) = executor.submit(authorization, owner, SWIPE)

    /** That [outcome] sent exactly what was approved, and the receipt says so. */
    private fun Wallet.assertSentAsApproved(authorization: WithdrawalAuthorization, outcome: WithdrawalOutcome, what: String) {
        val sent = assertIs<WithdrawalOutcome.Sent>(outcome, what)
        assertEquals(
            authorization.sells.map { it.from to it.quarks },
            transport.sells.map { it.from to it.quarks },
            "$what sold",
        )
        val withdrawn = transport.withdrawals.single()
        assertEquals(authorization.grossUsdMicros, withdrawn.grossUsdMicros, "$what gross sent")
        assertEquals(authorization.feeUsdMicros, withdrawn.feeUsdMicros, "$what fee sent")
        assertEquals(authorization.netUsdMicros, sent.receipt.netUsdMicros, "$what receipt")
        assertEquals(authorization.netUsdcCents, sent.receipt.netUsdcCents, "$what receipt cents")
        // What went over the wire: the reviewed quantities at their worth now, each with the proof of that worth.
        assertEquals(authorization.sells.size, signed.signedSells.size, "$what signed sales")
        authorization.sells.zip(signed.signedSells).forEach { (sell, amount) ->
            val pool = transport.pools.getValue(sell.from)
            val sold = pool.market.soldUsdMicros(sell.quarks)!!
            assertEquals(sell.quarks, amount.localFiat.underlyingTokenAmount.quarks, "$what signed quantity")
            assertEquals(pool.supply, amount.verifiedState?.reserveSupplyFromBonding, "$what signed reserve")
            assertEquals(native(sold, authorization.fx), amount.localFiat.nativeAmount.quarks, "$what signed worth")
        }
        val gross = signed.signedSends.single().localFiat
        assertEquals(authorization.grossUsdMicros, gross.underlyingTokenAmount.quarks, "$what signed send")
        // The amount typed is signed only beside a send of exactly that amount; a send net of conversion fees signs its worth.
        val signedNative = if (authorization.sells.isEmpty()) authorization.amountMicros else native(authorization.grossUsdMicros, authorization.fx)
        assertEquals(signedNative, gross.nativeAmount.quarks, "$what signs the native amount of the send")
        assertServerAcceptsNative(authorization.currency, gross.nativeAmount.quarks, gross.underlyingTokenAmount.quarks, authorization.fx, what)
    }

    /**
     * The server's rule for a signed send (`ValidateClientExchangeData`): the native amount may differ from the quarks'
     * worth at the rate by at most half a minor unit of the currency, or the send is refused as "native amount and
     * quark value mismatch".
     */
    private fun assertServerAcceptsNative(currency: CurrencyCode, nativeMicros: Long, quarks: Long, fx: Double, what: String) {
        val worth = BigDecimal(quarks).multiply(BigDecimal.valueOf(fx))
        val halfMinorUnit = BigDecimal.TEN.pow(6 - currency.fractionDigits).divide(BigDecimal(2))
        val off = BigDecimal(nativeMicros).subtract(worth).abs()
        assertTrue(off <= halfMinorUnit, "$what: native $nativeMicros is $off from the quarks' worth $worth, past half a minor unit $halfMinorUnit")
    }

    /** [usdMicros] at [fx] in display micros, half up. */
    private fun native(usdMicros: Long, fx: Double): Long =
        BigDecimal(usdMicros).multiply(BigDecimal.valueOf(fx)).setScale(0, RoundingMode.HALF_UP).toLong()

    /**
     * That [outcome] asked again: nothing was signed or kept. A move of the estimate past the 1%, or of the
     * withdrawal fee, goes back to a fresh review (4.3a); a balance that is gone is 4.3b.
     */
    private fun Wallet.assertAsks(outcome: WithdrawalOutcome, what: String, route: String?) {
        val failed = assertIs<WithdrawalOutcome.Failed>(outcome, what)
        if (route == "requote") assertEquals(WithdrawalFailure.StaleRate, failed.failure, "$what: ${failed.cause}")
        assertEquals(0, failed.completedSells, "$what completed")
        assertNothingSigned(what)
    }

    private fun Wallet.assertNothingSigned(what: String) {
        assertEquals(emptyList(), signed.signedSells + signed.signedSends + signed.signedFundings, "$what signed")
        assertEquals(emptyList(), transport.sells, "$what sold")
        assertEquals(emptyList(), transport.withdrawals, "$what sent")
        assertEquals(emptyMap(), store.attempts, "$what kept")
    }

    /** The wallet of the pricing case [name], as it was when the amount was reviewed. */
    private fun walletOf(name: String): Pair<Wallet, JSONObject> {
        val input = pricing.getValue(name).getJSONObject("input")
        val wallet = wallet(
            rate = Rate(input.getString("fx_rate").toDouble(), CurrencyCode.valueOf(input.getString("currency"))),
            fee = input.getLong("withdrawal_fee_usdf_quarks"),
            dollars = input.getLong("dollars_usdf_quarks"),
            sources = input.getJSONArray("sources").objects(),
        )
        return wallet to input
    }

    private val pricing by lazy {
        PricingVectors.fixture.getJSONArray("pricing_cases").objects().associateBy { it.getString("name") }
    }

    private fun assertApproved(approved: JSONObject, authorization: WithdrawalAuthorization, name: String) {
        assertEquals(approved.getLong("send_usdf_quarks"), authorization.grossUsdMicros, "$name approved send")
        assertEquals(approved.getLong("withdrawal_fee_usdf_quarks"), authorization.feeUsdMicros, "$name approved fee")
        assertEquals(approved.getLong("signed_net_usdf_quarks"), authorization.netUsdMicros, "$name approved net")
        assertEquals(approved.getInt("minor_digits"), authorization.currency.fractionDigits, "$name digits")
        assertEquals(
            approved.getJSONArray("legs").objects().filter { it.getBoolean("conversion") }.map {
                AuthorizedSell(
                    from = mint(it.getString("source")),
                    quarks = it.getLong("token_quarks"),
                    proceedsUsdMicros = it.getLong("delivered_usdf_quarks"),
                    sellFeeBps = it.getInt("sell_fee_bps"),
                    soldUsdMicros = it.getLong("sold_usdf_quarks"),
                )
            },
            authorization.sells,
            "$name approved sells",
        )
    }

    /** That what was signed and sent is what [expected] says, whatever the reserves did since the review. */
    private fun Wallet.assertSentAsExpected(
        expected: JSONObject,
        authorization: WithdrawalAuthorization,
        outcome: WithdrawalOutcome,
        name: String,
    ) {
        val sent = assertIs<WithdrawalOutcome.Sent>(outcome, name)
        val withdrawn = transport.withdrawals.single()
        assertEquals(expected.getLong("send_usdf_quarks"), withdrawn.grossUsdMicros, "$name send")
        assertEquals(authorization.feeUsdMicros, withdrawn.feeUsdMicros, "$name fee")
        assertEquals(expected.getLong("signed_net_usdf_quarks"), sent.receipt.netUsdMicros, "$name net")
        val sources = expected.getJSONArray("sources").objects()
        assertEquals(sources.map { mint(it.getString("source")) }, transport.sells.map { it.from }, "$name order")
        sources.zip(signed.signedSells).forEach { (source, amount) ->
            val row = "$name ${source.getString("source")}"
            assertEquals(source.getLong("sell_token_quarks"), amount.localFiat.underlyingTokenAmount.quarks, "$row sells")
            // An amount holds a display micro at the finest, so the exact worth is signed to the nearest one.
            val native = BigDecimal(source.getString("signed_sale_native")).movePointRight(6)
            assertEquals(native.setScale(0, RoundingMode.HALF_UP).toLong(), amount.localFiat.nativeAmount.quarks, "$row signs")
        }
        assertEquals(expected.getLong("left_in_dollars_usdf_quarks"), transport.serverDollars, "$name left in Dollars")
    }

    /**
     * The approvals whose first swipe the executor can replay with no sale done and no Dollars read, over a pricing
     * case it can build a wallet from: the rest start from kept sales or a Dollars balance, or are stated with
     * figures alone, and are held by [WithdrawalApprovalVectorsTest].
     */
    private fun JSONObject.freshSwipe(): Boolean {
        val input = getJSONObject("input")
        return !isNull("pricing_case") && input.getJSONArray("completed").length() == 0 && input.isNull("dollars")
    }

    @Test
    fun `every pricing approval`() = runTest(timeout = 2.minutes) {
        val cases = PricingVectors.fixture.getJSONArray("pricing_approvals").objects()
        assertEquals(100, cases.size, "pricing_approvals changed; refresh the count")
        val decisions = mutableMapOf<String, Int>()
        for (case in cases.filter { it.freshSwipe() }) {
            val name = case.getString("name")
            val refreshed = case.getJSONObject("input").getJSONObject("refreshed").getJSONArray("sources").objects()
            val expected = case.getJSONObject("expected")
            val decision = expected.getString("decision")
            decisions.merge(decision, 1, Int::plus)
            val (wallet, input) = walletOf(case.getString("pricing_case"))
            val amount = input.getLong("amount_micros")
            val authorization = wallet.approve(amount, name)
            assertApproved(case.getJSONObject("input").getJSONObject("approved"), authorization, name)

            wallet.transport.show(refreshed)
            wallet.transport.fee = case.getJSONObject("input").getJSONObject("refreshed").getLong("withdrawal_fee_usdf_quarks")
            val outcome = wallet.submit(authorization)

            when (decision) {
                "send_approved" -> wallet.assertSentAsExpected(expected, authorization, outcome, name)
                "fresh_approval" -> {
                    wallet.assertAsks(outcome, name, expected.optString("route").takeIf { it.isNotEmpty() && it != "null" })
                    // The next review is priced on what is held now, so a swipe on it isn't stopped the same way.
                    val card = wallet.review()
                    when (card.plan(amount).status) {
                        ExecutableStatus.Ok -> {
                            val again = wallet.approve(amount, "$name again")
                            assertTrue(again.id != authorization.id)
                            assertIs<WithdrawalOutcome.Sent>(wallet.executor.submit(again, owner, SWIPE + 1), "$name again")
                        }
                        // What was held no longer covers the amount, or covers it only with a sale under the minimum.
                        ExecutableStatus.OverCeiling -> assertTrue(amount > card.ceilingMicros(), name)
                        ExecutableStatus.PreflightFailed, ExecutableStatus.BelowMinimum -> Unit
                    }
                }
                else -> error("unknown decision $decision")
            }
        }
        assertEquals(mapOf("send_approved" to 42, "fresh_approval" to 9), decisions)
    }

    /**
     * The same refreshes landing as the first sale is dispatched, after the last check. A sale still goes out for
     * the quantity the check sized, and what is sent is measured from what Dollars then holds: never more than
     * approved, and never more than 1% under the net reviewed, or nothing is sent.
     */
    @Test
    fun `every approval holds as its first sale is dispatched`() = runTest(timeout = 2.minutes) {
        var sent = 0
        var stopped = 0
        for (case in PricingVectors.fixture.getJSONArray("pricing_approvals").objects().filter { it.freshSwipe() }) {
            val expected = case.getJSONObject("expected")
            if (expected.getJSONArray("sources").objects().any { it.getBoolean("holding_short") }) continue
            val name = case.getString("name")
            val refreshed = case.getJSONObject("input").getJSONObject("refreshed").getJSONArray("sources").objects()
            val (wallet, input) = walletOf(case.getString("pricing_case"))
            val authorization = wallet.approve(input.getLong("amount_micros"), name)
            wallet.store.afterReplace = { if (it.sells.isNotEmpty()) wallet.transport.show(refreshed, tokens = false) }

            val outcome = wallet.submit(authorization)

            if (outcome is WithdrawalOutcome.Sent) {
                sent++
                val gross = wallet.transport.withdrawals.single().grossUsdMicros
                assertTrue(gross <= authorization.grossUsdMicros, "$name sent more than approved")
                assertTrue((gross - authorization.feeUsdMicros) * 100 >= 99 * authorization.netUsdMicros, "$name sent past 1%")
            } else {
                stopped++
                assertEquals(emptyList(), wallet.transport.withdrawals, "$name sent after stopping")
            }
        }
        assertTrue(sent > 0 && stopped > 0, "sent $sent stopped $stopped")
    }

    /**
     * The same refreshes found when a first swap the server holds CREATED is resumed: it is paid for at the worth
     * it has then, under its own ids, or the swipe stops. The record keeps the quantities, and of the two prices
     * the one with the higher fee, since the first try may have been paid.
     */
    @Test
    fun `every approval holds as its first sale, left created, is paid for`() = runTest(timeout = 2.minutes) {
        var sent = 0
        var stopped = 0
        val keptEarlier = mutableListOf<String>()
        for (case in PricingVectors.fixture.getJSONArray("pricing_approvals").objects().filter { it.freshSwipe() }) {
            val expected = case.getJSONObject("expected")
            val source = expected.getJSONArray("sources").objects().first()
            val name = case.getString("name")
            val (wallet, input) = walletOf(case.getString("pricing_case"))
            val authorization = wallet.approve(input.getLong("amount_micros"), name)
            wallet.transport.sellScripts += FakeWithdrawalTransport.Submit.LeftCreated(SwapError.Timeout())
            wallet.transport.fundError = IOException("offline")
            assertIs<WithdrawalOutcome.Pending>(wallet.submit(authorization), name)
            wallet.transport.fundError = null
            val swap = wallet.transport.swaps.values.single()
            assertEquals(SwapState.CREATED, swap.view.state, name)
            wallet.signed.signedFundings.clear()
            val created = wallet.store.attempts.values.single()

            wallet.transport.show(case.getJSONObject("input").getJSONObject("refreshed").getJSONArray("sources").objects())
            val kept = mutableListOf<WithdrawalSellRecord>()
            wallet.store.onReplace = { kept += it.sells.first() }
            val outcome = wallet.submit(authorization)

            if (outcome is WithdrawalOutcome.Sent) {
                sent++
                assertEquals(authorization.sells.map { it.from }, wallet.transport.sells.map { it.from }.distinct(), "$name sold once")
                assertEquals(listOf(created.sells.first().fundingIntentId), wallet.transport.funded.take(1), "$name paid under its ids")
                val gross = wallet.transport.withdrawals.single().grossUsdMicros
                assertTrue(gross <= authorization.grossUsdMicros, "$name sent more than approved")
                assertTrue((gross - authorization.feeUsdMicros) * 100 >= 99 * authorization.netUsdMicros, "$name sent past 1%")
                val last = kept.lastOrNull()
                val earlier = created.sells.first()
                if (last != null && earlier.soldUsdMicros!! - earlier.proceedsUsdMicros >
                    source.getLong("approved_now_sold_usdf_quarks") - source.getLong("approved_now_delivers_usdf_quarks")
                ) {
                    keptEarlier += name
                    assertEquals(earlier.soldUsdMicros to earlier.proceedsUsdMicros, last.soldUsdMicros to last.proceedsUsdMicros, "$name kept price")
                }
                assertEquals(authorization.sells.first().quarks, (last ?: earlier).quarks, "$name kept quantity")
            } else {
                stopped++
                assertEquals(emptyList(), wallet.transport.withdrawals, "$name sent")
                assertEquals(SwapState.CREATED, swap.view.state.takeIf { outcome is WithdrawalOutcome.Pending } ?: SwapState.CREATED, name)
            }
        }
        assertTrue(sent > 0 && stopped > 0, "sent $sent stopped $stopped")
        assertTrue("approve-pool-fee-lower" in keptEarlier, "$keptEarlier")
    }

    /** The approval carries the card's figures whatever has happened since, or isn't given at all. */
    @Test
    fun `a reserve that moves between the review and the swipe is approved as it was shown`() = runTest {
        val sources = PricingVectors.fixture.getJSONObject("pricing_sweep").getJSONArray("setups").objects()
            .single { it.getString("name") == "two-currencies" }.getJSONArray("sources").objects()
        val wallet = wallet(Rate.oneToOne, 250_000, 0, sources)
        val card = wallet.review()
        val shown = card.plan(8_000_000).legs.map { assertNotNull(it.quarks).soldUsdMicros }
        assertEquals(5_222_799, shown.first())

        wallet.transport.pools.values.forEach { it.supply += 100 * TOKEN }
        assertEquals(shown, wallet.authorize(card, 8_000_000).getOrThrow().sells.map { it.soldUsdMicros })

        // The price is judged at the swipe, against the 1%, not when the card is signed.
        wallet.transport.pools.values.forEach { it.supply += 900 * TOKEN }
        assertEquals(shown, wallet.authorize(card, 8_000_000).getOrThrow().sells.map { it.soldUsdMicros })
        wallet.assertNothingSigned("moved reserves")
    }

    /** Small drops never add up to a new baseline: each refresh is held to the first review, sent or refused. */
    @Test
    fun `every approval sequence is held to its first review`() = runTest {
        val sequences = PricingVectors.fixture.getJSONArray("pricing_approval_sequences").objects()
        assertEquals(3, sequences.size, "pricing_approval_sequences changed; refresh the count")
        val decided = mutableMapOf<String, List<String>>()
        for (sequence in sequences) {
            val name = sequence.getString("name")
            val (reviewed, input) = walletOf(sequence.getString("pricing_case"))
            val authorization = reviewed.approve(input.getLong("amount_micros"), name)
            assertApproved(sequence.getJSONObject("input").getJSONObject("approved"), authorization, name)
            val refreshes = sequence.getJSONObject("input").getJSONArray("refreshes").objects()
            val expectations = sequence.getJSONObject("expected").getJSONArray("refreshes").objects()
            assertEquals(refreshes.size, expectations.size, name)
            var wallet = reviewed
            decided[name] = refreshes.zip(expectations).mapIndexed { i, (refresh, expected) ->
                val what = "$name $i"
                wallet.transport.show(refresh.getJSONArray("sources").objects())
                // The same approval each time, in the wallet that has just refused it.
                val outcome = wallet.executor.submit(authorization, owner, SWIPE + i)
                val decision = expected.getString("decision")
                if (decision == "send_approved") {
                    wallet.assertSentAsExpected(expected, authorization, outcome, what)
                    // An approval is spent once sent, so the next refresh meets the same wallet before that.
                    wallet = walletOf(sequence.getString("pricing_case")).first
                } else {
                    wallet.assertAsks(outcome, what, expected.optString("route").takeIf { it.isNotEmpty() && it != "null" })
                }
                decision
            }
        }
        assertEquals(
            mapOf(
                "refresh-small-drops-add-up" to listOf("send_approved", "fresh_approval", "send_approved"),
            ).keys,
            decided.keys.intersect(setOf("refresh-small-drops-add-up")),
        )
    }

    @Test
    fun `every amount swept over one currency and Dollars is sent as approved`() = runTest(timeout = 5.minutes) { sweep(0, null) }

    @Test
    fun `every amount swept over one currency and Dollars, as the reserve falls a little, is held to the 1 percent`() =
        runTest(timeout = 5.minutes) { sweep(0, "approved_then_reserve_falls") }

    @Test
    fun `every amount swept over one currency and Dollars, as the reserve rises, is sent as approved`() =
        runTest(timeout = 5.minutes) { sweep(0, "approved_then_reserve_rises") }

    @Test
    fun `every amount swept over one currency and Dollars, as the reserve falls 100 steps, is held to the 1 percent`() =
        runTest(timeout = 5.minutes) { sweep(0, "approved_then_reserve_falls_100_steps") }

    @Test
    fun `every amount swept over one currency and Dollars, as the reserve falls 200 steps, is held to the 1 percent`() =
        runTest(timeout = 5.minutes) { sweep(0, "approved_then_reserve_falls_200_steps") }

    @Test
    fun `every amount swept over two currencies is sent as approved`() = runTest(timeout = 5.minutes) { sweep(1, null) }

    @Test
    fun `every amount swept over two currencies, as the reserves fall a little, is held to the 1 percent`() =
        runTest(timeout = 5.minutes) { sweep(1, "approved_then_reserve_falls") }

    @Test
    fun `every amount swept over two currencies, as the reserves rise, is sent as approved`() =
        runTest(timeout = 5.minutes) { sweep(1, "approved_then_reserve_rises") }

    @Test
    fun `every amount swept over two currencies, as the reserves fall 100 steps, is held to the 1 percent`() =
        runTest(timeout = 5.minutes) { sweep(1, "approved_then_reserve_falls_100_steps") }

    @Test
    fun `every amount swept over two currencies, as the reserves fall 200 steps, is held to the 1 percent`() =
        runTest(timeout = 5.minutes) { sweep(1, "approved_then_reserve_falls_200_steps") }

    /**
     * Every amount of the sweep's [setupIndex], approved over its review: sent unchanged when [move] is null, else
     * with every reserve at the supply [move] names when the swipe lands. The figures counted are the vector's.
     */
    private suspend fun sweep(setupIndex: Int, move: String?) {
        val sweep = PricingVectors.fixture.getJSONObject("pricing_sweep")
        val increment = sweep.getLong("increment_micros")
        val amounts = (sweep.getLong("from_micros")..sweep.getLong("through_micros") step increment).toList()
        assertEquals(300, amounts.size)
        val rate = Rate(sweep.getString("fx_rate").toDouble(), CurrencyCode.valueOf(sweep.getString("currency")))
        val fee = sweep.getLong("withdrawal_fee_usdf_quarks")
        val setups = sweep.getJSONArray("setups").objects()
        assertEquals(2, setups.size, "pricing_sweep changed")
        val setup = setups[setupIndex]
        val name = setup.getString("name")
        val dollars = setup.getLong("dollars_usdf_quarks")
        val sources = setup.getJSONArray("sources").objects()
        assertEquals(0, setup.getJSONObject("refused").length(), "$name refusals")
        assertEquals(amounts.size, setup.getInt("accepted"), "$name accepted")
        val lastLegs = setup.getJSONArray("last_leg_token_quarks")
        val card = wallet(rate, fee, dollars, sources).review()
        val moved = move?.let(setup::getJSONObject)
        var sent = 0
        var asked = 0
        var lessThanApproved = 0
        amounts.forEachIndexed { i, amount ->
            val what = "$name $amount ${move.orEmpty()}"
            val wallet = wallet(rate, fee, dollars, sources)
            val authorization = wallet.approve(amount, what, card)
            if (moved == null) {
                assertEquals(lastLegs.getLong(i), authorization.sells.last().quarks, "$what last sale")
                for (whole in authorization.sells.dropLast(1)) {
                    assertEquals(wallet.transport.serverTokens.getValue(whole.from), whole.quarks, "$what whole sale")
                }
                wallet.assertSentAsApproved(authorization, wallet.submit(authorization), what)
            } else {
                wallet.transport.pools.values.forEach { it.supply = moved.getLong("supply_quarks") }
                val outcome = wallet.submit(authorization)
                if (outcome is WithdrawalOutcome.Sent) {
                    sent++
                    if (wallet.transport.withdrawals.single().grossUsdMicros < authorization.grossUsdMicros) lessThanApproved++
                } else {
                    asked++
                    wallet.assertAsks(outcome, what, null)
                }
            }
        }
        if (moved != null) {
            assertEquals(moved.getInt("send_approved"), sent, "$name $move sent")
            assertEquals(moved.getInt("fresh_approval"), asked, "$name $move asked again")
            // The vector counts the amounts whose send is under the approved one whether or not they go ahead.
            val lessInVector = moved.getInt("sends_less_than_approved")
            if (lessInVector == amounts.size) assertEquals(sent, lessThanApproved, "$name $move sends less")
            else assertEquals(lessInVector, lessThanApproved, "$name $move sends less")
        }
    }

    /**
     * A rise of the first sale's reserve is no reason to stop, whatever the row would now show: the same tokens are
     * signed at their worth, and what the sale delivers past the approved send stays in Dollars.
     */
    @Test
    fun `a whole sale whose reserve rises is sold as approved and sent as approved`() = runTest {
        val setup = PricingVectors.fixture.getJSONObject("pricing_sweep").getJSONArray("setups").objects()
            .single { it.getString("name") == "two-currencies" }
        val sources = setup.getJSONArray("sources").objects()
        fun wallet() = wallet(Rate.oneToOne, 250_000, 0, sources)
        val authorization = wallet().approve(8_000_000, "review")
        val whole = authorization.sells.first()
        assertEquals(5_222_799, whole.soldUsdMicros)

        val risen = wallet()
        val pool = risen.transport.pools.getValue(whole.from)
        pool.supply = 510_000_000_000_000
        assertEquals(5_227_383, pool.market.soldUsdMicros(whole.quarks))
        assertIs<WithdrawalOutcome.Sent>(risen.submit(authorization))
        assertEquals(authorization.grossUsdMicros, risen.transport.withdrawals.single().grossUsdMicros)
        assertEquals(whole.quarks, risen.signed.signedSells.first().localFiat.underlyingTokenAmount.quarks)
        assertEquals(5_227_383, risen.signed.signedSells.first().localFiat.nativeAmount.quarks)
        assertTrue(risen.transport.serverDollars > 0, "the rise stays in Dollars")
    }

    /** One quark of a coin worth this much is worth many Dollars quarks, so even the smallest sale overshoots. */
    @Test
    fun `what the smallest sale delivers past its share stays in Dollars`() = runTest {
        val name = "price-smallest-quantity-delivers-a-surplus"
        val (wallet, input) = walletOf(name)
        val expected = pricing.getValue(name).getJSONObject("expected")
        val authorization = wallet.approve(input.getLong("amount_micros"), name)
        val sell = AuthorizedSell(mint("whale"), 144_259, 5_940_016, sellFeeBps = 100, soldUsdMicros = 6_000_016)
        assertEquals(listOf(sell), authorization.sells)
        assertEquals(4_000_000, authorization.dollarsUsdMicros)

        val outcome = wallet.submit(authorization)

        wallet.assertSentAsApproved(authorization, outcome, name)
        val signed = wallet.signed.signedSells.single().localFiat
        assertEquals(144_259, signed.underlyingTokenAmount.quarks)
        assertEquals(6_000_016, signed.nativeAmount.quarks)
        assertEquals(expected.getLong("send_usdf_quarks"), wallet.transport.withdrawals.single().grossUsdMicros)
        assertEquals(expected.getLong("signed_net_usdf_quarks"), assertIs<WithdrawalOutcome.Sent>(outcome).receipt.netUsdMicros)
        assertEquals(expected.getLong("surplus_usdf_quarks"), wallet.transport.serverDollars)
    }

    /** Two sales, the last one partial, in currencies whose minor unit is worth more or less than a cent. */
    @Test
    fun `no amount in any currency is refused while nothing changes`() = runTest(timeout = 5.minutes) {
        val rates = listOf(
            Rate(1.0, CurrencyCode.USD) to 10_000L,
            Rate(1.3737, CurrencyCode.CAD) to 10_000L,
            Rate(0.8571, CurrencyCode.EUR) to 10_000L,
            Rate(157.31, CurrencyCode.JPY) to 1_000_000L,
        )
        for ((rate, unit) in rates) {
            for (feeBps in listOf(0, 100)) {
                val transport = FakeWithdrawalTransport(accountKey.base58())
                transport.verifiedRate = rate
                transport.serverDollars = 1_065_049
                transport.hold(mint("jeffy"), 2_000_001, feeBps)
                transport.hold(mint("mock"), 9_000_000, feeBps)
                val wallet = wallet(transport)
                val card = wallet.review()
                // From just past the Dollars and the first sale, to the ceiling.
                val from = WithdrawalPricing.displayMicros(3_100_000, card.usdRate) / unit + 1
                val through = card.ceilingMicros() / unit
                repeat(AMOUNTS) { n ->
                    val amount = (from + (through - from) * n / (AMOUNTS - 1)) * unit
                    val what = "${rate.currency} $amount at $feeBps bps"
                    assertEquals(2, wallet.approve(amount, what, card).sells.size, "$what sells")
                }
            }
        }
    }

    /**
     * The ceiling, the plan and the sale all read a balance half up to a USD micro before the minimum, so one that
     * is counted can always be sold: 124,519,707 quarks included, whose worth cut off instead is 9,999.
     */
    @Test
    fun `a balance a hair under the minimum is counted and sold, one further under is neither`() = runTest {
        for (rate in listOf(Rate(1.0, CurrencyCode.USD), Rate(1.4, CurrencyCode.CAD))) {
            val fx = Rational.fromRate(rate.fx)!!
            val jeffy = mint("jeffy")
            fun transport() = FakeWithdrawalTransport(accountKey.base58()).apply {
                verifiedRate = rate
                fee = 0
                serverDollars = 5_000_000
            }
            val least = transport().hold(jeffy, WithdrawalPricing.usdMicros(MINOR_UNIT, fx))
            if (rate == Rate.oneToOne) assertEquals(124_519_709, least)
            val outcomes = listOf(-10_000, -2, -1, 0, 1, 2).associateWith { offset ->
                val held = least + offset
                val transport = transport().apply {
                    hold(jeffy, 10_000)
                    serverTokens[jeffy] = held
                }
                val wallet = wallet(transport)
                val what = "${rate.currency} $offset"
                val card = wallet.review()
                val ceiling = card.ceilingMicros()
                if (ceiling == WithdrawalPricing.largestAmountMicros(5_000_000, fx)) return@associateWith "not counted"
                val authorization = wallet.approve(ceiling, what, card)
                assertEquals(listOf(held), authorization.sells.map { it.quarks }, what)
                wallet.assertSentAsApproved(authorization, wallet.submit(authorization), what)
                "sold"
            }
            val expected = mapOf(-10_000 to "not counted", -2 to "sold", -1 to "sold", 0 to "sold", 1 to "sold", 2 to "sold")
            assertEquals(expected, outcomes, "${rate.currency}")
        }
    }

    /** With a $0.25 fee, the least that can be typed is a minor unit over the fee as it is shown. */
    @Test
    fun `the least amount that can be typed is approved and sent, and a cent less isn't`() = runTest {
        for ((fx, least) in listOf(1.2 to 310_000L, 1.4 to 360_000L)) {
            val rate = Rate(fx, CurrencyCode.CAD)
            fun wallet() = wallet(rate, 250_000, 5_000_000, emptyList())
            val what = "CA$ $least at $fx"
            val wallet = wallet()
            val authorization = wallet.approve(least, what)
            wallet.assertSentAsApproved(authorization, wallet.submit(authorization), what)

            val less = wallet()
            val refusal = less.authorize(less.review(), least - MINOR_UNIT).exceptionOrNull()
            assertIs<WithdrawalError.Unplannable>(refusal, what)
            less.assertNothingSigned(what)
        }
    }

    /**
     * A mixed send is net of its conversion fees, so it is fewer quarks than the amount typed. The native amount signed
     * beside it has to be the worth of those quarks, not the amount typed, or the server refuses the send after the sales.
     */
    @Test
    fun `a send net of conversion fees signs its own worth, in dollars and in another currency`() = runTest {
        val setup = PricingVectors.fixture.getJSONObject("pricing_sweep").getJSONArray("setups").objects()
            .single { it.getString("name") == "two-currencies" }
        val sources = setup.getJSONArray("sources").objects()
        for ((rate, amount) in listOf(Rate.oneToOne to 8_000_000L, Rate(1.4, CurrencyCode.CAD) to 11_200_000L)) {
            val what = "${rate.currency} $amount"
            val wallet = wallet(rate, 250_000, 0, sources)
            val authorization = wallet.approve(amount, what)
            assertTrue(authorization.sells.isNotEmpty(), "$what sells")
            val fees = BigDecimal(amount).divide(BigDecimal.valueOf(rate.fx)).subtract(BigDecimal(authorization.grossUsdMicros))
            assertTrue(fees > BigDecimal(5_000), "$what has conversion fees past half a cent: $fees")
            wallet.assertSentAsApproved(authorization, wallet.submit(authorization), what)
            val signed = wallet.signed.signedSends.single().localFiat
            assertEquals(native(authorization.grossUsdMicros, rate.fx), signed.nativeAmount.quarks, "$what native")
            assertTrue(signed.nativeAmount.quarks < amount, "$what signs less than the amount typed")
        }
    }

    @Test
    fun `a send of Dollars alone still signs the amount typed`() = runTest {
        for ((rate, amount) in listOf(Rate.oneToOne to 4_000_000L, Rate(1.4, CurrencyCode.CAD) to 5_600_000L)) {
            val what = "${rate.currency} $amount"
            val wallet = wallet(rate, 250_000, 10_000_000, emptyList())
            val authorization = wallet.approve(amount, what)
            assertEquals(emptyList(), authorization.sells, what)
            wallet.assertSentAsApproved(authorization, wallet.submit(authorization), what)
            assertEquals(amount, wallet.signed.signedSends.single().localFiat.nativeAmount.quarks, "$what native")
        }
    }

    @Test
    fun `the analytics amount and the send agree on the native amount`() = runTest {
        val setup = PricingVectors.fixture.getJSONObject("pricing_sweep").getJSONArray("setups").objects()
            .single { it.getString("name") == "two-currencies" }
        val wallet = wallet(Rate(1.4, CurrencyCode.CAD), 250_000, 0, setup.getJSONArray("sources").objects())
        val authorization = wallet.approve(11_200_000, "analytics")

        val send = checkNotNull(authorization.send(Rate(authorization.fx, authorization.currency)))

        assertEquals(send.amountMicros, authorization.analyticsAmount().nativeAmount.quarks)
        assertEquals(authorization.grossUsdMicros, authorization.analyticsAmount().underlyingTokenAmount.quarks)
    }

    private companion object {
        const val AMOUNTS = 60
        const val MINOR_UNIT = 10_000L
        const val SWIPE = 1_700_000_000_000L
        const val TOKEN = 10_000_000_000L

    }
}
