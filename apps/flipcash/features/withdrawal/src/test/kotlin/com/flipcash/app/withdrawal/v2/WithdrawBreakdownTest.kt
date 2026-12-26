package com.flipcash.app.withdrawal.v2

import com.flipcash.app.tokens.Rational
import com.flipcash.app.tokens.fiatMicrosFromUsd
import com.flipcash.libs.currency.math.CurveTestInitializer
import com.flipcash.shared.payments.withdrawal.SellMarket
import com.flipcash.shared.payments.withdrawal.WithdrawalFunding
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalHolding
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.HOUSE_SELL_FEE_BPS
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.usdf
import com.flipcash.shared.payments.withdrawal.WithdrawalLeg
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class WithdrawBreakdownTest {

    init {
        CurveTestInitializer.initialize()
    }

    private val fixture = JSONObject(
        javaClass.classLoader!!.getResourceAsStream("withdraw_v2.json")!!.bufferedReader().use { it.readText() },
    )

    private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

    private fun inputsOf(case: JSONObject): WithdrawalFundingInputs {
        val input = case.getJSONObject("input")
        val rate = Rational.parse(input.getString("fx_rate"))!!
        val feeUsdMicros = input.getLong("withdrawal_fee_usdf_quarks")
        val sources = input.getJSONArray("sources").objects().map {
            val feeBps = if (it.isNull("pool_sell_fee_bps")) HOUSE_SELL_FEE_BPS else it.getInt("pool_sell_fee_bps")
            val market = SellMarket(it.getLong("supply_quarks"), decimals = 10, feeBps)
            WithdrawalHolding.token(it.getString("id"), it.getLong("token_quarks"), market)!!
        }
        return WithdrawalFundingInputs(
            currency = CurrencyCode.tryValueOf(input.getString("currency"))!!,
            minorDigits = input.getInt("minor_digits"),
            flatFeeMicros = fiatMicrosFromUsd(feeUsdMicros, rate)!!,
            balances = listOf(WithdrawalHolding.dollars(input.getLong("dollars_usdf_quarks"))) + sources,
            usdRate = rate,
            flatFeeUsdMicros = feeUsdMicros,
        )
    }

    @Test
    fun `rows are the priced legs for every sendable pricing case`() {
        var checked = 0
        fixture.getJSONArray("pricing_cases").objects().forEach { case ->
            val expected = case.getJSONObject("expected")
            if (expected.getString("status") != "ok") return@forEach
            val name = case.getString("name")
            val plan = inputsOf(case).plan(case.getJSONObject("input").getLong("amount_micros"))
            val rows = WithdrawBreakdown.rows(plan.legs) { it }
            val legs = expected.getJSONArray("legs").objects()
            assertEquals(
                legs.map { it.getString("source") },
                rows.map { if (it.source == WithdrawalFunding.DOLLARS_ID) "dollars" else it.source },
                name,
            )
            assertEquals(legs.map { it.getBoolean("partial") }, rows.map { it.partial }, name)
            // A null figure is one the vectors leave to the app's own rounding.
            legs.zip(rows).forEach { (leg, row) ->
                if (!leg.isNull("sold_micros")) assertEquals(leg.getLong("sold_micros"), row.usedMicros, name)
                if (!leg.isNull("balance_micros")) assertEquals(leg.getLong("balance_micros"), row.balanceMicros, name)
            }
            // Each row rounds to a micro of its own, so away from USD the sum can be a micro a row out.
            val apart = abs(plan.grossMicros!! - WithdrawBreakdown.totalMicros(rows))
            assertTrue(apart <= rows.size, "$name $apart")
            // Dollars first, then ascending by balance, and only the last row can be partial.
            val others = rows.filter { it.source != WithdrawalFunding.DOLLARS_ID }.map { it.balanceMicros }
            assertEquals(others.sorted(), others, name)
            assertTrue(rows.dropLast(1).none { it.partial }, name)
            checked++
        }
        assertEquals(58, checked)
    }

    @Test
    fun `fifty four balances give fifty four rows that all add up`() {
        val balances = listOf(dollars(1_000_000)) +
            (1..54).map { token("tok-%02d".format(it), 2_000_000L + it * 10_000L) }
        val inputs = WithdrawalFundingInputs(CurrencyCode.USD, 2, 250_000, balances, AT_PAR)
        val amount = inputs.ceilingMicros()
        val plan = inputs.plan(amount)
        val rows = WithdrawBreakdown.rows(plan.legs) { it }
        assertEquals(55, rows.size)
        assertEquals(plan.grossMicros, WithdrawBreakdown.totalMicros(rows))
        assertEquals(rows.map { it.source }.distinct().size, rows.size)
    }

    private fun leg(source: String) = WithdrawalLeg(
        source = source,
        conversion = source != WithdrawalFunding.DOLLARS_ID,
        soldMicros = 1_000_000,
        feeMicros = 0,
        deliveredMicros = 1_000_000,
        sellFeeBps = 0,
        balanceMicros = 1_000_000,
        partial = false,
    )

    @Test
    fun `each row carries the image of its currency`() {
        val rows = WithdrawBreakdown.rows(
            legs = listOf(leg(WithdrawalFunding.DOLLARS_ID), leg("coin-a"), leg("coin-b")),
            tokenImageOf = { if (it == "coin-a") "https://img/a.png" else null },
            nameOf = { it },
        )
        assertEquals("https://img/a.png", rows[1].image)
        assertEquals(null, rows[2].image, "a currency with no image keeps the null the icon's fallback reads")
    }

    @Test
    fun `the Dollars row carries the image the token cache holds for Dollars`() {
        val rows = WithdrawBreakdown.rows(
            legs = listOf(leg(WithdrawalFunding.DOLLARS_ID), leg("coin-a")),
            tokenImageOf = { if (it == WithdrawalFunding.DOLLARS_ID) "https://img/dollars.png" else null },
            nameOf = { it },
        )
        // Token.usdf is a constant whose imageUrl is "", so reading it shows the person placeholder.
        assertEquals("https://img/dollars.png", rows[0].image)
    }

    @Test
    fun `the Dollars row carries no image when the cache holds none, so the bundled coin draws`() {
        val rows = WithdrawBreakdown.rows(
            legs = listOf(leg(WithdrawalFunding.DOLLARS_ID)),
            tokenImageOf = { "" },
            nameOf = { it },
        )
        assertEquals(null, rows[0].image)
    }
}
