package com.flipcash.shared.payments.request

import com.flipcash.app.tokens.CollectionFundingPlan
import com.flipcash.app.tokens.TokenCoordinator
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.usdf
import com.getcode.solana.keys.Mint
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A rate that can't price the request or the wallet makes no plan: not a plan against an empty
 * wallet (which would read as "short by the whole request" and order a top-up), and never a throw.
 * Mirrors iOS `fundingInputs`/`fundingPlan`, which are nil when the rate or any balance can't be
 * restated.
 */
class CollectionFundingPlannerUnusableRateTest {

    private var usdBalanceMicros = 20_000_000L
    private var cadRate: Rate? = Rate(1.4, CurrencyCode.CAD)

    private val tokenCoordinator = mockk<TokenCoordinator> {
        every { cachedTokens() } returns listOf(Token.usdf)
        every { currentBalance(Mint.usdf) } answers { Fiat(quarks = usdBalanceMicros, currencyCode = CurrencyCode.USD) }
    }
    private val exchange = mockk<Exchange> {
        every { rateFor(CurrencyCode.CAD) } answers { cadRate }
    }
    private val planner = CollectionFundingPlanner(tokenCoordinator, exchange)

    private fun cad(micros: Long) = Fiat(quarks = micros, currencyCode = CurrencyCode.CAD)

    private fun topUp() = CollectionFundingPlan(
        payingCurrency = "usdf",
        shortfallMicros = 5_000_000,
        topUpMicros = 5_000_000,
        legs = emptyList(),
    )

    @Test
    fun `a usable rate plans the request`() {
        assertNotNull(planner.plan(cad(14_000_000L), Mint.usdf))
    }

    @Test
    fun `a NaN rate makes no plan and does not throw`() {
        cadRate = Rate(Double.NaN, CurrencyCode.CAD)

        assertNull(planner.plan(cad(14_000_000L), Mint.usdf))
    }

    @Test
    fun `an infinite rate makes no plan and does not throw`() {
        cadRate = Rate(Double.POSITIVE_INFINITY, CurrencyCode.CAD)
        assertNull(planner.plan(cad(14_000_000L), Mint.usdf))

        cadRate = Rate(Double.NEGATIVE_INFINITY, CurrencyCode.CAD)
        assertNull(planner.plan(cad(14_000_000L), Mint.usdf))
    }

    @Test
    fun `a zero rate makes no plan`() {
        cadRate = Rate(0.0, CurrencyCode.CAD)

        assertNull(planner.plan(cad(14_000_000L), Mint.usdf))
    }

    @Test
    fun `a negative rate makes no plan`() {
        cadRate = Rate(-1.4, CurrencyCode.CAD)

        assertNull(planner.plan(cad(14_000_000L), Mint.usdf))
    }

    @Test
    fun `a rate that overflows a balance makes no plan instead of planning an empty wallet`() {
        // 20 USD at 1e18 per dollar is 2e25 micros, past signed 64 bits.
        cadRate = Rate(1e18, CurrencyCode.CAD)

        assertNull(planner.plan(cad(14_000_000L), Mint.usdf))
    }

    @Test
    fun `no rate for the currency makes no plan`() {
        cadRate = null

        assertNull(planner.plan(cad(14_000_000L), Mint.usdf))
    }

    @Test
    fun `the planner given balances and an unusable rate makes no plan and does not throw`() {
        for (fx in listOf(Double.NaN, Double.POSITIVE_INFINITY, 0.0, -1.4)) {
            assertNull(
                planner.plan(cad(14_000_000L), Mint.usdf, emptyList(), Rate(fx, CurrencyCode.CAD)),
                "rate $fx",
            )
        }
    }

    @Test
    fun `an unusable rate has no minimum top-up`() {
        for (fx in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 0.0, -1.4)) {
            assertNull(CollectionFundingPlanner.minTopUpMicros(Rate(fx, CurrencyCode.CAD), minorDigits = 2), "rate $fx")
        }
        assertEquals(5_000_000L, CollectionFundingPlanner.minTopUpMicros(Rate(1.0, CurrencyCode.USD), minorDigits = 2))
    }

    @Test
    fun `an unusable rate orders no top-up and does not throw`() {
        for (fx in listOf(Double.NaN, Double.POSITIVE_INFINITY, 0.0, -1.4)) {
            assertNull(planner.topUpUsdCents(topUp(), Rate(fx, CurrencyCode.CAD)), "rate $fx")
        }
    }

    /**
     * Spec, Inputs and range: every product stays inside signed 128 bits and every result inside signed
     * 64, else there is no suggestion. An empty wallet has no balance to overflow first, so the minimum
     * top-up is where a huge rate shows: `(5e6 * fx).toLong()` wrapped negative and tripped the planner's
     * `require(minTopUpMicros >= 0)`, or wrapped positive and stated a wrong minimum.
     */
    @Test
    fun `a huge finite rate with an empty wallet makes no plan and does not throw`() {
        usdBalanceMicros = 0L
        for (fx in listOf(1e19, 1e30, 1e300, Double.MAX_VALUE)) {
            cadRate = Rate(fx, CurrencyCode.CAD)
            assertNull(planner.plan(cad(14_000_000L), Mint.usdf), "rate $fx")
            assertNull(planner.plan(cad(14_000_000L), Mint.usdf, emptyList(), Rate(fx, CurrencyCode.CAD)), "rate $fx, given balances")
        }
    }

    @Test
    fun `a rate that puts the minimum top-up past 64 bits has no minimum`() {
        for (fx in listOf(1e19, 1e30, 1e300, Double.MAX_VALUE)) {
            assertNull(CollectionFundingPlanner.minTopUpMicros(Rate(fx, CurrencyCode.CAD), minorDigits = 2), "rate $fx")
        }
    }

    @Test
    fun `a tiny finite rate orders no top-up instead of a wrapped one`() {
        for (fx in listOf(1e-30, 1e-300, java.lang.Double.MIN_VALUE)) {
            assertNull(planner.topUpUsdCents(topUp(), Rate(fx, CurrencyCode.CAD)), "rate $fx")
        }
    }

    @Test
    fun `a tiny finite rate with an empty wallet makes no plan or a sound one, and does not throw`() {
        usdBalanceMicros = 0L
        for (fx in listOf(1e-30, 1e-300, java.lang.Double.MIN_VALUE)) {
            cadRate = Rate(fx, CurrencyCode.CAD)
            val plan = planner.plan(cad(14_000_000L), Mint.usdf)
            assertEquals(true, plan == null || plan.topUpMicros >= 0, "rate $fx")
        }
        // Past the fraction's range (1/10^300) there is nothing to price at.
        cadRate = Rate(1e-300, CurrencyCode.CAD)
        assertNull(planner.plan(cad(14_000_000L), Mint.usdf))
    }

    @Test
    fun `a rate inside range still orders the top-up and states the minimum`() {
        assertEquals(500L, planner.topUpUsdCents(topUp(), Rate(1.0, CurrencyCode.USD)))
        assertEquals(6_860_000L, CollectionFundingPlanner.minTopUpMicros(Rate(1.3712, CurrencyCode.CAD), minorDigits = 2))
    }
}
