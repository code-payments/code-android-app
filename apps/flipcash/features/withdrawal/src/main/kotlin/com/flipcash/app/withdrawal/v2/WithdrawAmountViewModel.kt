package com.flipcash.app.withdrawal.v2

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.features.withdrawal.R
import com.flipcash.shared.payments.withdrawal.WithdrawSubmission
import com.flipcash.shared.payments.withdrawal.WithdrawalFunding
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.exchange.Exchange
import com.getcode.util.resources.ResourceHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import javax.inject.Inject

/** What the amount step hands the next step: a fundable amount at or above fee + one minor unit. */
internal data class WithdrawAmountResult(
    val amountMicros: Long,
    val currencyCode: String,
    val flatFeeMicros: Long,
)

@HiltViewModel
internal class WithdrawAmountViewModel @Inject constructor(
    private val resources: ResourceHelper,
    exchange: Exchange,
    funding: WithdrawalFunding,
    submission: WithdrawSubmission,
) : ViewModel() {

    private val model = WithdrawAmountModel(
        scope = viewModelScope,
        exchange = exchange,
        funding = funding.observe(submission::availability).map { it?.spendable(submission.availability()) },
        copy = AmountCopy(
            next = resources.getString(R.string.withdrawV2_amount_next),
            enterUpTo = { resources.getString(R.string.withdrawV2_amount_enterUpTo, it) },
            minimum = { resources.getString(R.string.withdrawV2_amount_minimum, it) },
        ),
    )

    val controller get() = model.delegate

    /** The review callback: collected by whatever hosts the step. Money isn't connected to it yet. */
    val review: SharedFlow<AmountEffect.Review> = model.reviews

    init {
        model.effects.onEach { effect ->
            if (effect is AmountEffect.TooSmall) {
                BottomBarManager.showInfo(
                    title = resources.getString(R.string.withdrawV2_amount_tooSmall_title),
                    message = resources.getString(R.string.withdrawV2_amount_tooSmall_body),
                )
            }
        }.launchIn(viewModelScope)
    }

    fun onNext() = model.onNext()

    fun flatFeeMicros(): Long = model.inputs.value?.flatFeeMicros ?: 0L
}
