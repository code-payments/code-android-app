package com.flipcash.app.withdrawal.v2

import com.flipcash.app.core.backup.AccessKeyFunding
import com.flipcash.app.currency.PreferredCurrencyController
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.libs.currency.math.CurveTestInitializer
import com.flipcash.shared.payments.withdrawal.SellMarket
import com.flipcash.shared.payments.withdrawal.WithdrawalFunding
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.HolderMetrics
import com.getcode.opencode.model.financial.LaunchpadMetadata
import com.getcode.opencode.model.financial.MintMetadata
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenWithBalance
import com.getcode.opencode.model.financial.VmMetadata
import com.getcode.opencode.model.financial.usdf
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.yield

/**
 * The app's own [WithdrawalFunding] over a wallet, a fee flag, an exchange and a currency preference that a test
 * moves by hand, so `observe` is the production one: it combines them, leads with the not-loaded-yet null of
 * `chosenCurrency`, and reads the wallet the way it does after every change. Only the sources are faked.
 *
 * A [tick] stands for the token cache changing: it sets what the wallet holds now and emits once, as
 * `TokenCoordinator.tokenBalances` does when a balance is applied.
 */
internal class RealFundingWallet(
    val currency: CurrencyCode = CurrencyCode.USD,
    fx: Double = 1.0,
) {
    init {
        CurveTestInitializer.initialize()
    }

    private var rate = Rate(fx, currency)
    private val coin = Mint(List(32) { 7 })
    private val coinToken = launchpadToken(coin)
    private var dollarsQuarks = 4_000_000L
    private var coinQuarks: Long? = null
    private val balances = MutableSharedFlow<List<TokenWithBalance>>(replay = 1, extraBufferCapacity = 64)
    private val fee = MutableStateFlow<Fiat?>(Fiat(250_000L, CurrencyCode.USD))
    private val preferred = MutableStateFlow(currency.name)
    private val rates = MutableStateFlow(mapOf(currency to rate))
    private val preferredRateFlow = MutableStateFlow(rate)

    private val tokens = mockk<TokenCoordinator> {
        every { tokenBalances } returns balances
        every { cachedTokens() } answers { listOfNotNull(Token.usdf, coinToken.takeIf { coinQuarks != null }) }
        every { currentBalance(Mint.usdf) } answers { Fiat(dollarsQuarks, CurrencyCode.USD) }
        every { currentBalance(coin) } answers { Fiat(if (coinQuarks != null) 10_000_000L else 0L, CurrencyCode.USD) }
        every { currentFundingHoldings() } answers {
            listOfNotNull(
                AccessKeyFunding.Holding(Mint.usdf.base58(), dollarsQuarks.toULong()),
                coinQuarks?.let { AccessKeyFunding.Holding(coin.base58(), it.toULong()) },
            )
        }
    }
    private val exchange = mockk<Exchange> {
        every { observePreferredRate() } returns preferredRateFlow
        every { observeRates() } returns rates
        every { rateFor(any()) } answers { rate.takeIf { it.currency == firstArg() } }
    }
    private val flags = mockk<UserFlagsCoordinator> { every { withdrawalFee } returns fee }

    /** The preference store answers on a later turn, as a disk read does: `chosenCurrency` leads with null until it does. */
    private val preference = mockk<PreferredCurrencyController> {
        every { observePreferredCurrency() } returns flow { yield(); emitAll(preferred) }
    }

    val funding = WithdrawalFunding(tokens, exchange, flags, preference)

    init {
        balances.tryEmit(emptyList())
    }

    /** The wallet holds [dollarsMicros] of Dollars (and the coin, when [withCoin]) and the cache changed. */
    fun tick(dollarsMicros: Long, withCoin: Boolean = coinQuarks != null, feeMicros: Long? = null) {
        dollarsQuarks = dollarsMicros
        coinQuarks = if (withCoin) coinQuarks ?: quarksWorth(10_000_000L) else null
        if (feeMicros != null) fee.value = Fiat(feeMicros, CurrencyCode.USD)
        check(balances.tryEmit(emptyList()))
    }

    /** The fee flag is gone, so no inputs can be built: the live flow says null. */
    fun loseFee() {
        fee.value = null
    }

    fun setFee(feeMicros: Long) {
        fee.value = Fiat(feeMicros, CurrencyCode.USD)
    }

    private fun quarksWorth(usdMicros: Long): Long {
        val market = SellMarket(SUPPLY, DECIMALS, feeBps = 100)
        var low = 1L
        var high = SUPPLY
        while (low < high) {
            val mid = (low + high) / 2
            if (market.soldUsdMicros(mid)!! < usdMicros) low = mid + 1 else high = mid
        }
        return low
    }

    private companion object {
        const val SUPPLY = 50_000_500_000_000_000L
        const val DECIMALS = 10
        val key = PublicKey.fromBase58("11111111111111111111111111111111")

        fun launchpadToken(mint: Mint): Token = MintMetadata(
            address = mint,
            decimals = DECIMALS,
            name = "TestCoin",
            symbol = "TEST",
            createdAt = null,
            description = "",
            imageUrl = "",
            vmMetadata = VmMetadata(vm = key, authority = key, lockDurationInDays = 21),
            launchpadMetadata = LaunchpadMetadata(
                currencyConfig = key,
                liquidityPool = key,
                seed = key,
                authority = key,
                mintVault = key,
                coreMintVault = key,
                currentCirculatingSupplyQuarks = SUPPLY,
                sellFeeBps = 100,
                price = Fiat(fiat = 0.01),
                marketCap = Fiat(fiat = 10000.0),
            ),
            billCustomizations = null,
            socialLinks = emptyList(),
            holderMetrics = HolderMetrics.None,
        )
    }
}
