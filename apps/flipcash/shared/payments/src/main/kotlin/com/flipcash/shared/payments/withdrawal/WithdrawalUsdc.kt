package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.Rational
import java.math.BigInteger

/**
 * What a display-currency amount comes to in USDC, at the rate the wallet was valued with.
 *
 * The planner works in display-currency micros, but the send pays out USDC, so "You receive" has to be
 * converted back through the same exact rate that valued the balances (CA$299.30 at 1.40 CAD per USD
 * is $213.79 USDC, not CA$299.30 labelled USDC).
 *
 * The conversion is one exact division, rounded once to the cent that is shown, half up: going through
 * USD micros first would round twice and can land a cent away on a sub-cent boundary. The cent is the
 * unit Q45 compares in, so the callout's previous, new and difference are always the figures on screen.
 */
object WithdrawalUsdc {
    /** Micros in one USDC cent. */
    const val CENT_MICROS: Long = 10_000L

    private val CENT = BigInteger.valueOf(CENT_MICROS)
    private val TWO = BigInteger.TWO

    /**
     * [fiatMicros] of the display currency as whole USDC cents at [usdRate] (display units per USD),
     * rounded half up. Null for a negative amount or one past signed 64 bits.
     */
    fun cents(fiatMicros: Long, usdRate: Rational): Long? {
        if (fiatMicros < 0L) return null
        val numerator = BigInteger.valueOf(fiatMicros) * usdRate.denominator
        val denominator = usdRate.numerator * CENT
        val rounded = (numerator * TWO + denominator) / (denominator * TWO)
        return if (rounded.bitLength() <= 63) rounded.toLong() else null
    }

    /** [cents] in micros of USDC, the unit [WithdrawalFundingInputs] amounts and the copy's money use. */
    fun microsOf(cents: Long): Long = cents * CENT_MICROS
}
