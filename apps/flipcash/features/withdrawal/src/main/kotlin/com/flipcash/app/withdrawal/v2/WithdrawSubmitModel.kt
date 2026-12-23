package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.payments.withdrawal.WithdrawalAuthorization
import com.flipcash.shared.payments.withdrawal.WithdrawalError
import com.flipcash.shared.payments.withdrawal.WithdrawalExecutor
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalOutcome
import com.flipcash.shared.payments.withdrawal.WithdrawalReceipt
import com.flipcash.shared.payments.withdrawal.SellMarket
import com.flipcash.shared.payments.withdrawal.WithdrawalScreen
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
 * What the submit step needs from money. [WithdrawSubmission] through the authorizer
 * is the real one; a test brings its own. The destination and the owner are the gateway's, so nothing
 * above it can send somewhere the review did not show.
 */
internal interface WithdrawGateway {
    /** The signed quantities for [amountMicros] on [reviewed], or why they can't be. Reads only. */
    suspend fun authorize(reviewed: WithdrawalFundingInputs, amountMicros: Long): Result<WithdrawalAuthorization>

    /** Fresh verified inputs for the review. Reads only. */
    suspend fun refresh(currency: CurrencyCode): Result<WithdrawalFundingInputs>

    suspend fun submit(authorization: WithdrawalAuthorization, swipedAtMillis: Long): WithdrawalOutcome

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
}

internal data class SubmitState(
    val phase: SubmitPhase = SubmitPhase.Idle,
    val signal: SwipeSignal = SwipeSignal.Rest,
    val tray: SubmitTray? = null,
    /** Check Status is polling. It never submits. */
    val checking: Boolean = false,
    /** 2.10 with the balance at or below the fee: "Done" is the only action (Q46). */
    val doneOnly: Boolean = false,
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
 * The 30 s wall clock runs from [swipedAt], not from the screen's clock (Q14, Q48).
 */
internal class WithdrawSubmitModel(
    private val scope: CoroutineScope,
    private val gateway: WithdrawGateway,
    private val currency: CurrencyCode,
    /** The review refused: no swipe until [onFresh] lands (see [WithdrawReviewModel.hold]). */
    private val onHold: () -> Unit,
    /** Fresh verified inputs for the review. */
    private val onFresh: (WithdrawalFundingInputs) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val successHoldMillis: Long = SUCCESS_HOLD_MILLIS,
    private val shakeMillis: Long = SHAKE_MILLIS,
) {
    private val _state = MutableStateFlow(SubmitState())
    val state: StateFlow<SubmitState> = _state.asStateFlow()

    private val _effects = MutableSharedFlow<SubmitEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<SubmitEffect> = _effects.asSharedFlow()

    private var authorizationId: String? = null
    private var swipedAt: Long = 0L
    private var timer: Job? = null
    private var work: Job? = null

    /** The last outcome shown on a terminal screen, reported to [WithdrawGateway.seen] once it is up. */
    private var presented: WithdrawalOutcome? = null

    /** The swipe committed on a review: authorize on exactly [confirmation]'s inputs, then submit. */
    fun onConfirm(confirmation: ReviewConfirmation) {
        if (_state.value.holdsQuote) return
        swipedAt = clock()
        _state.value = SubmitState(phase = SubmitPhase.Submitting, signal = SwipeSignal.Loading)
        startTimer()
        work = scope.launch {
            val authorization = gateway.authorize(confirmation.inputs, confirmation.state.amountMicros)
                .getOrElse { refused(it, confirmation.inputs); return@launch }
            authorizationId = authorization.id
            val outcome = try {
                gateway.submit(authorization, swipedAt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Nothing says the send didn't go out: that is an unknown outcome, never a known failure.
                WithdrawalOutcome.Pending(swipedAt, e)
            }
            apply(outcome)
        }
    }

    /** A refusal before anything was signed. Fee-only and unrelated quote errors are told apart here. */
    private suspend fun refused(error: Throwable, reviewed: WithdrawalFundingInputs) {
        when {
            // Known before anything was signed: 3.6, then fresh terms in place.
            error.isFeeOnly() -> shakeAndRefresh()
            // The fee flag could not be read: nothing says the terms moved, so the same terms come back armed
            // as a new gesture. A retry re-reads the fee before anything is signed and is refused again if
            // it is still unreadable, so no stale terms can send.
            error is WithdrawalError.FeeUnavailable -> shakeAndRearm(reviewed)
            // A pool's sell fee moved and nothing else did. The authorizer reports it as "funding changed",
            // the same words as a balance that moved, so the fresh read decides which one this is.
            error.isFundingOutdated() && gateway.refresh(currency).getOrNull()?.onlyPoolFeesChangedFrom(reviewed) == true ->
                shakeAndRefresh()
            error is WithdrawalError.Unplannable -> showTray(SubmitTray.BalanceChanged)
            else -> showTray(SubmitTray.RateUnavailable)
        }
    }

    private suspend fun apply(outcome: WithdrawalOutcome) {
        when (outcome) {
            WithdrawalOutcome.Idle -> shakeAndRefresh()
            is WithdrawalOutcome.Pending -> {
                presented = null
                showTray(SubmitTray.StillProcessing)
            }

            is WithdrawalOutcome.Sent -> succeed(outcome)
            is WithdrawalOutcome.Failed -> {
                when (outcome.screen) {
                    WithdrawalScreen.StillProcessing -> showTray(SubmitTray.StillProcessing)
                    WithdrawalScreen.Sent -> Unit
                    WithdrawalScreen.PartialConversion -> fail(outcome, SubmitTray.PartialConversion)
                    WithdrawalScreen.StaleRate ->
                        if (outcome.completedSells == 0 && outcome.cause.isFeeOnly()) {
                            presented = outcome
                            shakeAndRefresh()
                        } else {
                            fail(outcome, SubmitTray.RateUnavailable)
                        }

                    WithdrawalScreen.BalanceChanged -> fail(outcome, SubmitTray.BalanceChanged)
                    WithdrawalScreen.FeeExceedsAmount -> fail(outcome, SubmitTray.FeeExceedsAmount)
                    WithdrawalScreen.NothingSent -> {
                        presented = outcome
                        shakeAndRefresh()
                    }

                    WithdrawalScreen.SendFailed -> fail(outcome, SubmitTray.SendFailed)
                }
            }
        }
    }

    private suspend fun succeed(outcome: WithdrawalOutcome.Sent) {
        timer?.cancel()
        val fromTray = _state.value.tray != null
        presented = outcome
        if (fromTray) {
            // Confirmed from 4.2: the receipt, without the check and the hold.
            _state.value = SubmitState(phase = SubmitPhase.Confirmed, receipt = outcome.receipt)
            return
        }
        _state.value = SubmitState(phase = SubmitPhase.Confirmed, signal = SwipeSignal.Success)
        _effects.tryEmit(SubmitEffect.SuccessHaptic)
        delay(successHoldMillis)
        _state.update { it.copy(receipt = outcome.receipt) }
    }

    private suspend fun fail(outcome: WithdrawalOutcome.Failed, tray: SubmitTray) {
        presented = outcome
        _state.update { it.copy(doneOnly = outcome.balanceAtOrBelowFee) }
        showTray(tray)
    }

    private suspend fun showTray(tray: SubmitTray) {
        timer?.cancel()
        if (tray != SubmitTray.StillProcessing) {
            // A failure keeps nothing of the terms it ran on: the review waits for fresh ones.
            onHold()
        }
        _state.update { it.copy(phase = SubmitPhase.Idle, signal = SwipeSignal.Rest, tray = tray, checking = false) }
        if (tray != SubmitTray.StillProcessing) {
            refreshReview()
        }
    }

    /** 3.6: the thumb flashes red with a cross and shakes, resets, and a fresh review is read in place. */
    private suspend fun shakeAndRefresh() {
        timer?.cancel()
        // The swipe plays its beat on the generation it was dragged on; the review is held once it is over.
        // Until then the phase is Failed, so nothing can be swiped or submitted from this card, and the
        // card stays undimmed with the retry line up instead of "Submitting withdrawal…".
        _state.value = SubmitState(phase = SubmitPhase.Failed, signal = SwipeSignal.Failure, retryNotice = true)
        delay(shakeMillis)
        onHold()
        _state.value = SubmitState(retryNotice = true)
        presented?.let { gateway.seen(it) }
        presented = null
        refreshReview()
    }

    /** 3.6 for an unreadable fee: the same beat, then the reviewed terms re-arm on a new generation. */
    private suspend fun shakeAndRearm(reviewed: WithdrawalFundingInputs) {
        timer?.cancel()
        _state.value = SubmitState(phase = SubmitPhase.Failed, signal = SwipeSignal.Failure, retryNotice = true)
        delay(shakeMillis)
        onHold()
        _state.value = SubmitState(retryNotice = true)
        presented?.let { gateway.seen(it) }
        presented = null
        onFresh(reviewed)
    }

    /** Fresh terms reach the review only when they are valid; a failed read leaves the swipe off. */
    private suspend fun refreshReview() {
        gateway.refresh(currency).onSuccess(onFresh)
    }

    private fun startTimer() {
        timer?.cancel()
        timer = scope.launch {
            delay((WithdrawalExecutor.STILL_PROCESSING_MILLIS - (clock() - swipedAt)).coerceAtLeast(0L))
            if (WithdrawalExecutor.stillProcessing(swipedAt, clock()) && _state.value.phase == SubmitPhase.Submitting) {
                showTray(SubmitTray.StillProcessing)
            }
        }
    }

    /** Check Status on 4.2: polls the withdrawal, and never submits. */
    fun onCheckStatus() {
        val id = authorizationId ?: return
        val s = _state.value
        if (s.tray != SubmitTray.StillProcessing || s.checking) return
        _state.update { it.copy(checking = true) }
        scope.launch {
            val outcome = try {
                gateway.checkStatus(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                WithdrawalOutcome.Pending(swipedAt, e)
            }
            when (outcome) {
                is WithdrawalOutcome.Pending, WithdrawalOutcome.Idle ->
                    _state.update { it.copy(checking = false, trayEpoch = it.trayEpoch + 1) }
                else -> apply(outcome)
            }
        }
    }

    /** The terminal screen for the outcome is up: the record can be marked seen. */
    fun onPresented() {
        val outcome = presented ?: return
        presented = null
        scope.launch { gateway.seen(outcome) }
    }

    /** Cancel on a failure tray: the tray closes and the review stays on its held card. */
    fun onCancel() {
        if (_state.value.tray == null) return
        _state.update { it.copy(tray = null) }
    }

    /** Try Again on 4.3a / 4.3c, Review Again on 4.3d: back to a review on fresh terms. */
    fun onTryAgain() {
        if (_state.value.tray == null) return
        _state.update { it.copy(tray = null) }
        scope.launch { refreshReview() }
    }

    fun onChangeAmount() {
        _state.update { it.copy(tray = null) }
        _effects.tryEmit(SubmitEffect.ChangeAmount)
    }

    /** Done, Close and back on a terminal screen. */
    fun onExit() {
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
