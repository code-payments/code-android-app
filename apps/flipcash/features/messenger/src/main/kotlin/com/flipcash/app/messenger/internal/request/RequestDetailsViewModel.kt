package com.flipcash.app.messenger.internal.request

import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.ChatDraftStore
import com.flipcash.app.messenger.internal.swipepay.SwipePayActions
import com.getcode.view.PaymentSuccessHoldDuration
import com.getcode.view.holdPaymentSuccess
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.PaymentRequestEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.analytics.analytics
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.core.internal.errors.showNetworkError
import com.flipcash.app.messenger.internal.payment.StartChattingPayer
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.Payer
import com.flipcash.services.models.paymentrequest.amountEach
import com.flipcash.services.models.paymentrequest.unpaidShareOf
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.GroupRosters
import com.flipcash.shared.chat.PaymentRequests
import com.flipcash.shared.payments.request.CollectionFundingPlanner
import com.flipcash.shared.payments.request.CollectionTopUp
import com.flipcash.shared.payments.request.PaymentRequestPaymentDelegate
import com.flipcash.shared.payments.request.ShareToPay
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenWithLocalizedBalance
import com.getcode.solana.keys.Mint
import com.flipcash.app.tokens.TokenCoordinator
import com.getcode.util.resources.ResourceHelper
import com.getcode.utils.ErrorUtils
import com.getcode.utils.decodeBase58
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import com.flipcash.analytics.ChatKind
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * Request details, frames 09–11, 24 and 35 of the group requests spec: one request, the viewer's
 * share to pay, and the creator's close and mark-paid actions.
 *
 * Paying the viewer's share is [RequestPayFlow]; this keeps the creator's sheets and the screen's data.
 */
@HiltViewModel
internal class RequestDetailsViewModel @Inject constructor(
    private val requests: PaymentRequests,
    private val rosters: GroupRosters,
    private val payments: PaymentRequestPaymentDelegate,
    private val topUp: CollectionTopUp,
    private val payer: StartChattingPayer,
    private val tokenCoordinator: TokenCoordinator,
    private val transactionController: TransactionController,
    private val exchange: Exchange,
    private val userManager: UserManager,
    /** For the Pay tray's strings, which its content model builds outside composition. */
    val resources: ResourceHelper,
    private val analytics: FlipcashAnalytics,
    accessKeyBackup: AccessKeyBackupCoordinator,
    chatCoordinator: ChatCoordinator,
    chatDrafts: ChatDraftStore,
    planner: CollectionFundingPlanner,
) : ViewModel() {

    sealed interface Sheet {
        data object None : Sheet
        /** Frame 33: the creator's "•••". */
        data object Options : Sheet
        /** Frame 34. */
        data object ConfirmClose : Sheet
        /** Frame 28 trimmed to Mark as Paid, for [userId]'s unpaid share. */
        data class Member(val userId: ID) : Sheet
        /** Frame 29. */
        data class ConfirmMarkPaid(val userId: ID) : Sheet
    }

    data class State(
        val chatId: ChatId? = null,
        val requestId: ID? = null,
        val sheet: Sheet = Sheet.None,
        /** A close or mark-paid call is out. */
        val working: Boolean = false,
        /**
         * The last fetch carried a payment intent id for the viewer. Without one there is nothing
         * to pay with, so Send stays hidden (case 20). The id itself is not kept here.
         */
        val hasPaymentIntent: Boolean = false,
        /** Group Money is on, so a collection gets its own details (group-collections spec). */
        val collections: Boolean = false,
        /**
         * Whether the viewer has paid this collection: null until the first fetch resolves
         * `caller_payer` (so Pay stays hidden until standing is known), then true/false.
         */
        val callerPaid: Boolean? = null,
        /** Pay found nothing to pay (ALREADY_PAID or NOT_A_PAYER), so it stays hidden here. */
        val nothingToPay: Boolean = false,
        /** Pay found the collection DENIED or NOT_FOUND: the screen says it is no longer available. */
        val payUnavailable: Boolean = false,
    )

    sealed interface Effect {
        data class OpenScreen(val route: AppRoute) : Effect

        /** The check Coinbase asks for before a top-up: open it for a result and answer [onVerified]. */
        data class Verify(val route: AppRoute.Verification) : Effect

        /** Pay Another Way on a DM request: close details and put [text] in that chat's composer. */
        data class ComposeDraft(val text: String) : Effect
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val effects = Channel<Effect>(Channel.BUFFERED)
    val effectFlow: Flow<Effect> = effects.receiveAsFlow()

    private val _now = MutableStateFlow(Clock.System.now())

    /** The time for the status line and row states, ticking once a minute. */
    val now: StateFlow<Instant> = _now.asStateFlow()

    val viewerId: ID? get() = userManager.accountId

    val request: StateFlow<PaymentRequest?> = _state
        .flatMapLatest { s -> s.requestId?.let(requests::request) ?: flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * Whether a fetch found the request DENIED or NOT_FOUND (the viewer left the group, say) and
     * none is held to show. The screen says so instead of staying blank.
     */
    val unavailable: StateFlow<Boolean> = combine(_state, requests.missing, request) { s, missing, held ->
        (held == null && s.requestId in missing) || s.payUnavailable
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** The chat's members by id, for the creator's and each share's name and avatar. */
    val members: StateFlow<Map<ID, ChatMember>> = _state.map { it.chatId }.distinctUntilChanged().flatMapLatest { id ->
        if (id == null) {
            flowOf(emptyMap())
        } else {
            // A tip DM has no roster: its counterpart comes from the chat's own members.
            combine(rosters.state, chatCoordinator.observeMembers(id)) { all, held ->
                chatMembersById(all[id], held)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val token: StateFlow<Token?> get() = payFlow.token

    init {
        viewModelScope.launch {
            while (true) {
                delay(1.minutes)
                _now.value = Clock.System.now()
            }
        }
    }

    fun open(chatId: ChatId, requestId: String, collections: Boolean = false) {
        val id = runCatching { requestId.decodeBase58().toList() }.getOrNull() ?: return
        if (_state.value.requestId == id) return
        _state.update {
            it.copy(
                chatId = chatId,
                requestId = id,
                collections = collections,
                callerPaid = null,
                nothingToPay = false,
                payUnavailable = false,
            )
        }
        if (rosters.state.value[chatId] == null) viewModelScope.launch { rosters.load(chatId) }
    }

    /**
     * Fetches the request now and every 45 s until cancelled. Run it while the screen is visible
     * with the app in the foreground.
     */
    suspend fun poll() {
        val id = _state.value.requestId ?: return
        while (true) {
            requests.fetch(id)
                .onSuccess { details ->
                    _state.update {
                        it.copy(
                            hasPaymentIntent = details.paymentIntentId != null,
                            callerPaid = callerPaidAfterFetch(it.callerPaid, details.callerPayer?.isPaid == true),
                        )
                    }
                    // A collection's details list its paid payers beside the request.
                    if ((_state.value.collections || details.paymentRequest.isDm) && details.paymentRequest.collection != null) {
                        requests.loadPayers(id)
                    }
                }
            _now.value = Clock.System.now()
            delay(ChatRequestsViewModel.POLL_INTERVAL)
        }
    }

    /** The pay flow: the sheet and everything the viewer's share needs, shared with the chat's deck Pay. */
    private val payFlow = RequestPayFlow(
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
        openScreen = { route -> effects.trySend(Effect.OpenScreen(route)) },
        composeDraft = { text -> effects.trySend(Effect.ComposeDraft(text)) },
        verify = { route -> effects.trySend(Effect.Verify(route)) },
        onNothingToPay = {
            _state.update { it.copy(hasPaymentIntent = false, nothingToPay = true) }
            reloadCollectionPayers()
        },
        onUnavailable = { _state.update { it.copy(payUnavailable = true) } },
        // Pay stays hidden even if the payer list is slow to show the viewer.
        onPaid = { _state.update { it.copy(callerPaid = true) } },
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

    /** After Pay found a collection already paid, the payer list catches up with the refetch. */
    private fun reloadCollectionPayers() {
        val s = _state.value
        val id = s.requestId ?: return
        if (!(s.collections || request.value?.isDm == true) || request.value?.collection == null) return
        viewModelScope.launch { requests.loadPayers(id) }
    }

    val pay: StateFlow<RequestPayFlow.State> = payFlow.state

    /**
     * A collection's paid payers, newest first (`GetPayers` PAID); empty for a split or until
     * loaded. Held at its pre-sheet snapshot while the pay sheet is open so live stream updates
     * from an in-flight swipe never flip the screen behind the scrim before the sheet dismisses.
     */
    val paidPayers: StateFlow<List<Payer>> = heldWhilePaySheetOpen(
        live = combine(_state, requests.payers) { s, all ->
            s.requestId?.let { all[it]?.payers }.orEmpty()
        },
        paySheetOpen = payFlow.state.map { it.open },
        initial = emptyList(),
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val swipePayActions: SwipePayActions = payFlow.actions
    val collectionCurrencies: StateFlow<List<TokenWithLocalizedBalance>> get() = payFlow.collectionCurrencies

    val fundingUi: StateFlow<CollectionFundingUi?> get() = payFlow.fundingUi

    /**
     * The Pay button as the top-up itself, when no balance funds the collection (sections 1 and 2):
     * Pay then opens Google Pay without the sheet. Null when Group Money is off, for a split, or when
     * a balance funds part of it.
     */
    val directPay: StateFlow<CollectionDirectPayUi?> = payFlow.directPay(
        combine(_state, request) { s, request ->
            request?.let { collectionDetailsOf(it, s.collections) }?.collection?.amountEach
        },
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun pickCollectionCurrency(mint: Mint) = payFlow.pickCollectionCurrency(mint)

    val onAddAndPay: () -> Unit get() = payFlow.onAddAndPay

    fun onVerified(verified: Boolean) = payFlow.onVerified(verified)

    /** "Send <share>" opens the sheet; a collection's Pay opens the Pay tray (R23). */
    fun payTapped() {
        // A DM request is always a collection, whatever the Group Money flag says.
        val collections = _state.value.collections || request.value?.isDm == true
        _state.value.requestId?.let {
            payFlow.start(it, fund = collections, direct = collections, tray = collections)
        }
    }

    /** The Pay tray's plan and the inputs it was made from. */
    val payFunding: StateFlow<PaymentRequestPayFunding?> get() = payFlow.payFunding

    fun tryAgain() = payFlow.tryAgain()

    fun depositUsdcFromTray() = payFlow.depositUsdcFromTray()

    fun payAnotherWayFromTray(recipientName: String) = payFlow.payAnotherWayFromTray(recipientName)

    /** The tray's swipe: true when the payment started, false when it was refused before it ran. */
    fun swipeToPay(): Boolean {
        payFlow.confirm()
        return payFlow.state.value.progress.loading
    }

    /** The tray's currency menu: pay in the currency with this id (a mint, base58). */
    fun pickTrayCurrency(id: String) = payFlow.pickCollectionCurrency(Mint(id))

    fun confirmPay() = payFlow.confirm()

    fun presentDeposit() = payFlow.presentDeposit()
    fun depositUsdc() = payFlow.depositUsdc()

    fun payAnotherWay(recipientName: String) = payFlow.payAnotherWay(recipientName)
    fun cancelPaymentMethod() = payFlow.cancelPaymentMethod()

    fun showOptions() = setSheet(Sheet.Options)

    fun askClose() = setSheet(Sheet.ConfirmClose)

    fun close() {
        val id = _state.value.requestId ?: return
        runCreatorAction {
            requests.close(id).also { result ->
                analytics.track(
                    PaymentRequestEvents.closed(
                        if (result.isSuccess) AnalyticsState.SUCCESS else AnalyticsState.FAILURE,
                        result.exceptionOrNull()?.analytics,
                    ),
                )
            }
        }
    }

    /** A tap on a row: only the creator, on an open request, on someone else's unpaid share. */
    fun rowTapped(userId: ID) {
        val request = request.value ?: return
        if (!canMarkPaid(request, userId, viewerId, _now.value)) return
        setSheet(Sheet.Member(userId))
    }

    fun askMarkPaid(userId: ID) = setSheet(Sheet.ConfirmMarkPaid(userId))

    fun markPaid(userId: ID) {
        val id = _state.value.requestId ?: return
        runCreatorAction { requests.markPaid(id, userId) }
    }

    fun dismissSheet() {
        if (_state.value.working) return
        _state.update { it.copy(sheet = Sheet.None) }
    }

    private fun setSheet(sheet: Sheet) {
        if (_state.value.working) return
        _state.update { it.copy(sheet = sheet) }
    }

    private fun runCreatorAction(call: suspend () -> Result<PaymentRequest>) {
        if (_state.value.working) return
        _state.update { it.copy(working = true) }
        viewModelScope.launch {
            val result = call()
            _state.update { it.copy(working = false) }
            result
                .onSuccess { _state.update { it.copy(sheet = Sheet.None) } }
                .onFailure {
                    // The request may have changed under the action, e.g. closed or paid elsewhere.
                    _state.value.requestId?.let { id -> requests.fetch(id) }
                    ErrorUtils.showNetworkError(resources)
                }
        }
    }

}

/** Whether the viewer, as creator, can mark [userId]'s share paid: open request, unpaid, not their own. */
internal fun canMarkPaid(request: PaymentRequest, userId: ID, viewerId: ID?, now: Instant): Boolean {
    if (viewerId == null || request.creator != viewerId || userId == viewerId) return false
    if (!request.isOpen(now)) return false
    val share = request.split?.shareOf(userId) ?: return false
    return !share.isPaid
}

/**
 * The share the "Send <amount>" button pays, or null to hide it: the viewer has an unpaid share on
 * an open request and the server gave them a payment intent id for it.
 */
internal fun sendableShareOf(request: PaymentRequest, viewerId: ID?, now: Instant, hasPaymentIntent: Boolean) =
    if (!hasPaymentIntent) null else unpaidShareOf(request, viewerId, now)

/** Whether the viewer has a share to pay on [request] now. */
internal fun unpaidShareOf(request: PaymentRequest, viewerId: ID?, now: Instant) =
    request.unpaidShareOf(viewerId, now)

/**
 * [request] when Request details shows it by the collection rules: a group collection with Group
 * Money on, or a DM request, which never reads the flag. A split, or anything else with the flag
 * off, keeps the shipped screen.
 */
internal fun collectionDetailsOf(request: PaymentRequest, collections: Boolean): PaymentRequest? =
    request.takeIf { (collections || it.isDm) && it.collection != null }

/**
 * What "Pay <amount>" pays on a collection, or null to hide it: the collection is OPEN, the viewer
 * is not its creator, caller standing is known to be unpaid (`callerPaid == false`), and the
 * viewer is not in the paid list (and for a one-payer DM request, `paidCount` is still zero).
 */
internal fun payableCollectionAmount(
    request: PaymentRequest,
    viewerId: ID?,
    now: Instant,
    callerPaid: Boolean?,
    paid: List<Payer>,
    nothingToPay: Boolean = false,
    payUnavailable: Boolean = false,
    paySheetOpen: Boolean = false,
): Fiat? {
    val each = request.collection?.amountEach ?: return null
    if (payUnavailable) return null
    if (viewerId == null || request.creator == viewerId || !request.isOpen(now)) return null
    if (callerPaid != false || nothingToPay || paid.any { it.userId == viewerId }) return null
    if (!paySheetOpen && request.isDm && (request.payerSummary?.paidCount ?: 0) >= 1) return null
    return each
}

/**
 * Whether the viewer has paid after a fetch lands. Paid never goes back to unpaid, so a fetch that
 * started before the viewer's payment landed cannot bring Pay back.
 */
internal fun callerPaidAfterFetch(heldPaid: Boolean?, fetchedPaid: Boolean): Boolean = (heldPaid == true) || fetchedPaid

/**
 * "<total paid> paid · <amount> each", as "$0 paid · $10.00 each": nothing paid reads as a whole
 * "$0", other amounts keep their cents.
 */
internal fun collectionHeaderText(resources: ResourceHelper, paid: Fiat, each: Fiat): String =
    resources.getString(R.string.label_collectionHeader, paid.collectionText(), each.collectionText())

/** A collection amount on its details: cents kept, except a whole zero. */
internal fun Fiat.collectionText(): String =
    formatted(if (quarks == 0L) Fiat.FormattingRule.Truncated else Fiat.FormattingRule.None)

/**
 * Holds [live] at its pre-sheet snapshot while [paySheetOpen] is true so an in-flight payment's
 * stream update never flips the details screen behind the scrim before the sheet finishes its
 * success hold and dismisses.
 */
internal fun <T> heldWhilePaySheetOpen(
    live: Flow<T>,
    paySheetOpen: Flow<Boolean>,
    initial: T,
): Flow<T> = combine(live, paySheetOpen.distinctUntilChanged()) { value, open ->
    value to open
}.runningFold(initial) { shown, (value, open) ->
    if (open) shown else value
}.distinctUntilChanged()
