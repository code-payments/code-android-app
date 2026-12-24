package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.Rational
import com.getcode.opencode.model.financial.CurrencyCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame

class WithdrawalSpendableTest {
    private object OneToOne : SellPricing {
        override val supplyQuarks = 1_000_000_000L
        override val feeBps = 0
        override fun soldUsdMicros(quarks: Long): Long = quarks
        override fun netUsdMicros(quarks: Long): Long = quarks
    }

    private val dollars = WithdrawalHolding.dollars(4_000_000)
    private val inputs = WithdrawalFundingInputs(
        currency = CurrencyCode.USD,
        minorDigits = 2,
        flatFeeMicros = 250_000,
        balances = listOf(
            dollars,
            assertNotNull(WithdrawalHolding.token("jeffy", 6_000_000, OneToOne)),
        ),
        usdRate = Rational.parse("1")!!,
        unpriced = listOf("unpriced"),
    )

    @Test
    fun `Dollars only leaves other currencies out of the amount and the card`() {
        val spendable = inputs.spendable(WithdrawalAvailability.DollarsOnly)
        assertEquals(listOf(dollars), spendable.balances)
        assertEquals(emptyList(), spendable.unpriced)
        assertEquals(inputs.flatFeeMicros, spendable.flatFeeMicros)
        assertEquals(inputs.usdRate, spendable.usdRate)
    }

    @Test
    fun `everything stays when mixed withdrawals are on`() {
        assertSame(inputs, inputs.spendable(WithdrawalAvailability.All))
    }
}
