package com.flipcash.shared.payments.withdrawal

import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import java.util.UUID
import javax.inject.Inject

/**
 * Turns a review into the exact quantities a swipe on it signs. Call it with the inputs the card is
 * built from, when the card is shown and whenever it changes, and enable the swipe with the result:
 * [WithdrawalExecutor] then signs these figures or stops.
 */
class WithdrawalAuthorizer @Inject constructor(
    private val transport: WithdrawalTransport,
) {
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
        val fee = transport.feeUsdMicros()
        if (fee != reviewed.flatFeeUsdMicros) return outdated("fee")
        val current = transport.inputs(rate, fee) ?: return Result.failure(WithdrawalError.NoRate())
        val plan = current.plan(amountMicros)
        val gross = current.signedGrossUsdMicros(amountMicros)
        if (plan.status != ExecutableStatus.Ok || gross <= fee) {
            return Result.failure(WithdrawalError.Unplannable(plan.status, plan.failure))
        }
        if (plan.legs != reviewed.plan(amountMicros).legs) return outdated("funding")

        val dollars = if (plan.legs.any { !it.conversion }) minOf(transport.dollarsUsdMicros(), gross) else 0L
        val minimum = WithdrawalMinimumTransfer.minimumMicros(current.minorDigits)
        var remaining = gross - dollars
        val sells = plan.legs.filter { it.conversion }.map { leg ->
            // A leg the card shows is never dropped, even when the Dollars turn out to be enough.
            if (remaining <= 0L) return outdated("funding")
            val from = Mint(leg.source)
            val held = transport.heldQuarks(from)
                ?: return Result.failure(WithdrawalTransportError.Unsettled(leg.source))
            val whole = transport.priceSell(from, held, rate).getOrElse { return Result.failure(it) }
            val priced = if (leg.partial) {
                val quarks = WithdrawalSellSizing.smallestQuantity(remaining, whole.market, held)
                    ?: return Result.failure(WithdrawalError.DollarsShort(remaining, whole.netUsdMicros))
                transport.priceSell(from, quarks, rate).getOrElse { return Result.failure(it) }
            } else {
                whole
            }
            if (priced.nativeMicros < minimum) {
                return Result.failure(WithdrawalError.SellBelowMinimum(from, priced.nativeMicros, minimum))
            }
            remaining -= priced.netUsdMicros
            AuthorizedSell(from, priced.quarks, priced.netUsdMicros)
        }
        if (remaining > 0L) return Result.failure(WithdrawalError.DollarsShort(gross, gross - remaining))
        // The wallet reads above belong to whoever is signed in, so this comes after all of them.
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
