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
 * Runs `executable_cases` and `quote_landings` of the shared `test-vectors/withdraw_v2.json`. Both
 * counts are pinned so a refreshed copy cannot silently drop a case.
 */
@RunWith(RobolectricTestRunner::class)
class WithdrawalExecutableVectorsTest {

    private val fixture: JSONObject = JSONObject(
        javaClass.classLoader!!.getResourceAsStream("withdraw_v2.json")!!
            .bufferedReader().use { it.readText() },
    )

    @Test
    fun `every executable case`() {
        val cases = fixture.getJSONArray("executable_cases")
        assertEquals(EXECUTABLE_COUNT, cases.length(), "executable_cases changed; refresh the count")
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val name = case.getString("name")
            val input = case.getJSONObject("input")
            val expected = case.getJSONObject("expected")

            val plan = WithdrawalExecutablePlanner.plan(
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
                refreshedDollarsMicros = input.getLong("refreshed_dollars_micros"),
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
            assertEquals(
                expected.getJSONArray("excluded_sources").strings(),
                plan.excludedSources,
                "$name excluded sources",
            )

            val card = if (expected.isNull("card")) null else expected.getString("card")
            when (card) {
                null -> assertTrue(!plan.isDollarsOnly && !plan.isMixed, "$name has no card")
                "dollars_only" -> assertTrue(plan.isDollarsOnly, "$name dollars_only")
                "mixed" -> assertTrue(plan.isMixed, "$name mixed")
                else -> error("$name: unknown card $card")
            }

            if (expected.isNull("failure")) {
                assertNull(plan.failure, "$name failure")
            } else {
                val failure = expected.getJSONObject("failure")
                when (val actual = plan.failure) {
                    is PreflightFailure.LegBelowMinimum -> {
                        assertEquals("leg_below_minimum", failure.getString("reason"), "$name reason")
                        assertEquals(failure.getString("source"), actual.source, "$name failure source")
                        assertEquals(failure.getLong("sold_micros"), actual.soldMicros, "$name failure sold")
                        assertEquals(failure.getLong("minimum_micros"), actual.minimumMicros, "$name failure minimum")
                    }
                    is PreflightFailure.DollarsInsufficient -> {
                        assertEquals("dollars_insufficient", failure.getString("reason"), "$name reason")
                        assertEquals(failure.getString("source"), actual.source, "$name failure source")
                        assertEquals(failure.getLong("needed_micros"), actual.neededMicros, "$name failure needed")
                        assertEquals(failure.getLong("refreshed_micros"), actual.refreshedMicros, "$name failure refreshed")
                    }
                    null -> error("$name: expected failure ${failure.getString("reason")}, got none")
                }
            }
        }
    }

    @Test
    fun `every quote landing`() {
        val landings = fixture.getJSONArray("quote_landings")
        assertEquals(LANDING_COUNT, landings.length(), "quote_landings changed; refresh the count")
        for (i in 0 until landings.length()) {
            val case = landings.getJSONObject(i)
            val name = case.getString("name")
            val previous = case.getLong("previous_micros")
            val new = case.getLong("new_micros")
            assertEquals(case.getLong("difference_micros"), new - previous, "$name difference")

            val landing = WithdrawalQuoteLanding.landing(previous, new)
            val expectedDrop = case.getString("landing") == "3.5c"
            assertEquals(if (expectedDrop) QuoteLanding.Dropped else QuoteLanding.Updated, landing, "$name landing")
            assertEquals(case.getBoolean("requires_accept"), WithdrawalQuoteLanding.requiresAccept(previous, new), "$name accept")
            // The pill shows exactly when the new amount lands without a prompt.
            assertEquals(case.getBoolean("shows_updated_pill"), landing == QuoteLanding.Updated, "$name pill")
        }
    }

    @Test
    fun `the production entry ceiling leaves out what cannot be sold`() {
        val cases = fixture.getJSONArray("executable_cases")
        var excludedCases = 0
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val input = case.getJSONObject("input")
            val expectedCeiling = case.getJSONObject("expected").getLong("ceiling_micros")
            val balances = input.getJSONArray("balances").objects().map {
                WithdrawalBalance(
                    it.getString("id"),
                    it.getLong("fiat_micros"),
                    if (it.isNull("pool_sell_fee_bps")) null else it.getInt("pool_sell_fee_bps"),
                )
            }
            assertEquals(
                expectedCeiling,
                WithdrawalExecutablePlanner.ceilingMicros(input.getInt("minor_digits"), DOLLARS, balances),
                "${case.getString("name")} entry ceiling",
            )
            if (case.getJSONObject("expected").getJSONArray("excluded_sources").length() > 0) excludedCases++
        }
        assertTrue(excludedCases > 0, "no executable case excludes a balance, so the entry ceiling is not exercised")
    }

    private fun moneyState(value: String) = when (value) {
        "zero" -> WithdrawalMoneyState.Zero
        "at_or_below_fee" -> WithdrawalMoneyState.AtOrBelowFee
        "spendable" -> WithdrawalMoneyState.Spendable
        else -> error("unknown money_state $value")
    }

    private fun status(value: String) = when (value) {
        "over_ceiling" -> ExecutableStatus.OverCeiling
        "below_minimum" -> ExecutableStatus.BelowMinimum
        "preflight_failed" -> ExecutableStatus.PreflightFailed
        "ok" -> ExecutableStatus.Ok
        else -> error("unknown status $value")
    }

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    private fun JSONArray.strings(): List<String> = List(length()) { getString(it) }

    private fun JSONObject.longOrNull(key: String): Long? = if (isNull(key)) null else getLong(key)

    private companion object {
        const val DOLLARS = "dollars"
        const val EXECUTABLE_COUNT = 32
        const val LANDING_COUNT = 14
    }
}
