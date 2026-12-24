package com.flipcash.app.transactions.internal

import android.content.ClipboardManager
import androidx.lifecycle.viewModelScope
import com.flipcash.app.blocklist.DmDestinationResolver
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.app.core.extensions.onResult
import com.flipcash.app.core.extensions.setText
import com.flipcash.app.core.feed.MessageMetadata
import com.flipcash.app.core.ui.forViewer
import com.flipcash.app.core.toast.SystemToastController
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.features.transactions.R
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.user.UserManager
import com.flipcash.shared.transactionhistory.ActivityFeedCoordinator
import com.flipcash.shared.transactionhistory.ResolvedTransaction
import com.flipcash.shared.transactionhistory.TransactionStatus
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.core.ID
import com.getcode.utils.base58
import com.getcode.solana.keys.PublicKey
import com.getcode.util.resources.ResourceHelper
import com.getcode.view.BaseViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The details screen for one activity entry.
 *
 * Holds an *observation* of the entry rather than a snapshot of it, because the screen outlives the
 * state it opened on: cancelling a cash link from this screen's own app bar completes as a feed
 * update, and the screen has to redraw from that. The same subscription is what fills in a
 * counterparty or a mint whose metadata lands after the screen is already up.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class TransactionDetailsViewModel @Inject constructor(
    feedCoordinator: ActivityFeedCoordinator,
    tokenCoordinator: TokenCoordinator,
    transactionController: TransactionOperations,
    clipboardManager: ClipboardManager,
    toastController: SystemToastController,
    userManager: UserManager,
    exchange: Exchange,
    resources: ResourceHelper,
    dmDestinations: DmDestinationResolver,
    dispatchers: DispatcherProvider,
) : BaseViewModel<TransactionDetailsViewModel.State, TransactionDetailsViewModel.Event>(
    initialState = State(),
    updateStateForEvent = updateStateForEvent,
    defaultDispatcher = dispatchers.Default,
) {

    /**
     * @param transaction The entry as drawn, null until the first read lands — which is also what
     * an id with nothing cached behind it stays at.
     */
    data class State(
        val id: ID? = null,
        val transaction: ResolvedTransaction? = null,
        /**
         * Where the counterparty button goes: their DM once it exists, their profile until then.
         * Null until it has resolved, or when the entry has no counterparty.
         */
        val counterpartDestination: AppRoute? = null,
    ) {
        val viewsProfile: Boolean get() = counterpartDestination is AppRoute.Messaging.Profile

        /**
         * Where "View Message" goes when the entry boosted a reaction: the chat, scrolled to and
         * flashing that message, through the route a message deeplink builds. Read straight off the
         * stored snapshot — it is not validated, so a deleted message or a chat the viewer has left
         * lands exactly where a stale message link does.
         */
        val boostedMessageRoute: AppRoute? get() = transaction?.details?.boostedReaction?.let { boost ->
            AppRoute.Messaging.Chat(
                identifier = ChatIdentifier.ByChatId(boost.chatId),
                jumpToMessageId = boost.messageId,
            )
        }

        /**
         * Where "View Request" goes when the entry paid a share of a request: the chat with that
         * request's details open over it. Read off the stored snapshot and not validated, so a
         * request that has since closed, or that the viewer can no longer read, is handled by
         * Request details itself. A boost wins if both are set.
         */
        val requestedPaymentRoute: AppRoute? get() {
            val details = transaction?.details ?: return null
            if (details.boostedReaction != null) return null
            val requested = details.requestedPayment ?: return null
            return AppRoute.Messaging.Chat(
                identifier = ChatIdentifier.ByChatId(requested.chatId),
                openRequestId = requested.paymentRequestId.base58,
            )
        }
    }

    sealed interface Event {
        data class OnIdProvided(val id: ID) : Event
        data class OnTransactionResolved(val transaction: ResolvedTransaction?) : Event
        data class OnCounterpartDestinationResolved(val destination: AppRoute?) : Event
        data object CopyId : Event
        data object OnCancelRequested : Event
        data class CancelTransfer(val vault: PublicKey) : Event
    }

    init {
        stateFlow.mapNotNull { it.id }
            .distinctUntilChanged()
            .flatMapLatest { feedCoordinator.transactionDetails(it) }
            .onEach { dispatchEvent(Event.OnTransactionResolved(it)) }
            .launchIn(viewModelScope)

        // A withdrawal's debit lands before its swap settles, so the entry can sit pending with
        // nothing else asking the server about it. While this screen shows one, re-read that entry
        // alone, one request at a time; the observation above redraws from the cache write. The
        // loop ends with the entry's pending state, and with the screen.
        viewModelScope.launch {
            stateFlow
                .map { it.transaction?.takeIf { awaitsSettlement(it) }?.message?.id }
                .distinctUntilChanged()
                .collectLatest { id ->
                    if (id == null) return@collectLatest
                    while (true) {
                        delay(SettlementPollMillis)
                        feedCoordinator.refreshEntry(id)
                    }
                }
        }

        stateFlow.map { it.transaction?.counterpartyId }
            .distinctUntilChanged()
            .flatMapLatest { userId ->
                if (userId == null) {
                    flowOf(null)
                } else {
                    dmDestinations.observeDmDestination(userId, ProfileOrigin.Transaction)
                }
            }
            .onEach { dispatchEvent(Event.OnCounterpartDestinationResolved(it)) }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.CopyId>()
            .mapNotNull { stateFlow.value.transaction?.details?.id }
            .onEach { id ->
                clipboardManager.setText(
                    text = id,
                    label = resources.getString(R.string.title_clipboardLabelTransactionId),
                )
                toastController.showToast(R.string.action_copied, replacePrevious = true)
            }.launchIn(viewModelScope)

        // Same confirm-then-cancel flow the history list uses (see TransactionHistoryViewModel): the
        // money sits in a gift-card vault until somebody opens the link, and the vault is the only
        // handle on it.
        eventFlow
            .filterIsInstance<Event.OnCancelRequested>()
            .mapNotNull { stateFlow.value.transaction?.message }
            .onEach { message ->
                val metadata = message.metadata as? MessageMetadata.IndirectlySentCrypto ?: return@onEach
                val formattedAmount = message.amount?.forViewer(exchange.preferredRate, exchange.rates())?.formatted()
                val title = formattedAmount?.let {
                    resources.getString(R.string.prompt_title_cancelTransferWithAmount, it)
                } ?: resources.getString(R.string.prompt_title_cancelTransferNoAmount)
                BottomBarManager.showAlert(
                    title = title,
                    message = resources.getString(R.string.prompt_description_cancelTransfer),
                    showScrim = true,
                    showCancel = false,
                    actions = buildList {
                        add(
                            BottomBarAction(
                                style = BottomBarManager.BottomBarButtonStyle.Filled,
                                text = resources.getString(R.string.action_cancelTransfer),
                            ) {
                                dispatchEvent(Event.CancelTransfer(vault = metadata.creator))
                            }
                        )

                        add(
                            BottomBarAction(
                                style = BottomBarManager.BottomBarButtonStyle.Text,
                                text = resources.getString(R.string.action_nevermind),
                            )
                        )
                    },
                )
            }.launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.CancelTransfer>()
            .mapNotNull { event ->
                val owner = userManager.accountCluster ?: return@mapNotNull null
                transactionController.cancelRemoteSend(
                    vault = event.vault,
                    owner = owner,
                )
            }.onResult(
                onError = {
                    BottomBarManager.showError(
                        title = resources.getString(R.string.error_title_failedToCancelTransfer),
                        message = resources.getString(R.string.error_description_failedToCancelTransfer),
                    )
                },
                onSuccess = {
                    // The screen stays open on the cancelled entry, so it needs the entry's new
                    // state written to the cache — the observation above redraws from it.
                    // Separate data (the feed row, the balances), and each reports a failure in its
                    // Result, so neither has to wait for the other.
                    viewModelScope.launch { feedCoordinator.checkPendingMessagesForUpdates() }
                    viewModelScope.launch { tokenCoordinator.update() }
                }
            ).launchIn(viewModelScope)
    }

    internal companion object {
        /** How often a still-settling withdrawal is re-read while its details are open. */
        const val SettlementPollMillis = 10_000L

        /** A withdrawal the feed has not yet settled one way or the other. */
        fun awaitsSettlement(transaction: ResolvedTransaction): Boolean =
            transaction.message.metadata is MessageMetadata.WithdrewCrypto &&
                transaction.details.status == TransactionStatus.Pending

        val updateStateForEvent: (Event) -> ((State) -> State) = { event ->
            when (event) {
                is Event.OnIdProvided -> { state -> state.copy(id = event.id) }
                is Event.OnTransactionResolved -> { state -> state.copy(transaction = event.transaction) }
                is Event.OnCounterpartDestinationResolved -> { state -> state.copy(counterpartDestination = event.destination) }
                Event.CopyId -> { state -> state }
                Event.OnCancelRequested -> { state -> state }
                is Event.CancelTransfer -> { state -> state }
            }
        }
    }
}
