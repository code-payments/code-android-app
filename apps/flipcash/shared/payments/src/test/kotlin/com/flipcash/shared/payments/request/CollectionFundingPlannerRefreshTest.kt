package com.flipcash.shared.payments.request

import com.flipcash.app.core.deposit.DepositUsdcPurpose
import com.flipcash.app.tokens.TokenCoordinator
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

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
    fun `an absent rate keeps the payload the screen opened with`() {
        val request = opened()
        every { exchange.rateFor(CurrencyCode.CAD) } returns null

        assertEquals(request, planner.refreshed(request))
    }

    @Test
    fun `a payload without a re-quote's inputs is kept as it is`() {
        val request = opened().copy(requestMicros = 0L, payingMint = "")
        cadPerUsd = 1.5

        assertEquals(request, planner.refreshed(request))
    }
}
