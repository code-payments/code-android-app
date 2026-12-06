package com.flipcash.shared.payments.request

import com.flipcash.app.core.deposit.DepositUsdcPurpose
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
    fun `an amount that cannot be suggested for opens the screen in USD at 1 to 1`() {
        val offer = assertIs<DepositOffer.Unavailable>(planner.depositOffer(cad(-1L), Mint.usdf))

        assertEquals(DepositUsdcPurpose.Unpriced(currencyCode = "USD", rate = "1/1"), offer.purpose)
    }

    @Test
    fun `a rate too large to hold is unavailable and opens the screen in USD at 1 to 1`() {
        cadRate = Rate(1e40, CurrencyCode.CAD)

        val offer = assertIs<DepositOffer.Unavailable>(planner.depositOffer(cad(14_000_000L), Mint.usdf))

        assertEquals(DepositUsdcPurpose.Unpriced(currencyCode = "USD", rate = "1/1"), offer.purpose)
    }

    @Test
    fun `a representable rate whose quote is out of range opens the screen in USD at 1 to 1`() {
        // 1e-30 holds as a fraction, but 14 CAD at that rate is more USDC than fits 64 bits.
        cadRate = Rate(1e-30, CurrencyCode.CAD)

        val offer = assertIs<DepositOffer.Unavailable>(planner.depositOffer(cad(14_000_000L), Mint.usdf))

        assertEquals(DepositUsdcPurpose.Unpriced(currencyCode = "USD", rate = "1/1"), offer.purpose)
    }

    @Test
    fun `a request currency with no rate is unavailable, not covered, and opens the screen in USD at 1 to 1`() {
        cadRate = null

        val offer = planner.depositOffer(cad(14_000_000L), Mint.usdf)

        val unavailable = assertIs<DepositOffer.Unavailable>(offer)
        assertNull(planner.depositSuggestion(cad(14_000_000L), Mint.usdf))
        assertEquals(DepositUsdcPurpose.Unpriced(currencyCode = "USD", rate = "1/1"), unavailable.purpose)
    }

    @Test
    fun `a rate that is not finite is unavailable and opens the screen in USD at 1 to 1`() {
        cadRate = Rate(Double.NaN, CurrencyCode.CAD)

        val offer = assertNotNull(planner.depositOffer(cad(14_000_000L), Mint.usdf).let { it as? DepositOffer.Unavailable })

        assertEquals(DepositUsdcPurpose.Unpriced(currencyCode = "USD", rate = "1/1"), offer.purpose)
    }
}
