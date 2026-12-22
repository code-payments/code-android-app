package com.flipcash.app.messenger.internal.request

import com.flipcash.analytics.ChatKind
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.ChatDraftStore
import kotlinx.coroutines.flow.firstOrNull
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.messenger.internal.payment.StartChattingPayer
import com.flipcash.app.messenger.internal.swipepay.SwipePayActions
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.GroupRosters
import com.flipcash.shared.payments.request.PaymentRequestPaymentDelegate
import com.getcode.opencode.controllers.TransactionController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenWithLocalizedBalance
import com.getcode.solana.keys.Mint
import com.getcode.util.resources.ResourceHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.shared.payments.request.CollectionFundingPlanner
import com.flipcash.shared.payments.request.CollectionTopUp
import javax.inject.Inject

/**
 * The chat's side of paying a request: the deck's Pay opens the swipe sheet over the conversation,
 * without going through Request details. The logic is [RequestPayFlow], the same one details uses.
 */
@HiltViewModel
internal class RequestPayViewModel @Inject constructor(
    private val rosters: GroupRosters,
    payments: PaymentRequestPaymentDelegate,
    topUp: CollectionTopUp,
    payer: StartChattingPayer,
    tokenCoordinator: TokenCoordinator,
    transactionController: TransactionController,
    exchange: Exchange,
    userManager: UserManager,
    /** For the Pay tray's strings, which its content model builds outside composition. */
    val resources: ResourceHelper,
    analytics: FlipcashAnalytics,
    accessKeyBackup: AccessKeyBackupCoordinator,
    private val chatCoordinator: ChatCoordinator,
    chatDrafts: ChatDraftStore,
    planner: CollectionFundingPlanner,
) : ViewModel() {

    private val effects = Channel<AppRoute>(Channel.BUFFERED)

    /** Routes to open once the sheet has closed, i.e. Add Money. */
    val routes: Flow<AppRoute> = effects.receiveAsFlow()

    private val verifyEffects = Channel<AppRoute.Verification>(Channel.BUFFERED)

    /** The check Coinbase asks for before a top-up, to open for a result and answer [onVerified]. */
    val verifications: Flow<AppRoute.Verification> = verifyEffects.receiveAsFlow()

    private val draftEffects = Channel<String>(Channel.BUFFERED)

    /** A Pay Another Way draft for the chat's composer, on a DM request (R31). */
    val drafts: Flow<String> = draftEffects.receiveAsFlow()

    private val flow = RequestPayFlow(
        scope = viewModelScope,
        payments = payments,
        topUp = topUp,
        payer = payer,
        tokenCoordinator = tokenCoordinator,
        transactionController = transactionController,
        exchange = exchange,
        userManager = userManager,
        resources = resources,
        analytics = analytics,
        accessKeyBackup = accessKeyBackup,
        openScreen = { route -> effects.trySend(route) },
        verify = { route -> verifyEffects.trySend(route) },
        composeDraft = { text -> draftEffects.trySend(text) },
        payAnotherWayRoute = payAnotherWayRoute(chatCoordinator, chatDrafts),
        requesterName = { id -> memberName(members.value[id], resources.getString(R.string.title_unnamedUser)) },
        chatKind = { id ->
            if (chatCoordinator.observeMetadata(id).firstOrNull()?.metadata?.isPrivate == false) {
                ChatKind.COMMUNITY
            } else {
                ChatKind.PRIVATE_GROUP
            }
        },
        fundingInputs = { amount, token -> planner.inputs(amount, token.address) },
    )

    private val chatId = MutableStateFlow<ChatId?>(null)

    val state: StateFlow<RequestPayFlow.State> = flow.state
    val token: StateFlow<Token?> get() = flow.token
    val actions: SwipePayActions = flow.actions
    val collectionCurrencies: StateFlow<List<TokenWithLocalizedBalance>> get() = flow.collectionCurrencies

    val fundingUi: StateFlow<CollectionFundingUi?> get() = flow.fundingUi

    fun pickCollectionCurrency(mint: Mint) = flow.pickCollectionCurrency(mint)

    val onAddAndPay: () -> Unit get() = flow.onAddAndPay

    fun onVerified(verified: Boolean) = flow.onVerified(verified)

    fun depositUsdc() = flow.depositUsdc()

    fun payAnotherWay(recipientName: String) = flow.payAnotherWay(recipientName)

    fun cancelPaymentMethod() = flow.cancelPaymentMethod()

    /** The Pay tray's plan and the inputs it was made from. */
    val payFunding: StateFlow<PaymentRequestPayFunding?> get() = flow.payFunding

    fun tryAgain() = flow.tryAgain()

    fun depositUsdcFromTray() = flow.depositUsdcFromTray()

    fun payAnotherWayFromTray(recipientName: String) = flow.payAnotherWayFromTray(recipientName)

    /** The tray's swipe: true when the payment started, false when it was refused before it ran. */
    fun swipeToPay(): Boolean {
        flow.confirm()
        return flow.state.value.progress.loading
    }

    /** The tray's currency menu: pay in the currency with this id (a mint, base58). */
    fun pickTrayCurrency(id: String) = flow.pickCollectionCurrency(Mint(id))

    /** The chat's members by id, for the creator's name and avatar on the sheet. */
    val members: StateFlow<Map<ID, ChatMember>> = chatId.flatMapLatest { id ->
        if (id == null) {
            flowOf(emptyMap())
        } else {
            // A tip DM has no roster: its counterpart comes from the chat's own members.
            combine(rosters.state, chatCoordinator.observeMembers(id)) { all, held ->
                chatMembersById(all[id], held)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /**
     * [collections] is the Group Money flag: with it, a collection is funded by conversion when
     * short. [tray] draws a collection in the one Pay tray.
     */
    fun pay(chatId: ChatId, requestId: ID, collections: Boolean = false, tray: Boolean = false) {
        this.chatId.value = chatId
        if (rosters.state.value[chatId] == null) viewModelScope.launch { rosters.load(chatId) }
        flow.start(requestId, fund = collections, tray = tray)
    }
}
