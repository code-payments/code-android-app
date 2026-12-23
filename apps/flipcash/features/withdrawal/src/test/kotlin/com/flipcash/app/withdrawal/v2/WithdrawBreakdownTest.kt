package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.payments.withdrawal.WithdrawalBalance
import com.flipcash.shared.payments.withdrawal.WithdrawalFunding
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.getcode.opencode.model.financial.CurrencyCode
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class WithdrawBreakdownTest {

    private val fixture = JSONObject(
        javaClass.classLoader!!.getResourceAsStream("withdraw_v2.json")!!.bufferedReader().use { it.readText() },
    )

    private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

    private fun inputsOf(case: JSONObject): WithdrawalFundingInputs {
        val input = case.getJSONObject("input")
        return WithdrawalFundingInputs(
            currency = CurrencyCode.tryValueOf(input.getString("currency"))!!,
            minorDigits = input.getInt("minor_digits"),
            flatFeeMicros = input.getLong("withdrawal_fee_micros"),
            balances = input.getJSONArray("balances").objects().map {
                WithdrawalBalance(
                    id = it.getString("id").let { id -> if (id == "dollars") WithdrawalFunding.DOLLARS_ID else id },
                    fiatMicros = it.getLong("fiat_micros"),
                    poolSellFeeBps = if (it.isNull("pool_sell_fee_bps")) null else it.getInt("pool_sell_fee_bps"),
                )
            },
        usdRate = AT_PAR,
        )
    }

    @Test
    fun `rows add up to amount plus conversion fees for every sendable fixture case`() {
        var checked = 0
        fixture.getJSONArray("executable_cases").objects().forEach { case ->
            val expected = case.getJSONObject("expected")
            if (expected.getString("status") != "ok") return@forEach
            val input = case.getJSONObject("input")
            val amount = input.getLong("amount_micros")
            val plan = inputsOf(case).plan(amount)
            val rows = WithdrawBreakdown.rows(plan.legs) { it }
            val name = case.getString("name")
            assertEquals(expected.getLong("gross_micros"), WithdrawBreakdown.totalMicros(rows), name)
            assertEquals(amount + expected.getLong("conversion_fee_micros"), WithdrawBreakdown.totalMicros(rows), name)
            // Dollars first, then ascending by balance, and only the last row can be partial.
            val others = rows.filter { it.source != WithdrawalFunding.DOLLARS_ID }.map { it.balanceMicros }
            assertEquals(others.sorted(), others, name)
            assertTrue(rows.dropLast(1).none { it.partial }, name)
            rows.forEach { assertEquals(it.usedMicros < it.balanceMicros, it.partial, name) }
            checked++
        }
        assertEquals(17, checked)
    }

    @Test
    fun `fifty four balances give fifty four rows that all add up`() {
        val balances = listOf(WithdrawalBalance(WithdrawalFunding.DOLLARS_ID, 1_000_000, null)) +
            (1..54).map { WithdrawalBalance("tok-%02d".format(it), 2_000_000L + it * 10_000L, null) }
        val inputs = WithdrawalFundingInputs(CurrencyCode.USD, 2, 250_000, balances, AT_PAR)
        val amount = inputs.ceilingMicros()
        val plan = inputs.plan(amount)
        val rows = WithdrawBreakdown.rows(plan.legs) { it }
        assertEquals(55, rows.size)
        assertEquals(plan.grossMicros, WithdrawBreakdown.totalMicros(rows))
        assertEquals(rows.map { it.source }.distinct().size, rows.size)
    }
}
