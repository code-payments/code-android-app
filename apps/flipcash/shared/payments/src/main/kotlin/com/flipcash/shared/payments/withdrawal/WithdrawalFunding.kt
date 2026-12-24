package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.currency.PreferredCurrencyController
import com.flipcash.app.tokens.Rational
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.fiatMicrosFromUsd
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.internal.extensions.fractionDigits
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.sellFeeBpsOrHouseRate
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import java.math.BigDecimal
import java.math.MathContext
import javax.inject.Inject

/**
 * Everything [WithdrawalPricing] needs: the held [balances] in quarks with what each sells at, the flat
 * withdrawal fee, how many fraction digits the display currency's smallest unit has, and the exact
 * [usdRate] (display units per USD) between that currency and the USDC the send pays out.
 * [flatFeeUsdMicros] is the fee as it is signed. There is no default rate: a missing one is no inputs at
 * all. [unpriced] are the held balances left out because they couldn't be priced, so a shortfall may be
 * theirs.
 */
data class WithdrawalFundingInputs(
    val currency: CurrencyCode,
    val minorDigits: Int,
    val flatFeeMicros: Long,
    val balances: List<WithdrawalHolding>,
    val usdRate: Rational,
    val flatFeeUsdMicros: Long = WithdrawalPricing.usdMicros(flatFeeMicros, usdRate),
    val unpriced: List<String> = emptyList(),
) {
    val dollarsId: String get() = WithdrawalFunding.DOLLARS_ID

    private val ceilingUsdMicros: Long by lazy { WithdrawalPricing.ceilingUsdMicros(balances, minorDigits, usdRate) }

    /**
     * These inputs with only the balances a new withdrawal may draw on, to size an amount and draw a card from.
     * The payment's own checks read every balance and never this.
     */
    fun spendable(availability: WithdrawalAvailability): WithdrawalFundingInputs = when (availability) {
        WithdrawalAvailability.All -> this
        WithdrawalAvailability.DollarsOnly ->
            copy(balances = balances.filter { it.id == dollarsId }, unpriced = emptyList())
    }

    /** [fiatMicros] of the display currency as whole USDC cents at [usdRate], half up. Null past 64 bits. */
    fun usdcCents(fiatMicros: Long): Long? = WithdrawalUsdc.cents(fiatMicros, usdRate)

    /** [usdRate] as the rate the send is signed with. */
    val rate: Rate
        get() = Rate(
            fx = BigDecimal(usdRate.numerator).divide(BigDecimal(usdRate.denominator), MathContext(40)).toDouble(),
            currency = currency,
        )

    /**
     * The USD micros a withdrawal of [amountMicros] debits from Dollars: the amount at [usdRate], rounded
     * half up once.
     */
    fun signedGrossUsdMicros(amountMicros: Long): Long = WithdrawalPricing.usdMicros(amountMicros, usdRate)

    /** The USDC micros a withdrawal of [amountMicros] pays out, as signed: the gross less the flat fee. */
    fun signedNetUsdMicros(amountMicros: Long): Long = signedGrossUsdMicros(amountMicros) - flatFeeUsdMicros

    /** [signedNetUsdMicros] as the cards show it. Q45 compares this figure. */
    fun signedNetCents(amountMicros: Long): Long = WithdrawalUsdc.centsOfUsd(signedNetUsdMicros(amountMicros))

    /**
     * The most that can be entered: Dollars plus what selling each other balance brings in. Balances the
     * server would refuse to swap are left out. [plan] refuses every amount over it.
     */
    fun ceilingMicros(): Long = WithdrawalPricing.largestAmountMicros(ceilingUsdMicros, usdRate)

    /** What [amountMicros] sells and costs over the balances the apps can send, in the quarks it signs. */
    fun plan(amountMicros: Long): ExecutableWithdrawalPlan = WithdrawalPricing.plan(
        amountMicros = amountMicros,
        minorDigits = minorDigits,
        flatFeeMicros = flatFeeMicros,
        flatFeeUsdMicros = flatFeeUsdMicros,
        holdings = balances,
        usdRate = usdRate,
    )

    /**
     * The legs of [plan] as a screen writes them: each figure is its USDF quarks at [usdRate], rounded half up
     * once to a minor unit, which is how [ApprovedSell] compares them. The quarks to sign are unchanged.
     */
    fun shownLegs(plan: ExecutableWithdrawalPlan): List<WithdrawalLeg> = plan.legs.map { leg ->
        val quarks = leg.quarks ?: return@map leg
        leg.copy(
            soldMicros = shown(quarks.soldUsdMicros),
            feeMicros = shown(quarks.feeUsdMicros),
            deliveredMicros = shown(quarks.deliveredUsdMicros),
            balanceMicros = shown(quarks.balanceUsdMicros),
        )
    }

    /** The conversion fee of the whole [plan] as a screen writes it: the legs' fees added up, then rounded once. */
    fun shownConversionFeeMicros(plan: ExecutableWithdrawalPlan): Long =
        shown(plan.legs.sumOf { it.quarks?.feeUsdMicros ?: 0L })

    private fun shown(usdMicros: Long): Long = WithdrawalPricing.shownMicros(usdMicros, usdRate, minorDigits)
}

/**
 * Turns the wallet and the `withdrawal_fee_amount` flag into [WithdrawalFundingInputs]. Every held
 * token is priced on its cached supply and pool fee, the way a review prices it on fresh ones. Trimming to
 * what the server will swap happens in [WithdrawalPricing].
 */
class WithdrawalFunding @Inject constructor(
    private val tokenCoordinator: TokenCoordinator,
    private val exchange: Exchange,
    private val userFlags: UserFlagsCoordinator,
    private val preferredCurrency: PreferredCurrencyController,
) {
    /**
     * Re-emits when the wallet, a rate, the chosen currency or the fee flag changes. Null when the
     * wallet can't be valued in the currency the user chose: the exchange falls back to USD while it has
     * no rate for that currency, and a withdrawal in USD isn't what they asked for. Null too while the
     * fee isn't known.
     */
    fun observe(): Flow<WithdrawalFundingInputs?> = combine(
        tokenCoordinator.tokenBalances,
        exchange.observePreferredRate(),
        exchange.observeRates(),
        chosenCurrency(),
        userFlags.withdrawalFee,
    ) { _, rate, _, chosen, fee -> if (fee != null && rate.currency == chosen) inputs(rate, fee.quarks) else null }

    private fun chosenCurrency(): Flow<CurrencyCode?> = flow { emitAll(preferredCurrency.observePreferredCurrency()) }
        .map<String, CurrencyCode?> { CurrencyCode.tryValueOf(it) ?: CurrencyCode.USD }
        .onStart { emit(null) }
        .distinctUntilChanged()

    /**
     * The wallet as cached, for entering an amount. A review is built from the server's own answer
     * instead ([WithdrawalAuthorizer.review]). [flatFeeUsdMicros] is the flat fee in USD micros. Null when
     * [rate] can't value the wallet: an unusable fraction, or a rate other than the verified one the
     * exchange holds for its currency. That rules out the 1:1 placeholder for a currency with no rate,
     * which would price local money as dollars, and keeps a currency that is verified at par. Null too
     * while a balance has a value but no quarks yet, as one restored from disk does until the wallet syncs:
     * leaving it out would understate what can be entered.
     */
    fun inputs(rate: Rate, flatFeeUsdMicros: Long): WithdrawalFundingInputs? {
        if (exchange.rateFor(rate.currency)?.fx != rate.fx) return null
        val usdRate = Rational.fromRate(rate.fx) ?: return null
        val quarks = tokenCoordinator.currentFundingHoldings().associate { it.mint to it.quarks.toLong() }
        val balances = ArrayList<WithdrawalHolding>()
        val unpriced = ArrayList<String>()
        for (token in tokenCoordinator.cachedTokens()) {
            val usd = tokenCoordinator.currentBalance(token.address)
            if (usd.quarks <= 0L) continue
            val id = token.address.base58()
            if (token.address == Mint.usdf) {
                balances += WithdrawalHolding.dollars(usd.quarks)
                continue
            }
            val held = quarks[id]?.takeIf { it > 0L } ?: return null
            val holding = token.launchpadMetadata?.let { pool ->
                val market = SellMarket(pool.currentCirculatingSupplyQuarks, token.decimals, pool.sellFeeBpsOrHouseRate)
                WithdrawalHolding.token(id, held, market)
            }
            if (holding != null) balances += holding else unpriced += id
        }
        val fee = fiatMicrosFromUsd(flatFeeUsdMicros, usdRate) ?: return null
        return WithdrawalFundingInputs(
            currency = rate.currency,
            minorDigits = rate.currency.fractionDigits,
            flatFeeMicros = fee,
            balances = balances,
            usdRate = usdRate,
            flatFeeUsdMicros = flatFeeUsdMicros,
            unpriced = unpriced,
        )
    }

    companion object {
        val DOLLARS_ID: String = Mint.usdf.base58()
    }
}
