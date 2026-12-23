package com.flipcash.app.withdrawal.v2

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flipcash.app.tokens.Rational
import com.flipcash.shared.payments.withdrawal.ExecutableStatus
import com.flipcash.shared.payments.withdrawal.SellPricing
import com.flipcash.shared.payments.withdrawal.WithdrawalHolding
import com.flipcash.shared.payments.withdrawal.WithdrawalPricing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Prices a withdrawal on the device's own `java.math`. `BigInteger.longValueExact` only exists from API 31, so
 * on API 29 and 30 every one of these threw `NoSuchMethodError`, which no JVM test can see.
 */
@RunWith(AndroidJUnit4::class)
class WithdrawV2PricingDeviceTest {

    private val cad = checkNotNull(Rational.fromRate(1.4))
    private val double = checkNotNull(Rational.fromRate(2.0))
    private val half = checkNotNull(Rational.fromRate(0.5))

    @Test
    fun amounts_convert_half_up() {
        assertEquals(257_143, WithdrawalPricing.usdMicros(360_000, cad))
        assertEquals(360_000, WithdrawalPricing.displayMicros(257_143, cad))
        assertEquals(36, WithdrawalPricing.minorUnits(257_143, cad, 2))
        assertEquals(7_000_000, WithdrawalPricing.largestAmountMicros(5_000_000, cad))
    }

    @Test
    fun a_figure_that_does_not_fit_is_refused() {
        val most = Long.MAX_VALUE / 2
        assertEquals(Long.MAX_VALUE - 1, WithdrawalPricing.displayMicros(most, double))
        assertThrows(ArithmeticException::class.java) { WithdrawalPricing.displayMicros(most + 1, double) }
        assertThrows(ArithmeticException::class.java) { WithdrawalPricing.usdMicros(most + 1, half) }
        assertThrows(ArithmeticException::class.java) { WithdrawalPricing.largestAmountMicros(Long.MAX_VALUE, double) }
        assertThrows(ArithmeticException::class.java) {
            WithdrawalPricing.minorUnits(Long.MAX_VALUE, checkNotNull(Rational.fromRate(20_000.0)), 2)
        }
    }

    @Test
    fun a_review_with_a_sale_is_planned() {
        val token = checkNotNull(WithdrawalHolding.token("token", 10_000_000, OnePercent))
        val plan = WithdrawalPricing.plan(
            amountMicros = 8_000_000,
            minorDigits = 2,
            flatFeeMicros = 250_000,
            flatFeeUsdMicros = 250_000,
            holdings = listOf(WithdrawalHolding.dollars(2_000_000), token),
            usdRate = checkNotNull(Rational.fromRate(1.0)),
        )

        assertEquals(ExecutableStatus.Ok, plan.status)
        assertEquals(11_900_000, plan.plan.ceilingMicros)
        val (dollars, sale) = plan.plan.legs.map { checkNotNull(it.quarks) }
        assertEquals(2_000_000, dollars.deliveredUsdMicros)
        assertEquals(6_060_607L, sale.tokenQuarks)
        assertEquals(6_000_000, sale.deliveredUsdMicros)
        assertEquals(60_607, sale.feeUsdMicros)
    }

    /** One quark sells for one USD micro, less 1%. */
    private object OnePercent : SellPricing {
        override val supplyQuarks = 1_000_000_000L
        override val feeBps = 100
        override fun soldUsdMicros(quarks: Long): Long? = quarks.takeIf { it in 0..supplyQuarks }
        override fun netUsdMicros(quarks: Long): Long? = soldUsdMicros(quarks)?.let { it * 99 / 100 }
    }
}
