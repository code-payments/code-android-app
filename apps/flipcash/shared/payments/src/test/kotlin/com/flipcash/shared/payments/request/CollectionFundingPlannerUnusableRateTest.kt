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
}
