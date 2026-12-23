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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
    /** Nothing is kept for the withdrawal asked about: it never started. */
    data object Idle : WithdrawalOutcome

    /**
     * The outcome isn't known: swaps are in flight or unanswered, or the record can't be read. [cause]
     * is what stopped the last look, if anything did.
     */
    data class Pending(val startedAtMillis: Long, val cause: Throwable? = null) : WithdrawalOutcome

    /**
     * The withdrawal swiped at [startedAtMillis] finalised on chain. [firstReport] is true until a
     * consumer [acknowledges][WithdrawalExecutor.acknowledge] it, however many calls return it.
     */
    data class Sent(
        val amount: LocalFiat,
        val receipt: WithdrawalReceipt,
        val startedAtMillis: Long,
        val firstReport: Boolean,
    ) : WithdrawalOutcome

    /**
     * The withdrawal stopped. [completedSells] counts conversions into Dollars that finalised for
     * it, which stay in Dollars. [balanceAtOrBelowFee] says the whole balance is at or below the
     * fee, so "Done" is the only action (Q46). [startedAtMillis] and [firstReport] as for [Sent].
     */
    data class Failed(
        val authorizationId: String,
        val failure: WithdrawalFailure,
        val completedSells: Int,
        val balanceAtOrBelowFee: Boolean,
        val amount: LocalFiat,
        val cause: Throwable?,
        val startedAtMillis: Long,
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

    /** The server hasn't said what the flat fee is, which isn't the same as a zero one. */
    class FeeUnavailable : WithdrawalError("no withdrawal fee from the server")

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

    /** A sell's fee isn't the one reviewed, or it delivers less than reviewed. */
    class SellChanged(
        val from: Mint,
        val reviewedUsdMicros: Long,
        val currentUsdMicros: Long,
        val reviewedFeeBps: Int?,
        val currentFeeBps: Int,
    ) : WithdrawalError(
        "sell went from $reviewedUsdMicros at $reviewedFeeBps bps to $currentUsdMicros at $currentFeeBps bps",
    )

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

    /** A sell finalised, but nothing the server answers says whether the Dollars balance includes it yet. */
    class ProceedsUnproven : WithdrawalError("nothing shows the converted Dollars are in the balance")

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
 * or adds a leg (Q1). The transport checks those terms once more as each request goes out, and one that no
 * longer holds is taken back and checked from the start.
 *
 * After a sell finalises it waits for a balance read consistent with the proceeds before going on. That
 * read isn't proof: other Dollars can arrive in the same amount, and the server doesn't say when a
 * finalised swap is in the balance it reports. It is enough to carry on, since what is left to sign is
 * fixed by the authorization. It isn't enough to let go: a new review on Dollars from before the sale would
 * sell again for what was already converted. So once a sell has finalised, an attempt that can't go on
 * stays [WithdrawalOutcome.Pending] unless its own send ended.
 *
 * Every swap id and funding intent id is kept in [WithdrawalStore] before its swap is submitted (Q2,
 * Q3), and a swap with a kept id is never started again: the server doesn't promise to refuse a second
 * start, and a lookup that finds nothing may only be behind. Such a swap is looked up by both ids, waited
 * on, or funded under the id the server recorded. Until a read settles it the outcome is
 * [WithdrawalOutcome.Pending], for good if none ever does. [status] and [reconcile] only read: they
 * never submit or fund (Q17, Q35).
 *
 * A result stays kept under its authorization id, so a review that moved money is never run again, and is
 * returned by [reconcile] until it is both in analytics ([acknowledge]) and shown ([seen]).
 */
@Singleton
class WithdrawalExecutor @Inject constructor(
    private val transport: WithdrawalTransport,
    private val store: WithdrawalStore,
) {
    private val submitting = AtomicBoolean(false)

    /** Held by whichever submit or status is changing the record. */
    private val mutex = Mutex()

    /** Held while a consumer takes an outcome, so two callers with the same one don't both take it. */
    private val delivery = Mutex()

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
        val resumes = kept?.authorization?.id == authorization.id
        // Before the kept attempt: this review may have ended long before that one started.
        stored.result(authorization.id)?.takeIf { it.isFinal }?.let { return replay(it) }
        if (!resumes) stored.result(authorization.id, swipedAtMillis)?.let { return replay(it) }
        if (kept != null) return if (resumes) run(kept, owner) else replaceKept(kept, fresh, owner)
        if (!store.replace(account, expected = null, next = fresh)) {
            return fresh.result(WithdrawalFailure.PreSend).outcome(WithdrawalError.NotKept(), firstReport = true)
        }
        return run(fresh, owner)
    }

    /**
     * What happened to the withdrawal on [authorizationId], for Check Status. Reads only: lookups, never a
     * submit or a fund. An attempt with nothing in flight that never sold or sent has stopped, and is
     * reported as that; one that sold and never sent is pending. While a submit runs this reports only a send that
     * finalised. It never answers with another authorization's outcome: when a different attempt is kept
     * it is pending until that one settles, whose own result waits for [reconcile].
     */
    suspend fun status(owner: AccountCluster, authorizationId: String): WithdrawalOutcome =
        reading(owner, whileSubmitting = { statusWhileSubmitting(owner, authorizationId) }) { stored ->
            val attempt = stored.attempt
            if (attempt?.authorization?.id == authorizationId) return@reading settled(attempt, owner)
            stored.result(authorizationId)?.let { return@reading replay(it) }
            when (val other = attempt?.let { settled(it, owner) }) {
                is WithdrawalOutcome.Pending -> other
                else -> WithdrawalOutcome.Idle
            }
        }

    /**
     * The account's outcome still to be delivered, for a resume that no longer knows which authorization it
     * was waiting on: the kept attempt's, or else the oldest result that isn't both
     * [acknowledged][acknowledge] and [seen]. Reads only, as [status] does. The outcome names its own
     * authorization; mark it [seen] once it is shown, then call again for the next one.
     */
    suspend fun reconcile(owner: AccountCluster): WithdrawalOutcome =
        reading(owner, whileSubmitting = { runningOutcome(owner) }) { stored ->
            stored.attempt?.let { settled(it, owner) }
                ?: stored.undelivered?.let { replay(it) }
                ?: WithdrawalOutcome.Idle
        }

    /**
     * Keeps that a screen has shown the outcome of [authorizationId] for the swipe at [startedAtMillis], so
     * [reconcile] stops returning it. True only for the first call.
     */
    suspend fun seen(owner: AccountCluster, authorizationId: String, startedAtMillis: Long): Boolean =
        store.mark(owner.withdrawalAccount, authorizationId, startedAtMillis, WithdrawalDelivery.Seen)

    /**
     * Hands an outcome to [consume], for analytics, then keeps that it was taken. Nothing happens, and it returns false,
     * when the outcome of [authorizationId] for the swipe at [startedAtMillis] was already taken. A process
     * that dies between the two leaves it unacknowledged, so it is delivered again rather than lost.
     */
    suspend fun acknowledge(
        owner: AccountCluster,
        authorizationId: String,
        startedAtMillis: Long,
        consume: () -> Unit,
    ): Boolean = delivery.withLock {
        val account = owner.withdrawalAccount
        val result = (store.read(account) as? StoredWithdrawal.Available)?.result(authorizationId, startedAtMillis)
        if (result?.reported == true) return@withLock false
        consume()
        if (result != null) store.mark(account, authorizationId, startedAtMillis, WithdrawalDelivery.Reported)
        true
    }

    /** Runs [read] on what is kept for [owner] once nothing else is changing it, or [whileSubmitting] during a submit. */
    private suspend fun reading(
        owner: AccountCluster,
        whileSubmitting: suspend () -> WithdrawalOutcome,
        read: suspend (StoredWithdrawal.Available) -> WithdrawalOutcome,
    ): WithdrawalOutcome {
        while (!mutex.tryLock()) {
            if (submitting.get()) return whileSubmitting()
            delay(STATUS_RETRY)
        }
        try {
            return when (val stored = readFor(owner)) {
                is StoredWithdrawal.Unreadable -> WithdrawalOutcome.Pending(0L, stored.cause)
                is StoredWithdrawal.Available -> read(stored)
            }
        } finally {
            mutex.unlock()
        }
    }

    /** Where [attempt] ended, as far as reading can tell. */
    private suspend fun settled(attempt: WithdrawalAttempt, owner: AccountCluster): WithdrawalOutcome =
        when (val end = readOnly(attempt, owner)) {
            is Step.End -> finish(end)
            is Step.Wait -> WithdrawalOutcome.Pending(attempt.startedAtMillis, end.cause)
            is Step.Next, is Step.Recheck -> WithdrawalOutcome.Pending(attempt.startedAtMillis)
        }

    /** [reconcile] while a submit runs: that submit returns its own outcome, so there is nothing to recover yet. */
    private suspend fun runningOutcome(owner: AccountCluster): WithdrawalOutcome =
        when (val stored = readFor(owner)) {
            is StoredWithdrawal.Unreadable -> WithdrawalOutcome.Pending(0L, stored.cause)
            is StoredWithdrawal.Available ->
                stored.attempt?.let { WithdrawalOutcome.Pending(it.startedAtMillis) } ?: WithdrawalOutcome.Idle
        }

    private suspend fun statusWhileSubmitting(owner: AccountCluster, authorizationId: String): WithdrawalOutcome {
        val stored = when (val read = readFor(owner)) {
            is StoredWithdrawal.Unreadable -> return WithdrawalOutcome.Pending(0L, read.cause)
            is StoredWithdrawal.Available -> read
        }
        val attempt = stored.attempt
        if (attempt?.authorization?.id != authorizationId) {
            return stored.result(authorizationId)?.let { replay(it) }
                ?: attempt?.let { WithdrawalOutcome.Pending(it.startedAtMillis) }
                ?: WithdrawalOutcome.Idle
        }
        val pending = WithdrawalOutcome.Pending(attempt.startedAtMillis)
        if (attempt.withdrawal == null) return pending
        val found = lookup(attempt, owner) as? Lookup.Found ?: return pending
        return if (found.swap.state == SwapState.FINALIZED) finish(Step.End(attempt, failure = null)) else pending
    }

    private suspend fun readFor(owner: AccountCluster): StoredWithdrawal =
        if (transport.activeAccount() == owner.withdrawalAccount) {
            store.read(owner.withdrawalAccount)
        } else {
            StoredWithdrawal.Unreadable(WithdrawalError.AccountChanged())
        }

    /**
     * Ends the attempt a new swipe found in its place. Its result is kept under its own id for [status]
     * and [reconcile] to report. The new swipe gets no part of it: it was reviewed on balances the old one may have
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
            is Step.Next, is Step.Recheck -> return WithdrawalOutcome.Pending(kept.startedAtMillis)
        }
        currentCoroutineContext().ensureActive()
        val account = kept.authorization.account
        val moved = end.failure == null || end.attempt.completedSells > 0
        val old = end.attempt.result(end.failure, end.balanceAtOrBelowFee)
        val new = fresh.result(if (moved) WithdrawalFailure.BalanceChanged else WithdrawalFailure.PreSend)
        if (transport.activeAccount() != account || !store.finish(account, end.attempt, old)) {
            return WithdrawalOutcome.Pending(kept.startedAtMillis, WithdrawalError.NotKept())
        }
        store.finish(account, expected = null, result = new)
        return new.outcome(WithdrawalError.StaleAttempt(), firstReport = true)
    }

    // region Running an attempt

    private sealed interface Step {
        /** [attempt], as stored, has something further to do. */
        data class Next(val attempt: WithdrawalAttempt) : Step

        /** Its last swap was stopped for [cause] before it went out. [attempt], as stored, is back without it. */
        data class Recheck(val attempt: WithdrawalAttempt, val cause: Throwable) : Step

        /** Nothing more can be done until the server or the wallet shows more. */
        data class Wait(val cause: Throwable?) : Step

        /** It is over: sent when [failure] is null. */
        data class End(
            val attempt: WithdrawalAttempt,
            val failure: WithdrawalFailure?,
            val cause: Throwable? = null,
            val balanceAtOrBelowFee: Boolean = false,
        ) : Step

        /**
         * This step, or a wait when it would let go of a finalised sell whose Dollars may not be in the
         * balance yet. A send that ended doesn't wait: it was only signed with those Dollars in the balance.
         */
        fun held(): Step =
            if (this is End && failure != null && attempt.completedSells > 0 && cause !is WithdrawalError.SendEnded) {
                Wait(cause)
            } else {
                this
            }
    }

    private suspend fun run(start: WithdrawalAttempt, owner: AccountCluster): WithdrawalOutcome {
        var attempt = start
        var rechecks = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val last = attempt.sells.lastOrNull()
            val step = when {
                attempt.withdrawal != null -> afterSend(resume(attempt, owner))
                last?.state == WithdrawalSellState.Dispatched -> afterSell(resume(attempt, owner))
                last?.state == WithdrawalSellState.Finalized -> settle(attempt, owner)
                attempt.sells.size < attempt.authorization.sells.size -> startSell(attempt, owner)
                else -> startSend(attempt, owner)
            }
            val settled = if (step is Step.Recheck && rechecks++ == MAX_RECHECKS) {
                Step.End(step.attempt, classifyPricing(step.cause), step.cause)
            } else {
                step
            }
            when (val next = settled.held()) {
                is Step.Next -> attempt = next.attempt
                is Step.Recheck -> attempt = next.attempt
                is Step.Wait -> return WithdrawalOutcome.Pending(start.startedAtMillis, next.cause)
                is Step.End -> return finish(next)
            }
        }
    }

    /** As far as [start] can be settled by reading alone. */
    private suspend fun readOnly(start: WithdrawalAttempt, owner: AccountCluster): Step {
        var attempt = start
        while (true) {
            val last = attempt.sells.lastOrNull()
            val step = when {
                attempt.withdrawal != null -> afterSend(look(attempt, owner))
                last?.state == WithdrawalSellState.Dispatched -> afterSell(look(attempt, owner))
                attempt.completedSells > 0 -> Step.Wait(WithdrawalError.ProceedsUnproven())
                else -> Step.End(attempt, WithdrawalFailure.PreSend, WithdrawalError.StaleAttempt())
            }
            if (step !is Step.Next) return step.held()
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
            from = sell.approved.from,
            swapId = SwapId.generate(),
            fundingIntentId = PublicKey.generate().bytes,
            quarks = sell.approved.quarks,
            proceedsUsdMicros = sell.priced.netUsdMicros,
            heldQuarks = sell.heldQuarks,
            dollarsUsdMicros = ready.dollarsUsdMicros,
        )
        val dispatched = attempt.copy(sells = attempt.sells + record)
        if (!recorded(attempt, dispatched)) {
            return Step.End(attempt, WithdrawalFailure.PreSend, WithdrawalError.NotKept())
        }
        stoppedBeforeDispatch(attempt, dispatched)?.let { return it }
        val error = transport.sell(owner, sell.approved, record.swapId, record.fundingIntentId)
            .exceptionOrNull()
            ?: return afterSell(await(dispatched, owner))
        if (error is WithdrawalTransportError) return neverSent(attempt, dispatched, error)
        return afterRefusal(dispatched, owner, error) ?: afterSell(resume(dispatched, owner))
    }

    private suspend fun startSend(attempt: WithdrawalAttempt, owner: AccountCluster): Step {
        val ready = when (val check = check(attempt, owner)) {
            is Check.Ready -> check
            is Check.Stop -> return check.end(attempt)
            is Check.AccountChanged -> return Step.Wait(WithdrawalError.AccountChanged())
        }
        val terms = attempt.authorization
        val send = ApprovedSend(terms.grossUsdMicros, terms.feeUsdMicros, ready.rate)
        // Priced again as it goes out. This one is so an amount that can't be signed never gets a record.
        transport.priceWithdrawal(send.grossUsdMicros, send.feeUsdMicros, send.rate)
            .onFailure { return Step.End(attempt, classifyPricing(it), it) }
        if (transport.activeAccount() != terms.account) return Step.Wait(WithdrawalError.AccountChanged())
        val record = WithdrawalSendRecord(SwapId.generate(), PublicKey.generate().bytes)
        val dispatched = attempt.copy(withdrawal = record)
        if (!recorded(attempt, dispatched)) {
            return Step.End(attempt, WithdrawalFailure.PreSend, WithdrawalError.NotKept())
        }
        stoppedBeforeDispatch(attempt, dispatched)?.let { return it }
        val error = transport.withdraw(
            owner = owner,
            send = send,
            destination = terms.destination,
            destinationOwner = terms.destinationOwner,
            swapId = record.swapId,
            fundingIntentId = record.fundingIntentId,
        ).exceptionOrNull() ?: return afterSend(await(dispatched, owner))
        if (error is WithdrawalTransportError) return neverSent(attempt, dispatched, error)
        return afterRefusal(dispatched, owner, error) ?: afterSend(resume(dispatched, owner))
    }

    /**
     * Writes [dispatched] down before it goes out. Cancelling can't interrupt it: a write that lands after its
     * caller gave up would leave a swap to wait on that was never sent.
     */
    private suspend fun recorded(attempt: WithdrawalAttempt, dispatched: WithdrawalAttempt): Boolean =
        withContext(NonCancellable) { store.replace(attempt.authorization.account, attempt, dispatched) }

    /**
     * Writing the record suspends, so the account and the caller are checked once more before [dispatched]
     * goes out. Null when it may.
     */
    private suspend fun stoppedBeforeDispatch(attempt: WithdrawalAttempt, dispatched: WithdrawalAttempt): Step? {
        val account = attempt.authorization.account
        if (currentCoroutineContext().isActive && transport.activeAccount() == account) return null
        return neverSent(attempt, dispatched, WithdrawalTransportError.AccountChanged())
    }

    /**
     * Puts back [attempt] for a swap that was recorded and then provably never sent, so it isn't waited on.
     * Unless the account changed, what stopped it is left to a fresh [check] to classify.
     */
    private suspend fun neverSent(
        attempt: WithdrawalAttempt,
        dispatched: WithdrawalAttempt,
        error: WithdrawalTransportError,
    ): Step {
        val undone = withContext(NonCancellable) {
            store.replace(attempt.authorization.account, expected = dispatched, next = attempt)
        }
        currentCoroutineContext().ensureActive()
        return when {
            error is WithdrawalTransportError.AccountChanged -> Step.Wait(WithdrawalError.AccountChanged())
            !undone -> Step.Wait(WithdrawalError.NotKept())
            else -> Step.Recheck(attempt, (error as? WithdrawalTransportError.NotDispatched)?.cause ?: error)
        }
    }

    /**
     * The end of an attempt whose last swap the server definitely never started, or null when it may
     * have. An answer that refuses the start counts only when neither lookup has the swap.
     */
    private suspend fun afterRefusal(attempt: WithdrawalAttempt, owner: AccountCluster, error: Throwable): Step.End? {
        // The controllers hand cancellation back as a failed result; it isn't an answer.
        currentCoroutineContext().ensureActive()
        if (!error.refusesStart || lookup(attempt, owner) !is Lookup.Missing) return null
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

    /**
     * Reads balances a few times for ones the last sell's proceeds could be in. Both accounts have to be
     * listed: a missing one would read as sold out, or as no Dollars.
     */
    private suspend fun settle(attempt: WithdrawalAttempt, owner: AccountCluster): Step {
        val sell = attempt.sells.last()
        repeat(SETTLE_CHECKS) { index ->
            if (index > 0) delay(settleInterval)
            val holdings = transport.holdings(owner).getOrNull()
            if (transport.activeAccount() != owner.withdrawalAccount) return Step.Wait(WithdrawalError.AccountChanged())
            if (holdings != null && holdings.lists(sell.from) && holdings.lists(Mint.usdf) &&
                sell.settledBy(holdings.heldQuarks(sell.from), holdings.dollarsUsdMicros)
            ) {
                return mark(attempt, WithdrawalSellState.Settled)
            }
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

    /**
     * The attempt's last swap by GetSwap and GetPendingSwaps together: either can be behind the other, so
     * the further one counts. Every record either returns has to be the swap this attempt signed, and two
     * final ones have to agree; otherwise nothing is known.
     */
    private suspend fun lookup(attempt: WithdrawalAttempt, owner: AccountCluster): Lookup {
        val ids = attempt.current()
        val direct = transport.swap(owner, ids.swapId)
        val pending = transport.pendingSwaps(owner)
        val matches = listOfNotNull(direct.getOrNull()) +
            pending.getOrNull().orEmpty().filter { it.id == ids.swapId || it.fundingIntentId == ids.fundingIntentId }
        val conflicting = matches.map { it.state }.filter { it.ended }.distinct().size > 1
        if (conflicting || matches.any { !attempt.authorises(it) }) {
            return Lookup.Unknown(WithdrawalError.SwapMismatch())
        }
        matches.maxByOrNull { it.state.progress }?.let { return Lookup.Found(it) }
        val error = direct.exceptionOrNull()?.takeIf { it !is GetSwapError.NotFound } ?: pending.exceptionOrNull()
        return if (error == null) Lookup.Missing else Lookup.Unknown(error)
    }

    /** Where the last swap is now, without waiting for it or changing it. */
    private suspend fun look(attempt: WithdrawalAttempt, owner: AccountCluster): Landing =
        when (val found = lookup(attempt, owner)) {
            is Lookup.Found -> Landing(attempt, found.swap.state.takeIf { it.ended })
            is Lookup.Missing -> Landing(attempt, null, WithdrawalError.SwapNotVisible())
            is Lookup.Unknown -> Landing(attempt, null, found.cause)
        }

    /** Finds the last swap and sees it through, funding it if that is all it lacks. Never starts it. */
    private suspend fun resume(attempt: WithdrawalAttempt, owner: AccountCluster): Landing =
        when (val found = lookup(attempt, owner)) {
            is Lookup.Found -> when {
                found.swap.state.ended -> Landing(attempt, found.swap.state)
                found.swap.state == SwapState.CREATED -> fundRecorded(attempt, owner)
                else -> await(attempt, owner)
            }
            is Lookup.Missing -> Landing(attempt, null, WithdrawalError.SwapNotVisible())
            is Lookup.Unknown -> Landing(attempt, null, found.cause)
        }

    private suspend fun await(attempt: WithdrawalAttempt, owner: AccountCluster): Landing {
        val result = transport.awaitFinalized(owner, attempt.current().swapId)
        currentCoroutineContext().ensureActive()
        result.getOrNull()?.let { swap ->
            if (!attempt.authorises(swap)) return Landing(attempt, null, WithdrawalError.SwapMismatch())
            return Landing(attempt, swap.state.takeIf { it.ended })
        }
        val error = result.exceptionOrNull()
        // A final state comes back as an error without the record it belongs to, so that is read first.
        return if (error is SwapError.Terminal) look(attempt, owner) else Landing(attempt, null, error)
    }

    /**
     * Funds a swap the server holds CREATED, whose record [lookup] matched to what was authorised, if the same
     * checks as before a new swap still pass. Anything else leaves it as it is.
     */
    private suspend fun fundRecorded(attempt: WithdrawalAttempt, owner: AccountCluster): Landing {
        fun unresolved(cause: Throwable) = Landing(attempt, null, cause)
        val ready = when (val check = check(attempt, owner)) {
            is Check.Ready -> check
            is Check.Stop -> return unresolved(check.cause)
            is Check.AccountChanged -> return unresolved(WithdrawalError.AccountChanged())
        }
        val terms = attempt.authorization
        val send = attempt.withdrawal != null
        val debit = if (send) {
            ApprovedSend(terms.grossUsdMicros, terms.feeUsdMicros, ready.rate)
        } else {
            ready.sells.first().approved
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
        val again = when (val found = lookup(attempt, owner)) {
            is Lookup.Found -> found.swap
            is Lookup.Missing -> return unresolved(WithdrawalError.SwapNotVisible())
            is Lookup.Unknown -> return unresolved(found.cause)
        }
        if (again.state.ended) return Landing(attempt, again.state)
        if (again.state != SwapState.CREATED) return await(attempt, owner)
        if (transport.activeAccount() != terms.account) return unresolved(WithdrawalError.AccountChanged())
        if (rebased != attempt && !store.replace(terms.account, attempt, rebased)) {
            return unresolved(WithdrawalError.NotKept())
        }
        // Writing suspends, so once more. The record stays: the server has this swap.
        currentCoroutineContext().ensureActive()
        if (transport.activeAccount() != terms.account) {
            return Landing(rebased, null, WithdrawalError.AccountChanged())
        }
        val error = transport.fund(owner, debit, attempt.current().fundingIntentId).exceptionOrNull()
        currentCoroutineContext().ensureActive()
        return when (error) {
            null -> await(rebased, owner)
            is WithdrawalTransportError.AccountChanged -> Landing(rebased, null, WithdrawalError.AccountChanged())
            is WithdrawalTransportError.NotDispatched -> Landing(rebased, null, error.cause)
            else -> Landing(rebased, null, error)
        }
    }

    /** Whether the server's record of the last swap is the one this attempt signed. */
    private fun WithdrawalAttempt.authorises(swap: SwapView): Boolean {
        val ids = current()
        if (swap.id != ids.swapId || swap.fundingIntentId != ids.fundingIntentId) return false
        if (withdrawal != null) {
            return swap.from == Mint.usdf &&
                swap.to == Mint.usdc &&
                swap.withdrawalTo == authorization.destinationOwner &&
                swap.swapQuarks == authorization.netUsdMicros &&
                swap.feeQuarks == authorization.feeUsdMicros
        }
        val sell = sells.last()
        return swap.from == sell.from && swap.to == Mint.usdf && swap.withdrawalTo == null &&
            swap.swapQuarks == sell.quarks && swap.feeQuarks == 0L
    }

    // endregion

    // region Checks before money moves

    private data class CheckedSell(val approved: ApprovedSell, val priced: PricedSell, val heldQuarks: Long)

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
        val holdings = transport.holdings(owner).getOrElse {
            currentCoroutineContext().ensureActive()
            return Check.Stop(WithdrawalFailure.PreSend, WithdrawalError.BalancesUnavailable())
        }
        val rate = transport.rate(terms.currency)
            ?: return Check.Stop(WithdrawalFailure.StaleRate, WithdrawalError.NoRate())
        val fee = transport.feeUsdMicros()
            ?: return Check.Stop(WithdrawalFailure.PreSend, WithdrawalError.FeeUnavailable())
        val inputs = transport.valued(holdings, rate, fee)
            ?: return Check.Stop(WithdrawalFailure.StaleRate, WithdrawalError.NoRate())
        // First, because then no smaller amount would work either and the tray offers only Done (Q46).
        val plan = inputs.plan(terms.amountMicros)
        if (plan.moneyState != WithdrawalMoneyState.Spendable) {
            // A balance nobody could price may be worth more than the fee.
            if (inputs.unpriced.isNotEmpty()) {
                return Check.Stop(WithdrawalFailure.StaleRate, ComputeVerifiedFiatError.StaleRate())
            }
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
        val minimum = WithdrawalMinimumTransfer.minimumMicros(inputs.minorDigits)
        val remaining = terms.sells.drop(done)
        remaining.forEach { sell ->
            val held = holdings.heldQuarks(sell.from)
            if (held < sell.quarks) {
                val cause = WithdrawalError.HoldingShort(sell.from, sell.quarks, held)
                return Check.Stop(WithdrawalFailure.BalanceChanged, cause)
            }
        }
        val prices = transport.priceSells(remaining.associate { it.from to it.quarks }, rate)
        val sells = remaining.map { sell ->
            val priced = prices.getValue(sell.from).getOrElse { return Check.Stop(classifyPricing(it), it) }
            val approved = ApprovedSell(
                from = sell.from,
                quarks = sell.quarks,
                proceedsUsdMicros = sell.proceedsUsdMicros,
                sellFeeBps = sell.sellFeeBps,
                minimumNativeMicros = minimum,
                rate = rate,
                feeUsdMicros = fee,
            )
            // Dollars that turned up since don't make up for a row that changed: the card showed this one.
            approved.mismatch(priced)?.let { return Check.Stop(classifyPricing(it), it) }
            CheckedSell(approved, priced, holdings.heldQuarks(sell.from))
        }
        val dollars = holdings.dollarsUsdMicros
        // Last, after every read: someone else may have signed in meanwhile.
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

    /** Keeps the result in the attempt's place, unreported. Whoever comes second reads the first one's back. */
    private suspend fun finish(end: Step.End): WithdrawalOutcome {
        // A cancelled swipe has no outcome yet; finishing here would drop the kept ids.
        currentCoroutineContext().ensureActive()
        val attempt = end.attempt
        val account = attempt.authorization.account
        if (transport.activeAccount() != account) {
            return WithdrawalOutcome.Pending(attempt.startedAtMillis, WithdrawalError.AccountChanged())
        }
        val result = attempt.result(end.failure, end.balanceAtOrBelowFee)
        if (store.finish(account, attempt, result)) return result.outcome(end.cause, firstReport = true)
        val earlier = (store.read(account) as? StoredWithdrawal.Available)
            ?.result(attempt.authorization.id, attempt.startedAtMillis)
        return earlier?.let { replay(it) }
            ?: WithdrawalOutcome.Pending(attempt.startedAtMillis, WithdrawalError.NotKept())
    }

    private fun replay(result: WithdrawalResult): WithdrawalOutcome =
        result.outcome(cause = null, firstReport = !result.reported)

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
                startedAtMillis = startedAtMillis,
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
                startedAtMillis = startedAtMillis,
                firstReport = firstReport,
            )
        }

    // endregion

    companion object {
        /** How long after the swipe the UI opens Still Processing (Q14, Q48). */
        const val STILL_PROCESSING_MILLIS = 30_000L

        private const val SETTLE_CHECKS = 5

        /** How many debits stopped at dispatch a run checks again before it gives up. */
        private const val MAX_RECHECKS = 2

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

        /** The class of a failure to price a debit at its approved terms, before anything for it was submitted. */
        internal fun classifyPricing(error: Throwable): WithdrawalFailure = when {
            error.isStaleRate -> WithdrawalFailure.StaleRate
            error is WithdrawalError.SellChanged || error is WithdrawalError.FeeChanged -> WithdrawalFailure.StaleRate
            error is ComputeVerifiedFiatError.AmountBelowMinimum || error is WithdrawalError.SellBelowMinimum ->
                WithdrawalFailure.BalanceChanged
            else -> WithdrawalFailure.PreSend
        }

        /**
         * The class of the server's refusal to start a swap. 3.6 promises nothing was sent, so no answer
         * gets it: one nobody classified is 4.3c (Q13).
         */
        internal fun classifyRefusal(error: Throwable, sell: Boolean): WithdrawalFailure = when {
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
