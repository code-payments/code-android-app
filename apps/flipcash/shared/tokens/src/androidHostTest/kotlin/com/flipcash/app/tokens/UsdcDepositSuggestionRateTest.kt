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
 * iOS reads `Decimal(Double).description`; Android reads the shortest round-trip decimal string of the
 * `Double`. For a short rate both give the same reduced fraction; for a long one they can differ,
 * which can move a suggestion by a cent. The four short rates below are asserted equal to iOS's
 * fractions; the long rates are held to the rule's own guarantee instead.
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
    fun `the suggestion never falls under the Double estimate and sits at most a cent over`() {
        val rates = listOf(1.3712, 0.7301234567891234, 157.123456789, 1.0 / 3.0, 1450.25, 18.4567, 0.9234)
        for (value in rates) {
            val rate = assertNotNull(Rational.fromDouble(value), "rate $value")
            // 10 units of the request currency, nothing held: the buffered deposit in USD.
            val suggestion = assertNotNull(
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
        val suggestion = assertNotNull(
            suggestUsdcDeposit(10_000_000, 2, isUsd = true, usdRate = rate, selected = null, lastPaid = null, dollarsId = "dollars", balances = emptyList()),
        )
        assertEquals(10_000_000L, suggestion.usdcMicros)
        assertTrue(suggestion.isExact)
    }

    @Test
    fun `a USD request with a rate other than 1 is refused`() {
        val rate = assertNotNull(Rational.parse("1.5"))
        val thrown = runCatching {
            suggestUsdcDeposit(10_000_000, 2, isUsd = true, usdRate = rate, selected = null, lastPaid = null, dollarsId = "dollars", balances = emptyList())
        }.exceptionOrNull()
        assertTrue(thrown is UsdcDepositSuggestionException.InvalidRate, "threw $thrown")
    }
}
