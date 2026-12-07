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
import com.getcode.solana.keys.base58
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The Deposit USDC screen's card and the rate it arms the wait with come from one snapshot, and the
 * snapshot is re-read at Copy: the app's rate can move while the screen is open (M6).
 */
class CollectionFundingPlannerRefreshTest {

    private var cadPerUsd = 1.4

    private val tokenCoordinator = mockk<TokenCoordinator> {
        every { cachedTokens() } returns emptyList()
    }
    private val exchange = mockk<Exchange> {
        every { rateFor(CurrencyCode.CAD) } answers { Rate(cadPerUsd, CurrencyCode.CAD) }
    }
    private val planner = CollectionFundingPlanner(tokenCoordinator, exchange)

    /** A payload for paying CAD 14.00 in Dollars, made at the current rate. */
    private fun opened(): DepositUsdcPurpose.Request {
        val amount = Fiat(quarks = 14_000_000L, currencyCode = CurrencyCode.CAD)
        return assertNotNull(planner.depositSuggestion(amount, Mint.usdf))
    }

    @Test
    fun `the payload carries what a re-quote needs`() {
        val request = opened()

        assertEquals(14_000_000L, request.requestMicros)
        assertEquals(Mint.usdf.base58(), request.payingMint)
    }

    @Test
    fun `at the opened rate the refreshed snapshot is the payload it opened with`() {
        val request = opened()

        assertEquals(request, planner.refreshed(request))
    }

    @Test
    fun `a rate that moved while the screen was open gives the card and the armed rate the new snapshot`() {
        val request = opened()
        cadPerUsd = 1.5

        val refreshed = planner.refreshed(request)

        assertEquals("3/2", refreshed.rate)
        assertNotEquals(request.rate, refreshed.rate)
        // The card's figures are the suggestion the new rate makes, not the old one's.
        assertNotEquals(request.usdcMicros, refreshed.usdcMicros)
        val amount = Fiat(quarks = 14_000_000L, currencyCode = CurrencyCode.CAD)
        assertEquals(planner.depositSuggestion(amount, Mint.usdf), refreshed)
    }

    @Test
    fun `a quote that no longer suggests keeps the old figures and the old rate together`() {
        val request = opened()
        // A rate whose fraction is past signed 128 bits makes no quote at all.
        cadPerUsd = 1e40
        assertEquals(request, planner.refreshed(request))

        // A representable rate whose quote is out of range is unavailable, not a suggestion.
        cadPerUsd = 1e-30
        assertEquals(request, planner.refreshed(request))

        // A rate that is not usable at all.
        cadPerUsd = Double.NaN
        assertEquals(request, planner.refreshed(request))
    }

    @Test
    fun `a wallet that now covers the request keeps the old figures and the old rate together`() {
        val request = opened()
        val covering = mockk<TokenCoordinator> {
            every { cachedTokens() } returns listOf(Token.usdf)
            every { currentBalance(Mint.usdf) } returns
                Fiat(quarks = 100_000_000L, currencyCode = CurrencyCode.USD)
        }
        cadPerUsd = 1.5

        assertEquals(request, CollectionFundingPlanner(covering, exchange).refreshed(request))
    }

    @Test
    fun `an absent rate keeps the payload the screen opened with`() {
        val request = opened()
        every { exchange.rateFor(CurrencyCode.CAD) } returns null

        assertEquals(request, planner.refreshed(request))
    }

    @Test
    fun `the held rate is 1 to 1 for USD and the exchange's rate as a fraction otherwise`() {
        assertEquals("1/1", planner.heldRate(CurrencyCode.USD).toString())
        assertEquals("7/5", planner.heldRate(CurrencyCode.CAD).toString())
    }

    @Test
    fun `no held rate when the exchange has none or an unusable one`() {
        every { exchange.rateFor(CurrencyCode.CAD) } returns null
        assertNull(planner.heldRate(CurrencyCode.CAD))

        every { exchange.rateFor(CurrencyCode.CAD) } returns Rate(1e40, CurrencyCode.CAD)
        assertNull(planner.heldRate(CurrencyCode.CAD))

        every { exchange.rateFor(CurrencyCode.CAD) } returns Rate(Double.NaN, CurrencyCode.CAD)
        assertNull(planner.heldRate(CurrencyCode.CAD))
    }

    @Test
    fun `a payload without a re-quote's inputs is kept as it is`() {
        val request = opened().copy(requestMicros = 0L, payingMint = "")
        cadPerUsd = 1.5

        assertEquals(request, planner.refreshed(request))
    }
}
