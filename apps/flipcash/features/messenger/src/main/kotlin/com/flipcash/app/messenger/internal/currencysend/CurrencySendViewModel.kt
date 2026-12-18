package com.flipcash.app.messenger.internal.currencysend

import com.flipcash.app.messenger.internal.swipepay.SwipePayActions
import com.getcode.view.PaymentSuccessHoldDuration
import com.getcode.view.holdPaymentSuccess
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.analytics.SendContext
import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.DMSendEvents
import com.flipcash.analytics.events.TransferEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.analytics.analytics
import com.flipcash.app.analytics.analyticsId
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.features.messenger.R
import com.flipcash.services.models.TipAction
import com.flipcash.services.models.TipOrigin
import com.flipcash.services.user.UserManager
import com.flipcash.shared.amountentry.AmountEntryDelegate
import com.flipcash.shared.amountentry.AmountEntryLabel
import com.flipcash.shared.amountentry.AmountEntryStyle
import com.flipcash.app.core.ui.ConfirmationStyle
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.chatListFeed
import com.flipcash.shared.chat.ui.ConversationReference
import com.flipcash.shared.chat.ui.toConversationReference
import com.flipcash.shared.payments.TipPaymentDelegate
import com.flipcash.app.core.AppRoute
import com.flipcash.app.messenger.internal.payment.StartChattingPayer
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.SendLimit
import com.getcode.opencode.model.financial.Token
import com.getcode.solana.keys.Mint
import com.getcode.util.resources.ResourceHelper
import com.getcode.view.LoadingSuccessState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.flipcash.app.core.bill.Scannable
import javax.inject.Inject
import kotlin.math.min
import kotlin.time.Duration.Companion.milliseconds

/**
 * Send from Currency Info: an amount of one fixed currency, then the person to pay.
 *
 * The payment is the DM send's own: the same [VerifiedFiatCalculator] pricing and the same
 * [TipPaymentDelegate.send] a tip DM's composer ends in, so what lands in that DM is the cash
 * message a send from inside it would have produced. Nothing here opens the DM.
 */
@HiltViewModel
internal class CurrencySendViewModel @Inject constructor(
    private val exchange: Exchange,
    private val tokenCoordinator: TokenCoordinator,
    private val transactionController: TransactionController,
    private val chatCoordinator: ChatCoordinator,
    private val userManager: UserManager,
    private val resources: ResourceHelper,
    private val verifiedFiatCalculator: VerifiedFiatCalculator,
    private val tipPaymentDelegate: TipPaymentDelegate,
    private val analytics: FlipcashAnalytics,
    private val payer: StartChattingPayer,
) : ViewModel() {

    sealed interface Effect {
        data class OpenScreen(val route: AppRoute) : Effect
    }

    private val effects = Channel<Effect>(Channel.BUFFERED)
    val effectFlow: Flow<Effect> = effects.receiveAsFlow()

    enum class Stage { Amount, Recipients }

    data class State(
        val token: Token? = null,
        val stage: Stage = Stage.Amount,
        /** The amount typed on the first step, in the viewer's currency. */
        val amount: Fiat? = null,
        /** Null until the feed first emits, so an empty list means there is no one to offer. */
        val recipients: List<ConversationReference>? = null,
        val query: String = "",
        /** The person whose swipe sheet is up. */
        val selected: ConversationReference? = null,
        val sendProgress: LoadingSuccessState = LoadingSuccessState(),
    ) {
        val visibleRecipients: List<ConversationReference>?
            get() = recipients?.matching(query)
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val mint = MutableStateFlow<Mint?>(null)

    private val _bill = Channel<Scannable.Payable>(Channel.BUFFERED)

    /** A bill for the entered amount, priced and ready to present. */
    val bill: Flow<Scannable.Payable> = _bill.receiveAsFlow()

    private val _done = Channel<Unit>(Channel.BUFFERED)

    /** Fires once the checkmark has held, which is where the whole flow goes back to Currency Info. */
    val done: Flow<Unit> = _done.receiveAsFlow()

    private val maxAmount: StateFlow<Fiat?> = mint.filterNotNull()
        .flatMapLatest { mint ->
            combine(
                transactionController.limits,
                tokenCoordinator.balanceForToken(mint),
                exchange.observePreferredRate(),
            ) { limits, balance, rate ->
                val balanceInLocal = balance.convertingTo(rate)
                val sendLimit = limits?.sendLimitFor(rate.currency) ?: SendLimit.Zero
                Fiat(min(sendLimit.nextTransaction, balanceInLocal.toDouble()), rate.currency)
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val amountDelegate = AmountEntryDelegate(
        exchange = exchange,
        scope = viewModelScope,
        style = AmountEntryStyle(
            actionLabel = AmountEntryLabel.Plain(resources.getString(R.string.action_next)),
            actionStyle = ConfirmationStyle.Button,
            // "$X available" is drawn by the screen in its own style (see [availableText]), so the
            // delegate's own line stays empty until the entry goes over the limit.
            infoHint = { "" },
            overMaxHint = { resources.getString(R.string.subtitle_sendHintLimitExceeded, it) },
            standingHint = AmountEntryStyle.StandingHint.Ceiling,
        ),
        loadingState = MutableStateFlow(LoadingSuccessState()),
        maxAmount = maxAmount,
    )

    /** "$X available": what the line under the amount says (node 11622:1762), as iOS words it. */
    val availableText: StateFlow<String?> = maxAmount
        .map { max -> max?.let { resources.getString(R.string.subtitle_currencySendAvailable, it.formatted()) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    init {
        viewModelScope.launch {
            val selfId = userManager.accountId
            val chats = chatCoordinator.chatListFeed().first()
                .map { it.toConversationReference(selfId, emptyMap(), resources, exchange = exchange) }
            _state.update { it.copy(recipients = chats.currencySendRecipients()) }
        }
        exchange.observePreferredRate()
            .onEachCurrency()
    }

    private fun Flow<com.getcode.opencode.model.financial.Rate>.onEachCurrency() {
        viewModelScope.launch {
            collect { rate ->
                exchange.getCurrency(rate.currency.name)?.let(amountDelegate::onCurrencyChanged)
            }
        }
    }

    /** Pins the flow to [mint]. Called once; the currency never changes afterwards. */
    fun start(mint: Mint) {
        if (this.mint.value != null) return
        this.mint.value = mint
        _state.update { it.copy(token = tokenCoordinator.cachedToken(mint)) }
    }

    /** Next on the amount step: the typed amount stands, and Select Recipient comes up. */
    fun onAmountConfirmed() {
        val entered = amountDelegate.state.value.enteredAmount
        if (entered <= 0) return
        // Over balance (or the send limit) stops here rather than at the swipe.
        if (blockedAtAmount(entered)) return
        _state.update {
            it.copy(
                amount = Fiat(entered, exchange.preferredRate.currency),
                stage = Stage.Recipients,
            )
        }
    }

    private fun blockedAtAmount(entered: Double): Boolean {
        val token = _state.value.token ?: return false
        val rate = exchange.preferredRate
        val amount = Fiat(entered, rate.currency)
        val balance = tokenCoordinator.balanceForToken(token).convertingTo(rate)
        if (amount.valueGreaterThan(balance)) {
            payer.presentInsufficientBalance(onAddMoney = ::presentDeposit)
            return true
        }
        val limit = transactionController.limits.value?.sendLimitFor(rate.currency)
        if (limit != null && entered > limit.nextTransaction) {
            BottomBarManager.showAlert(
                resources.getString(R.string.error_title_sendLimitReached),
                resources.getString(R.string.error_description_sendLimitReached),
            )
            return true
        }
        return false
    }

    /** "Add Money" from a modal: the swipe sheet closes, then the deposit screen opens. */
    private fun presentDeposit() {
        _state.update { if (it.sendProgress.isIdle) it.copy(selected = null) else it }
        viewModelScope.launch {
            payer.depositRoute()?.let { effects.send(Effect.OpenScreen(it)) }
        }
    }

    /** Back from Select Recipient to the amount, which keeps what was typed. */
    fun onBackToAmount() {
        _state.update { it.copy(stage = Stage.Amount, query = "", selected = null) }
    }

    fun onQueryChanged(query: String) = _state.update { it.copy(query = query) }

    fun onRecipientTapped(chat: ConversationReference) {
        if (!_state.value.sendProgress.isIdle) return
        _state.update { it.copy(selected = chat) }
    }

    /** Closes the swipe sheet, back to the list. A send in flight can't be backed out of. */
    /** What the confirm sheet asks of this flow, in one place; see [SwipePayActions]. */
    val swipePayActions = SwipePayActions(onConfirm = ::send, onDismiss = ::onConfirmDismissed)

    fun onConfirmDismissed() {
        if (!_state.value.sendProgress.isIdle) return
        _state.update { it.copy(selected = null) }
    }

    /** Or Give As Cash: prices the entered amount in this currency and hands the bill to the screen. */
    fun giveAsCash() {
        val current = _state.value
        val token = current.token ?: return
        val amount = current.amount ?: return
        viewModelScope.launch {
            val verifiedFiat = verifiedFiatCalculator.compute(
                amount = amount,
                token = token,
                balance = tokenCoordinator.balanceForToken(token),
                rate = exchange.preferredRate,
            ).getOrElse { error ->
                val (title, message) = when (error) {
                    is ComputeVerifiedFiatError.AmountBelowMinimum ->
                        R.string.error_title_amountTooSmall to R.string.error_description_amountTooSmall
                    else -> R.string.error_title_staleRates to R.string.error_description_staleRates
                }
                BottomBarManager.showAlert(
                    title = resources.getString(title),
                    message = resources.getString(message),
                )
                return@launch
            }
            _bill.trySend(
                Scannable.Payable.forToken(
                    token = token,
                    amount = verifiedFiat.localFiat,
                    verifiedState = verifiedFiat.verifiedState,
                )
            )
        }
    }

    fun send() {
        val current = _state.value
        val recipient = current.selected ?: return
        val userId = recipient.userId ?: return
        val token = current.token ?: return
        val amount = current.amount ?: return
        if (!current.sendProgress.isIdle) return

        viewModelScope.launch {
            val owner = userManager.accountCluster ?: return@launch
            val rate = exchange.preferredRate
            _state.update { it.copy(sendProgress = LoadingSuccessState(loading = true)) }

            val verifiedFiat = verifiedFiatCalculator.compute(
                amount = amount,
                token = token,
                balance = tokenCoordinator.balanceForToken(token),
                rate = rate,
            ).getOrElse { error ->
                _state.update { it.copy(sendProgress = LoadingSuccessState()) }
                val (title, message) = when (error) {
                    is ComputeVerifiedFiatError.AmountBelowMinimum ->
                        R.string.error_title_amountTooSmall to R.string.error_description_amountTooSmall
                    else -> R.string.error_title_staleRates to R.string.error_description_currencySendStaleRates
                }
                BottomBarManager.showAlert(
                    title = resources.getString(title),
                    message = resources.getString(message),
                )
                return@launch
            }

            tipPaymentDelegate.send(
                userId = userId,
                verifiedFiat = verifiedFiat,
                token = token,
                source = owner.withTimelockForToken(token),
                origin = TipOrigin.CHAT,
                action = TipAction.SEND,
            ).onSuccess {
                holdPaymentSuccess(
                    show = { _state.update { it.copy(sendProgress = LoadingSuccessState(success = true)) } },
                    release = {
                        val sentAmount = verifiedFiat.localFiat.analytics
                        analytics.track(
                            TransferEvents.sentCash(AnalyticsState.SUCCESS, sentAmount, null, SendContext.DIRECT)
                        )
                        analytics.track(
                            DMSendEvents.sent(
                                recipientId = userId.analyticsId,
                                chatId = recipient.chatId.analyticsId,
                                sendBack = false,
                                state = AnalyticsState.SUCCESS,
                                amount = sentAmount,
                                error = null,
                            )
                        )
                        _done.trySend(Unit)
                    },
                )
            }.onFailure { cause ->
                _state.update { it.copy(sendProgress = LoadingSuccessState()) }
                val sentAmount = verifiedFiat.localFiat.analytics
                analytics.track(
                    TransferEvents.sentCash(
                        AnalyticsState.FAILURE,
                        sentAmount,
                        cause.analytics,
                        SendContext.DIRECT,
                    )
                )
                analytics.track(
                    DMSendEvents.sent(
                        recipientId = userId.analyticsId,
                        chatId = recipient.chatId.analyticsId,
                        sendBack = false,
                        state = AnalyticsState.FAILURE,
                        amount = sentAmount,
                        error = cause.analytics,
                    )
                )
                BottomBarManager.showError(
                    title = resources.getString(R.string.error_title_cashFailedToSend),
                    message = resources.getString(R.string.error_description_cashFailedToSend),
                )
            }
        }
    }
}
