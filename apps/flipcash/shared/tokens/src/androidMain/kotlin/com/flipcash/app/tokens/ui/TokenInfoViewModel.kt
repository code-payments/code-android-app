package com.flipcash.app.tokens.ui

import androidx.lifecycle.viewModelScope
import com.flipcash.analytics.AddMoneySource
import com.flipcash.analytics.events.AddMoneyEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.data.Loadable
import com.flipcash.app.core.data.isLoaded
import com.flipcash.app.core.tokens.SwapPurpose
import com.flipcash.app.core.ui.forViewer
import com.flipcash.app.core.withdrawal.isDollarWithdrawal
import com.flipcash.app.funding.PurchaseMethodController
import com.flipcash.app.funding.bottomBarCardAction
import com.flipcash.app.shareable.ShareSheetController
import com.flipcash.app.shareable.Shareable
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.WithdrawEntry
import com.flipcash.app.tokens.data.MarketCapPoint
import com.flipcash.app.tokens.data.Period
import com.flipcash.app.tokens.moneyDepositRoutes
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.controllers.CommunityController
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.shared.tokens.R
import com.flipcash.shared.transactionhistory.ActivityFeedCoordinator
import com.flipcash.shared.transactionhistory.TransactionListItem
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.AccountController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.ui.WindowedRange
import com.getcode.solana.keys.Mint
import com.getcode.util.resources.ResourceHelper
import com.getcode.view.BaseViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn

@HiltViewModel
class TokenInfoViewModel @Inject constructor(
    private val accountController: AccountController,
    private val tokenCoordinator: TokenCoordinator,
    private val exchange: Exchange,
    private val shareController: ShareSheetController,
    private val resources: ResourceHelper,
    private val purchaseMethodController: PurchaseMethodController,
    private val feedCoordinator: ActivityFeedCoordinator,
    private val communityController: CommunityController,
    private val analytics: FlipcashAnalytics,
    withdrawEntry: Flow<@JvmSuppressWildcards WithdrawEntry>,
    dispatchers: DispatcherProvider,
) : BaseViewModel<TokenInfoViewModel.State, TokenInfoViewModel.Event>(
    initialState = State(),
    updateStateForEvent = updateStateForEvent,
    defaultDispatcher = dispatchers.Default,
) {
    data class State(
        val mint: Mint? = null,
        val token: Loadable<Token> = Loadable.Loading(),
        val marketCap: Fiat? = null,
        val balance: LocalFiat = LocalFiat.Zero,
        val showAppreciation: Boolean = false,
        val showTransactionHistory: Boolean = false,
        val appreciation: LocalFiat? = null,
        val descriptionExpanded: Boolean = false,
        val historicalMarketCapData: Map<Period, Loadable<List<MarketCapPoint>>> = emptyMap(),
        val selectedPeriod: Period = Period.All,
        val fundableBalanceMints: Set<Mint> = emptySet(),
        /** Bounded per-token recent activity preview (newest first) for the v2 currency-info screen. */
        val transactions: List<TransactionListItem> = emptyList(),
        /** Public groups gated on this currency, ranked by the server. Empty hides the section. */
        val communityChats: List<CommunityChatEntry> = emptyList(),
        /** Who launched this currency, from the same call as [communityChats]. Null hides the section. */
        val communityLeader: UserProfile? = null,
    ) {
        /** True when the user holds a displayable balance in some token other than [mint], which could fund a buy of it. */
        val hasFundableBalance: Boolean
            get() = fundableBalanceMints.any { it != mint }

        val isCashReserve: Boolean
            get() = token.dataOrNull?.address == Mint.usdf

        /**
         * Whether Convert has somewhere to go. Out of any other currency, Dollars is always a valid
         * destination. Out of Dollars, the user needs another currency with a displayable balance:
         * the same `hasDisplayableValue` filter the swap screen uses to pick a default destination.
         * [fundableBalanceMints] is empty until balances load, so Convert from Dollars starts off.
         */
        val canConvert: Boolean
            get() = mint != Mint.usdf || hasFundableBalance
    }

    sealed interface Event {
        /**
         * @param resetChartPeriod start the chart back at [Period.All]. The card-expand overlay reuses one VM
         * across opens and sets this on each open; the pushed screen gets a fresh VM per entry and leaves it
         * off, so returning to it from a pushed screen keeps the period the user picked.
         */
        data class OnMintProvided(
            val mint: Mint,
            val shortFall: Fiat? = null,
            val resetChartPeriod: Boolean = false,
        ) : Event
        data class OnTokenChanged(val token: Loadable<Token>, val shortFall: Fiat? = null) : Event
        data class OnMarketCapChanged(val mcap: Fiat?) : Event
        data class LoadHistoricalDataForPeriod(val period: Period, val evict: Boolean = false) : Event

        data class OnHistoricalMarketCapDataUpdated(
            val period: Period,
            val data: Loadable<List<MarketCapPoint>>
        ) : Event

        data class OnMarketCapPeriodSelected(val period: Period) : Event
        data class OnBalanceUpdated(val balance: LocalFiat) : Event
        data class OnFundableBalancesUpdated(val mints: Set<Mint>): Event
        data class OnAppreciatedEnabled(val enabled: Boolean) : Event
        data class OnTransactionHistoryEnabled(val enabled: Boolean): Event
        data class OnAppreciationUpdated(val amount: LocalFiat?) : Event
        data class OnTransactionsUpdated(val transactions: List<TransactionListItem>) : Event
        data class ExpandDescription(val expand: Boolean) : Event
        data object Share : Event
        data class OnBuy(val shortFall: Fiat? = null) : Event
        data object OnConvert : Event
        data object OnMore : Event
        data object OnRankingInfo : Event
        data class OnCommunityChatsLoaded(val chats: List<CommunityChatEntry>) : Event
        data class OnCommunityLeaderLoaded(val leader: UserProfile?) : Event
        data class PresentMoneyDeposit(val rate: Rate) : Event
        data object PresentDepositOptions: Event
        data class OpenScreen(val screen: AppRoute) : Event
        data object Exit : Event
    }

    // Only Dollars needs the withdrawal balance and the signed-in account's pending attempt.
    private val dollarsEntry = stateFlow
        .map { it.mint?.isDollarWithdrawal == true }
        .distinctUntilChanged()
        .flatMapLatest { dollars -> if (dollars) withdrawEntry else flowOf(null) }
        .flowOn(dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        eventFlow
            .filterIsInstance<Event.PresentMoneyDeposit>()
            .map { it.rate }
            .moneyDepositRoutes(purchaseMethodController) {
                analytics.track(AddMoneyEvents.opened(AddMoneySource.BALANCE))
            }
            .onEach { dispatchEvent(Event.OpenScreen(it)) }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnMintProvided>()
            .onEach { event ->
                // Seed the hero card synchronously from the token cache so it's present immediately —
                // the wallet card-expand shared element needs a target to fly to. Fall back to Loading
                // only when the token isn't cached; the async fetch below refreshes it either way.
                val cached = tokenCoordinator.cachedToken(event.mint)
                dispatchEvent(
                    Event.OnTokenChanged(
                        if (cached != null) Loadable.Loaded(cached) else Loadable.Loading(),
                        event.shortFall,
                    )
                )
            }
            .onEach {
                tokenCoordinator.getTokenMetadata(it.mint)
                    .onSuccess { result ->
                        dispatchEvent(Event.OnTokenChanged(Loadable.Loaded(result.token), it.shortFall))
                    }.onFailure { cause ->
                        dispatchEvent(
                            Event.OnTokenChanged(
                                Loadable.Error(
                                    message = resources.getString(R.string.error_description_tokenNotFound),
                                    error = cause
                                )
                            )
                        )
                        BottomBarManager.showError(
                            title = resources.getString(R.string.error_title_tokenNotFound),
                            message = resources.getString(R.string.error_description_tokenNotFound),
                        ) {
                            dispatchEvent(Event.Exit)
                        }
                    }
            }.launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnTokenChanged>()
            .distinctUntilChanged()
            .filter { it.token.isLoaded() }
            .map { it.token.dataOrNull!! to it.shortFall }
            .flatMapLatest { (token, _) ->
                combine(
                    tokenCoordinator.balanceForToken(token.address),
                    tokenCoordinator.appreciationForToken(token.address),
                    exchange.observePreferredRate(),
                ) { balance, appreciation, rate ->
                    val localizedBalance = LocalFiat(
                        usdf = balance,
                        nativeAmount = balance.forViewer(rate, exchange.rates()),
                        mint = token.address,
                    )

                    // USD reserves don't appreciate so we track that as MIN_VALUE internally to avoid confusion
                    // with true zero's.
                    val localizedAppreciation = if (appreciation != Fiat.MIN_VALUE) {
                        LocalFiat(
                            usdf = appreciation,
                            nativeAmount = appreciation.forViewer(rate, exchange.rates()),
                            mint = token.address,
                        )
                    } else {
                        null
                    }

                    localizedBalance to localizedAppreciation
                }
            }.onEach { (balance, appreciation) ->
                dispatchEvent(Event.OnBalanceUpdated(balance))
                dispatchEvent(Event.OnAppreciationUpdated(appreciation))
            }
            .launchIn(viewModelScope)

        tokenCoordinator.tokenBalances
            .map { balances ->
                balances.filter { it.balance.hasDisplayableValue }
                    .map { it.token.address }
                    .toSet()
            }
            .distinctUntilChanged()
            .onEach { dispatchEvent(Event.OnFundableBalancesUpdated(it)) }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnTokenChanged>()
            .distinctUntilChanged()
            .map { it.shortFall }
            .filterNotNull()
            .onEach {
                 dispatchEvent(Event.OnBuy(it))
            }.launchIn(viewModelScope)

        // Per-token recent activity preview. Read off the IO dispatcher so the section is populated in
        // one pass and never gates the page's layout height on a load.
        eventFlow
            .filterIsInstance<Event.OnMintProvided>()
            .map { it.mint }
            .distinctUntilChanged()
            .flatMapLatest { mint ->
                feedCoordinator.recentTransactions(mint, RECENT_PREVIEW_COUNT)
            }
            .flowOn(dispatchers.IO)
            .onEach { dispatchEvent(Event.OnTransactionsUpdated(it)) }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnMarketCapPeriodSelected>()
            // No distinctUntilChanged: OnMintProvided resets the period to All in state, so a stream-level
            // filter would swallow re-picking the period chosen on the previous open. The tab row skips
            // taps on the already-selected period instead.
            .map { it.period }
            .onEach { dispatchEvent(Event.LoadHistoricalDataForPeriod(it)) }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.LoadHistoricalDataForPeriod>()
            .onEach { (period, evictCacheForMint) ->
                val window = when (period) {
                    Period.All -> WindowedRange.AllTime
                    Period.Day -> WindowedRange.LastDay
                    Period.Week -> WindowedRange.LastWeek
                    Period.Month -> WindowedRange.LastMonth
                    Period.Year -> WindowedRange.LastYear
                }
                val mint = stateFlow.value.mint ?: return@onEach
                val currency = stateFlow.value.balance.rate.currency

                dispatchEvent(
                    Event.OnHistoricalMarketCapDataUpdated(
                        period,
                        Loadable.Loading()
                    )
                )

                tokenCoordinator.getHistoricalMarketCapData(
                    mint = mint,
                    currencyCode = currency,
                    windowedRange = window,
                ).map {
                    it.map { point ->
                        MarketCapPoint(
                            point.snapshotAt.toEpochMilliseconds(),
                            point.marketCap
                        )
                    }
                }.onSuccess {
                    dispatchEvent(Event.OnHistoricalMarketCapDataUpdated(period, Loadable.Loaded(it)))
                }.onFailure {
                    dispatchEvent(Event.OnHistoricalMarketCapDataUpdated(period, Loadable.Error(message = "Failed to load data for range", error = it)))
                }
            }.launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnBalanceUpdated>()
            .mapNotNull { stateFlow.value.mint }
            .distinctUntilChanged()
            .flatMapLatest { mint ->
                accountController.observeHasAccountFor(mint)
            }
            .onEach { hasAccount ->
                dispatchEvent(Event.OnAppreciatedEnabled(hasAccount))
                dispatchEvent(Event.OnTransactionHistoryEnabled(hasAccount))
            }.launchIn(viewModelScope)

        // Both de-dupes below key on the mint as well as the market cap: the overlay reuses this VM across
        // opens, and two mints can share a market cap, which would otherwise skip the second mint's chart load.
        eventFlow
            .filterIsInstance<Event.OnBalanceUpdated>()
            .map { _ ->
                val token = stateFlow.value.token.dataOrNull ?: return@map null to null
                token.address to token.marketCap()
            }
            .flatMapLatest { (mint, mcap) ->
                combine(
                    flowOf(mcap),
                    exchange.observePreferredRate(),
                ) { usdMcap, rate ->
                    mint to usdMcap?.forViewer(rate, exchange.rates())
                }
            }.distinctUntilChanged().onEach { (_, mcap) ->
                dispatchEvent(Event.OnMarketCapChanged(mcap))
            }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnMarketCapChanged>()
            .mapNotNull { event -> event.mcap?.let { stateFlow.value.mint to it } }
            .distinctUntilChanged()
            .onEach { dispatchEvent(Event.LoadHistoricalDataForPeriod(stateFlow.value.selectedPeriod)) }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnBuy>()
            .onEach { event ->
                val mint = stateFlow.value.mint ?: return@onEach
                // A buy can be funded by USDF reserves or any other currency the user
                // holds; only send them to deposit options first when they have nothing
                // to fund the swap with.
                if (!stateFlow.value.hasFundableBalance) {
                    BottomBarManager.showInfo(
                        title = resources.getString(R.string.title_noBalanceYet),
                        message = resources.getString(R.string.description_noBalanceYetToBuy),
                        actions = listOf(
                            BottomBarAction(
                                text = resources.getString(R.string.action_addMoney)
                            ) {
                                dispatchEvent(Event.PresentDepositOptions)
                            },
                        ),
                        showCancel = true,
                    )
                } else {
                    dispatchEvent(Event.OpenScreen(AppRoute.Token.Swap(
                        purpose = SwapPurpose.Buy(mint),
                        shortfall = event.shortFall,
                    )))
                }
            }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnConvert>()
            .onEach {
                val mint = stateFlow.value.mint ?: return@onEach
                // The tile is disabled when this is false; checked again here so nothing else can
                // open a Convert out of Dollars with no destination.
                if (!stateFlow.value.canConvert) return@onEach
                analytics.trackMoreOptionPicked(MoreRow.Convert, mint)

                // Dollars is the default landing spot; when Dollars *is* the source the swap
                // view model substitutes the user's largest other holding.
                dispatchEvent(
                    Event.OpenScreen(
                        AppRoute.Token.Swap(
                            purpose = SwapPurpose.Convert(
                                mint = mint,
                                destinationMint = Mint.usdf,
                            ),
                        )
                    )
                )
            }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.PresentDepositOptions>()
            .mapNotNull {
                // popToRoot = false so finishing the deposit returns to this token
                // info screen rather than dismissing the whole sheet.
                purchaseMethodController.presentDepositOptions(popToRoot = false) }
            .onEach { route -> dispatchEvent(Event.OpenScreen(route)) }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnMintProvided>()
            .map { it.mint }
            .distinctUntilChanged()
            .flatMapLatest { mint ->
                kotlinx.coroutines.flow.flow {
                    // USDF has no community; a failed call and an empty list both hide the sections.
                    val community = if (mint == Mint.usdf) null
                    else communityController.getCommunity(mint)
                    // Every mint sets the leader, so the previous mint's never stays on screen.
                    dispatchEvent(Event.OnCommunityLeaderLoaded(community?.communityLeader()))
                    val chats = community?.topCommunityChats().orEmpty()
                    val token = tokenCoordinator.cachedToken(mint)
                    // Re-value when the viewer's currency or rates change.
                    emitAll(
                        exchange.observePreferredRate()
                            .map { rate -> chats.asEntries(token, rate, exchange.rates()) }
                    )
                }
            }
            .onEach { dispatchEvent(Event.OnCommunityChatsLoaded(it)) }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnMore>()
            .onEach { presentMore() }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.Share>()
            .mapNotNull { stateFlow.value.token.dataOrNull }
            .onEach { token ->
                // The sheet offers the system share, copy, and recent chats; the system share
                // sheet it opens is `shareController` with this same shareable.
                dispatchEvent(
                    Event.OpenScreen(AppRoute.Messaging.ShareCurrencyToChats(token.address, token.name))
                )
            }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnRankingInfo>()
            .onEach {
                val name = stateFlow.value.token.dataOrNull?.name ?: return@onEach
                BottomBarManager.showInfo(
                    title = resources.getString(R.string.title_howChatsAreRanked),
                    message = resources.getString(R.string.description_howChatsAreRanked, name),
                )
            }
            .launchIn(viewModelScope)
    }

    /**
     * Convert, Withdraw and Deposit as card rows, styled as the group chat's Send/Request sheet:
     * no title, no Dismiss.
     */
    private fun presentMore() {
        val state = stateFlow.value
        val mint = state.mint ?: return
        val name = state.token.dataOrNull?.name ?: return
        val rows = moreRows(mint)
        BottomBarManager.showMessage(
            title = "",
            actions = rows.map { row ->
                when (row) {
                    MoreRow.Convert -> bottomBarCardAction(
                        title = resources.getString(R.string.action_convert),
                        subtitle = resources.getString(R.string.subtitle_moreConvert, name),
                        iconRes = R.drawable.ic_convert,
                        testTag = "more_action_convert",
                        onClick = { dispatchEvent(Event.OnConvert) },
                    )
                    MoreRow.Withdraw -> bottomBarCardAction(
                        title = resources.getString(R.string.action_withdraw),
                        subtitle = resources.getString(R.string.subtitle_moreWithdraw, name),
                        iconRes = R.drawable.ic_menu_withdraw,
                        testTag = "more_action_withdraw",
                        onClick = {
                            analytics.trackMoreOptionPicked(MoreRow.Withdraw, mint)
                            withdraw(mint)
                        },
                    ).copy(enabled = !mint.isDollarWithdrawal || dollarsEntry.value?.enabled == true)
                    MoreRow.Deposit -> bottomBarCardAction(
                        title = resources.getString(R.string.action_deposit),
                        subtitle = resources.getString(R.string.subtitle_moreDeposit, name),
                        iconRes = R.drawable.ic_menu_deposit,
                        testTag = "more_action_deposit",
                        // Dollars opens the add-money options (debit card, Phantom, other wallet);
                        // any other currency opens its own deposit address.
                        onClick = {
                            analytics.trackMoreOptionPicked(MoreRow.Deposit, mint)
                            if (mint == Mint.usdf) {
                                dispatchEvent(Event.PresentDepositOptions)
                            } else {
                                dispatchEvent(Event.OpenScreen(AppRoute.Transfers.Deposit(mint = mint)))
                            }
                        },
                    )
                }
            },
        )
    }

    private fun withdraw(mint: Mint) {
        if (!mint.isDollarWithdrawal) {
            dispatchEvent(Event.OpenScreen(AppRoute.Transfers.Withdrawal(mint)))
            return
        }

        // The account may have started a withdrawal since More opened.
        dollarsEntry.value?.onTap(
            open = { dispatchEvent(Event.OpenScreen(it)) },
            belowFee = { fee ->
                val rate = stateFlow.value.balance.rate
                showWithdrawBelowFee(resources, fee) { dispatchEvent(Event.PresentMoneyDeposit(rate)) }
            },
        )
    }

    companion object {
        /** Rows shown in the token info screen's per-token recent-activity preview. */
        private const val RECENT_PREVIEW_COUNT = 3

        val updateStateForEvent: (Event) -> ((State) -> State) = { event ->
            when (event) {
                // Chart data is keyed only by period, so a different mint drops the previous mint's data.
                is Event.OnMintProvided -> { state ->
                    state.copy(
                        mint = event.mint,
                        selectedPeriod = if (event.resetChartPeriod) Period.All else state.selectedPeriod,
                        historicalMarketCapData = if (event.mint == state.mint) {
                            state.historicalMarketCapData
                        } else {
                            emptyMap()
                        },
                    )
                }
                is Event.OnTokenChanged -> { state -> state.copy(token = event.token) }
                is Event.OnMarketCapChanged -> { state -> state.copy(marketCap = event.mcap) }
                is Event.OnBalanceUpdated -> { state -> state.copy(balance = event.balance) }
                is Event.OnFundableBalancesUpdated -> { state -> state.copy(fundableBalanceMints = event.mints) }
                is Event.OnAppreciationUpdated -> { state -> state.copy(appreciation = event.amount) }
                is Event.OnTransactionsUpdated -> { state -> state.copy(transactions = event.transactions) }
                is Event.ExpandDescription -> { state -> state.copy(descriptionExpanded = event.expand) }
                is Event.PresentMoneyDeposit,
                is Event.PresentDepositOptions -> { state -> state }
                is Event.OnHistoricalMarketCapDataUpdated -> { state ->
                    val historicalData = state.historicalMarketCapData.toMutableMap()
                    historicalData[event.period] = event.data
                    state.copy(historicalMarketCapData = historicalData.toMap())
                }

                is Event.OnAppreciatedEnabled -> { state -> state.copy(showAppreciation = event.enabled) }
                is Event.OnTransactionHistoryEnabled -> { state -> state.copy(showTransactionHistory = event.enabled) }

                is Event.OnMarketCapPeriodSelected -> { state -> state.copy(selectedPeriod = event.period) }
                is Event.OnCommunityChatsLoaded -> { state -> state.copy(communityChats = event.chats) }
                is Event.OnCommunityLeaderLoaded -> { state -> state.copy(communityLeader = event.leader) }
                Event.OnMore -> { state -> state }
                is Event.OpenScreen -> { state -> state }
                is Event.OnBuy -> { state -> state }
                Event.OnConvert -> { state -> state }
                is Event.LoadHistoricalDataForPeriod -> { state -> state }
                is Event.Share -> { state -> state }
                Event.OnRankingInfo -> { state -> state }
                is Event.Exit -> { state -> state }
            }
        }
    }
}