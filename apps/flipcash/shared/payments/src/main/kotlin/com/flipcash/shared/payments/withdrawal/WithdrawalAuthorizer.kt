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

        val minimum = WithdrawalMinimumTransfer.minimumMicros(current.minorDigits)
        val sells = plan.legs.filter { it.conversion }.map { leg ->
            val row = checkNotNull(leg.quarks)
            val from = Mint(leg.source)
            // The quantity the card shows is the one signed. It is never sized again after the review.
            val quarks = checkNotNull(row.tokenQuarks)
            val priced = transport.priceSell(from, quarks, rate).getOrElse { return Result.failure(it) }
            // The reserve can move between the two reads, so what is signed is held to the row itself.
            if (
                priced.quarks != quarks ||
                priced.market.feeBps != leg.sellFeeBps ||
                priced.netUsdMicros != row.deliveredUsdMicros ||
                priced.market.soldUsdMicros(quarks) != row.soldUsdMicros
            ) {
                return outdated("funding")
            }
            if (priced.nativeMicros < minimum) {
                return Result.failure(WithdrawalError.SellBelowMinimum(from, priced.nativeMicros, minimum))
            }
            AuthorizedSell(from, quarks, row.deliveredUsdMicros, leg.sellFeeBps)
        }
        val dollars = plan.legs.filter { !it.conversion }.sumOf { checkNotNull(it.quarks).soldUsdMicros }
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

    private fun outdated(what: String): Result<Nothing> = Result.failure(WithdrawalError.ReviewOutdated(what))
}
