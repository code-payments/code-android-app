package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.Rational
import java.math.BigInteger

/**
 * USDC as the cards show it. What a withdrawal pays out is [centsOfUsd] of the USD micros it signs;
 * [cents] is for display-currency amounts that nothing signs.
 *
 * The planner works in display-currency micros, but the send pays out USDC, so "You receive" has to be
 * converted back through the same exact rate that valued the balances (CA$299.30 at 1.40 CAD per USD
 * is $213.79 USDC, not CA$299.30 labelled USDC).
 *
 * The conversion rounds the way iOS does (`WithdrawEntryFunds.usdcMicros`, then
 * `WithdrawReviewModel.displayedCents`): one exact division half up to the USDC micro, then that micro
 * figure half up to the cent. The two steps can land a cent away from a single division inside the
 * half-micro below a cent boundary, so a figure the send signs must not go through them. The cent is the
 * unit Q45 compares in, so the callout's previous, new and difference are always the figures on screen.
 */
object WithdrawalUsdc {
    /** Micros in one USDC cent. */
    const val CENT_MICROS: Long = 10_000L

    private val CENT = BigInteger.valueOf(CENT_MICROS)
    private val TWO = BigInteger.valueOf(2L)

    /**
     * [fiatMicros] of the display currency as whole USDC cents at [usdRate] (display units per USD),
     * rounded half up in two steps as above. Null for a negative amount or one past signed 64 bits.
     */
    fun cents(fiatMicros: Long, usdRate: Rational): Long? {
        if (fiatMicros < 0L) return null
        val numerator = BigInteger.valueOf(fiatMicros) * usdRate.denominator
        val denominator = usdRate.numerator
        val micros = (numerator * TWO + denominator) / (denominator * TWO)
        val cents = (micros * TWO + CENT) / (CENT * TWO)
        return if (cents.bitLength() <= 63) cents.toLong() else null
    }

    /**
     * [usdMicros] that are signed, as whole USDC cents half up. This is a single rounding: CA$107.65 at
     * 1.3737 less a $0.50 fee signs 77,864,999 micros and shows $77.86. Going through [cents]
     * rounds the amount up to 77,865,000 first and shows $77.87.
     */
    fun centsOfUsd(usdMicros: Long): Long = Math.floorDiv(usdMicros + CENT_MICROS / 2, CENT_MICROS)

    /** [cents] in micros of USDC, the unit [WithdrawalFundingInputs] amounts and the copy's money use. */
    fun microsOf(cents: Long): Long = cents * CENT_MICROS
}
