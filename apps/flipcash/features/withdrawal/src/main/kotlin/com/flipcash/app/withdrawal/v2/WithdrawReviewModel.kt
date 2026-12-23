package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.payments.withdrawal.ExecutableWithdrawalPlan
import com.flipcash.shared.payments.withdrawal.QuoteLanding
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalLeg
import com.flipcash.shared.payments.withdrawal.WithdrawalQuoteLanding
import com.getcode.opencode.model.financial.HOUSE_SELL_FEE_BPS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/** Which card the review draws. A Dollars-only review has no estimate and no quote (Q19, Q45). */
internal enum class ReviewCard { DollarsOnly, Mixed }

/** What the swipe, the callout and the pill are doing. */
internal enum class ReviewPhase {
    /** 3.1–3.4, and 3.5b once the quote has landed: the swipe is armed. */
    Ready,

    /** 3.5: the quote is refreshing. The previous estimate stays visible and the swipe is disabled. */
    Refreshing,

    /** 3.5c: the estimate fell by more than 1%. Nothing can be submitted until it is accepted. */
    Dropped,

    /**
     * The plan no longer fits the review the user opened: it stopped being sendable, it flipped between
     * Dollars-only and mixed, or the display currency changed. The numbers on screen are the last good
     * ones and the swipe is unavailable. The design is silent on this case.
     */
    Unavailable,
}

/** The pill under the card. */
internal enum class QuotePill { None, Updating, Updated }

/** The numbers 3.5c states: the estimate on screen before the refresh and the one that landed. */
internal data class QuoteDrop(val previousMicros: Long, val newMicros: Long) {
    /** What the callout writes in parentheses, as a magnitude (the copy supplies the sign). */
    val differenceMicros: Long get() = newMicros - previousMicros
}

internal data class ReviewState(
    val address: String,
    val currencyCode: String,
    val card: ReviewCard,
    val amountMicros: Long,
    val flatFeeMicros: Long,
    val conversionFeeMicros: Long,
    /** "You receive" on a Dollars-only card, "Estimated to receive" on a mixed one. */
    val receiveMicros: Long,
    val legs: List<WithdrawalLeg>,
    /** The fee rate the conversion-fees tray names, in basis points. */
    val conversionRateBps: Int,
    val phase: ReviewPhase = ReviewPhase.Ready,
    val pill: QuotePill = QuotePill.None,
    /** The estimate shown before the last 3.5b landing; the value rolls from it. Null otherwise. */
    val rollFromMicros: Long? = null,
    val drop: QuoteDrop? = null,
    /**
     * Bumps whenever a swipe in flight must be cancelled and a fresh gesture from rest is needed: when a
     * refresh starts and when 3.5c is accepted. The screen keys the swipe on it.
     */
    val generation: Int = 0,
) {
    /** Whether the swipe control shows and may commit. */
    val canSwipe: Boolean get() = phase == ReviewPhase.Ready

    /** The warning line shows wherever the swipe shows (Q18): not on 3.5c. */
    val showsWarning: Boolean get() = phase != ReviewPhase.Dropped

    /** "Accept New Amount" stands where the swipe was (3.5c). */
    val showsAccept: Boolean get() = phase == ReviewPhase.Dropped

    val isMixed: Boolean get() = card == ReviewCard.Mixed
}

/** A confirmed review: the swipe committed on [generation]. D2 owns what happens next. */
internal data class ReviewConfirmation(val state: ReviewState)

/**
 * The review step of Withdraw to Wallet, and its quote refresh (D1).
 *
 * The estimate is the client's own plan: no server quote exists. Every [funding] emission replans the
 * amount; when something the card shows changed, the review refreshes (3.5), holds the previous estimate
 * on screen for [refreshMillis], and lands against the estimate on screen before the refresh:
 *
 * - up, unchanged, or down by 1% or less: 3.5b. The swipe re-enables and "Updated" shows for [pillMillis].
 * - down by more than 1%: 3.5c, whatever the dollar size. The baseline stays where it was, so a second
 *   small move cannot launder the drop; "Accept New Amount" moves it ([onAccept]).
 *
 * Nothing leaves this model except [confirmed], and only from an armed swipe on the current generation.
 * It does not touch Money.
 */
internal class WithdrawReviewModel(
    private val scope: CoroutineScope,
    address: String,
    private val amountMicros: Long,
    initial: WithdrawalFundingInputs,
    funding: Flow<WithdrawalFundingInputs?>,
    private val refreshMillis: Long = DEFAULT_REFRESH_MILLIS,
    private val pillMillis: Long = UPDATED_PILL_MILLIS,
) {
    private val currencyCode = initial.currency.name

    private val _state = initial.plan(amountMicros).let { plan ->
        MutableStateFlow(
            stateFor(address, plan, initial).copy(
                phase = if (plan.isOk()) ReviewPhase.Ready else ReviewPhase.Unavailable,
            ),
        )
    }
    val state: StateFlow<ReviewState> = _state.asStateFlow()

    private val _confirmed = MutableSharedFlow<ReviewConfirmation>(extraBufferCapacity = 1)

    /** Collected by whatever sends the withdrawal. D1 has no collector. */
    val confirmed: SharedFlow<ReviewConfirmation> = _confirmed.asSharedFlow()

    /** The estimate 3.5b and 3.5c measure against: the one on screen before the refresh. */
    private var baselineMicros: Long = _state.value.receiveMicros

    /** The latest plan, landed or not, so a refresh already under way is compared with what it is heading to. */
    private var target: ReviewState = _state.value
    private var pending: Job? = null
    private var pillJob: Job? = null

    init {
        funding.onEach { it?.let(::onFunding) }.launchIn(scope)
    }

    /**
     * The swipe committed on [generation]. Returns whether it was accepted: only an armed swipe on the
     * current generation counts, so a drag that began before a refresh can never submit.
     */
    fun onConfirm(generation: Int): Boolean {
        val s = _state.value
        if (!s.canSwipe || s.generation != generation) return false
        _confirmed.tryEmit(ReviewConfirmation(s))
        return true
    }

    /** "Accept New Amount" on 3.5c: back to 3.4 with the new estimate and a swipe at rest. */
    fun onAccept() {
        val s = _state.value
        if (s.phase != ReviewPhase.Dropped) return
        baselineMicros = s.receiveMicros
        _state.value = s.copy(
            phase = ReviewPhase.Ready,
            pill = QuotePill.None,
            rollFromMicros = null,
            drop = null,
            generation = s.generation + 1,
        )
    }

    private fun onFunding(inputs: WithdrawalFundingInputs) {
        val s = _state.value
        val plan = inputs.plan(amountMicros)
        if (inputs.currency.name != currencyCode || !plan.isOk() || plan.card() != s.card) {
            cancelRefresh()
            target = s
            _state.value = s.copy(phase = ReviewPhase.Unavailable, pill = QuotePill.None, rollFromMicros = null)
            return
        }
        val next = stateFor(s.address, plan, inputs)
        if (s.card == ReviewCard.DollarsOnly) {
            // No estimate, so no quote: the numbers follow the plan quietly.
            _state.value = next.copy(generation = s.generation)
            baselineMicros = next.receiveMicros
            target = _state.value
            return
        }
        if (s.phase != ReviewPhase.Unavailable && next.sameCardAs(target)) return
        target = next
        refresh(next)
    }

    /** 3.5: keep what is on screen, disable the swipe, cancel any drag, and land after [refreshMillis]. */
    private fun refresh(next: ReviewState) {
        pending?.cancel()
        pillJob?.cancel()
        val s = _state.value
        _state.value = s.copy(
            phase = ReviewPhase.Refreshing,
            pill = QuotePill.Updating,
            rollFromMicros = null,
            drop = null,
            generation = s.generation + 1,
        )
        pending = scope.launch {
            delay(refreshMillis)
            land(next)
        }
    }

    private fun land(next: ReviewState) {
        val shown = _state.value
        val previous = baselineMicros
        when (WithdrawalQuoteLanding.landing(previous, next.receiveMicros)) {
            QuoteLanding.Updated -> {
                baselineMicros = next.receiveMicros
                _state.value = next.copy(
                    phase = ReviewPhase.Ready,
                    pill = QuotePill.Updated,
                    rollFromMicros = shown.receiveMicros.takeIf { it != next.receiveMicros },
                    generation = shown.generation,
                )
                pillJob = scope.launch {
                    delay(pillMillis)
                    _state.value = _state.value.copy(pill = QuotePill.None, rollFromMicros = null)
                }
            }

            QuoteLanding.Dropped -> {
                _state.value = next.copy(
                    phase = ReviewPhase.Dropped,
                    pill = QuotePill.None,
                    drop = QuoteDrop(previousMicros = previous, newMicros = next.receiveMicros),
                    generation = shown.generation,
                )
            }
        }
    }

    private fun cancelRefresh() {
        pending?.cancel()
        pillJob?.cancel()
    }

    private fun ExecutableWithdrawalPlan.isOk() = isDollarsOnly || isMixed

    private fun ExecutableWithdrawalPlan.card() = if (isMixed) ReviewCard.Mixed else ReviewCard.DollarsOnly

    private fun stateFor(
        address: String,
        plan: ExecutableWithdrawalPlan,
        inputs: WithdrawalFundingInputs,
    ): ReviewState {
        val conversions = plan.legs.filter { it.conversion }
        val rates = conversions.map { it.sellFeeBps }.distinct()
        return ReviewState(
            address = address,
            currencyCode = inputs.currency.name,
            card = if (plan.isMixed) ReviewCard.Mixed else ReviewCard.DollarsOnly,
            amountMicros = amountMicros,
            flatFeeMicros = inputs.flatFeeMicros,
            conversionFeeMicros = plan.conversionFeeMicros ?: 0L,
            receiveMicros = plan.receiveMicros ?: 0L,
            legs = plan.legs,
            conversionRateBps = rates.singleOrNull() ?: HOUSE_SELL_FEE_BPS,
        )
    }

    private fun ReviewState.sameCardAs(other: ReviewState) =
        receiveMicros == other.receiveMicros &&
            conversionFeeMicros == other.conversionFeeMicros &&
            flatFeeMicros == other.flatFeeMicros &&
            legs == other.legs

    companion object {
        /** Long enough for "Updating quote…" to be read; the plan itself is computed on the device. */
        const val DEFAULT_REFRESH_MILLIS = 600L
        const val UPDATED_PILL_MILLIS = 2_000L
    }
}
