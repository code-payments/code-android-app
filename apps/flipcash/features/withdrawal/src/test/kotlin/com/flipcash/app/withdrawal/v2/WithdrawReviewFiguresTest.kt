package com.flipcash.app.withdrawal.v2

import com.flipcash.app.tokens.Rational
import com.flipcash.app.tokens.fiatMicrosFromUsd
import com.flipcash.libs.currency.math.CurveTestInitializer
import com.flipcash.shared.payments.withdrawal.SellMarket
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalHolding
import com.flipcash.shared.payments.withdrawal.WithdrawalPricing
import com.getcode.opencode.model.financial.CurrencyCode
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

/**
 * What Review and the breakdown write for a sale, against the cents its approval compares. Both are the USDF
 * quarks at the exact rate, rounded half up once. Rounding CA$5.2149996 to a micro first makes it 5.215, which
 * ICU, the formatter on a device, writes as CA$5.22. The JVM's writes CA$5.21, so these tests also hold the
 * micros to whole cents.
 */
@RunWith(RobolectricTestRunner::class)
class WithdrawReviewFiguresTest {

    init {
        CurveTestInitializer.initialize()
    }

    private val rate = Rational.parse("1.2")!!

    /** The review of everything [balances] can send, in CAD at 1.2. */
    private fun reviewOf(balances: List<WithdrawalHolding>, flatFeeUsdMicros: Long = 500_000L, check: (ReviewState) -> Unit) =
        runTest {
            val inputs = WithdrawalFundingInputs(
                currency = CurrencyCode.CAD,
                minorDigits = 2,
                flatFeeMicros = fiatMicrosFromUsd(flatFeeUsdMicros, rate)!!,
                balances = balances,
                usdRate = rate,
                flatFeeUsdMicros = flatFeeUsdMicros,
            )
            val model = WithdrawReviewModel(backgroundScope, "ADDRESS", inputs.ceilingMicros(), inputs, emptyFlow())
            assertEquals(ReviewPhase.Ready, model.state.value.phase)
            check(model.state.value)
        }

    private fun cad(micros: Long) = WithdrawReviewCopy.money(micros, CurrencyCode.CAD)

    private fun approvalCents(usdMicros: Long) = WithdrawalPricing.minorUnits(usdMicros, rate, minorDigits = 2)

    @Test
    fun `a real sale worth 5_2149996 reads 5_21 in the breakdown, before and after the reserve moves`() {
        // Supply to what the sale is worth and its fee, in USDF quarks.
        val sales = mapOf(
            500_000_000_000_000L to (4_345_832L to 43_459L),
            500_002_182_684_788L to (4_345_833L to 43_459L),
            500_003_055_759_122L to (4_345_833L to 43_458L),
        )
        for ((supply, expected) in sales) {
            val token = WithdrawalHolding.token("tok-a", 4_160_295_888_778L, SellMarket(supply, decimals = 10, feeBps = 100))!!
            reviewOf(listOf(WithdrawalHolding.dollars(4_000_000L), token)) { state ->
                val leg = state.legs.last()
                assertEquals(4_160_295_888_778L, leg.quarks!!.tokenQuarks)
                assertEquals(expected, leg.quarks!!.soldUsdMicros to leg.quarks!!.feeUsdMicros, "$supply")

                val row = WithdrawBreakdown.rows(state.legs) { it }.last()
                assertEquals(5_210_000L to 5_210_000L, row.usedMicros to row.balanceMicros, "$supply")
                assertEquals("CA\$5.21", cad(row.usedMicros), "$supply")
                assertEquals("CA\$5.21", cad(row.balanceMicros), "$supply")
                assertEquals(521L, approvalCents(expected.first), "$supply")
                assertEquals(50_000L to 50_000L, leg.feeMicros to state.conversionFeeMicros, "$supply")
                assertEquals("CA\$0.05", cad(leg.feeMicros), "$supply")
                assertEquals("CA\$0.05", cad(state.conversionFeeMicros), "$supply")
                assertEquals(5L, approvalCents(expected.second), "$supply")
            }
        }
    }

    @Test
    fun `the conversion fee over two sales is rounded once, from their sum`() {
        // Fees of 20,000 and 25,833 quarks: CA$0.024 and CA$0.0309996, which add up to CA$0.0549996.
        val balances = listOf(
            WithdrawalHolding.token("tok-a", 2_000_000L, LinearPricing())!!,
            WithdrawalHolding.token("tok-b", 2_583_300L, LinearPricing())!!,
        )
        reviewOf(balances) { state ->
            assertEquals(listOf(20_000L, 25_833L), state.legs.map { it.quarks!!.feeUsdMicros })
            assertEquals("CA\$0.05", cad(state.conversionFeeMicros))
            assertEquals(5L, approvalCents(45_833L))
        }
    }

    @Test
    fun `Dollars used and the flat fee read the cents they round to once`() {
        reviewOf(listOf(WithdrawalHolding.dollars(9_345_833L)), flatFeeUsdMicros = 4_345_833L) { state ->
            val row = WithdrawBreakdown.rows(state.legs) { it }.single()
            assertEquals(11_210_000L to 11_210_000L, row.usedMicros to row.balanceMicros)
            assertEquals("CA\$11.21", cad(row.usedMicros)) // 11.2149996
            assertEquals("CA\$5.21", cad(state.flatFeeMicros)) // 5.2149996
        }
    }

    @Test
    fun `an exact half cent is written up, whichever side its Double falls`() {
        // As Doubles, 0.285 and 5.215 are just under the half and 0.055 is just over it.
        assertEquals("CA\$0.29", cad(285_000L)) // the $0.25 flat fee at 1.14
        assertEquals("CA\$5.22", cad(5_215_000L))
        assertEquals("CA\$5.21", cad(5_214_999L))
        assertEquals("CA\$0.06", cad(55_000L))
        assertEquals("\$5.23", WithdrawReviewCopy.money(5_225_000L, CurrencyCode.USD))
    }
}
