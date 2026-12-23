package com.flipcash.shared.payments.withdrawal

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
import kotlinx.coroutines.flow.map
import javax.inject.Inject

/**
 * Everything [WithdrawalPlanner] needs, in the display currency: the held balances at full
 * precision, the flat withdrawal fee, how many fraction digits the currency's smallest unit has, and
 * the exact [usdRate] (display units per USD) they were valued at, so a display amount can be turned
 * back into the USDC the send pays out. There is no default rate: a missing one is no inputs at all.
 */
data class WithdrawalFundingInputs(
    val currency: CurrencyCode,
    val minorDigits: Int,
    val flatFeeMicros: Long,
    val balances: List<WithdrawalBalance>,
    val usdRate: Rational,
) {
    val dollarsId: String get() = WithdrawalFunding.DOLLARS_ID

    /** [fiatMicros] of the display currency as whole USDC cents at [usdRate], half up. Null past 64 bits. */
    fun usdcCents(fiatMicros: Long): Long? = WithdrawalUsdc.cents(fiatMicros, usdRate)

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
) {
    /** Re-emits when the wallet, the display rate or the fee flag changes. Null when the wallet can't be valued. */
    fun observe(): Flow<WithdrawalFundingInputs?> = combine(
        tokenCoordinator.tokenBalances,
        exchange.observePreferredRate(),
        userFlags.resolvedFlags.map { it.withdrawalFeeAmount.effectiveValue },
    ) { _, rate, fee -> inputs(rate, fee.quarks) }

    /**
     * [flatFeeUsdMicros] is the flat fee in USD micros. Null when [rate] can't value the wallet: an
     * unusable fraction, or the 1:1 placeholder the exchange stands in for a currency it has no rate
     * for. Withdrawing then would price local money as dollars.
     */
    fun inputs(rate: Rate, flatFeeUsdMicros: Long): WithdrawalFundingInputs? {
        if (rate.currency != CurrencyCode.USD && rate.fx == 1.0) return null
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
        )
    }

    companion object {
        val DOLLARS_ID: String = Mint.usdf.base58()
    }
}
