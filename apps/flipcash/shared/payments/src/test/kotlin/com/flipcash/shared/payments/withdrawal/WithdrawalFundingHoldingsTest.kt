package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.core.backup.AccessKeyFunding
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.libs.currency.math.CurveTestInitializer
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** What amount entry prices the cached wallet on. */
@RunWith(RobolectricTestRunner::class)
class WithdrawalFundingHoldingsTest {

    init {
        CurveTestInitializer.initialize()
    }

    private val coin = Mint(List(32) { 7 })
    private val rate = Rate(1.4, CurrencyCode.CAD)

    private fun funding(token: Token, usdMicros: Long, quarks: ULong?, dollarsMicros: Long = 4_000_000L): WithdrawalFunding {
        val tokens = mockk<TokenCoordinator> {
            every { cachedTokens() } returns listOf(Token.usdf, token)
            every { currentBalance(Mint.usdf) } returns Fiat(dollarsMicros, CurrencyCode.USD)
            every { currentBalance(coin) } returns Fiat(usdMicros, CurrencyCode.USD)
            every { currentFundingHoldings() } returns listOfNotNull(
                AccessKeyFunding.Holding(Mint.usdf.base58(), dollarsMicros.toULong()),
                quarks?.let { AccessKeyFunding.Holding(coin.base58(), it) },
            )
        }
        val exchange = mockk<Exchange> { every { rateFor(CurrencyCode.CAD) } returns rate }
        return WithdrawalFunding(tokens, exchange, mockk(), mockk())
    }

    private fun inputs(
        token: Token,
        usdMicros: Long,
        quarks: ULong?,
        availability: WithdrawalAvailability = WithdrawalAvailability.All,
    ): WithdrawalFundingInputs? = funding(token, usdMicros, quarks).inputs(rate, 500_000, availability)

    @Test
    fun `a held token is priced on its quarks, supply and pool fee`() {
        val quarks = 10_000_000_000_000L
        val market = SellMarket(SUPPLY, launchpadToken(coin).decimals, feeBps = 50)

        val inputs = assertNotNull(inputs(launchpadToken(coin, feeBps = 50), 10_000_000, quarks.toULong()))

        assertEquals(
            listOf(WithdrawalHolding.dollars(4_000_000), WithdrawalHolding(coin.base58(), quarks, market)),
            inputs.balances,
        )
        assertEquals(emptyList(), inputs.unpriced)
        val ceiling = 4_000_000 + market.soldUsdMicros(quarks)!!
        assertEquals(WithdrawalPricing.largestAmountMicros(ceiling, inputs.usdRate), inputs.ceilingMicros())
    }

    /** One restored from disk has only a value until the wallet syncs, and is listed with no quarks. */
    @Test
    fun `a balance with a value and no quarks has no inputs yet`() {
        assertNull(inputs(launchpadToken(coin), 10_000_000, 0uL))
        assertNull(inputs(launchpadToken(coin), 10_000_000, null))
    }

    /** Production is paused: the other currency can't be spent, so it can't hold Dollars back either. */
    @Test
    fun `while only Dollars are available an unsynced balance of another currency leaves Dollars priced`() {
        for (quarks in listOf(0uL, null)) {
            val paused = assertNotNull(
                inputs(launchpadToken(coin), 10_000_000, quarks, WithdrawalAvailability.DollarsOnly),
            )
            assertEquals(listOf(WithdrawalHolding.dollars(4_000_000)), paused.balances)
            assertEquals(emptyList(), paused.unpriced)
            assertNull(inputs(launchpadToken(coin), 10_000_000, quarks, WithdrawalAvailability.All), "all still waits")
        }
    }

    @Test
    fun `while only Dollars are available a synced balance of another currency is not read`() {
        val paused = assertNotNull(
            inputs(launchpadToken(coin), 10_000_000, 10_000_000_000_000uL, WithdrawalAvailability.DollarsOnly),
        )
        assertEquals(listOf(WithdrawalHolding.dollars(4_000_000)), paused.balances)
    }

    @Test
    fun `eligible holdings tell nothing held from a balance that has not synced`() {
        val dollarsOnly = WithdrawalAvailability.DollarsOnly
        val all = WithdrawalAvailability.All
        val unsynced = funding(launchpadToken(coin), 10_000_000, null, dollarsMicros = 0L)
        assertEquals(EligibleHoldings.None, unsynced.eligibleHoldings(dollarsOnly), "paused: only Dollars count")
        assertEquals(EligibleHoldings.Unknown, unsynced.eligibleHoldings(all))

        val synced = funding(launchpadToken(coin), 10_000_000, 10_000uL, dollarsMicros = 0L)
        assertEquals(EligibleHoldings.None, synced.eligibleHoldings(dollarsOnly))
        assertEquals(EligibleHoldings.Some, synced.eligibleHoldings(all))

        val empty = funding(launchpadToken(coin), 0, null, dollarsMicros = 0L)
        assertEquals(EligibleHoldings.None, empty.eligibleHoldings(all), "known zero")

        val dollars = funding(launchpadToken(coin), 10_000_000, null)
        assertEquals(EligibleHoldings.Some, dollars.eligibleHoldings(dollarsOnly))
        assertEquals(EligibleHoldings.Some, dollars.eligibleHoldings(all), "Dollars are held whatever else is unsynced")
    }

    @Test
    fun `an empty balance is neither priced nor waited for`() {
        val inputs = assertNotNull(inputs(launchpadToken(coin), 0, 0uL))
        assertEquals(listOf(WithdrawalHolding.dollars(4_000_000)), inputs.balances)
        assertEquals(emptyList(), inputs.unpriced)
    }

    @Test
    fun `a balance with no pool, or more than its supply, is reported unpriced`() {
        val noPool = launchpadToken(coin).copy(launchpadMetadata = null)
        val pastSupply = launchpadToken(coin, supply = 1_000)
        for (token in listOf(noPool, pastSupply)) {
            val inputs = assertNotNull(inputs(token, 10_000_000, 10_000uL))
            assertEquals(listOf(WithdrawalHolding.dollars(4_000_000)), inputs.balances)
            assertEquals(listOf(coin.base58()), inputs.unpriced)
        }
    }
}
