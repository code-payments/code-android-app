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

/**
 * A funder over a fixed wallet and no server, for reading the plan lines the sheet logs: $10.87
 * of Dollars, C1 under a cent, and C2 to C4 over.
 */
internal class PlanLogFixture {
    val community = (1..4).map { token(40 + it, "C$it") }
    val tokens = listOf(Token.usdf) + community
    val held = mapOf(
        Token.usdf.address to 10_870_000L,
        community[0].address to 5_000L,
        community[1].address to 20_000L,
        community[2].address to 1_200_000L,
        community[3].address to 6_000_000L,
    )

    private val tokenCoordinator = mockk<TokenCoordinator>(relaxed = true) {
        every { cachedTokens() } returns this@PlanLogFixture.tokens
        every { currentBalance(any()) } answers { Fiat(this@PlanLogFixture.held[firstArg()] ?: 0L, CurrencyCode.USD) }
    }
    private val exchange = mockk<Exchange> {
        every { rateFor(CurrencyCode.USD) } returns Rate(1.0, CurrencyCode.USD)
    }
    val funder = CollectionFunder(
        mockk(), mockk(), tokenCoordinator, mockk(), exchange,
        CollectionFundingPlanner(tokenCoordinator, exchange), InMemoryCollectionFundingStore(),
    )

    /** Every line the funder logged, in order. */
    val logged = mutableListOf<String>()

    init {
        funder.log = { message, _ -> logged += message }
    }

    /** $15.00 in Dollars: payable, leaving C1 out. */
    fun planPayable() = funder.plan(Fiat("15.00", CurrencyCode.USD), Mint.usdf)

    private fun token(seed: Int, symbol: String) = mockk<Token>(relaxed = true) {
        every { this@mockk.address } returns Mint(List(32) { seed.toByte() })
        every { this@mockk.symbol } returns symbol
        every { launchpadMetadata } returns null
    }
}
