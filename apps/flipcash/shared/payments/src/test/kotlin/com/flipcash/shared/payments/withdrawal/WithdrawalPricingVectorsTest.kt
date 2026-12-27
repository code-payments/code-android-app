package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.Rational
import com.flipcash.app.tokens.fiatMicrosFromUsd
import com.flipcash.libs.currency.math.CurveTestInitializer
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.HOUSE_SELL_FEE_BPS
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.math.BigInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The shared `test-vectors/withdraw_v2.json`, and its pricing sources as production inputs. */
internal object PricingVectors {
    val fixture: JSONObject by lazy {
        JSONObject(
            javaClass.classLoader!!.getResourceAsStream("withdraw_v2.json")!!.bufferedReader().use { it.readText() },
        )
    }

    fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    fun JSONArray.strings(): List<String> = List(length()) { getString(it) }

    fun JSONObject.longOrNull(key: String): Long? = if (isNull(key)) null else getLong(key)

    fun JSONObject.feeBps(key: String = "pool_sell_fee_bps"): Int = if (isNull(key)) HOUSE_SELL_FEE_BPS else getInt(key)

    fun source(id: String): String = if (id == "dollars") WithdrawalFunding.DOLLARS_ID else id

    /** The inputs of a pricing case, with nothing read from its expected answer or its `amount_usdf_quarks`. */
    fun inputs(case: JSONObject): WithdrawalFundingInputs {
        val usdRate = assertNotNull(Rational.parse(case.getString("fx_rate")))
        val fee = case.getLong("withdrawal_fee_usdf_quarks")
        val dollars = case.getLong("dollars_usdf_quarks")
        return WithdrawalFundingInputs(
            currency = CurrencyCode.valueOf(case.getString("currency")),
            minorDigits = case.getInt("minor_digits"),
            flatFeeMicros = assertNotNull(fiatMicrosFromUsd(fee, usdRate)),
            balances = buildList {
                if (dollars > 0L) add(WithdrawalHolding.dollars(dollars))
                for (it in case.getJSONArray("sources").objects()) {
                    val market = SellMarket(it.getLong("supply_quarks"), DECIMALS, it.feeBps())
                    add(assertNotNull(WithdrawalHolding.token(it.getString("id"), it.getLong("token_quarks"), market)))
                }
            },
            usdRate = usdRate,
            flatFeeUsdMicros = fee,
        )
    }
}

/**
 * Runs `pricing_cases` and `pricing_quantities` of the shared vectors through the code the review and the
 * send use. `pricing_approvals`, `pricing_approval_sequences` and `pricing_sweep` are in
 * [WithdrawalPricingApprovalTest]. The counts are pinned so a refreshed copy cannot silently drop a case.
 */
@RunWith(RobolectricTestRunner::class)
class WithdrawalPricingVectorsTest {

    init {
        CurveTestInitializer.initialize()
    }

    @Test
    fun `every pricing case`() = with(PricingVectors) {
        val cases = fixture.getJSONArray("pricing_cases").objects()
        assertEquals(74, cases.size, "pricing_cases changed; refresh the count")
        val statuses = mutableMapOf<ExecutableStatus, Int>()
        var unpinned = 0
        for (case in cases) {
            val name = case.getString("name")
            val input = case.getJSONObject("input")
            val expected = case.getJSONObject("expected")
            val amount = input.getLong("amount_micros")
            val inputs = inputs(input)
            val plan = inputs.plan(amount)
            statuses.merge(plan.status, 1, Int::plus)

            // A null figure in the display currency isn't pinned: truncating and rounding it half up disagree.
            fun display(json: JSONObject, key: String, actual: Long?, what: String) {
                if (json.isNull(key)) {
                    unpinned++
                    return
                }
                assertEquals(json.getLong(key), actual, "$name $what")
            }

            assertEquals(input.getLong("amount_usdf_quarks"), inputs.signedGrossUsdMicros(amount), "$name amount in quarks")
            assertEquals(expected.getLong("hint_minor_units"), inputs.hintMinorUnits(), "$name hint")
            assertEquals(expected.getString("money_state"), plan.moneyState.name.lowercase(), "$name money state")
            assertEquals(expected.longOrNull("min_amount_micros"), inputs.minAmountMicros(), "$name min amount")
            assertEquals(
                expected.getLong("ceiling_usdf_quarks"),
                WithdrawalPricing.ceilingUsdMicros(inputs.balances, inputs.minorDigits, inputs.usdRate),
                "$name ceiling",
            )
            assertEquals(expected.getLong("min_micros"), plan.minMicros, "$name min")
            val status = when (val status = expected.getString("status")) {
                "over_ceiling" -> ExecutableStatus.OverCeiling
                "below_minimum" -> ExecutableStatus.BelowMinimum
                "preflight_failed" -> ExecutableStatus.PreflightFailed
                "ok" -> ExecutableStatus.Ok
                else -> error("unknown status $status")
            }
            assertEquals(status, plan.status, "$name status")
            // The keypad stops at the same amount the review does.
            assertEquals(status == ExecutableStatus.OverCeiling, amount > inputs.ceilingMicros(), "$name entry ceiling")
            assertEquals(expected.getJSONArray("excluded_sources").strings().map(::source), plan.excludedSources, "$name excluded")

            val legs = expected.getJSONArray("legs").objects()
            assertEquals(legs.map { source(it.getString("source")) }, plan.legs.map { it.source }, "$name sources")
            legs.zip(plan.legs).forEachIndexed { n, (leg, actual) ->
                val row = "$name leg $n"
                val quarks = assertNotNull(actual.quarks, row)
                assertEquals(leg.getBoolean("conversion"), actual.conversion, "$row conversion")
                assertEquals(leg.longOrNull("token_quarks"), quarks.tokenQuarks, "$row quarks")
                assertEquals(leg.longOrNull("held_token_quarks"), quarks.heldTokenQuarks, "$row held")
                assertEquals(leg.getLong("sold_usdf_quarks"), quarks.soldUsdMicros, "$row sold")
                assertEquals(leg.getLong("fee_usdf_quarks"), quarks.feeUsdMicros, "$row fee")
                assertEquals(leg.getLong("delivered_usdf_quarks"), quarks.deliveredUsdMicros, "$row delivered")
                assertEquals(leg.getLong("balance_usdf_quarks"), quarks.balanceUsdMicros, "$row balance")
                assertEquals(leg.getInt("sell_fee_bps"), actual.sellFeeBps, "$row bps")
                assertEquals(leg.getBoolean("partial"), actual.partial, "$row partial")
                assertEquals(leg.getLong("taken_usdf_quarks"), quarks.takenUsdMicros, "$row taken")
                assertEquals(leg.longOrNull("one_quark_less_worth_usdf_quarks"), quarks.oneQuarkLessWorthUsdMicros, "$row one quark less")
                leg.longOrNull("one_quark_less_worth_usdf_quarks")?.let { less ->
                    val pricing = inputs.balances.first { it.id == actual.source }.pricing!!
                    assertEquals(less, pricing.floorUsdMicros(quarks.tokenQuarks!! - 1), "$row one quark less, priced again")
                    if (actual.partial) assertTrue(less < quarks.takenUsdMicros, "$row isn't the smallest")
                }
                display(leg, "taken_micros", actual.takenMicros, "leg $n taken shown")
                display(leg, "balance_micros", actual.balanceMicros, "leg $n balance shown")
                display(leg, "sold_micros", actual.soldMicros, "leg $n sold shown")
                display(leg, "fee_micros", actual.feeMicros, "leg $n fee shown")
                display(leg, "delivered_micros", actual.deliveredMicros, "leg $n delivered shown")
            }

            val rows = plan.legs.map { it.quarks!! }
            val signed = plan.signed
            if (status == ExecutableStatus.Ok) {
                assertNotNull(signed, "$name signs figures")
                assertEquals(expected.getLong("gross_usdf_quarks"), signed.grossUsdMicros, "$name gross")
                assertEquals(expected.getLong("gross_usdf_quarks"), rows.sumOf { row -> row.soldUsdMicros }, "$name gross, summed")
                assertEquals(expected.getLong("conversion_fee_usdf_quarks"), signed.conversionFeeUsdMicros, "$name fees")
                assertEquals(expected.getLong("conversion_fee_usdf_quarks"), rows.sumOf { row -> row.feeUsdMicros }, "$name fees, summed")
                assertEquals(expected.getLong("surplus_usdf_quarks"), signed.surplusUsdMicros, "$name surplus")
                assertEquals(expected.getLong("send_usdf_quarks"), signed.sendUsdMicros, "$name send")
                assertEquals(expected.getLong("signed_net_usdf_quarks"), signed.signedNetUsdMicros, "$name net")
                assertEquals(expected.getLong("signed_net_usd_cents"), inputs.signedNetCents(plan), "$name cents")
                display(expected, "send_micros", plan.sendMicros, "send shown")
            } else {
                assertNull(signed, "$name signs nothing")
            }
            display(expected, "gross_micros", plan.grossMicros, "gross shown")
            display(expected, "conversion_fee_micros", plan.conversionFeeMicros, "fees shown")
            display(expected, "receive_micros", plan.receiveMicros, "receive shown")
            when (val card = if (expected.isNull("card")) null else expected.getString("card")) {
                null -> assertTrue(!plan.isDollarsOnly && !plan.isMixed, "$name has no card")
                "dollars_only" -> assertTrue(plan.isDollarsOnly, "$name dollars_only")
                "mixed" -> assertTrue(plan.isMixed, "$name mixed")
                else -> error("unknown card $card")
            }

            if (expected.isNull("failure")) {
                assertNull(plan.failure, "$name failure")
            } else {
                val failure = expected.getJSONObject("failure")
                assertEquals("leg_below_minimum", failure.getString("reason"), name)
                val actual = assertIs<PreflightFailure.LegBelowMinimum>(plan.failure, name)
                assertEquals(source(failure.getString("source")), actual.source, "$name failed source")
                assertEquals(failure.getLong("minimum_micros"), actual.minimumMicros, "$name failed minimum")
                display(failure, "sold_micros", actual.soldMicros, "failed sale")
            }
        }
        assertEquals(
            mapOf(
                ExecutableStatus.Ok to 58,
                ExecutableStatus.OverCeiling to 2,
                ExecutableStatus.BelowMinimum to 9,
                ExecutableStatus.PreflightFailed to 5,
            ),
            statuses,
        )
        assertTrue(unpinned > 0, "no case rounds its amount")
    }

    /** A `cases` row held as real pool tokens: the fewest quarks worth each fiat balance on the curve. */
    private fun heldOnTheCurve(name: String): Pair<Long, WithdrawalFundingInputs> = with(PricingVectors) {
        val input = fixture.getJSONArray("cases").objects().single { it.getString("name") == name }.getJSONObject("input")
        val balances = input.getJSONArray("balances").objects().map { balance ->
            val worth = balance.getLong("fiat_micros")
            if (balance.getString("id") == "dollars") {
                WithdrawalHolding.dollars(worth)
            } else {
                val market = SellMarket(supplyQuarks = 500_000_000_000_000, DECIMALS, balance.feeBps())
                val quarks = assertNotNull(WithdrawalSellSizing.smallestQuantityBeforeFee(worth, market, market.supplyQuarks))
                assertNotNull(WithdrawalHolding.token(balance.getString("id"), quarks, market))
            }
        }
        val fee = input.getLong("withdrawal_fee_micros")
        input.getLong("amount_micros") to WithdrawalFundingInputs(
            currency = CurrencyCode.USD,
            minorDigits = input.getInt("minor_digits"),
            flatFeeMicros = fee,
            balances = balances,
            usdRate = Rational.parse("1")!!,
            flatFeeUsdMicros = fee,
        )
    }

    @Test
    fun `a balance whose sale does not clear the flat fee is at or below it`() {
        val (amount, inputs) = heldOnTheCurve("money-state-tokens-send-equals-fee")
        val plan = inputs.plan(amount)
        assertEquals(252_525L, plan.ceilingMicros)
        assertEquals(249_999L, inputs.balances.single().let { it.pricing!!.netUsdMicros(it.quarks) })
        assertEquals(WithdrawalMoneyState.AtOrBelowFee, plan.moneyState)
        assertEquals(ExecutableStatus.BelowMinimum, plan.status)
        assertEquals(260_000L, plan.minMicros)
        assertNull(inputs.minAmountMicros())
    }

    /**
     * The fiat case reads spendable at 252,526, where it rounds the fee half up to 2,525. A sale on the curve rounds
     * what it delivers down, so it still brings in exactly the flat fee there and passes it one micro later.
     */
    @Test
    fun `a balance is spendable once its sale brings in one micro more than the flat fee`() {
        val (amount, inputs) = heldOnTheCurve("money-state-tokens-send-one-micro-over-fee")
        val holding = inputs.balances.single()
        val market = holding.pricing!!
        assertEquals(252_526L, holding.balanceUsdMicros)
        assertEquals(250_000L, market.netUsdMicros(holding.quarks))
        assertEquals(WithdrawalMoneyState.AtOrBelowFee, inputs.plan(amount).moneyState)

        val oneMore = assertNotNull(WithdrawalSellSizing.smallestQuantityBeforeFee(252_527, market, market.supplyQuarks))
        assertEquals(250_001L, market.netUsdMicros(oneMore))
        val over = inputs.copy(balances = listOf(assertNotNull(WithdrawalHolding.token(holding.id, oneMore, market))))
        val plan = over.plan(amount)
        assertEquals(WithdrawalMoneyState.Spendable, plan.moneyState)
        assertEquals(ExecutableStatus.BelowMinimum, plan.status)
        assertNull(over.minAmountMicros())
    }

    @Test
    fun `Dollars of exactly half a minor unit count and are spent first`() {
        val (amount, inputs) = heldOnTheCurve("dust-dollars-at-floor-counts")
        val plan = inputs.plan(amount)
        assertEquals(5_005_000L, plan.ceilingMicros)
        assertEquals(ExecutableStatus.Ok, plan.status)
        assertEquals(listOf(WithdrawalFunding.DOLLARS_ID to 5_000L, "jeffy" to 3_995_000L), plan.legs.map { it.source to it.quarks!!.takenUsdMicros })
        assertEquals(39_950L, plan.conversionFeeMicros)
        assertEquals(3_960_050L, plan.sendMicros)

        val under = inputs.copy(balances = listOf(WithdrawalHolding.dollars(4_999)) + inputs.balances.drop(1))
        assertEquals(5_000_000L, under.plan(amount).ceilingMicros)
        assertEquals(listOf(WithdrawalFunding.DOLLARS_ID), under.plan(amount).excludedSources)
    }

    @Test
    fun `an amount that is both over the ceiling and under the minimum reads as over`() {
        val inputs = WithdrawalFundingInputs(CurrencyCode.USD, 2, 250_000, listOf(WithdrawalHolding.dollars(50_000)), Rational.fromRate(1.0)!!)
        val plan = inputs.plan(100_000)
        assertEquals(ExecutableStatus.OverCeiling, plan.status)
        assertNull(plan.receiveMicros)
    }

    @Test
    fun `every pricing quantity`() = with(PricingVectors) {
        val cases = fixture.getJSONArray("pricing_quantities").objects()
        assertEquals(14, cases.size, "pricing_quantities changed; refresh the count")
        for (case in cases) {
            val name = case.getString("name")
            val market = SellMarket(case.getLong("supply_quarks"), DECIMALS, case.feeBps("sell_fee_bps"))
            val held = case.getLong("held_token_quarks")
            val need = case.getLong("need_usdf_quarks")
            assertEquals(case.getLong("held_delivers_usdf_quarks"), market.netUsdMicros(held), "$name held")
            val quarks = case.longOrNull("token_quarks") ?: continue
            assertEquals(case.longOrNull("delivered_usdf_quarks"), market.netUsdMicros(quarks), "$name delivered")
            val less = market.netUsdMicros(quarks - 1)
            assertEquals(case.longOrNull("one_quark_less_delivers_usdf_quarks"), less, "$name one quark less")
            assertTrue(less!! < need, "$name isn't the smallest")
        }
    }

    @Test
    fun `every sale sized before its fee`() = with(PricingVectors) {
        val cases = fixture.getJSONArray("pricing_sale_quantities").objects()
        assertEquals(14, cases.size, "pricing_sale_quantities changed; refresh the count")
        for (case in cases) {
            val name = case.getString("name")
            val market = SellMarket(case.getLong("supply_quarks"), DECIMALS, case.feeBps("sell_fee_bps"))
            val held = case.getLong("held_token_quarks")
            val target = case.getLong("target_usdf_quarks")
            assertEquals(case.getLong("balance_usdf_quarks"), market.soldUsdMicros(held), "$name balance")
            val partial = case.getBoolean("partial")
            val quarks = if (partial) WithdrawalSellSizing.smallestQuantityBeforeFee(target, market, held) else held
            assertEquals(case.getLong("token_quarks"), quarks, "$name quarks")
            val sold = assertNotNull(market.soldUsdMicros(quarks!!), name)
            assertEquals(case.getLong("sold_usdf_quarks"), sold, "$name sold")
            assertEquals(case.getLong("delivered_usdf_quarks"), market.netUsdMicros(quarks), "$name delivered")
            assertEquals(case.getLong("fee_usdf_quarks"), sold - market.netUsdMicros(quarks)!!, "$name fee")
            assertEquals(case.getLong("surplus_usdf_quarks"), maxOf(0L, sold - target), "$name surplus")
            assertEquals(case.getLong("still_to_take_usdf_quarks"), maxOf(0L, target - sold), "$name still to take")
            case.longOrNull("one_quark_less_worth_usdf_quarks")?.let { less ->
                assertEquals(less, market.floorUsdMicros(quarks - 1), "$name one quark less")
                assertTrue(less < target, "$name isn't the smallest")
            }
        }
    }

    @Test
    fun `a figure that doesn't fit is refused, never wrapped`() {
        val max = BigInteger.valueOf(Long.MAX_VALUE)
        val min = BigInteger.valueOf(Long.MIN_VALUE)
        for (fits in listOf(max, max - BigInteger.ONE, BigInteger.ZERO, -BigInteger.ONE, min)) {
            assertEquals(fits, BigInteger.valueOf(fits.toLongChecked()))
        }
        for (over in listOf(max + BigInteger.ONE, min - BigInteger.ONE, BigInteger.ONE.shiftLeft(64), -BigInteger.ONE.shiftLeft(64))) {
            assertFailsWith<ArithmeticException>("$over") { over.toLongChecked() }
        }

        val double = Rational.fromRate(2.0)!!
        val half = Rational.fromRate(0.5)!!
        assertEquals(Long.MAX_VALUE - 1, WithdrawalPricing.displayMicros(Long.MAX_VALUE / 2, double))
        assertFailsWith<ArithmeticException> { WithdrawalPricing.displayMicros(Long.MAX_VALUE / 2 + 1, double) }
        assertFailsWith<ArithmeticException> { WithdrawalPricing.usdMicros(Long.MAX_VALUE / 2 + 1, half) }
        assertFailsWith<ArithmeticException> { WithdrawalPricing.largestAmountMicros(Long.MAX_VALUE, double) }
        assertFailsWith<ArithmeticException> { WithdrawalPricing.minorUnits(Long.MAX_VALUE, Rational.fromRate(20_000.0)!!, 2) }
    }

    @Test
    fun `an amount turns into USDF quarks half up, once`() {
        val figures = listOf(
            Triple(1_000_000L, "1.4", 714_286L),
            Triple(1_890_000L, "1.4", 1_350_000L),
            Triple(1_010_000L, "1.28", 789_063L),
            Triple(1_000_000L, "1.01", 990_099L),
            Triple(910_000L, "1.3737", 662_444L),
            Triple(107_650_000L, "1.3737", 78_365_000L),
            Triple(14_010_000L, "1.4", 10_007_143L),
        )
        for ((amount, fx, usd) in figures) {
            assertEquals(usd, WithdrawalPricing.usdMicros(amount, Rational.parse(fx)!!), "$amount at $fx")
            // The rate the app holds is a double; it has to give the same answer.
            assertEquals(usd, WithdrawalPricing.usdMicros(amount, Rational.fromRate(fx.toDouble())!!), "$amount at $fx as held")
        }
    }

    @Test
    fun `the entry ceiling is the last amount the review takes`() {
        for (fx in listOf("1", "1.4", "1.28", "1.01", "1.3737", "0.79", "157.31", "0.5")) {
            val rate = Rational.parse(fx)!!
            for (ceiling in listOf(0L, 1L, 714_286L, 24_668_685L, 9_999_999_999L)) {
                val amount = WithdrawalPricing.largestAmountMicros(ceiling, rate)
                assertTrue(WithdrawalPricing.usdMicros(amount, rate) <= ceiling, "$ceiling at $fx")
                assertTrue(WithdrawalPricing.usdMicros(amount + 1, rate) > ceiling, "$ceiling at $fx, one more")
            }
        }
        assertEquals(34_536_159L, WithdrawalPricing.largestAmountMicros(24_668_685, Rational.parse("1.4")!!))
    }
}
