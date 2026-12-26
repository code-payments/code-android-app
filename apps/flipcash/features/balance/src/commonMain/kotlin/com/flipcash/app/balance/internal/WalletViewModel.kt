package com.flipcash.app.balance.internal

import androidx.lifecycle.viewModelScope
import com.flipcash.analytics.AddMoneySource
import com.flipcash.analytics.events.AddMoneyEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.core.AppRoute
import com.flipcash.shared.transactionhistory.ActivityFeedCoordinator
import com.flipcash.shared.transactionhistory.FeedSyncState
import com.flipcash.shared.transactionhistory.ProcessingWithdrawal
import com.flipcash.shared.transactionhistory.TransactionListItem
import com.flipcash.shared.transactionhistory.TransactionRouter
import com.flipcash.app.funding.PurchaseMethodController
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.toMoneyPurpose
import com.flipcash.app.tokens.WalletReveal
import com.flipcash.app.tokens.WalletRevealCoordinator
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.services.internal.model.thirdparty.OnRampProvider
import com.flipcash.services.user.AuthState
import com.flipcash.services.user.UserManager
import com.flipcash.libs.coroutines.DispatcherProvider
import com.getcode.opencode.model.financial.Rate
import com.getcode.utils.TraceType
import com.getcode.utils.trace
import com.getcode.view.BaseViewModel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

/**
 * Shared wallet-tab view model. Android injects it through [HiltWalletViewModel]; desktop builds it
 * from its own graph.
 */
open class WalletViewModel @Inject constructor(
    userManager: UserManager,
    userFlags: UserFlagsCoordinator,
    dispatchers: DispatcherProvider,
    purchaseMethodController: PurchaseMethodController,
    analytics: FlipcashAnalytics,
    feedCoordinator: ActivityFeedCoordinator,
    tokenCoordinator: TokenCoordinator,
    walletReveal: WalletRevealCoordinator,
    transactionRouter: TransactionRouter = TransactionRouter.DetailsOnly,
) : BaseViewModel<WalletViewModel.State, WalletViewModel.Event>(
    initialState = State(),
    updateStateForEvent = updateStateForEvent,
    defaultDispatcher = dispatchers.Default,
) {
    data class State(
        val preferredOnRampProvider: OnRampProvider.Defined? = null,
        /**
         * Whether the account has added money, or `null` while that is still unknown. Every
         * answer reads "no" before its source has reported, so `null` is what keeps the Add Money
         * row from being drawn at an account that is simply not loaded yet.
         *
         * Published off local reads (the feed's own cache and the held balance), so this lands
         * without waiting on the network.
         */
        val receivedMoney: Boolean? = null,
        /**
         * Preview of the most recent unified cross-token activity — at most [activityPreviewSize] + 1
         * rows. The coordinator owns the mapping and enforces the limit; the full paged history is a
         * separate dive-in screen. The extra row is never listed: it is how a screen tells that
         * history lies past the [activityPreviewSize] rows it lists.
         */
        val transactions: List<TransactionListItem> = emptyList(),
        /**
         * How many rows [transactions] previews: [RECENT_PREVIEW_COUNT] for the wallet,
         * [MONEY_PREVIEW_COUNT] for the Money tab, whose activity runs to the bottom of the screen.
         * Set by the screen, since only it knows which layout it draws.
         */
        val activityPreviewSize: Int = RECENT_PREVIEW_COUNT,
        val feedSyncState: FeedSyncState = FeedSyncState.Unknown,
        /** Whether the account currently holds a balance in any token (see [isAwaitingActivity]). */
        val holdsBalance: Boolean = false,
        /**
         * The wallet as it stood before a claim the user has just accepted, or null to draw live
         * values. Present only for the moment after "Put in Wallet" hands the user here, so the
         * balance can roll up to the money that already landed rather than opening on it.
         */
        val reveal: WalletReveal? = null,
        /** A withdrawal whose end isn't known yet. No other can start until it has one. */
        val processingWithdrawal: ProcessingWithdrawal? = null,
        /** What Withdraw does at the money that can be withdrawn now (1.1a, 1.1b). */
        val withdrawEntry: WithdrawEntry = WithdrawEntry.Open,
    ) {
        val hasReceivedMoney: Boolean
            get() = receivedMoney == true

        /** One withdrawal at a time, and not with nothing to withdraw. */
        val canWithdraw: Boolean
            get() = processingWithdrawal == null && withdrawEntry != WithdrawEntry.NothingToWithdraw

        /**
         * Whether the Add Money row is drawn: money has not been added, and that is known.
         * Drawing it from a still-empty cache would show it to an established account.
         */
        val showAddMoney: Boolean
            get() = !isAwaitingActivity && !hasReceivedMoney

        /**
         * Whether the added-money answer is still settling.
         *
         * It is a read of a *local cache* that starts empty on a fresh login, so it
         * cannot be trusted until the feed has been reconciled with the server at least once.
         * Local rows short-circuit the wait: if there is already activity to draw, there is
         * nothing to mistake for a new account — and neither is a held balance, which is a live
         * read of the account rather than of the cache.
         *
         * Read by the Add Money row and nothing else. The recent-activity preview needs no such
         * wait — it draws when there are rows to draw — and the tab as a whole waits only on the
         * token set, which is what the balance and the card deck are made of.
         */
        val isAwaitingActivity: Boolean
            get() = receivedMoney == null ||
                    (feedSyncState == FeedSyncState.Unknown && transactions.isEmpty() && !holdsBalance)
    }

    sealed interface Event {
        data class OnReceivedMoneyUpdated(
            val hasReceivedMoney: Boolean?,
            val holdsBalance: Boolean,
        ) : Event
        data class OnTransactionsUpdated(val transactions: List<TransactionListItem>) : Event
        data class OnActivityPreviewSizeChanged(val rows: Int) : Event
        data class OnPreferredOnRampProviderChanged(val provider: OnRampProvider.Defined?) : Event
        data class OnFeedSyncStateChanged(val syncState: FeedSyncState) : Event

        data class OnRevealChanged(val reveal: WalletReveal?) : Event
        data class OnProcessingWithdrawalChanged(val withdrawal: ProcessingWithdrawal?) : Event
        data class OnWithdrawEntryChanged(val entry: WithdrawEntry) : Event

        /** The screen has drawn [State.reveal]; starts the hold before the balance rolls up. */
        data object OnRevealDisplayed : Event

        data object OpenCurrencySelection : Event

        data class OpenScreen(val screen: AppRoute) : Event
        data class OpenTransaction(val item: TransactionListItem) : Event
        data object PresentDepositOptions: Event

        /**
         * Add Money on the Money tab. With the Coinbase onramp unavailable it opens Deposit USDC
         * directly, in the wallet's currency at [rate]; with it available it opens the deposit
         * options, as [PresentDepositOptions] does. Every other Add Money entry uses
         * [PresentDepositOptions].
         */
        data class PresentMoneyDeposit(val rate: Rate) : Event

        /**
         * Withdraw was tapped with money that does not clear the flat fee ([fee], as the review writes it): the
         * screen tells the user so (1.1b) in place of opening the flow. Its Add Money acts as [PresentMoneyDeposit]
         * at [rate].
         */
        data class PresentWithdrawBelowFee(val fee: String, val rate: Rate) : Event
    }

    init {
        // A claim the user accepted with "Put in Wallet". The balance was credited when the bill was
        // grabbed, so what arrives here is the *pre-claim* picture to open on.
        walletReveal.pending
            .onEach { dispatchEvent(Event.OnRevealChanged(it)) }
            .launchIn(viewModelScope)

        // The hold is timed from the screen, not from the tap, so a slow entry doesn't eat it.
        eventFlow
            .filterIsInstance<Event.OnRevealDisplayed>()
            .onEach { walletReveal.onDisplayed() }
            .launchIn(viewModelScope)

        // Preview of recent activity, bounded by the coordinator to one row more than the screen asked
        // for (see State.transactions).
        // Resubscribed when that changes, so flipping the Money layout on or off resizes it in place.
        stateFlow
            .map { it.activityPreviewSize }
            .distinctUntilChanged()
            .flatMapLatest { rows -> feedCoordinator.recentTransactions(limit = rows + 1) }
            .onEach { dispatchEvent(Event.OnTransactionsUpdated(it)) }
            .launchIn(viewModelScope)

        // Whether an empty feed means "nothing happened" or "we haven't looked yet" (see
        // State.isAwaitingActivity).
        feedCoordinator.syncState
            .onEach { dispatchEvent(Event.OnFeedSyncStateChanged(it)) }
            .launchIn(viewModelScope)

        userManager.state
            .filter { it.authState is AuthState.Ready }
            .flatMapLatest { userFlags.resolvedFlags }
            .mapNotNull { it.preferredOnRampProvider.effectiveValue }
            .onEach { provider -> dispatchEvent(Event.OnPreferredOnRampProviderChanged(provider)) }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OpenTransaction>()
            .onEach { dispatchEvent(Event.OpenScreen(transactionRouter.routeFor(it.item))) }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.PresentDepositOptions>()
            .mapNotNull {
                analytics.track(AddMoneyEvents.opened(AddMoneySource.BALANCE))
                purchaseMethodController.presentDepositOptions(popToRoot = true) }
            .onEach { route -> dispatchEvent(Event.OpenScreen(route)) }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.PresentMoneyDeposit>()
            // Only the wait on the flags is replaceable: a second tap while it runs takes over, so
            // one route opens. Everything after it runs to completion, so a tap while the deposit
            // options are open doesn't cancel them.
            .mapLatest { event -> event.rate to purchaseMethodController.awaitCoinbaseOnRampOn() }
            .mapNotNull { (rate, onRampOn) ->
                analytics.track(AddMoneyEvents.opened(AddMoneySource.BALANCE))
                if (onRampOn) {
                    // Where the Coinbase onramp is offered, Add Money keeps the deposit options.
                    purchaseMethodController.presentDepositOptions(popToRoot = true)
                } else {
                    // No onramp: Deposit USDC directly. A rate that can't be written as a fraction
                    // opens it in USD at 1:1 rather than the picker.
                    AppRoute.Transfers.DepositUsdc(rate.toMoneyPurpose())
                }
            }
            .onEach { route -> dispatchEvent(Event.OpenScreen(route)) }
            .launchIn(viewModelScope)

        // "Added money" = any completed *incoming* entry in the activity feed — a buy, a deposit,
        // or a tip received.
        //
        // Holding a balance counts on its own. The feed is a *local* cache of events, so an
        // account funded before this install — or on another device — has money but no local
        // row to prove it, and would otherwise be told to add money it already has.
        combine(
            feedCoordinator.hasEverReceivedMoney(),
            tokenCoordinator.hasAnyBalance,
        ) { hasReceivedMoney, holdsBalance ->
            Event.OnReceivedMoneyUpdated(
                hasReceivedMoney = receivedMoney(hasReceivedMoney, holdsBalance),
                holdsBalance = holdsBalance,
            )
        }
            .onEach { dispatchEvent(it) }
            .launchIn(viewModelScope)
    }

    internal companion object {
        /** Rows of recent activity previewed on the wallet screen (the rest lives on the dive-in). */
        const val RECENT_PREVIEW_COUNT = 3

        /**
         * Rows of recent activity previewed on the Money tab: more than the space under its buttons
         * holds on a phone (a row is about 70 dp), so the section fills it and scrolls past it.
         */
        const val MONEY_PREVIEW_COUNT = 10

        /**
         * A held balance proves money was added; otherwise the feed's answer stands, including its
         * `null` while that answer cannot be believed yet.
         */
        fun receivedMoney(hasReceivedMoney: Boolean?, holdsBalance: Boolean): Boolean? =
            if (holdsBalance || hasReceivedMoney == true) true else hasReceivedMoney

        val updateStateForEvent: (Event) -> ((State) -> State) = { event ->
            when (event) {
                Event.OpenCurrencySelection -> { state -> state }
                is Event.OnWithdrawEntryChanged -> { state -> state.copy(withdrawEntry = event.entry) }
                is Event.PresentWithdrawBelowFee -> { state -> state }
                is Event.OnRevealChanged -> { state -> state.copy(reveal = event.reveal) }
                is Event.OnProcessingWithdrawalChanged -> { state ->
                    state.copy(processingWithdrawal = event.withdrawal)
                }
                Event.OnRevealDisplayed -> { state -> state }
                is Event.OnPreferredOnRampProviderChanged -> { state ->
                    state.copy(preferredOnRampProvider = event.provider)
                }
                is Event.OnFeedSyncStateChanged -> { state ->
                    state.copy(feedSyncState = event.syncState)
                }
                is Event.OnReceivedMoneyUpdated -> { state ->
                    state.copy(
                        receivedMoney = event.hasReceivedMoney,
                        holdsBalance = event.holdsBalance,
                    )
                }
                is Event.OnTransactionsUpdated -> { state ->
                    state.copy(transactions = event.transactions)
                }
                Event.PresentDepositOptions -> { state -> state }
                is Event.PresentMoneyDeposit -> { state -> state }
                is Event.OnActivityPreviewSizeChanged -> { state ->
                    state.copy(activityPreviewSize = event.rows)
                }
                is Event.OpenScreen -> { state -> state }
                is Event.OpenTransaction -> { state -> state }
            }
        }
    }
}

/**
 * How long Add Money waits for the onramp eligibility to settle before routing as if it were off.
 * Same bound as the messenger's `StartChattingPayer`, which sits in a module this one can't depend on.
 */
private val ONRAMP_SETTLE_TIMEOUT = 5.seconds

/**
 * Whether the Coinbase onramp is on, once the user flags have loaded. [PurchaseMethodState.coinbaseOnRampAvailable]
 * is false until then, so reading it straight away would send a user whose onramp is on to Deposit USDC.
 * An answer that never arrives routes as off, and is traced.
 */
private suspend fun PurchaseMethodController.awaitCoinbaseOnRampOn(): Boolean {
    val settled = withTimeoutOrNull(ONRAMP_SETTLE_TIMEOUT) {
        state.first { it.coinbaseOnRampSettled }
    }
    if (settled == null) {
        trace(
            tag = "OnRamp",
            message = "Onramp eligibility did not settle within $ONRAMP_SETTLE_TIMEOUT; routing as off",
            type = TraceType.Error,
        )
        return false
    }
    return !settled.coinbaseOnRampOff && settled.coinbaseOnRampAvailable
}

/**
 * What Withdraw does on Money, from the money that can be withdrawn now (not what is held in currencies a
 * new withdrawal may not draw on while mixed withdrawals are paused).
 */
sealed interface WithdrawEntry {
    /** There is money past the fee, or it cannot be read: Withdraw opens the flow, which says what is wrong. */
    data object Open : WithdrawEntry

    /** Nothing can be withdrawn in any currency (1.1a): Withdraw is a disabled secondary and Add Money stays primary. */
    data object NothingToWithdraw : WithdrawEntry

    /** Something, but no more than [fee], the flat fee as the review writes it: Withdraw opens a tray instead (1.1b). */
    data class BelowFee(val fee: String) : WithdrawEntry
}
