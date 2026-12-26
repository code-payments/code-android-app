package com.flipcash.shared.payments.withdrawal

import com.flipcash.libs.currency.math.CurveTestInitializer
import com.flipcash.shared.payments.withdrawal.PricingVectors.inputs
import com.flipcash.shared.payments.withdrawal.PricingVectors.objects
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

/**
 * The rows the Breakdown writes and the fees row of the review, in whole minor units, from `pricing_cases` of the
 * shared vectors: `breakdown_minor_units` per row and `conversion_fee_minor_units`. The rows add up to the
 * withdrawal amount and the fees row is the amount less the rounded send, so no screen shows a cent that the
 * amount, the rows and the fees do not agree on.
 */
@RunWith(RobolectricTestRunner::class)
class WithdrawalBreakdownRoundingTest {

    init {
        CurveTestInitializer.initialize()
    }

    @Test
    fun `every breakdown row and the conversion fee are the vector's minor units`() = with(PricingVectors) {
        val cases = fixture.getJSONArray("pricing_cases").objects()
        var checked = 0
        for (case in cases) {
            val expected = case.getJSONObject("expected")
            if (expected.isNull("conversion_fee_minor_units")) continue
            val name = case.getString("name")
            val input = case.getJSONObject("input")
            val inputs = inputs(input)
            val unit = WithdrawalPlanner.minorUnitMicros(input.getInt("minor_digits"))
            val plan = inputs.plan(input.getLong("amount_micros"))

            val rows = expected.getJSONArray("legs").objects().map { it.getLong("breakdown_minor_units") }
            assertEquals(rows, inputs.shownLegs(plan).map { it.soldMicros / unit }, "$name rows")
            assertEquals(
                expected.getLong("conversion_fee_minor_units"),
                inputs.shownConversionFeeMicros(plan) / unit,
                "$name conversion fee",
            )
            checked++
        }
        assertEquals(51, checked, "the cases that pin the rows changed; refresh the count")
    }
}
