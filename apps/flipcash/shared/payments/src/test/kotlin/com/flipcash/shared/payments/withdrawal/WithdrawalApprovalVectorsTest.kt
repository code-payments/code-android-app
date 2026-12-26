package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.Rational
import com.flipcash.libs.currency.math.CurveTestInitializer
import com.flipcash.shared.payments.withdrawal.PricingVectors.feeBps
import com.flipcash.shared.payments.withdrawal.PricingVectors.longOrNull
import com.flipcash.shared.payments.withdrawal.PricingVectors.objects
import org.json.JSONObject
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Every `pricing_approvals` case of the shared `withdraw_v2.json` run through [WithdrawalApproval.decide]: what a
 * swipe does on an approved review, from the inputs alone.
 */
@RunWith(RobolectricTestRunner::class)
class WithdrawalApprovalVectorsTest {

    @Before
    fun curve() = CurveTestInitializer.initialize()

    @Test
    fun `every approval is decided as the vectors say`() {
        val cases = PricingVectors.fixture.getJSONArray("pricing_approvals").objects()
        assertEquals(APPROVALS, cases.size)
        for (case in cases) {
            val name = case.getString("name")
            val expected = case.getJSONObject("expected")
            val verdict = WithdrawalApproval.decide(terms(case.getJSONObject("input")), readings(case.getJSONObject("input")))
            fun check(what: String, want: Any?, got: Any?) = assertEquals(want, got, "$name: $what")

            check("decision", expected.getString("decision"), verdict.decision.vector)
            check("route", expected.optString("route").takeIf { !expected.isNull("route") }, verdict.route)
            val rows = expected.getJSONArray("sources").objects()
            check("rows", rows.map { it.getString("source") }, verdict.rows.map { it.source })
            rows.zip(verdict.rows).forEach { (want, got) ->
                val id = "${want.getString("source")}"
                check("$id state", want.getString("state"), got.state.vector)
                check("$id fee bps", want.optIntOrNull("sell_fee_bps"), got.sellFeeBps)
                check("$id holding short", want.getBoolean("holding_short"), got.holdingShort)
                check("$id fee rate higher", want.getBoolean("fee_rate_higher"), got.feeRateHigher)
                check("$id sale below minimum", want.getBoolean("sale_below_minimum"), got.saleBelowMinimum)
                check("$id now sold", want.longOrNull("approved_now_sold_usdf_quarks"), got.nowSoldQuarks)
                check("$id now fee", want.longOrNull("approved_now_fee_usdf_quarks"), got.nowFeeQuarks)
                check("$id now delivers", want.longOrNull("approved_now_delivers_usdf_quarks"), got.nowDeliversQuarks)
                check("$id expected delivered", want.longOrNull("expected_delivered_usdf_quarks"), got.expectedDeliveredQuarks)
                check("$id sell quarks", want.longOrNull("sell_token_quarks"), got.sellTokenQuarks)
                check("$id signed sale", want.longOrNull("signed_sale_usdf_quarks"), got.signedSaleQuarks)
            }
            check("tolerance base", expected.getLong("tolerance_base_usdf_quarks"), verdict.toleranceBaseQuarks)
            check("least net", expected.getLong("least_signed_net_usdf_quarks"), verdict.leastNetQuarks)
            check("held", expected.longOrNull("dollars_held_usdf_quarks"), verdict.dollarsHeldQuarks)
            check("wait target", expected.longOrNull("wait_target_usdf_quarks"), verdict.waitTargetQuarks)
            check("wait slack", expected.longOrNull("wait_slack_usdf_quarks"), verdict.waitSlackQuarks)
            check("now send", expected.longOrNull("now_send_usdf_quarks"), verdict.nowSendQuarks)
            check("now net", expected.longOrNull("now_signed_net_usdf_quarks"), verdict.nowNetQuarks)
            check("now cents", expected.longOrNull("now_usd_cents"), verdict.nowCents)
            check("fee changed", expected.getBoolean("withdrawal_fee_changed"), verdict.withdrawalFeeChanged)
            check("below minimum", expected.getBoolean("send_below_minimum"), verdict.sendBelowMinimum)
            check("estimate too low", expected.getBoolean("estimate_too_low"), verdict.estimateTooLow)
            check("send", expected.longOrNull("send_usdf_quarks"), verdict.sendQuarks)
            check("signed net", expected.longOrNull("signed_net_usdf_quarks"), verdict.signedNetQuarks)
            check("left in Dollars", expected.longOrNull("left_in_dollars_usdf_quarks"), verdict.leftInDollarsQuarks)
        }
    }

    @Test
    fun `the minor unit is read from each vector, not taken as two digits`() {
        val cases = PricingVectors.fixture.getJSONArray("pricing_approvals").objects()
        val digits = cases.map { it.getJSONObject("input").getJSONObject("approved").getInt("minor_digits") }.toSet()
        assertTrue(digits.isNotEmpty())
        // Reading every vector as two digits must break at least one that is not.
        if (digits.any { it != 2 }) {
            val broken = cases.count { case ->
                val input = case.getJSONObject("input")
                val verdict = WithdrawalApproval.decide(terms(input, digits = 2), readings(input))
                verdict.decision.vector != case.getJSONObject("expected").getString("decision") ||
                    verdict.nowSendQuarks != case.getJSONObject("expected").longOrNull("now_send_usdf_quarks")
            }
            assertTrue(broken > 0, "a literal 2 in place of the vector's minor digits changes no approval")
        }
    }

    private fun JSONObject.optIntOrNull(key: String): Int? = if (isNull(key)) null else getInt(key)

    private fun terms(input: JSONObject, digits: Int? = null): WithdrawalApproval.Terms {
        val approved = input.getJSONObject("approved")
        return WithdrawalApproval.Terms(
            amountMicros = approved.getLong("amount_micros"),
            amountUsdfQuarks = approved.getLong("amount_usdf_quarks"),
            sendUsdfQuarks = approved.getLong("send_usdf_quarks"),
            flatFeeUsdfQuarks = approved.getLong("withdrawal_fee_usdf_quarks"),
            signedNetUsdfQuarks = approved.getLong("signed_net_usdf_quarks"),
            signedNetCents = approved.getLong("signed_net_usd_cents"),
            usdRate = assertNotNull(Rational.parse(approved.getString("fx_rate"))),
            minorDigits = digits ?: approved.getInt("minor_digits"),
            legs = approved.getJSONArray("legs").objects().map {
                WithdrawalApproval.Leg(
                    source = it.getString("source"),
                    conversion = it.getBoolean("conversion"),
                    tokenQuarks = it.optLong("token_quarks"),
                    deliveredUsdfQuarks = it.getLong("delivered_usdf_quarks"),
                    sellFeeBps = it.optIntOrNull("sell_fee_bps"),
                )
            },
        )
    }

    private fun readings(input: JSONObject): WithdrawalApproval.Readings {
        val refreshed = input.getJSONObject("refreshed")
        val dollars = if (input.isNull("dollars")) null else input.getJSONObject("dollars")
        return WithdrawalApproval.Readings(
            flatFeeUsdfQuarks = refreshed.getLong("withdrawal_fee_usdf_quarks"),
            finished = input.getJSONArray("completed").objects().associate {
                it.getString("source") to it.getLong("expected_delivered_usdf_quarks")
            },
            sources = refreshed.getJSONArray("sources").objects().associate {
                it.getString("id") to WithdrawalApproval.Source(
                    heldQuarks = it.getLong("token_quarks"),
                    market = SellMarket(it.getLong("supply_quarks"), DECIMALS, it.feeBps()),
                )
            },
            dollars = dollars?.let {
                WithdrawalApproval.DollarsRead(
                    beforeQuarks = it.longOrNull("before_usdf_quarks"),
                    nowQuarks = it.getLong("now_usdf_quarks"),
                    waitEnded = it.getBoolean("wait_ended"),
                )
            },
        )
    }

    private companion object {
        const val APPROVALS = 100
    }
}
