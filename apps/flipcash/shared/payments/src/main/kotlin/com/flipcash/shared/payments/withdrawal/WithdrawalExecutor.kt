package com.flipcash.shared.payments.withdrawal

import androidx.annotation.VisibleForTesting
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
import com.getcode.opencode.model.core.errors.GetSwapError
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.core.errors.SwapError
import com.getcode.opencode.model.core.errors.isUnansweredSubmission
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.opencode.utils.generate
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.TimeoutException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The Q43 class of a withdrawal that ended without sending, by when and why it stopped. */
enum class WithdrawalFailure {
    /** Class 1: the rate moved past the reviewed quote, or couldn't be verified. */
    StaleRate,

    /** Class 2: a known failure before the send. */
    PreSend,

    /** Class 4: the balances no longer cover the reviewed amount. */
    BalanceChanged,

    /** Class 5: the fee is at least the amount. */
    FeeExceedsAmount,

    /** Class 8: the send itself failed after it was submitted, or a failure nothing else classifies. */
    PostSend,
}

/** Where the withdrawal flow goes for an outcome (Withdraw v2 screen ids). */
enum class WithdrawalScreen {
    /** 4.2, Still Processing. The UI opens it 30 s after the swipe ([WithdrawalExecutor.stillProcessing]). */
    StillProcessing,

    /** The send confirmed on chain. */
    Sent,

    /** 4.3d: some balances were converted into Dollars before the withdrawal stopped. */
    PartialConversion,

    /** 4.3a. */
    StaleRate,

    /** 4.3b. */
    BalanceChanged,

    /** 2.10 tray. */
    FeeExceedsAmount,

    /** 3.6: nothing was sent. */
    NothingSent,

    /** 4.3c. */
    SendFailed,
}

/** What a submit or status check found. */
sealed interface WithdrawalOutcome {
    /** No withdrawal is kept for this account. */
    data object Idle : WithdrawalOutcome

    /** The outcome isn't known yet: the swipe's swaps are in flight or unanswered. */
    data class Pending(val startedAtMillis: Long) : WithdrawalOutcome

    /**
     * The withdrawal finalised on chain. [firstReport] is true for the one call that settled it,
     * the call that reports it to analytics.
     */
    data class Sent(val amount: LocalFiat, val firstReport: Boolean) : WithdrawalOutcome

    /**
     * The withdrawal stopped. [completedSells] counts conversions into Dollars that finalised for
     * it, which stay in Dollars. [balanceAtOrBelowFee] says the whole balance is at or below the
     * fee, so "Done" is the only action (Q46). [firstReport] as for [Sent].
     */
    data class Failed(
        val failure: WithdrawalFailure,
        val completedSells: Int,
        val balanceAtOrBelowFee: Boolean,
        val amount: LocalFiat,
        val cause: Throwable?,
        val firstReport: Boolean,
    ) : WithdrawalOutcome {
        val screen: WithdrawalScreen get() = WithdrawalExecutor.route(failure, completedSells)
    }
}

/** Why a withdrawal stopped, apart from the server's own errors. */
sealed class WithdrawalError(message: String) : Exception(message) {
    /** The attempt record couldn't be written, so nothing was sent. */
    class NotKept : WithdrawalError("withdrawal attempt could not be kept")

    /** Balances couldn't be reloaded to check the reviewed amount. */
    class BalancesUnavailable : WithdrawalError("balances could not be reloaded")

    /** No current rate for the reviewed currency. */
    class NoRate : WithdrawalError("no current rate")

    /** The current quote drops more than [WithdrawalQuoteLanding.DROP_BPS] from the reviewed one. */
    class QuoteDropped(val reviewedMicros: Long, val currentMicros: Long) :
        WithdrawalError("receive dropped from $reviewedMicros to $currentMicros")

    /** The replanned withdrawal no longer fits the balances. */
    class Unplannable(val status: ExecutableStatus, val failure: PreflightFailure?) :
        WithdrawalError("plan is $status${failure?.let { ": $it" }.orEmpty()}")

    /** A planned sell prices under the server's minimum transfer. */
    class SellBelowMinimum(val source: String, val nativeMicros: Long, val minimumMicros: Long) :
        WithdrawalError("sell of $source is $nativeMicros, under $minimumMicros")

    /** The converted Dollars never covered the withdrawal. */
    class DollarsShort(val neededUsdMicros: Long, val heldUsdMicros: Long) :
        WithdrawalError("need $neededUsdMicros USD micros, hold $heldUsdMicros")

    /** Another withdrawal to the same owner is pending on the server with no record here. */
    class OtherWithdrawalPending : WithdrawalError("another withdrawal to this owner is pending")

    /** The server failed or cancelled a sell. */
    class SellEnded(val state: SwapState) : WithdrawalError("sell ended $state")

    /** A kept attempt was reviewed on other terms, so this swipe sent nothing. */
    class StaleAttempt : WithdrawalError("an earlier withdrawal stopped before it was sent")
}

/**
 * Runs a Withdraw v2 swipe: converts balances into Dollars when the plan needs it, then sends the
 * Dollars as USDC. Only a withdrawal that finalised on chain is [WithdrawalOutcome.Sent] (Q5).
 *
 * Before the first sell, the swipe re-reads the rate and balances, replans, and checks the reviewed
 * terms, then prices every sell against the server's minimum transfer: a plan that no longer holds
 * stops with nothing converted, never with a smaller or skipped leg (Q1). Each sell is waited on
 * until it finalises, in plan order; then balances are re-read until the Dollars cover the
 * withdrawal, priced in USD from the reviewed currency at the current rate, and only then is it sent.
 *
 * Every swap id and funding intent id is kept in [WithdrawalStore] before its swap is submitted
 * (Q2, Q3). A later submit asks the server about the kept swaps first: it waits on one in flight,
 * funds one left CREATED under the funding id the server recorded, starts one the server never saw
 * again under the same ids, and counts a sell that finalised instead of selling again. A submission
 * that got no answer leaves the outcome unknown: [WithdrawalOutcome.Pending] with every id kept.
 * [status] only reads: it never submits or funds (Q17, Q35).
 */
@Singleton
class WithdrawalExecutor @Inject constructor(
    private val transport: WithdrawalTransport,
    private val store: WithdrawalStore,
) {
    private val mutex = Mutex()

    /** How long to wait between balance reads for converted Dollars to show; tests shorten it. */
    @VisibleForTesting
    internal var settleInterval: Duration = 1.seconds

    /** The signed-in account's kept attempt, or null. Its start time drives the Still Processing clock. */
    suspend fun kept(): WithdrawalAttempt? = store.attempt()

    /**
     * Withdraws on [terms] for the swipe at [swipedAtMillis]. One submit runs at a time: a second
     * one while it runs returns [WithdrawalOutcome.Pending] and sends nothing. A kept attempt is
     * reconciled first and keeps its own start time.
     */
    suspend fun submit(terms: WithdrawalTerms, owner: AccountCluster, swipedAtMillis: Long): WithdrawalOutcome {
        if (!mutex.tryLock()) return WithdrawalOutcome.Pending(store.attempt()?.startedAtMillis ?: swipedAtMillis)
        try {
            val kept = store.attempt()
            if (kept != null && kept.terms != terms) return settleKept(kept, owner)
            val attempt = if (kept == null) {
                val fresh = WithdrawalAttempt(startedAtMillis = swipedAtMillis, terms = terms)
                if (!store.put(fresh)) {
                    return failed(fresh, WithdrawalFailure.PreSend, WithdrawalError.NotKept(), firstReport = true)
                }
                fresh
            } else {
                when (val found = reconcile(kept, owner, submitting = true)) {
                    is Reconciled.Done -> return found.outcome
                    is Reconciled.Waiting -> return WithdrawalOutcome.Pending(found.attempt.startedAtMillis)
                    is Reconciled.Ready -> found.attempt
                }
            }
            return send(attempt, owner, fresh = kept == null)
        } finally {
            mutex.unlock()
        }
    }

    /**
     * What happened to the kept attempt, for Check Status and for a resume after the app was away.
     * Reads only: GetSwap and GetPendingSwaps, never a submit or a fund. While a submit runs it
     * reports only a send that finalised.
     */
    suspend fun status(owner: AccountCluster): WithdrawalOutcome {
        if (!mutex.tryLock()) {
            val kept = store.attempt() ?: return WithdrawalOutcome.Idle
            val send = kept.withdrawal ?: return WithdrawalOutcome.Pending(kept.startedAtMillis)
            val found = transport.swap(owner, send.swapId).getOrNull()
            return if (found?.state == SwapState.FINALIZED) sent(kept) else WithdrawalOutcome.Pending(kept.startedAtMillis)
        }
        try {
            val kept = store.attempt() ?: return WithdrawalOutcome.Idle
            return settleKept(kept, owner)
        } finally {
            mutex.unlock()
        }
    }

    /** Resolves [kept] by reading only; an attempt with nothing in flight and nothing sent ends as not sent. */
    private suspend fun settleKept(kept: WithdrawalAttempt, owner: AccountCluster): WithdrawalOutcome =
        when (val found = reconcile(kept, owner, submitting = false)) {
            is Reconciled.Done -> found.outcome
            is Reconciled.Waiting -> WithdrawalOutcome.Pending(found.attempt.startedAtMillis)
            is Reconciled.Ready -> failed(found.attempt, WithdrawalFailure.PreSend, WithdrawalError.StaleAttempt())
        }

    private sealed interface Reconciled {
        /** The attempt has an outcome, and its record is gone. */
        data class Done(val outcome: WithdrawalOutcome) : Reconciled

        /** Something is still in flight, or couldn't be read. */
        data class Waiting(val attempt: WithdrawalAttempt) : Reconciled

        /** Nothing is in flight and nothing was sent. */
        data class Ready(val attempt: WithdrawalAttempt) : Reconciled
    }

    /**
     * Asks the server about every swap [kept] recorded. When [submitting], a swap left CREATED is
     * funded and one in flight is waited on; otherwise each is read once. A swap the server never
     * saw keeps its ids for a submit to start again. A read leaves such a swap pending: it may be
     * an unanswered submit the server hasn't recorded yet.
     */
    private suspend fun reconcile(kept: WithdrawalAttempt, owner: AccountCluster, submitting: Boolean): Reconciled {
        var attempt = kept
        attempt.withdrawal?.let { send ->
            val found = transport.swap(owner, send.swapId).getOrElse { error ->
                if (error !is GetSwapError.NotFound) return Reconciled.Waiting(attempt)
                null
            }
            if (found == null) {
                // An unanswered send the server can't find may still land: only a submit, which
                // starts it again under the same ids, settles it.
                if (!submitting) return Reconciled.Waiting(attempt)
            } else {
                return when (settleSwap(found, attempt, owner, Mint.usdf, submitting)) {
                    SwapSettled.Finalized -> Reconciled.Done(sent(attempt))
                    SwapSettled.Ended -> Reconciled.Done(failed(attempt, WithdrawalFailure.PostSend, SwapError.Terminal(found.state)))
                    SwapSettled.InFlight -> Reconciled.Waiting(attempt)
                }
            }
        }
        var inFlight = false
        for (sell in attempt.sells) {
            val found = transport.swap(owner, sell.swapId).getOrElse { error ->
                if (error !is GetSwapError.NotFound) {
                    inFlight = true
                    continue
                }
                // As for the send: only a submit, which starts it again under the same ids, settles it.
                if (!submitting) inFlight = true
                continue
            }
            attempt = when (settleSwap(found, attempt, owner, sell.from, submitting)) {
                SwapSettled.Finalized -> attempt.copy(sells = attempt.sells - sell, completedSells = attempt.completedSells + 1)
                SwapSettled.Ended -> attempt.copy(sells = attempt.sells - sell)
                SwapSettled.InFlight -> {
                    inFlight = true
                    attempt
                }
            }
        }
        if (attempt != kept) store.put(attempt)
        return if (inFlight) Reconciled.Waiting(attempt) else Reconciled.Ready(attempt)
    }

    private enum class SwapSettled { Finalized, Ended, InFlight }

    /**
     * Where [found] ends up. A submit funds a CREATED swap from [from] and waits on one in flight;
     * a read leaves both in flight.
     */
    private suspend fun settleSwap(
        found: SwapView,
        attempt: WithdrawalAttempt,
        owner: AccountCluster,
        from: Mint,
        submitting: Boolean,
    ): SwapSettled {
        when (found.state) {
            SwapState.FINALIZED -> return SwapSettled.Finalized
            SwapState.FAILED, SwapState.CANCELLED -> return SwapSettled.Ended
            else -> Unit
        }
        if (!submitting) return SwapSettled.InFlight
        if (found.state == SwapState.CREATED) {
            val rate = transport.rate(attempt.terms.currency) ?: return SwapSettled.InFlight
            transport.fundCreated(owner, found.id, from, rate).getOrElse { return SwapSettled.InFlight }
        }
        return await(owner, found.id)
    }

    private suspend fun await(owner: AccountCluster, swapId: SwapId): SwapSettled =
        transport.awaitFinalized(owner, swapId).fold(
            onSuccess = { SwapSettled.Finalized },
            onFailure = { if (it is SwapError.Terminal) SwapSettled.Ended else SwapSettled.InFlight },
        )

    /** The swipe from the replan on: terms, sells, the Dollars check, then the send. */
    private suspend fun send(start: WithdrawalAttempt, owner: AccountCluster, fresh: Boolean): WithdrawalOutcome {
        var attempt = start
        val terms = attempt.terms

        val pending = transport.pendingSwaps(owner).getOrElse { error ->
            return if (fresh) failed(attempt, WithdrawalFailure.PreSend, error) else WithdrawalOutcome.Pending(attempt.startedAtMillis)
        }
        val ours = attempt.withdrawal?.swapId
        if (pending.any { it.withdrawalTo == terms.destinationOwner && it.id != ours && !it.state.ended }) {
            return failed(attempt, WithdrawalFailure.PreSend, WithdrawalError.OtherWithdrawalPending())
        }

        val rate = transport.rate(terms.currency)
            ?: return failed(attempt, WithdrawalFailure.StaleRate, WithdrawalError.NoRate())
        attempt = attempt.copy(fx = rate.fx)
        if (!transport.refreshBalances()) {
            return failed(attempt, WithdrawalFailure.PreSend, WithdrawalError.BalancesUnavailable())
        }
        val inputs = transport.inputs(rate, terms.flatFeeUsdMicros)
            ?: return failed(attempt, WithdrawalFailure.StaleRate, WithdrawalError.NoRate())
        val plan = inputs.plan(terms.amountMicros, refreshedDollarsMicros = inputs.dollarsMicros)
        reviewFailure(plan, terms)?.let { (failure, cause) ->
            val atOrBelowFee = plan.moneyState != WithdrawalMoneyState.Spendable
            return failed(attempt, failure, cause, balanceAtOrBelowFee = failure == WithdrawalFailure.FeeExceedsAmount && atOrBelowFee)
        }

        // Every sell must clear the minimum before the first one is submitted.
        val minimum = WithdrawalMinimumTransfer.minimumMicros(inputs.minorDigits)
        val sells = plan.legs.filter { it.conversion }
        var deliveredUsdMicros = transport.dollarsUsdMicros()
        for (leg in sells) {
            val amount = priceLeg(leg, rate, minimum).getOrElse { return failed(attempt, classifyPricing(it), it) }
            deliveredUsdMicros += amount.localFiat.underlyingTokenAmount.quarks
        }
        // The same strict check the send makes once the sells land, made on priced values first, so
        // no currency is converted for a send its own plan already comes up short of.
        val quoted = transport.priceWithdrawal(terms.amountMicros, rate, terms.flatFeeUsdMicros)
            .getOrElse { return failed(attempt, classifyPricing(it), it) }
        if (sells.isNotEmpty() && deliveredUsdMicros < quoted.usdMicros) {
            return failed(attempt, WithdrawalFailure.BalanceChanged, WithdrawalError.DollarsShort(quoted.usdMicros, deliveredUsdMicros))
        }

        for (leg in sells) {
            val amount = priceLeg(leg, rate, minimum).getOrElse { return failed(attempt, classifyPricing(it), it) }
            val from = Mint(leg.source)
            val record = attempt.sells.firstOrNull { it.from == from }
                ?: WithdrawalSellRecord(from, SwapId.generate(), PublicKey.generate().bytes)
            attempt = attempt.copy(sells = attempt.sells.filterNot { it.from == from } + record)
            if (!store.put(attempt)) return failed(attempt, WithdrawalFailure.PreSend, WithdrawalError.NotKept())

            val submitted = transport.sell(owner, from, amount, record.swapId, record.fundingIntentId)
            val settled = submitted.fold(
                onSuccess = { await(owner, record.swapId) },
                onFailure = { error ->
                    when (val after = afterFailedSubmit(error, attempt, owner, record.swapId, from)) {
                        is AfterSubmit.Settled -> after.settled
                        is AfterSubmit.NeverStarted -> {
                            attempt = attempt.copy(sells = attempt.sells - record).also { store.put(it) }
                            return failed(attempt, classifyRefusal(error, sell = true), error)
                        }
                        AfterSubmit.Unknown -> return WithdrawalOutcome.Pending(attempt.startedAtMillis)
                    }
                },
            )
            when (settled) {
                SwapSettled.Finalized -> {
                    attempt = attempt.copy(sells = attempt.sells - record, completedSells = attempt.completedSells + 1)
                    store.put(attempt)
                }
                SwapSettled.Ended -> {
                    attempt = attempt.copy(sells = attempt.sells - record).also { store.put(it) }
                    return failed(attempt, WithdrawalFailure.PreSend, WithdrawalError.SellEnded(SwapState.FAILED))
                }
                SwapSettled.InFlight -> return WithdrawalOutcome.Pending(attempt.startedAtMillis)
            }
        }
        // Sells no plan needs any longer were never seen by the server: nothing to keep.
        if (attempt.sells.isNotEmpty()) attempt = attempt.copy(sells = emptyList()).also { store.put(it) }

        val priced = transport.priceWithdrawal(terms.amountMicros, rate, terms.flatFeeUsdMicros)
            .getOrElse { return failed(attempt, classifyPricing(it), it) }
        awaitDollars(priced.usdMicros).onFailure { return failed(attempt, WithdrawalFailure.BalanceChanged, it) }

        val record = attempt.withdrawal?.copy(usdMicros = priced.usdMicros)
            ?: WithdrawalSendRecord(SwapId.generate(), PublicKey.generate().bytes, priced.usdMicros)
        attempt = attempt.copy(withdrawal = record)
        if (!store.put(attempt)) return failed(attempt, WithdrawalFailure.PreSend, WithdrawalError.NotKept())

        val submitted = transport.withdraw(
            owner = owner,
            priced = priced,
            destination = terms.destination,
            destinationOwner = terms.destinationOwner,
            swapId = record.swapId,
            fundingIntentId = record.fundingIntentId,
        )
        val settled = submitted.fold(
            onSuccess = { await(owner, record.swapId) },
            onFailure = { error ->
                when (val after = afterFailedSubmit(error, attempt, owner, record.swapId, Mint.usdf)) {
                    is AfterSubmit.Settled -> after.settled
                    is AfterSubmit.NeverStarted -> {
                        attempt = attempt.copy(withdrawal = null).also { store.put(it) }
                        return failed(attempt, classifyRefusal(error, sell = false), error)
                    }
                    AfterSubmit.Unknown -> return WithdrawalOutcome.Pending(attempt.startedAtMillis)
                }
            },
        )
        return when (settled) {
            SwapSettled.Finalized -> sent(attempt)
            SwapSettled.Ended -> failed(attempt, WithdrawalFailure.PostSend, SwapError.Terminal(SwapState.FAILED))
            SwapSettled.InFlight -> WithdrawalOutcome.Pending(attempt.startedAtMillis)
        }
    }

    /** Why the replanned [plan] no longer matches what the user reviewed, or null when it does. */
    private fun reviewFailure(plan: ExecutableWithdrawalPlan, terms: WithdrawalTerms): Pair<WithdrawalFailure, Throwable>? {
        val unplannable = WithdrawalError.Unplannable(plan.status, plan.failure)
        return when (plan.status) {
            ExecutableStatus.BelowMinimum -> WithdrawalFailure.FeeExceedsAmount to unplannable
            ExecutableStatus.OverCeiling, ExecutableStatus.PreflightFailed -> WithdrawalFailure.BalanceChanged to unplannable
            ExecutableStatus.Ok -> {
                val receive = plan.receiveMicros ?: return WithdrawalFailure.BalanceChanged to unplannable
                if (WithdrawalQuoteLanding.landing(terms.receiveMicros, receive) == QuoteLanding.Dropped) {
                    WithdrawalFailure.StaleRate to WithdrawalError.QuoteDropped(terms.receiveMicros, receive)
                } else {
                    null
                }
            }
        }
    }

    /** [leg] priced as it will be sold, failing when that comes to under [minimum]. */
    private suspend fun priceLeg(leg: WithdrawalLeg, rate: Rate, minimum: Long): Result<VerifiedFiat> {
        val amount = transport.priceSell(leg, rate).getOrElse { return Result.failure(it) }
        val native = amount.localFiat.nativeAmount.quarks
        if (native < minimum) return Result.failure(WithdrawalError.SellBelowMinimum(leg.source, native, minimum))
        return Result.success(amount)
    }

    /** Re-reads balances until Dollars cover [usdMicros], [SETTLE_CHECKS] times at most. */
    private suspend fun awaitDollars(usdMicros: Long): Result<Unit> {
        var held = 0L
        repeat(SETTLE_CHECKS) { check ->
            if (check > 0) delay(settleInterval)
            if (!transport.refreshBalances()) return@repeat
            held = transport.dollarsUsdMicros()
            if (held >= usdMicros) return Result.success(Unit)
        }
        return Result.failure(WithdrawalError.DollarsShort(usdMicros, held))
    }

    private sealed interface AfterSubmit {
        data class Settled(val settled: SwapSettled) : AfterSubmit

        /** The server never saw the swap, so the error is the server's answer. */
        data object NeverStarted : AfterSubmit

        data object Unknown : AfterSubmit
    }

    /**
     * Where a swap whose submit failed with [error] stands. No answer is unknown: the swap may still
     * land, so its ids stay kept. Otherwise the server is asked about it before the error is trusted.
     */
    private suspend fun afterFailedSubmit(
        error: Throwable,
        attempt: WithdrawalAttempt,
        owner: AccountCluster,
        swapId: SwapId,
        from: Mint,
    ): AfterSubmit {
        // A controller that wraps a cancelled call in its Result: stop with the ids kept.
        currentCoroutineContext().ensureActive()
        if (error.unanswered) return AfterSubmit.Unknown
        val found = transport.swap(owner, swapId).getOrElse { lookup ->
            return if (lookup is GetSwapError.NotFound) AfterSubmit.NeverStarted else AfterSubmit.Unknown
        }
        return AfterSubmit.Settled(settleSwap(found, attempt, owner, from, submitting = true))
    }

    private suspend fun sent(attempt: WithdrawalAttempt): WithdrawalOutcome.Sent =
        WithdrawalOutcome.Sent(attempt.analyticsAmount(), firstReport = store.finish(attempt.startedAtMillis))

    private suspend fun failed(
        attempt: WithdrawalAttempt,
        failure: WithdrawalFailure,
        cause: Throwable?,
        balanceAtOrBelowFee: Boolean = false,
        firstReport: Boolean? = null,
    ): WithdrawalOutcome.Failed {
        // A cancelled swipe has no outcome yet; finishing here would drop the kept ids.
        currentCoroutineContext().ensureActive()
        return WithdrawalOutcome.Failed(
            failure = failure,
            completedSells = attempt.completedSells,
            balanceAtOrBelowFee = balanceAtOrBelowFee,
            amount = attempt.analyticsAmount(),
            cause = cause,
            firstReport = firstReport ?: store.finish(attempt.startedAtMillis),
        )
    }

    companion object {
        /** How long after the swipe the UI opens Still Processing (Q14, Q48). */
        const val STILL_PROCESSING_MILLIS = 30_000L

        private const val SETTLE_CHECKS = 5

        /** Whether Still Processing is due for an attempt started at [startedAtMillis]. */
        fun stillProcessing(startedAtMillis: Long, nowMillis: Long): Boolean =
            nowMillis - startedAtMillis >= STILL_PROCESSING_MILLIS

        /**
         * The screen for a failure (Q43): a completed sell wins over the failure's own screen, since
         * the money it converted now sits in Dollars. An unknown outcome is
         * [WithdrawalOutcome.Pending] and never reaches here.
         */
        fun route(failure: WithdrawalFailure, completedSells: Int): WithdrawalScreen {
            if (completedSells > 0) return WithdrawalScreen.PartialConversion
            return when (failure) {
                WithdrawalFailure.StaleRate -> WithdrawalScreen.StaleRate
                WithdrawalFailure.PreSend -> WithdrawalScreen.NothingSent
                WithdrawalFailure.BalanceChanged -> WithdrawalScreen.BalanceChanged
                WithdrawalFailure.FeeExceedsAmount -> WithdrawalScreen.FeeExceedsAmount
                WithdrawalFailure.PostSend -> WithdrawalScreen.SendFailed
            }
        }

        /** The class of a pricing failure before anything for it was submitted. */
        internal fun classifyPricing(error: Throwable): WithdrawalFailure = when {
            error.isStaleRate -> WithdrawalFailure.StaleRate
            error is WithdrawalError.SellBelowMinimum || error is ComputeVerifiedFiatError.AmountBelowMinimum ->
                WithdrawalFailure.BalanceChanged
            else -> WithdrawalFailure.PreSend
        }

        /** The class of a refusal for a swap the server never started. */
        internal fun classifyRefusal(error: Throwable, sell: Boolean): WithdrawalFailure = when {
            error.isStaleRate -> WithdrawalFailure.StaleRate
            error is SwapError.InvalidSwap && error.insufficientBalance -> WithdrawalFailure.BalanceChanged
            // A sell too small for its fee is a leg the balances no longer support; for the send it
            // is the flat fee meeting the amount.
            error is SwapError.Denied && error.amountTooLowForFee ->
                if (sell) WithdrawalFailure.BalanceChanged else WithdrawalFailure.FeeExceedsAmount
            else -> WithdrawalFailure.PreSend
        }

        private val Throwable.isStaleRate: Boolean
            get() = this is ComputeVerifiedFiatError.StaleRate || cause is ComputeVerifiedFiatError.StaleRate ||
                this is SubmitIntentError.StaleState || cause is SubmitIntentError.StaleState

        /** The submit ended without the server's answer, so the swap may still land. */
        private val Throwable.unanswered: Boolean
            get() {
                val inner = (this as? SwapError.Other)?.cause ?: this
                return inner is TimeoutException || inner.isUnansweredSubmission() || this is SwapError.Timeout
            }

        private val SwapState.ended: Boolean
            get() = this == SwapState.FINALIZED || this == SwapState.FAILED || this == SwapState.CANCELLED

        /** The attempt's amount as the shipped `Withdrawal` event reports it. */
        internal fun WithdrawalAttempt.analyticsAmount(): LocalFiat {
            val fx = fx ?: 0.0
            val usd = withdrawal?.usdMicros ?: if (fx > 0.0) (terms.amountMicros / fx).roundToLong() else 0L
            return LocalFiat(
                underlyingTokenAmount = Fiat(usd, CurrencyCode.USD),
                nativeAmount = Fiat(terms.amountMicros, terms.currency),
                rate = Rate(fx, terms.currency),
                mint = Mint.usdf,
            )
        }
    }
}
