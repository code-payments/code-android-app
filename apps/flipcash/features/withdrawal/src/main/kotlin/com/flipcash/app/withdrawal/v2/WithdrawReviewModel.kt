package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.payments.withdrawal.ExecutableWithdrawalPlan
import com.flipcash.shared.payments.withdrawal.QuoteLanding
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalLeg
import com.flipcash.shared.payments.withdrawal.WithdrawalQuoteLanding
import com.getcode.opencode.model.financial.CurrencyCode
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

/**
 * The numbers 3.5c states, in whole USDC cents as displayed: the estimate on screen before the refresh
 * and the one that landed. The difference is of those two figures, so the callout always adds up.
 */
internal data class QuoteDrop(val previousCents: Long, val newCents: Long) {
    /** What the callout writes in parentheses (the copy supplies the sign). */
    val differenceCents: Long get() = newCents - previousCents
}

internal data class ReviewState(
    val address: String,
    val currency: CurrencyCode,
    val card: ReviewCard,
    val amountMicros: Long,
    val flatFeeMicros: Long,
    /** Every conversion fee added up, in whole minor units as displayed. */
    val conversionFeeMicros: Long,
    /** The planner's receive in the display currency: amount less the flat fee. Not what is shown. */
    val receiveMicros: Long,
    /**
     * "You receive" on a Dollars-only card, "Estimated to receive" on a mixed one, in whole USDC cents:
     * the net USD the swipe signs, which is also what the receipt shows. Q45 compares this figure.
     */
    val receiveUsdcCents: Long,
    /** The plan's legs with their figures in whole minor units as displayed. Their quarks are what is signed. */
    val legs: List<WithdrawalLeg>,
    /** The fee rate the conversion-fees tray names, in basis points. */
    val conversionRateBps: Int,
    val phase: ReviewPhase = ReviewPhase.Ready,
    val pill: QuotePill = QuotePill.None,
    /** The USDC cents shown before the last 3.5b landing; the value rolls from it. Null otherwise. */
    val rollFromUsdcCents: Long? = null,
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

/**
 * A confirmed review: the swipe committed on [ReviewState.generation]. [inputs] is the exact verified
 * review the card was drawn from, so the authorization is made from what the user saw and nothing newer.
 */
internal data class ReviewConfirmation(val state: ReviewState, val inputs: WithdrawalFundingInputs)

/**
 * The review step of Withdraw to Wallet, and its quote refresh (D1).
 *
 * The estimate is the client's own plan: no server quote exists. It is shown in USDC: the
 * net USD the swipe signs, to the cent, at the rate the wallet was valued with. Every
 * [funding] emission replans the amount; when something the card shows changed, the review refreshes
 * (3.5), holds the previous estimate on screen for [refreshMillis], and lands against the displayed USDC
 * cents on screen before the refresh:
 *
 * - up, unchanged, or down by 1% or less: 3.5b. The swipe re-enables and "Updated" shows for [pillMillis].
 * - down by more than 1%: 3.5c, whatever the dollar size. The baseline stays where it was, so a second
 *   small move cannot launder the drop.
 *
 * 3.5c is a lock, not a phase: from the landing until [onAccept] nothing re-arms the swipe. Later
 * emissions (a second move, the plan going unavailable and coming back) update the numbers and the
 * callout in place and stay on 3.5c. [onAccept] moves the baseline, clears the lock and bumps the
 * generation, so the swipe that follows is a fresh gesture from rest.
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
    private val currency = initial.currency

    /** The inputs the card on screen was drawn from. A confirmation carries these and no others. */
    private var shown: WithdrawalFundingInputs = initial

    /** Set by [hold]: the swipe stays off until fresh valid inputs land, even on a Dollars-only card. */
    private var held = false

    private val _state = initial.plan(amountMicros).let { plan ->
        val first = stateFor(address, plan, initial)
        MutableStateFlow(
            (first ?: placeholder(address, plan, initial)).copy(
                phase = if (first != null && plan.isOk()) ReviewPhase.Ready else ReviewPhase.Unavailable,
            ),
        )
    }
    val state: StateFlow<ReviewState> = _state.asStateFlow()

    private val _confirmed = MutableSharedFlow<ReviewConfirmation>(extraBufferCapacity = 1)

    /** Collected by whatever sends the withdrawal. D1 has no collector. */
    val confirmed: SharedFlow<ReviewConfirmation> = _confirmed.asSharedFlow()

    /** The USDC cents 3.5b and 3.5c measure against: the estimate on screen before the refresh. */
    private var baselineCents: Long = _state.value.receiveUsdcCents

    /** 3.5c's lock: set when a landing drops past 1%, cleared only by [onAccept]. */
    private var locked = false

    /** The latest plan, landed or not, so a refresh already under way is compared with what it is heading to. */
    private var target: ReviewState = _state.value
    private var pending: Job? = null
    private var pillJob: Job? = null
    private var pendingInputs: WithdrawalFundingInputs? = null

    init {
        funding.onEach(::onFunding).launchIn(scope)
    }

    /**
     * The swipe committed on [generation]. Returns whether it was accepted: only an armed swipe on the
     * current generation counts, so a drag that began before a refresh can never submit.
     */
    fun onConfirm(generation: Int): Boolean {
        val s = _state.value
        if (locked || !s.canSwipe || s.generation != generation) return false
        _confirmed.tryEmit(ReviewConfirmation(s, shown))
        return true
    }

    /**
     * A withdrawal was refused on these terms: the swipe goes away and the generation moves, so nothing drawn
     * from them can be signed. Only fresh valid inputs from [funding] bring the swipe back, as a new gesture.
     * A refresh that never arrives leaves it off.
     */
    fun hold() {
        cancelRefresh()
        held = true
        val s = _state.value
        _state.value = s.copy(phase = ReviewPhase.Unavailable, pill = QuotePill.None, rollFromUsdcCents = null, generation = s.generation + 1)
    }

    /**
     * The swipe was refused and nothing is known to have moved (the fee could not be read): the [inputs] the
     * card was drawn from arm again on a new generation, as a new gesture from rest. It is not a refresh, so
     * there is no "Updating quote…" and no "Updated". A lock (3.5c) or a card these inputs no longer fit
     * stays off, as [hold] left it: only [onAccept] or fresh valid inputs from [funding] lift those.
     */
    fun rearm(inputs: WithdrawalFundingInputs) {
        cancelRefresh()
        val s = _state.value
        val plan = inputs.plan(amountMicros)
        val next = stateFor(s.address, plan, inputs)
        if (locked || inputs.currency != currency || next == null || !plan.isOk() || plan.card() != s.card) return
        shown = inputs
        held = false
        target = next
        _state.value = next.copy(phase = ReviewPhase.Ready, pill = QuotePill.None, generation = s.generation + 1)
    }

    /**
     * Review Again after some of the currencies were converted (4.3d): the user asked for this card, so it is
     * planned from [inputs] as a new one, of whichever kind they need. A live emission never changes the kind.
     *
     * With [honorDrop] (the authorizer refused a swipe because the funding moved) the swiped estimate stays the
     * baseline: when the new one is lower by more than the landing threshold, 3.5c shows it first on the new
     * card, and Accept is what arms the swipe.
     */
    fun replan(inputs: WithdrawalFundingInputs, honorDrop: Boolean = false) {
        cancelRefresh()
        val s = _state.value
        val plan = inputs.plan(amountMicros)
        val next = stateFor(s.address, plan, inputs)
        if (inputs.currency != currency || next == null || !plan.isOk()) {
            _state.value = s.copy(phase = ReviewPhase.Unavailable, pill = QuotePill.None, rollFromUsdcCents = null)
            return
        }
        shown = inputs
        held = false
        target = next
        if (honorDrop) {
            if (WithdrawalQuoteLanding.landing(baselineCents, next.receiveUsdcCents) == QuoteLanding.Dropped) {
                locked = true
                _state.value = next.copy(
                    phase = ReviewPhase.Dropped,
                    pill = QuotePill.None,
                    rollFromUsdcCents = null,
                    drop = QuoteDrop(previousCents = baselineCents, newCents = next.receiveUsdcCents),
                    generation = s.generation + 1,
                )
                return
            }
        }
        locked = false
        baselineCents = next.receiveUsdcCents
        _state.value = next.copy(phase = ReviewPhase.Ready, generation = s.generation + 1)
    }

    /** "Accept New Amount" on 3.5c: back to 3.4 with the new estimate and a swipe at rest. */
    fun onAccept() {
        val s = _state.value
        if (!locked || s.phase != ReviewPhase.Dropped) return
        locked = false
        baselineCents = s.receiveUsdcCents
        target = s
        _state.value = s.copy(
            phase = ReviewPhase.Ready,
            pill = QuotePill.None,
            rollFromUsdcCents = null,
            drop = null,
            generation = s.generation + 1,
        )
    }

    private fun onFunding(inputs: WithdrawalFundingInputs?) {
        val s = _state.value
        val plan = inputs?.plan(amountMicros)
        val next = if (inputs != null && plan != null) stateFor(s.address, plan, inputs) else null
        if (inputs == null || plan == null || next == null ||
            inputs.currency != currency || !plan.isOk() || plan.card() != s.card
        ) {
            // No inputs (a missing rate included), or a plan that no longer fits this review. The lock,
            // if any, outlives this: recovery lands back on 3.5c, never on an armed swipe.
            cancelRefresh()
            target = s
            _state.value = s.copy(phase = ReviewPhase.Unavailable, pill = QuotePill.None, rollFromUsdcCents = null)
            return
        }
        if (locked) {
            // 3.5c stays up: the numbers follow the plan and the callout restates previous, new and
            // difference, but no refresh runs and the swipe stays gone until the user accepts.
            cancelRefresh()
            shown = inputs
            val landed = next.copy(
                phase = ReviewPhase.Dropped,
                pill = QuotePill.None,
                drop = QuoteDrop(previousCents = baselineCents, newCents = next.receiveUsdcCents),
                generation = s.generation,
            )
            target = landed
            _state.value = landed
            return
        }
        if (s.card == ReviewCard.DollarsOnly) {
            // No estimate, so no quote: the numbers follow the plan quietly. After a hold they come back
            // armed on a new generation, which is a new gesture from rest, and with no pill or accept.
            shown = inputs
            val lifted = held
            held = false
            _state.value = next.copy(generation = if (lifted) s.generation + 1 else s.generation)
            baselineCents = next.receiveUsdcCents
            target = _state.value
            return
        }
        if (s.phase != ReviewPhase.Unavailable && next.sameCardAs(target)) return
        target = next
        pendingInputs = inputs
        held = false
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
            rollFromUsdcCents = null,
            drop = null,
            generation = s.generation + 1,
        )
        pending = scope.launch {
            delay(refreshMillis)
            land(next)
        }
    }

    private fun land(next: ReviewState) {
        pendingInputs?.let { shown = it }
        val onScreen = _state.value
        val previous = baselineCents
        // Cents, not micros: the percentage is of the figure the user is looking at.
        when (WithdrawalQuoteLanding.landing(previous, next.receiveUsdcCents)) {
            QuoteLanding.Updated -> {
                baselineCents = next.receiveUsdcCents
                _state.value = next.copy(
                    phase = ReviewPhase.Ready,
                    pill = QuotePill.Updated,
                    rollFromUsdcCents = onScreen.receiveUsdcCents.takeIf { it != next.receiveUsdcCents },
                    generation = onScreen.generation,
                )
                pillJob = scope.launch {
                    delay(pillMillis)
                    _state.value = _state.value.copy(pill = QuotePill.None, rollFromUsdcCents = null)
                }
            }

            QuoteLanding.Dropped -> {
                locked = true
                _state.value = next.copy(
                    phase = ReviewPhase.Dropped,
                    pill = QuotePill.None,
                    drop = QuoteDrop(previousCents = previous, newCents = next.receiveUsdcCents),
                    generation = onScreen.generation,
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

    /** The state for [plan], or null while its display-currency receive can't be shown in USDC. */
    private fun stateFor(
        address: String,
        plan: ExecutableWithdrawalPlan,
        inputs: WithdrawalFundingInputs,
    ): ReviewState? {
        val receiveMicros = plan.receiveMicros ?: 0L
        if (inputs.usdcCents(receiveMicros) == null) return null
        val cents = if (plan.receiveMicros == null) 0L else inputs.signedNetCents(plan)
        return build(address, plan, inputs, receiveMicros, cents)
    }

    /** The state to hold when [stateFor] has nothing: zeros, and the caller marks it unavailable. */
    private fun placeholder(
        address: String,
        plan: ExecutableWithdrawalPlan,
        inputs: WithdrawalFundingInputs,
    ): ReviewState = build(address, plan, inputs, plan.receiveMicros ?: 0L, 0L)

    private fun build(
        address: String,
        plan: ExecutableWithdrawalPlan,
        inputs: WithdrawalFundingInputs,
        receiveMicros: Long,
        cents: Long,
    ): ReviewState {
        val conversions = plan.legs.filter { it.conversion }
        val rates = conversions.map { it.sellFeeBps }.distinct()
        return ReviewState(
            address = address,
            currency = inputs.currency,
            card = if (plan.isMixed) ReviewCard.Mixed else ReviewCard.DollarsOnly,
            amountMicros = amountMicros,
            flatFeeMicros = inputs.flatFeeMicros,
            conversionFeeMicros = inputs.shownConversionFeeMicros(plan),
            receiveMicros = receiveMicros,
            receiveUsdcCents = cents,
            legs = inputs.shownLegs(plan),
            conversionRateBps = rates.singleOrNull() ?: HOUSE_SELL_FEE_BPS,
        )
    }

    private fun ReviewState.sameCardAs(other: ReviewState) =
        receiveMicros == other.receiveMicros &&
            receiveUsdcCents == other.receiveUsdcCents &&
            conversionFeeMicros == other.conversionFeeMicros &&
            flatFeeMicros == other.flatFeeMicros &&
            legs == other.legs

    companion object {
        /** Long enough for "Updating quote…" to be read; the plan itself is computed on the device. */
        const val DEFAULT_REFRESH_MILLIS = 600L
        const val UPDATED_PILL_MILLIS = 2_000L
    }
}
