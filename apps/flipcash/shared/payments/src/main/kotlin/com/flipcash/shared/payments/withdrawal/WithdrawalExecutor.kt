package com.flipcash.shared.payments.withdrawal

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
import com.flipcash.app.tokens.Rational
import com.getcode.opencode.internal.extensions.fractionDigits
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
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

    /** A sell is worth less than one minor unit of the display currency, which the server won't take. */
    class SellBelowMinimum(val from: Mint, val soldUsdMicros: Long, val minorDigits: Int) :
        WithdrawalError("sell is $soldUsdMicros USD micros, under one unit at $minorDigits digits")

    /** Selling the reviewed quantity now would push [figure] above what the review showed. */
    class SellExceedsReview(val from: Mint, val figure: ReviewFigure) :
        WithdrawalError("$figure would be more than the review showed")

    /**
     * The signed amount of a sell has fewer decimals than its worth, and would show [signedUnits] minor units
     * for a sale that was checked at [checkedUnits].
     */
    class SellMisstated(val from: Mint, val checkedUnits: Long, val signedUnits: Long) :
        WithdrawalError("sell would be signed as $signedUnits minor units, checked at $checkedUnits")

    /**
     * The record of a sell that went out doesn't say what fee it was signed at, or can't be right. Nothing shows
     * the review's conversion fee held, so nothing after it goes out, not even the send.
     */
    class SellFeeUnknown(val from: Mint) : WithdrawalError("no usable record of what a sell was charged")

    /** A sell's fee is higher than the one reviewed, or it delivers less than reviewed. */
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

    /** An earlier withdrawal of this account has no known end: a new one isn't started over it. */
    class EarlierUnresolved : WithdrawalError("an earlier withdrawal is still processing")

    /** The server failed or cancelled a sell. */
    class SellEnded(val state: SwapState) : WithdrawalError("sell ended $state")

    /** The server failed or cancelled the withdrawal itself. */
    class SendEnded(val state: SwapState) : WithdrawalError("send ended $state")

    /** A kept swap was sent, or may have been, but no read shows it yet. */
    class SwapNotVisible : WithdrawalError("a submitted swap isn't visible yet")

    /** The server's record of a kept swap isn't what was authorised, so it isn't funded. */
    class SwapMismatch : WithdrawalError("the recorded swap differs from the authorised one")

    /** A sell finalised, but the server hasn't been shown to credit it before reporting it final. */
    class ProceedsUnproven : WithdrawalError("a converted sell isn't shown final under the signed terms")

    /** Withdrawals that need a sale are paused, so nothing was sold or paid for. */
    class ConversionsPaused : WithdrawalError("withdrawals that convert balances are paused")

    /** An earlier withdrawal stopped before it was sent, so this swipe sent nothing. */
    class StaleAttempt : WithdrawalError("an earlier withdrawal stopped before it was sent")

    /**
     * A sale read back as final in the last two minutes may not show its Dollars in the balances yet, so this swipe
     * sold and sent nothing. It is not a changed rate, fee or balance: [ReviewOutdated] says those.
     */
    class CreditLag : WithdrawalError("an earlier sale's Dollars may not show yet")
}

/**
 * Runs a Withdraw v2 swipe: converts balances into Dollars when the review needs it, then sends the
 * Dollars as USDC. Only a withdrawal that finalised on chain is [WithdrawalOutcome.Sent] (Q5).
 *
 * It signs a [WithdrawalAuthorization] and nothing else. Before every sell, and again before the send,
 * it re-reads the rate, fee and balances and prices every sell still to run at its exact quantity. If
 * the rate isn't the reviewed one, or the authorised quantities no longer cover the authorised debit, it
 * stops there: it never resizes, skips or adds a leg (Q1), and only a new review can take a new rate. The
 * transport checks those terms once more as each request goes out, and one that no longer holds is taken
 * back and checked from the start.
 *
 * A sell counts only once the server has shown it final under exactly the terms signed ([prove]), and is shown so
 * again before every balance read after it ([check]). That says the Dollars were credited, not that the vaults
 * already list them: a read can lag. How far a balance moved is never proof: a deposit of the same amount looks
 * the same. It holds only on a server that [WithdrawalSettlementTrust] vouches for, and the app does. Under a trust that doesn't, a withdrawal that
 * needs a sell stops before the first one ([availability]), a sell or send left CREATED for one isn't paid
 * for, and an attempt with a finalised sell stays [WithdrawalOutcome.Pending] unless its send finalised:
 * letting go would let a new review, on Dollars from before the sale, sell again for what was already
 * converted. With every sell proven, an attempt that can't go on ends as a partial conversion, unless its
 * record can't say what a sell was charged ([WithdrawalError.SellFeeUnknown]). Proven Dollars don't tell, so
 * that one stays pending under its ids too.
 *
 * Once a sell is proven, Dollars still short of what the next step needs are read again, up to
 * [BALANCE_RECHECKS] times a [BALANCE_RECHECK_INTERVAL] apart, only where the balances alone can explain the
 * shortage ([Check.Stop.waitsForBalance]). Waiting sells nothing, submits nothing and moves no price.
 *
 * Every swap id and funding intent id is kept in [WithdrawalStore] before its swap is submitted (Q2,
 * Q3), and a swap with a kept id is never started again: the server doesn't promise to refuse a second
 * start, and a lookup that finds nothing may only be behind. Such a swap is looked up by both ids, waited
 * on, or funded under the id the server recorded. Until a read settles it the outcome is
 * [WithdrawalOutcome.Pending]. [status] and [reconcile] never submit or fund (Q17, Q35).
 *
 * A swap neither lookup has is let go when the record says that its funding was never signed, and the attempt
 * ends as a failure. The server may still start it later, but [WithdrawalStore.allowFunding] is asked before
 * anything is signed, and refuses from then on. One whose funding may be signed, or whose record doesn't say, is
 * waited on for good if no read ever settles it.
 *
 * A result stays kept under its authorization id, so a review that moved money is never run again, and is
 * returned by [reconcile] until it is both in analytics ([acknowledge]) and shown ([seen]).
 */
@Singleton
class WithdrawalExecutor @Inject constructor(
    private val transport: WithdrawalTransport,
    private val store: WithdrawalStore,
    private val trust: WithdrawalSettlementTrust = WithdrawalSettlementTrust.Attested,
    private val pause: WithdrawalPause = WithdrawalPause.Delay,
    private val clock: WithdrawalClock = WithdrawalClock.System,
) {
    private val submitting = AtomicBoolean(false)

    /** Held by whichever submit or status is changing the record. */
    private val mutex = Mutex()

    /** Held while a consumer takes an outcome, so two callers with the same one don't both take it. */
    private val delivery = Mutex()

    /**
     * What a new withdrawal can draw on. A review with sells submitted while this is
     * [WithdrawalAvailability.DollarsOnly] ends with [WithdrawalError.ConversionsPaused] and sells nothing.
     */
    fun availability(): WithdrawalAvailability =
        if (trust.attested()) WithdrawalAvailability.All else WithdrawalAvailability.DollarsOnly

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
        // The note on how the review was read is for this swipe alone; it is not part of what is kept.
        val fresh = WithdrawalAttempt(startedAtMillis = swipedAtMillis, authorization = authorization.copy(readOverAttempt = false))
        val unsent = fresh.result(WithdrawalFailure.PreSend)
        if (owner.withdrawalAccount != account) return unsent.outcome(WithdrawalError.AccountChanged(), firstReport = false)
        val stored = when (val read = store.read(account)) {
            is StoredWithdrawal.Unreadable -> return WithdrawalOutcome.Pending(swipedAtMillis, read.cause)
            is StoredWithdrawal.Available -> read
        }
        val kept = stored.attempt
        val resumes = kept?.authorization?.id == authorization.id
        if (ended(owner)) {
            // This swipe may have sent something when it was first delivered, and that isn't for this session to say.
            return if (resumes || stored.result(authorization.id) != null) {
                WithdrawalOutcome.Pending(kept?.startedAtMillis ?: swipedAtMillis, WithdrawalError.AccountChanged())
            } else {
                unsent.outcome(WithdrawalError.AccountChanged(), firstReport = false)
            }
        }
        // Before the kept attempt: this review may have ended long before that one started.
        stored.result(authorization.id)?.takeIf { it.isFinal }?.let { return replay(it) }
        if (!resumes) stored.result(authorization.id, swipedAtMillis)?.let { return replay(it) }
        if (kept != null) return if (resumes) run(kept, owner) else replaceKept(kept, fresh, owner)
        if (authorization.readOverAttempt && authorization.sells.isNotEmpty()) {
            // Read while an attempt's sale was open, and that attempt has ended since: the balances behind this
            // review may not show what it sold, so selling for it could sell that again.
            // That attempt moved money, so this ends on the balance-changed screen with nothing sold or sent.
            val refused = fresh.result(WithdrawalFailure.BalanceChanged)
            store.finish(account, expected = null, result = refused)
            if (ended(owner)) return refused.outcome(WithdrawalError.AccountChanged(), firstReport = false)
            return refused.outcome(WithdrawalError.StaleAttempt(), firstReport = true)
        }
        if (!store.replace(account, expected = null, next = fresh)) {
            if (ended(owner)) return unsent.outcome(WithdrawalError.AccountChanged(), firstReport = false)
            return unsent.outcome(WithdrawalError.NotKept(), firstReport = true)
        }
        return run(fresh, owner)
    }

    /**
     * Whether the session [owner] came from is over. A swipe asks after everything it waits for, and then neither
     * sends nor reads anything more. Signing the same account back in doesn't bring its session back.
     *
     * A lookup that isn't part of a swipe is [readOnly]. It goes by the account, since whoever asks may still hold
     * the cluster of that account's last session.
     */
    private fun ended(owner: AccountCluster, readOnly: Boolean = false): Boolean =
        if (readOnly) transport.activeAccount() != owner.withdrawalAccount else !transport.isSignedIn(owner)

    /**
     * What happened to the withdrawal on [authorizationId], for Check Status. Lookups, never a submit or a
     * fund, and the kept attempt isn't rewritten with what they find, except to let go of a swap neither of them
     * has. An attempt with nothing in
     * flight that never sent has stopped, and is reported as that, unless a sell's Dollars aren't proven yet:
     * then it is pending. While a submit runs this reports only a send that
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
     * [acknowledged][acknowledge] and [seen]. Never submits or funds, as [status] doesn't. The outcome names its own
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
            is Step.End -> finish(end, kept = attempt)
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
        val found = lookup(attempt, owner, readOnly = true) as? Lookup.Found ?: return pending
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
        val step = readOnly(kept, owner, swiping = true)
        if (ended(owner)) return WithdrawalOutcome.Pending(kept.startedAtMillis, WithdrawalError.AccountChanged())
        val end = when (step) {
            is Step.End -> step
            is Step.Wait -> return WithdrawalOutcome.Pending(kept.startedAtMillis, step.cause)
            is Step.Next, is Step.Recheck -> return WithdrawalOutcome.Pending(kept.startedAtMillis)
        }
        currentCoroutineContext().ensureActive()
        val account = kept.authorization.account
        val moved = end.failure == null || end.attempt.completedSells > 0
        val old = end.attempt.result(end.failure, end.balanceAtOrBelowFee)
        val new = fresh.result(if (moved) WithdrawalFailure.BalanceChanged else WithdrawalFailure.PreSend)
        if (!store.finish(account, kept, old, unrecordedSales(end.attempt, sent = end.failure == null))) {
            return WithdrawalOutcome.Pending(kept.startedAtMillis, WithdrawalError.NotKept())
        }
        store.finish(account, expected = null, result = new)
        // Both results are kept unreported, so the session signed in now delivers them.
        if (ended(owner)) return WithdrawalOutcome.Pending(fresh.startedAtMillis, WithdrawalError.AccountChanged())
        return new.outcome(WithdrawalError.StaleAttempt(), firstReport = true)
    }

    // region Running an attempt

    private sealed interface Step {
        /**
         * [attempt], as stored, has something further to do. [vaults] is what [prove] read after its sale was
         * shown final, for the check that follows to use as its first balance read.
         */
        data class Next(val attempt: WithdrawalAttempt, val vaults: Map<Mint, Long>? = null) : Step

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
         * balance yet.
         */
        fun held(): Step =
            if (this is End && failure != null && attempt.firstUnproven >= 0) Wait(cause) else this
    }

    private suspend fun run(start: WithdrawalAttempt, owner: AccountCluster): WithdrawalOutcome {
        val over = WithdrawalOutcome.Pending(start.startedAtMillis, WithdrawalError.AccountChanged())
        var attempt = start
        var rechecks = 0
        // The vaults the last proof read, for the one step that follows it.
        var proofRead: Map<Mint, Long>? = null
        if (ended(owner)) return over
        while (true) {
            currentCoroutineContext().ensureActive()
            val last = attempt.sells.lastOrNull()
            val unknownFee = attempt.unknownFee()
            val step = when {
                attempt.isReleased -> afterLetGo(attempt)
                attempt.withdrawal != null -> afterSend(resume(attempt, owner))
                last?.state == WithdrawalSellState.Dispatched -> afterSell(resume(attempt, owner))
                attempt.firstUnproven >= 0 -> prove(attempt, owner)
                unknownFee != null -> Step.Wait(unknownFee)
                attempt.isMixed && !trust.attested() ->
                    Step.End(attempt, WithdrawalFailure.PreSend, WithdrawalError.ConversionsPaused())
                attempt.sells.size < attempt.authorization.sells.size -> startSell(attempt, owner, proofRead)
                else -> startSend(attempt, owner, proofRead)
            }
            proofRead = null
            // Whatever the step came to, what is kept is left for the next session to look up.
            if (ended(owner)) return over
            val settled = if (step is Step.Recheck && rechecks++ == MAX_RECHECKS) {
                Step.End(step.attempt, classifyPricing(step.cause), step.cause)
            } else {
                step
            }
            when (val next = settled.held()) {
                is Step.Next -> {
                    attempt = next.attempt
                    proofRead = next.vaults
                }
                is Step.Recheck -> attempt = next.attempt
                is Step.Wait -> return WithdrawalOutcome.Pending(start.startedAtMillis, next.cause)
                is Step.End -> {
                    val outcome = finish(next)
                    // Kept unreported if the session ended meanwhile, so the next one delivers it.
                    return if (ended(owner)) over else outcome
                }
            }
        }
    }

    /**
     * As far as [start] can be settled by reading alone. What it finds on the way isn't written down, except that
     * a swap neither lookup has was let go. With
     * [swiping] a swipe is waiting on it, so it stops when that swipe's session does.
     */
    private suspend fun readOnly(start: WithdrawalAttempt, owner: AccountCluster, swiping: Boolean = false): Step {
        var attempt = start
        while (true) {
            val last = attempt.sells.lastOrNull()
            val unknownFee = attempt.unknownFee()
            val step = when {
                attempt.isReleased -> afterLetGo(attempt)
                attempt.withdrawal != null -> afterSend(look(attempt, owner, readOnly = !swiping))
                last?.state == WithdrawalSellState.Dispatched ->
                    afterSell(look(attempt, owner, readOnly = !swiping), keep = false)
                attempt.firstUnproven >= 0 -> prove(attempt, owner, keep = false, readOnly = !swiping)
                unknownFee != null -> Step.Wait(unknownFee)
                else -> Step.End(attempt, WithdrawalFailure.PreSend, WithdrawalError.StaleAttempt())
            }
            if (step !is Step.Next) return step.held()
            attempt = step.attempt
        }
    }

    private suspend fun startSell(
        attempt: WithdrawalAttempt,
        owner: AccountCluster,
        proofRead: Map<Mint, Long>? = null,
    ): Step {
        val ready = when (val check = checkAfterSales(attempt, owner, proofRead = proofRead)) {
            is Check.Ready -> check
            is Check.Stop -> return check.end(attempt)
            is Check.Hold -> return Step.Wait(check.cause)
        }
        val sell = checkNotNull(ready.sell)
        val record = WithdrawalSellRecord(
            from = sell.approved.from,
            swapId = SwapId.generate(),
            fundingIntentId = PublicKey.generate().bytes,
            quarks = sell.approved.quarks,
            proceedsUsdMicros = sell.priced.netUsdMicros,
            heldQuarks = sell.heldQuarks,
            dollarsUsdMicros = ready.dollarsUsdMicros,
            soldUsdMicros = sell.priced.soldUsdMicros,
            funding = WithdrawalSwapFunding.NotSigned,
        )
        val dispatched = attempt.copy(sells = attempt.sells + record)
        if (!recorded(attempt, dispatched)) {
            return Step.End(attempt, WithdrawalFailure.PreSend, WithdrawalError.NotKept())
        }
        stoppedBeforeDispatch(attempt, dispatched, owner)?.let { return it }
        val signed = SignedSale(dispatched, mayBePaid = false)
        val mayFund = suspend { mayFund(dispatched) }
        val error = transport.sell(owner, sell.approved, record.swapId, record.fundingIntentId, mayFund, signed::keep)
            .exceptionOrNull()
            ?: return afterSell(await(signed.attempt, owner))
        // Whatever is stored under these ids now, it isn't known to be this sale, so they are kept.
        if (error is WithdrawalTransportError.NotKept) return Step.Wait(WithdrawalError.NotKept())
        if (error is WithdrawalTransportError) return neverSent(attempt, signed.attempt, error)
        if (error is SubmitIntentError.Withheld || ended(owner)) return Step.Wait(withheld(owner))
        return afterRefusal(signed.attempt, owner, error) ?: afterSell(resume(signed.attempt, owner))
    }

    private suspend fun startSend(
        attempt: WithdrawalAttempt,
        owner: AccountCluster,
        proofRead: Map<Mint, Long>? = null,
    ): Step {
        val ready = when (val check = checkAfterSales(attempt, owner, proofRead = proofRead)) {
            is Check.Ready -> check
            is Check.Stop -> return check.end(attempt)
            is Check.Hold -> return Step.Wait(check.cause)
        }
        val terms = attempt.authorization
        val send = ready.approvedSend(terms)
            ?: return Step.End(attempt, WithdrawalFailure.StaleRate, WithdrawalError.ReviewOutdated("rate"))
        // Priced again as it goes out. This one is so an amount that can't be signed never gets a record.
        transport.priceWithdrawal(send)
            .onFailure { return Step.End(attempt, classifyPricing(it), it) }
        if (ended(owner)) return Step.Wait(WithdrawalError.AccountChanged())
        val record = WithdrawalSendRecord(
            SwapId.generate(), PublicKey.generate().bytes, send.grossUsdMicros, WithdrawalSwapFunding.NotSigned,
        )
        val dispatched = attempt.copy(withdrawal = record)
        // The funding read decides, in the write that records the send, whether the sales it follows were shown.
        val sentAt = clock.nowMillis()
        if (!recorded(attempt, dispatched) { WithdrawalCreditLag.atSend(sentAt, ready.dollarsUsdMicros, it).next }) {
            return Step.End(attempt, WithdrawalFailure.PreSend, WithdrawalError.NotKept())
        }
        stoppedBeforeDispatch(attempt, dispatched, owner)?.let { return it }
        val error = transport.withdraw(
            owner = owner,
            send = send,
            destination = terms.destination,
            destinationOwner = terms.destinationOwner,
            swapId = record.swapId,
            fundingIntentId = record.fundingIntentId,
            mayFund = { mayFund(dispatched) },
        ).exceptionOrNull() ?: return afterSend(await(dispatched, owner))
        if (error is WithdrawalTransportError) return neverSent(attempt, dispatched, error)
        // The swap is created, so not paying for it leaves it where it is. It isn't one that was never sent.
        if (error is SubmitIntentError.Withheld || ended(owner)) return Step.Wait(withheld(owner))
        return afterRefusal(dispatched, owner, error) ?: afterSend(resume(dispatched, owner))
    }

    /**
     * Writes [dispatched] down before it goes out. Cancelling can't interrupt it: a write that lands after its
     * caller gave up would leave a swap to wait on that was never sent.
     */
    private suspend fun recorded(
        attempt: WithdrawalAttempt,
        dispatched: WithdrawalAttempt,
        lag: (List<WithdrawalLagSale>) -> List<WithdrawalLagSale> = { it },
    ): Boolean =
        withContext(NonCancellable) { store.replace(attempt.authorization.account, attempt, dispatched, lag) }

    /** Whether the funding of [attempt]'s swap in flight may be signed. Every payment for a swap asks this. */
    private suspend fun mayFund(attempt: WithdrawalAttempt): Boolean =
        store.allowFunding(attempt.authorization.account, attempt)

    /** Why a swap the server holds wasn't paid for: [owner]'s session is over, or the record didn't allow it. */
    private fun withheld(owner: AccountCluster): WithdrawalError =
        if (ended(owner)) WithdrawalError.AccountChanged() else WithdrawalError.NotKept()

    /**
     * [attempt], as stored, while its last sell goes out. The price can move after that was written, and later
     * sells are held to what this one is really charged, so [keep] writes down the price about to be signed.
     *
     * With [mayBePaid] an earlier funding under the same ids may have gone through at the price on record, and
     * nothing the server says about this one tells which was charged. So the one with the higher fee is kept.
     */
    private inner class SignedSale(attempt: WithdrawalAttempt, private val mayBePaid: Boolean) {
        var attempt: WithdrawalAttempt = attempt
            private set

        /** Whether the record, still the one this swipe wrote and under the same ids, now covers [priced]. */
        suspend fun keep(priced: PricedSell): Boolean {
            val sale = attempt.sells.last()
            val signed = if (mayBePaid && (sale.feeUsdMicros ?: return false) > priced.feeUsdMicros) {
                attempt
            } else {
                attempt.copy(
                    sells = attempt.sells.dropLast(1) +
                        sale.copy(proceedsUsdMicros = priced.netUsdMicros, soldUsdMicros = priced.soldUsdMicros),
                )
            }
            return recorded(attempt, signed).also { if (it) attempt = signed }
        }
    }

    /**
     * Writing the record suspends, so the session and the caller are checked once more before [dispatched]
     * goes out. Null when it may.
     */
    private suspend fun stoppedBeforeDispatch(
        attempt: WithdrawalAttempt,
        dispatched: WithdrawalAttempt,
        owner: AccountCluster,
    ): Step? {
        if (currentCoroutineContext().isActive && !ended(owner)) return null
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
     * have. An answer that refuses the start counts only when neither lookup has the swap and it is let go.
     */
    private suspend fun afterRefusal(attempt: WithdrawalAttempt, owner: AccountCluster, error: Throwable): Step.End? {
        // The controllers hand cancellation back as a failed result; it isn't an answer.
        currentCoroutineContext().ensureActive()
        if (!error.refusesStart || lookup(attempt, owner) !is Lookup.Missing) return null
        val released = letGo(attempt, owner).attempt.takeIf { it.isReleased } ?: return null
        return Step.End(released, classifyRefusal(error, sell = attempt.withdrawal == null), error)
    }

    /**
     * The end of an attempt whose last swap was let go. Nothing was signed for it and nothing will be, so there is
     * nothing left to read, whether that was just now or before the app was killed. A record that says it was let go
     * and doesn't also say that nothing was signed contradicts itself, and is kept.
     */
    private fun afterLetGo(attempt: WithdrawalAttempt): Step {
        val cause = WithdrawalError.SwapNotVisible()
        val clear = attempt.legs.filter { it.funding.released } == listOfNotNull(attempt.inFlight) &&
            attempt.inFlight?.funding?.isLetGo == true
        return if (clear) Step.End(attempt, WithdrawalFailure.PostSend, cause) else Step.Wait(cause)
    }

    private suspend fun afterSell(landing: Landing, keep: Boolean = true): Step {
        val attempt = landing.attempt
        return when (val state = landing.ended) {
            null -> if (attempt.isReleased) afterLetGo(attempt) else Step.Wait(landing.cause)
            SwapState.FINALIZED -> mark(attempt, attempt.sells.lastIndex, WithdrawalSellState.Finalized, keep)
            else -> Step.End(attempt, WithdrawalFailure.PostSend, WithdrawalError.SellEnded(state))
        }
    }

    private fun afterSend(landing: Landing): Step = when (val state = landing.ended) {
        null -> if (landing.attempt.isReleased) afterLetGo(landing.attempt) else Step.Wait(landing.cause)
        SwapState.FINALIZED -> Step.End(landing.attempt, failure = null)
        else -> Step.End(landing.attempt, WithdrawalFailure.PostSend, WithdrawalError.SendEnded(state))
    }

    /** [attempt] with the sell at [index] in [state], written down first when [keep] is set. */
    private suspend fun mark(attempt: WithdrawalAttempt, index: Int, state: WithdrawalSellState, keep: Boolean): Step {
        val sells = attempt.sells.mapIndexed { at, sell -> if (at == index) sell.copy(state = state) else sell }
        val next = attempt.copy(sells = sells)
        // The credit-lag hold's record of a sale is written in the same edit as the first read of it as FINALIZED.
        val finalized = state == WithdrawalSellState.Finalized && attempt.sells[index].state != state
        val lagSale = if (finalized) lagSale(attempt, index) else null
        val written = !keep || store.replace(attempt.authorization.account, attempt, next) { held ->
            if (lagSale == null) held else held.filterNot { it.id == lagSale.id } + lagSale
        }
        return if (written) {
            Step.Next(next)
        } else {
            Step.Wait(WithdrawalError.NotKept())
        }
    }

    /**
     * The credit-lag records an attempt ends with: a sale read back as final without being written down (a read
     * that only looks, as a status check or a restart does) is recorded as the attempt is finished, so ending
     * can't drop the sale's hold. Not when the attempt [sent]: the send's write already settled each sale's record
     * ([WithdrawalCreditLag.atSend]), and writing one back would hold the next review for a sale already paid.
     */
    @OptIn(ExperimentalStdlibApi::class)
    private fun unrecordedSales(attempt: WithdrawalAttempt, sent: Boolean): (List<WithdrawalLagSale>) -> List<WithdrawalLagSale> = { held ->
        if (sent) held else held + attempt.sells.indices
            .filter { attempt.sells[it].state != WithdrawalSellState.Dispatched }
            .map { lagSale(attempt, it) }
            .filter { sale -> held.none { it.id == sale.id } }
    }

    /**
     * What the credit-lag hold keeps of the sale at [index], read back FINALIZED just now. Every sale of a swipe
     * is stamped with the Dollars that swipe was planned over, and the higher of the two figures the sale was
     * priced at is what its Dollars are expected to add: a sale signed twice may have been paid at either.
     */
    @OptIn(ExperimentalStdlibApi::class)
    private fun lagSale(attempt: WithdrawalAttempt, index: Int): WithdrawalLagSale {
        val sale = attempt.sells[index]
        val approved = attempt.authorization.sells.getOrNull(index)?.takeIf { it.from == sale.from }
        return WithdrawalLagSale(
            id = sale.swapId.value.toByteArray().toHexString(),
            finalizedAtMs = clock.nowMillis(),
            dollarsBefore = attempt.authorization.plannedDollarsUsdMicros ?: attempt.sells.first().dollarsUsdMicros,
            expectedDelivered = maxOf(sale.proceedsUsdMicros, approved?.proceedsUsdMicros ?: sale.proceedsUsdMicros),
        )
    }

    /**
     * Records that the first finalised sell not yet proven was read back from the server as FINALIZED under
     * exactly the terms that were signed, and that the vaults could be read after that answer. That is all
     * [WithdrawalSellState.Proven] says: it doesn't say those vaults show the sale's Dollars, which a read may
     * still lag behind.
     *
     * On an [attested][WithdrawalSettlementTrust] server the credit is committed before the swap reads as
     * FINALIZED, so a balance asked for after that answer includes it. The vault read made here is the first
     * balance read of the check that follows ([Step.Next.vaults]), and [check] reads every completed sale's swap
     * again before each later one, so a withdrawal is only ever funded from a balance read that followed such
     * an answer. One look, never a retry: whatever isn't shown leaves the attempt waiting.
     */
    private suspend fun prove(
        attempt: WithdrawalAttempt,
        owner: AccountCluster,
        keep: Boolean = true,
        readOnly: Boolean = false,
    ): Step {
        if (!trust.attested()) return Step.Wait(WithdrawalError.ProceedsUnproven())
        val index = attempt.firstUnproven
        val sell = attempt.sells[index]
        val swap = transport.swap(owner, sell.swapId).getOrElse {
            currentCoroutineContext().ensureActive()
            return Step.Wait(it)
        }
        if (!sell.matches(swap)) return Step.Wait(WithdrawalError.SwapMismatch())
        if (swap.state != SwapState.FINALIZED) return Step.Wait(WithdrawalError.ProceedsUnproven())
        if (ended(owner, readOnly)) return Step.Wait(WithdrawalError.AccountChanged())
        // What the next check reads: the Dollars, every token it still has to sell, and the one just sold, which
        // has to be a vault the server tracks too.
        val needed = attempt.authorization.sells.drop(attempt.completedSells)
            .mapTo(mutableSetOf(Mint.usdf, sell.from)) { it.from }
        val vaults = transport.vaults(owner, needed, readOnly).getOrElse {
            currentCoroutineContext().ensureActive()
            return Step.Wait(it)
        }
        if (ended(owner, readOnly)) return Step.Wait(WithdrawalError.AccountChanged())
        return when (val marked = mark(attempt, index, WithdrawalSellState.Proven, keep)) {
            is Step.Next -> marked.copy(vaults = vaults)
            else -> marked
        }
    }

    /**
     * Reads every completed sale's swap again and holds unless each is FINALIZED under exactly the terms signed.
     * It runs before every balance read in [check], so a balance read that is trusted to include a sale's Dollars
     * always started after the server said that sale was final. Null when every sale is shown.
     */
    private suspend fun unprovenSale(attempt: WithdrawalAttempt, owner: AccountCluster): Check.Hold? {
        attempt.sells.forEach { sell ->
            if (sell.state == WithdrawalSellState.Dispatched) return@forEach
            if (!trust.attested()) return Check.Hold(WithdrawalError.ProceedsUnproven())
            val swap = transport.swap(owner, sell.swapId).getOrElse {
                currentCoroutineContext().ensureActive()
                return Check.Hold(it)
            }
            if (!sell.matches(swap)) return Check.Hold(WithdrawalError.SwapMismatch())
            if (swap.state != SwapState.FINALIZED) return Check.Hold(WithdrawalError.ProceedsUnproven())
        }
        return null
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

        /** Both reads answered and neither has it. It may still turn up, so only [letGo] ends it. */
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
    private suspend fun lookup(attempt: WithdrawalAttempt, owner: AccountCluster, readOnly: Boolean = false): Lookup {
        val ids = attempt.current()
        val direct = transport.swap(owner, ids.swapId)
        if (ended(owner, readOnly)) return Lookup.Unknown(WithdrawalError.AccountChanged())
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

    /**
     * Gives up on the last swap, which neither lookup has. [Landing.attempt] is then the record with that written
     * down. It is [attempt] when its funding may have been signed, or the record doesn't say or couldn't be changed.
     */
    private suspend fun letGo(attempt: WithdrawalAttempt, owner: AccountCluster, readOnly: Boolean = false): Landing {
        if (ended(owner, readOnly)) return Landing(attempt, null, WithdrawalError.AccountChanged())
        val released = withContext(NonCancellable) { store.letGo(attempt.authorization.account, attempt) }
        return Landing(released ?: attempt, null, WithdrawalError.SwapNotVisible())
    }

    /** Where the last swap is now, without waiting for it. One neither lookup has is [let go][letGo] if it can be. */
    private suspend fun look(attempt: WithdrawalAttempt, owner: AccountCluster, readOnly: Boolean = false): Landing =
        when (val found = lookup(attempt, owner, readOnly)) {
            is Lookup.Found -> Landing(attempt, found.swap.state.takeIf { it.ended })
            is Lookup.Missing -> letGo(attempt, owner, readOnly)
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
            is Lookup.Missing -> letGo(attempt, owner)
            is Lookup.Unknown -> Landing(attempt, null, found.cause)
        }

    private suspend fun await(attempt: WithdrawalAttempt, owner: AccountCluster): Landing {
        if (ended(owner)) return Landing(attempt, null, WithdrawalError.AccountChanged())
        val result = transport.awaitFinalized(owner, attempt.current().swapId)
        currentCoroutineContext().ensureActive()
        if (ended(owner)) return Landing(attempt, null, WithdrawalError.AccountChanged())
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
     * checks as before a new swap still pass. Anything else leaves it as it is, and so does a withdrawal with a
     * sell while those are paused, or with one whose Dollars aren't proven.
     */
    private suspend fun fundRecorded(attempt: WithdrawalAttempt, owner: AccountCluster): Landing {
        fun unresolved(cause: Throwable) = Landing(attempt, null, cause)
        if (attempt.isMixed && !trust.attested()) return unresolved(WithdrawalError.ConversionsPaused())
        if (attempt.firstUnproven >= 0) return unresolved(WithdrawalError.ProceedsUnproven())
        // Funding a swap that exists is the one place a swipe doesn't wait: its answer is Pending either way.
        val ready = when (val check = checkAfterSales(attempt, owner, wait = false)) {
            is Check.Ready -> check
            is Check.Stop -> return unresolved(check.cause)
            is Check.Hold -> return unresolved(check.cause)
        }
        val terms = attempt.authorization
        val debit = when (attempt.withdrawal) {
            null -> checkNotNull(ready.sell).approved
            else -> {
                // The recorded swap is for the send it was signed at, which the Dollars held now still have to cover.
                val signed = attempt.withdrawal?.sendUsdMicros ?: terms.grossUsdMicros
                if ((ready.sendUsdMicros ?: 0L) < signed) return unresolved(WithdrawalError.ReviewOutdated("send"))
                ready.approvedSend(terms, signed) ?: return unresolved(WithdrawalError.ReviewOutdated("rate"))
            }
        }
        // It may have moved on during the checks; only a swap that is still CREATED is paid for.
        val again = when (val found = lookup(attempt, owner)) {
            is Lookup.Found -> found.swap
            is Lookup.Missing -> return letGo(attempt, owner)
            is Lookup.Unknown -> return unresolved(found.cause)
        }
        if (again.state.ended) return Landing(attempt, again.state)
        if (again.state != SwapState.CREATED) return await(attempt, owner)
        currentCoroutineContext().ensureActive()
        if (ended(owner)) return unresolved(WithdrawalError.AccountChanged())
        val signed = SignedSale(attempt, mayBePaid = true)
        val mayFund = suspend { mayFund(attempt) }
        val error = transport.fund(owner, debit, attempt.current().fundingIntentId, mayFund, signed::keep).exceptionOrNull()
        if (error is WithdrawalTransportError && signed.attempt != attempt) {
            // Nothing was signed at this price, so the record goes back to what it was, which has any before it.
            if (!recorded(signed.attempt, attempt)) return Landing(signed.attempt, null, WithdrawalError.NotKept())
        }
        currentCoroutineContext().ensureActive()
        return when (error) {
            null -> await(signed.attempt, owner)
            is WithdrawalTransportError.AccountChanged -> unresolved(WithdrawalError.AccountChanged())
            is WithdrawalTransportError.NotKept -> unresolved(WithdrawalError.NotKept())
            is WithdrawalTransportError.NotDispatched -> unresolved(error.cause)
            is WithdrawalTransportError -> unresolved(error)
            is SubmitIntentError.Withheld -> Landing(signed.attempt, null, withheld(owner))
            else -> Landing(signed.attempt, null, error)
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
                swap.swapQuarks == (withdrawal.sendUsdMicros ?: authorization.grossUsdMicros) - authorization.feeUsdMicros &&
                swap.feeQuarks == authorization.feeUsdMicros
        }
        return sells.last().matches(swap)
    }

    /** Whether [swap] is the server's record of exactly this sell: a reserve trade into Dollars, with no fee. */
    private fun WithdrawalSellRecord.matches(swap: SwapView): Boolean =
        swap.id == swapId && swap.fundingIntentId == fundingIntentId && swap.reserve &&
            swap.from == from && swap.to == Mint.usdf && swap.withdrawalTo == null &&
            swap.swapQuarks == quarks && swap.feeQuarks == 0L

    // endregion

    // region Checks before money moves

    /** The send [Check.Ready] approves: [sendUsdMicros] of Dollars, signed in the display currency at [Check.Ready.rate]. */
    private fun Check.Ready.approvedSend(
        terms: WithdrawalAuthorization,
        sendUsdMicros: Long? = this.sendUsdMicros,
    ): ApprovedSend? {
        val send = sendUsdMicros ?: return null
        val usdRate = Rational.fromRate(rate.fx)?.takeIf { rate.fx == terms.fx } ?: return null
        // The amount typed is signed only when the send is that amount in quarks; a send net of fees signs what it is worth.
        val native = WithdrawalPricing.signedNativeMicros(send, terms.amountMicros, usdRate)
        return ApprovedSend(send, native, terms.feeUsdMicros, rate)
    }

    private data class CheckedSell(val approved: ApprovedSell, val priced: PricedSell, val heldQuarks: Long)

    private sealed interface Check {
        /** The authorised quantities still cover the authorised debit. [sell] is the next one to run, if any is left. */
        data class Ready(
            val rate: Rate,
            val sell: CheckedSell?,
            val dollarsUsdMicros: Long,
            /** The Dollars the send takes, fee included, as [WithdrawalApproval] reads them now; null when there is none to say. */
            val sendUsdMicros: Long? = null,
        ) : Check

        data class Stop(
            val failure: WithdrawalFailure,
            val cause: Throwable,
            val balanceAtOrBelowFee: Boolean = false,
            /**
             * The Dollars are short after a sale, and nothing else changed: no fee, rate, quote, holding or price,
             * which stop earlier. A wallet that is behind the sale can still make this up.
             */
            val waitsForBalance: Boolean = false,
        ) : Check {
            fun end(attempt: WithdrawalAttempt) = Step.End(attempt, failure, cause, balanceAtOrBelowFee)
        }

        /** Neither: [cause] has to be settled before anything more can be done or given up. */
        data class Hold(val cause: Throwable) : Check
    }

    /**
     * Names the first sell sent whose record can't say what it was charged: the fee is missing, is more than the
     * whole sale was reviewed at, or is more than can be added up. Whether a fee that is only higher than the one
     * reviewed still goes ahead is not asked here: the swipe's own rules ([WithdrawalApproval]) say. Null when
     * every record says.
     */
    private fun WithdrawalAttempt.unknownFee(): WithdrawalError.SellFeeUnknown? {
        var left = Long.MAX_VALUE - (authorization.reviewedFeesUsdMicros ?: Long.MAX_VALUE)
        sells.forEachIndexed { index, sell ->
            val fee = sell.feeUsdMicros
            val reviewedSale = authorization.sells.getOrNull(index)?.soldUsdMicros
            if (fee == null || reviewedSale == null || fee > reviewedSale || fee > left) {
                return WithdrawalError.SellFeeUnknown(sell.from)
            }
            left -= fee
        }
        return null
    }

    /**
     * Re-reads everything [attempt] relies on and prices what it has left to do. Changes nothing, and reads no
     * further once [owner]'s session is over.
     */
    private suspend fun check(
        attempt: WithdrawalAttempt,
        owner: AccountCluster,
        proofRead: Map<Mint, Long>? = null,
        waitEnded: Boolean = false,
    ): Check {
        val terms = attempt.authorization
        val done = attempt.completedSells
        val remaining = terms.sells.drop(done)
        // Also with nothing left to sell: the send then relies on what the last sale was charged.
        attempt.unknownFee()?.let { return Check.Hold(it) }
        if (terms.reviewedFeesUsdMicros == null) {
            return Check.Stop(WithdrawalFailure.StaleRate, WithdrawalError.ReviewOutdated("conversion fee"))
        }
        val over = Check.Hold(WithdrawalError.AccountChanged())
        if (ended(owner)) return over
        // Before any balance is read: a sale's Dollars are only expected in a read that started after the server
        // said that sale was final, and that holds for every read here. The one [proofRead] came with already
        // followed such an answer, so it isn't asked again.
        if (proofRead == null) unprovenSale(attempt, owner)?.let { return it }
        if (ended(owner)) return over
        // Any withdrawal this account has pending to the same owner blocks this one, whatever its amount and
        // whether or not this device has a record of it. Only the swap this attempt recorded is exempt, and
        // [lookup] has matched or will match it to the authorised terms before anything is paid for it. A
        // list that can't be read blocks too. The protocol's transaction service documents GetPendingSwaps
        // (ocp_transaction_service.proto, lines 91-93) as the swaps "pending client actions", which include the
        // swaps that still need funding: it is a client-side action to take, not an atomic reservation and not
        // a complete list of what the server holds for the owner. So this narrows the window, it doesn't close it.
        val pending = transport.pendingSwaps(owner).getOrElse { return Check.Stop(WithdrawalFailure.PreSend, it) }
        if (pending.any { it.withdrawalTo == terms.destinationOwner && it.id != attempt.withdrawal?.swapId }) {
            return Check.Stop(WithdrawalFailure.PreSend, WithdrawalError.OtherWithdrawalPending())
        }
        if (ended(owner)) return over
        val listed = transport.holdings(owner).getOrElse {
            currentCoroutineContext().ensureActive()
            return Check.Stop(WithdrawalFailure.PreSend, WithdrawalError.BalancesUnavailable())
        }
        if (ended(owner)) return over
        // A sell's Dollars can only be proven in vaults that were tracked and locked before it ran, and only a
        // read that starts after the last proof is sure to include them. So these replace what was listed.
        val holdings = if (attempt.isMixed) {
            val needed = remaining.mapTo(mutableSetOf(Mint.usdf)) { it.from }
            val vaults = proofRead ?: transport.vaults(owner, needed).getOrElse {
                currentCoroutineContext().ensureActive()
                // After a sale, a read that failed says nothing about the Dollars it paid, so what is kept stays.
                return if (done > 0) Check.Hold(it) else Check.Stop(WithdrawalFailure.PreSend, it)
            }
            listed.copy(quarks = listed.quarks + vaults)
        } else {
            listed
        }
        if (ended(owner)) return over
        val rate = transport.rate(terms.currency)
            ?: return Check.Stop(WithdrawalFailure.StaleRate, WithdrawalError.NoRate())
        if (ended(owner)) return over
        val fee = transport.feeUsdMicros()
            ?: return Check.Stop(WithdrawalFailure.PreSend, WithdrawalError.FeeUnavailable())
        if (ended(owner)) return over
        val inputs = transport.valued(holdings, rate, fee)
            ?: return Check.Stop(WithdrawalFailure.StaleRate, WithdrawalError.NoRate())
        if (ended(owner)) return over
        // First, because then no smaller amount would work either and the tray offers only Done (Q46).
        val plan = inputs.plan(terms.amountMicros)
        if (plan.moneyState != WithdrawalMoneyState.Spendable) {
            // With a sale done and the fee and rate as reviewed, only the balances can have left this at or below
            // the fee: a vault that still shows the Dollars from before the sale does that when they were all sold.
            val behind = done > 0 && fee == terms.feeUsdMicros && rate.fx == terms.fx
            // A balance nobody could price may be worth more than the fee, so this isn't said to be a shortage of
            // Dollars, but a vault that is behind explains the shortage just as well, so the wait still applies.
            if (inputs.unpriced.isNotEmpty()) {
                return Check.Stop(
                    WithdrawalFailure.StaleRate,
                    ComputeVerifiedFiatError.StaleRate(),
                    waitsForBalance = behind,
                )
            }
            val cause = WithdrawalError.Unplannable(plan.status, plan.failure)
            // A balance that lags the sale doesn't show that it is at or below the fee, so it isn't said to be.
            return Check.Stop(
                WithdrawalFailure.FeeExceedsAmount,
                cause,
                balanceAtOrBelowFee = !behind,
                waitsForBalance = behind,
            )
        }
        if (fee != terms.feeUsdMicros) {
            val failure = if (fee >= terms.grossUsdMicros) WithdrawalFailure.FeeExceedsAmount else WithdrawalFailure.StaleRate
            return Check.Stop(failure, WithdrawalError.FeeChanged(terms.feeUsdMicros, fee))
        }

        // The amount typed and every figure on the review are at its own rate, so at any other nothing goes out.
        if (rate.fx != terms.fx) {
            return Check.Stop(WithdrawalFailure.StaleRate, WithdrawalError.ReviewOutdated("rate"))
        }
        remaining.forEach { sell ->
            val held = holdings.heldQuarks(sell.from)
            if (held < sell.quarks) {
                val cause = WithdrawalError.HoldingShort(sell.from, sell.quarks, held)
                return Check.Stop(WithdrawalFailure.BalanceChanged, cause)
            }
        }
        val prices = transport.priceSells(remaining.associate { it.from to it.quarks }, rate)
            .mapValues { (_, price) -> price.getOrElse { return Check.Stop(classifyPricing(it), it) } }
        // Dollars that turned up since don't make up for a row that changed: the card showed this one.
        val approved = if (remaining.isEmpty()) {
            null
        } else {
            val charged = attempt.sells.take(done).map { checkNotNull(it.feeUsdMicros) }
            // The next sale has a record already when it was left CREATED. An earlier funding of it may have been
            // paid at the fee kept there, whatever it costs now.
            val prior = attempt.sells.getOrNull(done)?.let { checkNotNull(it.feeUsdMicros) } ?: 0L
            ApprovedSell.next(terms.sells, charged, prior, rate, fee)
        }
        approved?.mismatch(prices)?.let { return Check.Stop(classifyPricing(it), it) }
        val sell = approved?.let { CheckedSell(it, prices.getValue(it.from), holdings.heldQuarks(it.from)) }
        val dollars = holdings.dollarsUsdMicros
        // Last, after every read: someone else may have signed in meanwhile.
        if (ended(owner)) return over

        val decided = approve(attempt, rate, fee, holdings, sell, prices, waitEnded)
        return when (decided.decision) {
            WithdrawalApproval.Decision.Send -> Check.Ready(rate, sell, dollars, decided.sendQuarks)
            WithdrawalApproval.Decision.Wait -> Check.Stop(
                WithdrawalFailure.BalanceChanged,
                WithdrawalError.DollarsShort(decided.waitTargetQuarks ?: 0L, decided.dollarsHeldQuarks ?: 0L),
                waitsForBalance = true,
            )
            WithdrawalApproval.Decision.Ask, WithdrawalApproval.Decision.Part -> stopOf(terms, decided)
        }
    }

    /** [WithdrawalApproval]'s reading of what is in the wallet now against what the swipe approved. */
    private fun approve(
        attempt: WithdrawalAttempt,
        rate: Rate,
        fee: Long,
        holdings: WithdrawalHoldings,
        sell: CheckedSell?,
        prices: Map<Mint, PricedSell>,
        waitEnded: Boolean,
    ): WithdrawalApproval.Verdict {
        val terms = attempt.authorization
        val done = attempt.completedSells
        val usdRate = checkNotNull(Rational.fromRate(terms.fx)) { "a rate the review was made at can't be read" }
        val legs = terms.sells.map {
            WithdrawalApproval.Leg(it.from.base58(), true, it.quarks, it.proceedsUsdMicros, it.sellFeeBps)
        } + listOfNotNull(
            terms.dollarsUsdMicros.takeIf { it > 0 }
                ?.let { WithdrawalApproval.Leg(WithdrawalFunding.DOLLARS_ID, false, 0L, it, null) },
        )
        val approved = WithdrawalApproval.Terms(
            amountMicros = terms.amountMicros,
            amountUsdfQuarks = WithdrawalPricing.usdMicros(terms.amountMicros, usdRate),
            sendUsdfQuarks = terms.grossUsdMicros,
            flatFeeUsdfQuarks = terms.feeUsdMicros,
            signedNetUsdfQuarks = terms.netUsdMicros,
            signedNetCents = terms.netUsdcCents,
            usdRate = usdRate,
            minorDigits = terms.currency.fractionDigits,
            legs = legs,
        )
        val remaining = terms.sells.drop(done)
        val dollarsRead = if (terms.sells.isNotEmpty() && done == terms.sells.size) {
            WithdrawalApproval.DollarsRead(attempt.sells.firstOrNull()?.dollarsUsdMicros, holdings.dollarsUsdMicros, waitEnded)
        } else {
            null
        }
        return WithdrawalApproval.decide(
            approved,
            WithdrawalApproval.Readings(
                flatFeeUsdfQuarks = fee,
                finished = attempt.sells.take(done).associate { it.from.base58() to it.proceedsUsdMicros },
                sources = remaining.associate {
                    it.from.base58() to WithdrawalApproval.Source(holdings.heldQuarks(it.from), prices.getValue(it.from).market)
                },
                dollars = dollarsRead,
                dollarsHeldBeforeSales = holdings.dollarsUsdMicros.takeIf { done == 0 },
            ),
        )
    }

    /** What stops the swipe when [WithdrawalApproval] asks again or ends it as partly converted. */
    private fun stopOf(terms: WithdrawalAuthorization, verdict: WithdrawalApproval.Verdict): Check.Stop = when {
        // The Dollars were read after every sale: what they hold is what the credit brought, and it is short.
        verdict.estimateTooLow && verdict.dollarsHeldQuarks != null -> Check.Stop(
            WithdrawalFailure.BalanceChanged,
            WithdrawalError.DollarsShort(verdict.waitTargetQuarks ?: terms.grossUsdMicros, verdict.dollarsHeldQuarks),
        )
        verdict.estimateTooLow -> Check.Stop(
            WithdrawalFailure.StaleRate,
            WithdrawalError.QuoteDropped(terms.netUsdcCents, verdict.nowCents ?: 0L),
        )
        verdict.sendBelowMinimum -> {
            val send = verdict.nowSendQuarks ?: 0L
            val failure = if (send <= terms.feeUsdMicros) WithdrawalFailure.FeeExceedsAmount else WithdrawalFailure.BalanceChanged
            Check.Stop(failure, WithdrawalError.DollarsShort(terms.grossUsdMicros, send), balanceAtOrBelowFee = false)
        }
        else -> Check.Stop(WithdrawalFailure.StaleRate, WithdrawalError.ReviewOutdated("sales"))
    }

    /**
     * [check] for a step that comes after a sale. Every sale has been read back as final by then ([prove] runs
     * first), but the Dollars it paid may not show in the vaults yet, so a balance that is short only now is read
     * again, up to [BALANCE_RECHECKS] more times, [BALANCE_RECHECK_INTERVAL] apart, before it ends as it always has.
     * Each read is the whole [check]: every completed sale's swap is read again first, then the session, fee, rate,
     * quote and prices are looked at, and anything but the same shortage ends or holds the swipe at once, a sale
     * that can't be shown final included. It never starts a sale or a send and makes no ids, so waiting can't sell
     * again or submit twice. A rise in the balance proves nothing: only a sale shown final counts, and only a sale
     * shown final lets a balance read fund anything.
     *
     * With [wait] unset it is one [check], for a caller that has no use for the pause: it answers at once and the
     * next swipe asks again.
     */
    private suspend fun checkAfterSales(
        attempt: WithdrawalAttempt,
        owner: AccountCluster,
        wait: Boolean = true,
        proofRead: Map<Mint, Long>? = null,
    ): Check {
        // The first read is the one that proved the sale, when there is one, so the whole wait is at most
        // 1 + BALANCE_RECHECKS balance reads.
        var latest = check(attempt, owner, proofRead)
        var rechecks = 0
        while (wait && latest is Check.Stop && latest.waitsForBalance && rechecks < BALANCE_RECHECKS) {
            pause.pause(BALANCE_RECHECK_INTERVAL)
            rechecks++
            // The last read may end the wait: a Dollars balance still short of the sales after it is final.
            latest = check(attempt, owner, waitEnded = rechecks >= BALANCE_RECHECKS)
        }
        return latest
    }

    // endregion

    // region Outcomes

    /**
     * Keeps the result in the place of [kept], the attempt as stored, unreported. Whoever comes second reads the
     * first one's back.
     */
    private suspend fun finish(end: Step.End, kept: WithdrawalAttempt = end.attempt): WithdrawalOutcome {
        // A cancelled swipe has no outcome yet; finishing here would drop the kept ids.
        currentCoroutineContext().ensureActive()
        val attempt = end.attempt
        val account = attempt.authorization.account
        if (transport.activeAccount() != account) {
            return WithdrawalOutcome.Pending(attempt.startedAtMillis, WithdrawalError.AccountChanged())
        }
        val result = attempt.result(end.failure, end.balanceAtOrBelowFee)
        if (store.finish(account, kept, result, unrecordedSales(attempt, sent = end.failure == null))) {
            return result.outcome(end.cause, firstReport = true)
        }
        val earlier = (store.read(account) as? StoredWithdrawal.Available)
            ?.result(attempt.authorization.id, attempt.startedAtMillis)
        return earlier?.let { replay(it) }
            ?: WithdrawalOutcome.Pending(attempt.startedAtMillis, WithdrawalError.NotKept())
    }

    private fun replay(result: WithdrawalResult): WithdrawalOutcome =
        result.outcome(cause = null, firstReport = !result.reported)

    /**
     * The result of this attempt. It no longer keeps [WithdrawalHeldSales]: each final sale left a credit-lag record
     * ([WithdrawalLagSale]) when it was read back, so a result row would count it twice. Rows from the installed
     * build still read.
     */
    private fun WithdrawalAttempt.result(failure: WithdrawalFailure?, balanceAtOrBelowFee: Boolean = false) =
        WithdrawalResult(
            authorization = authorization,
            startedAtMillis = startedAtMillis,
            failure = failure,
            completedSells = completedSells,
            balanceAtOrBelowFee = balanceAtOrBelowFee,
            sentUsdMicros = withdrawal?.sendUsdMicros.takeIf { failure == null },
        )

    private fun WithdrawalResult.outcome(cause: Throwable?, firstReport: Boolean): WithdrawalOutcome =
        if (failure == null) {
            WithdrawalOutcome.Sent(
                amount = authorization.analyticsAmount(),
                receipt = WithdrawalReceipt(
                    authorizationId = authorization.id,
                    netUsdMicros = sentNetUsdMicros,
                    netUsdcCents = WithdrawalUsdc.centsOfUsd(sentNetUsdMicros),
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

        /** How many debits stopped at dispatch a run checks again before it gives up. */
        private const val MAX_RECHECKS = 2

        private val STATUS_RETRY = 50.milliseconds

        /** How many more times a balance that is short after a sale is read: the first look, then 20 at 1 s. */
        internal const val BALANCE_RECHECKS = 20
        internal val BALANCE_RECHECK_INTERVAL = 1.seconds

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
            error is WithdrawalError.SellChanged || error is WithdrawalError.SellExceedsReview ||
                error is WithdrawalError.SellMisstated || error is WithdrawalError.FeeChanged -> WithdrawalFailure.StaleRate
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
