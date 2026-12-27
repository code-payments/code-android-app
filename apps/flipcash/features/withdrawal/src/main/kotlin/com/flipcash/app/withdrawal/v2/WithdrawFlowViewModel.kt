package com.flipcash.app.withdrawal.v2

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.withdrawal.WithdrawSubmission
import com.flipcash.shared.payments.withdrawal.WithdrawalAuthorizer
import com.flipcash.shared.payments.withdrawal.WithdrawalFunding
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.solana.keys.base58
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import javax.inject.Inject

/** One review the address step opened: its model, and the submit model that owns what happens after a swipe. */
internal class WithdrawSession(
    val review: WithdrawReviewModel,
    val submit: WithdrawSubmitModel,
)

internal sealed interface FlowOpening {
    data object Idle : FlowOpening
    data object Loading : FlowOpening

    /** The verified inputs could not be read: nothing is shown that could be swiped. */
    data object Unavailable : FlowOpening
    data class Ready(val session: WithdrawSession) : FlowOpening
}

/**
 * Opens the review for an address the user confirmed. The owner, the destination and the exact verified
 * inputs the card is drawn from are fixed here; nothing above this can swipe a card with other terms.
 */
@HiltViewModel
internal class WithdrawFlowViewModel @Inject constructor(
    private val authorizer: WithdrawalAuthorizer,
    private val submission: WithdrawSubmission,
    private val funding: WithdrawalFunding,
    private val userManager: UserManager,
    private val tokens: TokenCoordinator,
) : ViewModel() {

    private val _opening = MutableStateFlow<FlowOpening>(FlowOpening.Idle)
    val opening: StateFlow<FlowOpening> = _opening.asStateFlow()

    private val _blocked = MutableStateFlow(false)

    /** An earlier withdrawal has no end yet. The flow closes back to its opener. */
    val blocked: StateFlow<Boolean> = _blocked.asStateFlow()

    private var job: Job? = null

    init {
        userManager.accountCluster?.let { owner ->
            submission.pauseEntryPolling(owner, viewModelScope)
            viewModelScope.launch { _blocked.value = submission.blocks(owner) }
        }
    }

    /** Names a funding source for the breakdown: Dollars, or the token's own name. */
    fun nameOf(id: String, dollars: String): String =
        if (id == WithdrawalFunding.DOLLARS_ID) {
            dollars
        } else {
            tokens.cachedTokens().firstOrNull { it.address.base58() == id }?.name ?: id
        }

    /** The image a token shows elsewhere in the app, for the breakdown's icons. Null when it has none. */
    fun imageOf(id: String): Any? =
        tokens.cachedTokens().firstOrNull { it.address.base58() == id }?.imageUrl

    fun open(result: WithdrawAddressResult, currencyCode: String) {
        job?.cancel()
        _opening.value = FlowOpening.Loading
        job = viewModelScope.launch {
            val owner = userManager.accountCluster
            val currency = CurrencyCode.tryValueOf(currencyCode)
            if (owner == null || currency == null) {
                _opening.value = FlowOpening.Unavailable
                return@launch
            }
            val inputs = authorizer.review(owner, currency).getOrNull()?.spendable(submission.availability())
            if (inputs == null) {
                _opening.value = FlowOpening.Unavailable
                return@launch
            }
            // The review starts collecting as soon as it exists, and a cached copy that replays on subscribe is
            // its first value. It waits here for the submit model that says whether the value may pass.
            val submit = CompletableDeferred<WithdrawSubmitModel>()
            // What the user swiped on stays on the card until the swipe is answered. `observe` leads with a null
            // while the currency preference loads, which says nothing about the card, so the flow starts at its
            // first real value. A null after that is a real loss and turns the card off.
            val live = funding.observe(submission::availability)
                .map { it?.spendable(submission.availability()) }
                .dropWhile { it == null }
                .filter { submit.await().admitsLive(it) }
            val refresh = MutableSharedFlow<WithdrawalFundingInputs?>(extraBufferCapacity = 4)
            val review = WithdrawReviewModel(
                scope = this,
                address = result.address,
                amountMicros = result.amountMicros,
                initial = inputs,
                funding = merge(live, refresh),
            )
            val submitting = WithdrawSubmitModel(
                scope = viewModelScope,
                gateway = WithdrawGatewayImpl(authorizer, submission, owner, result.destination, result.owner),
                currency = currency,
                onHold = review::hold,
                onFresh = { refresh.tryEmit(it) },
                onReplan = review::replan,
                onReplanOutdated = { review.replan(it, honorDrop = true) },
                onRearm = review::rearm,
                initial = inputs,
            )
            submit.complete(submitting)
            launch { review.confirmed.collect { submitting.onConfirm(it) } }
            _opening.value = FlowOpening.Ready(WithdrawSession(review, submitting))
        }
    }

    fun close() {
        job?.cancel()
        _opening.value = FlowOpening.Idle
    }
}
