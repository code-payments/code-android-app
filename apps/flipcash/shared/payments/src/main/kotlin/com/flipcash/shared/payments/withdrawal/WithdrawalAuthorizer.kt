package com.flipcash.shared.payments.withdrawal

import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import java.util.UUID
import javax.inject.Inject

/**
 * Turns a review into the exact quantities a swipe on it signs. Build the card from [review], then call
 * [authorize] with those inputs when the card is shown and whenever it changes, and enable the swipe with
 * the result: [WithdrawalExecutor] then signs these figures or stops.
 */
class WithdrawalAuthorizer @Inject constructor(
    private val transport: WithdrawalTransport,
) {
    /**
     * The balances and fee to build [owner]'s card from in [currency]: the server's own account list,
     * priced as the sells themselves are. Reads only.
     */
    suspend fun review(owner: AccountCluster, currency: CurrencyCode): Result<WithdrawalFundingInputs> {
        val account = owner.withdrawalAccount
        if (transport.activeAccount() != account) return Result.failure(WithdrawalError.AccountChanged())
        val rate = transport.rate(currency) ?: return Result.failure(WithdrawalError.NoRate())
        val fee = transport.feeUsdMicros() ?: return Result.failure(WithdrawalError.FeeUnavailable())
        val holdings = transport.holdings(owner).getOrElse { return Result.failure(it) }
        val inputs = transport.valued(holdings, rate, fee) ?: return Result.failure(WithdrawalError.NoRate())
        if (transport.activeAccount() != account) return Result.failure(WithdrawalError.AccountChanged())
        return Result.success(inputs)
    }

    /**
     * The withdrawal of [amountMicros] that [reviewed] describes, for [owner] to sign. Fails with
     * [WithdrawalError.ReviewOutdated] when the rate, fee or legs on the card aren't the current ones,
     * and with another [WithdrawalError] or a pricing error when the balances can't fund it. Reads only.
     */
    suspend fun authorize(
        owner: AccountCluster,
        reviewed: WithdrawalFundingInputs,
        amountMicros: Long,
        destination: PublicKey,
        destinationOwner: PublicKey,
    ): Result<WithdrawalAuthorization> {
        val account = owner.withdrawalAccount
        if (transport.activeAccount() != account) return Result.failure(WithdrawalError.AccountChanged())
        val rate = transport.rate(reviewed.currency) ?: return Result.failure(WithdrawalError.NoRate())
        if (rate.fx != reviewed.rate.fx) return outdated("rate")
        val fee = transport.feeUsdMicros() ?: return Result.failure(WithdrawalError.FeeUnavailable())
        if (fee != reviewed.flatFeeUsdMicros) return outdated("fee")
        val holdings = transport.holdings(owner).getOrElse { return Result.failure(it) }
        val current = transport.valued(holdings, rate, fee) ?: return Result.failure(WithdrawalError.NoRate())
        val plan = current.plan(amountMicros)
        val gross = current.signedGrossUsdMicros(amountMicros)
        if (plan.status != ExecutableStatus.Ok || gross <= fee) {
            // A balance that couldn't be priced may be the one that would have covered it.
            if (current.unpriced.isNotEmpty()) return Result.failure(WithdrawalError.BalancesUnavailable())
            return Result.failure(WithdrawalError.Unplannable(plan.status, plan.failure))
        }
        if (plan.legs != reviewed.plan(amountMicros).legs) return outdated("funding")

        val dollars = if (plan.legs.any { !it.conversion }) minOf(holdings.dollarsUsdMicros, gross) else 0L
        val minimum = WithdrawalMinimumTransfer.minimumMicros(current.minorDigits)
        var remaining = gross - dollars
        val sells = plan.legs.filter { it.conversion }.map { leg ->
            // A leg the card shows is never dropped, even when the Dollars turn out to be enough.
            if (remaining <= 0L) return outdated("funding")
            val from = Mint(leg.source)
            val held = holdings.heldQuarks(from)
            val whole = transport.priceSell(from, held, rate).getOrElse { return Result.failure(it) }
            val row = current.balances.first { it.id == leg.source }
            // The reserve can move between the two reads, so what is signed is held to the row itself.
            if (whole.nativeMicros != row.fiatMicros || whole.market.feeBps != leg.sellFeeBps) return outdated("funding")
            val priced = if (leg.partial) {
                val quarks = WithdrawalSellSizing.smallestQuantity(remaining, whole.market, held)
                    ?: return Result.failure(WithdrawalError.DollarsShort(remaining, whole.netUsdMicros))
                transport.priceSell(from, quarks, rate).getOrElse { return Result.failure(it) }
            } else {
                whole
            }
            // The card's figure is a ceiling: less than a minor unit under it is rounding, over it is a bigger sale.
            val under = leg.soldMicros - priced.nativeMicros
            if (leg.partial && (priced.market.feeBps != leg.sellFeeBps || under !in 0L..current.minorUnitMicros)) {
                return outdated("funding")
            }
            if (priced.nativeMicros < minimum) {
                return Result.failure(WithdrawalError.SellBelowMinimum(from, priced.nativeMicros, minimum))
            }
            remaining -= priced.netUsdMicros
            AuthorizedSell(from, priced.quarks, priced.netUsdMicros, priced.market.feeBps)
        }
        if (remaining > 0L) return Result.failure(WithdrawalError.DollarsShort(gross, gross - remaining))
        // Last, after every read: someone else may have signed in meanwhile.
        if (transport.activeAccount() != account) return Result.failure(WithdrawalError.AccountChanged())
        return Result.success(
            WithdrawalAuthorization(
                id = UUID.randomUUID().toString(),
                account = account,
                currency = current.currency,
                amountMicros = amountMicros,
                fx = rate.fx,
                grossUsdMicros = gross,
                feeUsdMicros = fee,
                dollarsUsdMicros = dollars,
                sells = sells,
                destination = destination,
                destinationOwner = destinationOwner,
            ),
        )
    }

    /** The smallest amount the currency shows, the most a partial row can round away. */
    private val WithdrawalFundingInputs.minorUnitMicros: Long
        get() = generateSequence(1_000_000L) { it / 10 }.elementAt(minorDigits)

    private fun outdated(what: String): Result<Nothing> = Result.failure(WithdrawalError.ReviewOutdated(what))
}
