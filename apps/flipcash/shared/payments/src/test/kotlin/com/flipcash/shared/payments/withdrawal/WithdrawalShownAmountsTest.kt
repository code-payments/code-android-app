package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.Rational
import com.flipcash.app.tokens.fiatMicrosFromUsd
import org.junit.Test
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.random.Random
import kotlin.test.assertEquals

/** Amounts on screen are whole USDF quarks at the exact rate, rounded half up once to a minor unit. */
class WithdrawalShownAmountsTest {

    private fun once(usdMicros: Long, fx: String, digits: Int): Long =
        (BigDecimal(usdMicros) * BigDecimal(fx)).movePointLeft(6)
            .setScale(digits, RoundingMode.HALF_UP)
            .movePointRight(6)
            .longValueExact()

    private val rates = listOf("1" to 2, "1.2" to 2, "1.14" to 2, "1.3812345" to 2, "151.37" to 0, "0.30712" to 3)

    private fun amounts() = (0L..30_000L).asSequence() +
        Random(218).let { random -> generateSequence { random.nextLong(0L, 5_000_000_000L) }.take(20_000) }

    @Test
    fun `a shown amount is one half up rounding, in 0, 2 and 3 digit currencies`() {
        for ((fx, digits) in rates) {
            val rate = Rational.parse(fx)!!
            for (usd in amounts()) {
                assertEquals(once(usd, fx, digits), WithdrawalPricing.shownMicros(usd, rate, digits), "$usd at $fx")
            }
        }
    }

    @Test
    fun `rounding to a micro first shows a cent more`() {
        val rate = Rational.parse("1.2")!!
        val viaMicros = BigDecimal(WithdrawalPricing.displayMicros(4_345_833L, rate)).movePointLeft(6)
        assertEquals(BigDecimal("5.215000"), viaMicros)
        assertEquals(BigDecimal("5.22"), viaMicros.setScale(2, RoundingMode.HALF_UP))
        assertEquals(5_210_000L, WithdrawalPricing.shownMicros(4_345_833L, rate, minorDigits = 2))
    }

    /** The flat fee is carried floored to a micro. A half cent is a whole number of micros, so that can't move it. */
    @Test
    fun `the flat fee floored to a micro still rounds to the cents of one rounding`() {
        for ((fx, digits) in rates) {
            val rate = Rational.parse(fx)!!
            for (usd in amounts()) {
                val floored = BigDecimal(fiatMicrosFromUsd(usd, rate)!!).movePointLeft(6).setScale(digits, RoundingMode.HALF_UP)
                assertEquals(once(usd, fx, digits), floored.movePointRight(6).longValueExact(), "$usd at $fx")
            }
        }
    }
}
