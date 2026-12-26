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

    private fun heldInDollars(dollarsMicros: Long, otherMicros: Long = 6_000_000) = inputs.copy(
        balances = listOfNotNull(
            dollarsMicros.takeIf { it > 0 }?.let(WithdrawalHolding::dollars),
            WithdrawalHolding.token("jeffy", otherMicros, OneToOne),
        ),
    )

    @Test
    fun `paused planning counts only Dollars before it decides there is nothing to withdraw`() {
        val noDollars = heldInDollars(dollarsMicros = 0)
        assertEquals(WithdrawalMoneyState.Spendable, noDollars.moneyState(WithdrawalAvailability.All))
        assertEquals(WithdrawalMoneyState.Zero, noDollars.moneyState(WithdrawalAvailability.DollarsOnly))
    }

    @Test
    fun `paused planning compares only Dollars with the fee`() {
        // The fee is $0.25. Dollars at the fee does not clear it, a cent over does; the $6 in jeffy decides neither.
        val atFee = heldInDollars(dollarsMicros = 250_000)
        assertEquals(WithdrawalMoneyState.AtOrBelowFee, atFee.moneyState(WithdrawalAvailability.DollarsOnly))
        assertEquals(WithdrawalMoneyState.Spendable, atFee.moneyState(WithdrawalAvailability.All))
        assertEquals(
            WithdrawalMoneyState.Spendable,
            heldInDollars(dollarsMicros = 260_000).moneyState(WithdrawalAvailability.DollarsOnly),
        )
    }

    @Test
    fun `paused planning refuses an amount only another currency could fund`() {
        val held = heldInDollars(dollarsMicros = 4_000_000)
        assertEquals(ExecutableStatus.Ok, held.plan(5_000_000).status)
        assertEquals(
            ExecutableStatus.OverCeiling,
            held.spendable(WithdrawalAvailability.DollarsOnly).plan(5_000_000).status,
        )
        assertEquals(
            ExecutableStatus.Ok,
            held.spendable(WithdrawalAvailability.DollarsOnly).plan(4_000_000).status,
        )
    }
}
