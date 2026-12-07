package com.flipcash.app.tokens

import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Rate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DepositUsdcPurposeMappingTest {

    private val suggestion = UsdcDepositSuggestion(
        haveMinor = 600,
        addMinor = 400,
        conversionFeesMinor = 4,
        priceBufferMicros = 40_000,
        usdcMicros = 4_090_000,
        sellsCommunityCurrency = true,
        fxBufferApplied = true,
    )

    @Test
    fun `a suggestion survives the route payload`() {
        val rate = requireNotNull(Rational.parse("1.3712"))
        val purpose = suggestion.toPurpose(CurrencyCode.CAD, rate)
        assertEquals(suggestion, purpose.toSuggestion())
        assertEquals("CAD", purpose.currencyCode)
        assertEquals(CurrencyCode.CAD, purpose.currencyOrNull())
        assertEquals(rate, purpose.usdRateOrNull())
    }

    @Test
    fun `the Money payload carries its currency and rate`() {
        val purpose = moneyPurpose(CurrencyCode.USD, requireNotNull(Rational.parse("1")))
        assertEquals("1/1", purpose.rate)
        assertEquals(CurrencyCode.USD, purpose.currencyOrNull())
    }

    @Test
    fun `a wallet rate becomes the Money payload`() {
        val usd = Rate(fx = 1.0, currency = CurrencyCode.USD).toMoneyPurpose()
        assertEquals("USD", usd.currencyCode)
        assertEquals("1/1", usd.rate)

        val cad = Rate(fx = 1.3712, currency = CurrencyCode.CAD).toMoneyPurpose()
        assertEquals("CAD", cad.currencyCode)
        assertEquals(Rational.parse("1.3712"), cad.usdRateOrNull())
    }

    @Test
    fun `an unpriced payload keeps the held currency and rate`() {
        val rate = requireNotNull(Rational.parse("1.3712"))
        val purpose = unpricedPurpose(CurrencyCode.CAD, rate)
        assertEquals("CAD", purpose.currencyCode)
        assertEquals(rate, purpose.usdRateOrNull())
    }

    @Test
    fun `an unpriced payload with no usable rate falls back to USD at 1 to 1`() {
        val rate = requireNotNull(Rational.parse("1.3712"))
        for (purpose in listOf(
            unpricedPurpose(null, null),
            unpricedPurpose(CurrencyCode.CAD, null),
            unpricedPurpose(null, rate),
        )) {
            assertEquals("USD", purpose.currencyCode)
            assertEquals("1/1", purpose.rate)
        }
    }

    @Test
    fun `a rate that is no positive finite number keeps the Money payload's currency at a 1 to 1 placeholder`() {
        // The screen reads the rate again at Copy (M6) and bills USD 1:1 when that read isn't usable
        // either, so the payload keeps the wallet's currency for a later usable rate to price.
        for (fx in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            val purpose = Rate(fx = fx, currency = CurrencyCode.CAD).toMoneyPurpose()
            assertEquals("CAD", purpose.currencyCode, "fx $fx")
            assertEquals("1/1", purpose.rate, "fx $fx")
        }
    }

    @Test
    fun `a rate too large or too small to route keeps the Money payload's currency at a 1 to 1 placeholder`() {
        for (fx in listOf(1e40, 1e-40, Double.MAX_VALUE, Double.MIN_VALUE)) {
            val purpose = Rate(fx = fx, currency = CurrencyCode.CAD).toMoneyPurpose()
            assertEquals("CAD", purpose.currencyCode, "fx $fx")
            assertEquals("1/1", purpose.rate, "fx $fx")
            assertNotNull(purpose.usdRateOrNull(), "fx $fx")
        }
    }

    @Test
    fun `parseFraction reads what toString writes and a plain decimal`() {
        for (text in listOf("1.3712", "0.9234", "18.4567", "1450.25", "1")) {
            val rate = requireNotNull(Rational.parse(text))
            assertEquals(rate, Rational.parseFraction(rate.toString()), text)
            assertEquals(rate, Rational.parseFraction(text), text)
        }
        assertEquals("1/2", Rational.parseFraction("2/4").toString())
    }

    @Test
    fun `parseFraction rejects what is not a positive fraction`() {
        for (text in listOf("", "/", "1/", "/1", "0/1", "1/0", "-1/2", "1/2/3", "a/b", "1.5/2", "1e3/1")) {
            assertNull(Rational.parseFraction(text), text)
        }
        assertNull(Rational.parseFraction("1".repeat(Rational.MAX_FRACTION_DIGITS + 1) + "/1"))
        assertNotNull(Rational.parseFraction("1".repeat(Rational.MAX_FRACTION_DIGITS) + "/1"))
    }

    @Test
    fun `an unknown currency code reads as null`() {
        val purpose = suggestion.toPurpose(CurrencyCode.USD, requireNotNull(Rational.parse("1")))
            .copy(currencyCode = "ZZZ")
        assertNull(purpose.currencyOrNull())
    }
}
