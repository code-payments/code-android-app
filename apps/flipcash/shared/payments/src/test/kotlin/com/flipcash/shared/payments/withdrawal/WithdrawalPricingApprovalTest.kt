package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.Rational
import com.flipcash.shared.payments.withdrawal.PricingVectors.feeBps
import com.flipcash.shared.payments.withdrawal.PricingVectors.longOrNull
import com.flipcash.shared.payments.withdrawal.PricingVectors.objects
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Rate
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
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Runs `pricing_approvals` and `pricing_sweep` of the shared vectors through the production authorizer and
 * executor: what the review showed, what a swipe on it signs and what the receipt says have to agree, and a
 * swipe that would need one more quark than it showed has to stop before anything starts.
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
    private val mints: Map<String, Mint> = listOf("bits", "jeffy", "mock")
        .zip((7..9).map { n -> Mint(List(32) { n.toByte() }) }.sortedBy { it.base58() })
        .toMap()

    private class Wallet(val transport: FakeWithdrawalTransport, val executor: WithdrawalExecutor)

    private fun wallet(rate: Rate, fee: Long, dollars: Long, sources: List<JSONObject>): Wallet {
        val transport = FakeWithdrawalTransport(accountKey.base58())
        transport.verifiedRate = rate
        transport.fee = fee
        transport.serverDollars = dollars
        transport.show(sources)
        val executor = WithdrawalExecutor(transport, InMemoryWithdrawalStore())
        executor.settleInterval = Duration.ZERO
        return Wallet(transport, executor)
    }

    private fun mint(id: String): Mint = mints.getValue(id)

    private fun FakeWithdrawalTransport.show(sources: List<JSONObject>) {
        pools.clear()
        serverTokens.clear()
        for (source in sources) {
            val mint = mint(source.getString("id"))
            pools[mint] = FakeWithdrawalTransport.Pool(mint, source.getLong("supply_quarks"), source.feeBps())
            serverTokens[mint] = source.getLong("token_quarks")
        }
    }

    private suspend fun Wallet.review(): WithdrawalFundingInputs =
        WithdrawalAuthorizer(transport).review(owner, transport.verifiedRate!!.currency).getOrThrow()

    private suspend fun Wallet.authorize(card: WithdrawalFundingInputs, amount: Long): Result<WithdrawalAuthorization> =
        WithdrawalAuthorizer(transport).authorize(owner, card, amount, destination, destinationOwner)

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
                AuthorizedSell(Mint(leg.source), row.tokenQuarks!!, row.deliveredUsdMicros, leg.sellFeeBps)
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
    }

    /**
     * That nothing started. A price that moved opens a fresh card (4.3a); only a balance that is gone says
     * so (4.3b).
     */
    private fun Wallet.assertAsksAgain(outcome: WithdrawalOutcome, what: String, holdingShort: Boolean = false) {
        val failed = assertIs<WithdrawalOutcome.Failed>(outcome, what)
        val failure = if (holdingShort) WithdrawalFailure.BalanceChanged else WithdrawalFailure.StaleRate
        assertEquals(failure, failed.failure, "$what: ${failed.cause}")
        assertEquals(emptyList(), transport.sells, "$what sold")
        assertEquals(emptyList(), transport.withdrawals, "$what sent")
    }

    @Test
    fun `every pricing approval`() = runTest {
        val cases = PricingVectors.fixture.getJSONArray("pricing_approvals").objects()
        assertEquals(26, cases.size, "pricing_approvals changed; refresh the count")
        val pricing = PricingVectors.fixture.getJSONArray("pricing_cases").objects().associateBy { it.getString("name") }
        val decisions = mutableMapOf<String, Int>()
        for (case in cases) {
            val name = case.getString("name")
            val input = pricing.getValue(case.getString("pricing_case")).getJSONObject("input")
            val approved = case.getJSONObject("input").getJSONObject("approved")
            val refreshed = case.getJSONObject("input").getJSONObject("refreshed").getJSONArray("sources").objects()
            val expected = case.getJSONObject("expected")
            val decision = expected.getString("decision")
            decisions.merge(decision, 1, Int::plus)
            val amount = input.getLong("amount_micros")
            val dollars = input.getLong("dollars_usdf_quarks")
            val wallet = wallet(
                rate = Rate(input.getString("fx_rate").toDouble(), CurrencyCode.valueOf(input.getString("currency"))),
                fee = input.getLong("withdrawal_fee_usdf_quarks"),
                dollars = dollars,
                sources = input.getJSONArray("sources").objects(),
            )

            val authorization = wallet.approve(amount, name)

            assertEquals(approved.getLong("send_usdf_quarks"), authorization.grossUsdMicros, "$name approved send")
            assertEquals(approved.getLong("signed_net_usdf_quarks"), authorization.netUsdMicros, "$name approved net")
            val legs = approved.getJSONArray("legs").objects()
            assertEquals(
                legs.filter { it.getBoolean("conversion") }.map {
                    AuthorizedSell(
                        from = mint(it.getString("source")),
                        quarks = it.getLong("token_quarks"),
                        proceedsUsdMicros = it.getLong("delivered_usdf_quarks"),
                        sellFeeBps = it.getInt("sell_fee_bps"),
                    )
                },
                authorization.sells,
                "$name approved sells",
            )

            wallet.transport.show(refreshed)
            for (source in expected.getJSONArray("sources").objects()) {
                val row = "$name ${source.getString("source")}"
                val mint = mint(source.getString("source"))
                val sell = authorization.sells.first { it.from == mint }
                val market = wallet.transport.pools.getValue(mint).market
                val held = wallet.transport.serverTokens.getValue(mint)
                assertEquals(source.getInt("sell_fee_bps"), market.feeBps, "$row fee")
                val smallest = WithdrawalSellSizing.smallestQuantity(sell.proceedsUsdMicros, market, held)
                assertEquals(source.longOrNull("smallest_token_quarks"), smallest, "$row smallest")
                assertEquals(source.longOrNull("smallest_sold_usdf_quarks"), smallest?.let(market::soldUsdMicros), "$row smallest sold")
                assertEquals(source.getBoolean("needs_more"), smallest == null || smallest > sell.quarks, "$row needs more")
                assertEquals(source.getBoolean("holding_short"), held < sell.quarks, "$row holding short")
                source.longOrNull("one_quark_less_delivers_usdf_quarks")?.let {
                    assertEquals(it, market.netUsdMicros(smallest!! - 1), "$row one quark less")
                }
                source.longOrNull("approved_now_delivers_usdf_quarks")?.let {
                    assertEquals(it, market.netUsdMicros(sell.quarks), "$row approved now")
                }
            }

            val outcome = wallet.submit(authorization)

            when (decision) {
                "send_approved" -> {
                    wallet.assertSentAsApproved(authorization, outcome, name)
                    assertEquals(expected.getLong("send_usdf_quarks"), authorization.grossUsdMicros, "$name send")
                    assertEquals(expected.getLong("signed_net_usdf_quarks"), authorization.netUsdMicros, "$name net")
                    val surplus = authorization.dollarsUsdMicros + authorization.sells.sumOf { it.proceedsUsdMicros } -
                        authorization.grossUsdMicros
                    assertEquals(
                        expected.getLong("left_in_dollars_usdf_quarks"),
                        wallet.transport.serverDollars - (dollars - authorization.dollarsUsdMicros) - surplus,
                        "$name left in Dollars",
                    )
                }
                "fresh_approval" -> {
                    val short = expected.getJSONArray("sources").objects().any { it.getBoolean("holding_short") }
                    wallet.assertAsksAgain(outcome, name, holdingShort = short)
                    // The next review is priced on what is held now, so a swipe on it isn't stopped the same way.
                    val card = wallet.review()
                    if (card.plan(amount).status == ExecutableStatus.Ok) {
                        val again = wallet.approve(amount, "$name again")
                        assertTrue(again.id != authorization.id)
                        wallet.assertSentAsApproved(again, wallet.executor.submit(again, owner, SWIPE + 1), "$name again")
                    } else {
                        assertTrue(amount > card.ceilingMicros(), "$name can be entered again but not reviewed")
                    }
                }
                else -> error("unknown decision $decision")
            }
        }
        assertEquals(mapOf("send_approved" to 15, "fresh_approval" to 11), decisions)
    }

    @Test
    fun `every swept amount is approved and sent, and asks again when the reserve falls too far`() = runTest(timeout = 5.minutes) {
        val sweep = PricingVectors.fixture.getJSONObject("pricing_sweep")
        val increment = sweep.getLong("increment_micros")
        val amounts = (sweep.getLong("from_micros")..sweep.getLong("through_micros") step increment).toList()
        assertEquals(300, amounts.size)
        val rate = Rate(sweep.getString("fx_rate").toDouble(), CurrencyCode.valueOf(sweep.getString("currency")))
        val fee = sweep.getLong("withdrawal_fee_usdf_quarks")
        val setups = sweep.getJSONArray("setups").objects()
        assertEquals(2, setups.size, "pricing_sweep changed")
        for (setup in setups) {
            val name = setup.getString("name")
            val dollars = setup.getLong("dollars_usdf_quarks")
            val sources = setup.getJSONArray("sources").objects()
            assertEquals(0, setup.getJSONObject("refused").length(), "$name refusals")
            assertEquals(amounts.size, setup.getInt("accepted"), "$name accepted")
            val lastLegs = setup.getJSONArray("last_leg_token_quarks")
            val falls = setup.getJSONObject("approved_then_reserve_falls")
            var sent = 0
            var asked = 0
            val card = wallet(rate, fee, dollars, sources).review()
            amounts.forEachIndexed { i, amount ->
                val what = "$name $amount"
                val unchanged = wallet(rate, fee, dollars, sources)
                val authorization = unchanged.approve(amount, what, card)
                assertEquals(lastLegs.getLong(i), authorization.sells.last().quarks, "$what last sale")
                for (whole in authorization.sells.dropLast(1)) {
                    assertEquals(unchanged.transport.serverTokens.getValue(whole.from), whole.quarks, "$what whole sale")
                }
                unchanged.assertSentAsApproved(authorization, unchanged.submit(authorization), what)

                val fallen = wallet(rate, fee, dollars, sources)
                fallen.transport.pools.values.forEach { it.supply = falls.getLong("supply_quarks") }
                val outcome = fallen.submit(authorization)
                if (outcome is WithdrawalOutcome.Sent) {
                    fallen.assertSentAsApproved(authorization, outcome, what)
                    sent++
                } else {
                    fallen.assertAsksAgain(outcome, what)
                    asked++
                }
            }
            assertEquals(falls.getInt("send_approved"), sent, "$name sent after the reserve falls")
            assertEquals(falls.getInt("fresh_approval"), asked, "$name asked again after the reserve falls")
        }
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
                val wallet = Wallet(transport, WithdrawalExecutor(transport, InMemoryWithdrawalStore()))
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
     * The contract reads a balance half up to a USD micro and the sale truncates its price, so a balance
     * within half a micro under the minimum is counted but can't be sold. That stops before anything is signed.
     */
    @Test
    fun `a balance at the minimum is sold, one a hair under is refused unsigned, one further under is not counted`() = runTest {
        for (rate in listOf(Rate(1.0, CurrencyCode.USD), Rate(1.4, CurrencyCode.CAD))) {
            val transport = FakeWithdrawalTransport(accountKey.base58())
            transport.verifiedRate = rate
            transport.fee = 0
            transport.serverDollars = 5_000_000
            val jeffy = mint("jeffy")
            val fx = Rational.fromRate(rate.fx)!!
            val least = transport.hold(jeffy, WithdrawalPricing.usdMicros(MINOR_UNIT, fx))
            val outcomes = listOf(-10_000, -2, -1, 0, 1, 2).associateWith { offset ->
                val held = least + offset
                transport.serverDollars = 5_000_000
                transport.serverTokens[jeffy] = held
                val wallet = Wallet(transport, WithdrawalExecutor(transport, InMemoryWithdrawalStore()))
                wallet.executor.settleInterval = Duration.ZERO
                val what = "${rate.currency} $offset"
                val price = transport.priceSell(jeffy, held, rate).getOrThrow()
                val card = wallet.review()
                val ceiling = card.ceilingMicros()
                if (ceiling == WithdrawalPricing.largestAmountMicros(5_000_000, fx)) return@associateWith "not counted"
                assertEquals(WithdrawalPricing.largestAmountMicros(5_000_000 + price.netUsdMicros, fx), ceiling, what)
                if (price.nativeMicros < MINOR_UNIT) {
                    val refusal = wallet.authorize(card, ceiling).exceptionOrNull()
                    assertIs<WithdrawalError.SellBelowMinimum>(refusal, what)
                    "refused"
                } else {
                    val authorization = wallet.approve(ceiling, what, card)
                    assertEquals(listOf(held), authorization.sells.map { it.quarks }, what)
                    val sends = transport.withdrawals.size
                    assertIs<WithdrawalOutcome.Sent>(wallet.submit(authorization), what)
                    assertEquals(sends + 1, transport.withdrawals.size, what)
                    "sold"
                }
            }
            val expected = mapOf(-10_000 to "not counted", -2 to "refused", -1 to "refused", 0 to "sold", 1 to "sold", 2 to "sold")
            assertEquals(expected, outcomes, "${rate.currency}")
        }
    }

    private companion object {
        const val AMOUNTS = 60
        const val MINOR_UNIT = 10_000L
        const val SWIPE = 1_700_000_000_000L
    }
}
