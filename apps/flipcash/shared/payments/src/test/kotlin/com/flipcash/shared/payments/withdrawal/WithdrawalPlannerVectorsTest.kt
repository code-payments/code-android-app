package com.flipcash.shared.payments.withdrawal

import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

/** The constants and `quote_landings` of the shared `test-vectors/withdraw_v2.json`. A failure is a regression or drift from iOS. */
@RunWith(RobolectricTestRunner::class)
class WithdrawalPlannerVectorsTest {

    private val fixture: JSONObject = JSONObject(
        javaClass.classLoader!!.getResourceAsStream("withdraw_v2.json")!!
            .bufferedReader().use { it.readText() },
    )

    @Test
    fun `constants match the fixture`() {
        val constants = fixture.getJSONObject("constants")
        val digits = constants.getInt("minor_digits")
        assertEquals(constants.getLong("minor_unit_micros"), WithdrawalPlanner.minorUnitMicros(digits))
        assertEquals(constants.getLong("dust_floor_micros") * 2, WithdrawalPlanner.minorUnitMicros(digits))
        assertEquals(constants.getInt("house_sell_fee_bps"), com.getcode.opencode.model.financial.HOUSE_SELL_FEE_BPS)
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
            assertEquals(case.getBoolean("requires_accept"), landing == QuoteLanding.Dropped, "$name accept")
            // The pill shows exactly when the new amount lands without a prompt.
            assertEquals(case.getBoolean("shows_updated_pill"), landing == QuoteLanding.Updated, "$name pill")
        }
    }

    private companion object {
        const val LANDING_COUNT = 14
    }
}
