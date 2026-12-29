package com.flipcash.app.messenger.internal.screens

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.expandVertically
import com.flipcash.app.messenger.internal.screens.components.MentionInviteTrayHost
import com.flipcash.shared.chat.models.ChatQuote
import com.flipcash.services.models.paymentrequest.unpaidShareOf
import com.flipcash.app.messenger.internal.request.RequestDeckStrip
import android.os.Parcelable
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import com.flipcash.shared.chat.ui.media.ChatPhotoOverlay
import com.flipcash.shared.chat.ui.media.ChatPhotoPage
import com.flipcash.shared.chat.ui.media.savablePhoto
import com.flipcash.shared.chat.ui.media.ChatPhotoSources
import com.flipcash.shared.chat.ui.media.chatPhotoTranscript
import com.flipcash.shared.chat.ui.media.LocalChatMediaProgress
import com.flipcash.shared.chat.ui.media.LocalChatPhotoSources
import com.flipcash.shared.chat.ui.LocalUpdateAppAction
import com.flipcash.shared.chat.ui.UpdateAppAction
import com.flipcash.app.updates.LocalAppUpdater
import com.flipcash.features.messenger.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.flipcash.app.messenger.internal.screens.components.MoneyMenuOverlay
import com.getcode.util.vibration.LocalVibrator
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import com.flipcash.analytics.GroupGateFunding
import com.flipcash.analytics.GroupInviteSheetSource
import com.flipcash.app.core.AppRoute
import com.flipcash.app.messenger.internal.screens.components.PendingDmNotDelivered
import com.flipcash.app.core.tokens.SwapPurpose
import com.flipcash.app.core.tokens.SwapResult
import com.flipcash.app.core.chat.ChatIdentifier
import com.getcode.opencode.model.core.ID
import com.flipcash.app.core.chat.ChatParticipant
import com.getcode.navigation.core.CodeNavigator
import com.flipcash.app.core.chat.ChatStep
import com.flipcash.app.core.chat.PinnedMessageJump
import com.getcode.navigation.flow.flowSharedViewModel
import com.getcode.navigation.flow.rememberFlowNavigator
import com.flipcash.app.core.chat.ProfileAddress
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.app.core.links.ExternalLinkUriHandler
import com.flipcash.app.core.links.LocalTrustedWebsites
import com.flipcash.app.core.tokens.TokenInfoEntry
import com.flipcash.app.messenger.internal.ChatSubject
import com.flipcash.app.messenger.internal.ChatViewModel
import com.flipcash.app.messenger.internal.screens.cash.SendBackSheetHost
import com.flipcash.app.messenger.internal.MemberModerationViewModel
import com.flipcash.app.messenger.internal.screens.profile.systemUserStep
import com.flipcash.app.messenger.internal.screens.profile.transcriptAvatarStep
import com.flipcash.app.messenger.internal.screens.profile.mentionStep
import com.flipcash.app.messenger.internal.screens.profile.rememberMemberStepOpener
import com.flipcash.app.messenger.internal.ownReactionEmoji
import com.flipcash.app.messenger.internal.reactionStripFor
import com.flipcash.app.messenger.internal.withLiveSelfReactions
import com.flipcash.app.messenger.internal.MentionDestination
import com.flipcash.app.messenger.internal.link.CashCardTap
import com.flipcash.app.messenger.internal.screens.components.WrongKeyBanner
import com.flipcash.app.messenger.internal.screens.components.ChatTopBar
import com.flipcash.app.messenger.internal.screens.components.deckBackdropSpec
import com.flipcash.app.messenger.internal.screens.components.chatBackdrop
import com.flipcash.app.messenger.internal.screens.components.ChatTopEdge
import com.flipcash.app.messenger.internal.screens.components.ChatTopEdge.softTopEdge
import com.flipcash.app.messenger.internal.screens.components.GatedLandingRow
import com.flipcash.app.messenger.internal.screens.components.JoinRequestsAnchor
import com.flipcash.app.messenger.internal.screens.components.PinnedMessageBar
import com.flipcash.app.messenger.internal.pins.PinBar
import com.flipcash.app.messenger.internal.screens.components.ReturnToChatChip
import com.flipcash.app.messenger.internal.screens.components.MessageList
import com.flipcash.app.messenger.internal.screens.components.UserControlBottomBar
import com.flipcash.app.messenger.internal.screens.components.liftedWithKeyboard
import com.flipcash.app.messenger.internal.screens.components.rememberComposerInsets
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.AppBarDefaults
import com.getcode.ui.components.BlurredContent
import com.flipcash.shared.chat.MessageCapability
import com.flipcash.shared.chat.models.ChatAction
import com.flipcash.shared.chat.models.ChatListItem
import com.flipcash.shared.chat.models.photoStackOf
import com.flipcash.app.core.LocalUserManager
import com.flipcash.app.shareable.LocalShareController
import com.flipcash.app.shareable.Shareable
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import com.getcode.manager.BottomBarManager
import com.flipcash.app.messenger.internal.chatNothingOnTop
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.navigation.results.NavResultOrCanceled
import com.getcode.navigation.results.navigateForResult
import com.getcode.ui.theme.CodeScaffold
import com.getcode.ui.theme.ScaffoldBarPlacement
import com.getcode.ui.utils.rememberKeyboardController
import com.getcode.utils.hexEncodedString
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.flow.filterIsInstance
import com.flipcash.services.models.chat.BlobAccessContext
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.shared.common.ui.profile.PrefetchProfileCover
import com.flipcash.app.messenger.internal.request.ChatRequestsViewModel
import com.flipcash.app.messenger.internal.request.rememberPaymentRequestCards
import com.flipcash.app.messenger.internal.request.PaymentRequestPayTraySheet
import com.flipcash.app.messenger.internal.request.requestCardsChatId
import com.flipcash.app.messenger.internal.request.ticketProfiles
import com.flipcash.app.messenger.internal.request.rememberRequestDeck
import com.flipcash.app.messenger.internal.request.DeckPlacement
import com.flipcash.app.messenger.internal.request.ExpandedRequests
import com.flipcash.app.messenger.internal.request.RequestDeckLayout
import com.flipcash.shared.chat.ui.request.LocalPaymentRequestCards
import com.flipcash.services.models.chat.ChatType
import com.getcode.utils.base58
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flipcash.app.messenger.internal.invites.InviteHostViewModel
import com.flipcash.app.messenger.internal.request.RequestPaySheet
import com.flipcash.app.messenger.internal.request.RequestPayViewModel
import com.flipcash.app.core.verification.VerificationResult

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MessengerScreen(viewModel: ChatViewModel) {
    val state by viewModel.stateFlow.collectAsStateWithLifecycle()
    val previewsReady by viewModel.previewsReady.collectAsStateWithLifecycle()
    val messages = viewModel.messages.collectAsLazyPagingItems()
    val mediaProgress = viewModel.mediaSendProgress.collectAsStateWithLifecycle()
    val mediaProgressOf = remember(mediaProgress) { { mediaProgress.value } }
    val otherReadPointer by viewModel.otherReadPointer.collectAsStateWithLifecycle(null)
    val unreadBelowCount by viewModel.unreadBelowCount.collectAsStateWithLifecycle()
    val navigator = LocalCodeNavigator.current
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    // Links a sender typed are the ones that can lead anywhere, so only the transcript asks before
    // leaving. The cash card goes through [uriHandler] above: it is ours, and opens directly.
    val trustedWebsites = LocalTrustedWebsites.current
    // A message link is followed in the app before anything else sees it: through the system it
    // would come back as a cold deeplink, which replaces the stack and loses this chat.
    val transcriptUriHandler = remember(context, uriHandler, trustedWebsites, viewModel) {
        val external = ExternalLinkUriHandler(context, uriHandler, trustedWebsites)
        object : UriHandler {
            override fun openUri(uri: String) {
                if (!viewModel.followMessageLink(uri)) external.openUri(uri)
            }
        }
    }

    val userManager = LocalUserManager.current
    val shareController = LocalShareController.current
    val scope = rememberCoroutineScope()

    val hazeState = rememberHazeState()
    // Measured by the bar and read by the transcript: the blur has to cover the bar's own
    // height, which the selection and editing modes change.
    var barHeight by remember { mutableStateOf(0.dp) }
    val keyboard = rememberKeyboardController()
    // The photo bubbles on screen, and the photo opened over them. The overlay sits above the whole
    // screen rather than being a route, so it can grow out of and shrink back into its bubble.
    val photoSources = remember { ChatPhotoSources() }
    var openPhoto by remember { mutableStateOf<ChatListItem.ContentBubble?>(null) }
    // The rest of the card stack the open photo fronts, and which of its photos is on screen.
    var openPhotoSet by remember { mutableStateOf<List<ChatListItem.ContentBubble>>(emptyList()) }
    var openPhotoPage by remember { mutableStateOf(0) }

    // A private group the viewer is not in has no transcript to show: no key envelope, so nothing
    // to decrypt. A share link or deep link only knows the chat id and lands here first, so once the
    // group resolves as private, swap to its profile, where the viewer can ask in.
    val flowNavigator = rememberFlowNavigator<ChatStep, Parcelable>()
    // Not while Group Info's own leave is out: that clears the membership before the server
    // answers, and lands on the chat list itself once it has.
    val privateOutsider = state.privateLeave == null &&
        (state.subject as? ChatSubject.Group)?.let { it.isPrivate && it.isMember != true } == true
    LaunchedEffect(privateOutsider) {
        if (privateOutsider) flowNavigator.replaceStack(listOf(ChatStep.GroupProfile))
    }

    // The server's can_invite as the chat store carries it, the same field the group profile's
    // Share button is built on, so no extra call when a chat opens.
    val viewerCanInvite = state.viewerState?.permissions?.canInvite == true
    val inviteHost = hiltViewModel<InviteHostViewModel>()

    // Here rather than in the action handler because the lookup comes first: the tap only knows a
    // handle, and where it leads is the view model's to decide once the handle has an answer.
    val openMemberStep = rememberMemberStepOpener(viewModel) { navigator.push(it) }
    LaunchedEffect(viewModel) {
        viewModel.eventFlow
            .filterIsInstance<ChatViewModel.Event.OpenMention>()
            .collect { (destination) ->
                keyboard.hideIfVisible {
                    // Read now, not at collection start: the chat may hydrate after the tap.
                    val live = viewModel.stateFlow.value
                    when (destination) {
                        // As a person card linking to the viewer does: You, pushed over the chat.
                        MentionDestination.OwnTipCard -> navigator.pushOwnProfile()
                        is MentionDestination.Profile ->
                            openMemberStep(
                                mentionStep(
                                    destination = destination,
                                    inGroup = live.subject is ChatSubject.Group,
                                    viewerId = userManager?.accountId,
                                    counterpart = (live.participant as? ChatParticipant.TipUser)?.userId,
                                )
                            )
                        // Raised as dialogs by the view model; they never reach here.
                        is MentionDestination.NoSuchAccount,
                        MentionDestination.LookupFailed -> Unit
                    }
                }
            }
    }

    // The unsupported-message bubble offers the update whenever Play has one, with none of the
    // toast's priority, staleness or once-per-version rules.
    val updater = LocalAppUpdater.current
    val optionalUpdate by updater.optionalUpdate.collectAsStateWithLifecycle()
    val updateLabel = stringResource(R.string.action_updateFlipcash)
    val updateAppAction = remember(optionalUpdate != null, updater, updateLabel) {
        if (optionalUpdate == null) null
        else UpdateAppAction(label = updateLabel, onClick = { scope.launch { updater.startOptionalUpdate() } })
    }

    val openUser = { targetId: ID, targetIsOwn: Boolean ->
        val counterpart = (state.participant as? ChatParticipant.TipUser)?.userId
        when {
            // Your own card lives on You, where scanning it and its deep link already send
            // you. There is no chat with yourself to open.
            targetIsOwn -> keyboard.hideIfVisible { navigator.pushOwnProfile() }
            // A link to the person this DM is with has nowhere to go.
            targetId == counterpart -> Unit
            else -> keyboard.hideIfVisible {
                viewModel.dispatchEvent(
                    ChatViewModel.Event.OpenScreen(
                        // The profile their flipcash.com link opens, pushed as the group
                        // card pushes its chat, so Back returns here. Its Message shortcut
                        // goes on to the DM.
                        AppRoute.Messaging.Profile(ProfileAddress.ById(targetId))
                    )
                )
            }
        }
    }

    val chatActionHandler = { action: ChatAction ->
        when (action) {
            is ChatAction.AdvanceReadPointer -> {
                viewModel.dispatchEvent(ChatViewModel.Event.AdvanceReadPointer(action.messageId))
            }

            is ChatAction.OpenPhoto -> {
                // After the keyboard is down, so the bubble the photo grows from has settled.
                keyboard.hideIfVisible {
                    openPhotoPage = 0
                    openPhotoSet = action.set.takeIf { it.size > 1 }.orEmpty()
                    openPhoto = action.bubble
                }
            }

            is ChatAction.RetryMessage -> {
                keyboard.hideIfVisible {
                    viewModel.dispatchEvent(
                        ChatViewModel.Event.RetryMessage(
                            action.bubble.pendingClientIdHex,
                            action.bubble.content
                        )
                    )
                }
            }

            is ChatAction.ViewToken -> {
                keyboard.hideIfVisible {
                    viewModel.dispatchEvent(
                        ChatViewModel.Event.OpenScreen(
                            // A drill-in from the transcript, so push it: the fade-in-place
                            // expand is the wallet card growing into its own detail, and there
                            // is no card here for it to grow from.
                            AppRoute.Token.Info(action.mint, TokenInfoEntry.Chat)
                        )
                    )
                }
            }

            is ChatAction.ViewGroupSend -> {
                val cash = action.bubble.content as? MessageContent.Cash
                if (cash != null) keyboard.hideIfVisible {
                    navigator.push(
                        ChatStep.GroupSendDetails(
                            mint = cash.mint,
                            tokenName = cash.tokenName,
                            tokenImageUrl = cash.tokenImageUrl,
                            senderIdHex = action.bubble.authorId?.hexEncodedString(),
                            // A one-recipient group payment names its payee in `receiver`, not `multiReceiver`.
                            recipientIdsHex = cash.multiReceiver.map { it.receiver }
                                .ifEmpty { listOfNotNull(cash.receiver) }
                                .map { it.hexEncodedString() },
                        )
                    )
                }
            }

            is ChatAction.BuyGateToken -> {
                viewModel.dispatchEvent(ChatViewModel.Event.GateFundingTapped(GroupGateFunding.BUY_TOKEN))
                keyboard.hideIfVisible {
                    // Straight to the buy screen, as iOS's gate does. Finishing the buy lands back
                    // on this chat, in front of Join.
                    navigator.navigateForResult<SwapResult>(
                        AppRoute.Token.Swap(SwapPurpose.Buy(action.mint))
                    ) { result ->
                        if (result is NavResultOrCanceled.ReturnValue && result.value == SwapResult.OpenDeposit) {
                            navigator.push(AppRoute.Transfers.Deposit(showOtherOptions = false))
                        }
                    }
                }
            }

            ChatAction.OpenEncryptionInfo -> keyboard.hideIfVisible {
                // The marker shows in DMs and in private groups; each has its own copy.
                val privateGroup = (state.subject as? ChatSubject.Group)?.isPrivate == true
                navigator.push(
                    if (privateGroup) AppRoute.Messaging.E2eePrivateGroupInfo else AppRoute.Messaging.E2eeDmInfo
                )
            }

            ChatAction.AddCash -> {
                // The gate is the only place in the transcript that offers it.
                viewModel.dispatchEvent(ChatViewModel.Event.GateFundingTapped(GroupGateFunding.ADD_CASH))
                keyboard.hideIfVisible {
                    viewModel.dispatchEvent(ChatViewModel.Event.PresentDepositOptions)
                }
            }

            is ChatAction.OpenGroup -> {
                // An invite to the chat already on screen has nowhere to go.
                if (action.chatId != state.chatId) {
                    viewModel.dispatchEvent(ChatViewModel.Event.InviteCardFollowed)
                    keyboard.hideIfVisible {
                        viewModel.dispatchEvent(
                            ChatViewModel.Event.OpenScreen(
                                // Pushed, so Back returns to this chat. A resolved card opens
                                // the group's profile, as a featured group does: Open Chat there
                                // pushes the transcript, which gates itself for a non-member.
                                // Until the card resolves there is no record to show, so it opens
                                // the chat.
                                AppRoute.Messaging.Chat(
                                    identifier = ChatIdentifier.ByChatId(action.chatId),
                                    openOnProfile = action.resolved,
                                    isGroupLink = true,
                                )
                            )
                        )
                    }
                }
            }

            is ChatAction.OpenUser -> openUser(action.userId, action.isOwn)
            is ChatAction.OpenUserById -> {
                val viewerId = userManager?.accountId
                // A group's system line names a member: their tray, as the avatar beside a message
                // opens. Anyone it cannot place, and the viewer, keep the profile this opened.
                val trayStep = systemUserStep(
                    subject = state.subject,
                    participant = viewModel.memberParticipant(action.userId),
                    userId = action.userId,
                    viewerId = viewerId,
                )
                if (trayStep != null && !action.isOwn) {
                    keyboard.hideIfVisible { openMemberStep(trayStep) }
                } else {
                    openUser(action.userId, action.isOwn || action.userId == viewerId)
                }
            }

            is ChatAction.OpenMention -> {
                viewModel.dispatchEvent(ChatViewModel.Event.MentionTapped(action.username))
            }

            is ChatAction.ToggleSelection -> {
                viewModel.dispatchEvent(ChatViewModel.Event.ToggleMessageSelection(action.bubble))
            }

            is ChatAction.PresentReactionStrip -> {
                viewModel.dispatchEvent(ChatViewModel.Event.PresentReactionStrip(action.bubble))
            }

            ChatAction.ClearSelection -> {
                viewModel.dispatchEvent(ChatViewModel.Event.ClearMessageSelection)
            }

            ChatAction.CancelEdit -> {
                viewModel.dispatchEvent(ChatViewModel.Event.CancelEdit)
            }

            // Both reply entry points land on one event so the citation is resolved in one place;
            // turning a bubble into a quote needs a database read.
            is ChatAction.ReplyTo -> {
                viewModel.dispatchEvent(ChatViewModel.Event.ReplyRequested(action.bubble))
            }

            ChatAction.CancelReply -> {
                viewModel.dispatchEvent(ChatViewModel.Event.CancelReply)
            }

            is ChatAction.CashLinkOpened -> when (val tap = state.cashCardTap) {
                CashCardTap.JoinToCollect,
                CashCardTap.ChatToCollect -> viewModel.dispatchEvent(ChatViewModel.Event.CashLinkRefused(tap))
                // Reported before the link leaves, so the tap is on record by the time the claim
                // can come back.
                is CashCardTap.Collect -> {
                    viewModel.dispatchEvent(ChatViewModel.Event.CashLinkOpened(action.entropy))
                    uriHandler.openUri(action.url)
                }
            }

            is ChatAction.JumpToMessage -> {
                viewModel.dispatchEvent(ChatViewModel.Event.JumpToMessage(action.messageId, origin = action.fromMessageId))
            }

            // The profile a share-profile widget names, shared the way a profile's Share shortcut
            // shares it (`rememberProfileShare`): the handle form, titled with their name.
            is ChatAction.ShareProfile -> scope.launch {
                shareController.present(
                    Shareable.Profile(
                        userId = action.userId,
                        displayName = action.displayName,
                        username = action.username,
                    )
                )
            }

            ChatAction.JoinChat -> viewModel.dispatchEvent(ChatViewModel.Event.JoinChat)

            is ChatAction.ViewProfile -> {
                // The trigger (the top-bar tap) is only clickable for subjects
                // that have a profile (see State.canViewProfile), so no gating is needed here.
                // Which profile depends on the subject: a DM's is its counterparty's, and a group
                // is its own — it has no participant to open one on.
                keyboard.hideIfVisible {
                    val pending = state.pending
                    when {
                        // No chat exists yet, so the profile is the recipient's full one, pushed on
                        // the root stack as the Profile route (not a step in this flow): Back lands on
                        // this entry with the draft still in the field.
                        pending != null -> viewModel.dispatchEvent(
                            ChatViewModel.Event.OpenScreen(
                                AppRoute.Messaging.Profile(
                                    ProfileAddress.ById(pending.recipient),
                                    ProfileOrigin.PendingDm,
                                ),
                            ),
                        )
                        state.subject is ChatSubject.Group -> {
                            viewModel.dispatchEvent(ChatViewModel.Event.GroupInfoOpened)
                            navigator.push(ChatStep.GroupProfile)
                        }
                        else -> state.participant?.let { navigator.push(ChatStep.Profile(it)) }
                    }
                }
            }

            is ChatAction.ViewMemberProfile -> {
                // Resolved in the view model: the profile that drew the picture in the gutter is
                // the one to open, and the transcript already holds it.
                // A group's sender opens their tray; a DM's keeps the full profile; a sender the
                // transcript did not resolve opens nothing (see transcriptAvatarStep).
                transcriptAvatarStep(
                    subject = state.subject,
                    participant = viewModel.memberParticipant(action.userId),
                    viewerId = userManager?.accountId,
                )?.let { step -> keyboard.hideIfVisible { openMemberStep(step) } }
            }

            is ChatAction.ToggleReaction -> {
                viewModel.dispatchEvent(
                    ChatViewModel.Event.ToggleReaction(
                        messageId = action.messageId,
                        emoji = action.emoji,
                        clearsSelection = action.fromStrip,
                    )
                )
            }

            is ChatAction.OpenReactionPicker -> {
                navigator.push(ChatStep.ReactionPicker(action.messageId))
            }
            is ChatAction.OpenBoost -> {
                val chatId = state.chatId
                if (chatId != null) navigator.push(ChatStep.ReactionBoost(chatId, action.messageId))
            }

            is ChatAction.OpenReactors -> {
                val chatId = state.chatId
                if (chatId != null) navigator.push(ChatStep.Reactors(chatId, action.messageId))
            }

            is ChatAction.RefreshReactionIds -> {
                viewModel.dispatchEvent(ChatViewModel.Event.RefreshReactionIds(action.messageIds, action.newestWindow))
            }

            // Keyboard first, so the confirm sheet or the balance modal rises over a settled chat.
            is ChatAction.SendBack -> keyboard.hideIfVisible { viewModel.onSendBack(action.messageId) }
        }

        Unit
    }

    // Back unwinds the message actions before it leaves the conversation, innermost first: an edit
    // in progress, then the selection bar. Registered here rather than around the whole flow so
    // they are the innermost handlers and take the gesture before it pops the conversation.
    BackHandler(enabled = state.editing != null) {
        viewModel.dispatchEvent(ChatViewModel.Event.CancelEdit)
    }
    BackHandler(enabled = state.editing == null && state.selection != null) {
        viewModel.dispatchEvent(ChatViewModel.Event.ClearMessageSelection)
    }

    // The group's profile is one tap away; have its cover downloaded before that tap.
    // The flow's, so the Request details step can minimize the deck once it covers the chat.
    val requestsViewModel = flowSharedViewModel<ChatRequestsViewModel>()
    // Above the ticket cards, whose Pay opens its tray.
    val requestPay = hiltViewModel<RequestPayViewModel>()
    val moderation = hiltViewModel<MemberModerationViewModel>()
    val senderProfiles by viewModel.senderProfiles.collectAsStateWithLifecycle()
    val requestCards = rememberPaymentRequestCards(
        viewModel = requestsViewModel,
        chatId = requestCardsChatId(state),
        onOpen = { chatId, id -> keyboard.hideIfVisible { navigator.push(ChatStep.RequestDetails(chatId, id.base58)) } },
        profileOf = remember(state.chatType, state.members, state.knownMembers, state.participant, senderProfiles) {
            ticketProfiles(state, senderProfiles ?: viewModel.cachedSenderProfiles.orEmpty())
        },
        onPay = { chatId, id ->
            keyboard.hideIfVisible { requestPay.pay(chatId, id, collections = true, tray = true) }
        },
    )

    (state.subject as? ChatSubject.Group)?.let { group ->
        PrefetchProfileCover(group.coverPicture, BlobAccessContext.ChatProfile(group.chatId))
    }

    // Null with Group Money on: no deck under the title, collapsed or expanded.
    val requestDeck = rememberRequestDeck(
        viewModel = requestsViewModel,
        chatId = state.chatId.takeIf { state.chatType == ChatType.GROUP },
    )
    val deckExpanded = requestDeck?.expanded == true
    val viewerId = requestsViewModel.viewerId
    // The front card moves between the stack and the expanded list on this, as one shared element.
    val deckTransition = updateTransition(
        targetState = if (deckExpanded) DeckPlacement.Expanded else DeckPlacement.Strip,
        label = "request deck",
    )
    val expandDeck = { keyboard.hideIfVisible { requestsViewModel.setExpanded(true) } }
    val openRequest: (com.flipcash.services.models.paymentrequest.PaymentRequest) -> Unit = { request ->
        // The deck stays expanded while the details slide over it; the step minimizes it once covered.
        state.chatId?.let { chatId ->
            keyboard.hideIfVisible { navigator.push(ChatStep.RequestDetails(chatId, request.id.base58)) }
        }
    }

    val requestPayState by requestPay.state.collectAsStateWithLifecycle()
    val requestPayMembers by requestPay.members.collectAsStateWithLifecycle()
    val requestPayToken by requestPay.token.collectAsStateWithLifecycle()
    LaunchedEffect(requestPay) { requestPay.routes.collect { route -> navigator.navigate(route) } }
    // A tip DM's Pay Another Way leaves its draft in the composer (R31).
    LaunchedEffect(requestPay) {
        requestPay.drafts.collect { text -> viewModel.dispatchEvent(ChatViewModel.Event.PrefillComposer(text)) }
    }
    LaunchedEffect(requestPay) {
        requestPay.verifications.collect { route ->
            navigator.navigateForResult<VerificationResult>(route) { result ->
                requestPay.onVerified(
                    result is NavResultOrCanceled.ReturnValue && result.value is VerificationResult.Success
                )
            }
        }
    }

    // Requests and pins stack under the top bar: the pin bar sits below the request stack.
    val pinBar = state.pins.bar(state.pinBarIndex)
    // The list is a sheet destination over the chat; a row tapped there comes back as a jump.
    val openPins = { pinAfterUnpin: Long? ->
        val chatId = state.chatId
        if (chatId != null) keyboard.hideIfVisible {
            navigator.navigateForResult<PinnedMessageJump>(ChatStep.PinnedMessages(chatId, pinAfterUnpin)) { result ->
                if (result is NavResultOrCanceled.ReturnValue) {
                    viewModel.dispatchEvent(ChatViewModel.Event.JumpToMessage(result.value.messageId))
                }
            }
        }
    }
    // At the pin cap the list opens to make room, holding the refused message for the freed slot.
    LaunchedEffect(viewModel) {
        viewModel.eventFlow
            .filterIsInstance<ChatViewModel.Event.PinCapReached>()
            .collect { openPins(it.waiting.messageId) }
    }

    // The top bar's trailing slot, where the expanded deck puts its close button.
    var deckCloseAnchor by remember { mutableStateOf<Rect?>(null) }

    // The bottom bar rides the keyboard by a placement offset and the list's bottom padding
    // follows it at layout, so a keyboard frame never changes the scaffold's constraints and
    // recomposes neither the bars nor the transcript.
    val composerInsets = rememberComposerInsets()

    // Freeze the button's root bounds on open. The composer can move or lose the button
    // altogether as soon as typing starts, before the menu has finished fading out.
    var moneyButton by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var moneyAnchor by remember { mutableStateOf<Rect?>(null) }
    var moneyMenuOpen by remember { mutableStateOf(false) }
    var dropInPlace by remember { mutableStateOf(false) }
    var keyboardAtOpen by remember { mutableStateOf(false) }
    val vibrator = LocalVibrator.current
    LaunchedEffect(viewModel) {
        viewModel.eventFlow.filterIsInstance<ChatViewModel.Event.ShowMoneyMenu>().collect {
            if (moneyMenuOpen) {
                moneyMenuOpen = false
            } else {
                moneyAnchor = moneyButton?.takeIf { it.isAttached }
                    ?.boundsInRoot()?.takeUnless { it.isEmpty } ?: return@collect
                keyboardAtOpen = keyboard.visible
                dropInPlace = false
                moneyMenuOpen = true
                vibrator.tick()
            }
        }
    }

    RequestDeckLayout(modifier = Modifier.fillMaxSize()) {
    CodeScaffold(
        // The expanded request deck raises its cards over the whole screen, the bars included.
        modifier = Modifier
            .then(if (moneyMenuOpen) Modifier.clearAndSetSemantics {} else Modifier)
            .chatBackdrop(behind = deckExpanded, animationSpec = deckBackdropSpec(deckExpanded)),
        // The list runs the full height and passes under both bars, each of which fades it out
        // against the background at its own edge.
        barPlacement = ScaffoldBarPlacement.Overlay,
        topBar = {
            // The anchor rides in the top slot rather than over the list, so the transcript's top
            // inset grows by its height and the oldest message clears it. barHeight stays the bar's
            // own: the soft top edge belongs to the bar, and the anchor is glass over the scroll.
            Column {
                // The card stack the selected row draws in, walked from its neighbours as the row
                // itself walks them, so the bar can offer Save All on a stack's front.
                val selected = state.selection
                val selectionStack = remember(selected, messages.itemCount) {
                    selected ?: return@remember null
                    val rows = messages.itemSnapshotList
                    val index = rows.indexOfFirst { it?.itemKey == selected.itemKey }
                    rows.getOrNull(index)?.let { row ->
                        photoStackOf(index, row, messages.itemCount) { messages.peek(it) }
                    }
                }
                ChatTopBar(
                    navigator = navigator,
                    state = state,
                    selectionStack = selectionStack,
                    onBarHeightChange = { barHeight = it },
                    chatActionHandler = chatActionHandler,
                    dispatch = viewModel::dispatchEvent,
                    onConfirmRemove = moderation::confirmRemove,
                    trailing = {
                        // Takes no room: it marks where the expanded deck's close button goes.
                        if (state.chatType == ChatType.GROUP) {
                            Box(
                                modifier = Modifier
                                    .size(0.dp)
                                    .onGloballyPositioned { deckCloseAnchor = it.boundsInWindow() },
                            )
                        }
                    },
                )
                // From the top: this anchor, the request stack, then the pin bar. The column's height
                // is the transcript's top inset, so the oldest message clears whichever are showing.
                // Hold the last list through the exit, so the card doesn't empty as it slides away.
                var lastRequests by remember { mutableStateOf(state.joinRequests) }
                if (state.joinRequests.isNotEmpty()) lastRequests = state.joinRequests
                AnimatedVisibility(
                    visible = state.showsJoinRequestsAnchor,
                    enter = slideInVertically { -it } + fadeIn(),
                    exit = slideOutVertically { -it } + fadeOut(),
                ) {
                    JoinRequestsAnchor(
                        requests = lastRequests,
                        onReview = { keyboard.hideIfVisible { navigator.push(ChatStep.JoinRequests) } },
                        hazeState = hazeState,
                        modifier = Modifier
                            .padding(horizontal = CodeTheme.dimens.inset)
                            .padding(top = CodeTheme.dimens.grid.x2),
                    )
                }
                if (state.chatType == ChatType.GROUP && requestDeck != null) {
                    // Behind the backdrop whenever the rows are, since it sits over them: a raised
                    // message or its reaction strip reads against a sharp stack otherwise. A tap on
                    // it then dismisses the selection, as a tap on the rows does.
                    val stripBehindBackdrop = state.selection != null || state.editing != null
                    Box {
                        Box(modifier = Modifier.chatBackdrop(behind = stripBehindBackdrop)) {
                            RequestDeckStrip(
                                deck = requestDeck.cards,
                                now = requestDeck.now,
                                viewerId = viewerId,
                                transition = deckTransition,
                                onExpand = expandDeck,
                                onCycle = requestsViewModel::cycle,
                                // Straight to the swipe sheet over the chat; the card body opens details.
                                onPay = { request ->
                                    state.chatId?.let { chatId ->
                                        keyboard.hideIfVisible { requestPay.pay(chatId, request.id) }
                                    }
                                },
                            )
                        }
                        if (stripBehindBackdrop) {
                            Box(
                                modifier = Modifier
                                    .matchParentSize()
                                    .pointerInput(Unit) {
                                        detectTapGestures {
                                            viewModel.dispatchEvent(ChatViewModel.Event.ClearMessageSelection)
                                        }
                                    },
                            )
                        }
                    }
                }
                // Held through the exit, so the bar doesn't empty as it slides away.
                var lastPinBar by remember { mutableStateOf(pinBar) }
                if (pinBar != null) lastPinBar = pinBar
                // Slides down from the top bar and fades, as iOS's bar moves in from the top edge.
                // The expand alongside keeps the transcript's top inset (this column's height)
                // moving with the bar, so the oldest message never snaps under it.
                AnimatedVisibility(
                    visible = pinBar != null,
                    enter = expandVertically(expandFrom = Alignment.Top) +
                        slideInVertically { -it } + fadeIn(),
                    exit = shrinkVertically(shrinkTowards = Alignment.Top) +
                        slideOutVertically { -it } + fadeOut(),
                ) {
                    lastPinBar?.let { bar ->
                        val shown = (bar as? PinBar.Showing)?.pin
                        val spoken = remember(shown) { shown?.let(viewModel::pinPreview) }
                        val quote by produceState<ChatQuote?>(null, shown) {
                            value = shown?.let { viewModel.pinQuote(it) }
                        }
                        PinnedMessageBar(
                            bar = bar,
                            quote = quote.takeIf { shown != null },
                            spoken = spoken,
                            onTap = { keyboard.hideIfVisible { viewModel.dispatchEvent(ChatViewModel.Event.PinBarTapped) } },
                            onOpenList = { openPins(null) },
                            hazeState = hazeState,
                            modifier = Modifier
                                // Edges line up with the back button.
                                .padding(horizontal = AppBarDefaults.ControlInset)
                                .padding(top = CodeTheme.dimens.grid.x2),
                        )
                    }
                }
                if (state.wrongKey) {
                    WrongKeyBanner(
                        onLeave = { viewModel.dispatchEvent(ChatViewModel.Event.LeaveChat) },
                        modifier = Modifier
                            .padding(horizontal = CodeTheme.dimens.inset)
                            .padding(top = CodeTheme.dimens.grid.x2),
                    )
                }
                // Held through the exit for the same reason as the requests above.
                var lastReturnTitle by remember { mutableStateOf(state.returnToTitle) }
                state.returnToTitle?.let { lastReturnTitle = it }
                AnimatedVisibility(
                    visible = state.returnToTitle != null,
                    enter = slideInVertically { -it } + fadeIn(),
                    exit = slideOutVertically { -it } + fadeOut(),
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    ReturnToChatChip(
                        title = lastReturnTitle.orEmpty(),
                        onClick = { keyboard.hideIfVisible { navigator.pop() } },
                        hazeState = hazeState,
                        modifier = Modifier.padding(top = CodeTheme.dimens.grid.x2),
                    )
                }
            }
        },
        bottomBar = {
            // Behind the backdrop with the transcript while a message is raised, dimmed and blurred
            // as its rows are, and a tap on it dismisses the selection as a tap on them does. An
            // edit raises a message too, but it is the composer doing the editing, so it stays sharp.
            val behindBackdrop = state.selection != null && state.editing == null
            Box(modifier = Modifier.liftedWithKeyboard(composerInsets)) {
                Box(modifier = Modifier.chatBackdrop(behind = behindBackdrop)) {
                    Column {
                        PendingDmNotDelivered(
                            visible = state.pending?.failed == true,
                            onRetry = { viewModel.dispatchEvent(ChatViewModel.Event.SendMessage) },
                        )
                        UserControlBottomBar(
                            state = state,
                            hazeState = hazeState,
                            onAction = chatActionHandler,
                            dispatch = viewModel::dispatchEvent,
                            topBarHeight = barHeight,
                            insets = composerInsets,
                            onMoneyAnchor = { moneyButton = it },
                            mentionInvites = viewModel.mentionInvites,
                            dismissMoneyMenu = { moneyMenuOpen = false },
                        )
                    }
                }
                if (behindBackdrop) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .pointerInput(Unit) {
                                detectTapGestures {
                                    viewModel.dispatchEvent(ChatViewModel.Event.ClearMessageSelection)
                                }
                            },
                    )
                }
            }
        },
    ) { overlapPadding ->
        // The bar's top edge: its resting height plus however far the keyboard has lifted it.
        val transcriptDensity = LocalDensity.current
        val barRestHeight = overlapPadding.calculateBottomPadding()
        val transcriptBottomPx: () -> Int = remember(transcriptDensity, barRestHeight, composerInsets) {
            {
                with(transcriptDensity) {
                    with(composerInsets) { coveredPx(barRestHeight.roundToPx()) }
                }
            }
        }
        // The transcript and the info card go behind a blur together, because they are one surface
        // to the reader: legible metadata over an unreadable conversation would be the gate half
        // open. The title bar stays sharp — it is how a non-member knows what they are looking at.
        BlurredContent(
            modifier = Modifier.fillMaxSize(),
            enabled = state.obscuresTranscript,
        ) {
            CompositionLocalProvider(
                LocalUriHandler provides transcriptUriHandler,
                LocalChatMediaProgress provides mediaProgressOf,
                LocalChatPhotoSources provides photoSources,
                LocalUpdateAppAction provides updateAppAction,
                LocalPaymentRequestCards provides requestCards,
            ) {
                // Held for the saved link previews, 300 ms at most and the first chat only.
                if (previewsReady) {
                    MessageList(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("chat_message_list")
                            .softTopEdge(ChatTopEdge.blurHold(barHeight))
                            .hazeSource(hazeState)
                            // Inside the edge blur and the haze, so a photo landing under the bars
                            // passes behind them the way its bubble does.
                            .chatPhotoTranscript(
                                sources = photoSources,
                                top = barHeight,
                                bottomPx = transcriptBottomPx,
                            ),
                        state = state,
                        contentPadding = overlapPadding,
                        messages = messages,
                        separatorConfig = state.separatorConfig,
                        otherReadPointer = otherReadPointer,
                        onAction = chatActionHandler,
                        linkCardResolution = viewModel.linkCardResolution,
                        onJumpConsumed = { viewModel.dispatchEvent(ChatViewModel.Event.JumpConsumed) },
                        topBarBottom = barHeight,
                        unreadBelowCount = unreadBelowCount,
                        onUserScrolled = { viewModel.dispatchEvent(ChatViewModel.Event.UserScrolledTranscript) },
                        onReturnToOrigin = { viewModel.dispatchEvent(ChatViewModel.Event.ReturnToOrigin) },
                        onOriginsReached = { viewModel.dispatchEvent(ChatViewModel.Event.ReturnOriginsReached(it)) },
                        onReachedNewest = { viewModel.dispatchEvent(ChatViewModel.Event.ReturnStackCleared) },
                        viewerCanInvite = viewerCanInvite,
                        onInvitePeople = {
                            viewModel.dispatchEvent(
                                ChatViewModel.Event.InviteSheetOpened(GroupInviteSheetSource.CHAT)
                            )
                            // Both branches of the group profile's Share button; see GroupProfileScreen.
                            // The composer may have the keyboard up; it closes before the sheet opens.
                            scope.launch {
                                // Straight to the share sheet, not the host's Invite People sheet;
                                // the profile's Share button still opens that one.
                                val approve = state.chatId?.let { inviteHost.approveOn(it) } == true
                                keyboard.hideIfVisible {
                                    // Read as the sheet opens, not as this row was drawn: the
                                    // waits above can outlast a change to the permission.
                                    val current = viewModel.stateFlow.value
                                    val canInvite = inviteHost.mayShareInviteLink(current.chatId, current.viewerState)
                                    navigator.openInvitePeople(invitePeopleTarget(canInvite, approve))
                                }
                            }
                        },
                        composerInsets = composerInsets,
                    )
                }
            }
        }
        // Outside the blur: a message link that lands where the transcript is withheld still shows
        // the message it points at, over the placeholder rows, between the bars.
        state.gatedLanding?.let { item ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(overlapPadding),
                contentAlignment = Alignment.Center,
            ) {
                GatedLandingRow(item = item)
            }
        }
    }

    val sendBackSheet by viewModel.sendBackSheet.collectAsStateWithLifecycle()
    SendBackSheetHost(
        sheet = sendBackSheet,
        onConfirm = viewModel::confirmSendBack,
        onDismiss = viewModel::dismissSendBack,
    )

    // In-window, over the conversation and the deck, so the bottom bar draws above it.
    val requestPayCurrencies by requestPay.collectionCurrencies.collectAsStateWithLifecycle()
    val requestPayFunding by requestPay.fundingUi.collectAsStateWithLifecycle()
    RequestPaySheet(
        pay = requestPayState,
        members = requestPayMembers,
        token = requestPayToken,
        actions = requestPay.actions,
        collectionCurrencies = requestPayCurrencies,
        onPickCollectionCurrency = requestPay::pickCollectionCurrency,
        funding = requestPayFunding,
        onAddAndPay = requestPay.onAddAndPay,
        onDepositUsdc = requestPay::depositUsdc,
        onPayAnotherWay = requestPay::payAnotherWay,
        onCancelPaymentMethod = requestPay::cancelPaymentMethod,
    )
    val requestPayTrayFunding by requestPay.payFunding.collectAsStateWithLifecycle()
    PaymentRequestPayTraySheet(
        pay = requestPayState,
        members = requestPayMembers,
        funding = requestPayTrayFunding,
        details = requestPayFunding?.details,
        resources = requestPay.resources,
        onSwipe = requestPay::swipeToPay,
        onAddAndPay = requestPay.onAddAndPay,
        onPickCurrency = requestPay::pickTrayCurrency,
        onTryAgain = requestPay::tryAgain,
        onDepositUsdc = requestPay::depositUsdcFromTray,
        onPayAnotherWay = requestPay::payAnotherWayFromTray,
        onDismiss = requestPay.actions.onDismiss,
    )
    if (requestDeck != null) {
        ExpandedRequests(
            deck = requestDeck.cards,
            now = requestDeck.now,
            viewerId = viewerId,
            expanded = requestDeck.expanded,
            transition = deckTransition,
            top = barHeight,
            closeAnchor = deckCloseAnchor,
            onCollapse = { requestsViewModel.setExpanded(false) },
            onOpen = openRequest,
        )
    }

    // The chat is the top screen only when nothing is drawn over it: another route above this
    // chat or this flow step, a dialog, the in-screen sheets and viewer, or a chat that is itself
    // inside a sheet (its entry is then not the root's top).
    val dialogsShowing by BottomBarManager.messages.collectAsStateWithLifecycle()
    val mentionInviteTray = viewModel.mentionInvites?.tray?.collectAsStateWithLifecycle()?.value
    val nothingOnTop = chatNothingOnTop(
        rootTopKey = navigator.rootNavigator.currentRouteKey,
        flowTopKey = navigator.currentRouteKey,
        overlaysShowing = moneyMenuOpen ||
            dialogsShowing.isNotEmpty() ||
            openPhoto != null ||
            sendBackSheet != null ||
            requestPayState.open ||
            deckExpanded ||
            mentionInviteTray != null,
    )
    ChatCashBillEffect(viewModel = viewModel, nothingOnTop = nothingOnTop, keyboardUp = { keyboard.visible })

    // A full-screen destination over the chat ends the watch that decides its received bills; a
    // sheet, dialog or menu does not, so this reads the two routes and not `overlaysShowing`. Leaving
    // composition counts as covered, since the entry can live on under another route with its
    // active-chat claim still set.
    val conversationCovered = navigator.rootNavigator.currentRouteKey !is AppRoute.Messaging.Chat ||
        navigator.currentRouteKey !is ChatStep.Conversation
    if (moneyAnchor != null && !dropInPlace) {
        val drop = keyboard.visible != keyboardAtOpen || state.chatInputState.text.isNotEmpty() ||
            state.stagedPhotos.isNotEmpty() || conversationCovered || !state.sendsToMembers ||
            state.replacesComposer || state.isReadOnlySpeaker || state.wrongKey
        LaunchedEffect(drop) {
            if (drop) {
                dropInPlace = true
                moneyMenuOpen = false
            }
        }
    }
    moneyAnchor?.let { anchor ->
        MoneyMenuOverlay(
            anchor = anchor,
            cashSymbol = state.cashSymbol,
            isOpen = moneyMenuOpen,
            dropInPlace = dropInPlace,
            keyboardUp = keyboardAtOpen,
            canSend = (state.subject as? ChatSubject.Group)?.mayHaveOthers ?: true,
            onDismiss = { moneyMenuOpen = false },
            onReopen = { viewModel.dispatchEvent(ChatViewModel.Event.OnSendCash) },
            onClosed = { moneyAnchor = null },
            onPick = { action ->
                if (moneyMenuOpen) {
                    dropInPlace = keyboard.visible
                    moneyMenuOpen = false
                    keyboard.hideIfVisible { viewModel.dispatchEvent(action.event) }
                }
            },
        )
    }
    state.chatId?.let { watchedChat ->
        DisposableEffect(watchedChat, conversationCovered) {
            viewModel.setConversationCovered(watchedChat, conversationCovered)
            onDispose { viewModel.setConversationCovered(watchedChat, true) }
        }
    }

    viewModel.mentionInvites?.let { offers ->
        MentionInviteTrayHost(
            offers = offers,
            navigator = navigator,
            onRestoreKeyboard = { viewModel.dispatchEvent(ChatViewModel.Event.OnStartMessageInput) },
        )
    }

    openPhoto?.let { opened ->
        // The bubble the photo opened from is a snapshot; the strip highlights the live picks.
        // The actions below are for the photo on screen, which is the stack's page, not always the
        // front photo the viewer opened on.
        val shown = openPhotoSet.getOrNull(openPhotoPage) ?: opened
        val live by remember(shown.messageId) { viewModel.selfReactionsOf(shown.messageId) }
            .collectAsStateWithLifecycle(initialValue = null)
        val bubble = shown.withLiveSelfReactions(live)
        ChatPhotoOverlay(
            messageId = opened.messageId,
            pages = openPhotoSet.map { ChatPhotoPage(it.messageId, savablePhoto(it)) },
            onPageChange = { openPhotoPage = it },
            sources = photoSources,
            onClosed = {
                openPhoto = null
                openPhotoSet = emptyList()
                openPhotoPage = 0
            },
            onSaveResult = { saved -> viewModel.dispatchEvent(ChatViewModel.Event.PhotoSaveResult(saved)) },
            // The same actions the message's context menu offers, gated by the same capabilities.
            // React sends the event the menu's strip does, and the strip is built the same way.
            onReact = if (bubble.canReact) {
                { emoji ->
                    viewModel.dispatchEvent(
                        ChatViewModel.Event.ToggleReaction(bubble.messageId, emoji, clearsSelection = true)
                    )
                }
            } else null,
            reactionStrip = state.reactionStripFor(bubble),
            ownReactions = bubble.ownReactionEmoji(),
            onOpenPicker = { navigator.push(ChatStep.ReactionPicker(bubble.messageId)) },
            // Reply sets the strip the way the menu's Reply does; the overlay closes itself.
            onReply = if (MessageCapability.Reply in bubble.capabilities) {
                { viewModel.dispatchEvent(ChatViewModel.Event.ReplyRequested(bubble)) }
            } else null,
            onForward = if (MessageCapability.Link in bubble.capabilities) {
                { navigator.openMessageShare(bubble.messageId) }
            } else null,
        )
    }
    }
}

/**
 * Opens You ([AppRoute.Menu.OwnProfile]) over the chat for a mention or card that leads to the viewer,
 * so Back returns to the chat. The root navigator ignores a push of the route already on top, so a
 * second tap does not stack another You.
 */
fun CodeNavigator.pushOwnProfile() = rootNavigator.push(AppRoute.Menu.OwnProfile)
