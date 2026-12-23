package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.currency.PreferredCurrencyController
import com.flipcash.app.tokens.Rational
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.fiatMicrosFromUsd
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.internal.extensions.fractionDigits
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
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
import java.math.RoundingMode
import javax.inject.Inject

/**
 * Everything [WithdrawalPlanner] needs, in the display currency: the held balances at full
 * precision, the flat withdrawal fee, how many fraction digits the currency's smallest unit has, and
 * the exact [usdRate] (display units per USD) they were valued at, so a display amount can be turned
 * back into the USDC the send pays out. [flatFeeUsdMicros] is the fee as it is signed. There is no
 * default rate: a missing one is no inputs at all. [unpriced] are the held balances left out because
 * they couldn't be priced, so a shortfall may be theirs.
 */
data class WithdrawalFundingInputs(
    val currency: CurrencyCode,
    val minorDigits: Int,
    val flatFeeMicros: Long,
    val balances: List<WithdrawalBalance>,
    val usdRate: Rational,
    val flatFeeUsdMicros: Long = usdMicros(flatFeeMicros, usdRate),
    val unpriced: List<String> = emptyList(),
) {
    val dollarsId: String get() = WithdrawalFunding.DOLLARS_ID

    /** [fiatMicros] of the display currency as whole USDC cents at [usdRate], half up. Null past 64 bits. */
    fun usdcCents(fiatMicros: Long): Long? = WithdrawalUsdc.cents(fiatMicros, usdRate)

    /** [usdRate] as the rate the send is signed with. */
    val rate: Rate
        get() = Rate(
            fx = BigDecimal(usdRate.numerator).divide(BigDecimal(usdRate.denominator), MathContext(40)).toDouble(),
            currency = currency,
        )

    /** The USD micros a withdrawal of [amountMicros] debits from Dollars, converted the way the send converts it. */
    fun signedGrossUsdMicros(amountMicros: Long): Long =
        Fiat(amountMicros, currency).convertingToUsdIfNeeded(rate).quarks

    /** The USDC micros a withdrawal of [amountMicros] pays out, as signed: the gross less the flat fee. */
    fun signedNetUsdMicros(amountMicros: Long): Long = signedGrossUsdMicros(amountMicros) - flatFeeUsdMicros

    /** [signedNetUsdMicros] as the cards show it. Q45 compares this figure. */
    fun signedNetCents(amountMicros: Long): Long = WithdrawalUsdc.centsOfUsd(signedNetUsdMicros(amountMicros))

    /** The Dollars held now, 0 with none. */
    val dollarsMicros: Long get() = balances.firstOrNull { it.id == dollarsId }?.fiatMicros ?: 0L

    /**
     * The most that can be entered: Dollars plus the other balances the apps can sell, less their
     * sell fees. Balances the server would refuse to swap are left out ([WithdrawalExecutablePlanner]).
     */
    fun ceilingMicros(): Long = WithdrawalExecutablePlanner.ceilingMicros(minorDigits, dollarsId, balances)

    /**
     * What [amountMicros] comes to over the balances the apps can send. [refreshedDollarsMicros] is
     * the Dollars read at preflight; before a send it is the balance held now.
     */
    fun plan(amountMicros: Long, refreshedDollarsMicros: Long = dollarsMicros): ExecutableWithdrawalPlan =
        WithdrawalExecutablePlanner.plan(
            amountMicros = amountMicros,
            minorDigits = minorDigits,
            flatFeeMicros = flatFeeMicros,
            dollarsId = dollarsId,
            balances = balances,
            refreshedDollarsMicros = refreshedDollarsMicros,
        )

    private companion object {
        /** Half up, for callers that only have the fee in the display currency. */
        fun usdMicros(fiatMicros: Long, usdRate: Rational): Long =
            (BigDecimal(fiatMicros) * BigDecimal(usdRate.denominator))
                .divide(BigDecimal(usdRate.numerator), 0, RoundingMode.HALF_UP)
                .longValueExact()
    }
}

/**
 * Turns the wallet and the `withdrawal_fee_amount` flag into [WithdrawalFundingInputs]. Balances are
 * valued exactly as the collection-funding planner values them (every held token, floored to the
 * micro). Trimming to what the server will swap happens in [WithdrawalFundingInputs.plan] and
 * [WithdrawalFundingInputs.ceilingMicros] through [WithdrawalExecutablePlanner].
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
     * instead ([WithdrawalAuthorizer.review]). [flatFeeUsdMicros] is the flat fee in USD micros. Null when [rate] can't value the wallet: an
     * unusable fraction, or a rate other than the verified one the exchange holds for its currency. That
     * rules out the 1:1 placeholder for a currency with no rate, which would price local money as
     * dollars, and keeps a currency that is verified at par.
     */
    fun inputs(rate: Rate, flatFeeUsdMicros: Long): WithdrawalFundingInputs? {
        if (exchange.rateFor(rate.currency)?.fx != rate.fx) return null
        val usdRate = Rational.fromRate(rate.fx) ?: return null
        val balances = ArrayList<WithdrawalBalance>()
        for (token in tokenCoordinator.cachedTokens()) {
            val usd = tokenCoordinator.currentBalance(token.address)
            if (usd.quarks <= 0L) continue
            val micros = fiatMicrosFromUsd(usd.quarks, usdRate) ?: return null
            balances += WithdrawalBalance(
                id = token.address.base58(),
                fiatMicros = micros,
                poolSellFeeBps = token.launchpadMetadata.sellFeeBpsOrHouseRate,
            )
        }
        val fee = fiatMicrosFromUsd(flatFeeUsdMicros, usdRate) ?: return null
        return WithdrawalFundingInputs(
            currency = rate.currency,
            minorDigits = rate.currency.fractionDigits,
            flatFeeMicros = fee,
            balances = balances,
            usdRate = usdRate,
            flatFeeUsdMicros = flatFeeUsdMicros,
        )
    }

    companion object {
        val DOLLARS_ID: String = Mint.usdf.base58()
    }
}
