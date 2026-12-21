package com.flipcash.app.messenger.internal.screens.profile

import androidx.lifecycle.viewModelScope
import com.flipcash.analytics.ProfileMenuAction
import com.flipcash.analytics.ProfilePinnedAction as PinnedButton
import com.flipcash.analytics.events.ProfileEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.blocklist.BlocklistCoordinator
import com.flipcash.app.contacts.ContactCoordinator
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.app.messenger.internal.payment.StartChattingPayer
import com.flipcash.features.messenger.R
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.chat.E2eePolicy
import com.flipcash.services.controllers.ProfileController
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ViewerState
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.payments.TipPaymentDelegate
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Token
import com.getcode.util.resources.ResourceHelper
import com.getcode.view.BaseViewModel
import com.getcode.view.LoadingSuccessState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
internal class ChatProfileViewModel @Inject constructor(
    private val contactCoordinator: ContactCoordinator,
    private val userManager: UserManager,
    private val featureFlags: FeatureFlagController,
    private val blocklist: BlocklistCoordinator,
    private val profiles: ProfileController,
    private val dispatchers: DispatcherProvider,
    private val resources: ResourceHelper,
    private val chatCoordinator: ChatCoordinator,
    private val tipPaymentDelegate: TipPaymentDelegate,
    private val e2eePolicy: E2eePolicy,
    private val startChattingPayer: StartChattingPayer,
    private val analytics: FlipcashAnalytics,
) : BaseViewModel<ChatProfileViewModel.State, ChatProfileViewModel.Event>(
    initialState = State(selfId = userManager.accountId),
    updateStateForEvent = updateStateForEvent,
    defaultDispatcher = dispatchers.Default,
) {
    data class State(
        val participant: ChatParticipant? = null,
        /** What opened the profile. A start-chatting payment from a scanned card is a tip. */
        val origin: ProfileOrigin = ProfileOrigin.Chat,
        val processingState: LoadingSuccessState = LoadingSuccessState(),
        /** The viewer's own user id, so the screen can tell their own profile from someone else's. */
        val selfId: ID? = null,
        /** Whether the full profile has replaced the cached participant. */
        val isFullProfileLoaded: Boolean = false,
        /**
         * The profile fetch has finished, whether it succeeded or not. The start-chatting fee is a
         * field of the full profile, so the pinned action waits for this rather than state a
         * regional fee the person did not set.
         */
        val profileSettled: Boolean = false,
        /** The tip DM with this person, derived rather than fetched; it may not exist yet. */
        val dmChatId: ChatId? = null,
        /** Whether that DM has members, which is what makes it exist. */
        val dmExists: Boolean = false,
        val isBlocked: Boolean = false,
        /** The first metadata read can resolve to a chat with no viewer state. */
        val viewerStateResolved: Boolean = false,
        val viewerState: ViewerState? = null,
        /** Null until it has loaded. */
        val fee: Fiat? = null,
        /** Whether the DM's metadata satisfies the encryption policy. */
        val isEncrypted: Boolean = false,
        /** The token a start-chatting payment would come from. */
        val token: Token? = null,
        val paymentSheetVisible: Boolean = false,
        /**
         * Counts the times the fee sheet has opened, across people, so a gesture on a sheet that has
         * since closed and reopened does not match the new one.
         */
        val offerSerial: Int = 0,
        val sendProgress: LoadingSuccessState = LoadingSuccessState(),
        /**
         * People whose fee was paid, is being paid, or may have been paid (a transfer that went out
         * with no answer), from this view model. The fee sheet's own
         * show and dismiss reset [sendProgress], so this is what remembers that a payment is out:
         * a payment can only be repeated once the DM it bought has had time to appear, and never
         * while it is in flight.
         */
        val paidRecipients: Set<ID> = emptySet(),
        /**
         * People the signed-in account holds a start-chat payment to, from any profile, this one
         * or one since closed: the payment is out or may have landed, and its DM has not shown.
         */
        val heldRecipients: Set<ID> = emptySet(),
        /**
         * A start-chatting payment is out, or paid and waiting for its chat: the fee sheet stays up
         * and cannot be dismissed until the chat is ready, or the payment fails.
         */
        val paymentInProgress: Boolean = false,
    ) {
        /** Null for your own profile, for anyone but a tip user, and until [profileSettled]. */
        val pinnedAction: ProfilePinnedAction?
            get() {
                val person = participant as? ChatParticipant.TipUser ?: return null
                if (!profileSettled) return null
                return resolvePinnedAction(
                    isSelf = person.userId == selfId,
                    isBlocked = isBlocked,
                    dmExists = dmExists,
                    fee = fee,
                    paid = person.userId in paidRecipients || person.userId in heldRecipients,
                    // Opened from a pending free chat: its own composer starts the chat, so the
                    // profile does not offer the paid Start Chatting beside it.
                    allowStartChatting = origin != ProfileOrigin.PendingDm,
                )
            }

        /**
         * What the open fee sheet offers: who the slide pays and how much. Null while the sheet is
         * down, for anyone but a tip user, and until the fee has loaded.
         */
        val paymentOffer: PaymentOffer?
            get() {
                if (!paymentSheetVisible) return null
                val person = participant as? ChatParticipant.TipUser ?: return null
                return PaymentOffer(recipient = person.userId, fee = fee ?: return null, serial = offerSerial)
            }

        val muteChatId: ChatId?
            get() = dmChatId?.takeIf { dmExists && !isBlocked }

        fun menuItems(group: ProfileGroup? = null): List<ChatProfileAction> = profileMenuItems(
            isBlocked = isBlocked,
            hasEncryptedDm = dmExists && isEncrypted,
            group = group,
            userId = (participant as? ChatParticipant.TipUser)?.userId,
        )
    }

    /**
     * The fee sheet as it was drawn: the person the slide pays, the fee it showed, and which
     * opening of the sheet it was. The slide hands this back, so a payment goes only to the offer
     * the person saw.
     */
    data class PaymentOffer(val recipient: ID, val fee: Fiat, val serial: Int)

    sealed interface Event {
        /**
         * [isFullProfile] says the participant is the server's whole profile, as a link's lookup
         * hands over. A cached participant renders at once while the full profile loads.
         * [origin] is what opened the profile.
         */
        data class OnParticipantSet(
            val participant: ChatParticipant,
            val isFullProfile: Boolean = false,
            val origin: ProfileOrigin = ProfileOrigin.Chat,
        ) : Event
        /** The fetch for a partial participant failed; the cached one stays. */
        data object ProfileFetchFailed : Event
        /** The participant as the server has them, replacing the cached one the screen opened on. */
        data class ProfileLoaded(val participant: ChatParticipant.TipUser) : Event
        data object BlockUser : Event
        data class BlockConfirmed(val participant: ChatParticipant.TipUser) : Event
        data class BlockProcessing(val loading: Boolean = false, val success: Boolean = false): Event
        data object BlockSuccessful: Event

        data class DmChatIdResolved(val chatId: ChatId?) : Event
        data class DmExistsChanged(val exists: Boolean) : Event
        data class BlockedChanged(val isBlocked: Boolean) : Event
        data class ChatStateChanged(
            val isEncrypted: Boolean,
            val viewerState: ViewerState? = null,
        ) : Event
        /** [recipient]'s start-chatting fee; a fee for anyone else is dropped. */
        data class FeeLoaded(val fee: Fiat?, val recipient: ID) : Event
        data class TokenUpdated(val token: Token) : Event

        /** The pinned button was tapped; what it does is [State.pinnedAction]'s. */
        data object PinnedActionTapped : Event

        /** A row of the profile menu was tapped; the screen routes it separately. */
        data class MenuActionPicked(val action: ChatProfileAction) : Event
        data object Unblock : Event
        /**
         * The slide on the fee sheet was confirmed for [offer], the one the sheet drew. It pays only
         * if that is still the offer on screen.
         */
        data class ConfirmStartChatting(val offer: PaymentOffer) : Event
        /** The fee for [recipient] is out; nothing may pay it again until the DM shows or it fails. */
        data class PaymentStarted(val recipient: ID) : Event
        data class HeldRecipientsChanged(val held: Set<ID>) : Event
        /** The payment for [recipient] did not go through, so it may be tried again. */
        data class PaymentFailed(val recipient: ID) : Event
        data object ShowPaymentSheet : Event
        data object DismissPaymentSheet : Event
        /** The gate cleared for [recipient]: their fee sheet opens, unless the screen moved on. */
        data class PaymentSheetOffered(val recipient: ID) : Event

        /** The chat paid for [recipient] is ready, or has been given up on: their sheet may go. */
        data class PaymentFinished(val recipient: ID) : Event
        /** Progress of the payment to [recipient]; it shows only while they are on screen. */
        data class PaymentProgress(
            val recipient: ID,
            val loading: Boolean = false,
            val success: Boolean = false,
        ) : Event
        /** An Add Money alert action: asks for the deposit screen, which arrives as [OpenScreen]. */
        data object PresentDepositOptions : Event

        /** Outgoing: the host decides whether that is a pop back to the chat or a push. */
        data class OpenChat(val chatId: ChatId) : Event
        data class OpenScreen(val route: AppRoute, val asSheet: Boolean = false) : Event
    }

    init {
        eventFlow
            .filterIsInstance<Event.OnParticipantSet>()
            .filter { it.participant is ChatParticipant.TipUser }
            // Not distinct: a repeat of the same participant (a second visit in a flow that keeps
            // this view model) has to fetch. Latest: a fetch for someone the screen has moved on
            // from is dropped rather than landing on the next person.
            .collectLatestIn(viewModelScope) { event ->
                if (event.isFullProfile) return@collectLatestIn
                val userId = (event.participant as ChatParticipant.TipUser).userId
                // A roster page can carry a blank name. Keep the cached participant if the fetch fails.
                val fetched = profiles.getProfileForUser(userId).getOrNull()
                if (fetched != null) {
                    dispatchEvent(Event.ProfileLoaded(ChatParticipant.TipUser(userId, fetched)))
                } else {
                    dispatchEvent(Event.ProfileFetchFailed)
                }
            }

        eventFlow
            .filterIsInstance<Event.OnParticipantSet>()
            .map { it.participant }
            .filterIsInstance<ChatParticipant.Contact>()
            .distinctUntilChanged()
            .map { it.contact }
            .onEach { contact ->
                // TODO:
            }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.BlockUser>()
            .mapNotNull { stateFlow.value.participant }
            .filterIsInstance<ChatParticipant.TipUser>()
            .onEach { participant ->
                BottomBarManager.showAlert(
                    // "Block ?" is what this read for an account with no display name.
                    title = resources.getString(
                        R.string.prompt_title_blockUser,
                        participant.name ?: resources.getString(R.string.title_unnamedUser),
                    ),
                    message = resources.getString(R.string.prompt_description_blockUser),
                    actions = listOf(
                        BottomBarAction(
                            text = resources.getString(R.string.action_block),
                        ) {
                            dispatchEvent(Event.BlockConfirmed(participant))
                        }
                    ),
                    showCancel = true,
                )
            }.launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.BlockConfirmed>()
            .map { it.participant }
            .onEach { participant ->
                dispatchEvent(Event.BlockProcessing(loading = true))
                blocklist.blockUser(participant.userId)
                    .onSuccess {
                        dispatchEvent(Event.BlockProcessing(success = true))
                        delay(500.milliseconds)
                        dispatchEvent(Event.BlockSuccessful)
                    }
                    .onFailure {
                        dispatchEvent(Event.BlockProcessing())
                        BottomBarManager.showError(
                            title = resources.getString(R.string.error_title_failedToBlock),
                            message = resources.getString(R.string.error_description_failedToBlock),
                        )
                    }
            }
            .launchIn(viewModelScope)

        initProfileObservers()
        initPinnedActionHandlers()
    }

    private fun initProfileObservers() {
        val userIds = stateFlow
            .map { (it.participant as? ChatParticipant.TipUser)?.userId }
            .filterNotNull()
            .distinctUntilChanged()

        userIds
            .onEach { userId ->
                dispatchEvent(Event.DmChatIdResolved(chatCoordinator.generateChatId(userId).getOrNull()))
            }
            .launchIn(viewModelScope)

        userIds
            .flatMapLatest { blocklist.observeIsBlocked(it) }
            .onEach { dispatchEvent(Event.BlockedChanged(it)) }
            .launchIn(viewModelScope)

        // Nullable on purpose: moving to a person with no DM yet has to end the last person's
        // subscriptions, and coming back to one has to start them again.
        val chatIds = stateFlow.map { it.dmChatId }.distinctUntilChanged()

        // A block hides the DM but leaves its members, so this stays true through one; the pinned
        // action puts blocked first for that reason.
        chatIds
            .flatMapLatest { chatId ->
                if (chatId == null) {
                    emptyFlow()
                } else {
                    chatCoordinator.observeMembers(chatId).map { it.isNotEmpty() }.distinctUntilChanged()
                }
            }
            .onEach { dispatchEvent(Event.DmExistsChanged(it)) }
            .launchIn(viewModelScope)

        chatIds
            .flatMapLatest { chatId ->
                if (chatId == null) {
                    emptyFlow()
                } else {
                    chatCoordinator.observeMetadata(chatId)
                        .map { membership ->
                            Event.ChatStateChanged(
                                isEncrypted = membership?.metadata?.let(e2eePolicy::shouldEncrypt) ?: false,
                                viewerState = membership?.metadata?.viewerState,
                            )
                        }
                        .distinctUntilChanged()
                }
            }
            .onEach { dispatchEvent(it) }
            .launchIn(viewModelScope)

        stateFlow
            .map { state -> (state.participant as? ChatParticipant.TipUser)?.takeIf { state.profileSettled } }
            .distinctUntilChanged()
            .flatMapLatest { person ->
                if (person == null) {
                    emptyFlow()
                } else {
                    tipPaymentDelegate.startChattingFee(person.profile).map { Event.FeeLoaded(it, person.userId) }
                }
            }
            .onEach { dispatchEvent(it) }
            .launchIn(viewModelScope)

        startChattingPayer.observeSelectedToken()
            .onEach { dispatchEvent(Event.TokenUpdated(it)) }
            .launchIn(viewModelScope)

        startChattingPayer.observeHeld()
            .onEach { dispatchEvent(Event.HeldRecipientsChanged(it)) }
            .launchIn(viewModelScope)
    }

    private fun initPinnedActionHandlers() {
        eventFlow
            .filterIsInstance<Event.PinnedActionTapped>()
            .onEach {
                val state = stateFlow.value
                when (val action = state.pinnedAction) {
                    ProfilePinnedAction.Unblock -> {
                        analytics.track(ProfileEvents.pinnedButtonTapped(PinnedButton.UNBLOCK))
                        dispatchEvent(Event.Unblock)
                    }
                    ProfilePinnedAction.OpenChat -> {
                        analytics.track(ProfileEvents.pinnedButtonTapped(PinnedButton.OPEN_CHAT))
                        state.dmChatId?.let { dispatchEvent(Event.OpenChat(it)) }
                    }
                    is ProfilePinnedAction.StartChatting -> {
                        analytics.track(ProfileEvents.pinnedButtonTapped(PinnedButton.START_CHATTING))
                        startChatting()
                    }
                    ProfilePinnedAction.OpeningChat, null -> Unit
                }
            }
            .launchIn(viewModelScope)

        // Only the existing person actions have profile menu events.
        eventFlow
            .filterIsInstance<Event.MenuActionPicked>()
            .mapNotNull { event ->
                when (event.action) {
                    ChatProfileAction.Report -> ProfileMenuAction.REPORT
                    ChatProfileAction.Block -> ProfileMenuAction.BLOCK
                    ChatProfileAction.Unblock -> ProfileMenuAction.UNBLOCK
                    ChatProfileAction.Encryption, ChatProfileAction.Silence, ChatProfileAction.Remove -> null
                }
            }
            .onEach { analytics.track(ProfileEvents.menuAction(it)) }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.Unblock>()
            .mapNotNull { (stateFlow.value.participant as? ChatParticipant.TipUser)?.userId }
            .onEach { userId ->
                blocklist.unblock(userId).onFailure {
                    BottomBarManager.showError(
                        title = resources.getString(R.string.error_title_failedToUnblock),
                        message = resources.getString(R.string.error_description_failedToUnblock),
                    )
                }
            }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.PresentDepositOptions>()
            .onEach {
                startChattingPayer.depositRoute()?.let { dispatchEvent(Event.OpenScreen(it)) }
            }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.ConfirmStartChatting>()
            .onEach { confirmStartChatting(it.offer) }
            .launchIn(viewModelScope)
    }

    private fun isShowing(recipient: ID): Boolean =
        (stateFlow.value.participant as? ChatParticipant.TipUser)?.userId == recipient

    /**
     * The gate first, then the fee sheet. The gate can wait on the network, so everything it
     * leads to is for the person who was tapped, and is dropped if the screen has moved on.
     */
    private suspend fun startChatting() {
        val recipient = (stateFlow.value.participant as? ChatParticipant.TipUser)?.userId ?: return
        val mayProceed = startChattingPayer.mayProceed(
            onAddMoney = { if (isShowing(recipient)) dispatchEvent(Event.PresentDepositOptions) },
            onDiscoverCurrencies = {
                if (isShowing(recipient)) {
                    dispatchEvent(Event.OpenScreen(AppRoute.Token.Discovery, asSheet = true))
                }
            },
        )
        if (!mayProceed) return
        dispatchEvent(Event.PaymentSheetOffered(recipient))
    }

    /**
     * Pays, then waits for the DM to appear, all off the event collector: the wait can run to
     * [MEMBERS_TIMEOUT], and a collector held that long stalls every other event, including a
     * second tap that would pay again. The person and chat are read once, up front, and every
     * result is tagged with that person, so it cannot land on whoever the screen shows next.
     *
     * The slide reaches here through the event flow, so the screen can change between the
     * gesture and this check: the sheet dismissed or sliding away, another person on the profile,
     * a new fee. Each of those changes [State.paymentOffer], and nothing suspends between this
     * check and the pay call taking [offer]'s recipient and fee.
     *
     * The payer's hold is claimed here, before anything suspends, and the pay call starts
     * undispatched, so a profile closed at any point after this still settles the hold.
     */
    private fun confirmStartChatting(offer: PaymentOffer) {
        val state = stateFlow.value
        if (state.paymentOffer != offer || state.paymentInProgress) return
        if (!state.sendProgress.isIdle || offer.recipient in state.paidRecipients) return
        if (offer.recipient in state.heldRecipients || state.dmExists) return
        val knownChatId = state.dmChatId

        val recipient = offer.recipient
        val fee = offer.fee
        if (!startChattingPayer.claim(recipient)) return
        dispatchEvent(Event.PaymentStarted(recipient))
        dispatchEvent(Event.PaymentProgress(recipient, loading = true))
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            startChattingPayer.pay(
                recipient = recipient,
                fee = fee,
                origin = state.origin,
                onAddMoney = { if (isShowing(recipient)) dispatchEvent(Event.PresentDepositOptions) },
            ).onSuccess { paidChatId ->
                dispatchEvent(Event.PaymentProgress(recipient, success = true))
                delay(SUCCESS_HOLD)
                openPaidChat(recipient, paidChatId ?: knownChatId)
            }.onFailure { cause ->
                // The transfer went out with no answer, so it may have landed. The person stays
                // paid for, so nothing here pays them again, and the sheet shows neither success
                // nor a failure that invites a second send: it stays loading until their DM shows,
                // which is where the viewer sees whether the cash arrived.
                if (cause is StartChattingPayer.PaymentUncertain) {
                    val chatId = cause.chatId ?: knownChatId
                    // The tip delegate loads the DM only after a transfer it saw complete. Ask
                    // for it here too, in case the stream doesn't bring it; a failure changes
                    // nothing, since the wait below still bounds this.
                    if (chatId != null) launch { runCatching { chatCoordinator.loadMessages(chatId) } }
                    openPaidChat(recipient, chatId)
                    return@onFailure
                }
                dispatchEvent(Event.PaymentFailed(recipient))
                dispatchEvent(Event.PaymentProgress(recipient))
                // A blocked payment has said why already.
                if (cause !is StartChattingPayer.PaymentBlocked) {
                    BottomBarManager.showError(
                        title = resources.getString(R.string.error_title_cashFailedToSend),
                        message = resources.getString(R.string.error_description_cashFailedToSend),
                    )
                }
            }
        }
    }

    /**
     * The server creates the DM from the payment, so its members arrive a moment after. The sheet
     * stays up until they do; iOS dismisses after a second instead, but here the sheet holds until
     * the chat can open. If they never arrive the sheet goes and the profile stays: the pinned
     * action flips to Open Chat when they land.
     */
    private suspend fun openPaidChat(recipient: ID, chatId: ChatId?) {
        if (chatId == null) {
            dispatchEvent(Event.PaymentFinished(recipient))
            return
        }
        val arrived = withTimeoutOrNull(MEMBERS_TIMEOUT) {
            chatCoordinator.observeMembers(chatId).first { it.isNotEmpty() }
        }
        dispatchEvent(Event.PaymentFinished(recipient))
        // Not if the screen has moved on to someone else in the meantime.
        if (arrived != null && isShowing(recipient)) dispatchEvent(Event.OpenChat(chatId))
    }

    companion object {
        private val SUCCESS_HOLD = 400.milliseconds
        private val MEMBERS_TIMEOUT = 10.seconds


        val updateStateForEvent: (Event) -> ((State) -> State) = { event ->
            when (event) {
                is Event.OnParticipantSet -> { state -> state.withParticipantSet(event) }
                is Event.ProfileLoaded -> { state ->
                    // A fetch that lands after the screen moved on is someone else's.
                    if ((state.participant as? ChatParticipant.TipUser)?.userId != event.participant.userId) {
                        state
                    } else state.copy(
                        participant = event.participant,
                        isFullProfileLoaded = true,
                        profileSettled = true,
                    )
                }
                Event.ProfileFetchFailed -> { state -> state.copy(profileSettled = true) }
                is Event.DmChatIdResolved -> { state -> state.copy(dmChatId = event.chatId) }
                is Event.DmExistsChanged -> { state -> state.copy(dmExists = event.exists) }
                is Event.BlockedChanged -> { state -> state.copy(isBlocked = event.isBlocked) }
                is Event.ChatStateChanged -> { state ->
                    state.copy(
                        viewerStateResolved = true,
                        isEncrypted = event.isEncrypted,
                        viewerState = event.viewerState,
                    )
                }
                is Event.FeeLoaded -> { state ->
                    if (state.shows(event.recipient)) state.copy(fee = event.fee) else state
                }
                is Event.TokenUpdated -> { state -> state.copy(token = event.token) }
                is Event.HeldRecipientsChanged -> { state -> state.copy(heldRecipients = event.held) }
                is Event.PaymentStarted -> { state ->
                    state.copy(
                        paidRecipients = state.paidRecipients.toMutableSet().apply { add(event.recipient) },
                        paymentInProgress = true,
                    )
                }
                // Whoever is on screen, the failed person may be paid again; only their own
                // payment's lock is released.
                is Event.PaymentFailed -> { state ->
                    state.copy(
                        paidRecipients = state.paidRecipients.toMutableSet().apply { remove(event.recipient) },
                        paymentInProgress = if (state.shows(event.recipient)) false else state.paymentInProgress,
                    )
                }
                Event.ShowPaymentSheet -> { state ->
                    if (state.paymentInProgress) state
                    else state.withSheetOpened()
                }
                is Event.PaymentSheetOffered -> { state ->
                    if (state.paymentInProgress || !state.shows(event.recipient)) state
                    else state.withSheetOpened()
                }
                // Not while a payment is out: the sheet is the only place its progress shows.
                Event.DismissPaymentSheet -> { state ->
                    if (state.paymentInProgress) state
                    else state.copy(paymentSheetVisible = false, sendProgress = LoadingSuccessState())
                }
                is Event.PaymentFinished -> { state ->
                    if (!state.shows(event.recipient)) state
                    else state.copy(
                        paymentInProgress = false,
                        paymentSheetVisible = false,
                        sendProgress = LoadingSuccessState(),
                    )
                }
                is Event.PaymentProgress -> { state ->
                    if (!state.shows(event.recipient)) state
                    else state.copy(sendProgress = LoadingSuccessState(event.loading, event.success))
                }
                is Event.BlockProcessing -> { state ->
                    val current = state.processingState
                    state.copy(
                        processingState = current.copy(
                            loading = event.loading,
                            success = event.success,
                        )
                    )
                }
                is Event.BlockUser,
                is Event.BlockConfirmed,
                is Event.BlockSuccessful,
                Event.PinnedActionTapped,
                is Event.MenuActionPicked,
                Event.Unblock,
                is Event.ConfirmStartChatting,
                Event.PresentDepositOptions,
                is Event.OpenChat,
                is Event.OpenScreen -> { state -> state }
            }
        }
    }
}

/** A sheet already up keeps its opening; one coming up is a new offer. */
private fun ChatProfileViewModel.State.withSheetOpened(): ChatProfileViewModel.State = copy(
    paymentSheetVisible = true,
    offerSerial = if (paymentSheetVisible) offerSerial else offerSerial + 1,
    sendProgress = LoadingSuccessState(),
)

private fun ChatProfileViewModel.State.shows(recipient: ID): Boolean =
    (participant as? ChatParticipant.TipUser)?.userId == recipient

/**
 * Another person resets everything that was the last one's; the same person again keeps what is
 * known, so the pinned button stays visible while the background refetch lands.
 */
private fun ChatProfileViewModel.State.withParticipantSet(
    event: ChatProfileViewModel.Event.OnParticipantSet,
): ChatProfileViewModel.State {
    val incoming = event.participant
    val sameUser = incoming is ChatParticipant.TipUser &&
        (participant as? ChatParticipant.TipUser)?.userId == incoming.userId
    if (sameUser) {
        return copy(
            // The server's profile stays rather than being swapped for the cached one.
            participant = if (isFullProfileLoaded && !event.isFullProfile) participant else incoming,
            origin = event.origin,
            isFullProfileLoaded = isFullProfileLoaded || event.isFullProfile,
            profileSettled = profileSettled || event.isFullProfile,
        )
    }
    return ChatProfileViewModel.State(
        participant = incoming,
        origin = event.origin,
        selfId = selfId,
        isFullProfileLoaded = event.isFullProfile,
        profileSettled = event.isFullProfile,
        // Not per person: the selected token, and who has been paid or is held.
        token = token,
        paidRecipients = paidRecipients,
        heldRecipients = heldRecipients,
        offerSerial = offerSerial,
    )
}

private fun <T> Flow<T>.collectLatestIn(scope: CoroutineScope, block: suspend (T) -> Unit) {
    scope.launch { collectLatest(block) }
}
