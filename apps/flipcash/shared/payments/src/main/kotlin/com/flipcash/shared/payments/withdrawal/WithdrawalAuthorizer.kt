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
        val stored = store.read(owner.withdrawalAccount)
        val keptSales = (stored as? StoredWithdrawal.Available)?.attempt?.sells?.isNotEmpty() == true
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
        // More Dollars than the review saw, on a review that sells, may be an earlier sale's proceeds landing after
        // the card was drawn: the sales it shows would cover them a second time. Refused on the exact quarks, with no
        // tolerance and without comparing the sales, which re-size when the reserve moves. Asked before the hold, so
        // a swipe refused here has not dropped its records.
        val reviewedDollars = reviewed.balances.firstOrNull { it.id == reviewed.dollarsId }?.quarks ?: 0L
        if (sells.isNotEmpty() && holdings.dollarsUsdMicros > reviewedDollars) return outdated("funding")
        if (sells.isNotEmpty() && creditLag(owner, stored, holdings.dollarsUsdMicros)) {
            return Result.failure(WithdrawalError.CreditLag())
        }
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
                plannedDollarsUsdMicros = holdings.dollarsUsdMicros,
            ),
        )
    }

    /**
     * Whether a sale read back final in the last two minutes may not show its Dollars in [dollars], the balances this
     * swipe was planned from ([WithdrawalCreditLag]). Asked once, only of a swipe whose plan sells, and never of one
     * that sells nothing. It writes the records that are left, so a sale that is shown or old enough is dropped. A
     * store that can't be read, or records that can't be kept, can't say what was sold, so the swipe is held.
     * Sales from the installed build are read from its own shapes: a result's held row, and a kept attempt.
     */
    private suspend fun creditLag(owner: AccountCluster, stored: StoredWithdrawal, dollars: Long): Boolean {
        if (stored !is StoredWithdrawal.Available) return true
        // The installed build's sales are older than any this build wrote, and are read again each time, never kept.
        val installed = installedSales(stored)
        val earlier = installed + stored.lagSales
        if (earlier.isEmpty()) return false
        val reading = WithdrawalCreditLag.evaluate(clock.nowMillis(), dollars, earlier)
        val kept = reading.next.filter { sale -> installed.none { it.id == sale.id } }
        if (kept != stored.lagSales && !store.replaceLag(owner.withdrawalAccount, stored.lagSales, kept)) return true
        return reading.hold
    }

    /** The sales the installed build (4c41cbe06e) left behind, as one void sale each: they hold by time alone. */
    private fun installedSales(stored: StoredWithdrawal.Available): List<WithdrawalLagSale> =
        stored.results.mapNotNull { result ->
            result.heldSales?.let { WithdrawalCreditLag.fromHeldRow(result.authorization.id, it.releasedAtMillis) }
        } + listOfNotNull(
            stored.attempt?.takeIf { it.sells.isNotEmpty() && it.authorization.plannedDollarsUsdMicros == null }
                ?.let { WithdrawalCreditLag.fromKeptAttempt(it.authorization.id, it.startedAtMillis) },
        )

    /** Whether an attempt with sales is kept for [owner]. */
    private suspend fun keptSales(owner: AccountCluster): Boolean =
        (store.read(owner.withdrawalAccount) as? StoredWithdrawal.Available)?.attempt?.sells?.isNotEmpty() == true

    private fun accountChanged(): Result<Nothing> = Result.failure(WithdrawalError.AccountChanged())

    private fun outdated(what: String): Result<Nothing> = Result.failure(WithdrawalError.ReviewOutdated(what))
}
