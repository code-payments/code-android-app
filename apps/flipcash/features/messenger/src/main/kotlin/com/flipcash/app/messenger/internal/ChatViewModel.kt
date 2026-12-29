package com.flipcash.app.messenger.internal

import com.flipcash.app.messenger.internal.invites.mention.DefaultMentionInviteServices
import com.flipcash.app.messenger.internal.invites.mention.MentionInviteChat
import com.flipcash.app.messenger.internal.invites.mention.MentionInviteLedger
import com.flipcash.app.messenger.internal.invites.mention.MentionInviteOffers
import com.flipcash.app.messenger.internal.swipepay.SwipePayActions
import com.getcode.view.PaymentSuccessHoldDuration
import com.getcode.view.holdPaymentSuccess
import com.flipcash.shared.chat.ui.settledUsd
import com.flipcash.shared.chat.ui.CashBubblePeople
import com.flipcash.shared.chat.ui.partFor
import com.flipcash.shared.chat.media.ChatPhoto
import com.flipcash.services.models.chat.MediaItemRendition
import com.flipcash.services.models.chat.MediaItem
import com.flipcash.services.models.chat.LinkPreview
import com.flipcash.shared.chat.ui.linkPreview
import android.content.ClipboardManager
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.TextRange
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingDataEvent
import androidx.paging.PagingDataPresenter
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.flatMap
import androidx.paging.map
import com.flipcash.app.featureflags.FeatureFlag
import com.flipcash.app.funding.bottomBarCardAction
import com.flipcash.analytics.CashLinkChoice
import com.flipcash.analytics.ChatKind
import com.flipcash.analytics.GroupAccess as AnalyticsGroupAccess
import com.flipcash.analytics.GroupGateFunding
import com.flipcash.analytics.GroupInviteMethod
import com.flipcash.analytics.GroupInviteSheetSource
import com.flipcash.analytics.GroupInviteSource
import com.flipcash.analytics.SendContext
import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.ChatEvents
import com.flipcash.analytics.events.DMSendEvents
import com.flipcash.analytics.events.GroupEvents
import com.flipcash.analytics.events.GroupSendEvents
import com.flipcash.analytics.events.TransferEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.analytics.analytics
import com.flipcash.app.analytics.analyticsId
import com.flipcash.app.analytics.gateMint
import com.flipcash.app.contacts.ContactCoordinator
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.core.contacts.DeviceContact
import com.flipcash.app.core.extensions.setText
import com.flipcash.app.core.toast.SystemToastController
import com.flipcash.app.core.tokens.brandedName
import com.flipcash.app.core.tokens.isReserve
import com.flipcash.app.core.ui.ConfirmationStyle
import com.flipcash.app.core.util.Linkify
import com.flipcash.app.messenger.internal.groupsend.GroupSendState
import com.flipcash.app.messenger.internal.screens.cash.GroupSendPerson
import com.flipcash.app.messenger.internal.payment.StartChattingPayer
import com.flipcash.app.messenger.internal.payment.refusedByServer
import com.flipcash.app.messenger.internal.link.CashCardTap
import com.flipcash.app.messenger.internal.link.ClaimReplyTargets
import com.flipcash.app.messenger.internal.link.LinkCardClassifier
import com.flipcash.app.messenger.internal.link.LinkCardMemory
import com.flipcash.app.messenger.internal.link.LinkCardResolver
import com.flipcash.app.messenger.internal.mention.activeMentionToken
import com.flipcash.app.messenger.internal.mention.insertMention
import com.flipcash.app.messenger.internal.mention.mentionable
import com.flipcash.app.persistence.sources.UserProfileDataSource
import com.flipcash.app.session.CashLinkClaims
import com.flipcash.app.session.ChatCashLinks
import com.flipcash.app.session.SettledClaim
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.features.messenger.R
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.chat.E2eePolicy
import com.flipcash.services.models.EnterLobbyError
import com.flipcash.services.models.JoinChatError
import com.flipcash.services.models.chat.SampledChatter
import com.flipcash.app.messenger.internal.screens.profile.GroupBalanceRequirements
import com.flipcash.app.messenger.internal.screens.profile.GroupProfileStanding
import com.flipcash.app.messenger.internal.screens.profile.JoinRequestCall
import com.flipcash.app.messenger.internal.screens.profile.LobbyCall
import com.flipcash.app.messenger.internal.screens.profile.knownPrivateGroupMembers
import com.flipcash.app.messenger.internal.screens.profile.postersNewestFirst
import com.flipcash.app.messenger.internal.screens.profile.privateGroupMembers
import com.flipcash.services.models.TipAction
import com.flipcash.services.models.TipOrigin
import com.flipcash.services.models.UserProfile
import com.flipcash.services.chat.WrongKeyChats
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.LobbyMember
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.DeliveryStatus
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.WidgetContent
import com.flipcash.services.models.chat.TypingState
import com.flipcash.services.models.chat.SilenceState
import com.flipcash.services.models.chat.ViewerState
import com.flipcash.services.models.chat.Pin
import com.flipcash.services.models.PinMessageError
import com.flipcash.app.messenger.internal.pins.ChatPins
import com.flipcash.app.messenger.internal.pins.WaitingPin
import com.flipcash.app.messenger.internal.pins.PinnedRow
import com.flipcash.shared.chat.ui.previewText
import com.flipcash.services.models.chat.isDmAddressable
import com.flipcash.services.models.handle
import com.flipcash.services.models.nameOrHandle
import com.flipcash.services.user.UserManager
import com.flipcash.shared.amountentry.AmountEntryDelegate
import com.flipcash.shared.amountentry.AmountEntryLabel
import com.flipcash.shared.amountentry.AmountEntryStyle
import com.flipcash.shared.chat.ActiveTypist
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.ChatDraftSnapshot
import com.flipcash.shared.chat.ChatDraftStore
import com.flipcash.shared.chat.ChatHydration
import com.flipcash.shared.chat.ChatMembership
import com.flipcash.shared.chat.ChatSyncTrigger
import com.flipcash.shared.chat.FeaturedGroupsStore
import com.flipcash.shared.chat.GroupRosters
import com.flipcash.shared.chat.HostLobbies
import com.flipcash.shared.chat.LobbyRequests
import com.flipcash.shared.chat.media.ChatMediaUploadState
import com.flipcash.shared.chat.media.ChatMediaUploads
import com.flipcash.shared.chat.media.DmPhotoBinding
import com.flipcash.shared.chat.media.stage
import com.flipcash.shared.chat.media.MediaSendProgress
import com.flipcash.shared.chat.ui.media.MAX_STAGED_PHOTOS
import com.flipcash.services.models.chat.ChatRuleRequirement
import com.flipcash.shared.chat.GroupAccess
import com.flipcash.shared.chat.SpeakerBlock
import com.flipcash.shared.chat.speakerBlock
import com.flipcash.shared.chat.MessageCapability
import com.flipcash.shared.chat.MessagePolicy
import com.flipcash.shared.chat.MemberMatch
import com.flipcash.shared.chat.MessageReactions
import com.flipcash.shared.chat.RosterSearchSource
import com.flipcash.shared.chat.UnreadBoundary
import com.flipcash.shared.chat.applying
import com.flipcash.shared.chat.canBoost
import com.flipcash.shared.chat.canReact
import com.flipcash.shared.chat.chatDraftOf
import com.flipcash.shared.chat.groupAccess
import com.flipcash.shared.chat.models.ChatListItem
import com.flipcash.shared.chat.models.paysRequestShare
import com.flipcash.shared.chat.PaymentRequests
import com.getcode.utils.base58
import com.flipcash.app.messenger.internal.request.CoordinatorDmStarting
import com.flipcash.app.messenger.internal.request.PendingDmStart
import com.flipcash.app.messenger.internal.request.RequestEvent
import com.flipcash.app.messenger.internal.request.counterpartFirstName
import com.flipcash.app.messenger.internal.request.eventsBetween
import com.flipcash.app.messenger.internal.request.requestEvents
import com.flipcash.app.messenger.internal.request.toNotices
import com.flipcash.shared.chat.models.ChatQuote
import com.flipcash.shared.chat.models.ChatQuoteSnippet
import com.flipcash.shared.chat.models.PhotoMessageContext
import com.flipcash.shared.chat.ui.media.photoBody
import com.flipcash.shared.chat.ui.media.photoContext
import com.flipcash.shared.chat.models.LinkCard
import com.flipcash.shared.chat.models.LinkCardResolution
import com.flipcash.shared.chat.models.ReceiptStatus
import com.flipcash.shared.chat.models.SenderIdentity
import com.flipcash.shared.chat.models.SeparatorConfig
import com.flipcash.shared.chat.models.splitAroundLinkCard
import com.flipcash.app.messenger.internal.link.ComposerLinkPreview
import com.flipcash.app.messenger.internal.link.ComposerLinkPreviewState
import com.flipcash.shared.chat.reactions.ReactionError
import com.flipcash.shared.chat.reactions.ReactionPill
import com.flipcash.shared.chat.reactions.ReactionStrip
import com.flipcash.shared.chat.reactions.ReactionStripComposer
import com.flipcash.shared.chat.reactions.SelfReaction
import com.flipcash.shared.chat.readOnly
import com.flipcash.shared.chat.resolveCapabilities
import com.flipcash.shared.chat.ui.UndecryptableHint
import com.flipcash.shared.chat.ui.undecryptableHint
import com.flipcash.shared.chat.ui.unsupportedContentHint
import com.flipcash.shared.chat.ui.detectedMentions
import com.flipcash.shared.chat.ui.detectUrls
import com.flipcash.shared.chat.ui.linkableText
import com.flipcash.shared.chat.withinWindows
import com.flipcash.shared.payments.ContactPaymentDelegate
import com.flipcash.shared.payments.group.GroupSendInsufficientBalance
import com.flipcash.shared.payments.group.GroupSendPaymentDelegate
import com.flipcash.shared.payments.TipPaymentDelegate
import com.flipcash.shared.payments.sendback.SendBackPaymentDelegate
import com.flipcash.services.controllers.BlocklistController
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.app.blocklist.BlocklistCoordinator
import com.flipcash.app.messenger.internal.screens.profile.trayViewerId
import java.util.concurrent.atomic.AtomicBoolean
import com.flipcash.app.messenger.internal.sendback.SendBackFlow
import com.getcode.libs.emojis.reactions.ReactionEmojiCache
import com.getcode.libs.emojis.reactions.RecentReactions
import com.getcode.libs.emojis.reactions.RecentReactionsStore
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionController
import com.getcode.opencode.exchange.Exchange
import com.flipcash.shared.chat.ChatCashBillShare
import com.flipcash.shared.chat.LiveCashArrival
import com.flipcash.shared.chat.LiveCashArrivals
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.model.accounts.AccountCluster
import java.util.UUID
import com.getcode.opencode.model.core.ID
import com.flipcash.app.core.bill.Scannable
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Limits
import com.getcode.opencode.model.financial.SendLimit
import com.getcode.opencode.model.financial.Token
import com.getcode.solana.keys.Mint
import com.getcode.ui.utils.generateComplementaryColorPalette
import com.getcode.util.resources.ResourceHelper
import com.getcode.utils.hexEncodedString
import com.getcode.utils.trace
import com.getcode.utils.TraceType
import com.getcode.view.BaseViewModel
import com.getcode.view.LoadingSuccessState
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlin.math.min
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import android.graphics.Bitmap
import android.net.Uri
import java.io.File
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

data class TypingConstraints(
    val enabled: Boolean = false,
    // False until the chat's answer is known: from its subject for a chat whose composer is
    // always open (see [ChatViewModel.State.composerAlwaysOpen]), otherwise once the typing flow
    // (does this chat have a cash message?) has answered. The bottom bar keeps its layout
    // invisible until this is true so it never renders the default full-width state and then
    // snaps to the resolved pill + input.
    val resolved: Boolean = false,
    val interval: Duration = 3.seconds,
    val timeout: Duration = 5.seconds,
)

@HiltViewModel(assistedFactory = ChatViewModel.Factory::class)
internal class ChatViewModel @AssistedInject constructor(
    /** The chat this view model opens on creation. Null opens nothing; tests open their own. */
    @Assisted private val identifier: ChatIdentifier?,
    /**
     * The message this visit opens scrolled to — a message link's landing — by its per-chat
     * sequence number. Null opens where any other visit does.
     */
    @Assisted private val openAtMessageId: Long? = null,
    /**
     * The title of the chat a message link was followed from inside the app, offered as a chip
     * back to it. Null for any other open.
     */
    @Assisted private val returnToTitle: String? = null,
    /**
     * Whether the link that opened this visit named a group (a dashed UUID id) rather than a DM.
     * See [State.linkedAsGroup].
     */
    @Assisted private val linkedAsGroup: Boolean = false,
    /**
     * The DM that exists only on this device, when this conversation draws one. It takes the place
     * of [identifier], which stays null: there is no chat id until the first send starts the chat
     * (see [State.pending]).
     */
    @Assisted private val pendingDm: AppRoute.Messaging.PendingDm? = null,
    private val chatCoordinator: ChatCoordinator,
    private val wrongKeyChats: WrongKeyChats,
    private val mediaUploads: ChatMediaUploads,
    private val e2eePolicy: E2eePolicy,
    private val contactCoordinator: ContactCoordinator,
    private val contactPaymentDelegate: ContactPaymentDelegate,
    private val tipPaymentDelegate: TipPaymentDelegate,
    private val transactionController: TransactionController,
    private val tokenCoordinator: TokenCoordinator,
    private val exchange: Exchange,
    private val verifiedFiatCalculator: VerifiedFiatCalculator,
    private val startChattingPayer: StartChattingPayer,
    private val paymentRequests: PaymentRequests,
    private val userManager: UserManager,
    private val resources: ResourceHelper,
    private val analytics: FlipcashAnalytics,
    private val clipboardManager: ClipboardManager,
    private val userFlags: UserFlagsCoordinator,
    private val linkCardClassifier: LinkCardClassifier,
    private val linkCardResolver: LinkCardResolver,
    private val cashLinkClaims: CashLinkClaims,
    private val chatCashLinks: ChatCashLinks,
    private val groupSendPayments: GroupSendPaymentDelegate,
    private val chatDraftStore: ChatDraftStore,
    private val recentReactionsStore: RecentReactionsStore,
    private val reactionEmojiCache: ReactionEmojiCache,
    private val toastController: SystemToastController,
    private val userProfileDataSource: UserProfileDataSource,
    private val blocklist: BlocklistCoordinator,
    private val blocklistController: BlocklistController,
    private val rosterSearch: RosterSearchSource,
    private val featuredGroups: FeaturedGroupsStore,
    private val lobbyRequests: LobbyRequests,
    private val hostLobbies: HostLobbies,
    private val groupRosters: GroupRosters,
    private val dispatchers: DispatcherProvider,
    private val viewer: DefaultViewerScope,
    // Last and defaulted so the transcript tests, which hold no saved previews, need not supply one.
    linkCardMemory: LinkCardMemory? = null,
    private val composerLinkPreview: ComposerLinkPreview? = null,
    // Defaulted for the same reason: only the Send Back tests supply them.
    sendBackPayments: SendBackPaymentDelegate? = null,
    chatMessagingController: ChatMessagingController? = null,
    // Defaulted likewise: only the live-cash bill reads it.
    liveCash: LiveCashArrivals? = null,
    // Defaulted likewise: only the mention invite tests supply them.
    mentionInviteServices: DefaultMentionInviteServices.Factory? = null,
    mentionInviteLedger: MentionInviteLedger = MentionInviteLedger(),
) : BaseViewModel<ChatViewModel.State, ChatViewModel.Event>(
    initialState = State(
        openingAtMessage = openAtMessageId != null,
        returnToTitle = returnToTitle,
        linkedAsGroup = linkedAsGroup,
    ).let { if (pendingDm != null) it.seededFor(pendingDm) else it },
    updateStateForEvent = updateStateForEvent,
    defaultDispatcher = dispatchers.Default,
), ViewerScope by viewer {
    /** The highest pin summary version heard of; a read follows any that passes the held list. */
    private val pinVersionHeard = MutableStateFlow<Long?>(null)


    /**
     * Whether the transcript may be drawn. Saved link previews load at app start, but a chat opened
     * straight from a notification can beat them to it, and a card drawn before its saved answer
     * arrives shows its placeholder and then grows into the answer. So the first draw waits for
     * them, for at most [PREVIEWS_WAIT], and then goes ahead with whatever has arrived. A store
     * already loaded costs nothing, which is every chat after the first.
     */
    private val _previewsReady = MutableStateFlow(linkCardMemory == null || linkCardMemory.isLoaded)
    val previewsReady: StateFlow<Boolean> = _previewsReady.asStateFlow()

    init {
        if (!_previewsReady.value && linkCardMemory != null) {
            viewModelScope.launch {
                withTimeoutOrNull(PREVIEWS_WAIT) { linkCardMemory.awaitLoaded() }
                _previewsReady.value = true
            }
        }
    }

    /**
     * A photo in the composer: its id in [ChatMediaUploads] and where it came from, for the
     * thumbnail. A camera shot staged at the shutter carries the frame taken then as [preview],
     * since [source] is not written yet.
     */
    data class StagedPhoto(val id: String, val source: Uri, val preview: Bitmap? = null)

    sealed interface ResolveState {
        data object Pending : ResolveState
        // The counterparty resolved to an on-chain address, so the send can proceed. The address
        // itself isn't held here — the payment delegates re-resolve it at send time (a cache hit),
        // keyed by the counterparty's phone number or user id.
        data object Resolved : ResolveState
        data object Failed : ResolveState
    }

    data class State(
        /**
         * Whether the key this group's invite link handed the viewer failed its checks, so the
         * transcript cannot be read. The only repair is to leave and be admitted from the lobby.
         */
        val wrongKey: Boolean = false,
        val separatorConfig: SeparatorConfig = SeparatorConfig.Continuous(),
        val chatId: ChatId? = null,
        val subject: ChatSubject? = null,
        /**
         * Set when this conversation draws a DM that exists only on this device: [chatId] stays
         * null and everything that needs a chat waits for the first send to start one.
         */
        val pending: PendingDmState? = null,
        /** [ViewerScope]'s slice: viewer state and the clock a timed silence is read against. */
        val viewer: ViewerSlice = ViewerSlice(),
        /** The chat's pins, read on open and again whenever the stored summary moves past them. */
        val pins: ChatPins = ChatPins(),
        /** Which visible pin the bar shows, newest first. A tap jumps to it and steps to the next older. */
        val pinBarIndex: Int = 0,
        /** The message the server refused at the pin cap; the pinned list quotes it while it waits for a slot. */
        val waitingPin: WaitingPin? = null,
        // The kind of DM this conversation is, resolved from the fast local contact lookup ahead of
        // the participant's server profile (which resolves over the network for tip DMs). Starts
        // UNKNOWN and settles to CONTACT_DM / TIP_DM as soon as the chat opens; a group or tip DM in
        // the feed has it from the first state. The send button and bottom bar read it to render
        // the correct (condensed vs expanded) presentation immediately instead of flashing the
        // expanded white pill while a tip profile loads.
        val chatType: ChatType = ChatType.UNKNOWN,
        /**
         * The kind of the chat's row in the in-memory feed when it opened, or null with no row. A
         * chat without one, as one opened from a notification before the feed loads, can stay
         * [ChatType.UNKNOWN] until Room or the network says what it is. A contact DM's row says it
         * is a DM while [chatType] waits on the contact lookup.
         */
        val feedType: ChatType? = null,
        /** Whether [E2eePolicy] says this chat's messages are end-to-end encrypted. */
        val isEncrypted: Boolean = false,
        val chatInputState: TextFieldState = TextFieldState(),
        val typists: Set<ActiveTypist> = emptySet(),
        /** What the typing indicator draws ahead of its dots. See [typingAvatars]. */
        val typingAvatars: List<TypingAvatar> = emptyList(),
        val resolveState: ResolveState = ResolveState.Pending,
        val sendProgress: LoadingSuccessState = LoadingSuccessState(),
        /**
         * A send from a private group to its members, from the amount sheet's Next to the swipe.
         * Null for every other send, a public group's cash link included.
         */
        val groupSend: GroupSendState? = null,
        val isSelfTyping: Boolean = false,
        /** What the typing flow last reported. Read [typingConstraints], which also answers from the subject. */
        val reportedTyping: TypingConstraints = TypingConstraints(),
        val token: Token? = null,
        val limits: Limits? = null,
        val isAnonymous: Boolean = false,
        val cashSymbol: String = "$",
        // Transient "focus the message input" request. Set by OnStartMessageInput (dispatched when
        // returning from amount entry after a send, and on a post-tip chat open) and cleared by
        // OnMessageInputConsumed once the bottom bar has focused the field and shown the keyboard.
        // Kept as state (not a one-shot event) because eventFlow is replay-0: a request raised at
        // open would be missed by the bottom bar before it subscribes, whereas state is durable
        // until the input is actually composed and can consume it.
        val messageInputRequested: Boolean = false,
        /**
         * The message the selection bar is acting on, or `null` when the ordinary title bar is up.
         *
         * One message at a time: every capability the transcript resolves — copy, edit, delete —
         * applies to a single message, so a multi-selection would only ever be a bar with most of
         * its actions disabled.
         */
        val selection: ChatListItem.ContentBubble? = null,
        /**
         * Whether [selection] was made by a double tap, which presents only the quick reaction strip:
         * the lift and backdrop without the selection bar. Only meaningful while [selection] is set.
         */
        val reactionStripOnly: Boolean = false,
        /** The message the composer is editing, or `null` when it is composing a new one. */
        val editing: EditingMessage? = null,
        /**
         * The message the composer is citing, or `null` when it is composing an ordinary message.
         *
         * Mutually exclusive with [editing]: an edit takes the composer over with the message's own
         * body, so citing another message from inside one would send a reply that overwrites a
         * third. Unlike [EditingMessage] this stashes no draft — the draft is the reply.
         *
         * Cleared by the send handler rather than by the reducer: dispatchEvent reduces before it
         * emits, so a reducer that cleared it would empty it before the handler could read it.
         */
        val replyingTo: ChatQuote? = null,
        /** Photos staged in the composer, in the order they were added. Hidden, not dropped, while editing. */
        val stagedPhotos: List<StagedPhoto> = emptyList(),
        /** The draft link's preview card, or null when the draft has no previewable link. */
        val composerLink: ComposerLinkPreviewState? = null,
        /** Where each staged photo's upload is; a chip with no entry yet is still being picked up. */
        val uploadStates: Map<String, ChatMediaUploadState> = emptyMap(),
        /**
         * Members matching the `@` word at the composer's cursor, for the mention picker. Empty
         * whenever the picker is closed: outside a group, with no `@` word at the cursor, or when
         * nothing matched. Only members with a username, since the username is what a pick inserts.
         *
         * Independent of [replyingTo] and [editing]: opening or cancelling a reply leaves it alone.
         */
        val mentionSuggestions: List<MemberMatch> = emptyList(),
        /**
         * A message the transcript has been asked to scroll to, held until the list consumes it.
         *
         * State rather than a one-shot event, for the reason [messageInputRequested] is: eventFlow
         * is replay-0, so a request raised while the list is recomposing would be dropped.
         */
        val jumpTarget: Long? = null,
        /**
         * How far back [jumpTarget] sits from the newest message, which bounds the walk that loads
         * it. Set alongside [jumpTarget] and cleared with it.
         */
        val jumpBudget: Int? = null,
        /**
         * The messages the reader tapped a quote in, newest tap last: the jump-to-bottom button
         * returns to each in turn before it goes to the bottom. Empty when the chat opens and never
         * stored; see ReplyReturnStack.kt for its rules.
         */
        val returnStack: List<Long> = emptyList(),
        /**
         * Bumped when a tap on the jump-to-bottom button found none of [returnStack]'s messages left
         * in the chat, so the list goes to the bottom on that same tap. Counted, as a jump's flash is,
         * so a second such tap is not lost to an unchanged value.
         */
        val newestRequests: Int = 0,
        /**
         * True while a visit opened at a message has not yet landed on it, or found it cannot. The
         * list holds its unread-divider positioning until this clears, so the two don't both walk
         * the transcript on open; a message that can't be reached falls back to that positioning.
         */
        val openingAtMessage: Boolean = false,
        /**
         * The chat this visit can go back to, shown as a chip under the bar: set when a message
         * link was followed here from another chat. It stays for the life of the screen: the chip
         * goes only by being tapped or by leaving the chat.
         */
        val returnToTitle: String? = null,
        /**
         * Whether a message link opened this visit with a group's id. The open can mark the chat a
         * tip DM before the group resolves, and a landing that believed it would page a withheld
         * group's history, so [messageLinkLanding] waits on the group for such a link.
         */
        val linkedAsGroup: Boolean = false,
        /**
         * The linked message, drawn alone over the blurred transcript when a message link lands in
         * a group that withholds its transcript from the viewer (flow 6). See [gatedLandingBubble].
         * Null for any other visit, and cleared once the viewer can read the transcript itself.
         */
        val gatedLanding: ChatListItem.ContentBubble? = null,
        /**
         * Where the "N Unread Messages" divider sits, read once per visit from the viewer's stored
         * READ pointer. Never re-read: the list advances that pointer as the reader scrolls, and a
         * boundary that followed it would slide the divider away from what was new at open.
         */
        val unreadBoundary: UnreadBoundary = UnreadBoundary.Resolving,
        /** How many stored messages sit past the boundary, which bounds the walk that opens at it. */
        val unreadWalkBudget: Int = 0,
        /**
         * Whether the jump-to-bottom badge is still holding the number the chat opened with (see
         * [unreadBadgeCount]). Starts true; released by the first drag or fling the viewer makes
         * on the transcript after it has settled ([Event.UserScrolledTranscript]), or by their own
         * message being confirmed ([Event.OwnMessageSent]). Programmatic scrolls never release it.
         */
        val unreadBadgeFrozen: Boolean = true,
        /**
         * The divider's count as it stood at open, kept apart from [unreadBoundary] so the badge
         * holds it when the boundary is later cleared (sending under [UnreadDividerLifetime.UntilSend]).
         */
        val unreadBadgeOpenCount: Int = 0,
        /**
         * The [arrivalCutoff] recorded once the opening load has landed: the later of the read
         * pointer and the newest inbound id stored, or [NO_INBOUND_AT_OPEN]; null until then, while
         * nothing counts as an arrival. Inbound messages past it are the arrivals the frozen badge
         * adds to the divider's count.
         */
        val newestInboundIdAtOpen: Long? = null,
        /**
         * True while the delete confirmation is up.
         *
         * The sheet is modal, so nothing behind it should still read as the focus: the selected
         * message falls back behind the backdrop with the rest of the transcript until the sheet
         * closes, rather than sitting sharp and half-clipped at the sheet's own edge.
         */
        val confirmingDelete: Boolean = false,
        /**
         * The edit and delete windows the server publishes through `UserFlags`.
         *
         * Held in state rather than read straight off the coordinator because the reducer needs
         * it: a selection has to be narrowed to what is still open at the moment it is made, and
         * the reducer is where the selection is set.
         */
        val messagePolicy: MessagePolicy = MessagePolicy.Default,
        /**
         * The token a group's balance requirement names, and how to write it — "Jeffy", not its mint
         * and not its ticker. Null until the token cache has it, and null for any chat without such
         * a rule.
         */
        val ruleCurrency: RuleCurrency? = null,
        /**
         * What this viewer may do here. Null for anything that is not a group — a DM has no gate,
         * and rendering one from a default would blur every contact conversation in the app.
         */
        val groupAccess: GroupAccess? = null,
        /**
         * The speaker requirement standing between this viewer and speaking, or null when there is
         * none. Null for a DM, which has no rules, and until the balance and staff flag arrive, so
         * a group does not flash Reply away.
         */
        val speakerBlock: ChatRuleRequirement? = null,
        /**
         * Whether an unmet speaker rule also takes reactions away. False for `creator` alone, which
         * withholds posting (composer, Reply) and nothing else. See [SpeakerBlock].
         */
        val speakerBlocksReactions: Boolean = false,
        /**
         * Whether [speakerBlock] has been resolved at least once. Until it has, a null block means
         * "not known yet", not "nothing in the way", which is what [cashCardTap] needs to tell apart.
         */
        val speakerBlockResolved: Boolean = false,
        /**
         * Whether the speaker check went unanswered for [SPEAKER_CHECK_WAIT], so the composer is no
         * longer held for it. See [composerRevealed].
         */
        val speakerCheckTimedOut: Boolean = false,
        /**
         * The gate's Join button, same shape as [sendProgress]. Membership arrives from the roster
         * rather than from the join's own reply, so without this the button would sit unchanged for
         * the whole round trip and read as dead — which is what it looked like before it had one.
         */
        val joinProgress: LoadingSuccessState = LoadingSuccessState(),
        /** A leave is out, so the profile's Leave Chat shows a spinner and cannot be tapped again. */
        val leaving: Boolean = false,
        /**
         * A leave confirmed from a private group's Group Info, from the confirmation until the flow
         * closes. The membership is cleared locally before the call, so this is what keeps the
         * joined page up (and the outsider redirect off) until the answer is in.
         */
        val privateLeave: PrivateLeave? = null,
        /**
         * When this account asked to join this private group, while the request is waiting on the
         * host. Null when there is no request, or none this device knows of.
         */
        val lobbyRequestedAt: Instant? = null,
        /**
         * The lobby call that is out, so only its own button spins. Kept apart because the
         * Requested bar appears before a request settles, and a Cancel button first drawn as a
         * spinner keeps the spinner's size.
         */
        val lobbyCall: LobbyCall? = null,
        /** A private group's host, by name, for "once <host> approves"; null until known. */
        val hostName: String? = null,
        /** The viewer created this private group, so its lobby is theirs to answer. */
        val isLobbyHost: Boolean = false,
        /** Who is waiting to join, newest first. Empty unless [isLobbyHost]. */
        val joinRequests: List<LobbyMember> = emptyList(),
        /** A private group's full roster, creator first, for its Members grid and list. */
        val members: List<ChatMember> = emptyList(),
        /**
         * A private group's creator, the viewer and its posters, from this device: the Members
         * grid's stand-in while the server won't list [members].
         */
        val knownMembers: List<ChatMember> = emptyList(),
        /** Approve or Deny calls out, by the requester's user id, so only that row waits. */
        val joinRequestCalls: Map<ID, JoinRequestCall> = emptyMap(),
        /**
         * The server has no record of the opened chat. Held rather than sent as an event because
         * the answer can arrive before the flow is collecting. Only a group link acts on it.
         */
        val chatNotFound: Boolean = false,
        /**
         * What the group's profile pins and states about the viewer's balance, decided with the
         * live balance and rates. Null until they arrive, and for anything that is not a group.
         */
        val profileStanding: GroupProfileStanding? = null,
        /**
         * The name of each token a balance rule on the profile names, by the mint's bytes: the join
         * and chat rows can name different ones, so the single [ruleCurrency] is not enough. A mint
         * the cache has not resolved is absent.
         */
        val ruleTokens: Map<List<Byte>, RuleCurrency> = emptyMap(),
        /**
         * Who has been chatting in a public group, as of the last time its profile opened. Empty for
         * a private group and when the sample could not be had.
         */
        val chatters: List<SampledChatter> = emptyList(),
        /**
         * The quick strip's entries for [selection], recomposed whenever the selected message
         * changes — empty while nothing is selected, while the selected message can't be reacted
         * to, or before the catalog/recents have loaded for the first selection of this session.
         */
        val quickReactionStrip: List<ReactionStrip.Entry> = emptyList(),
        /**
         * What [quickReactionStrip] is built from besides the message's own reactions, or null
         * before the first load. Held here so the selection reducer can build the strip in the same
         * update that lifts the bubble.
         */
        val quickReactionInputs: QuickReactionInputs? = null,
    ) {
        /**
         * The DM counterparty, or `null` for a group.
         *
         * Kept as a derived property so the paths that predate [ChatSubject] — the quote accent,
         * the tip recipient flow and the payment branches — keep reading what they always read.
         * None of them is reachable from a group, which is exactly what a `null` says here.
         */
        val participant: ChatParticipant?
            get() = subject?.asParticipant()

        /** See [ViewerSlice.viewerState]. */
        val viewerState: ViewerState?
            get() = viewer.viewerState

        /** See [ViewerSlice.canPin]. */
        val canPin: Boolean
            get() = viewer.canPin

        /**
         * Cash sent here pays members rather than posting a cash link. Private groups only: they
         * are where the client holds the whole roster.
         */
        val sendsToMembers: Boolean
            get() = chatType == ChatType.GROUP && (subject as? ChatSubject.Group)?.isPrivate == true

        /**
         * "$" offers Request and Send in this chat: a tip DM (type `DM`) that exists and encrypts.
         * Its Send row keeps the tip flow. A contact DM is end of life and keeps going straight to
         * send, as does anything that can't carry the encrypted request widget. Sibling of
         * [sendsToMembers], which is group-only.
         */
        val offersDmRequest: Boolean
            get() = chatType == ChatType.TIP_DM && chatId != null && isEncrypted

        /** Who Select People lists: the roster, or what this device knows of it, less the viewer. */
        val groupSendCandidates: List<ChatMember>
            get() = groupSend?.candidates(members.ifEmpty { knownMembers }).orEmpty()

        // Opening the participant's profile (the entry point to blocking) is the tip arm's answer
        // alone. Asking the subject rather than comparing chat types means a new arm has to say.
        val canViewProfile: Boolean
            get() = subject?.canViewProfile == true

        /** What the selection bar may offer, straight from what the transcript already resolved. */
        val selectionCapabilities: Set<MessageCapability>
            get() = selection?.capabilities.orEmpty()

        /**
         * Whether this conversation is being read from outside the group: a group the viewer has
         * not joined, or one whose membership is not known yet.
         */
        val isOutsideGroup: Boolean
            get() = subject is ChatSubject.Group && subject.isMember != true

        /**
         * Whether the server will hand this viewer the group's transcript in full without their
         * joining it.
         *
         * The contract's line (`messaging.v1.ViewMode`): a non-member who satisfies a group's
         * listener rules may read it in full, and a non-member of a group with no listener rules may
         * not read it at all. So [GroupAccess.Eligible] alone is not enough — it is also the answer
         * for a group with no rules, where there is nothing to read.
         *
         * Every unknown answers no. A null [groupAccess] is the balance or the staff flag not having
         * arrived, [GroupAccess.Undetermined] is a balance rule waiting on an exchange rate, and a
         * null membership is a group hydrated by id that GetChat could not place the viewer in;
         * reading any of them as eligible would show a transcript the viewer may not be owed.
         */
        val readsFromOutside: Boolean
            get() = subject is ChatSubject.Group &&
                subject.isMember == false &&
                groupAccess == GroupAccess.Eligible &&
                subject.rules?.listener.orEmpty().isNotEmpty()

        /**
         * Whether the transcript is blurred, and the placeholder stands in for it when empty.
         *
         * Read off the subject first, not off [groupAccess] alone, because this one has to be right
         * on the frame the group first renders. [groupAccess] arrives through the balance and staff
         * flows, so it is null for as long as those take — and a withheld transcript that starts
         * unblurred and then blurs has already shown what it was withholding. So the blur goes on
         * with the subject and only comes off once the access says [GroupAccess.Eligible]: an
         * eligible viewer watches it fade, which is the direction that leaks nothing.
         *
         * [GroupAccess.Blocked] keeps it on, and a balance that drops while the chat is open turns
         * [GroupAccess.Eligible] into [GroupAccess.Blocked] and puts it back.
         *
         * Not held by a succeeded join. The only viewer who can join is an eligible one, who is
         * already reading the transcript sharp, and a group with no listener rules unblurring as the
         * roster confirms the join is the same sharp-transcript-over-gate state an eligible viewer
         * sits in.
         *
         * Mirrors iOS `ConversationGatePresentation.obscuresTranscript`.
         */
        val obscuresTranscript: Boolean
            get() = isOutsideGroup && !readsFromOutside

        /**
         * What a message link's landing may do here, or null while that is not known yet.
         *
         * A link carries a chat id before the open has said what the chat is or where the viewer
         * stands in it, and paging toward the message in that window would fetch a withheld
         * group's transcript, the one [obscuresTranscript] is there to keep off the device. So a
         * group waits on its membership and, for a non-member, on [groupAccess] settling, and
         * reads as [MessageLinkLanding.Readable] only where the transcript would be fetched anyway.
         */
        val messageLinkLanding: MessageLinkLanding?
            get() = when {
                chatNotFound -> MessageLinkLanding.Withheld
                // A null membership is a group hydrated by id, which the device holds no row for;
                // like the gate, read it as outside (see ChatMembership.isMember).
                subject is ChatSubject.Group -> when (subject.isMember) {
                    true -> MessageLinkLanding.Readable
                    null, false -> when (groupAccess) {
                        null, GroupAccess.Undetermined -> null
                        else -> if (readsFromOutside) MessageLinkLanding.Readable
                        else MessageLinkLanding.Withheld
                    }
                }
                // The open can call a group a tip DM before the group resolves, so a link that
                // named a group never reads as one.
                linkedAsGroup -> null
                chatType == ChatType.TIP_DM || chatType == ChatType.CONTACT_DM ->
                    MessageLinkLanding.Readable
                else -> null
            }

        /**
         * The host's Join Requests anchor under the title bar (node 11354:70): only while someone is
         * waiting, and not while a message action has taken the bar over.
         */
        val showsJoinRequestsAnchor: Boolean
            get() = isLobbyHost && joinRequests.isNotEmpty() && selection == null && editing == null

        /**
         * Whether the composer is open whatever the transcript holds. A group's own rules say who
         * may post, and [GroupAccess] has already applied them: one that reaches the composer at
         * all is [GroupAccess.Membered], and one that has not shows the gate bar instead. A tip DM
         * only exists once it has been paid. A contact DM waits for a payment to be exchanged.
         */
        val composerAlwaysOpen: Boolean
            get() = subject is ChatSubject.Group || chatType == ChatType.TIP_DM

        /**
         * Whether the composer is open, and whether that is known yet. For a chat whose composer is
         * [always open][composerAlwaysOpen] the answer is known with the subject, which a group in
         * the feed has before its first frame. The typing flow reports the same answer about half
         * a second later on a device; read from it, the bar changed form under rows already drawn
         * from disk and moved every one of them.
         */
        val typingConstraints: TypingConstraints
            get() = if (composerAlwaysOpen) {
                reportedTyping.copy(enabled = true, resolved = true)
            } else {
                reportedTyping
            }

        /**
         * Whether the composer is drawn, not only measured. It waits for [typingConstraints] and for
         * the chat kind, so a contact or tip DM reveals in its final form, and for as long as
         * [composerHeldForSpeakerCheck].
         */
        val composerRevealed: Boolean
            get() = typingConstraints.resolved && chatType != ChatType.UNKNOWN && !composerHeldForSpeakerCheck

        /**
         * Whether a group with speaker or listener requirements is still waiting on its speaker
         * check. Until [speakerBlockResolved], a null [speakerBlock] means not checked yet, and a
         * member the rules keep from speaking would see the composer before the gate took its place.
         * The wait is bounded: after [SPEAKER_CHECK_WAIT] without an answer, [speakerCheckTimedOut]
         * lets the composer show, and a block that lands later still swaps the gate in. Rules with
         * no requirement block no one, so they hold nothing.
         */
        val composerHeldForSpeakerCheck: Boolean
            get() = (subject as? ChatSubject.Group)?.rules
                ?.let { it.listener.isNotEmpty() || it.speaker.isNotEmpty() } == true &&
                !speakerBlockResolved && !speakerCheckTimedOut

        /** See [ViewerSlice.silence]. */
        val silence: SilenceState?
            get() = viewer.silence

        /** Whether the chat's speaker rules and any silence let this viewer speak. See [speakerBlock]. */
        val canSpeak: Boolean
            get() = speakerBlock == null && silence == null

        /**
         * Whether a member who may not speak sees the read-only panel in place of the composer.
         * Distinct from [replacesComposer], which is about the viewer being outside the group: a
         * viewer outside has the Join gate, and speaking is a question asked only of a member.
         *
         * Mirrors iOS `ConversationGatePresentation.readOnly`.
         */
        val isReadOnlySpeaker: Boolean
            get() = subject != null && !isOutsideGroup && !replacesComposer &&
                (speakerBlock != null || silence != null)

        /**
         * Whether the gate stands where the composer does. Every viewer outside the group, eligible
         * or not: reading a group from outside is not posting in it.
         *
         * A succeeded join keeps it true through the button's checkmark, so the roster — which can
         * confirm membership on the next frame — cannot cut the confirmation short by swapping the
         * composer in under it.
         *
         * Mirrors iOS `ConversationGatePresentation.replacesComposer`.
         */
        val replacesComposer: Boolean
            get() = joinProgress.success || isOutsideGroup

        /**
         * Whether the join gate draws its panel where the composer was. False while the gate is
         * [GroupAccess.Undetermined]: a panel would offer a Join the rate may yet take back, and
         * the composer is still withheld by [replacesComposer], so the bar is simply empty until
         * the rate settles it. A join already under way keeps its panel so its progress stays
         * visible.
         *
         * Mirrors iOS `ConversationBottomBar`, which draws nothing for `.undetermined`.
         */
        val showsGatePanel: Boolean
            get() = replacesComposer &&
                !(groupAccess == GroupAccess.Undetermined && joinProgress.isIdle)

        /** The staged photos the composer shows: none while editing, which is text only. */
        val composerPhotos: List<StagedPhoto>
            get() = if (editing != null) emptyList() else stagedPhotos

        /**
         * Whether the composer takes photos: the chat is known (or a pending DM still open for its
         * first send, which keeps them local) and no edit is in progress.
         */
        val acceptsMedia: Boolean
            get() = (chatId != null || pending?.takesFirstContent == true) && editing == null

        /**
         * A photo whose upload failed for good (one a retry can't fix) blocks sending until it is
         * removed. A retryable failure, such as being offline, is sent anyway: the send uploads it
         * again and the bubble shows the result.
         */
        val hasFailedPhoto: Boolean
            get() = composerPhotos.any { (uploadStates[it.id] as? ChatMediaUploadState.Failed)?.retryable == false }

        /** Whether the send control does anything: text or a photo to send, and no failed photo. */
        fun canSendComposer(hasText: Boolean): Boolean =
            (hasText || composerPhotos.isNotEmpty()) && !hasFailedPhoto && pending?.locked != true

        /**
         * What a tap on a cash card in this transcript does.
         *
         * Only a member collects. An eligible non-member reads the transcript sharp and so can see
         * and tap a card, but the cash was sent to the group, so the card tells them to join
         * instead. A blurred transcript has nothing to tap; it falls on the same side because it is
         * also outside the group.
         *
         * A member collects only if the rules let them chat. The test is [speakerBlocksReactions]
         * rather than [canSpeak]: it is true for an unmet balance, staff or `never` rule and any
         * unmet listener rule, and false for `creator` alone, so members of a broadcast group can
         * still collect what its creator posts. It is also false for a speaker rule this client
         * does not understand, which collects: unknown rules fail open here as they do elsewhere.
         *
         * A group whose block has not resolved yet refuses, unlike the composer, which shows until
         * it does: a claim cannot be taken back once the rules arrive and say no. A DM is not held
         * for it, since most carry no rules and none is a place cash is gated.
         *
         * The claim is only answered with a thank-you when the viewer can post, because the
         * thank-you is a message they post. A deactivated DM has no composer and a creator-only
         * group refuses its members' messages, so a reply from either would be refused.
         *
         * Mirrors iOS, which refuses at `.join` and when `ConversationGate.allowsReactions` is false
         * or the rules have not loaded, and records the tap for a reply only at `.open`.
         */
        val cashCardTap: CashCardTap
            get() = when {
                isOutsideGroup -> CashCardTap.JoinToCollect
                speakerBlocksReactions -> CashCardTap.ChatToCollect
                subject is ChatSubject.Group && !speakerBlockResolved -> CashCardTap.ChatToCollect
                else -> CashCardTap.Collect(thanks = !isAnonymous && !replacesComposer && canSpeak)
            }

        /**
         * The link that invites someone into this group, or `null` for a DM. Built from the chat's
         * id — there is no invite RPC, and [Linkify] is the one place that decides the link's shape.
         * Offered to anyone looking at the group, member or not: the link is the chat's id and gives
         * a recipient nothing the chat's own page would not.
         */
        val shareableGroupInviteUrl: String?
            get() = (subject as? ChatSubject.Group)?.let { Linkify.groupChatInvite(it.chatId) }
    }

    /**
     * An edit in progress.
     *
     * [stashedDraft] is whatever the composer held when the edit began; leaving edit mode — by
     * confirming, cancelling, or backing out — puts it back, so starting an edit never costs the
     * user a half-written message.
     */
    data class EditingMessage(
        val messageId: Long,
        val originalText: String,
        val stashedDraft: String,
    )

    sealed interface Event {
        /** [feedType]: the kind of the chat's row in the in-memory feed when it opened, null with no row. */
        data class OnChatOpened(val identifier: ChatIdentifier, val feedType: ChatType? = null) : Event
        data class OnContactFound(val contact: DeviceContact): Event
        data class OnTipUserResolved(val userId: ID, val profile: UserProfile): Event
        data object OnTipDmDetected : Event

        /** The chat this screen is showing turned out to be a group, with this metadata. */
        data class OnGroupResolved(val membership: ChatMembership) : Event

        /** The wrong-key mark for this chat changed (see `WrongKeyChats`). */
        data class OnWrongKey(val wrongKey: Boolean) : Event

        /** The token cache learned the currency behind the group's balance requirement. */
        data class OnRuleCurrencyResolved(val currency: RuleCurrency?) : Event

        /** The gate re-decided, because membership, the rules, or the balance moved. */
        data class OnGroupAccessResolved(val access: GroupAccess) : Event
        data class OnSpeakerBlockResolved(val block: SpeakerBlock?) : Event

        /** The speaker check went unanswered for [SPEAKER_CHECK_WAIT]; the composer stops waiting. */
        data object OnSpeakerCheckTimedOut : Event

        /** The gate's "Join Chat" button. */
        data object JoinChat : Event

        /**
         * The Join button's own state. Success is dispatched for the length of the checkmark and
         * then cleared, which is what releases the gate to the composer.
         */
        data class JoinStateUpdated(
            val loading: Boolean = false,
            val success: Boolean = false,
        ) : Event

        /** The invite sheet's "Copy Invite Link" row. */
        data object CopyInviteLink : Event

        /** The invite sheet was presented, from the transcript's CTA or the group profile. */
        data class InviteSheetOpened(val source: GroupInviteSheetSource) : Event

        /** The invite sheet's "Send Invite Link" row, which hands the link to the share sheet. */
        data object InviteLinkShared : Event

        /** The gate's buy or add-cash button. The navigation is the screen's; this is the record. */
        data class GateFundingTapped(val method: GroupGateFunding) : Event

        /** The group's profile was pushed from the transcript. */
        data object GroupInfoOpened : Event

        /** A group invite card in the transcript was tapped through to another group. */
        data object InviteCardFollowed : Event

        /** The group profile's "Leave Chat" row, which puts the confirmation up. */
        data object LeaveChat : Event

        /** The user confirmed the leave. */
        data object LeaveConfirmed : Event

        /** The leave went through, so whatever is showing the group's profile should close. */
        data object LeftChat : Event

        /** A private group's Group Info "Leave Group" row, which puts its own confirmation up. */
        data object LeavePrivateGroup : Event

        /** The user confirmed the leave from a private group's Group Info. */
        data object PrivateLeaveConfirmed : Event

        /**
         * That leave was answered: [succeeded] sends the screen to the chat list, a failure puts
         * the joined page back.
         */
        data class PrivateLeaveResolved(val succeeded: Boolean) : Event

        /** The server has no record of the opened chat. Only a group link treats this as an error. */
        data object ChatNotFound : Event

        /** The leave did not go through; the profile stays up and the button comes back. */
        data object LeaveFailed : Event

        /** The group's profile came on screen: sample its chatters and fill in a missing cover. */
        data object GroupProfileOpened : Event

        /** A private group's Request to Join: EnterLobby. */
        data object RequestToJoin : Event

        /** A private group's Cancel Request: LeaveLobby. */
        data object CancelJoinRequest : Event

        /** A lobby call went out ([busy]) or came back. */
        data class LobbyCallChanged(val call: LobbyCall?) : Event

        /** This chat's waiting request, from [LobbyRequests]; null when there is none. */
        data class OnLobbyRequestResolved(val requestedAt: Instant?) : Event

        data class OnHostNameResolved(val name: String?) : Event

        /** The viewer's host standing and this group's lobby, from [HostLobbies]. */
        data class OnJoinRequestsResolved(val isHost: Boolean, val members: List<LobbyMember>) : Event

        /** Join Requests came on screen: refetch, since LobbyUpdate is best-effort. */
        data object JoinRequestsOpened : Event
        data class ApproveJoinRequest(val member: LobbyMember) : Event
        data class DenyJoinRequest(val member: LobbyMember) : Event
        data class JoinRequestCallChanged(val userId: ID, val call: JoinRequestCall?) : Event
        data class OnChattersLoaded(val chatters: List<SampledChatter>) : Event

        /** A private group's roster from [GroupRosters], already in display order. */
        data class OnMembersResolved(val members: List<ChatMember>) : Event

        /** A private group's members as this device knows them, for the grid until the roster loads. */
        data class OnKnownMembersResolved(val members: List<ChatMember>) : Event

        /** The Members list came on screen: refetch, since a roster read can lag the stream. */
        data object MembersOpened : Event
        data class OnProfileStandingResolved(val standing: GroupProfileStanding?) : Event
        data class OnRuleTokensResolved(val tokens: Map<List<Byte>, RuleCurrency>) : Event

        /** A read of the chat's pins came back, made at summary [version]. */
        data class PinsRead(val pins: List<Pin>, val version: Long) : Event

        /** The transcript's stored copies of the pinned messages, keyed by message id. */
        data class PinnedCopiesStored(val messages: Map<Long, ChatMessage>) : Event

        /** The stored pin summary moved; its count says whether there is anything to wait for. */
        data class PinSummaryChanged(val count: Int) : Event

        /** Pin [messageId]; [quote] names it in the full-list header if the chat is at its cap. */
        data class PinMessage(val messageId: Long, val quote: String?) : Event
        /** Unpin [messageId]; once it succeeds, [pinAfter] takes the freed slot (the list opened full). */
        data class UnpinMessage(val messageId: Long, val pinAfter: Long? = null) : Event

        /** The server refused a pin with `TOO_MANY_PINS`: the screen opens the list to make room for it. */
        data class PinCapReached(val waiting: WaitingPin) : Event

        /** The pin bar was tapped: jump to the pin it shows and step to the next older one. */
        data object PinBarTapped : Event

        data class OnEncryptionResolved(val isEncrypted: Boolean) : Event

        data class OnCurrencySymbolUpdated(val symbol: String): Event
        data class ChatFound(val chatId: ChatId) : Event
        data object OnSendCash: Event
        data object ShowMoneyMenu : Event
        data object OnMoneyMenuSend : Event
        data object OnStartMessageInput: Event
        data object OnStopMessageInput: Event
        /**
         * The pending DM's first send moved: [phase] is where its `StartChat` is, and
         * [startedChatId] the chat once it exists. See [State.pending].
         */
        data class PendingDmChanged(
            val phase: PendingDmStart.State,
            val startedChatId: ChatId? = null,
        ): Event
        data object OnMessageInputConsumed: Event
        data class TypistsUpdated(val typists: Set<ActiveTypist>) : Event
        data class TypingAvatarsUpdated(val avatars: List<TypingAvatar>) : Event
        data object ResolveCompleted : Event
        data object ResolveFailed : Event

        data object SendMessage : Event

        /** Stages [uris] as photos, up to [MAX_STAGED_PHOTOS] in all. [captured] ones are camera files to delete once safe. */
        data class StagePhotos(val uris: List<Uri>, val captured: Boolean = false) : Event
        data class PhotoStaged(val photo: StagedPhoto) : Event

        /**
         * The shutter was pressed: stage the shot now, as [preview], so its chip is there for the
         * camera to land on; reading [uri] waits for [CaptureFinished].
         */
        data class CaptureStarted(val uri: Uri, val preview: Bitmap?) : Event

        /** The shot for [uri] was written, or, when not [saved], failed and leaves the composer. */
        data class CaptureFinished(val uri: Uri, val saved: Boolean) : Event
        data class RemovePhoto(val id: String) : Event
        data class ComposerLinkChanged(val link: ComposerLinkPreviewState?) : Event

        /** The × on the draft link's preview card. */
        data object RemoveLinkPreview : Event
        data class RetryPhoto(val id: String) : Event
        data class UploadStatesChanged(val states: Map<String, ChatMediaUploadState>) : Event

        /** The staged photos went into a send; they leave the composer without being removed. */
        data class PhotosSent(val ids: Set<String>) : Event

        /** A send of [photos] did not go; they return to the composer. */
        data class PhotosRestored(val photos: List<StagedPhoto>) : Event
        data class RetryMessage(val pendingId: String?, val content: MessageContent) : Event

        /** @param toMembers whether this is a group send, which opens [ChatStep.GroupSendAmountEntry]. */
        data class NavigateToAmountEntry(val toMembers: Boolean) : Event
        /** Request Money history, for a private group. */
        data object NavigateToRequestMoney : Event

        /** Pay Another Way on a DM request: the draft goes in this chat's composer if it is empty. */
        data class PrefillComposer(val text: String) : Event

        data object PresentDepositOptions : Event
        data class OpenScreen(val route: AppRoute, val asSheet: Boolean = false): Event

        /** The reader tapped a mention of [username] in the transcript. */
        data class MentionTapped(val username: String) : Event

        /**
         * Where a tapped mention resolved to, for the screen to open. Only the destinations that
         * open something: an unclaimed handle or a failed lookup is a dialog raised here.
         */
        data class OpenMention(val destination: MentionDestination) : Event
        data object OnConfirmRequested : Event

        data class OnSendRequested(
            val amount: Fiat,
            val token: Token,
        ) : Event
        data class SendStateUpdated(
            val loading: Boolean = false,
            val success: Boolean = false,
        ) : Event
        data class SendComplete(val amount: Fiat) : Event

        data class GroupSendUpdated(val groupSend: GroupSendState?) : Event
        data class OnGroupSendMemberToggled(val member: ID) : Event

        /** Back from Select People to the amount, or from the swipe to Select People. */
        data object OnGroupSendBack : Event

        /** "Send to N People". */
        data object OnGroupSendPeopleConfirmed : Event

        /** The swipe on the group send's confirm sheet. */
        data object OnGroupSendRequested : Event

        data object OnSelfTypingStarted : Event
        data object OnSelfTypingStill : Event
        data object OnSelfTypingStopped : Event
        data class TypingEnabled(val enabled: Boolean) : Event

        data class TokenUpdated(val token: Token) : Event
        data class LimitsChanged(val limits: Limits?) : Event
        data class AdvanceReadPointer(val messageId: Long) : Event
        data class ChatDeactivated(val isReadOnly: Boolean) : Event
        data class MessagePolicyChanged(val policy: MessagePolicy) : Event

        /** Selects [bubble], or leaves selection mode if it is already the selected one. */
        data class ToggleMessageSelection(val bubble: ChatListItem.ContentBubble) : Event

        /**
         * Selects [bubble] for the quick reaction strip alone, as a double tap does; nothing when it
         * can't take a reaction once narrowed to what is open now.
         */
        data class PresentReactionStrip(val bubble: ChatListItem.ContentBubble) : Event
        data object ClearMessageSelection : Event

        // The message actions carry what they act on rather than reading it back off the selection:
        // the reducer runs before the handlers do, so an action that dismisses the selection bar
        // would otherwise have cleared its own subject before the handler saw it.
        data class CopyMessage(val text: String) : Event
        data class EditMessage(val messageId: Long, val text: String) : Event
        data class DeleteMessage(val messageId: Long) : Event

        // Carries nothing because it does nothing but dismiss the bar: report is its own top-level
        // flow, and the bar's caller has already captured the message to push the route with.
        data object ReportRequested : Event

        /** Puts a link to [messageId] on the clipboard — `Linkify.message`. */
        data class CopyMessageLink(val messageId: Long) : Event

        // Dismisses the bar, as ReportRequested does: the share sheet is opened by the bar's caller,
        // which has the navigator and has already captured the message.
        data object ShareMessageRequested : Event

        /** A photo the viewer was asked to save has, or has not, reached the gallery. */
        data class PhotoSaveResult(val saved: Boolean) : Event

        /** Save All on a card stack has finished: [saved] of its [total] photos reached the gallery. */
        data class PhotosSaveResult(val saved: Int, val total: Int) : Event

        data object SubmitEdit : Event
        data object CancelEdit : Event
        data object EditingEnded : Event

        /**
         * Asks for a reply to [bubble]. Both entry points — the selection bar and the swipe — land
         * here rather than on [ReplyToMessage], because turning a bubble into a citation needs the
         * stored message, and that read belongs in one place.
         */
        data class ReplyRequested(val bubble: ChatListItem.ContentBubble) : Event

        /** Opens the composer's reply strip on an already-resolved citation. */
        data class ReplyToMessage(val quote: ChatQuote) : Event
        data object CancelReply : Event

        /** The mention picker's results for the `@` word now at the cursor; empty closes it. */
        data class OnMentionSuggestions(val matches: List<MemberMatch>) : Event

        /** Replaces the `@` word at the cursor with [match]'s username and a space. */
        data class PickMention(val match: MemberMatch) : Event

        /**
         * Toggles the viewer's reaction with [emoji] on [messageId] — a tap on a pill, on the
         * quick strip above a selected bubble, or a pick from the full picker. When it came from
         * the strip, [clearsSelection] takes the bubble out of selection mode the same tap it acts
         * on; a tap on the pill row under a bubble that isn't selected leaves selection untouched.
         */
        data class ToggleReaction(
            val messageId: Long,
            val emoji: String,
            val clearsSelection: Boolean = false,
        ) : Event

        /** Internal: the quick strip's catalog and recents (re)loaded. */
        data class QuickReactionInputsLoaded(val inputs: QuickReactionInputs) : Event

        /** Internal: the viewer's own reactions on the selected message moved. */
        data class SelectionReactionsChanged(
            val messageId: Long,
            val selfReactions: List<SelfReaction>,
        ) : Event

        /**
         * The transcript's own refresh-on-paging hook has ids it wants reaction state refreshed
         * for — see [ReactionRefreshPlanner] and the [ChatAction.RefreshReactionIds] that carries
         * this down from `MessageList`. Not a reader gesture, so it changes no visible state.
         */
        data class RefreshReactionIds(
            val messageIds: List<Long>,
            val newestWindow: Boolean = false,
        ) : Event

        /**
         * The reader tapped a cash voucher in this transcript, naming the link.
         *
         * Only the name: the screen opens the link through the URL handler right after
         * dispatching this, and nothing here claims anything. Dispatched only when
         * [State.cashCardTap] lets the reader collect. See [initClaimReplies].
         */
        data class CashLinkOpened(val entropy: String) : Event

        /**
         * The reader tapped a cash voucher they cannot collect from here, per
         * [State.cashCardTap]. The link was not opened; this only tells them why, which [tap] names.
         */
        data class CashLinkRefused(val tap: CashCardTap) : Event

        /**
         * Asks the transcript to scroll to [messageId]. [origin] is the message whose quote was
         * tapped, pushed onto [State.returnStack]; null for a message link, which clears it.
         */
        data class JumpToMessage(val messageId: Long, val origin: Long? = null) : Event

        /** The jump-to-bottom button was tapped while [State.returnStack] held a message. */
        data object ReturnToOrigin : Event

        /** Where that tap goes, read against the stored chat. See [ReturnLanding]. */
        data class ReturnResolved(val landing: ReturnLanding) : Event

        /**
         * The reader scrolled by hand down to or past these origins. Only those on top of
         * [State.returnStack] are dropped: one below an origin still waiting keeps its place.
         */
        data class ReturnOriginsReached(val origins: Set<Long>) : Event

        /** The transcript reached the newest message, or a message link landed: nothing to return to. */
        data object ReturnStackCleared : Event

        /** The same request, once the walk's bound is known. */
        data class JumpResolved(val messageId: Long, val budget: Int) : Event

        /** The chat's unread boundary, read once when its id became known. */
        data class UnreadBoundaryResolved(val boundary: UnreadBoundary, val walkBudget: Int) : Event

        /**
         * The opening load has landed and the arrival cutoff ([arrivalCutoff]) was read after it.
         * Inbound messages past it are the arrivals the frozen badge adds.
         */
        data class ArrivalCutoffRecorded(val cutoff: Long) : Event

        /** The viewer dragged or flung the settled transcript; releases the badge's freeze. */
        data object UserScrolledTranscript : Event

        /** The server confirmed a message the viewer sent; the read pointer has moved past everything. */
        data object OwnMessageSent : Event
        data object JumpConsumed : Event

        /** A jump whose message is neither stored nor on the server: nothing to scroll to. */
        data object JumpUnreachable : Event

        /** The row a withheld landing draws over the blur changed. See [State.gatedLanding]. */
        data class GatedLandingChanged(val item: ChatListItem.ContentBubble?) : Event
    }

    /**
     * The chat the open handler last ran its first-open work for. Not [State.chatId]: a chat id
     * opened by id is in state from the moment the open is dispatched, before that work has run.
     */
    private var openedChatId: ChatId? = null

    /** The Group Info leave confirmation on screen, so a second tap doesn't stack another. */
    private var privateLeavePrompt: Long? = null

    /** A Group Info leave is at the server. */
    private var privateLeaveInFlight = false

    /**
     * Whether the opening newest-window reaction ask should reach the coordinator, answered by
     * the open's sync plan. A chat with nothing stored loads its newest page, which already
     * carries those reactions, so its plan says no. Taken by the first window ask after an open,
     * so the asks `MessageList` repeats on resume reach the coordinator, which skips ids it has
     * read since the app last went to the background.
     */
    private var openingWindowAsk: CompletableDeferred<Boolean>? = null

    /**
     * Where the transcript's page caches collect. Off main, so the first page's load and mapping
     * don't queue behind the screen's first frames.
     */
    private val pagingScope = CoroutineScope(viewModelScope.coroutineContext + dispatchers.Default)

    /**
     * Quoted messages read for the current page generation, keyed by id; empty when not stored.
     * Any input to [mappedMessages] re-maps every loaded row, and without this each re-map read
     * every quote again. A new generation clears it, so an edit to a quoted message shows.
     */
    private val quotedMessages = ConcurrentHashMap<Long, Optional<ChatMessage>>()
    private var quotedGeneration: PagingData<ChatMessage>? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    private val messageStream = stateFlow.mapNotNull { it.chatId }
        .distinctUntilChanged()
        .flatMapLatest { chatCoordinator.observeMessagesPaged(it) }
        // Cached here rather than after the mapping below so the overlay composes over the page
        // cache: an edit or delete awaiting the server re-runs the mapping without re-fetching.
        .cachedIn(pagingScope)

    /** Where the Encrypted marker goes: read from the transcript, never from `use_e2ee`. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val oldestEncryptedId = stateFlow.mapNotNull { it.chatId }
        .distinctUntilChanged()
        .flatMapLatest { chatCoordinator.observeOldestEncryptedMessageId(it) }
        .distinctUntilChanged()

    /** Edits and deletes the server has not answered yet, composed over the stored transcript. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val pendingMutations = stateFlow.mapNotNull { it.chatId }
        .distinctUntilChanged()
        .flatMapLatest { chatCoordinator.observePendingMutations(it) }
        .distinctUntilChanged()

    /** Cash that reached the client on the live stream, for the chat's received bill. */
    val liveCashArrivals: Flow<LiveCashArrival> = liveCash?.arrivals ?: emptyFlow()

    /** The chat the app is showing in the foreground, which a live cash arrival must belong to. */
    fun openChatId(): ChatId? = chatCoordinator.state.value.activeChat

    fun viewerId(): ID? = userManager.accountId
    val viewerIds: Flow<ID?> get() = userManager.state.map { it.accountId }.distinctUntilChanged()

    /**
     * Reports whether a full-screen destination covers this chat's conversation, which ends the
     * watch that decides its received bills. The screen leaving composition counts as covered: the
     * entry can be kept alive underneath another route with its active-chat claim still set.
     */
    fun setConversationCovered(chatId: ChatId, covered: Boolean) =
        chatCoordinator.setChatCovered(chatId, covered)

    /**
     * The received bill for [share], built the way the Give screen builds its bill: priced through
     * the verified-fiat calculator, so the give the bill opens carries the verified state the
     * server checks the grab against. The amount shown is the share the message carries (what the
     * bubble shows), not the calculator's estimate. Null when the token, the rate or the pricing is not
     * available, in which case the payment shows as its bubble only.
     */
    suspend fun buildChatCashBill(share: ChatCashBillShare): Scannable.Payable? {
        val token = tokenCoordinator.getTokenMetadata(share.mint).getOrNull()?.token ?: return null
        val rate = exchange.rateFor(share.amount.currencyCode) ?: return null
        val priced = verifiedFiatCalculator.compute(
            amount = share.amount,
            token = token,
            balance = tokenCoordinator.balanceForToken(token),
            rate = rate,
        ).getOrNull() ?: return null
        return chatCashBillOf(token, priced, share)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val otherReadPointer = stateFlow.mapNotNull { it.chatId }
        .distinctUntilChanged()
        .flatMapLatest { chatCoordinator.observeOtherReadPointer(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /**
     * The jump-to-bottom badge: see [unreadBadgeCount]. Its live term counts inbound messages past
     * the viewer's READ pointer, the one the read reporter advances, so once released the badge
     * falls as rows are read and cannot disagree with it.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val unreadBelowCount = stateFlow.mapNotNull { it.chatId }
        .distinctUntilChanged()
        .flatMapLatest { chatId ->
            unreadBadgeCounts(
                state = stateFlow,
                live = chatCoordinator.observeUnreadBelow(chatId),
                arrivalsAfter = { afterId -> chatCoordinator.observeInboundAfter(chatId, afterId) },
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    /**
     * Re-runs the transcript mapping when the windows change, so a message resolved under the
     * defaults (both open, before the flags arrive) narrows as soon as the server's answer lands.
     */
    private val messagePolicy = stateFlow.map { it.messagePolicy }.distinctUntilChanged()

    /**
     * Re-runs the transcript mapping when the viewer joins or leaves, so a message resolved while
     * they were reading from outside picks up Reply the moment the join lands, rather than on the
     * next page.
     */
    private val viewerCanPost = stateFlow.map { !it.isOutsideGroup }.distinctUntilChanged()

    /**
     * Whether the chat's speaker rules let the viewer speak, alongside [viewerCanPost] (which is
     * membership). Reply and reactions read it on every message.
     */
    private val viewerCanSpeak = stateFlow.map { it.canSpeak }.distinctUntilChanged()

    /** Whether the speaker rules leave reactions open; wider than [viewerCanSpeak], see `speakerBlocksReactions`. */
    private val viewerCanReact = stateFlow.map { !it.speakerBlocksReactions }.distinctUntilChanged()

    /** Whether the viewer is reading a group they have not joined, which shows its photos as BlurHash only. */
    private val viewerPreviewing = stateFlow.map { it.isOutsideGroup }.distinctUntilChanged()
        // Logged because it blurs every photo in the chat, and nothing else on screen says why.
        .onEach { trace(tag = "ChatViewModel", message = "Viewer previewing group: $it", type = TraceType.Log) }

    private data class ViewerGates(
        val canPost: Boolean,
        val canSpeak: Boolean,
        val canReact: Boolean,
        val previewing: Boolean,
        val facts: ChatFacts,
    )

    /** What about the chat itself moves the per-message capabilities: its type and the viewer's moderation grants. */
    private data class ChatFacts(
        val chatType: ChatType,
        val canSilence: Boolean,
        val canBan: Boolean,
        /** The group's creator, whom no moderation action may name. */
        val creatorId: ID?,
        /** `can_pin`, read from the viewer state for DMs and groups alike. */
        val canPin: Boolean,
        /** What a DM's cash bubbles call the other member; null in a group or until it resolves. */
        val counterpartName: String?,
    )

    /**
     * Live reaction overrides for the open chat — see [ReactionOperations.observeChatReactions].
     * A message missing here falls back to `MessageReactions.from(message.reactions)` in
     * [mappedMessages], per that function's contract.
     *
     * Held as a [StateFlow] (Eagerly, like [senderProfiles]) rather than left cold: the toggle
     * handler needs a synchronous read of "is this already self-reacted" to decide whether a tap
     * is an add worth ranking for the quick strip, and a cold flow would mean starting a second
     * collection just to answer that one question.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val reactionOverlay: StateFlow<Map<Long, MessageReactions>> = stateFlow.mapNotNull { it.chatId }
        .distinctUntilChanged()
        .flatMapLatest { chatCoordinator.observeChatReactions(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /**
     * Send Back: returning a DM's opening payment. The transcript notes each cash message to it as
     * it maps them, and its rows join the built pages as an overlay, like [reactionOverlay]. Null
     * where its collaborators are not supplied (tests that don't exercise it).
     */
    private val sendBack: SendBackFlow? =
        if (sendBackPayments != null && chatMessagingController != null) {
            SendBackFlow(
                scope = viewModelScope,
                payments = sendBackPayments,
                returnStatus = chatMessagingController::getCashMessageReturnStatus,
                payer = startChattingPayer,
                tokenCoordinator = tokenCoordinator,
                userManager = userManager,
                resources = resources,
                analytics = analytics,
                chatId = { stateFlow.value.chatId },
                peerName = { stateFlow.value.participant?.name },
                openScreen = { route -> dispatchEvent(Event.OpenScreen(route)) },
            )
        } else {
            null
        }

    /** The Send Back confirm sheet, or null when it is not up. */
    val sendBackSheet: StateFlow<SendBackFlow.Sheet?> =
        sendBack?.sheet ?: MutableStateFlow(null)

    fun onSendBack(messageId: Long) {
        sendBack?.tap(messageId)
    }

    fun confirmSendBack() {
        sendBack?.confirm()
    }

    fun dismissSendBack() {
        sendBack?.dismiss()
    }

    /**
     * Null for a DM, a map for a group — the distinction the transcript needs, because a DM's
     * counterparty is already named in the title bar and attributing each of their bubbles would be
     * noise. `null` rather than an empty map so the difference survives: an empty map in a group is
     * a real state (nothing resolved yet) and has to keep asking for profiles, where a DM must not
     * ask at all.
     *
     * Two sources behind it, because the roster is a truncated subset — members come from it, and
     * anyone it omits (a sender who left, a member past the cap) is asked for one profile at a time.
     * See SenderResolver.
     */
    /** The message a withheld landing peeked at; see [State.gatedLanding]. */
    private val gatedLandingMessage = MutableStateFlow<ChatMessage?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    internal val senderProfiles: StateFlow<Map<String, UserProfile>?> =
        stateFlow.map { it.chatType == ChatType.GROUP }
            .distinctUntilChanged()
            .flatMapLatest { isGroup ->
                // Starts from the last read so the transcript's first mapping already has the
                // names; waiting on the fresh query mapped the first page twice.
                if (isGroup) {
                    chatCoordinator.observeSenderProfiles()
                        .onStart { chatCoordinator.currentSenderProfiles()?.let { emit(it) } }
                } else flowOf(null)
            }
            // Held rather than cold so a tap on a sender's picture can read the profile that drew
            // it. The transcript is the only thing that asks for these, so the map the paging
            // stream is using is the one to answer from — looking the sender up again would be a
            // second source for an identity already on screen.
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    // A stored ticket can draw before the chat's kind has activated senderProfiles.
    internal val cachedSenderProfiles get() = chatCoordinator.currentSenderProfiles()

    /**
     * The member behind [userId], as a participant a profile screen can be opened on.
     *
     * Null until the transcript has resolved them, which it has by the time their picture is
     * drawn — the picture is what this is reached from.
     */
    /**
     * Follows a tapped message link inside the app. True when [uri] was one: a message in this
     * chat is jumped to in place, and one in another chat is pushed over this one with a chip back
     * here. An invite link opens its landing over this chat, so its secret stays in the app. False
     * leaves [uri] to the ordinary link handling.
     */
    fun followMessageLink(uri: String): Boolean {
        linkCardClassifier.inviteRoute(uri)?.let { route ->
            dispatchEvent(Event.OpenScreen(route))
            return true
        }
        val link = linkCardClassifier.messageLink(uri) ?: return false
        val state = stateFlow.value
        if (link.chatId == state.chatId) {
            dispatchEvent(Event.JumpToMessage(link.messageId))
        } else {
            dispatchEvent(
                Event.OpenScreen(
                    AppRoute.Messaging.Chat(
                        identifier = ChatIdentifier.ByChatId(link.chatId),
                        isGroupLink = link.isGroup,
                        jumpToMessageId = link.messageId,
                        returnToTitle = state.subject?.title,
                    )
                )
            )
        }
        return true
    }

    /**
     * Someone on a group send's details sheet, by their hex id; null is the viewer. A member whose
     * profile hasn't resolved reads as the generic name until it does.
     */
    @OptIn(ExperimentalStdlibApi::class)
    internal fun groupSendPerson(userIdHex: String?): GroupSendPerson {
        if (userIdHex == null || userIdHex == userManager.accountId?.hexEncodedString()) {
            return GroupSendPerson(resources.getString(R.string.title_you), userManager.profile)
        }
        val profile = senderProfiles.value?.get(userIdHex)
        val name = profile?.let { nameOrHandle(it.displayName, it.handle) }
            ?: resources.getString(R.string.title_unnamedUser)
        val participant = profile?.let { resolved ->
            runCatching { userIdHex.hexToByteArray().toList() }.getOrNull()
                ?.let { ChatParticipant.TipUser(it, resolved) }
        }
        return GroupSendPerson(name, profile, participant)
    }

    fun memberParticipant(userId: ID): ChatParticipant.TipUser? =
        senderProfiles.value?.get(userId.hexEncodedString())
            ?.let { ChatParticipant.TipUser(userId, it) }

    /**
     * The one `StartChat` of a pending DM; its idempotency key is minted once, so a retry after a
     * lost response gets the chat the first attempt made.
     */
    private val pendingStart: PendingDmStart? = pendingDm?.let(::PendingDmStart)

    /**
     * Brings a pending DM's header up to the recipient's real profile, from the identity-keyed
     * cache every other conversation draws its avatars from. The seed already names them; this is
     * what puts their photo in, and until it lands (or when they have none) the avatar shows the
     * standard silhouette an ordinary DM shows for a recipient without a photo.
     */
    @OptIn(ExperimentalStdlibApi::class)
    private fun initPendingDm(dm: AppRoute.Messaging.PendingDm) {
        val recipientHex = dm.recipient.hexEncodedString()
        chatCoordinator.requestSenderProfile(dm.recipient)
        chatCoordinator.observeSenderProfiles()
            .onStart { chatCoordinator.currentSenderProfiles()?.let { emit(it) } }
            .mapNotNull { it[recipientHex] }
            .distinctUntilChanged()
            .onEach { dispatchEvent(Event.OnTipUserResolved(dm.recipient, it)) }
            .launchIn(viewModelScope)
        pendingStart?.state
            ?.onEach { dispatchEvent(Event.PendingDmChanged(it)) }
            ?.launchIn(viewModelScope)
        blocklist.observeIsBlocked(dm.recipient)
            .onEach { recipientBlocked = it }
            .launchIn(viewModelScope)
    }

    /** The account that opened this pending DM; null (fail closed) when nobody is signed in. */
    private val pendingOwner: ID? = if (pendingDm != null) userManager.trayViewerId() else null

    /** One first send at a time: text, photos and cash all share the entry's single chat start. */
    private val firstSendInFlight = AtomicBoolean(false)

    /**
     * The recipient's local block state as last seen, null until the first read. It lets the last
     * check before a dispatch read it without waiting on anything. The screen's watcher stops at
     * teardown; a first send that outlives it keeps this current through [watchingBlocks].
     */
    @Volatile
    private var recipientBlocked: Boolean? = null

    /** Set when the screen is torn down, so an in-flight send knows nobody is left to retry. */
    @Volatile
    private var cleared = false

    /**
     * Camera files of photos a first send has taken over, by local photo id. A send owns its files
     * from before its first wait until the photos are encoded or the send definitively fails, so a
     * teardown or a chip removal in between cannot delete one that is still being read.
     */
    private val sendCaptures = HashMap<String, File>()

    /** A photo picked or shot in a pending DM: local until the first send, with no chat to upload to. */
    private class LocalPhoto(val uri: Uri, val ready: CompletableDeferred<Boolean>?)

    private val localPhotos = LinkedHashMap<String, LocalPhoto>()

    private fun stageLocalPhoto(uri: Uri, ready: CompletableDeferred<Boolean>? = null): String {
        val id = LOCAL_PHOTO_PREFIX + UUID.randomUUID()
        localPhotos[id] = LocalPhoto(uri, ready)
        return id
    }

    /**
     * Whether first content may go out to a pending DM's recipient right now. A chat start does not
     * check blocks, so this does: the signed-in account is still the one that opened the screen,
     * the recipient is not blocked locally, and the server answers explicitly that they are not. The
     * local cache says "not blocked" before it has loaded, so only the server's `false` counts;
     * a failure is an unknown state and does not dispatch.
     */
    private suspend fun firstContentClear(dm: AppRoute.Messaging.PendingDm): Boolean {
        val owner = pendingOwner ?: return false
        if (userManager.trayViewerId() != owner || dm.recipient == owner) return false
        if (blocklist.observeIsBlocked(dm.recipient).first()) return false
        val blocked = blocklistController.isBlocked(dm.recipient).getOrNull() ?: return false
        return !blocked && userManager.trayViewerId() == owner
    }

    /**
     * Runs [block] with the recipient's local block state fed into [recipientBlocked] the whole
     * time. A first send runs past teardown, when the screen's own watcher is cancelled, and a block
     * that lands then must still reach [liveClear] before content or cash leaves.
     */
    private suspend fun <T> watchingBlocks(dm: AppRoute.Messaging.PendingDm, block: suspend () -> T): T =
        coroutineScope {
            val watch = launch(start = CoroutineStart.UNDISPATCHED) {
                blocklist.observeIsBlocked(dm.recipient).collect { recipientBlocked = it }
            }
            try {
                block()
            } finally {
                watch.cancel()
            }
        }

    /**
     * The last check before content leaves, with nothing in it that waits: the account is still the
     * one that opened the screen, the recipient is still not blocked locally, and, when
     * [requireRoster], the in-memory roster of the group the tray came from is confirmed and lists
     * both. A removal that put the roster in doubt, or a block that landed during the awaits that
     * came before, fails it. The remote block answer stays in [firstContentClear].
     */
    private fun liveClear(dm: AppRoute.Messaging.PendingDm, requireRoster: Boolean): Boolean {
        val owner = pendingOwner ?: return false
        if (userManager.trayViewerId() != owner || dm.recipient == owner) return false
        if (recipientBlocked != false) return false
        if (requireRoster) {
            val ids = groupRosters.confirmedRoster(dm.rosterProof)?.map { it.userId }?.toSet() ?: return false
            if (owner !in ids || dm.recipient !in ids) return false
        }
        return true
    }

    /**
     * Whether the viewer and the recipient are both confirmed members of the private group the
     * tray opened this DM from, read live: the stored chat says the viewer is a member and a fresh
     * roster read lists both. A failed or slow read is not a confirmation. Used before this screen
     * creates a chat, and again after, since both are network waits.
     */
    private suspend fun rosterConfirmsBoth(dm: AppRoute.Messaging.PendingDm): Boolean {
        val owner = pendingOwner ?: return false
        val membership = chatCoordinator.observeMetadata(dm.rosterProof).first() ?: return false
        if (membership.metadata.type != ChatType.GROUP || !membership.metadata.isPrivate) return false
        if (membership.isMember != true) return false
        val roster = withTimeoutOrNull(PENDING_ROSTER_MS) { groupRosters.load(dm.rosterProof).getOrNull() }
            ?: return false
        val ids = roster.map { it.userId }.toSet()
        return owner in ids && dm.recipient in ids && userManager.trayViewerId() == owner
    }

    /**
     * The chat a pending DM's first content goes into: the DM that already exists with the
     * recipient, else the one idempotent start (free, no intro message). The gate runs before the
     * start and again after it, since the start is a network wait. Null means nothing may be sent;
     * the entry is back to a state that takes a retry, and a chat already created stays stored for it.
     * [quiet] keeps a failure off the text "not delivered" banner, for callers that report their own.
     */
    private suspend fun ensurePendingChat(
        dm: AppRoute.Messaging.PendingDm,
        quiet: Boolean,
        strict: Boolean = false,
    ): ChatId? {
        val start = pendingStart ?: return null
        if (!firstContentClear(dm)) {
            start.release(failed = !quiet)
            return null
        }
        val chatId = start.ensure(
            existing = { chatCoordinator.getChatId(dm.recipient).getOrNull() },
            using = CoordinatorDmStarting(chatCoordinator),
            quiet = quiet,
            // New cash and media start a chat only for two confirmed members of the group. The last
            // check has no wait in it, so nothing changes between it and the start.
            permitStart = {
                if (strict) firstContentClear(dm) && rosterConfirmsBoth(dm) && liveClear(dm, requireRoster = true)
                else liveClear(dm, requireRoster = false)
            },
            // Every chat is the canonical DM with this recipient before it is stored or reused.
            accept = { id -> chatCoordinator.generateChatId(dm.recipient).getOrNull() == id },
        ) ?: return null
        if (!firstContentClear(dm)) {
            start.release(failed = !quiet)
            return null
        }
        // A chat this entry tried to create is re-confirmed, even when its start response was lost
        // and the chat arrived through the feed; one that was already there keeps the access it had.
        val requireRoster = strict && start.created
        if (requireRoster && !rosterConfirmsBoth(dm)) {
            trace("pending DM is not confirmed for first content")
            start.release(failed = !quiet)
            return null
        }
        if (!liveClear(dm, requireRoster)) {
            start.release(failed = !quiet)
            return null
        }
        return chatId
    }

    /**
     * The binding the first photos of [dm] are staged with, or null when they may not go: [chatId]
     * has to be the canonical DM with the recipient, its stored members exactly the viewer and the
     * recipient, and a DM this screen just created has to be one the policy encrypts. The sealer
     * fails closed on a chat it can't read; this keeps a chat with an empty, partial or larger
     * member list from reaching it.
     *
     * The binding fixes the owner, the recipient and the chat for every upload attempt and post,
     * including retries and a restart. A DM the policy encrypts now stays sealed through all of
     * them, even if the policy turns plain before one runs; a DM this screen created keeps needing
     * the group's confirmed roster. A DM that already existed keeps the access it had.
     */
    private suspend fun photoBinding(
        dm: AppRoute.Messaging.PendingDm,
        chatId: ChatId,
        created: Boolean,
    ): DmPhotoBinding? {
        val owner = pendingOwner ?: return null
        if (chatCoordinator.generateChatId(dm.recipient).getOrNull() != chatId) return null
        val metadata = chatCoordinator.observeMetadata(chatId).first()?.metadata ?: return null
        val ids = metadata.members.map { it.userId }
        if (ids.size != 2 || ids.toSet() != setOf(owner, dm.recipient)) return null
        val encrypts = e2eePolicy.shouldEncrypt(metadata)
        if (created && !encrypts) return null
        return DmPhotoBinding(
            owner = owner,
            recipient = dm.recipient,
            chatId = chatId,
            mustSeal = encrypts,
            rosterProof = dm.rosterProof.takeIf { created },
        )
    }

    /**
     * The first send of a pending DM: the composer's text, photos or both, into the DM that exists
     * or is started now.
     *
     * Nothing is created before this. The composer keeps its text and photos until the chat exists,
     * so a failed start or a failed gate leaves them to retry. Past that point the content is the
     * message's, and a refusal there is the transcript's "not sent" row in the chat the route is
     * replaced with. The work outlives this screen: leaving mid-start must not drop a send the
     * viewer made.
     */
    private fun sendPendingDm() {
        val dm = pendingDm ?: return
        val state = stateFlow.value
        val text = state.chatInputState.text.toString().trim()
        val photos = state.composerPhotos
        if (text.isEmpty() && photos.isEmpty()) return
        if (state.pending?.locked == true || state.editing != null) return
        // Photos belong to the tray's first send; Pay Another Way sends its text only.
        if (photos.isNotEmpty() && !dm.fromTray) return
        if (!firstSendInFlight.compareAndSet(false, true)) return
        // The send owns its camera files before anything waits.
        photos.forEach { photo -> captureFiles.remove(photo.id)?.let { sendCaptures[photo.id] = it } }
        viewModelScope.launch {
            try {
                withContext(NonCancellable) { watchingBlocks(dm) { sendFirstContent(dm, text, photos) } }
            } catch (e: Exception) {
                trace("first send failed - ${e.localizedMessage}")
                pendingStart?.release(failed = true)
            } finally {
                returnSendCaptures()
                firstSendInFlight.set(false)
            }
        }
    }

    /**
     * Gives back the camera files a first send still holds: to the composer for a retry when the
     * photo is still there, deleted when it was removed or the screen is gone. Files handed on to an
     * upload are no longer held here.
     */
    private fun returnSendCaptures() {
        sendCaptures.forEach { (id, file) ->
            if (!cleared && localPhotos.containsKey(id)) captureFiles[id] = file else file.delete()
        }
        sendCaptures.clear()
    }

    /**
     * Keeps camera [file] until upload [id] has encoded it: watched here while the screen is up,
     * handed to the app-scoped uploads once it is gone, since nothing here watches any more.
     */
    private fun holdCapture(id: String, file: File) {
        if (cleared) mediaUploads.afterEncoded(id) { file.delete() } else captureFiles[id] = file
    }

    private suspend fun sendFirstContent(
        dm: AppRoute.Messaging.PendingDm,
        text: String,
        photos: List<StagedPhoto>,
    ) {
        val start = pendingStart ?: return
        val chatId = ensurePendingChat(dm, quiet = false, strict = photos.isNotEmpty()) ?: return
        if (photos.isEmpty()) {
            stateFlow.value.chatInputState.setTextAndPlaceCursorAtEnd("")
            chatCoordinator.sendMessage(chatId, text, retryableIfDenied = true)
                .onFailure { trace("message failed to send - ${it.localizedMessage}") }
            dispatchEvent(Event.PendingDmChanged(PendingDmStart.State.Started, startedChatId = chatId))
            return
        }

        val locals = photos.mapNotNull { photo -> localPhotos[photo.id]?.let { photo.id to it } }
        if (locals.size != photos.size) {
            start.release(failed = true)
            return
        }
        // Photos go through the real chat's sealing and media policy, and a chat that is not
        // readable yet fails that closed. Wait for the stored chat to be readable rather than
        // queueing into one that cannot seal; never fall back to plaintext.
        val readable = withTimeoutOrNull(PENDING_CHAT_READY_MS) {
            chatCoordinator.observeMembers(chatId).first { it.isNotEmpty() }
        } != null
        val binding = if (readable && firstContentClear(dm)) photoBinding(dm, chatId, start.created) else null
        if (binding == null) {
            start.release(failed = true)
            return
        }
        // Staged uploads are taken back to local photos when the send stops before it is queued.
        val realIds = ArrayList<String>()
        fun rollback() {
            realIds.forEachIndexed { index, realId ->
                captureFiles.remove(realId)?.let { file -> sendCaptures[locals[index].first] = file }
                mediaUploads.remove(realId)
            }
            start.release(failed = true)
        }
        // Each hand-off re-checks the account, local block and confirmed roster after the waits
        // above, with nothing waiting between the check and the call it guards.
        for ((localId, photo) in locals) {
            if (!liveClear(dm, requireRoster = start.created)) {
                rollback()
                return
            }
            val id = mediaUploads.stage(chatId, photo.uri, photo.ready, requireSealing = binding.mustSeal, dm = binding)
            realIds += id
            sendCaptures.remove(localId)?.let { holdCapture(id, it) }
        }
        if (!liveClear(dm, requireRoster = start.created)) {
            rollback()
            return
        }
        chatCoordinator.sendMedia(chatId, realIds, text, null)
            .onSuccess {
                locals.forEach { (localId, _) -> localPhotos.remove(localId) }
                stateFlow.value.chatInputState.setTextAndPlaceCursorAtEnd("")
                dispatchEvent(Event.PhotosSent(photos.map { it.id }.toSet()))
                dispatchEvent(Event.PendingDmChanged(PendingDmStart.State.Started, startedChatId = chatId))
            }
            .onFailure {
                trace("media failed to send - ${it.localizedMessage}")
                // Back to local photos for a retry; the chat stays stored.
                rollback()
            }
    }

    /**
     * The first cash into a pending DM, run from the confirmed amount: the same gate, the existing
     * DM or the one idempotent start, then one ordinary transfer into it. A transfer that fails
     * after it was attempted is never retried here; the viewer sees the alert and decides.
     * [FirstCash.chat] is the DM that exists afterwards (null when none was made), and
     * [FirstCash.attempted] says whether a transfer was tried at all.
     */
    private suspend fun firstCashIntoPendingDm(
        dm: AppRoute.Messaging.PendingDm,
        verifiedFiat: VerifiedFiat,
        token: Token,
        source: AccountCluster,
    ): FirstCash = withContext(NonCancellable) { watchingBlocks(dm) { firstCashGuarded(dm, verifiedFiat, token, source) } }

    private suspend fun firstCashGuarded(
        dm: AppRoute.Messaging.PendingDm,
        verifiedFiat: VerifiedFiat,
        token: Token,
        source: AccountCluster,
    ): FirstCash {
        val chatId = ensurePendingChat(dm, quiet = true, strict = true)
            ?: return FirstCash(pendingStart?.chat, false, Result.failure(IllegalStateException("pending DM not ready")))
        // The transfer files its tip metadata under the canonical DM id; a different chat means the
        // recipient's DM is not the one this send is built for, so nothing is transferred.
        val canonical = chatCoordinator.generateChatId(dm.recipient).getOrNull()
        if (canonical == null || canonical != chatId) {
            trace("pending DM id does not match the canonical id")
            pendingStart?.release(failed = false)
            return FirstCash(chatId, false, Result.failure(IllegalStateException("pending DM id mismatch")))
        }
        // Immediately before the transfer: re-check, since the lookups above are awaits.
        if (!firstContentClear(dm)) {
            pendingStart?.release(failed = false)
            return FirstCash(chatId, false, Result.failure(IllegalStateException("recipient not clear")))
        }
        // True only once the transfer is about to be sent; until then a failure moved no money.
        var entered = false
        val result = tipPaymentDelegate.send(
            userId = dm.recipient,
            verifiedFiat = verifiedFiat,
            token = token,
            source = source,
            origin = TipOrigin.CHAT,
            action = TipAction.SEND,
            expectedChatId = chatId,
            // After the destination lookup, immediately before money moves; the last check waits on nothing.
            beforeTransfer = {
                val created = pendingStart?.created == true
                firstContentClear(dm) &&
                    chatCoordinator.generateChatId(dm.recipient).getOrNull() == chatId &&
                    (!created || rosterConfirmsBoth(dm)) &&
                    liveClear(dm, requireRoster = created)
            },
            onTransferStart = { entered = true },
        )
        // A send that stopped before the transfer leaves the composer as it was, with the chat kept.
        if (!entered) pendingStart?.release(failed = false)
        return FirstCash(chatId, entered, result)
    }

    private class FirstCash(val chat: ChatId?, val attempted: Boolean, val result: Result<Any?>)

    /**
     * Opens the chat [identifier] names, from [init], so the state the screen first reads already
     * has it.
     *
     * A chat already in the feed takes its kind from the feed row in the same update. A group is
     * drawn from the row, so the first frame has its name and picture instead of a placeholder,
     * and the transcript starts on its sender profiles without waiting for Room to emit the stored
     * metadata. The feed only holds chats you are in, so the membership is known. A tip DM is one
     * from the first frame, so its transcript doesn't wait on the contact lookup. Room's emission
     * and the lookup replace the seed as usual.
     *
     * A contact DM isn't seeded. This screen calls a DM a contact DM only when a device contact
     * backs it, and without one the lookup makes it a tip DM, so seeding either kind could flip it.
     */
    private fun openChat(identifier: ChatIdentifier) {
        val row = openedRow
        if (row != null && stateFlow.value.subject == null) {
            when (row.type) {
                ChatType.GROUP -> dispatchEvent(Event.OnGroupResolved(ChatMembership(metadata = row, isMember = true)))
                // A tip DM's id hashes under its own domain, so no device contact maps to it and
                // the lookup lands on the same kind.
                ChatType.TIP_DM -> dispatchEvent(Event.OnTipDmDetected)
                ChatType.CONTACT_DM, ChatType.UNKNOWN -> Unit
            }
        }
        dispatchEvent(Event.OnChatOpened(identifier, feedType = row?.type))
    }

    /**
     * The chat-list row of the chat [identifier] names, read from memory once, as the screen opens,
     * or null when the feed does not hold it. [openChat] draws the first frame from it, and the
     * speaker check of a group starts from it.
     */
    private val openedRow: ChatMetadata? = (identifier as? ChatIdentifier.ByChatId)?.let { id ->
        chatCoordinator.state.value.feed?.firstOrNull { it.chatId == id.chatId }
    }

    /**
     * What the quick strip is built from, other than the message's own reactions. Held in [State]
     * ahead of a long-press so the selection reducer can build the strip in the same update that
     * lifts the bubble; built on demand, the strip trailed the lift by the catalog's glyph check and
     * a DataStore read. Reloaded at init and after each toggle, which is what moves recents.
     */
    data class QuickReactionInputs(
        val recentStats: Map<String, RecentReactions.Usage>,
        val catalogFill: List<String>,
        val undrawable: Set<String>,
    )

    /**
     * How a drawn card reaches the lookup. Provided to the transcript, read by `LinkCardView`.
     *
     * The resolver rather than the transcript is what a card asks, so the type narrows to the part
     * of it `chat-ui` is allowed to see — the query and the signal that an answer moved, not the
     * eviction that produces the signal, which stays this screen's to decide.
     */
    val linkCardResolution: LinkCardResolution get() = linkCardResolver

    /**
     * Where a claim goes back to, for a voucher tapped in this transcript.
     *
     * Held here rather than carried down to the bubble: neither `TextBubble` nor `BareLinkCard` is
     * given a message id, and the card is drawn from several places inside them, so threading one
     * through would touch every call site to answer a question this side already knows.
     */
    private val claimReplyTargets = ClaimReplyTargets()

    /** Progress of the photos this device is sending, for the transcript's overlays. */
    val mediaSendProgress: StateFlow<Map<String, MediaSendProgress>> =
        chatCoordinator.observeMediaSendProgress()
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /**
     * The names a cash bubble needs ([CashBubblePeople]): a DM's other member, or a group send's
     * sender and first recipient in the order they were picked. A name nobody has yet is null, which
     * the bubble reads as "Someone", and asks for the profile so it fills in. Null while the chat's
     * type is unknown.
     */
    private fun cashPeople(
        cash: MessageContent.Cash,
        chatType: ChatType?,
        senderId: ID?,
        profiles: Map<String, UserProfile>?,
        counterpartName: String?,
    ): CashBubblePeople? {
        // Until the chat's type is known, a group's bubble would read as a DM's: caption alone.
        if (chatType == null || chatType == ChatType.UNKNOWN) return null
        if (chatType != ChatType.GROUP) return CashBubblePeople.Direct(counterpartName)
        val self = userManager.accountId
        fun nameOf(id: ID): String? {
            if (id == self) return resources.getString(R.string.title_you)
            val profile = profiles?.get(id.hexEncodedString())
            if (profile == null || profile.displayName.isBlank()) chatCoordinator.requestSenderProfile(id)
            return profile?.let { nameOrHandle(it.displayName, it.handle) }
        }
        val lead = cash.multiReceiver.firstOrNull()?.receiver ?: cash.receiver
        return CashBubblePeople.Group(
            sender = senderId?.takeIf { it != self }?.let(::nameOf),
            leadRecipient = lead?.let(::nameOf),
        )
    }

    /**
     * Tokens the transcript looked up off the page, by mint. A cash row whose mint this device
     * doesn't hold isn't kept by [TokenCoordinator], so its name lives here for the chat's life.
     * Declared above [mappedMessages], which reads it at construction.
     */
    private val cashTokens = MutableStateFlow<Map<Mint, Token>>(emptyMap())
    private val cashTokensInFlight: MutableSet<Mint> = ConcurrentHashMap.newKeySet()

    /**
     * The transcript's rows before separators. Cached so a change to the unread boundary or the
     * separator config re-runs only [messages]' separator pass, not the per-message lookups here.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val mappedMessages: Flow<PagingData<ChatListItem.TranscriptMessage>> =
        combine(
            messageStream,
            pendingMutations,
            messagePolicy,
            combine(senderProfiles, cashTokens, ::Pair),
            combine(
                viewerCanPost,
                viewerCanSpeak,
                viewerCanReact,
                viewerPreviewing,
                stateFlow.map {
                    val moderation = it.viewerState?.permissions?.moderation
                    ChatFacts(
                        chatType = it.chatType,
                        // Only a group has members to moderate.
                        canSilence = it.chatType == ChatType.GROUP && moderation?.canSilence == true,
                        canBan = it.chatType == ChatType.GROUP && moderation?.canBan == true,
                        creatorId = (it.subject as? ChatSubject.Group)?.creator,
                        canPin = it.canPin,
                        counterpartName = it.participant?.name,
                    )
                }.distinctUntilChanged(),
                ::ViewerGates,
            ),
        ) { pagingData, mutations, policy, (profiles, resolvedTokens), (canPost, canSpeak, canReactToMessages, previewing, facts) ->
            val chatType = facts.chatType
            if (pagingData !== quotedGeneration) {
                quotedGeneration = pagingData
                quotedMessages.clear()
            }
            pagingData.flatMap { stored ->
                val message = stored.applying(mutations[stored.messageId])
                message.content.flatMapIndexed<MessageContent, ChatListItem.TranscriptMessage> { index, content ->
                    // A notice has no sender, receipt, capabilities or link card, so it skips all of
                    // that and becomes its own kind of row.
                    if (content is MessageContent.System) {
                        return@flatMapIndexed listOfNotNull(
                            systemMessageItem(
                                messageId = message.messageId,
                                contentIndex = index,
                                timestamp = message.timestamp,
                                content = content,
                                resources = resources,
                                selfId = userManager.accountId,
                                nameOf = { userId -> profiles.systemUserName(userId) },
                            ),
                        )
                    }

                    // A request share's payment is a line between two rules, not a cash bubble.
                    // Names come from the message, so the row reads the same with no request held.
                    if (content is MessageContent.Cash && content.paysRequestShare) {
                        val selfId = userManager.accountId
                        val unnamed = resources.getString(R.string.title_unnamedUser)
                        return@flatMapIndexed listOf(
                            ChatListItem.SharePayment(
                                messageId = message.messageId,
                                contentIndex = index,
                                timestamp = message.timestamp,
                                isFromSelf = message.isFromSelf,
                                requestId = content.paymentRequestId!!,
                                payerId = message.senderId,
                                payerName = message.senderId?.let { profiles.systemUserName(it) } ?: unnamed,
                                receiverId = content.receiver,
                                receiverName = content.receiver?.let { profiles.systemUserName(it) ?: unnamed },
                                receiverIsViewer = content.receiver != null && content.receiver == selfId,
                                amount = content.amount,
                            ),
                        )
                    }

                    val enriched = content.withCachedTokenMetadata(resolvedTokens)

                    // Resolved here, next to the token-metadata lookup, because this is the one
                    // place in the transcript that already does async per-item work. A citation of
                    // a message this device never stored resolves to null, and the bubble renders
                    // its body with no panel rather than an error.
                    val quote = content.quoteOrNull()

                    // Built from the same detection pass the bubble underlines with, so the
                    // link that becomes a card is always one the reader can see is a link.
                    //
                    // Classified only. The card comes out of here in its loading state and runs
                    // its own lookup -- see `LinkCardResolution`. This pass used to await that,
                    // which meant a chat painted nothing until every link in the first window had
                    // been round-tripped, and that every link in every mapped message was queried
                    // whether or not the reader ever scrolled to it.
                    val linkableText = enriched.linkableText()
                    val links = linkableText?.let(::detectUrls).orEmpty()
                    val linkCard = linkCardClassifier.firstCard(links)
                        .withSenderPreview(content.linkPreview(), message, stateFlow.value.chatId)

                    // Detected over the whole text, beside the links, so a handle inside a link
                    // stays the link's. Nothing is looked up until one is tapped. A photo's
                    // caption is covered here too; a Flipcash card alone in it draws under the photo.
                    val mentions = enriched.detectedMentions()

                    // Noted while the voucher and the message it came on are in the same hand;
                    // see [ClaimReplyTargets]. Skipped for the reader's own messages, which is what
                    // makes "do not thank yourself for your own link" structural rather than a
                    // check at send time.
                    if (!message.isFromSelf) {
                        (linkCard as? LinkCard.Cash)
                            ?.let { claimReplyTargets.note(it.entropy, message.messageId) }
                    }

                    val receiptStatus = if (message.isFromSelf) {
                        when (message.deliveryStatus) {
                            DeliveryStatus.SENDING -> ReceiptStatus.SENDING
                            DeliveryStatus.FAILED -> ReceiptStatus.FAILED
                            DeliveryStatus.DENIED -> ReceiptStatus.DENIED
                            DeliveryStatus.SENT -> ReceiptStatus.SENT
                        }
                    } else null

                    // Stored fallback only — see the reactionOverlay pass below, which fills in a
                    // live override where one exists.
                    val storedReactions = MessageReactions.from(message.reactions)

                    // A message the viewer sent needs no attribution, and neither does a DM —
                    // `profiles` is null for one. Asking for a profile that is missing, or cached
                    // with no name, is what keeps a sender from showing as a blank name for the
                    // rest of the session; the resolver dedupes, so asking once per page is asking
                    // once.
                    val sender = profiles?.let { resolved ->
                        message.senderId?.takeIf { !message.isFromSelf }?.let { senderId ->
                            val profile = resolved[senderId.hexEncodedString()]
                            if (profile == null || profile.displayName.isBlank()) {
                                chatCoordinator.requestSenderProfile(senderId)
                            }
                            if (profile == null) {
                                null
                            } else {
                                SenderIdentity(
                                    userId = senderId,
                                    displayName = nameOrHandle(profile.displayName, profile.handle)
                                        ?: resources.getString(R.string.title_unnamedUser),
                                    // Only a name the person chose gives initials; "Flipcash User"
                                    // would put the same "FU" on every one of them.
                                    initialsName = nameOrHandle(profile.displayName, profile.handle),
                                    picture = profile.profilePicture,
                                )
                            }
                        }
                    }

                    (enriched as? MessageContent.Cash)?.let { cash ->
                        sendBack?.note(message.messageId, cash, message.senderId, message.isFromSelf)
                    }

                    ChatListItem.ContentBubble(
                        messageId = message.messageId,
                        contentIndex = index,
                        content = enriched,
                        isFromSelf = message.isFromSelf,
                        timestamp = message.timestamp,
                        receiptStatus = receiptStatus,
                        pendingClientIdHex = message.pendingClientIdHex,
                        isEdited = message.lastEditedTs != null,
                        // A null author is a moderation removal, which reads as someone else's.
                        deletedByViewer = (enriched as? MessageContent.Deleted)?.deletedBy
                            ?.let { it == userManager.accountId } == true,
                        // Resolved once, here, so no menu re-derives it: a later group-role
                        // taxonomy becomes another input to the resolver rather than a branch at
                        // each action site.
                        capabilities = resolveCapabilities(
                            message,
                            policy,
                            canPost = canPost,
                            canSpeak = canSpeak,
                            canSilence = facts.canSilence,
                            canBan = facts.canBan,
                            creatorId = facts.creatorId,
                            canPin = facts.canPin,
                        ),
                        quote = quote,
                        sender = sender,
                        // Independent of the profile lookup above: the runs have to break by
                        // author from the first frame, and the map that names the authors lands
                        // after the first page does.
                        senderId = message.senderId?.takeIf { !message.isFromSelf },
                        linkCard = linkCard,
                        mentions = mentions,
                        // `splitAroundLinkCard` keeps these pills on the last row only.
                        reactionPills = storedReactions.pills,
                        selfReactions = storedReactions.selfReactions,
                        canReact = canReact(message, canSpeak = canPost && canReactToMessages),
                        canBoost = canBoost(
                            message,
                            chatType = chatType,
                            selfReactions = storedReactions.selfReactions,
                            canSpeak = canPost && canReactToMessages,
                        ),
                        photo = stateFlow.value.chatId?.takeIf { content.photoBody() != null }
                            ?.let { chatId -> message.photoContext(chatId, previewing) },
                        // Content this build can't draw asks for an update even when the sealed
                        // message around it opened.
                        undecryptableHint = unsupportedContentHint(enriched) ?: undecryptableHint(
                            encryption = message.encryption,
                            isFromSelf = message.isFromSelf,
                            // A group has no participant: its sender is this message's author,
                            // and a DM's is the participant.
                            senderName = sender?.displayName
                                ?: stateFlow.value.participant?.name
                                ?: resources.getString(R.string.title_unnamedUser),
                        ) ?: UndecryptableHint.UpdateApp,
                        receivedPart = (enriched as? MessageContent.Cash)?.partFor(userManager.accountId),
                        cashPeople = (enriched as? MessageContent.Cash)?.let { cash ->
                            cashPeople(
                                cash = cash,
                                chatType = chatType,
                                senderId = message.senderId,
                                profiles = profiles,
                                counterpartName = facts.counterpartName,
                            )
                        },
                    )
                        // A carded link takes a row of its own, with the prose either side of it
                        // on rows above and below. Reversed because the list is: this page runs
                        // newest-first under reverseLayout, so the row drawn lowest goes first.
                        .splitAroundLinkCard()
                        .asReversed()
                }
            }
        }
        // A live reaction override — an in-flight tap, or a refreshed/streamed confirmed state —
        // beats the stored fallback baked in above. Combined as its own pass over the already-built
        // pages rather than folded into the combine above: it needs nothing else that combine reads
        // (only the message id already on each row), and keeping it separate means a reaction
        // update re-maps pills without re-running sender resolution, link classification or the
        // policy/capability pass over every row.
        .let { pages ->
            combine(pages, reactionOverlay) { data, overlay ->
                if (overlay.isEmpty()) return@combine data
                data.map { item ->
                    if (item !is ChatListItem.ContentBubble) return@map item
                    val bubble = item
                    val live = overlay[bubble.messageId] ?: return@map bubble
                    bubble.copy(
                        // Only the row the "Edited" marker also lands on carries the pill row, so a
                        // split message shows one set of pills, not one per row.
                        reactionPills = if (bubble.isLastRow) live.pills else bubble.reactionPills,
                        selfReactions = live.selfReactions,
                    )
                }
            }
        }
        // Send Back's rows, the same way: an overlay on the built pages keyed by message id, so a
        // status answer or a tap re-maps one field without re-running the pass above.
        .let { pages ->
            val rows = sendBack?.rows ?: return@let pages
            combine(pages, rows) { data, overlay ->
                if (overlay.isEmpty()) return@combine data
                data.map { item ->
                    if (item !is ChatListItem.ContentBubble || item.content !is MessageContent.Cash) {
                        return@map item
                    }
                    overlay[item.messageId]?.let { item.copy(sendBack = it) } ?: item
                }
            }
        }
        .cachedIn(pagingScope)

    private class RequestNoticeInputs(
        val chatId: ChatId,
        val events: List<RequestEvent>,
        val profiles: Map<String, UserProfile>?,
    )

    /**
     * The marked-paid and closed events of the chat's stored requests. They have no message, so
     * they join the transcript in [messages]' separator pass and never reach [mappedMessages],
     * which is what read receipts, jumps and the presenter read.
     *
     * Requests are made only in groups, so a direct chat skips them: [PaymentRequests.inChat]
     * holds its first emission for the stored requests, and the transcript waits on it. A contact
     * DM's feed row says it is direct while its kind waits on the contact lookup, so its first page
     * doesn't wait on the lookup or the read.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val requestNoticeInputs: Flow<RequestNoticeInputs> =
        stateFlow.mapNotNull { state ->
            val chatId = state.chatId ?: return@mapNotNull null
            chatId to (state.chatType == ChatType.CONTACT_DM || state.chatType == ChatType.TIP_DM ||
                state.feedType == ChatType.CONTACT_DM)
        }.distinctUntilChanged().flatMapLatest { (chatId, direct) ->
            val events = if (direct) {
                flowOf(emptyList<RequestEvent>())
            } else {
                // Requests placed while sealed, for this visit to the chat: one whose title then fails to
                // open keeps its rows, untitled. iOS keeps this per process.
                val placedUntitled = mutableSetOf<ID>()
                paymentRequests.inChat(chatId).map { requestEvents(it, chatId, placedUntitled) }.distinctUntilChanged()
            }
            combine(events, senderProfiles) { events, profiles -> RequestNoticeInputs(chatId, events, profiles) }
        }

    /**
     * The transcript as the list draws it: [mappedMessages] with date separators and the unread
     * divider. The boundary and config are inputs rather than reads of the current state, so a
     * page never takes its separators from one config and its neighbour's from another.
     *
     * Nothing is emitted while the boundary is still resolving. The list decides where to open from
     * the first page it lays out, and a page drawn before the boundary landed has no divider to
     * open at. Both wait on the same chat id, and the resolution is two local queries.
     */
    val messages: Flow<PagingData<ChatListItem>> =
        combine(
            mappedMessages,
            stateFlow.map { it.unreadBoundary }
                .filterNot { it is UnreadBoundary.Resolving }
                .distinctUntilChanged(),
            stateFlow.map { it.separatorConfig }.distinctUntilChanged(),
            oldestEncryptedId,
            requestNoticeInputs,
        ) { paging, boundary, config, oldestEncrypted, notices ->
            paging.withSeparators(boundary, config, oldestEncrypted) { newer, older ->
                eventsBetween(newer, older, notices.events).toNotices(
                    chatId = notices.chatId,
                    viewerId = userManager.accountId,
                    config = config,
                    above = newer,
                    nameOf = { notices.profiles.systemUserName(it) ?: resources.getString(R.string.title_unnamedUser) },
                    keyOf = { it.base58 },
                )
            }
        }

    /**
     * The citation shown for [this] message.
     *
     * The accent comes from the message's own sender id, not from `State.participant`:
     * [ChatParticipant.Contact] wraps a device contact and carries no user id, so the participant
     * is not a usable source for a counterparty's colour.
     */
    /**
     * Who the citation says said it.
     *
     * A DM's counterparty is the chat's, so the participant answers for every message they sent.
     * A group has no counterparty and a different name per message, so the answer is the cited
     * sender's own profile — the same map the transcript draws their bubble from. Missing means
     * the device has never seen them, which a request fixes for the next emission; the strip
     * showing a blank name is what it looked like before.
     */
    private suspend fun ChatMessage.quoteAuthorName(): String {
        if (isFromSelf) return resources.getString(R.string.title_you)

        val profiles = senderProfiles.value ?: return stateFlow.value.participant?.name.orEmpty()
        val senderId = senderId ?: return ""
        val profile = profiles[senderId.hexEncodedString()]
        if (profile == null || profile.displayName.isBlank()) {
            chatCoordinator.requestSenderProfile(senderId)
        }

        return when (profile) {
            // Still resolving: a placeholder name here would flash before the real one lands.
            null -> ""
            else -> nameOrHandle(profile.displayName, profile.handle)
                ?: resources.getString(R.string.title_unnamedUser)
        }
    }

    /**
     * A user a system notice names, as [quoteAuthorName] names a quote's author: asked for when the
     * roster can't name them, and null until then, so the row reads as its fallback text rather
     * than a placeholder. Null for a DM, which has no [senderProfiles].
     */
    private fun Map<String, UserProfile>?.systemUserName(userId: ID): String? {
        val profiles = this ?: return null
        val profile = profiles[userId.hexEncodedString()]
        if (profile == null || profile.displayName.isBlank()) {
            chatCoordinator.requestSenderProfile(userId)
        }
        return profile?.let {
            nameOrHandle(it.displayName, it.handle) ?: resources.getString(R.string.title_unnamedUser)
        }
    }

    private fun MessageContent.Media.toPhotoSnippet(message: ChatMessage) = ChatQuoteSnippet.Photo(
        caption = caption?.text?.takeIf { it.isNotBlank() },
        item = items.firstOrNull(),
        sealed = message.encryption != null,
        redacted = message.redacted,
        chatId = stateFlow.value.chatId,
        senderId = message.senderId,
    )

    /**
     * The quote panel for [this] when it is a reply, resolved from the stored original. Shared by the
     * transcript and the pinned list so a reply reads the same in both. Null for any other content,
     * and for a citation of a message this device never stored.
     */
    private suspend fun MessageContent.quoteOrNull(): ChatQuote? {
        val reply = this as? MessageContent.Reply ?: return null
        return stateFlow.value.chatId
            ?.let { chatId ->
                quotedMessages.getOrPut(reply.repliedMessageId) {
                    Optional.ofNullable(chatCoordinator.getMessage(chatId, reply.repliedMessageId))
                }.orElse(null)
            }
            ?.toQuote()
    }

    private suspend fun ChatMessage.toQuote(): ChatQuote {
        val body = content.firstOrNull()
        val palette = senderId?.let { generateComplementaryColorPalette(it) }
        return ChatQuote(
            messageId = messageId,
            authorName = quoteAuthorName(),
            snippet = when (body) {
                is MessageContent.Cash -> ChatQuoteSnippet.Cash(
                    amount = body.amount,
                    settledUsd = body.settledUsd(),
                    tokenName = body.tokenName.ifBlank {
                        tokenCoordinator.getTokenMetadata(body.mint)
                            .getOrNull()?.token?.name.orEmpty()
                    },
                )

                is MessageContent.Text -> ChatQuoteSnippet.Text(body.text)

                is MessageContent.Media -> body.toPhotoSnippet(this)

                // Named the way the chat list previews it, so a citation and its source agree.
                is MessageContent.Widget -> ChatQuoteSnippet.Text(
                    when (body.widget) {
                        is WidgetContent.ShareProfile ->
                            resources.getString(R.string.label_chat_preview_sharedProfile)
                        is WidgetContent.PaymentRequest ->
                            resources.getString(R.string.label_paymentRequest_card)
                        WidgetContent.Unsupported -> ""
                    }
                )

                // Cited as an unsupported widget is: with nothing this build can name.
                MessageContent.Unsupported -> ChatQuoteSnippet.Text("")

                // A reply to a reply cites the inner body, not the nested citation.
                is MessageContent.Reply -> when (val inner = body.content.firstOrNull()) {
                    is MessageContent.Media -> inner.toPhotoSnippet(this)
                    else -> ChatQuoteSnippet.Text(
                        body.content.filterIsInstance<MessageContent.Text>()
                            .firstOrNull()?.text.orEmpty()
                    )
                }

                else -> ChatQuoteSnippet.Text("")
            },
            accent = palette?.first,
            nameAccent = palette?.second,
            senderIdHex = senderId?.hexEncodedString(),
        )
    }

    // A group send has no ceiling: its currency is picked on the confirm sheet, which is the only
    // place the balance is checked, so the amount step shows no "Enter up to" hint and no limit.
    private val maxAmountFlow by lazy {
        combine(
            transactionController.limits,
            tokenCoordinator.observeSelectedTokenMint()
                .flatMapLatest { mint -> tokenCoordinator.balanceForToken(mint) },
            exchange.observePreferredRate(),
            stateFlow.map { it.groupSend != null }.distinctUntilChanged(),
        ) { limits, balance, rate, isGroupSend ->
            if (isGroupSend) return@combine null
            val balanceInLocal = balance.convertingTo(rate)
            val sendLimit = limits?.sendLimitFor(rate.currency) ?: SendLimit.Zero
            Fiat(min(sendLimit.nextTransaction, balanceInLocal.toDouble()), rate.currency)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    }

    // Every payment from the conversation is a plain send. The one that opens a tip DM is paid from
    // the person's profile, which is where the recipient's fee applies.
    //
    // A private group's send picks its people after the amount, so its keypad ends on Next and the
    // swipe moves to the confirm sheet.
    private fun amountStyle(toMembers: Boolean = false) = AmountEntryStyle(
        // One label for both kinds of payment. The chat above the keypad already says who this is
        // going to and why; the slider only has to say what the gesture does.
        actionLabel = AmountEntryLabel.Plain(
            resources.getString(if (toMembers) R.string.action_next else R.string.action_swipeToSend)
        ),
        actionStyle = if (toMembers) ConfirmationStyle.Button else ConfirmationStyle.Slide,
        infoHint = { resources.getString(R.string.subtitle_sendHint, it) },
        overMaxHint = { resources.getString(R.string.subtitle_sendHintLimitExceeded, it) },
        standingHint = AmountEntryStyle.StandingHint.Ceiling,
    )

    private val amountStyleFlow by lazy { MutableStateFlow(amountStyle()) }

    val amountDelegate by lazy {
        AmountEntryDelegate(
            exchange = exchange,
            scope = viewModelScope,
            style = amountStyleFlow,
            loadingState = stateFlow.map { it.sendProgress }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LoadingSuccessState()),
            maxAmount = maxAmountFlow,
            tokenChanges = tokenCoordinator.observeSelectedTokenMint(),
        )
    }

    /**
     * The last chance to write a draft. A backgrounded app can be killed without another callback
     * reaching this ViewModel, so STOPPED — not teardown — is what makes process death survivable.
     */
    private val draftFlushObserver = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) = flushDraft()
    }

    // Declared above init, whose photo handlers read them as soon as they start.
    /** Camera files by chip id, deleted once the photo is encoded into the app's own storage. */
    private val captureFiles = HashMap<String, File>()

    /** Shots staged at the shutter and not yet written, by file: the chip id and its readiness. */
    private val pendingCaptures = HashMap<Uri, Pair<String?, CompletableDeferred<Boolean>>>()

    /**
     * Loads and maps the transcript's first page as soon as the chat id is known, into the cache
     * the list reads from. The list subscribes only after the screen's first frame, which on a
     * busy device left the page waiting a few hundred milliseconds it could have spent loading.
     * Nothing reads from this presenter, so it never asks for more than the first page.
     */
    private fun initTranscriptPrefetch() {
        val presenter = object : PagingDataPresenter<ChatListItem.TranscriptMessage>(dispatchers.Default) {
            override suspend fun presentPagingDataEvent(
                event: PagingDataEvent<ChatListItem.TranscriptMessage>,
            ) = Unit
        }
        pagingScope.launch { mappedMessages.collectLatest { presenter.collectFrom(it) } }
    }

    init {
        // Essential — needed immediately for chat display
        initChatHandlers()
        initTranscriptPrefetch()
        initUnreadBoundaryObserver()
        initLinkCardFreshness()
        initClaimReplies()
        initMentionHandlers()
        initDraftHandlers()
        initGroupAnalytics()
        initWrongKey()

        viewModelScope.launch {
            // Yield to let the first frame render before setting up remaining collectors
            yield()
            initTokenAndExchangeObservers()
            initTypingHandlers()
            initSendHandlers()
            initPhotoHandlers()
            initMentionPicker()
            initMessageActionHandlers()
        }

        pendingDm?.let(::initPendingDm)

        // Last, so the open handler is already collecting when the event goes out.
        identifier?.let(::openChat)
    }

    /**
     * Keeps a rendered cash link honest about its claim state, from the two directions a claim can
     * come from.
     *
     * **This device.** The reader taps a voucher, the link goes back out through the URL handler,
     * and the shell claims it over a bill drawn on top of this screen. The card is never told; it
     * is still composed, still showing the answer it was drawn from, and the answer has just
     * stopped being true. [CashLinkClaims] names the entropy, the resolver forgets it and bumps its
     * revision, and the card re-asks and tears in place. Every settled attempt, not only a
     * successful one, because "already claimed" and "expired" are the same news arriving as an
     * error.
     *
     * **Anyone else.** Nothing tells this device that a link it is drawing was collected, so the
     * sender watches their own voucher say "Tap to claim" for cash that is gone. There is no
     * signal to wait for, so the alternative is to ask — see [refreshLinkCards] for why that is
     * cheaper than it sounds, and [CashLinkClaims] for the signal that would retire it.
     *
     * The same claim is also the other side's news, which is why [thankForClaim] hangs off this
     * collector: a claim made here is the one thing this device knows that the sender does not, and
     * a reply on the transcript is how it tells them.
     */
    private fun initLinkCardFreshness() {
        // One collector for two consequences rather than one each. The flow is replay-less over a
        // single-slot buffer that drops rather than suspends, so a second collector is a second
        // chance to be the one that misses an emission.
        cashLinkClaims.settledClaims
            .onEach { claim ->
                linkCardResolver.invalidateCash(claim.entropy)
                thankForClaim(claim)
            }
            .launchIn(viewModelScope)

        // The voucher being claimed reads as claiming until the claim settles, rather than offering
        // the claim again for a re-tap to start a second one.
        cashLinkClaims.claimInFlight
            .onEach { linkCardResolver.markClaiming(it) }
            .launchIn(viewModelScope)

        // A card's amount is formatted when its link resolves, so a currency picked on the Money
        // tab while this chat is open restates every card that carries one.
        exchange.observePreferredRate()
            .map { it.currency }
            .distinctUntilChanged()
            .drop(1)
            .onEach { linkCardResolver.invalidateAmounts() }
            .launchIn(viewModelScope)

        // STARTED rather than a timer of its own, which makes one construct cover both cases worth
        // covering: the first pass runs on every foreground edge, so a reader who put the phone
        // down and came back gets a fresh answer immediately, and the loop then carries the case
        // they are actually in -- watching the chat while the other side collects. Backgrounding
        // ends it, so nothing is asked on behalf of a screen nobody is looking at.
        viewModelScope.launch {
            ProcessLifecycleOwner.get().lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    refreshLinkCards()
                    delay(CLAIM_REFRESH_INTERVAL)
                }
            }
        }
    }

    /**
     * Re-asks about any voucher still drawn as claimable.
     *
     * Not a poll in the expensive sense: [LinkCardResolver.refreshClaimable] drops nothing unless
     * an answer it is holding says `Claimable`, and no drop means no revision bump and so no
     * query. A chat with no cash link in view — nearly all of them — costs a walk of an empty map
     * per tick. A claimed or expired card is terminal and is never asked about again.
     */
    private suspend fun refreshLinkCards() {
        linkCardResolver.refreshClaimable()
    }

    /**
     * Records which voucher the reader just tapped, so the claim that comes back has a message to
     * answer. Recorded, not acted on — [ClaimReplyTargets] says why a tap is not yet a claim.
     */
    private fun initClaimReplies() {
        eventFlow.filterIsInstance<Event.CashLinkOpened>()
            .onEach { event ->
                // Not recorded for a viewer who cannot post: nothing would come of the thank-you
                // but a send the server refuses.
                val tap = stateFlow.value.cashCardTap
                if (tap is CashCardTap.Collect && tap.thanks) claimReplyTargets.tapped(event.entropy)
            }
            .flowOn(Dispatchers.Main.immediate)
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.CashLinkRefused>()
            .onEach { event ->
                val (title, message) = when (event.tap) {
                    CashCardTap.ChatToCollect ->
                        R.string.title_chatToCollect to R.string.description_chatToCollect
                    else -> R.string.title_joinToCollect to R.string.description_joinToCollect
                }
                BottomBarManager.showInfo(
                    title = resources.getString(title),
                    message = resources.getString(message),
                )
            }
            .launchIn(viewModelScope)
    }

    /**
     * Opens where a tapped `@handle` leads. Looked up through [linkCardResolver], so a handle a
     * person card or an earlier tap already resolved opens without a round trip.
     *
     * An unclaimed handle and a failed lookup get different dialogs: one is an answer, the other
     * is worth trying again.
     */
    private fun initMentionHandlers() {
        eventFlow.filterIsInstance<Event.MentionTapped>()
            .onEach { event ->
                val lookup = linkCardResolver.lookUpUser(LinkCard.User.Identity.ByUsername(event.username))
                val counterpart = (stateFlow.value.participant as? ChatParticipant.TipUser)?.userId
                when (val destination = mentionDestination(event.username, lookup, counterpart)) {
                    is MentionDestination.NoSuchAccount -> BottomBarManager.showInfo(
                        title = resources.getString(R.string.error_title_usernameNotFound),
                        message = resources.getString(R.string.error_description_usernameNotFound, destination.username),
                    )
                    MentionDestination.LookupFailed -> BottomBarManager.showError(
                        title = resources.getString(R.string.error_title_profileUnavailable),
                        message = resources.getString(R.string.error_description_profileUnavailable),
                    )
                    else -> dispatchEvent(Event.OpenMention(destination))
                }
            }
            .launchIn(viewModelScope)
    }

    /**
     * The removed member learns why only when they try to come back: JoinChat and EnterLobby answer
     * BANNED, and nothing before that tells them.
     */
    private fun showBannedFromGroup(group: ChatSubject.Group?) {
        BottomBarManager.showError(
            title = resources.getString(R.string.error_title_cannotJoinGroup),
            message = if (group != null) {
                resources.getString(R.string.error_description_removedFromGroup, group.title)
            } else {
                resources.getString(R.string.error_description_removedFromGroup_unnamed)
            },
        )
    }

    /**
     * EnterLobby's refusals that the viewer can act on get the leave dialog's sheet: a full lobby
     * and too many pending requests. Already a member says nothing; the synced feed flips the
     * profile to the member layout. Anything else is a plain failure.
     */
    private fun showLobbyError(group: ChatSubject.Group, error: Throwable) {
        val message = when (error) {
            is EnterLobbyError.LobbyFull -> R.string.prompt_description_lobbyFull
            is EnterLobbyError.TooManyLobbies -> R.string.prompt_description_tooManyLobbies
            is EnterLobbyError.AlreadyMember -> return
            is EnterLobbyError.Banned -> {
                showBannedFromGroup(group)
                return
            }
            else -> {
                BottomBarManager.showError(
                    title = resources.getString(R.string.error_title_failedToRequestJoin),
                    message = resources.getString(R.string.error_description_failedToRequestJoin),
                )
                return
            }
        }
        BottomBarManager.showInfo(
            title = resources.getString(R.string.prompt_title_lobbyClosed, group.title),
            message = resources.getString(message),
        )
    }

    /**
     * Replies to the voucher with a thank-you, once a link tapped here has actually been collected.
     *
     * This is what closes the loop for everyone else in the chat without a server change. The
     * sender is watching a card they cannot be told about — nothing pushes a claim, and the poll in
     * [refreshLinkCards] is the fallback for exactly that — but a message arrives on a transcript
     * that already fans out to every participant on both platforms, and it stays there for whoever
     * opens the chat tomorrow. It reads as the claimer because it is: a plain text reply, sent the
     * way the composer sends one, attributed to them.
     *
     * Which claims qualify is [ClaimReplyTargets]'s to answer: it is what limits this to a link the
     * reader opened from this transcript and a claim that actually moved money.
     *
     * A message because a message is what there is. A reaction on the voucher is the smaller thing
     * to say, and is where this goes once the transcript can carry one; only the last line here
     * changes, because what decides to thank anyone does not.
     */
    private fun thankForClaim(claim: SettledClaim) {
        val messageId = claimReplyTargets.settled(claim) ?: return
        // After settled(), so the target is still consumed while the reply is off.
        if (!CLAIM_THANKS_ENABLED) return
        val chatId = stateFlow.value.chatId ?: return

        // Decided on the collector, sent off it. The claim is consumed before this returns, so the
        // next one is not waiting behind a network call on a single-slot flow that drops rather
        // than suspends -- and a card's freshness does not wait on a thank-you either.
        viewModelScope.launch {
            chatCoordinator.sendMessage(
                chatId,
                resources.getString(R.string.message_cash_link_thanks),
                messageId,
            ).onSuccess { dispatchEvent(Event.OwnMessageSent) }
                .onFailure { trace("claim reply failed to send - ${it.localizedMessage}") }
        }
    }

    /**
     * Gets the chat on screen onto it: its own row if the device has one, otherwise the server's
     * copy, and then the transcript if the viewer is entitled to it.
     *
     * A chat reached by invite link or push tap may never have been synced — the group feed, a join
     * and the roster stream all only ever carry chats the viewer is already in — so without the
     * hydration the screen has no title, no info card and no gate, and nothing that would later
     * supply them. A chat the device already holds costs no round trip: [ChatCoordinator.hydrateChat]
     * answers [ChatHydration.Stored] for it and the Room observation stays the only source, so
     * opening a synced chat behaves exactly as it did.
     *
     * A chat the server has no record of is left unloaded. A DM opened on its derived id before
     * anyone has written in it — from a scanned tip card or a profile — has no messages, and asking
     * for them comes back DENIED. The first tip loads the chat once it exists. [Event.ChatNotFound]
     * still goes out, for the flow to close a group link that points nowhere.
     *
     * The transcript is fetched only for a viewer the gate lets through. A withheld group is drawn
     * as a placeholder rather than fetched, so asking for its messages would pull the very ones the
     * blur is over — and an unknown membership is withheld here for the same reason it is on screen.
     * A member whose feed has not synced yet is not stranded: the group feed sync sends its own load
     * for a group whose cursor is still at zero. An eligible non-member's transcript is fetched once
     * the gate says so, off [State.readsFromOutside], rather than here, where the balance that
     * decides it has not arrived yet.
     */
    /**
     * Reads the badge's arrival cutoff once the first successful load of the newest page has
     * landed, so history that load stores is never an arrival. A message that arrives during the
     * load is not counted either.
     * The reads wait for the account and database, so -1 only ever means "ready, with no read
     * pointer and no inbound stored".
     */
    private suspend fun recordArrivalCutoff(chatId: ChatId) {
        val cutoff = withContext(dispatchers.IO) {
            arrivalCutoff(
                readPointer = chatCoordinator.selfReadPointer(chatId),
                newestInbound = chatCoordinator.newestInboundId(chatId),
            )
        }
        dispatchEvent(Event.ArrivalCutoffRecorded(cutoff))
    }

    /**
     * Brings the opened chat's transcript up to date and answers [windowAsk] with whether its
     * plan refreshes reactions. An open that never plans (no record, a group the viewer is
     * outside of, a failure) answers yes, so the window ask is never held for good.
     */
    private suspend fun openTranscript(chatId: ChatId, windowAsk: CompletableDeferred<Boolean>) {
        val sync: suspend () -> Unit = {
            chatCoordinator.syncChat(chatId, ChatSyncTrigger.Open) { plan ->
                windowAsk.complete(plan.refreshReactions)
            }
        }
        try {
            when (val hydration = chatCoordinator.hydrateChat(chatId)) {
                ChatHydration.Stored -> coroutineScope {
                    // Its own GetChat, writing only the grant and cover columns: the transcript
                    // need not wait. A feed row has no cover, and this read fills it before the
                    // group's profile opens.
                    launch { chatCoordinator.refreshViewerState(chatId) }
                    sync()
                }
                ChatHydration.Unavailable -> sync()
                ChatHydration.Absent -> dispatchEvent(Event.ChatNotFound)
                is ChatHydration.Fetched -> {
                    val membership = hydration.membership
                    if (membership.metadata.type == ChatType.GROUP) {
                        dispatchEvent(Event.OnGroupResolved(membership))
                    } else {
                        sync()
                    }
                }
            }
        } finally {
            windowAsk.complete(true)
        }
    }

    private fun initChatHandlers() {
        // Ahead of the transcript, so the first mapping already has the real windows rather than
        // the fallbacks the default carries.
        userFlags.resolvedFlags
            .map {
                MessagePolicy.fromFlags(
                    editWindow = it.messageEditWindow.effectiveValue,
                    deleteWindow = it.messageDeleteWindow.effectiveValue,
                )
            }
            .distinctUntilChanged()
            .onEach { dispatchEvent(Event.MessagePolicyChanged(it)) }
            .launchIn(viewModelScope)

        // Unified chat open handler — resolves chatId and contact from the identifier
        eventFlow
            .filterIsInstance<Event.OnChatOpened>()
            .onEach { event ->
                val identifier = event.identifier

                // 1. Resolve chatId
                val chatId = when (identifier) {
                    is ChatIdentifier.ByContact -> identifier.chatId
                        ?: chatCoordinator.getChatId(identifier.contact).getOrNull()
                    is ChatIdentifier.ByChatId -> identifier.chatId
                    is ChatIdentifier.ByUser -> error(ROUTED_TO_PROFILE)
                }

                // Re-entering the same, already-open chat (e.g. returning from the amount-entry
                // step) re-dispatches OnChatOpened. The chat is already resolved and its messages
                // are cached in Room, so skip the re-resolve + network reload that would invalidate
                // Paging and reflow the message list. Still keep the chat active and clear
                // notifications.
                if (chatId != null && openedChatId == chatId) {
                    chatCoordinator.setActiveChatId(chatId)
                    chatCoordinator.dismissNotifications(chatId)
                    return@onEach
                }
                openedChatId = chatId

                if (chatId != null) {
                    dispatchEvent(Event.ChatFound(chatId))
                    restoreDraft(chatId)
                    chatCoordinator.setActiveChatId(chatId)
                    // A featured group tapped on a profile is usually one the viewer is not in, so
                    // nothing is stored and the profile would sit empty through GetChat. The row
                    // that was tapped already carries the group's metadata: draw from it now, and
                    // let the fetch below replace it. A stored chat is left to Room, which knows
                    // the membership this placeholder cannot.
                    featuredGroups.peek(chatId)
                        ?.takeIf { chatCoordinator.observeMetadata(chatId).first() == null }
                        ?.let { dispatchEvent(Event.OnGroupResolved(ChatMembership(metadata = it, isMember = null))) }
                    // Subscribed before any load can start, so the first catch-up is not missed.
                    // Whichever path catches the transcript up (this open's newest page or delta,
                    // an open that needed no call, the feed sync, an outside reader's load) ends
                    // the wait; a load that fails does not.
                    viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
                        chatCoordinator.transcriptCatchUps().first { it == chatId }
                        recordArrivalCutoff(chatId)
                    }
                    val windowAsk = CompletableDeferred<Boolean>()
                    openingWindowAsk = windowAsk
                    viewModelScope.launch { openTranscript(chatId, windowAsk) }
                    chatCoordinator.dismissNotifications(chatId)
                } else {
                    // No existing chat means no messages yet, so typing stays disabled. The
                    // observeMessages-driven typing flow only fires once a chatId exists, so mark
                    // the typing state resolved here explicitly — otherwise the bottom bar would
                    // stay hidden forever for a brand-new contact.
                    dispatchEvent(Event.TypingEnabled(false))
                }

                // 2. Resolve contact
                when (identifier) {
                    is ChatIdentifier.ByContact -> {
                        val resolved = contactCoordinator.lookupContact(identifier.contact.e164).getOrNull()
                            ?: chatId?.let { contactCoordinator.lookupContactByDmChatId(it.toString()) }
                            ?: identifier.contact
                        dispatchEvent(Event.OnContactFound(resolved))
                    }
                    is ChatIdentifier.ByChatId -> {
                        val contact = contactCoordinator.lookupContactByDmChatId(
                            identifier.chatId.toString()
                        )
                        val isGroup = chatCoordinator.observeMetadata(identifier.chatId).first()
                            ?.metadata?.type == ChatType.GROUP
                        if (contact != null) {
                            dispatchEvent(Event.OnContactFound(contact))
                        } else if (!isGroup) {
                            // No device contact backs this chat — it's a tip DM. Mark it immediately
                            // (this lookup is local) so the send button renders condensed without
                            // waiting on the profile below, then warm the member store (fetch +
                            // persist if nothing is cached) so the reactive tip-identity collector
                            // can resolve the counterparty from their server profile. Identity is set
                            // reactively (see initChatHandlers), not here, so it can't be missed by a
                            // fast tap on "Send $".
                            dispatchEvent(Event.OnTipDmDetected)
                            viewModelScope.launch { chatCoordinator.getOtherMember(identifier.chatId) }
                        }
                    }
                    is ChatIdentifier.ByUser -> error(ROUTED_TO_PROFILE)
                }
            }
            .launchIn(viewModelScope)

        // Resolve owner authority for sending cash
        eventFlow
            .filterIsInstance<Event.OnContactFound>()
            .onEach { event ->
                viewModelScope.launch {
                    contactCoordinator.resolve(event.contact.e164)
                        .onSuccess { dispatchEvent(Event.ResolveCompleted) }
                        .onFailure { dispatchEvent(Event.ResolveFailed) }
                }
            }.launchIn(viewModelScope)

        // Resolve the tip counterparty reactively from the chat members. Tip DMs have no device
        // contact, so identity (name + avatar + user id) comes from the other member's server
        // profile — the same source the tips list uses. Reactive so it settles as soon as the
        // members are available and can't be missed by the send gate. Never clobbers a device
        // contact: the OnTipUserResolved reducer keeps an existing Contact participant.
        //
        // Skipped for a group, whose "other member" is only the first row of the roster. A roster
        // change re-emits the members and the group's metadata together, so resolving one here would
        // re-title the group as a DM with that member until OnGroupResolved lands again.
        stateFlow.mapNotNull { it.chatId }
            .distinctUntilChanged()
            .flatMapLatest { chatId ->
                combine(
                    chatCoordinator.observeMembers(chatId),
                    chatCoordinator.observeMetadata(chatId).map { it?.metadata?.type },
                ) { members, type -> members.takeUnless { type == ChatType.GROUP } }
            }
            .mapNotNull { members -> members?.firstOrNull { it.userId != userManager.accountId } }
            .distinctUntilChanged()
            .onEach { member -> dispatchEvent(Event.OnTipUserResolved(member.userId, member.userProfile)) }
            .launchIn(viewModelScope)

        // A group's identity is its own row, not a counterparty. Observed rather than read once
        // because every field the chrome shows moves under the user: a roster event changes the
        // member count, a join flips membership, a rules change moves the gate.
        stateFlow.mapNotNull { it.chatId }
            .distinctUntilChanged()
            .flatMapLatest { chatCoordinator.observeMetadata(it) }
            .filterNotNull()
            .filter { it.metadata.type == ChatType.GROUP }
            .distinctUntilChanged()
            .onEach { dispatchEvent(Event.OnGroupResolved(it)) }
            .launchIn(viewModelScope)

        // RulesChanged reaches members only, so a stored group the viewer is outside of, as after
        // a leave, can hold rules older than the ones a join is judged against. Fetched once each
        // time the viewer is found outside, so the gate shows the current minimum before Join.
        stateFlow.map { state -> (state.subject as? ChatSubject.Group)?.takeIf { it.isMember == false }?.chatId }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach { chatCoordinator.refreshRules(it) }
            .launchIn(viewModelScope)

        viewer.bind(
            scope = viewModelScope,
            chatId = stateFlow.mapNotNull { it.chatId },
            slice = stateFlow.map { it.viewer },
            dispatch = { dispatchEvent(it) },
        )

        // The profile footer's claim. Decided by the policy from the chat's metadata, so the
        // screen never reads the server's flag itself.
        stateFlow.mapNotNull { it.chatId }
            .distinctUntilChanged()
            .flatMapLatest { chatCoordinator.observeMetadata(it) }
            .map { it?.metadata?.let(e2eePolicy::shouldEncrypt) ?: false }
            .distinctUntilChanged()
            .onEach { dispatchEvent(Event.OnEncryptionResolved(it)) }
            .launchIn(viewModelScope)

        // Observed rather than read once: the rule can change under an open screen, and a buy
        // hydrates a fresher copy of the token. See observeRuleToken for why it fetches as well.
        stateFlow.map { state ->
            (state.subject as? ChatSubject.Group)?.rules.balanceRequirement()
                ?.mints?.firstOrNull()?.let { Mint(it.bytes) }
        }
            .distinctUntilChanged()
            .flatMapLatest { mint -> mint?.let { tokenCoordinator.observeRuleToken(it) } ?: flowOf(null) }
            .map { token ->
                // The name rather than the symbol, matching the create form's own mint row: the two
                // screens name one holding, and the balance list a requirement is satisfied from
                // renders the name as well (`TokenWithBalance.displayName`). `brandedName` is the
                // same rule the link cards use, so the reserve reads "Dollars" here too rather than
                // "USDF".
                token?.let {
                    RuleCurrency(
                        name = it.brandedName(resources),
                        isReserve = it.isReserve,
                    )
                }
            }
            .distinctUntilChanged()
            .onEach { dispatchEvent(Event.OnRuleCurrencyResolved(it)) }
            .launchIn(viewModelScope)

        // The profile names the token behind both the join and the chat row, which may differ.
        // Each is fetched like the gate's, and a mint that never resolves does not hold the others
        // back: it simply stays unnamed. The icon rides along for the profile's Token card.
        stateFlow.map { state ->
            GroupBalanceRequirements.from((state.subject as? ChatSubject.Group)?.rules)
                ?.let { listOfNotNull(it.join, it.chat) }.orEmpty()
                .mapNotNull { it.mints.firstOrNull()?.let { mint -> Mint(mint.bytes) } }
                .distinct()
        }
            .distinctUntilChanged()
            .flatMapLatest { mints ->
                if (mints.isEmpty()) {
                    flowOf(emptyMap())
                } else {
                    combine(
                        mints.map { mint ->
                            tokenCoordinator.observeRuleToken(mint)
                                .map<Token, Pair<List<Byte>, RuleCurrency>?> {
                                    mint.bytes to RuleCurrency(it.brandedName(resources), it.isReserve, it.imageUrl)
                                }
                                .onStart { emit(null) }
                        }
                    ) { named -> named.filterNotNull().toMap() }
                }
            }
            .distinctUntilChanged()
            .onEach { dispatchEvent(Event.OnRuleTokensResolved(it)) }
            .launchIn(viewModelScope)

        // What the profile's pinned button does and says, re-decided as the balance and rates move.
        stateFlow.map { it.subject as? ChatSubject.Group }
            .distinctUntilChanged()
            .flatMapLatest { group ->
                if (group == null) {
                    flowOf(null)
                } else {
                    combine(
                        tokenCoordinator.tokenBalances,
                        userFlags.resolvedFlags.map { it.isStaff.effectiveValue },
                        exchange.observeRates(),
                    ) { balances, staff, rates ->
                        GroupProfileStanding.of(
                            isMember = group.isMember == true,
                            rules = group.rules,
                            balances = balances,
                            isStaff = staff,
                            rates = rates,
                            viewerId = userManager.accountId,
                            creatorId = group.creator,
                        )
                    }
                }
            }
            .distinctUntilChanged()
            .onEach { dispatchEvent(Event.OnProfileStandingResolved(it)) }
            .launchIn(viewModelScope)

        // Sampled as soon as a public group resolves, so the profile has its grid on the way in
        // rather than popping it in after the push, and again each time the profile opens: this
        // view model outlives the screen, and who is chatting is a thing that moves. The list on
        // screen stays until the new one lands. A private group's sampling is denied, so it is
        // not asked; a failure reads as nobody to show.
        merge(
            stateFlow.map { (it.subject as? ChatSubject.Group)?.takeUnless { group -> group.isPrivate }?.chatId }
                .filterNotNull()
                .distinctUntilChanged(),
            eventFlow.filterIsInstance<Event.GroupProfileOpened>().mapNotNull { stateFlow.value.chatId },
        ).onEach { chatId ->
            val group = stateFlow.value.subject as? ChatSubject.Group ?: return@onEach
            if (group.isPrivate) {
                dispatchEvent(Event.OnChattersLoaded(emptyList()))
                return@onEach
            }
            val chatters = chatCoordinator.sampleChatters(chatId)
                .onFailure { trace("failed to sample chatters - ${it.localizedMessage}") }
                .getOrNull()?.chatters
            // A failed refresh keeps what is already showing; only a first failure hides the grid.
            if (chatters != null || stateFlow.value.chatters.isEmpty()) {
                dispatchEvent(Event.OnChattersLoaded(chatters.orEmpty()))
            }
        }.launchIn(viewModelScope)

        // A row that came from the feed can lack the cover the profile shows; GetChat has it. The
        // stored metadata updates and OnGroupResolved carries it into the subject. A viewer outside
        // the group gets no RulesChanged, so opening the profile is also when its gate catches up.
        eventFlow.filterIsInstance<Event.GroupProfileOpened>()
            .onEach {
                val chatId = stateFlow.value.chatId ?: return@onEach
                val group = stateFlow.value.subject as? ChatSubject.Group ?: return@onEach
                // Each is its own GetChat writing its own column, and both swallow a failure.
                coroutineScope {
                    if (group.isMember == false) launch { chatCoordinator.refreshRules(chatId) }
                    if (group.coverPicture == null) launch { chatCoordinator.refreshCover(chatId) }
                }
            }
            .launchIn(viewModelScope)

        // Re-resolved whenever membership or the rules move, and internally whenever the balance
        // does. flatMapLatest rather than combine because the balance flow is the inner one: a new
        // subject must cancel the gate it was deciding, not race it.
        stateFlow.map { it.subject as? ChatSubject.Group }
            .distinctUntilChanged()
            .flatMapLatest { group ->
                if (group == null) {
                    flowOf(null)
                } else {
                    tokenCoordinator.groupAccess(
                        isMember = group.isMember == true,
                        rules = group.rules,
                        isStaff = userFlags.resolvedFlags.map { it.isStaff.effectiveValue },
                        rates = exchange.observeRates(),
                    )
                }
            }
            .filterNotNull()
            .onEach { dispatchEvent(Event.OnGroupAccessResolved(it)) }
            .launchIn(viewModelScope)

        // The speaker rules, read from the chat's metadata for every chat type: the Flipcash welcome
        // chat is a DM that carries a `never` rule. A chat without rules, as most DMs are, speaks.
        //
        // A group opened from its chat-list row starts from [openedRow], which is in memory. The
        // stored metadata comes from Room, and its first value reaches this collector only after
        // the open's main-thread work, over a second on a cold start. The stored value follows the
        // row: one that agrees is dropped below, one that differs cancels the row's check. A DM
        // still waits for the stored metadata.
        stateFlow.mapNotNull { it.chatId }
            .distinctUntilChanged()
            .flatMapLatest { chatId ->
                // The creator rides along with the rules: a `creator` rule is met by comparing the
                // viewer to it, and the same metadata carries both.
                val stored = chatCoordinator.observeMetadata(chatId)
                    .map { it?.metadata?.let { metadata -> metadata.rules to metadata.creator } }
                openedRow
                    ?.takeIf { it.chatId == chatId && it.type == ChatType.GROUP }
                    ?.let { row -> stored.onStart { emit(row.rules to row.creator) } }
                    ?: stored
            }
            .distinctUntilChanged()
            .flatMapLatest { rulesAndCreator ->
                val rules = rulesAndCreator?.first
                if (rules == null) {
                    flowOf(null)
                } else {
                    tokenCoordinator.speakerBlock(
                        rules = rules,
                        isStaff = userFlags.resolvedFlags.map { it.isStaff.effectiveValue },
                        rates = exchange.observeRates(),
                        viewerId = userManager.accountId,
                        creatorId = rulesAndCreator.second,
                    )
                }
            }
            .onEach { dispatchEvent(Event.OnSpeakerBlockResolved(it)) }
            .launchIn(viewModelScope)

        // Bounds the composer's hold on the speaker check above. Any of its sources can stall
        // (Room, balances, flags, rates), and a hidden composer with no gate in its place leaves
        // the viewer nothing to act on.
        stateFlow.map { it.composerHeldForSpeakerCheck }
            .distinctUntilChanged()
            .filter { it }
            .onEach {
                withTimeoutOrNull(SPEAKER_CHECK_WAIT) {
                    stateFlow.first { state -> !state.composerHeldForSpeakerCheck }
                } ?: dispatchEvent(Event.OnSpeakerCheckTimedOut)
            }
            .launchIn(viewModelScope)

        // Observe member identity — if the other member loses identity (e.g. unlinked
        // their phone), mark the chat as read-only. Gated by chat type through the same rule the
        // feed filters on, so a tip DM — addressed by user id, named by handle — is never
        // deactivated for lacking a name or a phone.
        stateFlow.mapNotNull { it.chatId }
            .distinctUntilChanged()
            .flatMapLatest { chatId ->
                combine(
                    chatCoordinator.observeMembers(chatId),
                    stateFlow.map { it.chatType }.distinctUntilChanged(),
                ) { members, chatType -> members to chatType }
            }
            .map { (members, chatType) ->
                val selfId = userManager.accountId
                val other = members.firstOrNull { it.userId != selfId }
                if (other != null) !isDmAddressable(chatType, other.userProfile) else false
            }
            .distinctUntilChanged()
            .onEach { dispatchEvent(Event.ChatDeactivated(isReadOnly = it)) }
            .launchIn(viewModelScope)

        // An eligible non-member reads the group in full, but nothing else fetches its transcript:
        // openTranscript leaves a group the viewer is outside of unloaded, and the group feed only
        // carries groups the viewer is in. Keyed on the chat so a balance that dips and recovers
        // refetches rather than trusting a page that may have moved on.
        stateFlow.map { state -> state.chatId.takeIf { state.readsFromOutside } }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach { chatId -> chatCoordinator.loadMessages(chatId) }
            .launchIn(viewModelScope)

        // Advance read pointer when user scrolls to messages. [ReadPointerMark] picks the read to
        // send: one at a time, always the newest message seen.
        val readMark = ReadPointerMark()
        fun sendRead(chatId: ChatId, messageId: Long) {
            viewModelScope.launch {
                chatCoordinator.advanceReadPointer(chatId, messageId)
                readMark.ended(chatId, messageId)?.let { sendRead(chatId, it) }
            }
        }
        eventFlow
            .filterIsInstance<Event.AdvanceReadPointer>()
            .onEach { event ->
                val state = stateFlow.value
                val chatId = state.chatId ?: return@onEach
                // A read pointer is a member's: an eligible non-member can see the messages now,
                // but the server refuses to move a pointer for someone outside the chat.
                if (state.isOutsideGroup) return@onEach
                readMark.report(chatId, event.messageId)?.let { sendRead(chatId, it) }
            }
            .launchIn(viewModelScope)
    }

    private fun initTokenAndExchangeObservers() {
        // Token observation
        tokenCoordinator.observeSelectedTokenMint()
            .flatMapLatest { mint ->
                tokenCoordinator.tokenBalances.map { tokens ->
                    tokens.find { it.token.address == mint }
                }
            }
            .filterNotNull()
            .onEach { tokenWithBalance ->
                dispatchEvent(Event.TokenUpdated(tokenWithBalance.token))
            }.launchIn(viewModelScope)

        exchange.observePreferredRate()
            .onEach { rate ->
                val currency = exchange.getCurrency(rate.currency.name)
                if (currency != null) {
                    amountDelegate.onCurrencyChanged(currency)
                    dispatchEvent(Event.OnCurrencySymbolUpdated(currency.symbol.ifEmpty { "$" }))
                }
            }.launchIn(viewModelScope)

        transactionController.limits
            .onEach { dispatchEvent(Event.LimitsChanged(it)) }
            .launchIn(viewModelScope)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun initTypingHandlers() {
        // Dispatch typing notifications from text changes and keyboard dismissals, in one stream
        // so a dismissal also ends the heartbeat and idle timers the text started.
        merge(
            snapshotFlow { stateFlow.value.chatInputState.text.toString() }
                .drop(1)
                .distinctUntilChanged()
                .map { ComposerTypingInput.Text(it) },
            eventFlow.filterIsInstance<Event.OnStopMessageInput>()
                .map { ComposerTypingInput.KeyboardDismissed },
        )
            .selfTypingSignals(
                constraints = { stateFlow.value.typingConstraints },
                isSelfTyping = { stateFlow.value.isSelfTyping },
            )
            .mapNotNull { signal ->
                when (signal) {
                    TypingState.STARTED_TYPING -> Event.OnSelfTypingStarted
                    TypingState.STILL_TYPING -> Event.OnSelfTypingStill
                    TypingState.STOPPED_TYPING -> Event.OnSelfTypingStopped
                    TypingState.UNKNOWN, TypingState.TYPING_TIMED_OUT -> null
                }
            }
            .onEach { dispatchEvent(it) }
            .launchIn(viewModelScope)

        // Notify server of typing state changes (fire-and-forget to avoid
        // blocking SharedFlow emission when the gRPC call hangs offline)
        eventFlow.filterIsInstance<Event.OnSelfTypingStarted>()
            .mapNotNull { stateFlow.value.chatId }
            .onEach { viewModelScope.launch { chatCoordinator.notifyTyping(it, TypingState.STARTED_TYPING) } }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.OnSelfTypingStill>()
            .mapNotNull { stateFlow.value.chatId }
            .onEach { viewModelScope.launch { chatCoordinator.notifyTyping(it, TypingState.STILL_TYPING) } }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.OnSelfTypingStopped>()
            .mapNotNull { stateFlow.value.chatId }
            .onEach { viewModelScope.launch { chatCoordinator.notifyTyping(it, TypingState.STOPPED_TYPING) } }
            .launchIn(viewModelScope)

        // Observe typing indicators once chatId is known
        stateFlow.mapNotNull { it.chatId }
            .flatMapLatest { chatId -> chatCoordinator.observeTypingIndicators(chatId) }
            .onEach { typists -> dispatchEvent(Event.TypistsUpdated(typists)) }
            .launchIn(viewModelScope)

        // Faces for the typing indicator, from the same profiles the transcript attributes
        // messages with. A typist the roster doesn't cover is asked for, like an unknown sender,
        // and draws the fallback until their profile lands.
        combine(
            stateFlow.map { it.typists }.distinctUntilChanged(),
            stateFlow.map { it.chatType }.distinctUntilChanged(),
            senderProfiles,
            ::Triple,
        )
            .onEach { (typists, _, profiles) ->
                profiles ?: return@onEach
                typists.filter { it.userId.hexEncodedString() !in profiles }
                    .forEach { chatCoordinator.requestSenderProfile(it.userId) }
            }
            .map { (typists, chatType, profiles) ->
                typingAvatars(typists, chatType, profiles.orEmpty())
            }
            .distinctUntilChanged()
            .onEach { dispatchEvent(Event.TypingAvatarsUpdated(it)) }
            .launchIn(viewModelScope)

        // A contact DM opens its composer once a payment has been exchanged. A tip DM and a group
        // have no such wait ([State.composerAlwaysOpen]); State answers for them from the subject,
        // and this only records the same answer.
        combine(
            stateFlow.mapNotNull { it.chatId }.distinctUntilChanged(),
            stateFlow.map { it.composerAlwaysOpen }.distinctUntilChanged(),
            ::Pair,
        )
            .flatMapLatest { (chatId, alwaysOpen) ->
                if (alwaysOpen) {
                    flowOf(true)
                } else {
                    chatCoordinator.observeMessages(chatId)
                        .map { messages ->
                            messages.any { msg -> msg.content.any { it is MessageContent.Cash } }
                        }
                }
            }
            .distinctUntilChanged()
            .onEach { dispatchEvent(Event.TypingEnabled(it)) }
            .launchIn(viewModelScope)
    }

    /** Whether the key this account holds for the open chat is the wrong one (an invite join gone bad). */
    private fun initWrongKey() {
        stateFlow.map { it.chatId }.filterNotNull().distinctUntilChanged()
            .flatMapLatest { wrongKeyChats.observe(it) }
            .onEach { dispatchEvent(Event.OnWrongKey(it)) }
            .launchIn(viewModelScope)
    }

    /**
     * The group events that are not an RPC's answer: the gate appearing, and the taps on the
     * invite sheet, an invite card, the gate's funding button and the group profile. The screens report the taps
     * as events so the member count and the gate mint come from the state this holds.
     */
    private fun initGroupAnalytics() {
        // Once per view model, which is once per visit: the chat flow scopes it to the Chat route.
        // Keyed on the gate being drawn — outside the group with the access decided — and not on
        // every re-decision after, so a balance moving under an open chat does not send it again.
        stateFlow
            .mapNotNull { state ->
                val group = state.subject as? ChatSubject.Group ?: return@mapNotNull null
                if (!state.isOutsideGroup) return@mapNotNull null
                val access = when (state.groupAccess) {
                    GroupAccess.Eligible -> AnalyticsGroupAccess.ELIGIBLE
                    is GroupAccess.Blocked -> AnalyticsGroupAccess.BLOCKED
                    // Undetermined is a guess waiting on a rate; the view is logged once it settles.
                    GroupAccess.Membered, GroupAccess.Undetermined, null -> return@mapNotNull null
                }
                GroupEvents.gateShown(access, group.rules.gateMint, group.memberCount.toInt())
            }
            .take(1)
            .onEach { analytics.track(it) }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.InviteSheetOpened>()
            .onEach { event ->
                val group = stateFlow.value.subject as? ChatSubject.Group ?: return@onEach
                analytics.track(GroupEvents.inviteSheetOpened(event.source, group.memberCount.toInt()))
            }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.InviteLinkShared>()
            .onEach {
                analytics.track(
                    GroupEvents.inviteShared(
                        GroupInviteMethod.SHARE,
                        chatId = stateFlow.value.chatId?.analyticsId,
                    )
                )
            }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.GateFundingTapped>()
            .onEach { event ->
                val group = stateFlow.value.subject as? ChatSubject.Group
                analytics.track(GroupEvents.gateFundingTapped(event.method, group?.rules.gateMint))
            }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.InviteCardFollowed>()
            .onEach { analytics.track(GroupEvents.inviteFollowed(GroupInviteSource.CHAT_CARD)) }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.GroupInfoOpened>()
            .onEach {
                val group = stateFlow.value.subject as? ChatSubject.Group ?: return@onEach
                analytics.track(
                    GroupEvents.infoOpened(group.memberCount.toInt(), isMember = group.isMember == true)
                )
            }
            .launchIn(viewModelScope)
    }

    /**
     * The viewer's own reactions on [messageId] as they stand now, `null` while nothing is known
     * beyond the bubble a caller already holds. For a surface that outlives the bubble it was
     * opened with, like the photo viewer, whose strip would otherwise highlight stale picks.
     */
    fun selfReactionsOf(messageId: Long): Flow<List<SelfReaction>?> =
        reactionOverlay.map { it[messageId]?.selfReactions }.distinctUntilChanged()

    private suspend fun loadQuickReactionInputs(): QuickReactionInputs {
        val strip = reactionEmojiCache.strip()
        return QuickReactionInputs(
            recentStats = recentReactionsStore.stats(),
            catalogFill = strip.fill,
            undrawable = strip.undrawable,
        )
    }

    private fun initMessageActionHandlers() {
        viewModelScope.launch { dispatchEvent(Event.QuickReactionInputsLoaded(loadQuickReactionInputs())) }

        eventFlow.filterIsInstance<Event.ToggleReaction>()
            .onEach { event ->
                val chatId = stateFlow.value.chatId ?: return@onEach
                viewModelScope.launch {
                    chatCoordinator.toggleReaction(chatId, event.messageId, event.emoji)
                    // A toggle is what moves recents, so the next strip reflects it.
                    dispatchEvent(Event.QuickReactionInputsLoaded(loadQuickReactionInputs()))
                }
            }
            .launchIn(viewModelScope)

        // The selection holds the bubble as it was when pressed; a reaction that lands while it is
        // up (the viewer's own from another device, or a toggle's reconcile) reaches the strip here.
        // Reads the live overlay, the same source [mappedMessages] treats as authoritative.
        stateFlow.map { it.selection?.takeIf { bubble -> bubble.canReact }?.messageId }
            .distinctUntilChanged()
            .flatMapLatest { messageId ->
                if (messageId == null) {
                    emptyFlow()
                } else {
                    reactionOverlay.mapNotNull { overlay -> overlay[messageId]?.selfReactions }
                        .distinctUntilChanged()
                        .map { Event.SelectionReactionsChanged(messageId, it) }
                }
            }
            .onEach { dispatchEvent(it) }
            .launchIn(viewModelScope)

        // See ReactionRefreshPlanner and MessageList's reaction-refresh effects: the transcript
        // computes which ids need a refresh (the newest window on open/resume, Room-sourced pages
        // as they page in) and hands the batch down here — this forwards it to the coordinator,
        // except the first window ask after an open whose plan loads the newest page, which
        // carries those reactions already. No reducer case: nothing visible changes from this.
        eventFlow.filterIsInstance<Event.RefreshReactionIds>()
            .onEach { event ->
                val chatId = stateFlow.value.chatId ?: return@onEach
                if (event.messageIds.isEmpty()) return@onEach
                val windowAsk = if (event.newestWindow) openingWindowAsk.also { openingWindowAsk = null } else null
                // Launched: offline the RPC doesn't return, and waiting on it here holds up every
                // event after it on the shared bus.
                viewModelScope.launch {
                    if (windowAsk?.await() == false) return@launch
                    chatCoordinator.refreshReactions(chatId, event.messageIds)
                }
            }
            .launchIn(viewModelScope)

        // A failed add/remove the coordinator has already rolled back optimistically — this only
        // tells the reader why the pill snapped back. One line, as iOS's toast is.
        chatCoordinator.reactionErrors
            .onEach { error ->
                toastController.showToast(
                    when (error) {
                        ReactionError.REACTION_FAILED -> R.string.title_reactionNotAdded
                        ReactionError.TOO_MANY_REACTION_TYPES -> R.string.title_reactionLimitReached
                    },
                    replacePrevious = true,
                )
            }
            .launchIn(viewModelScope)

        // Read off the state rather than carried on the event, so the row that copies the link and
        // the row that shares it are handing out the one url [State.shareableGroupInviteUrl] builds.
        eventFlow.filterIsInstance<Event.CopyInviteLink>()
            .mapNotNull { stateFlow.value.shareableGroupInviteUrl }
            .onEach { url ->
                clipboardManager.setText(
                    text = url,
                    label = resources.getString(R.string.title_clipboardLabelGroupInviteLink),
                )
                analytics.track(
                    GroupEvents.inviteShared(
                        GroupInviteMethod.COPY,
                        chatId = stateFlow.value.chatId?.analyticsId,
                    )
                )
            }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.CopyMessageLink>()
            .onEach { event ->
                val chatId = stateFlow.value.chatId ?: return@onEach
                clipboardManager.setText(
                    text = Linkify.message(chatId, event.messageId),
                    label = resources.getString(R.string.title_clipboardLabelMessageLink),
                )
            }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.PhotoSaveResult>()
            .onEach { event ->
                toastController.showToast(
                    if (event.saved) R.string.title_chatPhotoSaved else R.string.error_chatPhotoSaveFailed,
                    replacePrevious = true,
                )
            }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.PhotosSaveResult>()
            .onEach { event ->
                if (event.saved == event.total) {
                    toastController.showToast(R.string.title_chatPhotoSaved, replacePrevious = true)
                } else {
                    toastController.showToast(
                        R.string.error_chatPhotosSavePartial,
                        event.saved,
                        event.total,
                        replacePrevious = true,
                    )
                }
            }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.CopyMessage>()
            .onEach { event ->
                clipboardManager.setText(
                    text = event.text,
                    label = resources.getString(R.string.title_clipboardLabelMessage),
                )
            }
            .launchIn(viewModelScope)

        // Pre-filling the composer writes to the live TextFieldState, so it runs on the main
        // thread for the same reason clearing it after a send does.
        eventFlow.filterIsInstance<Event.EditMessage>()
            .onEach { event -> stateFlow.value.chatInputState.setTextAndPlaceCursorAtEnd(event.text) }
            .flowOn(Dispatchers.Main.immediate)
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.PrefillComposer>()
            .onEach { event ->
                // A draft the viewer already typed here wins, as it does for a Pay Another Way DM.
                val input = stateFlow.value.chatInputState
                if (input.text.isBlank()) input.setTextAndPlaceCursorAtEnd(event.text)
            }
            .flowOn(Dispatchers.Main.immediate)
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.SubmitEdit>()
            .onEach {
                val editing = stateFlow.value.editing ?: return@onEach
                val chatId = stateFlow.value.chatId ?: return@onEach
                val text = stateFlow.value.chatInputState.text.toString()
                finishEditing(editing)

                // Confirming an unchanged edit is still a way out of edit mode; it just isn't a
                // request. An empty body isn't an edit either — deleting is the other action.
                if (text.isBlank() || text == editing.originalText) return@onEach

                viewModelScope.launch {
                    chatCoordinator.editMessage(chatId, editing.messageId, text)
                        .onFailure { cause ->
                            trace("failed to edit message - ${cause.localizedMessage}")
                            BottomBarManager.showError(
                                title = resources.getString(R.string.title_messageNotEdited),
                                message = resources.getString(R.string.description_messageNotEdited),
                            )
                        }
                }
            }
            .flowOn(Dispatchers.Main.immediate)
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.CancelEdit>()
            .onEach { finishEditing(stateFlow.value.editing ?: return@onEach) }
            .flowOn(Dispatchers.Main.immediate)
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.DeleteMessage>()
            .onEach { event ->
                val chatId = stateFlow.value.chatId ?: return@onEach
                BottomBarManager.showAlert(
                    title = resources.getString(R.string.title_deleteMessage),
                    message = resources.getString(R.string.description_deleteMessage),
                    actions = listOf(
                        BottomBarAction(
                            text = resources.getString(R.string.action_deleteForEveryone),
                        ) {
                            viewModelScope.launch {
                                chatCoordinator.deleteMessage(chatId, event.messageId)
                                    .onFailure { cause ->
                                        trace("failed to delete message - ${cause.localizedMessage}")
                                        BottomBarManager.showError(
                                            title = resources.getString(R.string.title_messageNotDeleted),
                                            message = resources.getString(R.string.description_messageNotDeleted),
                                        )
                                    }
                            }
                        },
                    ),
                    showCancel = true,
                    // Closing the sheet ends the selection either way. Cancelling would otherwise
                    // leave the message alone behind the backdrop with a bar the user just backed
                    // out of, which reads as a second confirmation still pending.
                    onDismiss = { dispatchEvent(Event.ClearMessageSelection) },
                )
            }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.JoinChat>()
            .onEach {
                val chatId = stateFlow.value.chatId ?: run {
                    dispatchEvent(Event.JoinStateUpdated())
                    return@onEach
                }
                // Read before the call: the roster the count comes from moves with the join.
                val group = stateFlow.value.subject as? ChatSubject.Group
                // No optimistic flip. `join` caches the chat and the membership flag comes back
                // through observeMetadata, which is the same path a join from another device takes —
                // one source for the gate rather than two that can disagree.
                chatCoordinator.join(chatId)
                    .also { analytics.trackCommunityChatJoined(chatId, group, it) }
                    .onSuccess {
                        // The gate holds its own confirmation rather than waiting to be replaced:
                        // membership comes back through the roster, which can land on the next frame
                        // and swap the checkmark away before it has been drawn. Clearing the success
                        // after the hold is what releases the gate, so the blur fades and the
                        // composer arrives when the button is done rather than when the roster is.
                        dispatchSuccessThen(Event.JoinStateUpdated(success = true)) {
                            dispatchEvent(Event.JoinStateUpdated())
                        }
                    }
                    .onFailure { cause ->
                        trace("failed to join chat - ${cause.localizedMessage}")
                        if (cause is JoinChatError.Banned) {
                            showBannedFromGroup(group)
                            dispatchEvent(Event.JoinStateUpdated())
                            return@onFailure
                        }
                        // A refusal is the only thing that tells the user anything: the gate itself
                        // does not change, because the rules and the balance it reads are what the
                        // server just disagreed with. Saying which refusal it was is the difference
                        // between "buy more" and "this link is dead".
                        BottomBarManager.showError(
                            title = resources.getString(R.string.error_title_failedToJoin),
                            message = resources.getString(
                                when (cause) {
                                    is JoinChatError.RulesNotSatisfied ->
                                        R.string.error_description_joinChat_rulesNotSatisfied
                                    is JoinChatError.Denied ->
                                        R.string.error_description_joinChat_denied
                                    is JoinChatError.NotFound ->
                                        R.string.error_description_joinChat_notFound
                                    else -> R.string.error_description_failedToJoin
                                }
                            ),
                        )
                        dispatchEvent(Event.JoinStateUpdated())
                        // The server judged the join against rules this device may not hold yet;
                        // storing them moves the gate to the minimum that actually refused it.
                        if (cause is JoinChatError.RulesNotSatisfied) chatCoordinator.refreshRules(chatId)
                    }
            }
            .launchIn(viewModelScope)


        eventFlow.filterIsInstance<Event.LeaveChat>()
            .mapNotNull { stateFlow.value.subject as? ChatSubject.Group }
            .onEach { group ->
                BottomBarManager.showInfo(
                    title = resources.getString(
                        R.string.prompt_title_leaveChat,
                        group.title,
                    ),
                    // A private group has no invite link back in: rejoining is a new request.
                    message = resources.getString(
                        if (group.isPrivate) {
                            R.string.prompt_description_leavePrivateChat
                        } else {
                            R.string.prompt_description_leaveChat
                        }
                    ),
                    actions = listOf(
                        BottomBarAction(text = resources.getString(R.string.action_leaveChat)) {
                            dispatchEvent(Event.LeaveConfirmed)
                        }
                    ),
                    showCancel = true,
                )
            }
            .launchIn(viewModelScope)

        // Group Info's own leave for a joined private group: a different body and button, and a
        // landing on the chat list, so it shares nothing with LeaveChat above (which a public
        // profile and the wrong-key banner keep using).
        eventFlow.filterIsInstance<Event.LeavePrivateGroup>()
            .mapNotNull {
                (stateFlow.value.subject as? ChatSubject.Group)
                    ?.takeIf { it.isPrivate && it.isMember == true }
            }
            .onEach { group ->
                if (stateFlow.value.privateLeave != null) return@onEach
                val shown = privateLeavePrompt
                if (shown != null && BottomBarManager.messages.value.any { it.id == shown }) return@onEach
                val prompt = BottomBarManager.BottomBarMessage(
                    title = resources.getString(R.string.prompt_title_leaveChat, group.title),
                    subtitle = resources.getString(R.string.prompt_description_leavePrivateGroup),
                    actions = listOf(
                        BottomBarAction(text = resources.getString(R.string.action_leaveGroup)) {
                            dispatchEvent(Event.PrivateLeaveConfirmed)
                        }
                    ),
                    showCancel = true,
                    showClose = false,
                    type = BottomBarManager.BottomBarMessageType.ERROR,
                )
                privateLeavePrompt = prompt.id
                BottomBarManager.showMessage(prompt)
            }
            .launchIn(viewModelScope)

        // A private group's request, as LobbyRequests keeps it. Observed so a cancel elsewhere, or a
        // refresh that finds the request answered, puts Request to Join back.
        stateFlow.mapNotNull { it.chatId }
            .distinctUntilChanged()
            .flatMapLatest { chatId -> lobbyRequests.observe().map { it[chatId] } }
            .distinctUntilChanged()
            .onEach { dispatchEvent(Event.OnLobbyRequestResolved(it)) }
            .launchIn(viewModelScope)

        // A private group's request line names its host; only the creator's id travels with the
        // metadata, so the name comes from the profiles the transcript also reads.
        stateFlow.map { (it.subject as? ChatSubject.Group)?.takeIf { group -> group.isPrivate }?.creator }
            .distinctUntilChanged()
            .flatMapLatest { creator ->
                if (creator == null) {
                    flowOf(null)
                } else {
                    chatCoordinator.requestSenderProfile(creator)
                    chatCoordinator.observeSenderProfiles().map { profiles ->
                        profiles[creator.hexEncodedString()]?.let { profile ->
                            profile.displayName.takeIf { it.isNotBlank() } ?: profile.username
                        }
                    }
                }
            }
            .distinctUntilChanged()
            .onEach { dispatchEvent(Event.OnHostNameResolved(it)) }
            .launchIn(viewModelScope)

        // The host's side of a private group: its lobby, kept by HostLobbies and loaded whenever the
        // viewer turns out to be the creator, so the profile card and the in-chat anchor have it.
        stateFlow.map { state ->
            (state.subject as? ChatSubject.Group)
                ?.takeIf { it.isPrivate && it.creator != null && it.creator == userManager.accountId }
                ?.chatId
        }
            .distinctUntilChanged()
            .flatMapLatest { chatId ->
                if (chatId == null) {
                    flowOf(Event.OnJoinRequestsResolved(isHost = false, members = emptyList()))
                } else {
                    viewModelScope.launch { hostLobbies.load(chatId) }
                    hostLobbies.state.map { Event.OnJoinRequestsResolved(isHost = true, members = it[chatId].orEmpty()) }
                }
            }
            .distinctUntilChanged()
            .onEach { dispatchEvent(it) }
            .launchIn(viewModelScope)

        // A private group's roster, for its members only (GetRoster is denied to a requester).
        // Loaded when the viewer turns out to be a member and again each time the profile or the
        // Members list opens; RosterUpdate keeps it current in between.
        stateFlow.map { state ->
            (state.subject as? ChatSubject.Group)
                ?.takeIf { it.isPrivate && it.isMember == true }
                ?.let { it.chatId to it.creator }
        }
            .distinctUntilChanged()
            .flatMapLatest { group ->
                if (group == null) {
                    flowOf(Event.OnMembersResolved(emptyList()))
                } else {
                    val (chatId, creator) = group
                    viewModelScope.launch {
                        groupRosters.load(chatId)
                            .onFailure { trace("failed to load roster - ${it.localizedMessage}") }
                    }
                    groupRosters.state.map {
                        Event.OnMembersResolved(privateGroupMembers(it[chatId].orEmpty(), creator))
                    }
                }
            }
            .distinctUntilChanged()
            .onEach { dispatchEvent(it) }
            .launchIn(viewModelScope)

        // Until roster reads open (GetRoster off, SampleChatters DENIED for a private group), the
        // grid draws who this device knows: the creator, the viewer and everyone who has posted.
        stateFlow.map { state ->
            (state.subject as? ChatSubject.Group)
                ?.takeIf { it.isPrivate && it.isMember == true }
                ?.let { it.chatId to it.creator }
        }
            .distinctUntilChanged()
            .flatMapLatest { group ->
                if (group == null) {
                    flowOf(Event.OnKnownMembersResolved(emptyList()))
                } else {
                    val (chatId, creator) = group
                    val selfId = userManager.accountId
                    combine(
                        chatCoordinator.observeMessages(chatId).map(::postersNewestFirst).distinctUntilChanged(),
                        senderProfiles.filterNotNull(),
                    ) { posters, profiles ->
                        (listOfNotNull(creator, selfId) + posters)
                            .filter { profiles[it.hexEncodedString()] == null }
                            .forEach(chatCoordinator::requestSenderProfile)
                        Event.OnKnownMembersResolved(knownPrivateGroupMembers(creator, selfId, posters, profiles))
                    }
                }
            }
            .distinctUntilChanged()
            .onEach { dispatchEvent(it) }
            .launchIn(viewModelScope)

        merge(
            eventFlow.filterIsInstance<Event.GroupProfileOpened>(),
            eventFlow.filterIsInstance<Event.MembersOpened>(),
        ).onEach {
            val group = stateFlow.value.subject as? ChatSubject.Group ?: return@onEach
            if (group.isPrivate && group.isMember == true) groupRosters.load(group.chatId)
        }.launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.JoinRequestsOpened>()
            .onEach {
                val chatId = stateFlow.value.chatId ?: return@onEach
                if (stateFlow.value.isLobbyHost) hostLobbies.load(chatId)
            }
            .launchIn(viewModelScope)

        // Each row's call runs on its own, so one slow Approve does not hold up the rest.
        eventFlow.filterIsInstance<Event.ApproveJoinRequest>()
            .onEach { event ->
                val chatId = stateFlow.value.chatId ?: return@onEach
                val userId = event.member.userProfile.userId ?: return@onEach
                if (userId in stateFlow.value.joinRequestCalls) return@onEach
                dispatchEvent(Event.JoinRequestCallChanged(userId, JoinRequestCall.Approve))
                viewModelScope.launch {
                    hostLobbies.approve(chatId, event.member).also {
                        analytics.trackJoinRequestApproved(it)
                    }.onFailure {
                        trace("failed to admit lobby member - ${it.localizedMessage}")
                        BottomBarManager.showError(
                            title = resources.getString(R.string.error_title_failedToApproveJoinRequest),
                            message = resources.getString(R.string.error_description_failedToApproveJoinRequest),
                        )
                    }
                    dispatchEvent(Event.JoinRequestCallChanged(userId, null))
                }
            }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.DenyJoinRequest>()
            .onEach { event ->
                val chatId = stateFlow.value.chatId ?: return@onEach
                val userId = event.member.userProfile.userId ?: return@onEach
                if (userId in stateFlow.value.joinRequestCalls) return@onEach
                dispatchEvent(Event.JoinRequestCallChanged(userId, JoinRequestCall.Deny))
                viewModelScope.launch {
                    hostLobbies.deny(chatId, userId).also {
                        analytics.trackJoinRequestDenied(it)
                    }.onFailure {
                        trace("failed to deny lobby member - ${it.localizedMessage}")
                        BottomBarManager.showError(
                            title = resources.getString(R.string.error_title_failedToDenyJoinRequest),
                            message = resources.getString(R.string.error_description_failedToDenyJoinRequest),
                        )
                    }
                    dispatchEvent(Event.JoinRequestCallChanged(userId, null))
                }
            }
            .launchIn(viewModelScope)

        // No push says a request was answered, so the profile asks each time it comes up.
        eventFlow.filterIsInstance<Event.GroupProfileOpened>()
            .onEach {
                val group = stateFlow.value.subject as? ChatSubject.Group ?: return@onEach
                if (group.isPrivate && group.isMember != true) lobbyRequests.refresh(listOf(group.chatId))
            }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.RequestToJoin>()
            .onEach {
                val group = stateFlow.value.subject as? ChatSubject.Group ?: return@onEach
                if (stateFlow.value.lobbyCall != null) return@onEach
                dispatchEvent(Event.LobbyCallChanged(LobbyCall.Request))
                lobbyRequests.request(group.chatId).onFailure { error ->
                    trace("failed to enter lobby - ${error.localizedMessage}")
                    showLobbyError(group, error)
                }
                dispatchEvent(Event.LobbyCallChanged(null))
            }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.CancelJoinRequest>()
            .onEach {
                val chatId = stateFlow.value.chatId ?: return@onEach
                if (stateFlow.value.lobbyCall != null) return@onEach
                dispatchEvent(Event.LobbyCallChanged(LobbyCall.Cancel))
                lobbyRequests.cancel(chatId).onFailure {
                    trace("failed to leave lobby - ${it.localizedMessage}")
                    BottomBarManager.showError(
                        title = resources.getString(R.string.error_title_failedToCancelJoinRequest),
                        message = resources.getString(R.string.error_description_failedToCancelJoinRequest),
                    )
                }
                dispatchEvent(Event.LobbyCallChanged(null))
            }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.LeaveConfirmed>()
            .onEach {
                val chatId = stateFlow.value.chatId ?: return@onEach
                val memberCount = (stateFlow.value.subject as? ChatSubject.Group)?.memberCount?.toInt() ?: 0
                // `leave` clears the membership locally before the call, so the gate is back in
                // place by the time the profile closes — the same single source the join reads.
                chatCoordinator.leave(chatId)
                    .also { analytics.trackLeft(memberCount, it) }
                    .onSuccess { dispatchEvent(Event.LeftChat) }
                    .onFailure {
                        trace("failed to leave chat - ${it.localizedMessage}")
                        dispatchEvent(Event.LeaveFailed)
                        BottomBarManager.showError(
                            title = resources.getString(R.string.error_title_failedToLeave),
                            message = resources.getString(R.string.error_description_failedToLeave),
                        )
                    }
            }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.PrivateLeaveConfirmed>()
            .onEach {
                if (privateLeaveInFlight) return@onEach
                val chatId = stateFlow.value.chatId
                if (chatId == null) {
                    dispatchEvent(Event.PrivateLeaveResolved(succeeded = false))
                    return@onEach
                }
                privateLeaveInFlight = true
                val memberCount = (stateFlow.value.subject as? ChatSubject.Group)?.memberCount?.toInt() ?: 0
                // Off the collector, so a second confirmation is dropped by the flag now rather than
                // queued behind the call and sent again once it fails.
                viewModelScope.launch {
                    val result = chatCoordinator.leave(chatId).also { analytics.trackLeft(memberCount, it) }
                    privateLeaveInFlight = false
                    result
                        .onSuccess { dispatchEvent(Event.PrivateLeaveResolved(succeeded = true)) }
                        .onFailure {
                            trace("failed to leave chat - ${it.localizedMessage}")
                            dispatchEvent(Event.PrivateLeaveResolved(succeeded = false))
                            BottomBarManager.showError(
                                title = resources.getString(R.string.error_title_failedToLeave),
                                message = resources.getString(R.string.error_description_failedToLeave),
                            )
                        }
                }
            }
            .launchIn(viewModelScope)

        // A bubble is what the UI has; a citation is what the composer needs, and building one
        // reads the stored message. A message this device never stored drops the request rather
        // than opening a strip with nothing in it.
        eventFlow.filterIsInstance<Event.ReplyRequested>()
            .onEach { event ->
                val chatId = stateFlow.value.chatId ?: return@onEach
                val stored = chatCoordinator.getMessage(chatId, event.bubble.messageId)
                    ?: return@onEach
                dispatchEvent(Event.ReplyToMessage(stored.toQuote()))
            }
            .launchIn(viewModelScope)

        // Resolving here rather than in the list keeps the read off the composition and gives the
        // walk a bound before it starts. See resolveJump for a message the device never stored.
        eventFlow.filterIsInstance<Event.JumpToMessage>()
            .onEach { event ->
                val chatId = stateFlow.value.chatId ?: return@onEach
                resolveJump(chatId, event.messageId)
            }
            .launchIn(viewModelScope)

        // A jump that can't land says so: a pin or a link to a message the server no longer
        // returns would otherwise be a tap that does nothing.
        eventFlow.filterIsInstance<Event.JumpUnreachable>()
            .onEach { toastController.showToast(R.string.title_messageUnreachable, replacePrevious = true) }
            .launchIn(viewModelScope)

        observePins()

        // Only distanceFromNewest, not resolveJump: an origin was on screen when its quote was
        // tapped, so one no longer stored has gone from the chat, and is skipped rather than fetched.
        eventFlow.filterIsInstance<Event.ReturnToOrigin>()
            .onEach {
                val state = stateFlow.value
                val chatId = state.chatId ?: return@onEach
                val landing = state.returnStack.returnLanding { chatCoordinator.distanceFromNewest(chatId, it) }
                dispatchEvent(Event.ReturnResolved(landing))
            }
            .launchIn(viewModelScope)

        // A message link's landing. Started here rather than dispatched as JumpToMessage: eventFlow
        // is replay-0 and the chat id is not known yet, so the request waits on the open instead.
        // Held until the gate settles (see State.messageLinkLanding). A withheld landing gives up
        // the open-at-message hold, but keeps listening: a viewer who buys in from the gate can
        // still be walked to the message.
        if (openAtMessageId != null) {
            stateFlow
                .mapNotNull { state ->
                    val chatId = state.chatId ?: return@mapNotNull null
                    state.messageLinkLanding?.let { chatId to it }
                }
                .distinctUntilChanged()
                .transformWhile { landing ->
                    emit(landing)
                    landing.second != MessageLinkLanding.Readable
                }
                .onEach { (chatId, landing) ->
                    when (landing) {
                        MessageLinkLanding.Readable -> {
                            gatedLandingMessage.value = null
                            dispatchEvent(Event.ReturnStackCleared)
                            resolveJump(chatId, openAtMessageId)
                        }
                        MessageLinkLanding.Withheld -> {
                            dispatchEvent(Event.JumpUnreachable)
                            // A group the viewer is outside of still shows the linked message
                            // itself, redacted as the server sees fit; nothing else is fetched.
                            val state = stateFlow.value
                            if (state.obscuresTranscript && !state.chatNotFound) {
                                chatCoordinator.peekMessage(chatId, openAtMessageId)
                                    .onSuccess { gatedLandingMessage.value = it }
                            }
                        }
                    }
                }
                .launchIn(viewModelScope)

            gatedLandingItems()
                .onEach { dispatchEvent(Event.GatedLandingChanged(it)) }
                .launchIn(viewModelScope)
        }
    }

    private fun initUnreadBoundaryObserver() {
        // Read once per chat id. The list holds read reporting until this lands, so the pointer
        // it reads is the one the viewer arrived with. Started from the essential half of init, so
        // the yield before the deferred half doesn't hold it.
        stateFlow.mapNotNull { it.chatId }
            .distinctUntilChanged()
            .onEach { chatId ->
                val boundary = chatCoordinator.resolveUnreadBoundary(chatId)
                val budget = (boundary as? UnreadBoundary.At)
                    ?.let { chatCoordinator.countMessagesAfter(chatId, it.readThrough) }
                    ?: 0
                dispatchEvent(Event.UnreadBoundaryResolved(boundary, budget))
            }
            // The list waits on this, and on main it queued behind the transcript's first frame.
            .flowOn(dispatchers.IO)
            .launchIn(viewModelScope)
    }

    /** Leaves edit mode, restoring the draft the edit interrupted. */
    private fun finishEditing(editing: EditingMessage) {
        stateFlow.value.chatInputState.setTextAndPlaceCursorAtEnd(editing.stashedDraft)
        dispatchEvent(Event.EditingEnded)
    }

    /**
     * Drives the mention picker from the composer's text and cursor.
     *
     * Each change works out the `@` word at the cursor and searches the roster for it; a new word
     * cancels the search still running for the last one. No word (whitespace typed, the cursor
     * moved off it, the `@` deleted, the text sent) closes the picker. Groups only, and only while
     * the viewer has a composer to type in.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun initMentionPicker() {
        // Once per visit, the first time the picker opens: that starts the composing session, which
        // fetches the group's mention pool.
        var refreshed = false
        // Bumped when that refresh lands, so the open word searches again and new joiners show
        // without another keystroke.
        val refreshes = MutableStateFlow(0)
        val eligible = stateFlow
            .map { it.chatType == ChatType.GROUP && !it.isAnonymous && !it.replacesComposer }
            .distinctUntilChanged()
        val word = snapshotFlow {
            val input = stateFlow.value.chatInputState
            activeMentionToken(input.text, input.selection)?.text
        }
        combine(eligible, word, refreshes) { canMention, query, refresh ->
            query.takeIf { canMention } to refresh
        }
            .distinctUntilChanged()
            .mapLatest { (query, _) ->
                val chatId = stateFlow.value.chatId
                if (query == null || chatId == null) return@mapLatest emptyList()
                if (!refreshed) {
                    refreshed = true
                    viewModelScope.launch {
                        runCatching { rosterSearch.refresh(chatId) }
                            .onSuccess { refreshes.update { it + 1 } }
                    }
                }
                rosterSearch.search(chatId, query).mentionable()
            }
            .distinctUntilChanged()
            .onEach { dispatchEvent(Event.OnMentionSuggestions(it)) }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.PickMention>()
            .onEach { event ->
                val username = event.match.username?.takeIf { it.isNotBlank() } ?: return@onEach
                val input = stateFlow.value.chatInputState
                val token = activeMentionToken(input.text, input.selection) ?: return@onEach
                val (text, cursor) = insertMention(input.text.toString(), token, username)
                input.edit {
                    replace(0, length, text)
                    selection = TextRange(cursor)
                }
            }
            .launchIn(viewModelScope)
    }

    private fun stagePhotos(
        uris: List<Uri>,
        captured: Boolean,
        chatId: ChatId? = stateFlow.value.chatId,
    ) {
        // A pending DM keeps its photos local until the first send creates the chat.
        val local = chatId == null && stateFlow.value.pending?.takesFirstContent == true
        if (chatId == null && !local) return
        if (stateFlow.value.editing != null) return
        val room = MAX_STAGED_PHOTOS - stateFlow.value.stagedPhotos.size
        uris.take(room.coerceAtLeast(0)).forEach { uri ->
            val id = if (chatId != null) mediaUploads.stage(chatId, uri) else stageLocalPhoto(uri)
            if (captured) uri.path?.let { captureFiles[id] = File(it) }
            dispatchEvent(Event.PhotoStaged(StagedPhoto(id, uri)))
        }
        // Anything over the limit is not staged, and a camera file for it has no use.
        if (captured) uris.drop(room.coerceAtLeast(0)).forEach { it.path?.let { path -> File(path).delete() } }
    }

    private fun initPhotoHandlers() {
        eventFlow.filterIsInstance<Event.StagePhotos>()
            .onEach { event -> stagePhotos(event.uris, event.captured) }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.CaptureStarted>()
            .onEach { event ->
                val chatId = stateFlow.value.chatId
                val ready = CompletableDeferred<Boolean>()
                val local = chatId == null && stateFlow.value.pending?.takesFirstContent == true
                val canStage = (chatId != null || local) && stateFlow.value.editing == null &&
                    stateFlow.value.stagedPhotos.size < MAX_STAGED_PHOTOS
                if (!canStage) {
                    pendingCaptures[event.uri] = null to ready
                    return@onEach
                }
                val id = if (chatId != null) mediaUploads.stage(chatId, event.uri, ready) else stageLocalPhoto(event.uri, ready)
                event.uri.path?.let { captureFiles[id] = File(it) }
                pendingCaptures[event.uri] = id to ready
                dispatchEvent(Event.PhotoStaged(StagedPhoto(id, event.uri, event.preview)))
            }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.CaptureFinished>()
            .onEach { event ->
                val (id, ready) = pendingCaptures.remove(event.uri) ?: return@onEach
                ready.complete(event.saved)
                val staged = id != null && stateFlow.value.stagedPhotos.any { it.id == id }
                when {
                    // Not staged (no room), or removed while it was being written: nothing uses it.
                    !staged -> event.uri.path?.let { File(it).delete() }
                    !event.saved -> dispatchEvent(Event.RemovePhoto(id!!))
                }
            }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.RemovePhoto>()
            .onEach { event ->
                localPhotos.remove(event.id)
                mediaUploads.remove(event.id)
                captureFiles.remove(event.id)?.delete()
            }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.RetryPhoto>()
            .onEach { event -> mediaUploads.retry(event.id) }
            .launchIn(viewModelScope)

        mediaUploads.allStates
            .onEach { states ->
                dispatchEvent(Event.UploadStatesChanged(states))
                // Past encoding the app holds its own copy, so the camera's can go.
                captureFiles.entries.removeAll { (id, file) ->
                    val encoded = when (states[id]) {
                        is ChatMediaUploadState.Uploading,
                        is ChatMediaUploadState.Processing,
                        is ChatMediaUploadState.Uploaded -> true
                        else -> false
                    }
                    if (encoded) file.delete()
                    encoded
                }
            }
            .launchIn(viewModelScope)
    }

    /** The invites offered to people this chat's messages @mention who aren't in the group. */
    val mentionInvites: MentionInviteOffers? = mentionInviteServices?.let { factory ->
        MentionInviteOffers(
            services = factory.create(
                lookUpUser = { linkCardResolver.lookUpUser(it) },
                onAddMoney = {
                    // The deposit takes the screen, so whatever was waiting to be offered goes.
                    mentionInvites?.leave()
                    dispatchEvent(Event.PresentDepositOptions)
                },
                worker = dispatchers.Default,
            ),
            ledger = mentionInviteLedger,
            scope = viewModelScope,
            worker = dispatchers.Default,
        )
    }

    /** Null outside a group. */
    private fun mentionInviteChat(state: State): MentionInviteChat? {
        val group = state.subject as? ChatSubject.Group ?: return null
        return MentionInviteChat(
            id = group.chatId,
            isGroup = true,
            isPrivate = group.isPrivate,
            canInvite = state.viewerState?.permissions?.canInvite == true,
        )
    }

    private fun initSendHandlers() {
        composerLinkPreview?.let { preview ->
            stateFlow.mapNotNull { it.chatId }
                .distinctUntilChanged()
                .onEach { chatId ->
                    coroutineScope {
                        // An edit keeps the message's own preview, so its text builds none.
                        val draft = combine(
                            snapshotFlow { stateFlow.value.chatInputState.text.toString() },
                            stateFlow.map { it.editing != null }.distinctUntilChanged(),
                        ) { text, editing -> if (editing) "" else text }
                        preview.bind(this, chatId, draft)
                    }
                }
                .launchIn(viewModelScope)
            preview.state
                .onEach { dispatchEvent(Event.ComposerLinkChanged(it)) }
                .launchIn(viewModelScope)
            eventFlow.filterIsInstance<Event.RemoveLinkPreview>()
                .onEach { preview.dismiss() }
                .launchIn(viewModelScope)
        }

        // Send text message
        eventFlow.filterIsInstance<Event.SendMessage>()
            .onEach {
                // A DM with no chat yet sends through its own path: the first send resolves or creates it.
                if (stateFlow.value.pending != null) {
                    sendPendingDm()
                    return@onEach
                }
                val textToSend = stateFlow.value.chatInputState.text.toString()
                val chatId = stateFlow.value.chatId ?: return@onEach
                val photos = stateFlow.value.composerPhotos
                if (!stateFlow.value.canSendComposer(hasText = textToSend.isNotBlank())) return@onEach
                val chatType = stateFlow.value.chatType
                // Read here, not in the reducer: the reply strip comes down with the draft, and
                // both are the composer emptying itself once the message is on its way.
                val replyToMessageId = stateFlow.value.replyingTo?.messageId

                // Taken before the draft empties, which would otherwise drop it.
                val linkPreview = composerLinkPreview?.take(textToSend)

                stateFlow.value.chatInputState.setTextAndPlaceCursorAtEnd("")
                if (replyToMessageId != null) dispatchEvent(Event.CancelReply)
                // The chips leave the composer now; the send owns them from here, and they come
                // back below if it is refused.
                if (photos.isNotEmpty()) dispatchEvent(Event.PhotosSent(photos.map { it.id }.toSet()))
                // Now, not on delivery: the text is in the pending message from here on, and a
                // send that fails leaves a "Not sent" bubble with a retry, which is the
                // transcript's own record of it. Restoring a draft as well would duplicate it.
                chatDraftStore.saveInBackground(chatId, ChatDraftSnapshot.Empty)

                // Reserve the order before launching. Captions and retries never offer invites.
                val offerInvites = if (photos.isEmpty()) {
                    mentionInviteChat(stateFlow.value)?.let { mentionInvites?.messageSending(textToSend, it) }
                } else null

                viewModelScope.launch {
                    val sent = if (photos.isEmpty()) {
                        var delivered = false
                        try {
                            chatCoordinator.sendMessage(chatId, textToSend, replyToMessageId, linkPreview = linkPreview)
                                .also { delivered = it.isSuccess }
                        } finally {
                            offerInvites?.invoke(delivered)
                        }
                    } else if (linkPreview == null) {
                        chatCoordinator.sendMedia(chatId, photos.map { it.id }, textToSend.trim(), replyToMessageId)
                            .onFailure { dispatchEvent(Event.PhotosRestored(photos)) }
                    } else {
                        // A caption carries no preview, so the text follows the photos as its own
                        // message. The reply goes on the photos, and the text goes either way.
                        chatCoordinator.sendMedia(chatId, photos.map { it.id }, "", replyToMessageId)
                            .onFailure { dispatchEvent(Event.PhotosRestored(photos)) }
                        chatCoordinator.sendMessage(chatId, textToSend, null, linkPreview = linkPreview)
                    }
                    sent
                        .onSuccess {
                            dispatchEvent(Event.OwnMessageSent)
                            trace("message sent successfully")
                            analytics.track(ChatEvents.sentMessage(chatType.analytics, null))
                        }
                        .onFailure { cause ->
                            trace("message failed to send - ${cause.localizedMessage}")
                            analytics.track(ChatEvents.sentMessage(chatType.analytics, cause.analytics))
                        }
                }
            }
            .flowOn(Dispatchers.Main.immediate)
            .launchIn(viewModelScope)

        // Retry a failed message
        eventFlow.filterIsInstance<Event.RetryMessage>()
            .onEach { (pendingClientIdHex, content) ->
                val chatId = stateFlow.value.chatId ?: return@onEach
                val pendingId = pendingClientIdHex ?: return@onEach

                BottomBarManager.showInfo(
                    title = resources.getString(R.string.title_messageNotSent),
                    message = resources.getString(R.string.description_messageNotSent),
                    actions = listOf(
                        BottomBarAction(
                            text = resources.getString(R.string.action_retry),
                        ) {
                            viewModelScope.launch {
                                if (content.photoBody() != null) {
                                    chatCoordinator.retryMedia(chatId, pendingId)
                                        .onSuccess {
                                            dispatchEvent(Event.OwnMessageSent)
                                            trace("retry photo sent successfully")
                                        }
                                        .onFailure { trace("retry photo failed - ${it.localizedMessage}") }
                                } else {
                                    chatCoordinator.retryMessage(chatId, pendingId, listOf(content))
                                        .onSuccess {
                                            dispatchEvent(Event.OwnMessageSent)
                                            trace("retry message sent successfully")
                                        }
                                        .onFailure { trace("retry message failed - ${it.localizedMessage}") }
                                }
                            }
                        },
                    ),
                    showCancel = true,
                )
            }
            .launchIn(viewModelScope)

        // confirmation of amount and checks
        eventFlow.filterIsInstance<Event.OnConfirmRequested>()
            .onEach { onConfirmRequested() }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.OnSendCash>()
            // Contact DMs and tip DMs send to whichever participant backs the chat; a group has no
            // participant and sends a cash link instead. The final send branches on that type (see
            // Event.OnSendRequested).
            // A DM that exists only on this device pays through the same amount flow; the chat is
            // resolved or started only when the amount is finally confirmed. It never offers Request Money.
            .filter { stateFlow.value.pending?.takesFirstContent != false }
            .filter { stateFlow.value.participant != null || stateFlow.value.chatType == ChatType.GROUP }
            .onEach {
                if (stateFlow.value.pending != null) {
                    startSend()
                    return@onEach
                }
                // A private group can also ask its members for money, so the button offers both.
                // Only sending spends anything, so only sending runs the balance gate.
                val state = stateFlow.value
                when {
                    state.sendsToMembers -> dispatchEvent(Event.ShowMoneyMenu)
                    state.offersDmRequest -> {
                        val chatId = state.chatId
                        if (chatId != null && chatCoordinator.canSealDm(chatId)) {
                            presentDmMoneyActions(dmCounterpartFirstName())
                        } else {
                            startSend()
                        }
                    }
                    else -> startSend()
                }
            }.launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.OnMoneyMenuSend>()
            .onEach { startSend() }
            .launchIn(viewModelScope)

        observeGroupSend()

        eventFlow
            .filterIsInstance<Event.PresentDepositOptions>()
            .onEach {
                // Add Money from a modal over the confirm sheet: close it, then open the deposit.
                closeGroupSendConfirm()
                startChattingPayer.depositRoute()?.let { route ->
                    dispatchEvent(Event.OpenScreen(route))
                }
            }.launchIn(viewModelScope)

        // Send cash. The transfer itself is delegated by chat type: a contact DM pays a phone
        // number (contact metadata), a tip DM pays a user id (tip metadata). Both delegates resolve
        // the recipient, transfer, debit the local balance, and sync the feed. A group funds a cash
        // link and posts it (ChatCashLinks). This handler owns the shared amount verification, send
        // state, analytics, and error UI.
        eventFlow.filterIsInstance<Event.OnSendRequested>()
            .onEach { (amount, token) ->
                viewModelScope.launch {
                    // The swipe control re-arms on its own clock, so a second confirm can land
                    // while the first send is in flight. Nothing suspends between this check and
                    // the loading state below, so the second one sees it.
                    if (!stateFlow.value.sendProgress.isIdle) return@launch
                    // A pending DM's first cash shares one in-flight slot with its text and photos,
                    // so a second confirm can't start a second chat or transfer.
                    val firstCashDm = pendingDm?.takeIf { it.fromTray }
                    if (firstCashDm != null) {
                        if (stateFlow.value.pending?.locked == true) return@launch
                        if (!firstSendInFlight.compareAndSet(false, true)) return@launch
                        this.coroutineContext[Job]?.invokeOnCompletion { firstSendInFlight.set(false) }
                    }
                    val owner = userManager.accountCluster ?: return@launch
                    val rate = exchange.preferredRate

                    dispatchEvent(Event.SendStateUpdated(loading = true))

                    val source = owner.withTimelockForToken(token)

                    val balance = tokenCoordinator.balanceForToken(token)

                    val verifiedFiat = verifiedFiatCalculator.compute(
                        amount = amount,
                        token = token,
                        balance = balance,
                        rate = rate,
                    ).getOrElse { error ->
                        dispatchEvent(Event.SendStateUpdated())
                        val (title, message) = when (error) {
                            is ComputeVerifiedFiatError.AmountBelowMinimum -> {
                                R.string.error_title_amountTooSmall to R.string.error_description_amountTooSmall
                            }
                            else -> {
                                R.string.error_title_staleRates to R.string.error_description_staleRates
                            }
                        }
                        BottomBarManager.showAlert(
                            title = resources.getString(title),
                            message = resources.getString(message),
                        )
                        return@launch
                    }

                    // A first cash starts a chat on the strength of this price, so it needs the
                    // calculator's proof. USDF can price without one; that is not enough here.
                    // A launchpad token also needs the signed reserve: without it the calculator
                    // priced from the cached supply, which the server can reject after StartChat.
                    val proof = verifiedFiat.verifiedState
                    val unproven = proof == null ||
                        (token.address != Mint.usdf && proof.reserveSupplyFromBonding == null)
                    if (firstCashDm != null && unproven) {
                        dispatchEvent(Event.SendStateUpdated())
                        BottomBarManager.showAlert(
                            title = resources.getString(R.string.error_title_staleRates),
                            message = resources.getString(R.string.error_description_staleRates),
                        )
                        return@launch
                    }

                    val chatId = stateFlow.value.chatId
                    val participant = stateFlow.value.participant

                    var firstCash: FirstCash? = null
                    val result = if (firstCashDm != null) {
                        // The recipient comes from the route, not from the seeded participant.
                        firstCashIntoPendingDm(firstCashDm, verifiedFiat, token, source)
                            .also { firstCash = it }
                            .result
                    } else when (participant) {
                        is ChatParticipant.Contact -> contactPaymentDelegate.send(
                            contact = participant.contact,
                            chatId = chatId,
                            verifiedFiat = verifiedFiat,
                            token = token,
                            source = source,
                        )
                        is ChatParticipant.TipUser -> tipPaymentDelegate.send(
                            userId = participant.userId,
                            verifiedFiat = verifiedFiat,
                            token = token,
                            source = source,
                            origin = TipOrigin.CHAT,
                            action = TipAction.SEND,
                        )
                        // A group has no one participant to pay, so the cash goes in as a link
                        // that the first member to tap claims.
                        null -> {
                            if (chatId == null || stateFlow.value.chatType != ChatType.GROUP) {
                                dispatchEvent(Event.SendStateUpdated())
                                return@launch
                            }
                            chatCashLinks.sendToChat(
                                chatId = chatId,
                                amount = verifiedFiat,
                                token = token,
                                owner = owner,
                            )
                        }
                    }

                    // Report what was sent. A group's send is a cash link; every other send from
                    // this screen is a plain cash send. The tip that opens a DM is paid from the
                    // profile, not here.
                    val isCashLink = firstCashDm == null && participant == null
                    val sentAmount = verifiedFiat.localFiat.analytics
                    val dmRecipientId = firstCashDm?.recipient ?: (participant as? ChatParticipant.TipUser)?.userId
                    val dmChatId = if (dmRecipientId != null) {
                        firstCash?.chat
                            ?: (result.getOrNull() as? ChatId)
                            ?: chatId
                            ?: chatCoordinator.generateChatId(dmRecipientId).getOrNull()
                    } else {
                        null
                    }
                    val trackSend = { state: AnalyticsState, error: String? ->
                        val legacyEvent = when {
                            isCashLink -> TransferEvents.sendCashLink(state, sentAmount, CashLinkChoice.GROUP_CHAT, null, error)
                            else -> TransferEvents.sentCash(state, sentAmount, error, SendContext.DIRECT)
                        }
                        analytics.track(legacyEvent)
                        if (dmRecipientId != null && dmChatId != null) {
                            analytics.track(
                                DMSendEvents.sent(
                                    recipientId = dmRecipientId.analyticsId,
                                    chatId = dmChatId.analyticsId,
                                    sendBack = false,
                                    state = state,
                                    amount = sentAmount,
                                    error = error,
                                )
                            )
                        }
                    }

                    result.onSuccess {
                        holdPaymentSuccess(
                            show = { dispatchEvent(Event.SendStateUpdated(success = true)) },
                            release = {
                                trackSend(AnalyticsState.SUCCESS, null)
                                dispatchEvent(
                                    Dispatchers.Main,
                                    Event.SendComplete(verifiedFiat.localFiat.nativeAmount)
                                )
                                // The cash is in: now the entry becomes the real DM.
                                firstCash?.chat?.let { started ->
                                    dispatchEvent(
                                        Dispatchers.Main,
                                        Event.PendingDmChanged(PendingDmStart.State.Started, startedChatId = started),
                                    )
                                }
                            },
                        )
                    }.onFailure { cause ->
                        dispatchEvent(Event.SendStateUpdated())
                        trackSend(AnalyticsState.FAILURE, cause.analytics)
                        // A transfer that was tried and has no definite answer may still have
                        // landed, so the viewer goes to the real DM to see it, with no failure
                        // prompt inviting a second send: the DM shows whether the cash arrived.
                        // A transfer the server refused moved nothing, and a send stopped before
                        // the transfer moved nothing either: both stay in the composer with the
                        // chat kept and say the send failed, and neither is retried here.
                        val attempted = firstCash?.takeIf { it.attempted }
                        val ambiguous = attempted?.takeIf { !cause.refusedByServer }?.chat
                        if (attempted != null && ambiguous == null) pendingStart?.release(failed = false)
                        if (ambiguous != null) {
                            dispatchEvent(
                                Dispatchers.Main,
                                Event.PendingDmChanged(PendingDmStart.State.Started, startedChatId = ambiguous),
                            )
                        } else {
                            BottomBarManager.showError(
                                title = resources.getString(R.string.error_title_cashFailedToSend),
                                message = resources.getString(R.string.error_description_cashFailedToSend),
                            )
                        }
                    }
                }
            }.launchIn(viewModelScope)
    }

    /**
     * What the composer would leave behind if this screen went away right now.
     *
     * An in-progress edit contributes the new-message draft it displaced rather than the edit
     * body, so a chat left mid-edit reopens in new-message mode with the user's own words — the
     * same place cancelling the edit would have put them.
     */
    private fun draftSnapshot(): ChatDraftSnapshot {
        val state = stateFlow.value
        return chatDraftOf(
            composerText = state.chatInputState.text.toString(),
            replyTarget = state.replyingTo?.toDraftReply(),
            editStash = state.editing?.stashedDraft,
        )
    }

    /** Writes off [viewModelScope], which is already cancelled by the time [onCleared] runs. */
    private fun flushDraft() {
        val chatId = stateFlow.value.chatId ?: return
        chatDraftStore.saveInBackground(chatId, draftSnapshot())
    }

    @OptIn(FlowPreview::class)
    private fun initDraftHandlers() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(draftFlushObserver)

        // The composer text lives in a TextFieldState, so it never re-emits through stateFlow and
        // needs its own snapshot subscription; the reply strip and the edit stash do come from
        // state. Debounced to keep a database write off the keystroke path — the flushes are what
        // cover the cases a debounce would lose.
        combine(
            snapshotFlow { stateFlow.value.chatInputState.text.toString() },
            stateFlow.map { it.replyingTo }.distinctUntilChanged(),
            stateFlow.map { it.editing }.distinctUntilChanged(),
        ) { _, _, _ -> }
            .drop(1) // the empty composer the screen opens with, before a restore can have run
            .debounce(DRAFT_WRITE_DEBOUNCE)
            .onEach {
                val chatId = stateFlow.value.chatId ?: return@onEach
                chatDraftStore.save(chatId, draftSnapshot())
            }
            .launchIn(viewModelScope)
    }

    /**
     * Puts back what was left in this chat. Silent by design: the text and the reply strip return,
     * focus and the keyboard do not.
     */
    private suspend fun restoreDraft(chatId: ChatId) {
        val draft = chatDraftStore.load(chatId) ?: return
        // The composer is live while the draft loads. Whatever the viewer put into it in that time
        // is newer than the draft, so the draft's text and reply both stay out. Pre-filling writes
        // to the live TextFieldState, so the check and the write run together on the main thread.
        val restored = withContext(Dispatchers.Main.immediate) {
            if (!composerUntouched(includeText = true)) return@withContext false
            stateFlow.value.chatInputState.setTextAndPlaceCursorAtEnd(draft.text)
            true
        }
        if (!restored) return
        val reply = draft.replyTarget ?: return
        // The stored copy keeps a photo's words only. When the cited message is already on this
        // device its quote is rebuilt from it, so the strip gets the thumbnail back.
        val quote = runCatching { chatCoordinator.getMessage(chatId, reply.messageId) }.getOrNull()
            ?.takeIf { it.content.firstOrNull() is MessageContent.Media }
            ?.toQuote()
            ?: reply.toChatQuote()
        // The lookup above suspends too, so a reply or an edit started meanwhile wins over this one.
        if (!composerUntouched(includeText = false)) return
        dispatchEvent(Event.ReplyToMessage(quote))
    }

    /** No reply or edit in progress, and, with [includeText], nothing typed. */
    private fun composerUntouched(includeText: Boolean): Boolean {
        val state = stateFlow.value
        if (state.replyingTo != null || state.editing != null) return false
        return !includeText || state.chatInputState.text.isEmpty()
    }

    override fun onCleared() {
        cleared = true
        ProcessLifecycleOwner.get().lifecycle.removeObserver(draftFlushObserver)
        flushDraft()
        // This chat's claim only, not whatever is active now: opening a chat directly from
        // another one disposes this entry after the incoming one has claimed the chat, so an
        // unconditional clear would silence the chat the user just opened.
        chatCoordinator.clearActiveChat(stateFlow.value.chatId)
        mentionInvites?.close()
        linkCardResolver.dispose()
        // Photos staged but never sent are not worth keeping upload state for. Sent ones have left
        // this list already and belong to the send.
        stateFlow.value.stagedPhotos.forEach {
            mediaUploads.remove(it.id)
            captureFiles.remove(it.id)?.delete()
        }
        // The rest belong to sent photos still on their way through encoding. The watcher in
        // initPhotoHandlers dies with this screen, so the uploads, which outlive it, delete them.
        captureFiles.forEach { (id, file) -> mediaUploads.afterEncoded(id) { file.delete() } }
        captureFiles.clear()
        // A shot still being written can no longer report here, so its upload would wait forever.
        // It fails retryably instead; a retry reads the file as the camera left it.
        pendingCaptures.values.forEach { (_, ready) -> ready.complete(false) }
        pendingCaptures.clear()
    }

    /** The counterpart's first name for the DM sheet's and the request flow's copy. */
    fun dmCounterpartFirstName(): String = counterpartFirstName(
        name = stateFlow.value.participant?.name,
        fallbackName = resources.getString(R.string.title_unnamedUser),
    )

    /** Request Money, then Send Money, with the tip DM counterpart's first name in each subtitle. */
    private fun presentDmMoneyActions(firstName: String) {
        BottomBarManager.showMessage(
            title = "",
            actions = listOf(
                bottomBarCardAction(
                    title = resources.getString(R.string.action_requestMoney),
                    subtitle = resources.getString(R.string.subtitle_requestMoney_dm, firstName),
                    iconRes = R.drawable.ic_menu_deposit,
                    testTag = "money_action_request",
                    onClick = { dispatchEvent(Event.NavigateToRequestMoney) },
                ),
                bottomBarCardAction(
                    title = resources.getString(R.string.action_sendMoney),
                    subtitle = resources.getString(R.string.subtitle_sendMoney_dm, firstName),
                    iconRes = R.drawable.ic_menu_withdraw,
                    testTag = "money_action_send",
                    onClick = { viewModelScope.launch { startSend() } },
                ),
            ),
        )
    }

    private suspend fun startSend() {
        if (!startChattingPayer.mayProceed(
                onAddMoney = { dispatchEvent(Event.PresentDepositOptions) },
                onDiscoverCurrencies = { dispatchEvent(Event.OpenScreen(AppRoute.Token.Discovery, asSheet = true)) },
            )
        ) {
            return
        }
        val toMembers = stateFlow.value.sendsToMembers
        amountStyleFlow.value = amountStyle(toMembers)
        dispatchEvent(
            Event.GroupSendUpdated(
                GroupSendState(viewerId = userManager.accountId).takeIf { toMembers }
            )
        )
        amountDelegate.reset()
        dispatchEvent(Event.NavigateToAmountEntry(toMembers))
    }

    /** Select People and the confirm sheet of a private group's send. See [GroupSendState]. */
    private fun observeGroupSend() {
        fun update(transform: (GroupSendState) -> GroupSendState?) {
            val current = stateFlow.value.groupSend ?: return
            dispatchEvent(Event.GroupSendUpdated(transform(current)))
        }

        eventFlow.filterIsInstance<Event.OnGroupSendMemberToggled>()
            .onEach { (member) ->
                val groupSend = stateFlow.value.groupSend ?: return@onEach
                val selected = groupSend.toggled(member)
                if (selected == null) {
                    BottomBarManager.showInfo(
                        title = resources.getString(R.string.title_groupSendMaxPeople),
                        message = resources.getString(R.string.description_groupSendMaxPeople),
                    )
                    return@onEach
                }
                update { it.copy(selected = selected) }
            }.launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.OnGroupSendBack>()
            .onEach {
                update {
                    when (it.stage) {
                        GroupSendState.Stage.Confirm -> it.copy(stage = GroupSendState.Stage.People)
                        else -> it.copy(stage = GroupSendState.Stage.Amount)
                    }
                }
            }.launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.OnGroupSendPeopleConfirmed>()
            .onEach {
                val groupSend = stateFlow.value.groupSend ?: return@onEach
                if (groupSend.selected.isEmpty()) return@onEach
                update { it.copy(stage = GroupSendState.Stage.Confirm) }
            }.launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.OnGroupSendRequested>()
            .onEach { sendToMembers() }
            .launchIn(viewModelScope)
    }

    /** What the group-send confirm sheet asks of this view model, in one place. */
    val groupSendSwipeActions = SwipePayActions(
        onConfirm = { dispatchEvent(Event.OnGroupSendRequested) },
        onDismiss = { dispatchEvent(Event.OnGroupSendBack) },
    )

    private fun sendToMembers() = viewModelScope.launch {
        // Same hold as the DM send: the swipe can confirm twice before loading reaches it.
        if (!stateFlow.value.sendProgress.isIdle) return@launch
        val groupSend = stateFlow.value.groupSend ?: return@launch
        val amount = groupSend.amount ?: return@launch
        val total = groupSend.total ?: return@launch
        if (groupSend.selected.isEmpty()) return@launch
        val chatId = stateFlow.value.chatId ?: return@launch
        val token = stateFlow.value.token ?: run {
            startChattingPayer.presentInsufficientBalance(
                onAddMoney = { dispatchEvent(Event.PresentDepositOptions) },
            )
            return@launch
        }
        val owner = userManager.accountCluster ?: return@launch
        // The sender pays the amount for each person checked. The confirm sheet can change the
        // token, so this is the only balance check.
        if (checkBalanceLimit(total)) return@launch

        dispatchEvent(Event.SendStateUpdated(loading = true))

        val result = groupSendPayments.send(
            chatId = chatId,
            recipients = groupSend.selected,
            amount = amount,
            token = token,
            source = owner.withTimelockForToken(token),
        )
        val chatKind = when (val subject = stateFlow.value.subject) {
            is ChatSubject.Group -> if (subject.isPrivate) ChatKind.PRIVATE_GROUP else ChatKind.COMMUNITY
            else -> ChatKind.PRIVATE_GROUP
        }

        result.onSuccess { intentId ->
            holdPaymentSuccess(
                show = { dispatchEvent(Event.SendStateUpdated(success = true)) },
                release = {
                    analytics.track(TransferEvents.sentCash(AnalyticsState.SUCCESS, total.analytics, null, SendContext.GROUP_SEND, groupSend.selected.size))
                    val groupSendId = intentId.analyticsId
                    val chatIdHex = chatId.analyticsId
                    analytics.track(
                        GroupSendEvents.sent(
                            recipientCount = groupSend.selected.size,
                            groupSendId = groupSendId,
                            chatId = chatIdHex,
                            chat = chatKind,
                            state = AnalyticsState.SUCCESS,
                            amount = total.analytics,
                            error = null,
                        )
                    )
                    for (recipientId in groupSend.selected) {
                        analytics.track(
                            GroupSendEvents.recipientPaid(
                                recipientId = recipientId.analyticsId,
                                groupSendId = groupSendId,
                                chatId = chatIdHex,
                                amount = amount.analytics,
                            )
                        )
                    }
                    // The send state stays until the sheet has gone, so Select People doesn't flash back to
                    // the keypad on the way out. The next "$" starts a fresh one.
                    dispatchEvent(Dispatchers.Main, Event.SendComplete(total))
                },
            )
        }.onFailure { cause ->
            dispatchEvent(Event.SendStateUpdated())
            // An amount that can't be sent never started a send, so it is the balance alert, not
            // "Couldn't Send".
            if (cause is ComputeVerifiedFiatError.AmountBelowMinimum || cause is GroupSendInsufficientBalance) {
                startChattingPayer.presentInsufficientBalance(
                    onAddMoney = { dispatchEvent(Event.PresentDepositOptions) },
                )
                return@onFailure
            }
            analytics.track(TransferEvents.sentCash(AnalyticsState.FAILURE, total.analytics, cause.analytics, SendContext.GROUP_SEND, groupSend.selected.size))
            analytics.track(
                GroupSendEvents.sent(
                    recipientCount = groupSend.selected.size,
                    groupSendId = null,
                    chatId = chatId.analyticsId,
                    chat = chatKind,
                    state = AnalyticsState.FAILURE,
                    amount = total.analytics,
                    error = cause.analytics,
                )
            )
            val (title, message) = when (cause) {
                is ComputeVerifiedFiatError ->
                    R.string.error_title_staleRates to R.string.error_description_staleRates
                else ->
                    R.string.error_title_cashFailedToSend to R.string.error_description_cashFailedToSend
            }
            BottomBarManager.showError(
                title = resources.getString(title),
                message = resources.getString(message),
            )
        }
    }

    /** Takes the group send's confirm sheet down, back to Select People. */
    private fun closeGroupSendConfirm() {
        val groupSend = stateFlow.value.groupSend ?: return
        if (groupSend.stage != GroupSendState.Stage.Confirm) return
        dispatchEvent(Event.GroupSendUpdated(groupSend.copy(stage = GroupSendState.Stage.People)))
    }

    private fun checkBalanceLimit(amount: Fiat): Boolean {
        val token = stateFlow.value.token ?: run {
            startChattingPayer.presentInsufficientBalance(
                onAddMoney = { dispatchEvent(Event.PresentDepositOptions) },
            )
            return true
        }
        val rate = exchange.preferredRate
        val balance = tokenCoordinator.balanceForToken(token)
        val balanceInLocal = balance.convertingTo(rate)
        val isOverBalance = amount.valueGreaterThan(balanceInLocal)
        if (isOverBalance) {
            startChattingPayer.presentInsufficientBalance(
                onAddMoney = { dispatchEvent(Event.PresentDepositOptions) },
            )
        }
        return isOverBalance
    }

    private fun checkSendLimit(amount: Double): Boolean {
        val currency = amountDelegate.state.value.currency
        val sendLimit =
            currency.code?.let { stateFlow.value.limits?.sendLimitFor(it) } ?: SendLimit.Zero
        val isOverLimit = amount > sendLimit.nextTransaction
        if (isOverLimit) {
            BottomBarManager.showAlert(
                resources.getString(R.string.error_title_sendLimitReached),
                resources.getString(R.string.error_description_sendLimitReached),
            )
        }
        return isOverLimit
    }

    /**
     * @param fixedAmount the amount when the flow priced the payment rather than the user typing
     * it — the fee that opens a tip DM. Null reads the keypad entry.
     */
    private fun onConfirmRequested(fixedAmount: Fiat? = null) {
        val enteredAmount = fixedAmount?.toDouble() ?: amountDelegate.state.value.enteredAmount
        val amount = fixedAmount ?: Fiat(enteredAmount, exchange.preferredRate.currency)

        // A group send's balance check waits for the confirm sheet (sendToMembers), where the
        // currency is picked; the amount here only has to be positive.
        val groupSend = stateFlow.value.groupSend
        val overBalance = groupSend == null && checkBalanceLimit(amount)
        if (overBalance || checkSendLimit(enteredAmount)) return

        if (enteredAmount <= 0) return

        val token = stateFlow.value.token ?: return

        if (groupSend != null && fixedAmount == null) {
            dispatchEvent(
                Event.GroupSendUpdated(
                    groupSend.copy(amount = amount, stage = GroupSendState.Stage.People)
                )
            )
            return
        }

        if (stateFlow.value.resolveState is ResolveState.Resolved) {
            dispatchEvent(Event.OnSendRequested(
                amount = amount,
                token = token,
            ))
        }
    }

    /** [gatedLandingMessage] as the row it draws, named once its sender's profile resolves. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun gatedLandingItems(): Flow<ChatListItem.ContentBubble?> =
        gatedLandingMessage
            .flatMapLatest { message ->
                if (message == null) return@flatMapLatest flowOf(null)
                val senderId = message.senderId?.takeIf { !message.isFromSelf }
                senderId?.let { chatCoordinator.requestSenderProfile(it) }
                chatCoordinator.observeSenderProfiles()
                    .onStart { chatCoordinator.currentSenderProfiles()?.let { emit(it) } }
                    .map { profiles -> senderId?.let { profiles[it.hexEncodedString()] } }
                    .onStart { emit(null) }
                    .distinctUntilChanged()
                    .map { profile ->
                        gatedLandingBubble(message, profile, resources.getString(R.string.title_unnamedUser))
                    }
            }
            .distinctUntilChanged()

    /**
     * Resolves the walk's bound for a jump to [messageId] and hands it to the list. A message the
     * device never stored is paged in from the server first, back from the oldest stored message so
     * the transcript stays contiguous; a link to old history is the usual case.
     */
    /**
     * Pins are read with `GetPinnedMessages` on open and read again whenever a newer
     * `PinSummary.version` is heard of: from the stored summary, which the event stream advances on
     * `PinsChanged`, or from the viewer's own pin or unpin. The list is never patched from an event.
     * A summary missing from a feed read leaves the stored one alone, so it never clears pins here.
     */
    private fun observePins() {
        stateFlow.mapNotNull { it.chatId }
            .distinctUntilChanged()
            .flatMapLatest { chatId -> chatCoordinator.observeMetadata(chatId) }
            .mapNotNull { it?.metadata?.pinSummary }
            .distinctUntilChanged()
            .onEach { summary ->
                dispatchEvent(Event.PinSummaryChanged(summary.count))
                notePinVersion(summary.version)
            }
            .launchIn(viewModelScope)

        // Restarted by each newer version, so a read overtaken by another pin is dropped for the next.
        stateFlow.mapNotNull { it.chatId }
            .distinctUntilChanged()
            .flatMapLatest { chatId -> pinVersionHeard.map { chatId to it } }
            .filter { (_, heard) -> stateFlow.value.pins.let { !it.loaded || it.isStale(heard) } }
            .mapLatest { (chatId, _) ->
                chatCoordinator.getPinnedMessages(chatId)
                    .onSuccess { dispatchEvent(Event.PinsRead(it.pins, it.version)) }
                    .onFailure { trace(tag = "Pins", message = "Pin read failed", error = it, type = TraceType.Error) }
            }
            .launchIn(viewModelScope)

        // A delete or edit of a pinned message moves no pin version; its stored copy shows it.
        stateFlow.mapNotNull { it.chatId }
            .distinctUntilChanged()
            .flatMapLatest { chatId ->
                combine(
                    chatCoordinator.observeMessages(chatId),
                    stateFlow.map { it.pins.pinnedIds }.distinctUntilChanged(),
                ) { messages, ids -> messages.filter { it.messageId in ids }.associateBy { it.messageId } }
            }
            .distinctUntilChanged()
            .onEach { dispatchEvent(Event.PinnedCopiesStored(it)) }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.PinMessage>()
            .onEach { event -> pin(event.messageId, event.quote) }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.UnpinMessage>()
            .onEach { event ->
                val chatId = stateFlow.value.chatId ?: return@onEach
                chatCoordinator.unpinMessage(chatId, event.messageId)
                    .onSuccess { summary ->
                        notePinVersion(summary.version)
                        // The list opened full: the slot just freed goes to the message that was waiting.
                        event.pinAfter?.let { waiting -> pin(waiting, quote = null, waited = true) }
                    }
                    .onFailure { toastController.showToast(R.string.title_unpinFailed, replacePrevious = true) }
            }
            .launchIn(viewModelScope)

        eventFlow.filterIsInstance<Event.PinBarTapped>()
            .onEach {
                // The reducer has already stepped the bar on, so the pin it showed is one back.
                val state = stateFlow.value
                val shown = state.pins.visible.getOrNull(
                    (state.pinBarIndex - 1).mod(state.pins.visible.size.coerceAtLeast(1))
                ) ?: return@onEach
                dispatchEvent(Event.JumpToMessage(shown.messageId))
            }
            .launchIn(viewModelScope)

    }

    private fun notePinVersion(version: Long) {
        pinVersionHeard.update { heard -> maxOf(heard ?: version, version) }
    }

    /**
     * The pin bar's one line for [pin]: the chat list's preview of the message, with no
     * attribution. Null when there is nothing readable to quote, which the bar says as an
     * encrypted message.
     */
    internal fun pinPreview(pin: Pin): String? {
        val isGroup = stateFlow.value.chatType == ChatType.GROUP
        return pin.message.content.firstNotNullOfOrNull { content ->
            content.previewText(
                sentBySelf = false,
                senderName = null,
                isGroup = isGroup,
                tokensByMint = emptyMap(),
                resources = resources,
                exchange = exchange,
                paymentRequests = emptyMap(),
            ) { null }
        }
    }

    /**
     * The pin bar's quote for [pin], built the way the composer's reply strip quotes a message so
     * the two read alike. A message with nothing readable quotes as an encrypted message.
     */
    internal suspend fun pinQuote(pin: Pin): ChatQuote {
        val quote = pin.message.toQuote()
        val unreadable = pinPreview(pin) == null &&
            (quote.snippet as? ChatQuoteSnippet.Text)?.body.isNullOrEmpty()
        return if (unreadable) {
            quote.copy(snippet = ChatQuoteSnippet.Text(resources.getString(R.string.label_pinnedEncryptedMessage)))
        } else {
            quote
        }
    }

    /**
     * [withTokenMetadata] for the transcript: names the token from what's already on hand and never
     * waits. Token lookups go to the network with no deadline, so a page that awaited one drew
     * nothing offline. A miss renders without a name while a background lookup fills [cashTokens],
     * which maps the page again.
     */
    private fun MessageContent.withCachedTokenMetadata(resolved: Map<Mint, Token>): MessageContent {
        if (this !is MessageContent.Cash || tokenName.isNotBlank()) return this
        val token = resolved[mint] ?: tokenCoordinator.cachedToken(mint)
        if (token == null) {
            resolveCashToken(mint)
            return this
        }
        return copy(tokenName = token.name, tokenImageUrl = token.imageUrl)
    }

    private fun resolveCashToken(mint: Mint) {
        if (!cashTokensInFlight.add(mint)) return
        viewModelScope.launch {
            val token = tokenCoordinator.getTokenMetadata(mint).getOrNull()?.token
            if (token != null) {
                cashTokens.update { it + (mint to token) }
            } else {
                // Let a later page map try again instead of leaving the name blank for good.
                cashTokensInFlight.remove(mint)
            }
        }
    }

    /**
     * Retries a failed payment-request widget message in the conversation's own scope, so tapping
     * Retry on the "Message Not Sent" alert still works after the Request Money sheet dismisses.
     */
    internal fun retryPaymentRequestMessage(chatId: ChatId, requestId: ID, pendingClientIdHex: String) {
        viewModelScope.launch {
            val content = MessageContent.Widget(com.flipcash.services.models.chat.WidgetContent.PaymentRequest(requestId))
            chatCoordinator.retryMessage(chatId, pendingClientIdHex, listOf(content))
        }
    }

    /** A cash message names its token only by mint; the bubble's header needs the name and image. */
    private suspend fun MessageContent.withTokenMetadata(): MessageContent {
        if (this !is MessageContent.Cash || tokenName.isNotBlank()) return this
        val token = tokenCoordinator.getTokenMetadata(mint).getOrNull()?.token ?: return this
        return copy(tokenName = token.name, tokenImageUrl = token.imageUrl)
    }

    /**
     * The pinned list's rows, drawn with the transcript's bubble, so a pinned message reads the same
     * as it does in place: cash gets its token and the viewer's side of the payment the same way.
     */
    internal suspend fun pinnedRows(pins: ChatPins): List<PinnedRow> {
        val selfId = userManager.accountId
        return pins.visible.mapNotNull { pin ->
            val message = pin.message
            val content = message.content.firstOrNull()?.withTokenMetadata() ?: return@mapNotNull null
            PinnedRow(
                pin = pin,
                bubble = ChatListItem.ContentBubble(
                    messageId = message.messageId,
                    contentIndex = 0,
                    content = content,
                    isFromSelf = message.isFromSelf,
                    timestamp = message.timestamp,
                    isEdited = message.lastEditedTs != null,
                    quote = content.quoteOrNull(),
                    receivedPart = (content as? MessageContent.Cash)?.partFor(selfId),
                    cashPeople = (content as? MessageContent.Cash)?.let { cash ->
                        cashPeople(
                            cash = cash,
                            chatType = stateFlow.value.chatType,
                            senderId = message.senderId,
                            profiles = senderProfiles.value,
                            counterpartName = stateFlow.value.participant?.name,
                        )
                    },
                ),
                sender = pinPerson(message.senderId),
                pinnedByName = if (pin.pinnedBy == selfId) {
                    resources.getString(R.string.label_pinnedByYou)
                } else {
                    pinPerson(pin.pinnedBy).displayName
                },
                spoken = pinPreview(pin),
            )
        }
    }

    /**
     * A member as a pinned row shows them: the viewer's own, a group member's profile, or a DM's other
     * member. The viewer reads as "You" but their avatar keeps their own initials.
     */
    @OptIn(ExperimentalStdlibApi::class)
    private fun pinPerson(userId: ID?): SenderIdentity {
        val state = stateFlow.value
        val id = userId ?: emptyList()
        if (userId != null && userId == userManager.accountId) {
            val profile = userManager.profile
            return SenderIdentity(
                userId = id,
                displayName = resources.getString(R.string.title_you),
                picture = profile?.profilePicture,
                initialsName = profile?.let { nameOrHandle(it.displayName, it.handle) },
            )
        }
        if (state.chatType != ChatType.GROUP) {
            (state.participant as? ChatParticipant.TipUser)?.let { other ->
                return SenderIdentity(
                    userId = id,
                    displayName = other.name ?: resources.getString(R.string.title_unnamedUser),
                    picture = other.profile.profilePicture,
                    initialsName = other.name,
                )
            }
        }
        val person = groupSendPerson(userId?.hexEncodedString())
        return SenderIdentity(userId = id, displayName = person.name, picture = person.profile?.profilePicture)
    }

    /**
     * Pins [messageId]. [waited] is set when it is the message the full list was opened for; the
     * list closes on its own once the fresh read shows it pinned.
     */
    private suspend fun pin(messageId: Long, quote: String?, waited: Boolean = false) {
        val chatId = stateFlow.value.chatId ?: return
        chatCoordinator.pinMessage(chatId, messageId)
            .onSuccess { summary -> notePinVersion(summary.version) }
            .onFailure { error ->
                // At the cap the list opens to make room. If it was already open for this message, a
                // concurrent pin took the slot: say so and leave the list up for another try.
                if (error is PinMessageError.TooManyPins && !waited) {
                    dispatchEvent(Event.PinCapReached(WaitingPin(messageId, quote)))
                } else {
                    toastController.showToast(R.string.title_pinNotAdded, replacePrevious = true)
                }
            }
    }

    private suspend fun resolveJump(chatId: ChatId, messageId: Long) {
        val distance = chatCoordinator.distanceFromNewest(chatId, messageId)
            ?: if (chatCoordinator.loadHistoryThrough(chatId, messageId)) {
                chatCoordinator.distanceFromNewest(chatId, messageId)
            } else {
                null
            }
        if (distance == null) {
            dispatchEvent(Event.JumpUnreachable)
        } else {
            dispatchEvent(Event.JumpResolved(messageId, distance))
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(
            identifier: ChatIdentifier?,
            openAtMessageId: Long?,
            returnToTitle: String?,
            linkedAsGroup: Boolean,
            pendingDm: AppRoute.Messaging.PendingDm?,
        ): ChatViewModel
    }

    companion object {
        /** Id prefix of a photo staged in a pending DM, which has no chat to upload to yet. */
        private const val LOCAL_PHOTO_PREFIX = "local-"

        /** The longest a pending DM's first photos wait for the new chat to be readable. */
        private val PENDING_CHAT_READY_MS = 5.seconds
        private val PENDING_ROSTER_MS = 10.seconds

        /** The longest the first draw of a transcript waits for saved link previews to load. */
        val PREVIEWS_WAIT = 300.milliseconds

        /** The longest a group's composer stays hidden waiting for the speaker check. */
        val SPEAKER_CHECK_WAIT = 2.seconds

        /**
         * How often a visible claimable voucher is re-asked about.
         *
         * Picked against what the reader is doing rather than against load: they sent cash in a
         * chat and are waiting to see it collected, so a card that stays stale for the better part
         * of a minute reads as broken. Only a transcript actually showing an unclaimed voucher
         * queries at all — see [refreshLinkCards].
         */
        private val CLAIM_REFRESH_INTERVAL = 15.seconds

        /**
         * Whether a collected claim is answered with [thankForClaim]'s reply. Off for now; the
         * tap and claim bookkeeping still runs, so turning this back on is the only change needed.
         */
        private const val CLAIM_THANKS_ENABLED = false

        internal const val ROUTED_TO_PROFILE =
            "ChatIdentifier.ByUser is redirected to the profile before it reaches a ChatViewModel"

        /** Long enough to coalesce a burst of typing, short enough to survive a fast exit. */
        private val DRAFT_WRITE_DEBOUNCE = 300.milliseconds

        val updateStateForEvent: (Event) -> ((State) -> State) = { event ->
            stateReducer(event, UNREAD_DIVIDER_LIFETIME)
        }

        /** [updateStateForEvent] under an explicit [lifetime], so tests can cover both policies. */
        internal fun stateReducer(event: Event, lifetime: UnreadDividerLifetime): (State) -> State =
            when (event) {
                is Event.OnChatOpened,
                is Event.OnContactFound,
                Event.OnTipDmDetected,
                is Event.OnWrongKey,
                is Event.OnGroupResolved,
                is Event.OnRuleCurrencyResolved,
                is Event.OnGroupAccessResolved,
                is Event.OnSpeakerBlockResolved,
                Event.OnSpeakerCheckTimedOut,
                Event.JoinChat,
                is Event.JoinStateUpdated,
                is Event.OnEncryptionResolved,
                Event.CopyInviteLink,
                is Event.InviteSheetOpened,
                Event.InviteLinkShared,
                is Event.GateFundingTapped,
                Event.GroupInfoOpened,
                Event.InviteCardFollowed,
                Event.LeaveChat,
                Event.LeavePrivateGroup,
                Event.GroupProfileOpened,
                Event.RequestToJoin,
                Event.CancelJoinRequest,
                Event.JoinRequestsOpened,
                is Event.ApproveJoinRequest,
                is Event.DenyJoinRequest,
                is Event.OnJoinRequestsResolved,
                is Event.JoinRequestCallChanged,
                is Event.LobbyCallChanged,
                is Event.OnLobbyRequestResolved,
                is Event.OnHostNameResolved,
                is Event.OnChattersLoaded,
                is Event.OnMembersResolved,
                is Event.OnKnownMembersResolved,
                Event.MembersOpened,
                is Event.OnProfileStandingResolved,
                is Event.OnRuleTokensResolved,
                Event.LeaveConfirmed,
                Event.PrivateLeaveConfirmed,
                is Event.PrivateLeaveResolved,
                Event.LeftChat,
                Event.LeaveFailed,
                Event.ChatNotFound,
                is Event.OnTipUserResolved,
                is Event.OnCurrencySymbolUpdated,
                is Event.ChatFound,
                is Event.TokenUpdated,
                is Event.LimitsChanged,
                is Event.AdvanceReadPointer,
                is Event.ChatDeactivated,
                is Event.MessagePolicyChanged -> reduceChatOpen(event)
                is ViewerEvent -> { state -> state.copy(viewer = state.viewer.reduce(event)) }
                is Event.PendingDmChanged -> { state ->
                    state.copy(
                        pending = state.pending?.copy(
                            phase = event.phase,
                            startedChatId = event.startedChatId ?: state.pending.startedChatId,
                        ),
                    )
                }
                is Event.PinsRead,
                is Event.PinnedCopiesStored,
                is Event.PinSummaryChanged,
                is Event.PinMessage,
                is Event.UnpinMessage,
                is Event.PinCapReached,
                Event.PinBarTapped -> reducePins(event)
                Event.OnSendCash,
                Event.ShowMoneyMenu,
                Event.OnMoneyMenuSend,
                Event.OnStartMessageInput,
                Event.OnStopMessageInput,
                Event.OnMessageInputConsumed,
                Event.ResolveCompleted,
                is Event.ResolveFailed,
                is Event.SendMessage,
                is Event.RetryMessage,
                is Event.NavigateToAmountEntry,
                Event.NavigateToRequestMoney,
                is Event.PrefillComposer,
                is Event.PresentDepositOptions,
                is Event.OpenScreen,
                is Event.MentionTapped,
                is Event.OpenMention,
                is Event.OnConfirmRequested,
                is Event.OnSendRequested,
                is Event.GroupSendUpdated,
                is Event.OnGroupSendMemberToggled,
                Event.OnGroupSendBack,
                Event.OnGroupSendPeopleConfirmed,
                Event.OnGroupSendRequested,
                is Event.SendStateUpdated,
                is Event.SendComplete,
                is Event.CashLinkOpened,
                is Event.CashLinkRefused -> reduceSend(event, lifetime)
                is Event.TypistsUpdated,
                is Event.TypingAvatarsUpdated,
                Event.OnSelfTypingStarted,
                Event.OnSelfTypingStill,
                Event.OnSelfTypingStopped,
                is Event.TypingEnabled -> reduceTyping(event)
                is Event.StagePhotos,
                is Event.CaptureStarted,
                is Event.CaptureFinished,
                is Event.RetryPhoto,
                is Event.PhotoStaged,
                is Event.RemovePhoto,
                is Event.UploadStatesChanged,
                is Event.ComposerLinkChanged,
                Event.RemoveLinkPreview,
                is Event.PhotosSent,
                is Event.PhotosRestored -> reduceComposerPhotos(event)
                is Event.ToggleMessageSelection,
                is Event.PresentReactionStrip,
                Event.ClearMessageSelection,
                is Event.CopyMessage,
                Event.ReportRequested,
                is Event.CopyMessageLink,
                Event.ShareMessageRequested,
                is Event.PhotoSaveResult,
                is Event.PhotosSaveResult,
                is Event.EditMessage,
                is Event.DeleteMessage,
                Event.SubmitEdit,
                Event.CancelEdit,
                Event.EditingEnded,
                is Event.ReplyRequested,
                is Event.ReplyToMessage,
                Event.CancelReply,
                is Event.OnMentionSuggestions,
                is Event.PickMention -> reduceMessageAction(event)
                is Event.ToggleReaction,
                is Event.QuickReactionInputsLoaded,
                is Event.SelectionReactionsChanged,
                is Event.RefreshReactionIds -> reduceReactions(event)
                is Event.JumpToMessage,
                Event.ReturnToOrigin,
                is Event.ReturnResolved,
                is Event.ReturnOriginsReached,
                Event.ReturnStackCleared,
                is Event.JumpResolved,
                Event.JumpConsumed,
                Event.JumpUnreachable -> reduceJumpReturn(event)
                is Event.GatedLandingChanged,
                is Event.UnreadBoundaryResolved,
                is Event.ArrivalCutoffRecorded,
                Event.UserScrolledTranscript,
                Event.OwnMessageSent -> reduceUnread(event)
            }
    }
}

/**
 * This bubble with its capabilities narrowed to what is open now. The transcript resolved it when it
 * was mapped, which may have been well inside a window that has since closed, so a selection offers
 * what is open at the moment it is made. The same goes for membership: a viewer who has left since
 * keeps only what a reader outside the group may do.
 */
internal fun ChatListItem.ContentBubble.narrowedFor(state: ChatViewModel.State): ChatListItem.ContentBubble {
    val open = capabilities.withinWindows(timestamp, state.messagePolicy)
    return copy(capabilities = if (state.isOutsideGroup) open.readOnly() else open)
}

/**
 * [ChatViewModel.State.quickReactionStrip] rebuilt for the current selection: empty while nothing
 * is selected, while the selected message can't be reacted to, or before the inputs have loaded.
 */
internal fun ChatViewModel.State.withQuickReactionStrip(): ChatViewModel.State =
    copy(quickReactionStrip = reactionStripFor(selection))

/** This bubble with the viewer's reactions replaced by [live], when the overlay knows better. */
internal fun ChatListItem.ContentBubble.withLiveSelfReactions(
    live: List<SelfReaction>?,
): ChatListItem.ContentBubble = if (live == null) this else copy(selfReactions = live)

/**
 * The emoji the viewer reacted to this bubble with, in the pill row's order where the row knows
 * them, then newest first. Read from the same live [ChatListItem.ContentBubble.selfReactions] the
 * strip's highlight uses, so the photo viewer's React button never has a second source.
 */
internal fun ChatListItem.ContentBubble.ownReactionEmoji(): List<String> {
    val rank = reactionPills.withIndex().associate { it.value.emoji to it.index }
    return selfReactions.withIndex()
        .sortedWith(
            compareBy<IndexedValue<SelfReaction>> { rank[it.value.emoji] ?: Int.MAX_VALUE }
                .thenByDescending { it.value.reactedAt }
                .thenBy { it.index },
        )
        .map { it.value.emoji }
}

/**
 * The quick strip for [bubble]: empty when it can't be reacted to or the inputs haven't loaded.
 * Shared by the context menu's strip and the photo viewer's.
 */
internal fun ChatViewModel.State.reactionStripFor(
    bubble: ChatListItem.ContentBubble?,
): List<ReactionStrip.Entry> {
    val reactable = bubble?.takeIf { it.canReact }
    val inputs = quickReactionInputs
    return if (reactable == null || inputs == null) {
        emptyList()
    } else {
        ReactionStripComposer.compose(
            recentStats = inputs.recentStats,
            selfReactions = reactable.selfReactions,
            catalogFillSource = inputs.catalogFill,
            undrawable = inputs.undrawable,
        )
    }
}

/**
 * The web card resolved from the preview its sender built, when the preview is for this card's
 * link: the reader then fetches nothing. Any other card, or a preview for another link, is left as
 * classified.
 */
private fun LinkCard?.withSenderPreview(preview: LinkPreview?, message: ChatMessage, chatId: ChatId?): LinkCard? {
    if (this !is LinkCard.Web || preview == null || preview.url != url) return this
    val rendition = preview.image?.let { it.rendition(MediaItemRendition.Role.ORIGINAL) ?: it.renditions.firstOrNull() }
    val photo = if (rendition != null && chatId != null) {
        ChatPhoto(chatId, rendition, message.senderId, sealed = message.encryption != null)
    } else {
        null
    }
    return copy(
        state = LinkCard.Web.State.Resolved(
            title = preview.title,
            description = preview.description.ifEmpty { null },
            imageUrl = null,
            host = Uri.parse(url).host.orEmpty().lowercase().removePrefix("www."),
            photo = photo,
        ),
    )
}

/** See [ChatViewModel.State.messageLinkLanding]. */
internal enum class MessageLinkLanding {
    /** The transcript is the viewer's to read, so the landing pages to the message and walks there. */
    Readable,

    /** The transcript is withheld from the viewer, or the chat is gone: nothing is fetched for it. */
    Withheld,
}
