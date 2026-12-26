package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.payments.withdrawal.ExecutableStatus
import com.flipcash.shared.payments.withdrawal.WithdrawalError
import com.flipcash.shared.payments.withdrawal.WithdrawalExecutor
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalMoneyState
import com.flipcash.shared.payments.withdrawal.WithdrawalOutcome
import com.flipcash.shared.payments.withdrawal.WithdrawalReceipt
import com.flipcash.shared.payments.withdrawal.SellMarket
import com.flipcash.shared.payments.withdrawal.WithdrawalScreen
import com.flipcash.shared.payments.withdrawal.blockedByPendingTransaction
import com.getcode.opencode.model.financial.CurrencyCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What the submit step needs from money. [com.flipcash.shared.payments.withdrawal.WithdrawSubmission] through the authorizer
 * is the real one; a test brings its own. The destination and the owner are the gateway's, so nothing
 * above it can send somewhere the review did not show.
 */
internal interface WithdrawGateway {
    /**
     * The swipe: signs for [amountMicros] on exactly [reviewed] and sends it once. [onAuthorized] gets the id
     * [checkStatus] takes, from any thread. A failure sent nothing. Cancelling the caller doesn't stop it.
     */
    suspend fun withdraw(
        reviewed: WithdrawalFundingInputs,
        amountMicros: Long,
        swipedAtMillis: Long,
        onAuthorized: (String) -> Unit,
    ): Result<WithdrawalOutcome>

    /** Fresh verified inputs for the review. Reads only. */
    suspend fun refresh(currency: CurrencyCode): Result<WithdrawalFundingInputs>

    /** Check Status: polls and never submits (Q17). */
    suspend fun checkStatus(authorizationId: String): WithdrawalOutcome

    /** The terminal UI for [outcome] is showing. */
    suspend fun seen(outcome: WithdrawalOutcome)
}

/** What the swipe thumb shows. */
internal enum class SwipeSignal { Rest, Loading, Success, Failure }

internal enum class SubmitPhase {
    /** 3.x: the review, nothing under way. */
    Idle,

    /** 4.1: the swipe is in, the card dims and back is locked. */
    Submitting,

    /** The check shows in the thumb for [WithdrawSubmitModel.successHoldMillis]. */
    Confirmed,

    /** 3.6: the swipe flashes its failure and shakes. Nothing is under way, so it never reads "Submitting". */
    Failed,
}

/** The trays over the review (4.2, 4.3a-d, 2.10). */
internal enum class SubmitTray {
    StillProcessing,
    RateUnavailable,
    BalanceChanged,
    SendFailed,
    PartialConversion,
    FeeExceedsAmount,

    /** Another transaction is pending (or one the list can't read): nothing was started, OK returns to the review. */
    OtherTransactionPending,
}

internal data class SubmitState(
    val phase: SubmitPhase = SubmitPhase.Idle,
    val signal: SwipeSignal = SwipeSignal.Rest,
    val tray: SubmitTray? = null,
    /** Check Status is polling. It never submits. */
    val checking: Boolean = false,
    /** 2.10 with the balance at or below the fee: "Done" is the only action (Q46). */
    val doneOnly: Boolean = false,
    /** 2.10: the flat fee that is at least the amount, in the display currency, when a read gave a newer one. */
    val flatFeeMicros: Long? = null,
    /** The receipt (4.4) once the withdrawal is confirmed. */
    val receipt: WithdrawalReceipt? = null,
    /** Moves when a Check Status that found nothing new has closed the tray: the host shows it again. */
    val trayEpoch: Int = 0,
    /** 3.6: "Swipe didn't go through. Swipe again to retry." shows above the warning until the next swipe. */
    val retryNotice: Boolean = false,
) {
    /** 4.1 and the check: the card is dimmed and "Submitting withdrawal…" is up. 3.6 is neither. */
    val showsSubmitting: Boolean get() = phase == SubmitPhase.Submitting || phase == SubmitPhase.Confirmed

    /** Android back does nothing until the swipe resolves or 4.2 opens. */
    val backLocked: Boolean get() = (phase != SubmitPhase.Idle && tray == null && receipt == null)

    /** 4.2, its Check Status included: the withdrawal may be out, so back is Done and never an earlier screen. */
    val backLeaves: Boolean get() = tray == SubmitTray.StillProcessing

    /** A request is in hand or answered: nothing may be submitted from this card again. */
    val holdsQuote: Boolean get() = phase != SubmitPhase.Idle || tray != null || receipt != null
}

internal sealed interface SubmitEffect {
    /** Leave Withdraw for Money (Done, Close or back on a terminal screen). */
    data object Exit : SubmitEffect

    /** Back to the amount step with the balances reloaded. */
    data object ChangeAmount : SubmitEffect

    /** The success haptic, played once as the check shows. */
    data object SuccessHaptic : SubmitEffect
}

/**
 * The swipe, the wait and what follows (D2, D3).
 *
 * Nothing submits on its own: a swipe the review confirmed, on the inputs it was drawn from, is the only
 * way in, and a refused swipe holds the review until fresh terms land, so a stale card never arms again.
 * The 30 s wall clock runs from the swipe, not from the screen's clock (Q14, Q48).
 *
 * The submit and the reads of it (Check Status, the return to the app) can be open together. The first to
 * bring an end [settles][settle] the swipe and the rest change nothing. None of them is ever cancelled for
 * it. [scope] has to be confined to one thread: that is what makes the check and the mark one step.
 */
internal class WithdrawSubmitModel(
    private val scope: CoroutineScope,
    private val gateway: WithdrawGateway,
    private val currency: CurrencyCode,
    /** The review refused: no swipe until [onFresh] lands (see [WithdrawReviewModel.hold]). */
    private val onHold: () -> Unit,
    /** Fresh verified inputs for the review. */
    private val onFresh: (WithdrawalFundingInputs) -> Unit,
    /** Fresh verified inputs after Review Again: the card is planned again from them (4.3d). */
    private val onReplan: (WithdrawalFundingInputs) -> Unit = onFresh,
    /**
     * Fresh verified inputs after the authorizer refused because the funding moved. The card may change kind
     * (Mixed to Dollars only once landed Dollars cover the amount), and a lower estimate than the one swiped
     * is still shown first ([WithdrawReviewModel.replan] with `honorDrop`).
     */
    private val onReplanOutdated: (WithdrawalFundingInputs) -> Unit = onReplan,
    /**
     * The reviewed terms come back armed after a fee that couldn't be read. Nothing moved, so this is not a
     * refresh: no "Updating quote…", no "Updated" ([WithdrawReviewModel.rearm]).
     */
    private val onRearm: (WithdrawalFundingInputs) -> Unit = onFresh,
    /**
     * The verified read the review opened on. Its Dollars are the floor for the cached copy from the start,
     * since the cache can hold fewer than the read does before any swipe has been refused.
     */
    initial: WithdrawalFundingInputs? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val successHoldMillis: Long = SUCCESS_HOLD_MILLIS,
    private val shakeMillis: Long = SHAKE_MILLIS,
) {
    private val _state = MutableStateFlow(SubmitState())
    val state: StateFlow<SubmitState> = _state.asStateFlow()

    private val _effects = MutableSharedFlow<SubmitEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<SubmitEffect> = _effects.asSharedFlow()

    /** One swipe. A call still open from an earlier one finds another in [attempt] and is ignored. */
    private class Attempt(val confirmation: ReviewConfirmation, val swipedAt: Long) {
        @Volatile var authorizationId: String? = null

        /** Its end is shown, or is about to be. */
        var settled = false
    }

    private var attempt: Attempt? = null
    private var timer: Job? = null

    /** The last outcome shown on a terminal screen, reported to [WithdrawGateway.seen] once it is up. */
    private var presented: WithdrawalOutcome? = null

    private var active = true

    /**
     * Done, Close or back left Withdraw for Money. The submit, Check Status and the return look-up go on, since
     * they are the app's own work, but a late answer draws nothing, plays nothing and marks nothing seen: the
     * screen it would have drawn on is gone, and Money shows what the withdrawal came to.
     */
    private var exited = false

    /** The look-up on returning to the app that is still out, if any: what it finds ended while away. */
    private var catchUp: Any? = null

    /** The review is held and nothing verified has landed since. */
    private var awaitingFresh = false

    /** Why the next terms to land may change the card's kind, if they may. */
    private var replans = Replan.None

    private enum class Replan {
        None,

        /** Review Again was tapped (4.3d). */
        Asked,

        /** The refusal said the funding moved since the review. */
        Outdated,
    }

    /** Fees a verified read has replaced. The app's cached copies can go on holding them. */
    private val replacedFees = mutableSetOf<FeeTerm>()

    /**
     * The Dollars quarks the last verified read had. The cached copy can go on holding fewer: an earlier sale's
     * proceeds that the read already counts. Each verified read replaces it, and a live value at or above it
     * clears it, so a fall that is real is let through once the server has said so.
     */
    private var verifiedDollars: Long? = initial?.dollarsQuarks()
    private var reads = 0
    private var openReads = 0
    private var landedRead = 0

    /** The swipe committed on a review: authorize on exactly [confirmation]'s inputs, then submit. */
    fun onConfirm(confirmation: ReviewConfirmation) {
        if (exited || _state.value.holdsQuote) return
        val attempt = Attempt(confirmation, clock())
        this.attempt = attempt
        // A Review Again whose read failed leaves its ask behind, and the card behind the tray can be swiped.
        // That ask belongs to the swipe before this one: this swipe's refusal says why its terms landed.
        replans = Replan.None
        presented = null
        _state.value = SubmitState(phase = SubmitPhase.Submitting, signal = SwipeSignal.Loading)
        startTimer(attempt)
        scope.launch {
            val result = try {
                gateway.withdraw(confirmation.inputs, confirmation.state.amountMicros, attempt.swipedAt) {
                    attempt.authorizationId = it
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.success(unknown(attempt, e))
            }
            result.fold({ apply(attempt, it) }, { refused(attempt, it) })
        }
    }

    /** Nothing in an exception says the send didn't go out: that is an unknown outcome, never a known failure. */
    private fun unknown(attempt: Attempt, error: Exception): WithdrawalOutcome =
        WithdrawalOutcome.Pending(attempt.swipedAt, error)

    private suspend fun unknownOnError(attempt: Attempt, call: suspend () -> WithdrawalOutcome): WithdrawalOutcome =
        try {
            call()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            unknown(attempt, e)
        }

    /** True for the first end of the swipe that is on screen. Nothing suspends between the check and the mark. */
    private fun settle(attempt: Attempt): Boolean {
        if (attempt !== this.attempt || attempt.settled) return false
        attempt.settled = true
        timer?.cancel()
        return true
    }

    /**
     * A refusal before anything was signed. The authorizer's words don't say which of the terms moved, so one
     * fresh read tells a fee that ate the amount, a fee, a balance and anything else apart, in that order.
     */
    private suspend fun refused(attempt: Attempt, error: Throwable) {
        if (exited || !settle(attempt)) return
        // An earlier withdrawal has no end yet. Money shows it, and nothing can be swiped until it has one.
        if (error is WithdrawalError.EarlierUnresolved) return onExit()
        val reviewed = attempt.confirmation.inputs
        val amountMicros = attempt.confirmation.state.amountMicros
        // The fee could not be read: nothing says the terms moved, so the same terms come back armed as a new
        // gesture. That swipe reads the fee again before anything is signed, so no stale terms can send.
        if (error is WithdrawalError.FeeUnavailable) return shakeAndRearm(reviewed)
        // An earlier sale's Dollars may not show yet: nothing was signed, sold or sent, and none of the terms moved.
        if (error is WithdrawalError.CreditLag) return showTray(SubmitTray.PartialConversion)
        replans = if (error.isFundingOutdated()) Replan.Outdated else Replan.None
        val feeOnly = error.isFeeOnly()
        val readable = feeOnly || error.isFundingOutdated() ||
            error is WithdrawalError.Unplannable || error is WithdrawalError.BalancesUnavailable
        val now = if (readable) gateway.refresh(currency).getOrNull() else null
        if (exited) return
        when {
            now != null && now.feeTakesAll(amountMicros) -> showFeeExceeds(now, amountMicros)
            // A balance that fell outranks a fee that moved: the authorizer names the fee first, but a refresh
            // that cannot fund the amount would leave 3.6 with a swipe that never comes back.
            now != null && (now.plan(amountMicros).status == ExecutableStatus.OverCeiling ||
                now.fundsFellFrom(reviewed, amountMicros)) -> showTray(SubmitTray.BalanceChanged)
            feeOnly || now?.onlyPoolFeesChangedFrom(reviewed) == true -> shakeAndRefresh()
            error is WithdrawalError.Unplannable && error.status == ExecutableStatus.OverCeiling ->
                showTray(SubmitTray.BalanceChanged)
            else -> showTray(SubmitTray.RateUnavailable)
        }
    }

    private suspend fun apply(attempt: Attempt, outcome: WithdrawalOutcome) {
        if (exited) return
        val unknown = outcome is WithdrawalOutcome.Pending ||
            (outcome is WithdrawalOutcome.Failed && outcome.screen == WithdrawalScreen.StillProcessing)
        if (unknown) {
            if (attempt !== this.attempt || attempt.settled || _state.value.tray == SubmitTray.StillProcessing) return
            return showTray(SubmitTray.StillProcessing)
        }
        if (!settle(attempt)) return
        when (outcome) {
            WithdrawalOutcome.Idle, is WithdrawalOutcome.Pending -> shakeAndRefresh()
            is WithdrawalOutcome.Sent -> succeed(attempt, outcome)
            is WithdrawalOutcome.Failed -> {
                presented = outcome
                when (outcome.screen) {
                    WithdrawalScreen.StillProcessing, WithdrawalScreen.Sent -> Unit
                    WithdrawalScreen.PartialConversion -> showTray(SubmitTray.PartialConversion)
                    WithdrawalScreen.StaleRate ->
                        if (outcome.completedSells == 0 && onlyFeesMoved(attempt, outcome.cause)) {
                            shakeAndRefresh()
                        } else {
                            showTray(SubmitTray.RateUnavailable)
                        }

                    WithdrawalScreen.BalanceChanged -> showTray(SubmitTray.BalanceChanged)
                    WithdrawalScreen.FeeExceedsAmount -> showFeeExceeds(
                        now = gateway.refresh(currency).getOrNull(),
                        amountMicros = attempt.confirmation.state.amountMicros,
                        atOrBelowFee = outcome.balanceAtOrBelowFee,
                    )

                    WithdrawalScreen.NothingSent ->
                        if (outcome.cause.blockedByPendingTransaction()) {
                            showTray(SubmitTray.OtherTransactionPending)
                        } else {
                            shakeAndRefresh()
                        }
                    WithdrawalScreen.SendFailed -> showTray(SubmitTray.SendFailed)
                }
            }
        }
    }

    /** The flat fee, or a pool's sell fee caught by the executor's own check after the authorizer passed it. */
    private suspend fun onlyFeesMoved(attempt: Attempt, cause: Throwable?): Boolean =
        cause.isFeeOnly() || cause is WithdrawalError.SellChanged &&
            gateway.refresh(currency).getOrNull()?.onlyPoolFeesChangedFrom(attempt.confirmation.inputs) == true

    private suspend fun succeed(attempt: Attempt, outcome: WithdrawalOutcome.Sent) {
        if (exited) return
        presented = outcome
        if (_state.value.tray != null || !active || catchUp != null) {
            // Confirmed from 4.2 or while away: the receipt, without the check, its haptic or the hold.
            _state.value = SubmitState(phase = SubmitPhase.Confirmed, receipt = outcome.receipt)
            return
        }
        _state.value = SubmitState(phase = SubmitPhase.Confirmed, signal = SwipeSignal.Success)
        _effects.tryEmit(SubmitEffect.SuccessHaptic)
        delay(successHoldMillis)
        if (!exited && attempt === this.attempt) _state.update { it.copy(receipt = outcome.receipt) }
    }

    /** 2.10 over the review, with the fee [now] says. */
    private suspend fun showFeeExceeds(
        now: WithdrawalFundingInputs?,
        amountMicros: Long,
        atOrBelowFee: Boolean = now != null && now.plan(amountMicros).moneyState != WithdrawalMoneyState.Spendable,
    ) {
        if (exited) return
        _state.update { it.copy(doneOnly = atOrBelowFee, flatFeeMicros = now?.flatFeeMicros) }
        showTray(SubmitTray.FeeExceedsAmount)
    }

    private suspend fun showTray(tray: SubmitTray) {
        if (exited) return
        timer?.cancel()
        // A failure keeps nothing of the terms it ran on: the review waits for fresh ones.
        if (tray != SubmitTray.StillProcessing) hold()
        _state.update { it.copy(phase = SubmitPhase.Idle, signal = SwipeSignal.Rest, tray = tray, checking = false) }
        if (tray != SubmitTray.StillProcessing) refreshReview()
    }

    /** 3.6: the thumb flashes red with a cross and shakes, resets, and a fresh review is read in place. */
    private suspend fun shakeAndRefresh() {
        shake()
        refreshReview()
    }

    /** 3.6 for an unreadable fee: the same beat, then the reviewed terms re-arm on a new generation. */
    private suspend fun shakeAndRearm(reviewed: WithdrawalFundingInputs) {
        shake()
        awaitingFresh = false
        onRearm(reviewed)
    }

    private suspend fun shake() {
        // The swipe plays its beat on the generation it was dragged on; the review is held once it is over.
        // Until then the phase is Failed, so nothing can be swiped or submitted from this card, and the
        // card stays undimmed with the retry line up instead of "Submitting withdrawal…".
        _state.value = SubmitState(phase = SubmitPhase.Failed, signal = SwipeSignal.Failure, retryNotice = true)
        delay(shakeMillis)
        if (exited) return
        hold()
        _state.value = SubmitState(retryNotice = true)
        presented?.let { gateway.seen(it) }
        presented = null
    }

    private fun hold() {
        awaitingFresh = true
        onHold()
    }

    /**
     * Fresh terms reach the review only when they are valid; a failed read leaves the swipe off. A read that
     * lands after a later one, or after another swipe, is older than what the review has.
     */
    private suspend fun refreshReview() {
        if (exited) return
        val from = attempt
        val read = ++reads
        openReads++
        val inputs = try {
            gateway.refresh(currency).getOrNull()
        } finally {
            openReads--
        } ?: return
        if (exited || from !== attempt || read < landedRead) return
        landedRead = read
        awaitingFresh = false
        from?.confirmation?.inputs?.let { replacedFees += it.feeTerms() }
        replacedFees -= inputs.feeTerms()
        verifiedDollars = inputs.dollarsQuarks()
        when (replans) {
            Replan.Asked -> onReplan(inputs)
            Replan.Outdated -> onReplanOutdated(inputs)
            Replan.None -> onFresh(inputs)
        }
        replans = Replan.None
    }

    /**
     * Whether the [live] balance or rate may reach the review. Not while a swipe holds the quote, and not after
     * a refusal until a verified read lands: the live value may be the very terms that were refused. It still
     * says something is reachable, so it asks for that read again when none is out. After that read, not while
     * the cached copy still has a fee the read replaced, or fewer Dollars than it had: the card would arm on
     * terms the next swipe is refused for. Holding such a value back would leave the card where it is, and if a
     * null had turned it off, off, so a held-back value asks for the read too when none is out: the read lands
     * the figure the cache is behind, and the card comes back on it.
     */
    fun admitsLive(live: WithdrawalFundingInputs?): Boolean {
        if (exited || _state.value.holdsQuote) return false
        if (!awaitingFresh) {
            if (live == null) return true
            val floor = verifiedDollars
            if (floor != null && live.dollarsQuarks() < floor) return heldBack()
            if (live.feeTerms().any { it in replacedFees }) return heldBack()
            verifiedDollars = null
            return true
        }
        return heldBack()
    }

    /** A live value that may not reach the review: one verified read is asked for, if none is out. */
    private fun heldBack(): Boolean {
        if (openReads == 0) scope.launch { refreshReview() }
        return false
    }

    private fun startTimer(attempt: Attempt) {
        timer?.cancel()
        timer = scope.launch {
            delay((WithdrawalExecutor.STILL_PROCESSING_MILLIS - (clock() - attempt.swipedAt)).coerceAtLeast(0L))
            if (!attempt.settled && WithdrawalExecutor.stillProcessing(attempt.swipedAt, clock())) {
                showTray(SubmitTray.StillProcessing)
            }
        }
    }

    /** Check Status on 4.2: polls the withdrawal, and never submits. */
    fun onCheckStatus() {
        if (exited) return
        val attempt = attempt ?: return
        val s = _state.value
        if (s.tray != SubmitTray.StillProcessing || s.checking) return
        val id = attempt.authorizationId
        // Still being authorized: there is nothing to look up, and the tap has closed the tray.
        if (id == null) return _state.update { it.copy(trayEpoch = it.trayEpoch + 1) }
        _state.update { it.copy(checking = true) }
        scope.launch {
            val outcome = unknownOnError(attempt) { gateway.checkStatus(id) }
            if (outcome.saysNothing) {
                if (exited || attempt !== this@WithdrawSubmitModel.attempt || attempt.settled) return@launch
                _state.update { it.copy(checking = false, trayEpoch = it.trayEpoch + 1) }
            } else {
                apply(attempt, outcome)
            }
        }
    }

    /** The app left the screen: the visual clocks stop. The submit goes on. */
    fun onBackground() {
        active = false
        timer?.cancel()
        val sent = presented as? WithdrawalOutcome.Sent
        if (sent != null && _state.value.phase == SubmitPhase.Confirmed) {
            _state.value = SubmitState(phase = SubmitPhase.Confirmed, receipt = sent.receipt)
        }
    }

    /**
     * Back on screen: the time away counts towards the 30 s (Q48), and the withdrawal is looked up by its own
     * id, which only reads. What ended while away is drawn as it is now, with no check or haptic (Q35).
     */
    fun onForeground() {
        if (exited || active) return
        active = true
        catchUp = null
        val attempt = attempt?.takeUnless { it.settled } ?: return
        if (_state.value.phase == SubmitPhase.Submitting) startTimer(attempt)
        val id = attempt.authorizationId ?: return
        val turn = Any()
        catchUp = turn
        scope.launch {
            val outcome = unknownOnError(attempt) { gateway.checkStatus(id) }
            if (!outcome.saysNothing) apply(attempt, outcome)
            if (catchUp === turn) catchUp = null
        }
    }

    /** The terminal screen for the outcome is up: the record can be marked seen. */
    fun onPresented() {
        if (exited) return
        val outcome = presented ?: return
        presented = null
        scope.launch { gateway.seen(outcome) }
    }

    /** Cancel on a failure tray: the tray closes and the review stays on its held card. */
    fun onCancel() {
        if (!exited) closeFailureTray()
    }

    /** Try Again on 4.3a / 4.3c, Review Again on 4.3d: back to a review on fresh terms. */
    fun onTryAgain() {
        if (exited) return
        val tray = _state.value.tray ?: return
        if (tray == SubmitTray.StillProcessing) return
        // Some of the currencies are Dollars now, so what is left may need no conversion at all.
        if (tray == SubmitTray.PartialConversion) replans = Replan.Asked
        closeFailureTray()
        scope.launch { refreshReview() }
    }

    fun onChangeAmount() {
        if (exited) return
        closeFailureTray()
        _effects.tryEmit(SubmitEffect.ChangeAmount)
    }

    /** 4.2 isn't one of these: the withdrawal may be out, so nothing but its end lets the card go. */
    private fun closeFailureTray() {
        _state.update { if (it.tray == SubmitTray.StillProcessing) it else it.copy(tray = null) }
    }

    /** Done, Close and back on a terminal screen. */
    fun onExit() {
        if (exited) return
        exited = true
        timer?.cancel()
        _effects.tryEmit(SubmitEffect.Exit)
    }

    companion object {
        /** The check stays in the thumb this long before the receipt (Q37). */
        const val SUCCESS_HOLD_MILLIS = 1_000L

        /** The shake plays before the review is rebuilt, so the two don't fight (0.4 s plus a beat). */
        const val SHAKE_MILLIS = 500L
    }
}

/**
 * Whether a refusal says only that the flat fee differs from the reviewed one. The executor and the
 * authorizer both mean the same thing by it, and nothing else may take the same path: a rate that moved
 * or a balance that changed is a different failure with its own tray.
 */
internal fun Throwable?.isFeeOnly(): Boolean =
    this is WithdrawalError.FeeChanged || (this is WithdrawalError.ReviewOutdated && message == FEE_OUTDATED)

/** The Dollars quarks held, as the authorizer reads them: zero when there is no Dollars row. */
private fun WithdrawalFundingInputs.dollarsQuarks(): Long = balances.firstOrNull { it.id == dollarsId }?.quarks ?: 0L

/** One fee: the flat one in USD micros when [pool] is null, else what that pool charges to sell in bps. */
private data class FeeTerm(val pool: String?, val value: Long)

private fun WithdrawalFundingInputs.feeTerms(): Set<FeeTerm> =
    balances.mapNotNullTo(mutableSetOf(FeeTerm(null, flatFeeUsdMicros))) { held ->
        held.pricing?.let { FeeTerm(held.id, it.feeBps.toLong()) }
    }

/** A read that brought no end: still pending, or nothing kept for that id. */
private val WithdrawalOutcome.saysNothing: Boolean
    get() = this is WithdrawalOutcome.Pending || this == WithdrawalOutcome.Idle

private const val FEE_OUTDATED = "fee changed since the review"

private const val FUNDING_OUTDATED = "funding changed since the review"

internal fun Throwable?.isFundingOutdated(): Boolean =
    this is WithdrawalError.ReviewOutdated && message == FUNDING_OUTDATED

/**
 * Whether this read differs from [reviewed] only in what a pool charges to sell: the same currency, rate,
 * flat fee, balances and pool supplies, with a sell fee that moved on at least one pool. A balance that
 * changed, a pool that moved or a rate that shifted is a different failure with its own tray.
 */
internal fun WithdrawalFundingInputs.onlyPoolFeesChangedFrom(reviewed: WithdrawalFundingInputs): Boolean {
    if (currency != reviewed.currency || minorDigits != reviewed.minorDigits ||
        flatFeeMicros != reviewed.flatFeeMicros || flatFeeUsdMicros != reviewed.flatFeeUsdMicros ||
        usdRate != reviewed.usdRate || unpriced != reviewed.unpriced ||
        balances.size != reviewed.balances.size
    ) {
        return false
    }
    var feeMoved = false
    for (now in balances) {
        val then = reviewed.balances.firstOrNull { it.id == now.id } ?: return false
        if (now.quarks != then.quarks || (now.pricing == null) != (then.pricing == null)) return false
        val a = now.pricing ?: continue
        val b = then.pricing ?: continue
        if (a.supplyQuarks != b.supplyQuarks) return false
        if (a is SellMarket && b is SellMarket && a.copy(feeBps = 0) != b.copy(feeBps = 0)) return false
        if (a.feeBps != b.feeBps) feeMoved = true
    }
    return feeMoved
}

/**
 * 2.10: the flat fee is at least [amountMicros], or at least everything there is to withdraw. An amount under
 * the minimum for another reason is not this. A balance that couldn't be priced may be the one that covers it.
 */
internal fun WithdrawalFundingInputs.feeTakesAll(amountMicros: Long): Boolean =
    flatFeeUsdMicros >= signedGrossUsdMicros(amountMicros) ||
        (unpriced.isEmpty() && plan(amountMicros).moneyState != WithdrawalMoneyState.Spendable)

/**
 * Whether less is held now of something [reviewed] was going to spend. A pool that moved is not this, and
 * neither is a balance that is held but couldn't be priced.
 */
internal fun WithdrawalFundingInputs.fundsFellFrom(reviewed: WithdrawalFundingInputs, amountMicros: Long): Boolean {
    val spent = reviewed.plan(amountMicros).legs.mapTo(mutableSetOf()) { it.source }
    return reviewed.balances.any { then ->
        then.id in spent && then.id !in unpriced && (balances.firstOrNull { it.id == then.id }?.quarks ?: 0L) < then.quarks
    }
}
