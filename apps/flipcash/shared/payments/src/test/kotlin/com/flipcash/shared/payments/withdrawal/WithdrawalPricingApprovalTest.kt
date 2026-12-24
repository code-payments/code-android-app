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
    private val mints: Map<String, Mint> = listOf("bits", "jeffy", "mock", "whale")
        .zip((7..10).map { n -> Mint(List(32) { n.toByte() }) }.sortedBy { it.base58() })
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
        assertEquals(card.signedGrossUsdMicros(amount), authorization.grossUsdMicros, "$what gross")
        assertEquals(card.signedNetUsdMicros(amount), authorization.netUsdMicros, "$what net")
        // Q45 compares the card's cents.
        assertEquals(card.signedNetCents(amount), authorization.netUsdcCents, "$what cents")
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
        assertEquals(authorization.amountMicros, gross.nativeAmount.quarks, "$what signs the amount entered")
    }

    /** [usdMicros] at [fx] in display micros, half up. */
    private fun native(usdMicros: Long, fx: Double): Long =
        BigDecimal(usdMicros).multiply(BigDecimal.valueOf(fx)).setScale(0, RoundingMode.HALF_UP).toLong()

    /** [usdMicros] as the review shows it, in units of the last of [digits] decimals. Kept apart from the app's own. */
    private fun shown(usdMicros: Long, fx: Double, digits: Int): Long =
        BigDecimal(usdMicros).multiply(BigDecimal.valueOf(fx)).movePointLeft(6 - digits)
            .setScale(0, RoundingMode.HALF_UP).toLong()

    /** Whether the whole display micros that go over the wire for [usdMicros] show as another figure than it does. */
    private fun misstated(usdMicros: Long, fx: Double, digits: Int): Boolean =
        BigDecimal(native(usdMicros, fx)).movePointLeft(6 - digits).setScale(0, RoundingMode.HALF_UP).toLong() !=
            shown(usdMicros, fx, digits)

    /** Every reason [authorization] can't be sent at the reserves [transport] has now, by its name in the vectors. */
    private fun Wallet.causes(authorization: WithdrawalAuthorization, digits: Int): Set<String> = buildSet {
        fun rises(from: Long, to: Long) = shown(to, authorization.fx, digits) > shown(from, authorization.fx, digits)
        var approvedFees = 0L
        var fees = 0L
        for (sell in authorization.sells) {
            val market = transport.pools.getValue(sell.from).market
            val held = transport.serverTokens.getValue(sell.from)
            if (held < sell.quarks) {
                // What isn't there has no price, only what is left of it.
                add("holding_short")
                if (market.netUsdMicros(held)!! < sell.proceedsUsdMicros) add("needs_more")
                continue
            }
            val sold = market.soldUsdMicros(sell.quarks)!!
            val net = market.netUsdMicros(sell.quarks)!!
            val approvedFee = sell.soldUsdMicros!! - sell.proceedsUsdMicros
            approvedFees += approvedFee
            fees += sold - net
            if (net < sell.proceedsUsdMicros) add("needs_more")
            if (market.feeBps > sell.sellFeeBps!!) add("fee_rate_higher")
            if (rises(sell.soldUsdMicros!!, sold)) add("sold_display_higher")
            if (rises(approvedFee, sold - net)) add("fee_display_higher")
            if (misstated(sold, authorization.fx, digits)) add(MISSTATED)
            // Compared before anything is rounded for display.
            val worth = BigDecimal(sold).multiply(BigDecimal.valueOf(authorization.fx)).movePointLeft(6 - digits)
            if (worth < BigDecimal.ONE) add("sale_below_minimum")
        }
        if (rises(approvedFees, fees)) add("conversion_fee_display_higher")
    }

    /**
     * That nothing was signed or kept, for one of [causes]. A price that moved opens a fresh card (4.3a); only a
     * balance that is gone, or worth too little to sell, says so (4.3b).
     */
    private fun Wallet.assertAsksAgain(outcome: WithdrawalOutcome, what: String, causes: Set<String>) {
        val failed = assertIs<WithdrawalOutcome.Failed>(outcome, what)
        val cause = failed.cause
        val named = when (cause) {
            is WithdrawalError.HoldingShort -> setOf("holding_short")
            is WithdrawalError.SellBelowMinimum -> setOf("sale_below_minimum")
            is WithdrawalError.SellChanged -> setOf("needs_more", "fee_rate_higher")
            is WithdrawalError.SellExceedsReview -> when (cause.figure) {
                ReviewFigure.Sold -> setOf("sold_display_higher")
                ReviewFigure.SellFee -> setOf("fee_display_higher")
                ReviewFigure.ConversionFee -> setOf("conversion_fee_display_higher")
            }
            is WithdrawalError.SellMisstated -> setOf(MISSTATED)
            else -> emptySet()
        }
        assertTrue(named.any { it in causes }, "$what stopped for $cause, not one of $causes")
        val gone = cause is WithdrawalError.HoldingShort || cause is WithdrawalError.SellBelowMinimum
        val failure = if (gone) WithdrawalFailure.BalanceChanged else WithdrawalFailure.StaleRate
        assertEquals(failure, failed.failure, "$what: $cause")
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

    /** Checks every figure of [expected] for [authorization] at the wallet's present reserves. Returns the causes. */
    private fun Wallet.assertRepriced(expected: JSONObject, authorization: WithdrawalAuthorization, name: String): Set<String> {
        val digits = authorization.currency.fractionDigits
        val fx = Rational.fromRate(authorization.fx)!!
        val expectedCauses = mutableSetOf<String>()
        // Null once a sale can't be priced: there is no aggregate to show then.
        var fees: Long? = 0L
        for (source in expected.getJSONArray("sources").objects()) {
            val row = "$name ${source.getString("source")}"
            val mint = mint(source.getString("source"))
            val sell = authorization.sells.first { it.from == mint }
            val market = transport.pools.getValue(mint).market
            val held = transport.serverTokens.getValue(mint)
            assertEquals(source.getInt("sell_fee_bps"), market.feeBps, "$row fee")
            val smallest = WithdrawalSellSizing.smallestQuantity(sell.proceedsUsdMicros, market, held)
            assertEquals(source.longOrNull("smallest_token_quarks"), smallest, "$row smallest")
            assertEquals(source.longOrNull("smallest_sold_usdf_quarks"), smallest?.let(market::soldUsdMicros), "$row smallest sold")
            assertEquals(source.getBoolean("needs_more"), smallest == null || smallest > sell.quarks, "$row needs more")
            assertEquals(source.getBoolean("holding_short"), held < sell.quarks, "$row holding short")
            source.longOrNull("one_quark_less_delivers_usdf_quarks")?.let {
                assertEquals(it, market.netUsdMicros(smallest!! - 1), "$row one quark less")
            }
            CAUSES.filterTo(expectedCauses) { source.optBoolean(it) }
            if (held < sell.quarks) {
                assertEquals(null, source.longOrNull("approved_now_sold_usdf_quarks"), "$row sold now")
                fees = null
                continue
            }
            val sold = market.soldUsdMicros(sell.quarks)!!
            val net = market.netUsdMicros(sell.quarks)!!
            fees = fees?.plus(sold - net)
            assertEquals(source.getLong("approved_now_sold_usdf_quarks"), sold, "$row sold now")
            assertEquals(source.getLong("approved_now_delivers_usdf_quarks"), net, "$row delivers now")
            assertEquals(source.getLong("approved_now_fee_usdf_quarks"), sold - net, "$row fee now")
            fun units(usdMicros: Long) = WithdrawalPricing.minorUnits(usdMicros, fx, digits)
            assertEquals(source.getLong("approved_sold_minor_units"), units(sell.soldUsdMicros!!), "$row sold shown")
            assertEquals(source.getLong("now_sold_minor_units"), units(sold), "$row sold shown now")
            assertEquals(source.getLong("approved_fee_minor_units"), units(sell.feeUsdMicros!!), "$row fee shown")
            assertEquals(source.getLong("now_fee_minor_units"), units(sold - net), "$row fee shown now")
            assertEquals(
                source.getBoolean("sale_below_minimum"),
                !WithdrawalPricing.isSellable(sold, digits, fx),
                "$row below the minimum",
            )
        }
        fun units(usdMicros: Long) = WithdrawalPricing.minorUnits(usdMicros, fx, digits)
        assertEquals(
            expected.getLong("approved_conversion_fee_minor_units"),
            units(authorization.sells.sumOf { it.feeUsdMicros!! }),
            "$name conversion fee shown",
        )
        assertEquals(expected.longOrNull("now_conversion_fee_minor_units"), fees?.let(::units), "$name conversion fee shown now")
        if (expected.getBoolean("conversion_fee_display_higher")) expectedCauses += "conversion_fee_display_higher"
        assertEquals(expectedCauses, causes(authorization, digits), "$name causes")
        return expectedCauses
    }

    /** That what was signed and left over is what [expected] says, starting from [dollars] in Dollars. */
    private fun Wallet.assertSentAsExpected(
        expected: JSONObject,
        authorization: WithdrawalAuthorization,
        dollars: Long,
        outcome: WithdrawalOutcome,
        name: String,
    ) {
        assertSentAsApproved(authorization, outcome, name)
        assertEquals(expected.getLong("send_usdf_quarks"), transport.withdrawals.single().grossUsdMicros, "$name send")
        assertEquals(
            expected.getLong("signed_net_usdf_quarks"),
            assertIs<WithdrawalOutcome.Sent>(outcome).receipt.netUsdMicros,
            "$name net",
        )
        val sources = expected.getJSONArray("sources").objects()
        assertEquals(sources.map { mint(it.getString("source")) }, transport.sells.map { it.from }, "$name order")
        sources.zip(signed.signedSells).forEach { (source, amount) ->
            val row = "$name ${source.getString("source")}"
            assertEquals(source.getLong("sell_token_quarks"), amount.localFiat.underlyingTokenAmount.quarks, "$row sells")
            // An amount holds a display micro at the finest, so the exact worth is signed to the nearest one.
            val native = BigDecimal(source.getString("signed_sale_native")).movePointRight(6)
            assertEquals(native.setScale(0, RoundingMode.HALF_UP).toLong(), amount.localFiat.nativeAmount.quarks, "$row signs")
        }
        val approvedSurplus = authorization.dollarsUsdMicros + authorization.sells.sumOf { it.proceedsUsdMicros } -
            authorization.grossUsdMicros
        assertEquals(
            expected.getLong("left_in_dollars_usdf_quarks"),
            transport.serverDollars - (dollars - authorization.dollarsUsdMicros) - approvedSurplus,
            "$name left in Dollars",
        )
    }

    @Test
    fun `every pricing approval`() = runTest(timeout = 2.minutes) {
        val cases = PricingVectors.fixture.getJSONArray("pricing_approvals").objects()
        assertEquals(38, cases.size, "pricing_approvals changed; refresh the count")
        val decisions = mutableMapOf<String, Int>()
        for (case in cases) {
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
            val causes = wallet.assertRepriced(expected, authorization, name)
            val outcome = wallet.submit(authorization)

            when (decision) {
                "send_approved" ->
                    wallet.assertSentAsExpected(expected, authorization, input.getLong("dollars_usdf_quarks"), outcome, name)
                "fresh_approval" -> {
                    wallet.assertAsksAgain(outcome, name, causes)
                    // The next review is priced on what is held now, so a swipe on it isn't stopped the same way.
                    val card = wallet.review()
                    when (card.plan(amount).status) {
                        ExecutableStatus.Ok -> {
                            val again = wallet.approve(amount, "$name again")
                            assertTrue(again.id != authorization.id)
                            wallet.assertSentAsApproved(again, wallet.executor.submit(again, owner, SWIPE + 1), "$name again")
                        }
                        // What was held no longer covers the amount, or covers it only with a sale under the minimum.
                        ExecutableStatus.OverCeiling -> assertTrue(amount > card.ceilingMicros(), name)
                        ExecutableStatus.PreflightFailed -> assertTrue("sale_below_minimum" in causes, name)
                        ExecutableStatus.BelowMinimum -> error("$name is under the least that can be sent")
                    }
                }
                else -> error("unknown decision $decision")
            }
        }
        assertEquals(mapOf("send_approved" to 19, "fresh_approval" to 19), decisions)
    }

    /**
     * The same refreshes landing after the last check: once the first swap is written down, and in the shipped
     * transport as it goes out. A later sale that can't run as approved stops the first one too. Holdings aren't
     * read again there, so a short one is left to the check above.
     */
    @Test
    fun `every approval holds as its first sale is dispatched`() = runTest(timeout = 2.minutes) {
        val decisions = mutableMapOf<String, Int>()
        for (case in PricingVectors.fixture.getJSONArray("pricing_approvals").objects()) {
            val expected = case.getJSONObject("expected")
            val sources = expected.getJSONArray("sources").objects()
            if (sources.any { it.getBoolean("holding_short") }) continue
            val name = case.getString("name")
            val refreshed = case.getJSONObject("input").getJSONObject("refreshed").getJSONArray("sources").objects()
            val (wallet, input) = walletOf(case.getString("pricing_case"))
            val authorization = wallet.approve(input.getLong("amount_micros"), name)
            wallet.store.afterReplace = { if (it.sells.isNotEmpty()) wallet.transport.show(refreshed, tokens = false) }

            val outcome = wallet.submit(authorization)

            val decision = expected.getString("decision")
            val sales = if (sources.size == 1) "one sale" else "more"
            decisions.merge("$sales $decision", 1, Int::plus)
            if (decision == "send_approved") {
                wallet.assertSentAsExpected(expected, authorization, input.getLong("dollars_usdf_quarks"), outcome, name)
            } else {
                wallet.assertAsksAgain(outcome, name, wallet.causes(authorization, authorization.currency.fractionDigits))
            }
        }
        assertEquals(
            mapOf(
                "one sale send_approved" to 15,
                "one sale fresh_approval" to 8,
                "more send_approved" to 4,
                "more fresh_approval" to 9,
            ),
            decisions,
        )
    }

    /**
     * The same refreshes found when a first swap the server holds CREATED is resumed: it is paid for at the worth
     * it has then, or not at all, and not at all either when a later sale can't run as approved. The record keeps
     * the quantities. The first try may have been paid, so of the two prices it says the one with the higher fee.
     */
    @Test
    fun `every approval holds as its first sale, left created, is paid for`() = runTest(timeout = 2.minutes) {
        val decisions = mutableMapOf<String, Int>()
        val keptEarlier = mutableListOf<String>()
        for (case in PricingVectors.fixture.getJSONArray("pricing_approvals").objects()) {
            val expected = case.getJSONObject("expected")
            val sources = expected.getJSONArray("sources").objects()
            val source = sources.first()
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

            val decision = expected.getString("decision")
            val sales = if (sources.size == 1) "one sale" else "more"
            decisions.merge("$sales $decision", 1, Int::plus)
            if (decision == "send_approved") {
                val sent = assertIs<WithdrawalOutcome.Sent>(outcome, name)
                assertEquals(expected.getLong("signed_net_usdf_quarks"), sent.receipt.netUsdMicros, "$name net")
                assertEquals(authorization.sells.map { it.from }, wallet.transport.sells.map { it.from }, "$name sold once")
                val paid = wallet.signed.signedFundings.single().localFiat
                assertEquals(source.getLong("sell_token_quarks"), paid.underlyingTokenAmount.quarks, "$name pays")
                val native = BigDecimal(source.getString("signed_sale_native")).movePointRight(6)
                assertEquals(native.setScale(0, RoundingMode.HALF_UP).toLong(), paid.nativeAmount.quarks, "$name signs")
                val last = kept.last()
                val sold = source.getLong("approved_now_sold_usdf_quarks")
                val delivers = source.getLong("approved_now_delivers_usdf_quarks")
                val earlier = created.sells.first()
                val price = if (earlier.soldUsdMicros!! - earlier.proceedsUsdMicros > sold - delivers) {
                    keptEarlier += name
                    earlier.soldUsdMicros to earlier.proceedsUsdMicros
                } else {
                    sold to delivers
                }
                assertEquals(price, last.soldUsdMicros to last.proceedsUsdMicros, "$name kept price")
                assertEquals(authorization.sells.first().quarks, last.quarks, "$name kept quantity")
            } else {
                assertIs<WithdrawalOutcome.Pending>(outcome, name)
                assertEquals(emptyList(), wallet.signed.signedFundings, "$name paid")
                assertEquals(emptyList(), wallet.transport.funded, "$name paid")
                assertEquals(emptyList(), wallet.transport.withdrawals, "$name sent")
                assertEquals(SwapState.CREATED, swap.view.state, name)
                assertEquals(created, wallet.store.attempts.values.single(), "$name record")
            }
        }
        assertEquals(
            mapOf(
                "one sale send_approved" to 15,
                "one sale fresh_approval" to 10,
                "more send_approved" to 4,
                "more fresh_approval" to 9,
            ),
            decisions,
        )
        assertTrue("approve-pool-fee-lower" in keptEarlier, "$keptEarlier")
    }

    /** The approval carries the card's figures whatever has happened since, or isn't given at all. */
    @Test
    fun `a reserve that moves between the review and the swipe is approved only as it was shown`() = runTest {
        val sources = PricingVectors.fixture.getJSONObject("pricing_sweep").getJSONArray("setups").objects()
            .single { it.getString("name") == "two-currencies" }.getJSONArray("sources").objects()
        val wallet = wallet(Rate.oneToOne, 250_000, 0, sources)
        val card = wallet.review()
        val shown = card.plan(8_000_000).legs.map { assertNotNull(it.quarks).soldUsdMicros }
        assertEquals(5_222_799, shown.first())

        wallet.transport.pools.values.forEach { it.supply += 100 * TOKEN }
        assertEquals(shown, wallet.authorize(card, 8_000_000).getOrThrow().sells.map { it.soldUsdMicros })

        wallet.transport.pools.values.forEach { it.supply += 900 * TOKEN }
        assertIs<WithdrawalError.ReviewOutdated>(wallet.authorize(card, 8_000_000).exceptionOrNull())
        wallet.assertNothingSigned("a cent more")
    }

    /** Small rises never add up to a new baseline, whether the one before was sent or refused. */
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
                val causes = wallet.assertRepriced(expected, authorization, what)
                // The same approval each time, in the wallet that has just refused it.
                val outcome = wallet.executor.submit(authorization, owner, SWIPE + i)
                val decision = expected.getString("decision")
                if (decision == "send_approved") {
                    wallet.assertSentAsExpected(expected, authorization, input.getLong("dollars_usdf_quarks"), outcome, what)
                    // An approval is spent once sent, so the next refresh meets the same wallet before that.
                    wallet = walletOf(sequence.getString("pricing_case")).first
                } else {
                    wallet.assertAsksAgain(outcome, what, causes)
                }
                decision
            }
        }
        assertEquals(
            mapOf(
                "refresh-small-rises-add-up" to listOf("send_approved", "fresh_approval", "fresh_approval", "send_approved"),
                "refresh-fee-rate-falls-and-returns" to listOf("send_approved", "send_approved", "fresh_approval"),
                "refresh-worth-falls-and-returns" to listOf("send_approved", "send_approved"),
            ),
            decided,
        )
    }

    @Test
    fun `every swept amount is sent unchanged, and asks again when a moved reserve changes a figure`() = runTest(timeout = 10.minutes) {
        val sweep = PricingVectors.fixture.getJSONObject("pricing_sweep")
        val increment = sweep.getLong("increment_micros")
        val amounts = (sweep.getLong("from_micros")..sweep.getLong("through_micros") step increment).toList()
        assertEquals(300, amounts.size)
        val rate = Rate(sweep.getString("fx_rate").toDouble(), CurrencyCode.valueOf(sweep.getString("currency")))
        val fee = sweep.getLong("withdrawal_fee_usdf_quarks")
        val setups = sweep.getJSONArray("setups").objects()
        assertEquals(2, setups.size, "pricing_sweep changed")
        val asks = mutableMapOf<String, Int>()
        for (setup in setups) {
            val name = setup.getString("name")
            val dollars = setup.getLong("dollars_usdf_quarks")
            val sources = setup.getJSONArray("sources").objects()
            assertEquals(0, setup.getJSONObject("refused").length(), "$name refusals")
            assertEquals(amounts.size, setup.getInt("accepted"), "$name accepted")
            val lastLegs = setup.getJSONArray("last_leg_token_quarks")
            val card = wallet(rate, fee, dollars, sources).review()
            val authorizations = amounts.mapIndexed { i, amount ->
                val what = "$name $amount"
                val unchanged = wallet(rate, fee, dollars, sources)
                val authorization = unchanged.approve(amount, what, card)
                assertEquals(lastLegs.getLong(i), authorization.sells.last().quarks, "$what last sale")
                for (whole in authorization.sells.dropLast(1)) {
                    assertEquals(unchanged.transport.serverTokens.getValue(whole.from), whole.quarks, "$what whole sale")
                }
                assertEquals(emptySet(), unchanged.causes(authorization, rate.currency.fractionDigits), what)
                unchanged.assertSentAsApproved(authorization, unchanged.submit(authorization), what)
                authorization
            }
            for (move in listOf("approved_then_reserve_falls", "approved_then_reserve_rises")) {
                val moved = setup.getJSONObject(move)
                val causes = mutableMapOf<String, Int>()
                var sent = 0
                var asked = 0
                for (authorization in authorizations) {
                    val what = "$name ${authorization.amountMicros} $move"
                    val wallet = wallet(rate, fee, dollars, sources)
                    wallet.transport.pools.values.forEach { it.supply = moved.getLong("supply_quarks") }
                    val found = wallet.causes(authorization, rate.currency.fractionDigits)
                    found.forEach { causes.merge(it, 1, Int::plus) }
                    val outcome = wallet.submit(authorization)
                    if (found.isEmpty()) {
                        wallet.assertSentAsApproved(authorization, outcome, what)
                        sent++
                    } else {
                        wallet.assertAsksAgain(outcome, what, found)
                        asked++
                    }
                }
                val expected = moved.getJSONObject("causes")
                assertEquals(expected.keys().asSequence().associateWith(expected::getInt), causes, "$name $move causes")
                assertEquals(moved.getInt("send_approved"), sent, "$name $move sent")
                assertEquals(moved.getInt("fresh_approval"), asked, "$name $move asked again")
                asks["$name $move"] = asked
            }
        }
        assertEquals(
            mapOf(
                "one-currency-and-dollars approved_then_reserve_falls" to 249,
                "one-currency-and-dollars approved_then_reserve_rises" to 149,
                "two-currencies approved_then_reserve_falls" to 194,
                "two-currencies approved_then_reserve_rises" to 300,
            ),
            asks,
        )
    }

    /** What the second wallet's rise trips on: the first sale's row goes from $5.22 to $5.23. */
    @Test
    fun `a whole sale that would show a cent more is refused, and one that shows the same is signed at more`() = runTest {
        val setup = PricingVectors.fixture.getJSONObject("pricing_sweep").getJSONArray("setups").objects()
            .single { it.getString("name") == "two-currencies" }
        val sources = setup.getJSONArray("sources").objects()
        fun wallet() = wallet(Rate.oneToOne, 250_000, 0, sources)
        val authorization = wallet().approve(8_000_000, "review")
        val whole = authorization.sells.first()
        assertEquals(5_222_799, whole.soldUsdMicros)
        assertEquals(522, shown(5_222_799, 1.0, 2))

        val risen = wallet()
        val pool = risen.transport.pools.getValue(whole.from)
        pool.supply = 510_000_000_000_000
        assertEquals(5_227_383, pool.market.soldUsdMicros(whole.quarks))
        assertEquals(523, shown(5_227_383, 1.0, 2))
        val failed = assertIs<WithdrawalOutcome.Failed>(risen.submit(authorization))
        val exceeded = assertIs<WithdrawalError.SellExceedsReview>(failed.cause)
        assertEquals(whole.from to ReviewFigure.Sold, exceeded.from to exceeded.figure)
        assertEquals(WithdrawalScreen.StaleRate, failed.screen)
        risen.assertNothingSigned("a cent more")

        // A rise the row doesn't show: more is signed for the same tokens, and the difference stays in Dollars.
        val within = wallet()
        within.transport.pools.getValue(whole.from).supply += 100 * TOKEN
        val sold = within.transport.pools.getValue(whole.from).market.soldUsdMicros(whole.quarks)!!
        assertTrue(sold in 5_222_800..5_224_999, "$sold")
        within.assertSentAsApproved(authorization, within.submit(authorization), "the same cents")
        assertEquals(sold, within.signed.signedSells.first().localFiat.nativeAmount.quarks)
    }

    /**
     * The figures are held at the precision the app shows the currency in, for every width it knows. Each reserve
     * is moved to the last supply that changes nothing shown, which sends, and one quark past it, which doesn't.
     */
    @Test
    fun `an approval holds up to the last digit its currency shows`() = runTest(timeout = 2.minutes) {
        assertEquals(0, CurrencyCode.JPY.fractionDigits)
        assertEquals(
            setOf("BHD", "IQD", "JOD", "KWD", "LYD", "OMR", "TND"),
            CurrencyCode.entries.filter { runCatching { it.fractionDigits }.getOrNull() == 3 }.map { it.name }.toSet(),
        )
        val cases = listOf(
            Triple(Rate(157.25, CurrencyCode.JPY), 0, 1_200_000_000L),
            Triple(Rate(1.0, CurrencyCode.USD), 2, 8_000_000L),
            Triple(Rate(0.3125, CurrencyCode.KWD), 3, 2_500_000L),
        )
        for ((rate, digits, amount) in cases) {
            for (balances in listOf(1, 2)) {
                val what = "${rate.currency} from $balances"
                fun wallet() = wallet(
                    FakeWithdrawalTransport(accountKey.base58()).apply {
                        verifiedRate = rate
                        fee = 250_000
                        hold(mint("jeffy"), if (balances == 1) 20_000_000 else 5_222_799, 100)
                        if (balances == 2) hold(mint("mock"), 9_000_000, 100)
                    },
                )
                assertEquals(digits, rate.currency.fractionDigits, what)
                val authorization = wallet().approve(amount, what)
                assertEquals(balances, authorization.sells.size, what)
                fun Wallet.at(supply: Long) = apply { transport.pools.values.forEach { it.supply = supply } }

                val probe = wallet()
                var same = SUPPLY
                var higher = SUPPLY * 2
                fun Wallet.found(digits: Int) = causes(authorization, digits)
                assertTrue(probe.at(same).found(digits).isEmpty(), what)
                assertTrue(probe.at(higher).found(digits).isNotEmpty(), what)
                while (higher - same > 1) {
                    val mid = same + (higher - same) / 2
                    if (probe.at(mid).found(digits).isEmpty()) same = mid else higher = mid
                }
                // Read at two decimals the answer would be another one.
                if (digits == 0) assertTrue(probe.at(same).found(2).isNotEmpty(), what)
                if (digits == 3) assertTrue(probe.at(higher).found(2).isEmpty(), what)

                val last = wallet().at(same)
                last.assertSentAsApproved(authorization, last.submit(authorization), what)
                assertTrue(last.transport.serverDollars > 0, "$what surplus")

                val past = wallet().at(higher)
                val found = past.found(digits)
                past.assertAsksAgain(past.submit(authorization), what, found)
            }
        }
    }

    /** One quark of a coin worth this much is worth many Dollars quarks, so even the smallest sale overshoots. */
    @Test
    fun `what the smallest sale delivers past its share stays in Dollars`() = runTest {
        val name = "price-smallest-quantity-delivers-a-surplus"
        val (wallet, input) = walletOf(name)
        val expected = pricing.getValue(name).getJSONObject("expected")
        val authorization = wallet.approve(input.getLong("amount_micros"), name)
        val sell = AuthorizedSell(mint("whale"), 145_716, 6_000_009, sellFeeBps = 100, soldUsdMicros = 6_060_616)
        assertEquals(listOf(sell), authorization.sells)
        assertEquals(4_000_000, authorization.dollarsUsdMicros)

        val outcome = wallet.submit(authorization)

        wallet.assertSentAsApproved(authorization, outcome, name)
        val signed = wallet.signed.signedSells.single().localFiat
        assertEquals(145_716, signed.underlyingTokenAmount.quarks)
        assertEquals(6_060_616, signed.nativeAmount.quarks)
        assertEquals(10_000_000, wallet.transport.withdrawals.single().grossUsdMicros)
        assertEquals(9_750_000, assertIs<WithdrawalOutcome.Sent>(outcome).receipt.netUsdMicros)
        assertEquals(9, wallet.transport.serverDollars)
        assertEquals("ok", expected.getString("status"))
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

    private companion object {
        const val AMOUNTS = 60
        const val MINOR_UNIT = 10_000L
        const val SWIPE = 1_700_000_000_000L
        const val TOKEN = 10_000_000_000L

        /** Not in the vectors: a figure Android's six-decimal wire amount can't say. */
        const val MISSTATED = "signed_display_differs"
        val CAUSES = listOf(
            "needs_more", "holding_short", "fee_rate_higher", "sold_display_higher", "fee_display_higher", "sale_below_minimum",
        )
    }
}
