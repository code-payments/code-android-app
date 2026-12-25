package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.currency.PreferredCurrencyController
import com.flipcash.app.tokens.Rational
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.fiatMicrosFromUsd
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Rate
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WithdrawalUsdcTest {

    private fun rate(text: String) = Rational.parse(text)!!

    @Test
    fun `CA 300 at 1_40 less CA 0_70 receives 213_79 USDC`() {
        // 299.30 / 1.40 = 213.7857...: rounds to the cent that is shown, not to CA$299.30.
        assertEquals(21_379L, WithdrawalUsdc.cents(299_300_000L, rate("1.40")))
        assertEquals(21_429L, WithdrawalUsdc.cents(300_000_000L, rate("1.40")))
    }

    @Test
    fun `a one to one rate is the identity on whole cents`() {
        val par = rate("1")
        assertEquals(975L, WithdrawalUsdc.cents(9_750_000L, par))
        assertEquals(0L, WithdrawalUsdc.cents(0L, par))
        assertEquals(1L, WithdrawalUsdc.cents(10_000L, par))
    }

    @Test
    fun `sub-cent amounts round half up on the cent boundary`() {
        val par = rate("1")
        assertEquals(0L, WithdrawalUsdc.cents(4_999L, par))
        assertEquals(1L, WithdrawalUsdc.cents(5_000L, par))
        assertEquals(1L, WithdrawalUsdc.cents(14_999L, par))
        assertEquals(2L, WithdrawalUsdc.cents(15_000L, par))
        // A tie that only exists after the rate: 0.0150 / 2 = 0.0075 USD = 0.75 cents -> 1.
        assertEquals(1L, WithdrawalUsdc.cents(15_000L, rate("2")))
        // 1.40 tie: 7 micros-of-a-cent worth, 0.021 CAD / 1.4 = 0.015 USD = 1.5 cents -> 2.
        assertEquals(2L, WithdrawalUsdc.cents(21_000L, rate("1.4")))
        assertEquals(1L, WithdrawalUsdc.cents(20_999L, rate("1.4")))
    }

    @Test
    fun `it matches iOS and rounds to the micro half up before the cent`() {
        // iOS: usdcMicros rounds half up to the micro, displayedCents rounds that half up to the cent.
        // 9_999 micros at rate 2 is 4_999.5 USDC micros: the micro step carries it to 5_000, which the
        // cent step carries to 1. A single division would read 0.49995 cents and give 0.
        assertEquals(1L, WithdrawalUsdc.cents(9_999L, rate("2")))
        assertEquals(0L, WithdrawalUsdc.cents(9_997L, rate("2")))
        for (text in listOf("1.000003", "1.3721", "0.65432", "151.2345", "7.8")) {
            for (micros in listOf(1L, 14_999L, 15_000L, 15_001L, 299_300_000L, 123_456_789L)) {
                val exact = java.math.BigDecimal(micros)
                    .divide(java.math.BigDecimal(text), 30, java.math.RoundingMode.HALF_UP)
                    .setScale(0, java.math.RoundingMode.HALF_UP)
                    .divide(java.math.BigDecimal(10_000), 0, java.math.RoundingMode.HALF_UP)
                    .toLong()
                assertEquals(exact, WithdrawalUsdc.cents(micros, rate(text)), "$micros at $text")
            }
        }
    }

    @Test
    fun `converting a USD balance to fiat and back stays within a cent`() {
        val r = rate("1.40")
        for (usd in listOf(1L, 9_999L, 10_000L, 213_785_700L, 5_000_000L)) {
            val fiat = fiatMicrosFromUsd(usd, r)!!
            val back = WithdrawalUsdc.cents(fiat, r)!!
            val cents = (usd + 5_000L) / 10_000L
            assert(kotlin.math.abs(back - cents) <= 1) { "usd=$usd fiat=$fiat back=$back cents=$cents" }
        }
    }

    @Test
    fun `negative and oversized amounts have no cents`() {
        assertNull(WithdrawalUsdc.cents(-1L, rate("1")))
        assertNull(WithdrawalUsdc.cents(Long.MAX_VALUE, rate("0.0000001")))
        assertEquals(922_337_203_685_478L, WithdrawalUsdc.cents(Long.MAX_VALUE, rate("1")))
    }

    @Test
    fun `micros of cents round trips`() {
        assertEquals(213_790_000L, WithdrawalUsdc.microsOf(21_379L))
    }

    /** Funding whose exchange holds [verified] and nothing else. */
    private fun funding(
        vararg verified: Rate,
        exchange: Exchange = mockk(),
        flags: UserFlagsCoordinator = mockk(),
        chosen: PreferredCurrencyController = mockk(),
    ): WithdrawalFunding {
        val tokens = mockk<TokenCoordinator>()
        every { tokens.cachedTokens() } returns emptyList()
        every { tokens.currentFundingHoldings() } returns emptyList()
        every { tokens.tokenBalances } returns MutableStateFlow(emptyList())
        every { exchange.rateFor(any()) } answers {
            val currency = firstArg<CurrencyCode>()
            verified.firstOrNull { it.currency == currency }
        }
        return WithdrawalFunding(tokens, exchange, flags, chosen)
    }

    @Test
    fun `funding inputs carry the exact rate instead of discarding it`() {
        val cad = Rate(1.4, CurrencyCode.CAD)
        val inputs = assertNotNull(funding(cad).inputs(cad, 500_000L))
        assertEquals(CurrencyCode.CAD, inputs.currency)
        assertEquals(rate("1.4").numerator, inputs.usdRate.numerator)
        assertEquals(rate("1.4").denominator, inputs.usdRate.denominator)
        // The flat fee is CA$0.70 at 1.40: 0.50 USD -> 700_000 micros.
        assertEquals(700_000L, inputs.flatFeeMicros)
        assertEquals(500_000L, inputs.flatFeeUsdMicros)
        assertEquals(21_379L, inputs.usdcCents(299_300_000L))
    }

    @Test
    fun `USD funding is the identity rate`() {
        val inputs = assertNotNull(funding(Rate.oneToOne).inputs(Rate.oneToOne, 250_000L))
        assertEquals(250_000L, inputs.flatFeeMicros)
        assertEquals(975L, inputs.usdcCents(9_750_000L))
    }

    @Test
    fun `a placeholder 1_0 rate is unavailable, and a verified par rate isn't`() {
        val par = Rate(1.0, CurrencyCode.CAD)

        assertNull(funding().inputs(par, 500_000L))
        assertNull(funding(Rate(1.4, CurrencyCode.CAD)).inputs(par, 500_000L))

        val inputs = assertNotNull(funding(par).inputs(par, 500_000L))
        assertEquals(500_000L, inputs.flatFeeMicros)
        assertEquals(CurrencyCode.CAD, inputs.currency)
    }

    @Test
    fun `an unusable rate is unavailable even when the exchange holds it`() {
        for (fx in listOf(0.0, Double.NaN)) {
            val bad = Rate(fx, CurrencyCode.CAD)
            assertNull(funding(bad).inputs(bad, 500_000L))
        }
    }

    @Test
    fun `the USD the exchange falls back to is not funding for someone who chose CAD`() = runTest {
        val cad = Rate(1.4, CurrencyCode.CAD)
        val preferred = MutableStateFlow(Rate.oneToOne)
        val exchange = mockk<Exchange> {
            every { observePreferredRate() } returns preferred
            every { observeRates() } returns MutableStateFlow(emptyMap())
        }
        val flags = mockk<UserFlagsCoordinator> {
            every { withdrawalFee } returns MutableStateFlow(Fiat(500_000L, CurrencyCode.USD))
        }
        val chosen = mockk<PreferredCurrencyController> {
            every { observePreferredCurrency() } returns flowOf("CAD")
        }
        val seen = mutableListOf<WithdrawalFundingInputs?>()
        val collecting = launch { funding(Rate.oneToOne, cad, exchange = exchange, flags = flags, chosen = chosen).observe().toList(seen) }
        runCurrent()
        assertTrue(seen.isNotEmpty())
        assertTrue(seen.all { it == null })

        preferred.value = cad
        runCurrent()

        assertEquals(CurrencyCode.CAD, seen.last()?.currency)
        collecting.cancel()
    }

    @Test
    fun `there is no funding until the fee loads, and a fee of zero is one that has`() = runTest {
        val fee = MutableStateFlow<Fiat?>(null)
        val flags = mockk<UserFlagsCoordinator> { every { withdrawalFee } returns fee }
        val exchange = mockk<Exchange> {
            every { observePreferredRate() } returns MutableStateFlow(Rate.oneToOne)
            every { observeRates() } returns MutableStateFlow(emptyMap())
        }
        val chosen = mockk<PreferredCurrencyController> {
            every { observePreferredCurrency() } returns flowOf("USD")
        }
        val seen = mutableListOf<WithdrawalFundingInputs?>()
        val collecting = launch { funding(Rate.oneToOne, exchange = exchange, flags = flags, chosen = chosen).observe().toList(seen) }
        runCurrent()
        assertTrue(seen.isNotEmpty())
        assertTrue(seen.all { it == null })

        fee.value = Fiat(0L, CurrencyCode.USD)
        runCurrent()

        assertEquals(0L, seen.last()?.flatFeeUsdMicros)
        collecting.cancel()
    }

    @Test
    fun `the amount entered turns into USDF quarks at the exact rate, and nothing is signed without balances`() {
        val cad = Rate(1.3737, CurrencyCode.CAD)
        val inputs = assertNotNull(funding(cad).inputs(cad, 500_000L))
        val plan = inputs.plan(107_650_000L)

        assertEquals(78_365_000L, inputs.signedGrossUsdMicros(107_650_000L))
        assertEquals(0L, inputs.signedNetUsdMicros(plan))
    }
}
