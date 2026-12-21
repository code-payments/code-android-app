package com.flipcash.app.messenger.internal.request

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.analytics.ChatKind
import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.PaymentRequestEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.analytics.analytics
import com.flipcash.app.analytics.analyticsId
import com.flipcash.app.core.backup.MessageSendObserver
import com.flipcash.app.core.internal.errors.showNetworkError
import com.flipcash.app.core.ui.ConfirmationStyle
import com.flipcash.features.messenger.R
import com.flipcash.services.chat.GroupContentCrypto
import com.flipcash.services.models.CreatePaymentRequestError
import com.flipcash.services.models.PagingToken
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.IdempotencyKey
import com.flipcash.services.models.paymentrequest.NewCollectionRequest
import com.flipcash.services.models.paymentrequest.NewDmCollectionRequest
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import com.flipcash.services.user.UserManager
import com.flipcash.shared.amountentry.AmountEntryDelegate
import com.flipcash.shared.amountentry.AmountEntryLabel
import com.flipcash.shared.amountentry.AmountEntryStyle
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.GroupRosters
import com.flipcash.shared.chat.PaymentRequests
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.WidgetContent
import com.flipcash.shared.chat.PaymentRequestNotSent
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Fiat
import com.getcode.utils.ErrorUtils
import com.getcode.utils.trace
import com.getcode.util.resources.ResourceHelper
import com.getcode.view.LoadingSuccessState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import javax.inject.Inject
import kotlin.math.roundToLong
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Request Money history and the create flow behind its New Request button, frames 03–06 and 25 of
 * the group requests spec. One instance per opening of the step, so a draft never outlives it.
 */
@HiltViewModel
internal class RequestMoneyViewModel @Inject constructor(
    exchange: Exchange,
    private val resources: ResourceHelper,
    private val requests: PaymentRequests,
    private val rosters: GroupRosters,
    private val crypto: GroupContentCrypto,
    private val chatCoordinator: ChatCoordinator,
    private val userManager: UserManager,
    private val analytics: FlipcashAnalytics,
    private val sendObserver: MessageSendObserver = MessageSendObserver.None,
) : ViewModel() {

    enum class Stage { History, Amount, Summary, People, Name }

    enum class Sheet { None, Deadline, Confirm }

    data class State(
        val chatId: ChatId? = null,
        val chatKind: ChatKind = ChatKind.PRIVATE_GROUP,
        val stage: Stage = Stage.History,
        val sheet: Sheet = Sheet.None,
        val draft: NewRequestDraft? = null,
        /**
         * Group Money's flow: Request Money opens Amount Per Person, Next opens the confirm sheet,
         * and Send Request creates a collection. There is no History, Summary, People or Name.
         */
        val collections: Boolean = false,
        /**
         * The counterpart's first name when the chat is a tip DM. The flow is then a collection
         * for one payer whatever Group Money says: straight to amount entry, a DM request, the DM copy.
         */
        val counterpartName: String? = null,
        val collection: CollectionDraft? = null,
        /** What the creator has typed as a group collection's title. Never prefilled. */
        val collectionTitle: String = "",
        val sendProgress: LoadingSuccessState = LoadingSuccessState(),
        val previousToken: PagingToken? = null,
        val previousEnd: Boolean = false,
        val loadingPrevious: Boolean = false,
    ) {
        /** A group collection is titled; a tip DM's sends no text. */
        val asksForTitle: Boolean get() = collections && counterpartName == null

        /** [collectionTitle] trimmed, or null when it is blank or over the limit. */
        val validCollectionTitle: String? get() = CollectionTitle.validated(collectionTitle)

        val canContinueFromTitle: Boolean get() = !asksForTitle || validCollectionTitle != null
    }

    /**
     * A collection on its way to the confirm sheet. [idempotencyKey] is kept while the amount and
     * [title] are, so a retry after a failed Create reuses it and the same sealed bytes; either
     * changing mints a new key and drops [sealed]. [createdRequestId] is set once Create succeeds,
     * so a retry only resends the message.
     *
     * @param title the validated title a group's collection is sealed from; null for a tip DM, which
     *   sends no text.
     * @param sealed the title's seal under [KeyedSeal.key]. A seal draws a fresh nonce, so it is
     *   reused only under the same key: the server dedupes a retry by key and expects the same text.
     */
    data class CollectionDraft(
        val amount: Fiat,
        val idempotencyKey: IdempotencyKey,
        val title: String? = null,
        val sealed: KeyedSeal? = null,
        val createdRequestId: ID? = null,
    )

    /** A sealed title and the idempotency key it was sealed for. */
    data class KeyedSeal(val key: IdempotencyKey, val text: PaymentRequestText.Encrypted)

    sealed interface Effect {
        /** The request is out (or its message is queued to retry from the chat): back to the chat. */
        data object Sent : Effect
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val effects = Channel<Effect>(Channel.BUFFERED)
    val effectFlow: Flow<Effect> = effects.receiveAsFlow()

    // Conversation-scoped retry handler so tapping Retry on "Message Not Sent" still runs after
    // Effect.Sent dismisses this sheet and cancels viewModelScope.
    private var retryHandler: ((ChatId, ID, String) -> Unit)? = null

    private val currency = exchange.preferredRate.currency

    val amountDelegate = AmountEntryDelegate(
        exchange = exchange,
        scope = viewModelScope,
        style = AmountEntryStyle(
            actionLabel = AmountEntryLabel.Plain(resources.getString(R.string.action_next)),
            actionStyle = ConfirmationStyle.Button,
        ),
    ).also { delegate ->
        // Without a currency the keypad draws a bare number and enters with no fraction digits.
        exchange.getCurrency(currency.name)?.let(delegate::onCurrencyChanged)
    }

    /** The chat's requests, refetched on open. History reads both sections from these. */
    val chatRequests: StateFlow<List<PaymentRequest>> = _state
        .flatMapLatest { s -> s.chatId?.let(requests::inChat) ?: flowOf(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Who Select People lists, the creator first. A member the roster doesn't know yet is left out. */
    val members: StateFlow<List<ChatMember>> = combine(_state, rosters.state) { s, all ->
        val chatId = s.chatId ?: return@combine emptyList()
        val roster = all[chatId].orEmpty()
        val viewerId = userManager.accountId ?: return@combine emptyList()
        NewRequestDraft.members(viewerId, roster).mapNotNull { id -> roster.firstOrNull { it.userId == id } }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val viewerId: ID? get() = userManager.accountId

    /**
     * [collections] is Group Money's flag: the flow starts at Amount Per Person and creates a
     * collection, with no request list to load.
     *
     * [onRetryMessage] handles the "Message Not Sent" Retry action after this sheet closes and its
     * [viewModelScope] is cancelled; pass the conversation-scoped view model's retry handler.
     */
    fun open(
        chatId: ChatId,
        collections: Boolean = false,
        counterpartName: String? = null,
        chatKind: ChatKind = if (counterpartName != null) ChatKind.DM else ChatKind.PRIVATE_GROUP,
        onRetryMessage: ((ChatId, ID, String) -> Unit)? = null,
    ) {
        if (onRetryMessage != null) retryHandler = onRetryMessage
        if (_state.value.chatId == chatId) return
        val resolvedKind = if (counterpartName != null) ChatKind.DM else chatKind
        if (counterpartName != null) {
            // A tip DM: one payer, so no history, people or deadline; it never reads the flag.
            amountDelegate.reset()
            _state.update {
                it.copy(
                    chatId = chatId,
                    chatKind = resolvedKind,
                    collections = true,
                    counterpartName = counterpartName,
                    stage = Stage.Amount,
                )
            }
            return
        }
        if (collections) {
            amountDelegate.reset()
            _state.update { it.copy(chatId = chatId, chatKind = resolvedKind, collections = true, stage = Stage.Amount) }
            return
        }
        _state.update { it.copy(chatId = chatId, chatKind = resolvedKind) }
        viewModelScope.launch { requests.loadChat(chatId) }
        viewModelScope.launch { rosters.load(chatId) }
        loadMorePrevious()
    }

    /** The next page of Previous Requests, while there is one. */
    fun loadMorePrevious() {
        val s = _state.value
        val chatId = s.chatId ?: return
        if (s.loadingPrevious || s.previousEnd) return
        _state.update { it.copy(loadingPrevious = true) }
        viewModelScope.launch {
            requests.resolvedPage(chatId, s.previousToken)
                .onSuccess { page ->
                    _state.update {
                        it.copy(
                            loadingPrevious = false,
                            previousToken = page.pagingToken,
                            previousEnd = !page.hasMore || page.pagingToken == null,
                        )
                    }
                }
                .onFailure { _state.update { it.copy(loadingPrevious = false) } }
        }
    }

    fun newRequest() {
        amountDelegate.reset()
        _state.update { it.copy(stage = Stage.Amount, draft = null) }
    }

    /** The keypad's amount, or null at zero. */
    fun enteredAmount(): Fiat? {
        val entered = amountDelegate.state.value.enteredAmount
        if (entered <= 0.0) return null
        // Rounded, not truncated: 2.01 as a Double is 2.00999…, and a share a quark short of a whole
        // cent is rejected as Invalid Shares (a collection's as Invalid Amount).
        return Fiat(quarks = (entered * Fiat.MULTIPLIER).roundToLong(), currencyCode = currency)
    }

    /** Amount Per Person's Next. Zero stays put, and so does a send in flight. */
    fun amountEntered() {
        if (_state.value.sendProgress.loading) return
        val amount = enteredAmount() ?: return
        if (_state.value.collections) return confirmCollection(amount)
        val viewerId = userManager.accountId ?: return
        val chatId = _state.value.chatId ?: return
        val roster = rosters.state.value[chatId].orEmpty()
        _state.update { s ->
            val draft = s.draft?.copy(amount = amount) ?: NewRequestDraft(
                viewerId = viewerId,
                members = NewRequestDraft.members(viewerId, roster),
                title = defaultTitle(),
                amount = amount,
            )
            s.copy(stage = Stage.Summary, draft = draft)
        }
    }

    fun editPeople() = _state.update { it.copy(stage = Stage.People) }

    fun editName() = _state.update { it.copy(stage = Stage.Name) }

    fun editDeadline() = _state.update { it.copy(sheet = Sheet.Deadline) }

    fun toggle(member: ID) {
        val draft = _state.value.draft ?: return
        // Members who arrived in the roster after the draft began join its order at the end.
        val withMember = if (member in draft.members) draft else draft.copy(members = draft.members + listOf(member))
        val selected = withMember.toggled(member)
        if (selected == null) {
            val (title, message) = maxPeopleNotice(resources)
            BottomBarManager.showInfo(title = title, message = message)
            return
        }
        _state.update { it.copy(draft = withMember.copy(selected = selected)) }
    }

    fun rename(title: String) {
        val renamed = _state.value.draft?.renamed(title, MAX_TITLE) ?: return
        _state.update { it.copy(stage = Stage.Summary, draft = renamed) }
    }

    fun chooseDeadline(deadline: NewRequestDraft.Deadline) {
        _state.update { it.copy(sheet = Sheet.None, draft = it.draft?.copy(deadline = deadline)) }
    }

    fun dismissSheet() {
        if (_state.value.sendProgress.loading) return
        _state.update { it.copy(sheet = Sheet.None) }
    }

    /** The summary's button: the confirm sheet, with the send's idempotency key minted on first open. */
    fun requestConfirm() {
        val draft = _state.value.draft ?: return
        if (!draft.canSend) return
        _state.update {
            it.copy(
                sheet = Sheet.Confirm,
                draft = draft.copy(idempotencyKey = draft.idempotencyKey ?: IdempotencyKey.random()),
            )
        }
    }

    /** The title field of a group collection. Nothing is sealed or re-keyed until Next. */
    fun collectionTitleChanged(title: String) {
        if (_state.value.sendProgress.loading) return
        _state.update { it.copy(collectionTitle = title) }
    }

    /**
     * A collection's Next: the confirm sheet, keeping the idempotency key (and the seal made under
     * it) while the amount and title are unchanged. Either changing mints a new key, because the
     * server dedupes a retry by key and would answer a different request with the first one.
     */
    private fun confirmCollection(amount: Fiat) {
        _state.update { s -> s.copy(sheet = Sheet.Confirm, collection = s.derivedCollection(amount)) }
    }

    private fun State.derivedCollection(amount: Fiat): CollectionDraft {
        val title = if (asksForTitle) validCollectionTitle else null
        val held = collection?.takeIf { it.amount == amount && it.title == title }
        return held ?: CollectionDraft(amount, IdempotencyKey.random(), title = title)
    }

    /**
     * The tray's review page: the draft from the keypad and title as they stand, re-keyed only when
     * either changed. False when there is no amount, or a group's title is blank.
     */
    fun reviewCollection(): Boolean {
        if (_state.value.sendProgress.loading) return false
        val amount = enteredAmount() ?: return false
        if (_state.value.asksForTitle && !_state.value.canContinueFromTitle) return false
        _state.update { it.copy(collection = it.derivedCollection(amount)) }
        return true
    }

    /** Back within the flow. Returns false at History, or at Amount for a collection, where back leaves the step. */
    fun back(): Boolean {
        val s = _state.value
        if (s.sheet != Sheet.None) {
            dismissSheet()
            return true
        }
        if (s.collections) return false
        val previous = when (s.stage) {
            Stage.History -> return false
            Stage.Amount -> Stage.History
            Stage.Summary -> Stage.Amount
            Stage.People, Stage.Name -> Stage.Summary
        }
        // Leaving Amount back to History drops the draft; the request was never sent.
        _state.update { it.copy(stage = previous, draft = if (previous == Stage.History) null else it.draft) }
        return true
    }

    /** Confirm's Send Request: Create once per confirm, then the widget message. */
    fun send() {
        if (_state.value.collections) return sendCollection()
        val s = _state.value
        val chatId = s.chatId ?: return
        val draft = s.draft ?: return
        val key = draft.idempotencyKey ?: return
        val viewerId = userManager.accountId ?: return
        if (s.sendProgress.loading) return
        _state.update { it.copy(sendProgress = LoadingSuccessState(loading = true)) }
        viewModelScope.launch {
            val requestId = draft.createdRequestId ?: run {
                val text = crypto.sealPaymentRequestText(chatId, viewerId, draft.title, "")
                    .getOrElse { return@launch failed(it, chatId, draft) }
                val split = draft.toSplit(chatId, text, Clock.System.now())
                    ?: return@launch failed(IllegalStateException("draft not sendable"), chatId, draft)
                val created = requests.create(split, key).getOrElse { return@launch failed(it, chatId, draft) }
                // Once per confirm: a retry reuses createdRequestId and never reaches here.
                analytics.track(
                    PaymentRequestEvents.created(
                        payerCount = draft.requestedCount,
                        state = AnalyticsState.SUCCESS,
                        amount = draft.totalAmount?.analytics,
                        error = null,
                        requestId = created.id.analyticsId,
                        chatId = chatId.analyticsId,
                        chat = s.chatKind,
                    ),
                )
                created.id
            }
            _state.update { it.copy(draft = it.draft?.copy(createdRequestId = requestId)) }
            // The request is live, so the deck shows it whatever happens here. Only the message is
            // retried, under the same request id; Create is never called again for this confirm.
            sendMessage(chatId, requestId)
        }
    }

    /**
     * A collection's Send Request: Create with the amount entered and, for a group, its sealed
     * title, then the widget message. A group collection never goes out without its title sealed:
     * no valid title or no seal fails before Create, and plaintext is never a fallback.
     */
    private fun sendCollection() {
        val s = _state.value
        if (s.chatId == null || s.collection == null || s.sendProgress.loading) return
        _state.update { it.copy(sendProgress = LoadingSuccessState(loading = true)) }
        viewModelScope.launch { createCollection(inline = false) }
    }

    /** What the creation tray's swipe got. */
    sealed interface CreateOutcome {
        /** Created and posted to the thread as [requestId]; the tray's ticket flies to that row. */
        data class Sent(val requestId: ID) : CreateOutcome
        /** Nothing was created; the tray shows [copy] under the ticket and keeps its fields. */
        data class Failed(val copy: ErrorCopy) : CreateOutcome
        /** Nothing to send, a send already in flight, or the draft changed while sealing. */
        data object Skipped : CreateOutcome
    }

    data class ErrorCopy(val title: String, val message: String)

    /**
     * The creation tray's swipe: re-derives the draft from the keypad and title as they stand (so
     * the title typed is the title sent), then Create and the widget message, suspending until
     * both finish. A failure comes back as copy for the tray rather than an alert over it. The send
     * runs in the view model, so a swipe cancelled with its tray still finishes Create and the
     * message, and still clears loading.
     */
    suspend fun sendFromTray(): CreateOutcome {
        if (_state.value.sendProgress.loading) return CreateOutcome.Skipped
        if (!reviewCollection() || _state.value.chatId == null) return CreateOutcome.Skipped
        _state.update { it.copy(sendProgress = LoadingSuccessState(loading = true)) }
        // Cleared when the swipe is cancelled: no ticket can fly then, so the send must not arm a hold.
        var ticketWanted = true
        val send = viewModelScope.async { createCollection(inline = true, ticketWanted = { ticketWanted }) }
        try {
            return send.await()
        } catch (failure: Throwable) {
            if (failure is CancellationException && send.isActive) {
                // The swipe was cancelled with its tray; the send goes on in the view model and may
                // arm the hold after this point, so release once it is done.
                ticketWanted = false
                send.invokeOnCompletion { releaseTicket() }
            } else {
                // The send itself failed or was cancelled: it is over, and no ticket will fly.
                releaseTicket()
            }
            throw failure
        }
    }

    /** The request whose ticket the first-message push ask is waiting on, until it settles. */
    private var heldTicket: ID? = null

    /**
     * The tray left the screen. A ticket that did not fly ([flownRequestId] is not the one held:
     * no flight, an unmeasured ticket, a refused launch) will never settle on its own, so release it.
     * One that is flying settles when its flight finishes.
     */
    fun trayClosed(flownRequestId: ID?) {
        if (heldTicket != flownRequestId) releaseTicket()
    }

    private fun releaseTicket() {
        heldTicket?.let(sendObserver::ticketSettled)
        heldTicket = null
    }

    /**
     * A collection's Create with the amount entered and, for a group, its sealed title, then the
     * widget message. A group collection never goes out without its title sealed: no valid title
     * or no seal fails before Create, and plaintext is never a fallback. The caller has set
     * loading. With [inline], a failure's copy is returned instead of shown.
     */
    private suspend fun createCollection(inline: Boolean, ticketWanted: () -> Boolean = { true }): CreateOutcome {
        val s = _state.value
        val chatId = s.chatId
        val collection = s.collection
        if (chatId == null || collection == null) {
            _state.update { it.copy(sendProgress = LoadingSuccessState()) }
            return CreateOutcome.Skipped
        }
        val key = collection.idempotencyKey
        val requestId = collection.createdRequestId ?: run {
            // A DM request asks the one person on the other end; a group's asks nobody in advance.
            val dm = s.counterpartName != null
            val payerCount = if (dm) DM_PAYER_COUNT else COLLECTION_PAYER_COUNT
            val totalAmount = if (dm) collection.amount else null
            val text = if (dm) null else {
                when (val sealed = sealedTitle(chatId, collection)) {
                    is TitleSeal.Ready -> sealed.text
                    is TitleSeal.Failed ->
                        return failed(NotSendable(sealed.cause), chatId, payerCount, totalAmount, inline)
                    // Amount or title changed while sealing: this send is for a draft that no
                    // longer exists, so nothing is created. The creator confirms the new one.
                    TitleSeal.Stale -> {
                        _state.update { it.copy(sendProgress = LoadingSuccessState()) }
                        return CreateOutcome.Skipped
                    }
                }
            }
            val request = if (dm) NewDmCollectionRequest(chatId, collection.amount)
            else NewCollectionRequest(chatId, collection.amount, text)
            val created = requests.create(request, key)
                .getOrElse { return failed(it, chatId, payerCount, totalAmount, inline) }
            // A DM request has one payer, so its total is the amount entered; an open group
            // collection has no total and omits the field.
            analytics.track(
                PaymentRequestEvents.created(
                    payerCount = payerCount,
                    state = AnalyticsState.SUCCESS,
                    amount = totalAmount?.analytics,
                    error = null,
                    requestId = created.id.analyticsId,
                    chatId = chatId.analyticsId,
                    chat = s.chatKind,
                ),
            )
            created.id
        }
        // Only the draft this send was for takes the id; one re-keyed meanwhile is a new request.
        _state.update { st ->
            val held = st.collection
            if (held?.idempotencyKey == key) st.copy(collection = held.copy(createdRequestId = requestId, sealed = null)) else st
        }
        if (inline && ticketWanted()) {
            // Armed before the send: the server accepts it before the flight exists, and the
            // notification prompt must not land while the ticket is still on its way to the chat.
            // Skipped for a swipe cancelled mid-Create: that tray is gone and nothing will fly.
            sendObserver.holdForTicket(requestId)
            heldTicket = requestId
        }
        sendMessage(chatId, requestId)
        return CreateOutcome.Sent(requestId)
    }

    /** A collection that failed on this device before Create (no title, no account, no seal). */
    private class NotSendable(cause: Throwable) : Exception(cause)

    private sealed interface TitleSeal {
        data class Ready(val text: PaymentRequestText.Encrypted) : TitleSeal
        data class Failed(val cause: Throwable) : TitleSeal
        data object Stale : TitleSeal
    }

    /**
     * [collection]'s title sealed with the chat key. Reuses the seal held for the same idempotency
     * key, since a seal draws a fresh nonce and a retry under one key must send the same bytes.
     */
    private suspend fun sealedTitle(chatId: ChatId, collection: CollectionDraft): TitleSeal {
        val key = collection.idempotencyKey
        collection.sealed?.takeIf { it.key == key }?.let { return TitleSeal.Ready(it.text) }
        val title = collection.title
            ?: return TitleSeal.Failed(IllegalStateException("group collection has no valid title"))
        val viewerId = userManager.accountId
            ?: return TitleSeal.Failed(IllegalStateException("no signed-in account to seal as"))
        val sealed = crypto.sealPaymentRequestText(chatId, viewerId, title, "")
            .getOrElse { return TitleSeal.Failed(it) }
        // The seal suspended: store it only under the key it was made for.
        var stored = false
        _state.update { st ->
            val held = st.collection
            stored = held?.idempotencyKey == key
            if (stored && held != null) st.copy(collection = held.copy(sealed = KeyedSeal(key, sealed))) else st
        }
        return if (stored) TitleSeal.Ready(sealed) else TitleSeal.Stale
    }

    private suspend fun sendMessage(chatId: ChatId, requestId: ID) {
        chatCoordinator.sendPaymentRequest(chatId, requestId)
            .onFailure { cause -> (cause as? PaymentRequestNotSent)?.let { messageNotSent(chatId, requestId, it) } }
        _state.update { it.copy(sheet = Sheet.None, sendProgress = LoadingSuccessState(success = true)) }
        effects.send(Effect.Sent)
    }

    /** The chat's own "Message Not Sent" error, retrying the same pending row. */
    private fun messageNotSent(chatId: ChatId, requestId: ID, failure: PaymentRequestNotSent) {
        BottomBarManager.showInfo(
            title = resources.getString(R.string.title_messageNotSent),
            message = resources.getString(R.string.description_messageNotSent),
            actions = listOf(
                BottomBarAction(text = resources.getString(R.string.action_retry)) {
                    val handler = retryHandler
                    if (handler != null) {
                        handler(chatId, requestId, failure.pendingClientIdHex)
                    } else {
                        viewModelScope.launch {
                            val content = MessageContent.Widget(WidgetContent.PaymentRequest(requestId))
                            chatCoordinator.retryMessage(chatId, failure.pendingClientIdHex, listOf(content))
                        }
                    }
                },
            ),
            showCancel = true,
        )
    }

    private suspend fun failed(error: Throwable, chatId: ChatId, draft: NewRequestDraft) {
        failed(error, chatId, draft.requestedCount, draft.totalAmount, inline = false)
    }

    /**
     * Tracks the failure and resets the send. Shows the error, or with [inline] returns it for the
     * tray to show under the ticket.
     */
    private suspend fun failed(
        error: Throwable,
        chatId: ChatId,
        payerCount: Int,
        total: Fiat?,
        inline: Boolean,
    ): CreateOutcome.Failed {
        analytics.track(
            PaymentRequestEvents.created(
                payerCount = payerCount,
                state = AnalyticsState.FAILURE,
                amount = total?.analytics,
                error = error.analytics,
                requestId = null,
                chatId = chatId.analyticsId,
                chat = _state.value.chatKind,
            ),
        )
        _state.update { it.copy(sheet = Sheet.None, sendProgress = LoadingSuccessState()) }
        val failure = failureCopy(error, chatId)
        if (!inline) {
            when (failure.kind) {
                FailureKind.Network -> ErrorUtils.showNetworkError(resources)
                else -> BottomBarManager.showError(title = failure.copy.title, message = failure.copy.message)
            }
        }
        return CreateOutcome.Failed(failure.copy)
    }

    private enum class FailureKind { Request, Generic, Network }

    private class Failure(val kind: FailureKind, val copy: ErrorCopy)

    private suspend fun failureCopy(error: Throwable, chatId: ChatId): Failure {
        val dm = _state.value.counterpartName != null
        val message = when {
            error is CreatePaymentRequestError.Denied ->
                if (dm) R.string.error_description_requestDenied_dm
                else R.string.error_description_requestDenied
            error is CreatePaymentRequestError.InvalidCurrency -> R.string.error_description_requestCurrency
            // A DM request is a collection with no deadline, shares or text, and the keypad holds its
            // amount to the currency's decimals: these results are unreachable there, so they are the
            // generic error, as on iOS, rather than the group copy for a deadline or a roster.
            dm && error.isUnreachableForDm() -> {
                trace(tag = "RequestMoney", message = "DM create refused: ${error::class.simpleName} in $chatId", error = error)
                return genericFailure()
            }
            // No title, no account or no seal: nothing reached the server, so it's the generic
            // error, as on iOS, not the network one.
            error is NotSendable -> {
                trace(tag = "RequestMoney", message = "collection not sendable", error = error)
                return genericFailure()
            }
            // The title or name failed moderation: "Can't Send Request", with no category named.
            error is CreatePaymentRequestError.TextModerated -> R.string.error_description_generic
            error is CreatePaymentRequestError.InvalidEndsAt -> R.string.error_description_requestEndsAt
            error is CreatePaymentRequestError.InvalidShares -> {
                // Select People lists only the reloaded roster, so a member who left can't be
                // unchecked there; drop them from the draft or every retry names them again.
                rosters.load(chatId).onSuccess { roster ->
                    _state.update { it.copy(draft = it.draft?.keeping(roster)) }
                }
                R.string.error_description_requestShares
            }
            // Unreachable results from a private group, and network failures: the app's
            // network error.
            else -> {
                trace(tag = "RequestMoney", message = "create failed: ${error::class.simpleName}", error = error)
                return Failure(
                    FailureKind.Network,
                    ErrorCopy(
                        title = resources.getString(R.string.error_title_noInternet),
                        message = resources.getString(R.string.error_description_noInternet),
                    ),
                )
            }
        }
        return Failure(
            FailureKind.Request,
            ErrorCopy(
                title = resources.getString(R.string.error_title_cantSendRequest),
                message = resources.getString(message),
            ),
        )
    }

    private fun genericFailure() = Failure(
        FailureKind.Generic,
        ErrorCopy(
            title = resources.getString(R.string.error_title_generic),
            message = resources.getString(R.string.error_description_generic),
        ),
    )

    /** Results a DM request can't produce, or that name a feature it doesn't have. */
    private fun Throwable.isUnreachableForDm() = this is CreatePaymentRequestError.InvalidAmount ||
        this is CreatePaymentRequestError.ChatNotSupported ||
        this is CreatePaymentRequestError.EncryptionNotAllowed ||
        this is CreatePaymentRequestError.EncryptionRequired ||
        this is CreatePaymentRequestError.TextModerated ||
        this is CreatePaymentRequestError.InvalidEndsAt ||
        this is CreatePaymentRequestError.InvalidShares ||
        this is CreatePaymentRequestError.Unrecognized

    private fun defaultTitle(): String = resources.getString(
        R.string.label_defaultRequestTitle,
        LocalDate.now().dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()),
    )

    companion object {
        const val MAX_TITLE = 100

        // A collection asks nobody in advance, so its created event counts no payers.
        private const val COLLECTION_PAYER_COUNT = 0

        // A DM request asks exactly one person.
        private const val DM_PAYER_COUNT = 1
    }
}
