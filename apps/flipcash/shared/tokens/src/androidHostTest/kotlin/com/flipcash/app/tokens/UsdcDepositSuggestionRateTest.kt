package com.flipcash.app.tokens

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.math.ceil

/**
 * The rate the suggestion divides by, and what Android's derivation does and doesn't share with iOS.
 *
 * The rate is the shortest decimal that round-trips the wire double, reduced (`Rational.fromBits`);
 * `rate_conversions` in the shared vectors pins it row by row (`RationalFromBitsTest`). Here a short
 * rate is held to the fractions a plain decimal gives, and the suggestion to the Double estimate.
 */
class UsdcDepositSuggestionRateTest {

    @Test
    fun `short rates reduce to the fractions iOS derives`() {
        // 1.3712 = 13712/10000 = 857/625, and so on: the decimal over a power of ten, gcd-reduced.
        assertEquals("857/625", Rational.fromDouble(1.3712).toString())
        assertEquals("4617/5000", Rational.fromDouble(0.9234).toString())
        assertEquals("184567/10000", Rational.fromDouble(18.4567).toString())
        assertEquals("5801/4", Rational.fromDouble(1450.25).toString())
    }

    @Test
    fun `parse and fromDouble agree on a short rate`() {
        for (text in listOf("1.3712", "0.9234", "18.4567", "1450.25", "1", "155.2", "1.4325")) {
            assertEquals(Rational.parse(text), Rational.fromDouble(text.toDouble()), text)
        }
    }

    @Test
    fun `a rate that is not positive or is too long is rejected`() {
        assertNull(Rational.fromDouble(0.0))
        assertNull(Rational.fromDouble(-1.0))
        assertNull(Rational.fromDouble(Double.NaN))
        assertNull(Rational.fromDouble(Double.POSITIVE_INFINITY))
        assertNull(Rational.parse("0"))
        assertNull(Rational.parse("-1.5"))
        assertNull(Rational.parse("1.5.2"))
        assertNull(Rational.parse("1e3"))
        assertNull(Rational.parse(""))
        // 25 digits in all is one over the limit; 24 is accepted.
        assertNull(Rational.parse("1." + "1".repeat(24)))
        assertNotNull(Rational.parse("1." + "1".repeat(23)))
    }

    @Test
    fun `a rate whose fraction is past signed 128 bits is rejected, as iOS rejects it`() {
        // 1e40 is a 134-bit numerator; 1e-40 a 134-bit denominator. Neither could be read back from a route.
        assertNull(Rational.fromRate(1e40))
        assertNull(Rational.fromRate(1e-40))
        assertNull(Rational.fromRate(Double.MAX_VALUE))
        assertNull(Rational.fromRate(Double.MIN_VALUE))
        // Not a usable rate at all.
        for (value in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertNull(Rational.fromRate(value), "rate $value")
        }
        // 1e30 and 1e-30 are 100-bit parts: they stay, and the route text reads back to the same rate.
        for (value in listOf(1e30, 1e-30, 1.3712, 1450.25)) {
            val rate = assertNotNull(Rational.fromRate(value), "rate $value")
            assertEquals(Rational.fromDouble(value), rate, "rate $value")
            assertEquals(rate, Rational.parseFraction(rate.toString()), "rate $value")
        }
    }

    @Test
    fun `the suggestion never falls under the Double estimate and sits at most a cent over`() {
        val rates = listOf(1.3712, 0.7301234567891234, 157.123456789, 1.0 / 3.0, 1450.25, 18.4567, 0.9234)
        for (value in rates) {
            val rate = assertNotNull(Rational.fromDouble(value), "rate $value")
            // 10 units of the request currency, nothing held: the buffered deposit in USD.
            val suggestion = suggested(
                suggestUsdcDeposit(
                    amountMicros = 10_000_000,
                    minorDigits = 2,
                    isUsd = false,
                    usdRate = rate,
                    selected = null,
                    lastPaid = null,
                    dollarsId = "dollars",
                    balances = emptyList(),
                ),
            )
            // The Double estimate: 10 / rate, plus the 0.1% buffer, ceiled to the cent, in USDC micros.
            val estimate = ceil(10.0 / value * 1.001 * 100.0 - 1e-9) * 10_000.0
            val usdc = suggestion.usdcMicros.toDouble()
            assertTrue(usdc >= estimate - 1.0, "rate $value: suggested $usdc under the estimate $estimate")
            assertTrue(usdc <= estimate + 10_000.0 + 1.0, "rate $value: suggested $usdc more than a cent over $estimate")
            assertEquals(0L, suggestion.usdcMicros % 10_000L, "rate $value: not a whole cent")
        }
    }

    @Test
    fun `a USD request at 1 is exact and takes no rate`() {
        val rate = assertNotNull(Rational.fromDouble(1.0))
        val suggestion = suggested(
            suggestUsdcDeposit(10_000_000, 2, isUsd = true, usdRate = rate, selected = null, lastPaid = null, dollarsId = "dollars", balances = emptyList()),
        )
        assertEquals(10_000_000L, suggestion.usdcMicros)
        assertTrue(suggestion.isExact)
    }

    @Test
    fun `a USD request with a rate other than 1 is unavailable for its rate`() {
        val rate = assertNotNull(Rational.parse("1.5"))
        assertEquals(
            UsdcDepositQuote.Unavailable(UsdcDepositUnavailable.Rate),
            suggestUsdcDeposit(10_000_000, 2, isUsd = true, usdRate = rate, selected = null, lastPaid = null, dollarsId = "dollars", balances = emptyList()),
        )
    }

    @Test
    fun `a missing rate is unavailable for its rate`() {
        assertEquals(
            UsdcDepositQuote.Unavailable(UsdcDepositUnavailable.Rate),
            suggestUsdcDeposit(10_000_000, 2, isUsd = false, usdRate = null, selected = null, lastPaid = null, dollarsId = "dollars", balances = emptyList()),
        )
    }

    @Test
    fun `a negative amount is unavailable for its amount and does not throw`() {
        val rate = assertNotNull(Rational.parse("1"))
        assertEquals(
            UsdcDepositQuote.Unavailable(UsdcDepositUnavailable.Amount),
            suggestUsdcDeposit(-10_000_000, 2, isUsd = true, usdRate = rate, selected = null, lastPaid = null, dollarsId = "dollars", balances = emptyList()),
        )
    }

    private fun suggested(quote: UsdcDepositQuote): UsdcDepositSuggestion =
        (quote as? UsdcDepositQuote.Suggested)?.suggestion ?: error("expected a suggestion, got $quote")
}
