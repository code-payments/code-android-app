package com.flipcash.shared.payments.withdrawal

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Runs every `cases` entry of the shared `test-vectors/withdraw_v2.json`, a verbatim copy of the
 * orchestrator's. A failure is either a regression or drift from iOS. `executable_cases` and
 * `quote_landings` are read by `WithdrawalExecutableVectorsTest`.
 */
@RunWith(RobolectricTestRunner::class)
class WithdrawalPlannerVectorsTest {

    private val fixture: JSONObject = JSONObject(
        javaClass.classLoader!!.getResourceAsStream("withdraw_v2.json")!!
            .bufferedReader().use { it.readText() },
    )

    private val cases: JSONArray get() = fixture.getJSONArray("cases")

    @Test
    fun `constants match the fixture`() {
        val constants = fixture.getJSONObject("constants")
        val digits = constants.getInt("minor_digits")
        assertEquals(constants.getLong("minor_unit_micros"), WithdrawalPlanner.minorUnitMicros(digits))
        assertEquals(constants.getLong("dust_floor_micros") * 2, WithdrawalPlanner.minorUnitMicros(digits))
        assertEquals(constants.getInt("house_sell_fee_bps"), com.getcode.opencode.model.financial.HOUSE_SELL_FEE_BPS)
    }

    @Test
    fun `every case`() {
        assertEquals(CASE_COUNT, cases.length(), "withdraw_v2.json cases changed; regenerate the copy and the count")
        var ran = 0
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val name = case.getString("name")
            val input = case.getJSONObject("input")
            val expected = case.getJSONObject("expected")

            val plan = WithdrawalPlanner.plan(
                amountMicros = input.getLong("amount_micros"),
                minorDigits = input.getInt("minor_digits"),
                flatFeeMicros = input.getLong("withdrawal_fee_micros"),
                dollarsId = DOLLARS,
                balances = input.getJSONArray("balances").objects().map {
                    WithdrawalBalance(
                        id = it.getString("id"),
                        fiatMicros = it.getLong("fiat_micros"),
                        poolSellFeeBps = if (it.isNull("pool_sell_fee_bps")) null else it.getInt("pool_sell_fee_bps"),
                    )
                },
            )

            assertEquals(expected.getLong("ceiling_micros"), plan.ceilingMicros, "$name ceiling")
            assertEquals(moneyState(expected.getString("money_state")), plan.moneyState, "$name money_state")
            assertEquals(expected.getLong("min_micros"), plan.minMicros, "$name min")
            assertEquals(status(expected.getString("status")), plan.status, "$name status")

            val legs = expected.getJSONArray("legs").objects()
            assertEquals(legs.size, plan.legs.size, "$name leg count")
            legs.forEachIndexed { n, leg ->
                val actual = plan.legs[n]
                assertEquals(leg.getString("source"), actual.source, "$name leg $n source")
                assertEquals(leg.getBoolean("conversion"), actual.conversion, "$name leg $n conversion")
                assertEquals(leg.getLong("sold_micros"), actual.soldMicros, "$name leg $n sold")
                assertEquals(leg.getLong("fee_micros"), actual.feeMicros, "$name leg $n fee")
                assertEquals(leg.getLong("delivered_micros"), actual.deliveredMicros, "$name leg $n delivered")
                assertEquals(leg.getInt("sell_fee_bps"), actual.sellFeeBps, "$name leg $n bps")
                assertEquals(leg.getLong("balance_micros"), actual.balanceMicros, "$name leg $n balance")
                assertEquals(leg.getBoolean("partial"), actual.partial, "$name leg $n partial")
            }

            assertEquals(expected.longOrNull("gross_micros"), plan.grossMicros, "$name gross")
            assertEquals(expected.longOrNull("conversion_fee_micros"), plan.conversionFeeMicros, "$name conversion fee")
            assertEquals(expected.longOrNull("receive_micros"), plan.receiveMicros, "$name receive")
            assertEquals(expected.longOrNull("send_micros"), plan.sendMicros, "$name send")
            assertEquals(expected.longOrNull("min_amount_micros"), plan.minAmountMicros, "$name min_amount")

            val card = if (expected.isNull("card")) null else expected.getString("card")
            when (card) {
                null -> assertTrue(plan.status != WithdrawalStatus.Ok, "$name has no card but is ok")
                "dollars_only" -> assertTrue(plan.isDollarsOnly, "$name dollars_only")
                "mixed" -> assertTrue(plan.status == WithdrawalStatus.Ok && !plan.isDollarsOnly, "$name mixed")
                else -> error("$name: unknown card $card")
            }
            ran++
        }
        println("withdraw_v2: $ran of ${cases.length()} cases ran")
        assertEquals(CASE_COUNT, ran)
    }

    @Test
    fun `an amount at the ceiling uses every live balance whole, and one micro over is refused`() {
        var checked = 0
        for (i in 0 until cases.length()) {
            val input = cases.getJSONObject(i).getJSONObject("input")
            val ceiling = cases.getJSONObject(i).getJSONObject("expected").getLong("ceiling_micros")
            if (ceiling == 0L) continue
            val balances = input.getJSONArray("balances").objects().map {
                WithdrawalBalance(
                    it.getString("id"),
                    it.getLong("fiat_micros"),
                    if (it.isNull("pool_sell_fee_bps")) null else it.getInt("pool_sell_fee_bps"),
                )
            }
            val digits = input.getInt("minor_digits")
            val at = WithdrawalPlanner.plan(ceiling, digits, 0L, DOLLARS, balances)
            assertEquals(WithdrawalStatus.Ok, at.status, "${cases.getJSONObject(i).getString("name")} at ceiling")
            assertTrue(at.legs.none { it.partial }, "${cases.getJSONObject(i).getString("name")} drains whole")
            val over = WithdrawalPlanner.plan(ceiling + 1, digits, 0L, DOLLARS, balances)
            assertEquals(WithdrawalStatus.OverCeiling, over.status)
            checked++
        }
        assertTrue(checked > 0)
    }

    @Test
    fun `the display ceiling floors to a whole minor unit so a typed amount never rounds past it`() {
        assertEquals(1_220_000L, WithdrawalPlanner.displayCeilingMicros(1_222_221L, 2))
        assertEquals(7_310_000L, WithdrawalPlanner.displayCeilingMicros(7_310_000L, 2))
        assertEquals(0L, WithdrawalPlanner.displayCeilingMicros(9_999L, 2))
        // 1.225 rounds to 1.23 at two digits but only 1.22 is fundable.
        assertEquals(1_220_000L, WithdrawalPlanner.displayCeilingMicros(1_225_000L, 2))
    }

    @Test
    fun `an amount that is both over the ceiling and under the minimum reads as over`() {
        val plan = WithdrawalPlanner.plan(
            amountMicros = 100_000L,
            minorDigits = 2,
            flatFeeMicros = 250_000L,
            dollarsId = DOLLARS,
            balances = listOf(WithdrawalBalance(DOLLARS, 50_000L, null)),
        )
        assertEquals(WithdrawalStatus.OverCeiling, plan.status)
        assertNull(plan.receiveMicros)
    }

    private fun moneyState(value: String) = when (value) {
        "zero" -> WithdrawalMoneyState.Zero
        "at_or_below_fee" -> WithdrawalMoneyState.AtOrBelowFee
        "spendable" -> WithdrawalMoneyState.Spendable
        else -> error("unknown money_state $value")
    }

    private fun status(value: String) = when (value) {
        "over_ceiling" -> WithdrawalStatus.OverCeiling
        "below_minimum" -> WithdrawalStatus.BelowMinimum
        "ok" -> WithdrawalStatus.Ok
        else -> error("unknown status $value")
    }

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    private fun JSONObject.longOrNull(key: String): Long? = if (isNull(key)) null else getLong(key)

    private companion object {
        const val DOLLARS = "dollars"
        const val CASE_COUNT = 46
    }
}
