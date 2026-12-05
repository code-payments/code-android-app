package com.flipcash.shared.payments.request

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
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * What the payment method sheet needs to know about a deposit: one that covers the request, one that
 * is suggested, or "can't be suggested" (M12). The last is not "covered": the payer still owes the
 * request, so the sheet's other ways to pay must stay.
 */
class CollectionFundingPlannerOfferTest {

    private var usdBalanceMicros = 0L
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

    @Test
    fun `a wallet that cannot pay gets a suggestion`() {
        val offer = planner.depositOffer(cad(14_000_000L), Mint.usdf)

        val suggested = assertIs<DepositOffer.Suggested>(offer)
        assertEquals(planner.depositSuggestion(cad(14_000_000L), Mint.usdf), suggested.purpose)
    }

    @Test
    fun `a wallet that already covers the request has nothing to deposit`() {
        usdBalanceMicros = 20_000_000L

        assertEquals(DepositOffer.Covered, planner.depositOffer(cad(14_000_000L), Mint.usdf))
        assertNull(planner.depositSuggestion(cad(14_000_000L), Mint.usdf))
    }

    @Test
    fun `an amount that cannot be suggested for is unavailable, not covered`() {
        val offer = planner.depositOffer(cad(-1L), Mint.usdf)

        assertIs<DepositOffer.Unavailable>(offer)
        assertNull(planner.depositSuggestion(cad(-1L), Mint.usdf))
    }

    @Test
    fun `a request currency with no rate is unavailable, not covered`() {
        cadRate = null

        val offer = planner.depositOffer(cad(14_000_000L), Mint.usdf)

        assertIs<DepositOffer.Unavailable>(offer)
        assertNull(planner.depositSuggestion(cad(14_000_000L), Mint.usdf))
    }

    @Test
    fun `a rate that is not finite is unavailable`() {
        cadRate = Rate(Double.NaN, CurrencyCode.CAD)

        assertNotNull(planner.depositOffer(cad(14_000_000L), Mint.usdf).let { it as? DepositOffer.Unavailable })
    }
}
