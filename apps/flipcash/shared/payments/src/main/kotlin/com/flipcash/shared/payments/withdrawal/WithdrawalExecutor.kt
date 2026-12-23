package com.flipcash.shared.payments.withdrawal

import androidx.annotation.VisibleForTesting
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
import com.getcode.opencode.model.core.errors.GetSwapError
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.core.errors.SwapError
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.usdf
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.opencode.utils.generate
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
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

    /**
     * The outcome isn't known: swaps are in flight or unanswered, or the record can't be read. [cause]
     * is what stopped the last look, if anything did.
     */
    data class Pending(val startedAtMillis: Long, val cause: Throwable? = null) : WithdrawalOutcome

    /**
     * The withdrawal finalised on chain. [firstReport] is true for the one call that reports it to
     * analytics; a repeat of the same submission gets the same [receipt] with it false.
     */
    data class Sent(
        val amount: LocalFiat,
        val receipt: WithdrawalReceipt,
        val firstReport: Boolean,
    ) : WithdrawalOutcome

    /**
     * The withdrawal stopped. [completedSells] counts conversions into Dollars that finalised for
     * it, which stay in Dollars. [balanceAtOrBelowFee] says the whole balance is at or below the
     * fee, so "Done" is the only action (Q46). [firstReport] as for [Sent].
     */
    data class Failed(
        val authorizationId: String,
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

/** What was sent, from the authorization that signed it. The receipt (4.4) shows these. */
data class WithdrawalReceipt(
    val authorizationId: String,
    val netUsdMicros: Long,
    val netUsdcCents: Long,
    val destination: PublicKey,
    val destinationOwner: PublicKey,
)

/** Why a withdrawal stopped, apart from the server's own errors. */
sealed class WithdrawalError(message: String) : Exception(message) {
    /** The attempt record couldn't be written, so nothing new was sent. */
    class NotKept : WithdrawalError("withdrawal attempt could not be kept")

    /** The signed-in account isn't the one that authorised the withdrawal. */
    class AccountChanged : WithdrawalError("the signed-in account changed")

    /** Balances couldn't be reloaded to check the reviewed amount. */
    class BalancesUnavailable : WithdrawalError("balances could not be reloaded")

    /** No verified rate for the reviewed currency. */
    class NoRate : WithdrawalError("no verified rate")

    /** The rate, fee or balances moved since the card was built, so it has to be built again. */
    class ReviewOutdated(what: String) : WithdrawalError("$what changed since the review")

    /** The flat fee isn't the one reviewed. */
    class FeeChanged(val reviewedUsdMicros: Long, val currentUsdMicros: Long) :
        WithdrawalError("fee changed from $reviewedUsdMicros to $currentUsdMicros USD micros")

    /** The USDC received drops more than [WithdrawalQuoteLanding.DROP_BPS] from the reviewed cents. */
    class QuoteDropped(val reviewedCents: Long, val currentCents: Long) :
        WithdrawalError("receive dropped from $reviewedCents to $currentCents cents")

    /** The amount doesn't fit the balances. */
    class Unplannable(val status: ExecutableStatus, val failure: PreflightFailure?) :
        WithdrawalError("plan is $status${failure?.let { ": $it" }.orEmpty()}")

    /** Less of a currency is held than was reviewed to be sold. */
    class HoldingShort(val from: Mint, val neededQuarks: Long, val heldQuarks: Long) :
        WithdrawalError("need $neededQuarks quarks, hold $heldQuarks")

    /** A sell prices under the server's minimum transfer. */
    class SellBelowMinimum(val from: Mint, val nativeMicros: Long, val minimumMicros: Long) :
        WithdrawalError("sell is $nativeMicros, under $minimumMicros")

    /** The Dollars, with what the sells still to run deliver, don't cover the withdrawal. */
    class DollarsShort(val neededUsdMicros: Long, val heldUsdMicros: Long) :
        WithdrawalError("need $neededUsdMicros USD micros, have $heldUsdMicros")

    /** Another withdrawal to the same owner is pending on the server with no record here. */
    class OtherWithdrawalPending : WithdrawalError("another withdrawal to this owner is pending")

    /** The server failed or cancelled a sell. */
    class SellEnded(val state: SwapState) : WithdrawalError("sell ended $state")

    /** The server failed or cancelled the withdrawal itself. */
    class SendEnded(val state: SwapState) : WithdrawalError("send ended $state")

    /** A kept swap was sent, or may have been, but no read shows it yet. */
    class SwapNotVisible : WithdrawalError("a submitted swap isn't visible yet")

    /** The server's record of a kept swap isn't what was authorised, so it isn't funded. */
    class SwapMismatch : WithdrawalError("the recorded swap differs from the authorised one")

    /** A finalised sell doesn't show in the balances yet. */
    class ProceedsNotVisible : WithdrawalError("converted Dollars aren't visible yet")

    /** An earlier withdrawal stopped before it was sent, so this swipe sent nothing. */
    class StaleAttempt : WithdrawalError("an earlier withdrawal stopped before it was sent")
}

/**
 * Runs a Withdraw v2 swipe: converts balances into Dollars when the review needs it, then sends the
 * Dollars as USDC. Only a withdrawal that finalised on chain is [WithdrawalOutcome.Sent] (Q5).
 *
 * It signs a [WithdrawalAuthorization] and nothing else. Before every sell, and again before the send,
 * it re-reads the rate, fee and balances and prices every sell still to run at its exact quantity. If
 * the authorised quantities no longer cover the authorised debit it stops there: it never resizes, skips
 * or adds a leg (Q1). After a sell finalises it waits for a balance read that includes the proceeds, so
 * neither the next sell nor the send relies on Dollars from before it.
 *
 * Every swap id and funding intent id is kept in [WithdrawalStore] before its swap is submitted (Q2,
 * Q3), and a swap with a kept id is never started again: the server doesn't promise to refuse a second
 * start, and a lookup that finds nothing may only be behind. Such a swap is looked up by both ids, waited
 * on, or funded under the id the server recorded. Until a read settles it the outcome is
 * [WithdrawalOutcome.Pending]. [status] only reads: it never submits or funds (Q17, Q35).
 */
@Singleton
class WithdrawalExecutor @Inject constructor(
    private val transport: WithdrawalTransport,
    private val store: WithdrawalStore,
) {
    private val submitting = AtomicBoolean(false)

    /** Held by whichever submit or status is changing the record. */
    private val mutex = Mutex()

    /** How long to wait between balance reads for converted Dollars to show; tests shorten it. */
    @VisibleForTesting
    internal var settleInterval: Duration = 1.seconds

    /**
     * What is kept for [owner]. The attempt's start time drives the Still Processing clock. An unreadable
     * record may be a withdrawal in flight, so it isn't the same as none.
     */
    suspend fun kept(owner: AccountCluster): StoredWithdrawal = store.read(owner.withdrawalAccount)

    /**
     * Withdraws on [authorization] for the swipe at [swipedAtMillis]. One submit runs at a time: a
     * second one while it runs returns [WithdrawalOutcome.Pending] and sends nothing. A submission
     * delivered again carries on with its kept attempt and start time, or gets its own result back.
     */
    suspend fun submit(
        authorization: WithdrawalAuthorization,
        owner: AccountCluster,
        swipedAtMillis: Long,
    ): WithdrawalOutcome {
        if (!submitting.compareAndSet(false, true)) {
            val running = store.read(owner.withdrawalAccount) as? StoredWithdrawal.Available
            return WithdrawalOutcome.Pending(running?.attempt?.startedAtMillis ?: swipedAtMillis)
        }
        try {
            return mutex.withLock { submitLocked(authorization, owner, swipedAtMillis) }
        } finally {
            submitting.set(false)
        }
    }

    private suspend fun submitLocked(
        authorization: WithdrawalAuthorization,
        owner: AccountCluster,
        swipedAtMillis: Long,
    ): WithdrawalOutcome {
        val account = authorization.account
        val fresh = WithdrawalAttempt(startedAtMillis = swipedAtMillis, authorization = authorization)
        if (owner.withdrawalAccount != account || transport.activeAccount() != account) {
            return fresh.result(WithdrawalFailure.PreSend).outcome(WithdrawalError.AccountChanged(), firstReport = false)
        }
        val stored = when (val read = store.read(account)) {
            is StoredWithdrawal.Unreadable -> return WithdrawalOutcome.Pending(swipedAtMillis, read.cause)
            is StoredWithdrawal.Available -> read
        }
        val kept = stored.attempt
        if (kept != null) {
            return if (kept.authorization == authorization) run(kept, owner) else replaceKept(kept, fresh, owner)
        }
        val earlier = stored.result(authorization.id)
        if (earlier != null &&
            (earlier.failure == null || earlier.completedSells > 0 || earlier.startedAtMillis == swipedAtMillis)
        ) {
            return replay(earlier)
        }
        if (!store.replace(account, expected = null, next = fresh)) {
            return fresh.result(WithdrawalFailure.PreSend).outcome(WithdrawalError.NotKept(), firstReport = true)
        }
        return run(fresh, owner)
    }

    /**
     * What happened to the kept attempt, for Check Status and for a resume after the app was away.
     * Reads only: lookups and a balance reload, never a submit or a fund. An attempt with nothing in
     * flight that never reached its send has stopped, and is reported as that. While a submit runs this
     * reports only a send that finalised.
     */
    suspend fun status(owner: AccountCluster): WithdrawalOutcome {
        while (!mutex.tryLock()) {
            if (submitting.get()) return statusWhileSubmitting(owner)
            delay(STATUS_RETRY)
        }
        try {
            val stored = when (val read = readFor(owner)) {
                is StoredWithdrawal.Unreadable -> return WithdrawalOutcome.Pending(0L, read.cause)
                is StoredWithdrawal.Available -> read
            }
            val attempt = stored.attempt
            if (attempt == null) {
                val unreported = stored.results.lastOrNull { !it.reported } ?: return WithdrawalOutcome.Idle
                return replay(unreported)
            }
            return when (val end = readOnly(attempt, owner)) {
                is Step.End -> finish(end)
                is Step.Wait -> WithdrawalOutcome.Pending(attempt.startedAtMillis, end.cause)
                is Step.Next -> WithdrawalOutcome.Pending(attempt.startedAtMillis)
            }
        } finally {
            mutex.unlock()
        }
    }

    private suspend fun statusWhileSubmitting(owner: AccountCluster): WithdrawalOutcome {
        val stored = when (val read = readFor(owner)) {
            is StoredWithdrawal.Unreadable -> return WithdrawalOutcome.Pending(0L, read.cause)
            is StoredWithdrawal.Available -> read
        }
        val attempt = stored.attempt ?: return WithdrawalOutcome.Idle
        val send = attempt.withdrawal ?: return WithdrawalOutcome.Pending(attempt.startedAtMillis)
        val found = transport.swap(owner, send.swapId).getOrNull()
        return if (found?.id == send.swapId && found.state == SwapState.FINALIZED) {
            finish(Step.End(attempt, failure = null))
        } else {
            WithdrawalOutcome.Pending(attempt.startedAtMillis)
        }
    }

    private suspend fun readFor(owner: AccountCluster): StoredWithdrawal =
        if (transport.activeAccount() == owner.withdrawalAccount) {
            store.read(owner.withdrawalAccount)
        } else {
            StoredWithdrawal.Unreadable(WithdrawalError.AccountChanged())
        }

    /**
     * Ends the attempt a new swipe found in its place. Its result is kept under its own id for [status]
     * to report. The new swipe gets no part of it: it was reviewed on balances the old one may have
     * moved, so it stops with nothing sent.
     */
    private suspend fun replaceKept(
        kept: WithdrawalAttempt,
        fresh: WithdrawalAttempt,
        owner: AccountCluster,
    ): WithdrawalOutcome {
        val end = when (val step = readOnly(kept, owner)) {
            is Step.End -> step
            is Step.Wait -> return WithdrawalOutcome.Pending(kept.startedAtMillis, step.cause)
            is Step.Next -> return WithdrawalOutcome.Pending(kept.startedAtMillis)
        }
        currentCoroutineContext().ensureActive()
        val account = kept.authorization.account
        val moved = end.failure == null || end.attempt.completedSells > 0
        val old = end.attempt.result(end.failure, end.balanceAtOrBelowFee)
        val new = fresh.result(if (moved) WithdrawalFailure.BalanceChanged else WithdrawalFailure.PreSend)
        if (transport.activeAccount() != account || !store.finish(account, end.attempt, old)) {
            return WithdrawalOutcome.Pending(kept.startedAtMillis, WithdrawalError.NotKept())
        }
        store.finish(account, expected = null, result = new.copy(reported = true))
        return new.outcome(WithdrawalError.StaleAttempt(), firstReport = true)
    }

    // region Running an attempt

    private sealed interface Step {
        /** [attempt], as stored, has something further to do. */
        data class Next(val attempt: WithdrawalAttempt) : Step

        /** Nothing more can be done until the server or the wallet shows more. */
        data class Wait(val cause: Throwable?) : Step

        /** It is over: sent when [failure] is null. */
        data class End(
            val attempt: WithdrawalAttempt,
            val failure: WithdrawalFailure?,
            val cause: Throwable? = null,
            val balanceAtOrBelowFee: Boolean = false,
        ) : Step
    }

    private suspend fun run(start: WithdrawalAttempt, owner: AccountCluster): WithdrawalOutcome {
        var attempt = start
        while (true) {
            currentCoroutineContext().ensureActive()
            val last = attempt.sells.lastOrNull()
            val step = when {
                attempt.withdrawal != null -> afterSend(resume(attempt, owner))
                last?.state == WithdrawalSellState.Dispatched -> afterSell(resume(attempt, owner))
                last?.state == WithdrawalSellState.Finalized -> settle(attempt, owner, SETTLE_CHECKS)
                attempt.sells.size < attempt.authorization.sells.size -> startSell(attempt, owner)
                else -> startSend(attempt, owner)
            }
            when (step) {
                is Step.Next -> attempt = step.attempt
                is Step.Wait -> return WithdrawalOutcome.Pending(start.startedAtMillis, step.cause)
                is Step.End -> return finish(step)
            }
        }
    }

    /** As far as [attempt] can be settled by reading alone. */
    private suspend fun readOnly(start: WithdrawalAttempt, owner: AccountCluster): Step {
        var attempt = start
        while (true) {
            val last = attempt.sells.lastOrNull()
            val step = when {
                attempt.withdrawal != null -> afterSend(look(attempt, owner))
                last?.state == WithdrawalSellState.Dispatched -> afterSell(look(attempt, owner))
                last?.state == WithdrawalSellState.Finalized -> settle(attempt, owner, checks = 1)
                else -> Step.End(attempt, WithdrawalFailure.PreSend, WithdrawalError.StaleAttempt())
            }
            if (step !is Step.Next) return step
            attempt = step.attempt
        }
    }

    private suspend fun startSell(attempt: WithdrawalAttempt, owner: AccountCluster): Step {
        val ready = when (val check = check(attempt, owner)) {
            is Check.Ready -> check
            is Check.Stop -> return check.end(attempt)
            is Check.AccountChanged -> return Step.Wait(WithdrawalError.AccountChanged())
        }
        val sell = ready.sells.first()
        val record = WithdrawalSellRecord(
            from = sell.from,
            swapId = SwapId.generate(),
            fundingIntentId = PublicKey.generate().bytes,
            quarks = sell.priced.quarks,
            proceedsUsdMicros = sell.priced.netUsdMicros,
            heldQuarks = sell.heldQuarks,
            dollarsUsdMicros = ready.dollarsUsdMicros,
        )
        val dispatched = attempt.copy(sells = attempt.sells + record)
        if (!store.replace(attempt.authorization.account, attempt, dispatched)) {
            return Step.End(attempt, WithdrawalFailure.PreSend, WithdrawalError.NotKept())
        }
        val error = transport.sell(owner, record.from, sell.priced.amount, record.swapId, record.fundingIntentId)
            .exceptionOrNull()
            ?: return afterSell(await(dispatched, owner))
        return afterRefusal(dispatched, owner, error) ?: afterSell(resume(dispatched, owner))
    }

    private suspend fun startSend(attempt: WithdrawalAttempt, owner: AccountCluster): Step {
        val ready = when (val check = check(attempt, owner)) {
            is Check.Ready -> check
            is Check.Stop -> return check.end(attempt)
            is Check.AccountChanged -> return Step.Wait(WithdrawalError.AccountChanged())
        }
        val terms = attempt.authorization
        val priced = transport.priceWithdrawal(terms.grossUsdMicros, terms.feeUsdMicros, ready.rate)
            .getOrElse { return Step.End(attempt, classifyPricing(it), it) }
        if (transport.activeAccount() != terms.account) return Step.Wait(WithdrawalError.AccountChanged())
        val record = WithdrawalSendRecord(SwapId.generate(), PublicKey.generate().bytes)
        val dispatched = attempt.copy(withdrawal = record)
        if (!store.replace(terms.account, attempt, dispatched)) {
            return Step.End(attempt, WithdrawalFailure.PreSend, WithdrawalError.NotKept())
        }
        val error = transport.withdraw(
            owner = owner,
            priced = priced,
            destination = terms.destination,
            destinationOwner = terms.destinationOwner,
            swapId = record.swapId,
            fundingIntentId = record.fundingIntentId,
        ).exceptionOrNull() ?: return afterSend(await(dispatched, owner))
        return afterRefusal(dispatched, owner, error) ?: afterSend(resume(dispatched, owner))
    }

    /**
     * The end of an attempt whose last swap the server definitely never started, or null when it may
     * have. An answer that refuses the start counts only when neither lookup has the swap.
     */
    private suspend fun afterRefusal(attempt: WithdrawalAttempt, owner: AccountCluster, error: Throwable): Step.End? {
        // The controllers hand cancellation back as a failed result; it isn't an answer.
        currentCoroutineContext().ensureActive()
        val refused = error is WithdrawalTransportError ||
            (error.refusesStart && lookup(attempt.current(), owner) is Lookup.Missing)
        if (!refused) return null
        return Step.End(attempt, classifyRefusal(error, sell = attempt.withdrawal == null), error)
    }

    private suspend fun afterSell(landing: Landing): Step {
        val attempt = landing.attempt
        return when (val state = landing.ended) {
            null -> Step.Wait(landing.cause)
            SwapState.FINALIZED -> mark(attempt, WithdrawalSellState.Finalized)
            else -> Step.End(attempt, WithdrawalFailure.PostSend, WithdrawalError.SellEnded(state))
        }
    }

    private fun afterSend(landing: Landing): Step = when (val state = landing.ended) {
        null -> Step.Wait(landing.cause)
        SwapState.FINALIZED -> Step.End(landing.attempt, failure = null)
        else -> Step.End(landing.attempt, WithdrawalFailure.PostSend, WithdrawalError.SendEnded(state))
    }

    private suspend fun mark(attempt: WithdrawalAttempt, state: WithdrawalSellState): Step {
        val next = attempt.copy(sells = attempt.sells.dropLast(1) + attempt.sells.last().copy(state = state))
        return if (store.replace(attempt.authorization.account, attempt, next)) {
            Step.Next(next)
        } else {
            Step.Wait(WithdrawalError.NotKept())
        }
    }

    /** Reads balances up to [checks] times for the last sell's proceeds. */
    private suspend fun settle(attempt: WithdrawalAttempt, owner: AccountCluster, checks: Int): Step {
        val sell = attempt.sells.last()
        repeat(checks) { index ->
            if (index > 0) delay(settleInterval)
            val refreshed = transport.refreshBalances()
            val held = transport.heldQuarks(sell.from) ?: 0L
            val dollars = transport.dollarsUsdMicros()
            // Checked after the reads: the wallet belongs to whoever is signed in.
            if (transport.activeAccount() != owner.withdrawalAccount) return Step.Wait(WithdrawalError.AccountChanged())
            if (refreshed && sell.settledBy(held, dollars)) return mark(attempt, WithdrawalSellState.Settled)
        }
        return Step.Wait(WithdrawalError.ProceedsNotVisible())
    }

    // endregion

    // region Swaps already sent

    /** Where the attempt's last swap got to: [ended] is a final state, or null when that isn't known. */
    private data class Landing(
        val attempt: WithdrawalAttempt,
        val ended: SwapState?,
        val cause: Throwable? = null,
    )

    private sealed interface Lookup {
        data class Found(val swap: SwapView) : Lookup

        /** Both reads answered and neither has it. It may still turn up. */
        data object Missing : Lookup

        data class Unknown(val cause: Throwable) : Lookup
    }

    private data class SwapIds(val swapId: SwapId, val fundingIntentId: List<Byte>)

    /** The ids of the swap the attempt last wrote down. */
    private fun WithdrawalAttempt.current(): SwapIds =
        withdrawal?.let { SwapIds(it.swapId, it.fundingIntentId) }
            ?: sells.last().let { SwapIds(it.swapId, it.fundingIntentId) }

    /** GetSwap and GetPendingSwaps together: either can be behind the other, so the further one counts. */
    private suspend fun lookup(ids: SwapIds, owner: AccountCluster): Lookup {
        val direct = transport.swap(owner, ids.swapId)
        val pending = transport.pendingSwaps(owner)
        val matches = listOfNotNull(direct.getOrNull()) +
            pending.getOrNull().orEmpty().filter { it.id == ids.swapId || it.fundingIntentId == ids.fundingIntentId }
        if (matches.any { it.id != ids.swapId }) return Lookup.Unknown(WithdrawalError.SwapMismatch())
        matches.maxByOrNull { it.state.progress }?.let { return Lookup.Found(it) }
        val error = direct.exceptionOrNull()?.takeIf { it !is GetSwapError.NotFound } ?: pending.exceptionOrNull()
        return if (error == null) Lookup.Missing else Lookup.Unknown(error)
    }

    /** Where the last swap is now, without waiting for it or changing it. */
    private suspend fun look(attempt: WithdrawalAttempt, owner: AccountCluster): Landing =
        when (val found = lookup(attempt.current(), owner)) {
            is Lookup.Found -> Landing(attempt, found.swap.state.takeIf { it.ended })
            is Lookup.Missing -> Landing(attempt, null, WithdrawalError.SwapNotVisible())
            is Lookup.Unknown -> Landing(attempt, null, found.cause)
        }

    /** Finds the last swap and sees it through, funding it if that is all it lacks. Never starts it. */
    private suspend fun resume(attempt: WithdrawalAttempt, owner: AccountCluster): Landing =
        when (val found = lookup(attempt.current(), owner)) {
            is Lookup.Found -> when {
                found.swap.state.ended -> Landing(attempt, found.swap.state)
                found.swap.state == SwapState.CREATED -> fundRecorded(attempt, owner, found.swap)
                else -> await(attempt, owner)
            }
            is Lookup.Missing -> Landing(attempt, null, WithdrawalError.SwapNotVisible())
            is Lookup.Unknown -> Landing(attempt, null, found.cause)
        }

    private suspend fun await(attempt: WithdrawalAttempt, owner: AccountCluster): Landing {
        val ids = attempt.current()
        val result = transport.awaitFinalized(owner, ids.swapId)
        currentCoroutineContext().ensureActive()
        result.getOrNull()?.let { swap ->
            return Landing(attempt, swap.state.takeIf { swap.id == ids.swapId && it.ended })
        }
        val error = result.exceptionOrNull()
        return Landing(attempt, (error as? SwapError.Terminal)?.state?.takeIf { it.ended }, error)
    }

    /**
     * Funds a swap the server holds CREATED, if its record is exactly what was authorised and the same
     * checks as before a new swap still pass. Anything else leaves it as it is.
     */
    private suspend fun fundRecorded(attempt: WithdrawalAttempt, owner: AccountCluster, created: SwapView): Landing {
        fun unresolved(cause: Throwable) = Landing(attempt, null, cause)
        if (!attempt.authorises(created)) return unresolved(WithdrawalError.SwapMismatch())
        val ready = when (val check = check(attempt, owner)) {
            is Check.Ready -> check
            is Check.Stop -> return unresolved(check.cause)
            is Check.AccountChanged -> return unresolved(WithdrawalError.AccountChanged())
        }
        val terms = attempt.authorization
        val send = attempt.withdrawal != null
        val from = if (send) Mint.usdf else attempt.sells.last().from
        val amount = if (send) {
            transport.priceWithdrawal(terms.grossUsdMicros, terms.feeUsdMicros, ready.rate)
                .getOrElse { return unresolved(it) }.amount
        } else {
            ready.sells.first().priced.amount
        }
        // The balances to settle against are the ones just before it is paid for.
        val rebased = if (send) {
            attempt
        } else {
            val sell = attempt.sells.last().copy(
                proceedsUsdMicros = ready.sells.first().priced.netUsdMicros,
                heldQuarks = ready.sells.first().heldQuarks,
                dollarsUsdMicros = ready.dollarsUsdMicros,
            )
            attempt.copy(sells = attempt.sells.dropLast(1) + sell)
        }
        // It may have moved on during the checks; only a swap that is still CREATED is paid for.
        val again = (lookup(attempt.current(), owner) as? Lookup.Found)?.swap
            ?: return unresolved(WithdrawalError.SwapNotVisible())
        if (again.state.ended) return Landing(attempt, again.state)
        if (again.state != SwapState.CREATED) return await(attempt, owner)
        if (!attempt.authorises(again)) return unresolved(WithdrawalError.SwapMismatch())
        if (transport.activeAccount() != terms.account) return unresolved(WithdrawalError.AccountChanged())
        if (rebased != attempt && !store.replace(terms.account, attempt, rebased)) {
            return unresolved(WithdrawalError.NotKept())
        }
        val error = transport.fund(owner, from, amount, attempt.current().fundingIntentId).exceptionOrNull()
        currentCoroutineContext().ensureActive()
        return if (error == null) await(rebased, owner) else Landing(rebased, null, error)
    }

    /** Whether the server's record of the last swap is the one this attempt signed. */
    private fun WithdrawalAttempt.authorises(swap: SwapView): Boolean {
        val ids = current()
        if (swap.id != ids.swapId || swap.fundingIntentId != ids.fundingIntentId) return false
        if (withdrawal != null) {
            return swap.from == Mint.usdf &&
                swap.withdrawalTo == authorization.destinationOwner &&
                swap.swapQuarks == authorization.netUsdMicros &&
                swap.feeQuarks == authorization.feeUsdMicros
        }
        val sell = sells.last()
        return swap.from == sell.from && swap.to == Mint.usdf && swap.swapQuarks + swap.feeQuarks == sell.quarks
    }

    // endregion

    // region Checks before money moves

    private data class CheckedSell(val from: Mint, val priced: PricedSell, val heldQuarks: Long)

    private sealed interface Check {
        /** The authorised quantities still cover the authorised debit. [sells] are the ones still to run. */
        data class Ready(val rate: Rate, val sells: List<CheckedSell>, val dollarsUsdMicros: Long) : Check

        data class Stop(
            val failure: WithdrawalFailure,
            val cause: Throwable,
            val balanceAtOrBelowFee: Boolean = false,
        ) : Check {
            fun end(attempt: WithdrawalAttempt) = Step.End(attempt, failure, cause, balanceAtOrBelowFee)
        }

        data object AccountChanged : Check
    }

    /** Re-reads everything [attempt] relies on and prices what it has left to do. Changes nothing. */
    private suspend fun check(attempt: WithdrawalAttempt, owner: AccountCluster): Check {
        val terms = attempt.authorization
        val pending = transport.pendingSwaps(owner).getOrElse { return Check.Stop(WithdrawalFailure.PreSend, it) }
        if (pending.any { it.withdrawalTo == terms.destinationOwner && it.id != attempt.withdrawal?.swapId }) {
            return Check.Stop(WithdrawalFailure.PreSend, WithdrawalError.OtherWithdrawalPending())
        }
        if (!transport.refreshBalances()) {
            return Check.Stop(WithdrawalFailure.PreSend, WithdrawalError.BalancesUnavailable())
        }
        val rate = transport.rate(terms.currency)
            ?: return Check.Stop(WithdrawalFailure.StaleRate, WithdrawalError.NoRate())
        val fee = transport.feeUsdMicros()
        val inputs = transport.inputs(rate, fee)
            ?: return Check.Stop(WithdrawalFailure.StaleRate, WithdrawalError.NoRate())
        // First, because then no smaller amount would work either and the tray offers only Done (Q46).
        val plan = inputs.plan(terms.amountMicros)
        if (plan.moneyState != WithdrawalMoneyState.Spendable) {
            val cause = WithdrawalError.Unplannable(plan.status, plan.failure)
            return Check.Stop(WithdrawalFailure.FeeExceedsAmount, cause, balanceAtOrBelowFee = true)
        }
        if (fee != terms.feeUsdMicros) {
            val failure = if (fee >= terms.grossUsdMicros) WithdrawalFailure.FeeExceedsAmount else WithdrawalFailure.StaleRate
            return Check.Stop(failure, WithdrawalError.FeeChanged(terms.feeUsdMicros, fee))
        }
        val cents = inputs.signedNetCents(terms.amountMicros)
        if (WithdrawalQuoteLanding.requiresAccept(terms.netUsdcCents, cents)) {
            return Check.Stop(WithdrawalFailure.StaleRate, WithdrawalError.QuoteDropped(terms.netUsdcCents, cents))
        }

        val done = attempt.completedSells
        val sells = terms.sells.drop(done).map { sell ->
            val held = transport.heldQuarks(sell.from) ?: 0L
            if (held < sell.quarks) {
                val cause = WithdrawalError.HoldingShort(sell.from, sell.quarks, held)
                return Check.Stop(WithdrawalFailure.BalanceChanged, cause)
            }
            val priced = transport.priceSell(sell.from, sell.quarks, rate)
                .getOrElse { return Check.Stop(classifyPricing(it), it) }
            val minimum = WithdrawalMinimumTransfer.minimumMicros(inputs.minorDigits)
            if (priced.nativeMicros < minimum) {
                val cause = WithdrawalError.SellBelowMinimum(sell.from, priced.nativeMicros, minimum)
                return Check.Stop(WithdrawalFailure.BalanceChanged, cause)
            }
            CheckedSell(sell.from, priced, held)
        }
        val dollars = transport.dollarsUsdMicros()
        // The wallet reads above belong to whoever is signed in, so this comes after all of them.
        if (transport.activeAccount() != terms.account) return Check.AccountChanged

        if (done == 0 && dollars < terms.dollarsUsdMicros) {
            val cause = WithdrawalError.DollarsShort(terms.dollarsUsdMicros, dollars)
            return Check.Stop(WithdrawalFailure.BalanceChanged, cause)
        }
        // Until a sell has run, only the Dollars the review showed count towards the debit.
        val available = (if (done == 0) terms.dollarsUsdMicros else dollars) + sells.sumOf { it.priced.netUsdMicros }
        if (available < terms.grossUsdMicros) {
            val failure = if (sells.isEmpty()) WithdrawalFailure.BalanceChanged else WithdrawalFailure.StaleRate
            return Check.Stop(failure, WithdrawalError.DollarsShort(terms.grossUsdMicros, available))
        }
        return Check.Ready(rate, sells, dollars)
    }

    // endregion

    // region Outcomes

    /** Keeps the result in the attempt's place. Whoever does that first reports it; anyone after reads it back. */
    private suspend fun finish(end: Step.End): WithdrawalOutcome {
        // A cancelled swipe has no outcome yet; finishing here would drop the kept ids.
        currentCoroutineContext().ensureActive()
        val attempt = end.attempt
        val account = attempt.authorization.account
        if (transport.activeAccount() != account) {
            return WithdrawalOutcome.Pending(attempt.startedAtMillis, WithdrawalError.AccountChanged())
        }
        val result = attempt.result(end.failure, end.balanceAtOrBelowFee).copy(reported = true)
        if (store.finish(account, attempt, result)) return result.outcome(end.cause, firstReport = true)
        val earlier = (store.read(account) as? StoredWithdrawal.Available)?.result(attempt.authorization.id)
            ?.takeIf { it.startedAtMillis == attempt.startedAtMillis }
        return earlier?.let { replay(it) }
            ?: WithdrawalOutcome.Pending(attempt.startedAtMillis, WithdrawalError.NotKept())
    }

    private suspend fun replay(result: WithdrawalResult): WithdrawalOutcome {
        val first = !result.reported && store.markReported(result.authorization.account, result.authorization.id)
        return result.outcome(cause = null, firstReport = first)
    }

    private fun WithdrawalAttempt.result(failure: WithdrawalFailure?, balanceAtOrBelowFee: Boolean = false) =
        WithdrawalResult(
            authorization = authorization,
            startedAtMillis = startedAtMillis,
            failure = failure,
            completedSells = completedSells,
            balanceAtOrBelowFee = balanceAtOrBelowFee,
        )

    private fun WithdrawalResult.outcome(cause: Throwable?, firstReport: Boolean): WithdrawalOutcome =
        if (failure == null) {
            WithdrawalOutcome.Sent(
                amount = authorization.analyticsAmount(),
                receipt = WithdrawalReceipt(
                    authorizationId = authorization.id,
                    netUsdMicros = authorization.netUsdMicros,
                    netUsdcCents = authorization.netUsdcCents,
                    destination = authorization.destination,
                    destinationOwner = authorization.destinationOwner,
                ),
                firstReport = firstReport,
            )
        } else {
            WithdrawalOutcome.Failed(
                authorizationId = authorization.id,
                failure = failure,
                completedSells = completedSells,
                balanceAtOrBelowFee = balanceAtOrBelowFee,
                amount = authorization.analyticsAmount(),
                cause = cause,
                firstReport = firstReport,
            )
        }

    // endregion

    companion object {
        /** How long after the swipe the UI opens Still Processing (Q14, Q48). */
        const val STILL_PROCESSING_MILLIS = 30_000L

        private const val SETTLE_CHECKS = 5

        private val STATUS_RETRY = 50.milliseconds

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
            error is ComputeVerifiedFiatError.AmountBelowMinimum -> WithdrawalFailure.BalanceChanged
            else -> WithdrawalFailure.PreSend
        }

        /**
         * The class of a refusal for a swap the server never started. 3.6 promises nothing was sent, so
         * only an error raised here before the call gets it; an answer nobody classified is 4.3c (Q13).
         */
        internal fun classifyRefusal(error: Throwable, sell: Boolean): WithdrawalFailure = when {
            error is WithdrawalTransportError -> WithdrawalFailure.PreSend
            error.isStaleRate -> WithdrawalFailure.StaleRate
            error is SwapError.InvalidSwap && error.insufficientBalance -> WithdrawalFailure.BalanceChanged
            // A sell too small for its fee is a leg the balances no longer support; for the send it
            // is the flat fee meeting the amount.
            error is SwapError.Denied && error.amountTooLowForFee ->
                if (sell) WithdrawalFailure.BalanceChanged else WithdrawalFailure.FeeExceedsAmount
            else -> WithdrawalFailure.PostSend
        }

        private val Throwable.isStaleRate: Boolean
            get() = this is ComputeVerifiedFiatError.StaleRate || cause is ComputeVerifiedFiatError.StaleRate ||
                this is SubmitIntentError.StaleState || cause is SubmitIntentError.StaleState

        /** StartSwap's own refusals. Any other error may come from after the swap started. */
        private val Throwable.refusesStart: Boolean
            get() = this is SwapError.Denied || this is SwapError.InvalidSwap ||
                this is SwapError.Signature || this is SwapError.Unrecognized

        private val SwapState.ended: Boolean
            get() = this == SwapState.FINALIZED || this == SwapState.FAILED || this == SwapState.CANCELLED

        /** How far along a state is, to pick between two reads of one swap. */
        private val SwapState.progress: Int
            get() = when (this) {
                SwapState.UNKNOWN -> 0
                SwapState.CREATED -> 1
                SwapState.FUNDING -> 2
                SwapState.FUNDED -> 3
                SwapState.SUBMITTING -> 4
                SwapState.CANCELLING -> 5
                SwapState.FAILED, SwapState.CANCELLED -> 6
                SwapState.FINALIZED -> 7
            }
    }
}
