package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.amountentry.AmountEntryDelegate
import com.flipcash.shared.amountentry.AmountEntryLabel
import com.flipcash.shared.amountentry.AmountEntryStyle
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalPlanner
import com.flipcash.shared.payments.withdrawal.WithdrawalStatus
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.financial.Fiat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import java.math.BigDecimal
import java.math.RoundingMode

/** The words the amount screen's hint and action use, supplied by the screen's resources. */
internal class AmountCopy(
    val next: String,
    val enterUpTo: (String) -> String,
    val minimum: (String) -> String,
)

internal sealed interface AmountEffect {
    /** "Next" on an amount that can be funded and covers the minimum: the review callback. */
    data class Review(val amountMicros: Long, val currencyCode: String) : AmountEffect

    /** "Next" on a positive amount below fee + one minor unit: "Withdrawal Amount Too Small" (Q20). */
    data object TooSmall : AmountEffect
}

/**
 * The amount step of Withdraw to Wallet. The keypad is the shared [AmountEntryDelegate]; this decides
 * what it may confirm, in whole fiat micros from [WithdrawalPlanner] and never in doubles:
 *
 * - Over the ceiling disables "Next" ([AmountEntryDelegate] never checks the ceiling itself, so the
 *   gate goes through its `confirmEnabled`) and the hint turns to the error colour.
 * - Below fee + one minor unit keeps "Next" enabled, because tapping it explains why with a dialog
 *   (`requireMinimum` stays false).
 *
 * The ceiling is passed to the delegate floored to a whole minor unit, which is what the keypad can
 * type and keeps the hint's comparison from rounding an amount up into range.
 */
internal class WithdrawAmountModel(
    scope: CoroutineScope,
    private val exchange: Exchange,
    funding: Flow<WithdrawalFundingInputs?>,
    copy: AmountCopy,
) {
    val inputs: StateFlow<WithdrawalFundingInputs?> =
        funding.stateIn(scope, SharingStarted.Eagerly, null)

    private val confirmAllowed = MutableStateFlow(false)

    val maxAmount: StateFlow<Fiat?> = inputs
        .map { it?.let { i -> Fiat(WithdrawalPlanner.displayCeilingMicros(i.ceilingMicros(), i.minorDigits), i.currency) } }
        .stateIn(scope, SharingStarted.Eagerly, null)

    val minAmount: StateFlow<Fiat?> = inputs
        .map { it?.let { i -> Fiat(minimumOf(i), i.currency) } }
        .stateIn(scope, SharingStarted.Eagerly, null)

    val delegate = AmountEntryDelegate(
        exchange = exchange,
        scope = scope,
        style = AmountEntryStyle(
            actionLabel = AmountEntryLabel.Plain(copy.next),
            infoHint = copy.enterUpTo,
            overMaxHint = copy.enterUpTo,
            belowMinHint = copy.minimum,
            // A6: the bounds and the field name the display currency, as Review does.
            boundText = WithdrawReviewCopy::money,
            symbolFor = WithdrawReviewCopy::dollarPrefix,
        ),
        maxAmount = maxAmount,
        minimumAmount = minAmount,
        confirmEnabled = confirmAllowed,
    )

    private val _effects = MutableSharedFlow<AmountEffect>(extraBufferCapacity = 4)
    val effects: SharedFlow<AmountEffect> = _effects.asSharedFlow()

    /** [AmountEffect.Review] alone, for the callback that continues to the address step. */
    val reviews: SharedFlow<AmountEffect.Review> = _effects.asSharedFlow().filterIsInstance<AmountEffect.Review>()
        .shareIn(scope, SharingStarted.Eagerly)

    init {
        inputs
            .map { it?.currency }
            .distinctUntilChanged()
            .onEach { code -> code?.let { exchange.getCurrency(it.name)?.let(delegate::onCurrencyChanged) } }
            .launchIn(scope)

        combine(delegate.state, inputs) { state, i ->
            i != null && statusOf(i, microsOf(state.enteredAmount)) != WithdrawalStatus.OverCeiling
        }.onEach { confirmAllowed.value = it }.launchIn(scope)
    }

    fun onNext() {
        val i = inputs.value ?: return
        val micros = microsOf(delegate.state.value.enteredAmount)
        if (micros <= 0L) return
        when (statusOf(i, micros)) {
            WithdrawalStatus.OverCeiling -> Unit
            WithdrawalStatus.BelowMinimum -> _effects.tryEmit(AmountEffect.TooSmall)
            WithdrawalStatus.Ok -> _effects.tryEmit(AmountEffect.Review(micros, i.currency.name))
        }
    }

    private fun statusOf(i: WithdrawalFundingInputs, micros: Long): WithdrawalStatus =
        WithdrawalPlanner.status(
            amountMicros = micros,
            ceilingMicros = i.ceilingMicros(),
            minMicros = minimumOf(i),
        ).let { status ->
            // No amount up to the ceiling passes the fee: every one that isn't over it is too small, as on iOS.
            if (status == WithdrawalStatus.Ok && i.minAmountMicros() == null) WithdrawalStatus.BelowMinimum else status
        }

    companion object {
        /**
         * The smallest amount the keypad can take, as the hint names it and Next checks it: the first whole minor
         * unit whose send, less the conversion fees of the sales it needs, is past the flat fee by a minor unit
         * (B6). An amount covered by Dollars alone pays no fee, so it is the flat fee plus one unit; one that sells
         * pays the sell fee too, so it is a unit more. When no amount up to the ceiling reaches it, the flat fee plus
         * one minor unit stands in, as on iOS.
         */
        fun minimumOf(i: WithdrawalFundingInputs): Long =
            i.minAmountMicros() ?: WithdrawalPlanner.minimumMicros(i.flatFeeMicros, i.minorDigits)

        /** The keypad's amount as whole fiat micros. It types at most the currency's fraction digits. */
        fun microsOf(entered: Double): Long =
            BigDecimal.valueOf(entered).movePointRight(6).setScale(0, RoundingMode.HALF_UP).toLong()
    }
}
