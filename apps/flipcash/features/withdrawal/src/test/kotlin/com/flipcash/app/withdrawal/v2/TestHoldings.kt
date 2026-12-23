package com.flipcash.app.withdrawal.v2

import com.flipcash.app.tokens.Rational
import com.flipcash.shared.payments.withdrawal.SellPricing
import com.flipcash.shared.payments.withdrawal.WithdrawalHolding
import com.flipcash.shared.payments.withdrawal.WithdrawalPricing

/** A token worth one USD micro every [quarksPerMicro] quarks however many are sold, so a test can state balances in money. */
internal data class LinearPricing(override val feeBps: Int = 100, val quarksPerMicro: Long = 1) : SellPricing {
    override val supplyQuarks: Long get() = 1_000_000_000_000
    override fun soldUsdMicros(quarks: Long): Long? =
        if (quarks in 0..supplyQuarks) (quarks * 2 + quarksPerMicro) / (quarksPerMicro * 2) else null
    override fun netUsdMicros(quarks: Long): Long? =
        if (quarks in 0..supplyQuarks) quarks * (10_000 - feeBps) / (10_000 * quarksPerMicro) else null
}

/** Dollars worth [displayMicros] of the currency at [rate]. */
internal fun dollars(displayMicros: Long, rate: Rational = AT_PAR): WithdrawalHolding =
    WithdrawalHolding.dollars(WithdrawalPricing.usdMicros(displayMicros, rate))

/** A token balance worth [displayMicros] of the currency at [rate], at the 1% house fee unless told otherwise. */
internal fun token(id: String, displayMicros: Long, rate: Rational = AT_PAR, feeBps: Int = 100): WithdrawalHolding =
    WithdrawalHolding.token(id, WithdrawalPricing.usdMicros(displayMicros, rate), LinearPricing(feeBps))!!
