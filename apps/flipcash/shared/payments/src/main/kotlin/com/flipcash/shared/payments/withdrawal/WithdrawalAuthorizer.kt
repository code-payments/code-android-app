package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.Rational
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
    private val store: WithdrawalStore,
    private val clock: WithdrawalClock = WithdrawalClock.System,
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
        // Noted before any balance is read: an attempt that ends meanwhile still counts.
        val keptSales = keptSales(owner)
        val holdings = transport.holdings(owner).getOrElse { return Result.failure(it) }
        val inputs = transport.valued(holdings, rate, fee) ?: return Result.failure(WithdrawalError.NoRate())
        if (transport.activeAccount() != account) return Result.failure(WithdrawalError.AccountChanged())
        return Result.success(inputs.copy(readOverAttempt = keptSales))
    }

    /**
     * The withdrawal of [amountMicros] that [reviewed] describes, for [owner] to sign. Fails with
     * [WithdrawalError.ReviewOutdated] when the rate or fee on the card isn't the current one, or its legs
     * no longer cover the amount without costing more than it shows, and with another
     * [WithdrawalError] or a pricing error when the balances can't fund it. Reads only, and nothing more once
     * the session [owner] came from is over, which fails with [WithdrawalError.AccountChanged].
     */
    suspend fun authorize(
        owner: AccountCluster,
        reviewed: WithdrawalFundingInputs,
        amountMicros: Long,
        destination: PublicKey,
        destinationOwner: PublicKey,
    ): Result<WithdrawalAuthorization> {
        fun ended() = !transport.isSignedIn(owner)
        if (ended()) return accountChanged()
        val rate = transport.rate(reviewed.currency)
        if (ended()) return accountChanged()
        if (rate == null) return Result.failure(WithdrawalError.NoRate())
        if (rate.fx != reviewed.rate.fx) return outdated("rate")
        val fee = transport.feeUsdMicros()
        if (ended()) return accountChanged()
        if (fee == null) return Result.failure(WithdrawalError.FeeUnavailable())
        if (fee != reviewed.flatFeeUsdMicros) return outdated("fee")
        val keptSales = keptSales(owner)
        val listed = transport.holdings(owner)
        if (ended()) return accountChanged()
        val holdings = listed.getOrElse { return Result.failure(it) }
        val valued = transport.valued(holdings, rate, fee)
        if (ended()) return accountChanged()
        val current = valued ?: return Result.failure(WithdrawalError.NoRate())
        val now = current.plan(amountMicros)
        val plan = reviewed.plan(amountMicros)
        // What goes out is the amount entered less the conversion fees; a plan that can't be sized signs nothing.
        val gross = (now.signed ?: plan.signed)?.sendUsdMicros ?: 0L
        val unfundable = now.status == ExecutableStatus.OverCeiling || now.status == ExecutableStatus.BelowMinimum
        // A plan made now can fail on a last sale the card doesn't have, so on its own that isn't a reason to stop.
        if (unfundable || gross <= fee || (now.status != ExecutableStatus.Ok && plan.status != ExecutableStatus.Ok)) {
            // A balance that couldn't be priced may be the one that would have covered it.
            if (current.unpriced.isNotEmpty()) return Result.failure(WithdrawalError.BalancesUnavailable())
            return Result.failure(WithdrawalError.Unplannable(now.status, now.failure))
        }
        if (plan.status != ExecutableStatus.Ok) return outdated("funding")

        // The quantities and figures the card shows are the ones approved. They are never sized again after
        // the review, even when the reserve has moved: a sale is signed at its worth now, inside those figures.
        val sells = plan.legs.filter { it.conversion }.map { leg ->
            val row = checkNotNull(leg.quarks)
            AuthorizedSell(
                from = Mint(leg.source),
                quarks = checkNotNull(row.tokenQuarks),
                proceedsUsdMicros = row.deliveredUsdMicros,
                sellFeeBps = leg.sellFeeBps,
                soldUsdMicros = row.soldUsdMicros,
            )
        }
        val dollars = plan.legs.filter { !it.conversion }.sumOf { checkNotNull(it.quarks).soldUsdMicros }
        if (sells.isNotEmpty() && proceedsNotShownYet(owner, holdings)) return outdated("funding")
        if (holdings.dollarsUsdMicros < dollars || sells.any { holdings.heldQuarks(it.from) < it.quarks }) {
            return outdated("funding")
        }
        val priced = transport.priceSells(sells.associate { it.from to it.quarks }, rate)
        if (ended()) return accountChanged()
        val prices = priced.mapValues { (_, price) -> price.getOrElse { return Result.failure(it) } }
        when (val mismatch = ApprovedSell.next(sells, rate = rate, feeUsdMicros = fee)?.mismatch(prices)) {
            null -> Unit
            is WithdrawalError.SellBelowMinimum -> return Result.failure(mismatch)
            else -> return outdated("funding")
        }
        // The amount entered in USD, kept so a stored record can check its send against it exactly.
        val amountUsdMicros = Rational.fromRate(rate.fx)?.let { WithdrawalPricing.usdMicros(amountMicros, it) }
            ?: return Result.failure(WithdrawalError.NoRate())
        return Result.success(
            WithdrawalAuthorization(
                id = UUID.randomUUID().toString(),
                account = owner.withdrawalAccount,
                currency = current.currency,
                amountMicros = amountMicros,
                fx = rate.fx,
                grossUsdMicros = checkNotNull(plan.signed).sendUsdMicros,
                feeUsdMicros = fee,
                dollarsUsdMicros = dollars,
                sells = sells,
                destination = destination,
                destinationOwner = destinationOwner,
                readOverAttempt = keptSales || reviewed.readOverAttempt,
                amountUsdMicros = amountUsdMicros,
            ),
        )
    }

    /**
     * A withdrawal that ended while holding sales that were already final leaves no attempt to remember them, and
     * the balances can lag those sales: a token that is gone from the account list next to Dollars that still
     * show what they were before. Planned over that, the same token would be sold again. So while the Dollars
     * still equal what one of those sales was made over, or a token one of them sold still shows at least what
     * was held before it, for at most [HOLD_MILLIS] after the result was kept, a review that would sell is
     * outdated. A Dollars change from elsewhere (a deposit, a tip, another withdrawal) doesn't end it while a sold
     * token still shows its old balance: it clears when the Dollars have moved and every sold token shows less than
     * it was held at, and when the time is up whatever the balances show is taken as the account's.
     */
    private suspend fun proceedsNotShownYet(owner: AccountCluster, holdings: WithdrawalHoldings): Boolean {
        val stored = store.read(owner.withdrawalAccount) as? StoredWithdrawal.Available ?: return false
        val now = clock.nowMillis()
        return stored.results.any { result ->
            val held = result.heldSales ?: return@any false
            holds(now, held.releasedAtMillis) &&
                (holdings.dollarsUsdMicros in held.dollarsBeforeUsdMicros ||
                    held.soldTokens.any { holdings.heldQuarks(it.from) >= it.heldQuarks })
        }
    }

    /** Whether an attempt with sales is kept for [owner]. */
    private suspend fun keptSales(owner: AccountCluster): Boolean =
        (store.read(owner.withdrawalAccount) as? StoredWithdrawal.Available)?.attempt?.sells?.isNotEmpty() == true

    private fun accountChanged(): Result<Nothing> = Result.failure(WithdrawalError.AccountChanged())

    private fun outdated(what: String): Result<Nothing> = Result.failure(WithdrawalError.ReviewOutdated(what))

    companion object {
        /** The longest a released sale's missing proceeds stop a review from selling again. */
        const val HOLD_MILLIS: Long = 60_000

        /**
         * Whether a result written at [releasedAtMillis] still holds a review at [now]: its age is under
         * [HOLD_MILLIS], and no more than [HOLD_MILLIS] behind it. The wall clock can step back after the write (a
         * network time sync, a manual change), which makes the age negative, and that must not drop the hold,
         * since a re-review over balances that haven't caught up would sell the same token again. A stored time
         * further off than that in either direction is taken as the account's, the way a clock that is a minute
         * ahead is. The age is computed exactly: a corrupt stored time can't wrap into the window.
         */
        internal fun holds(now: Long, releasedAtMillis: Long): Boolean {
            val age = try {
                Math.subtractExact(now, releasedAtMillis)
            } catch (_: ArithmeticException) {
                return false
            }
            return age >= -HOLD_MILLIS && age < HOLD_MILLIS
        }
    }
}
