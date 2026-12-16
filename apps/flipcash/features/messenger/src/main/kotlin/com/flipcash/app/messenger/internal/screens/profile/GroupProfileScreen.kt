package com.flipcash.app.messenger.internal.screens.profile

import android.os.Parcelable
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import com.getcode.ui.core.drawnMarker
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.analytics.GroupInviteSheetSource
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.LocalUserManager
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.core.chat.ChatStep
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.app.core.chat.ReportSubject
import com.flipcash.app.core.tokens.TokenInfoEntry
import com.flipcash.app.messenger.internal.ChatSubject
import com.flipcash.app.messenger.internal.ChatViewModel
import com.flipcash.app.messenger.internal.invites.InviteAccessKey
import com.flipcash.app.messenger.internal.invites.InviteHostViewModel
import com.flipcash.app.messenger.internal.rememberMutedLabel
import com.flipcash.app.messenger.internal.screens.components.ChatSubjectAvatar
import com.flipcash.app.messenger.internal.screens.openGroupInfoInvite
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.BlobAccessContext
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.SampledChatter
import com.flipcash.shared.chat.RequestAge
import com.flipcash.shared.common.ui.profile.ChattingGridItem
import com.flipcash.shared.common.ui.profile.GroupChattingGrid
import com.flipcash.shared.common.ui.profile.ProfileActionButton
import com.flipcash.shared.common.ui.profile.ProfileHeader
import com.flipcash.shared.common.ui.profile.ProfilePinnedActionBar
import com.flipcash.shared.common.ui.profile.ProfileStatusChip
import com.flipcash.shared.common.ui.profile.ProfileTopScrollEdge
import com.flipcash.shared.common.ui.profile.isCoverUnderBar
import com.flipcash.shared.common.ui.profile.chatterName
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.navigation.flow.rememberFlowNavigator
import com.getcode.navigation.scenes.InWindowTraySheet
import com.getcode.navigation.scenes.rememberInWindowSheetState
import com.getcode.opencode.model.core.ID
import com.getcode.solana.keys.Mint
import com.getcode.theme.LocalDarkColorScheme
import com.getcode.theme.ProvideColorScheme
import com.getcode.theme.SystemBarIcons
import com.getcode.theme.CodeTheme
import com.getcode.theme.bleed.BleedPalette
import com.getcode.theme.bleed.bleedBlend
import com.getcode.ui.components.AppBarDefaults
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.components.BottomScrollEdge
import com.getcode.ui.components.CircularIconButton
import com.getcode.ui.components.FlipcashIcon
import com.getcode.ui.components.SubmenuDropdownMenu
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonDefaults
import com.getcode.ui.components.button.FlipcashButtonSize
import com.getcode.ui.components.button.FlipcashButtonStyle
import com.getcode.ui.components.tray.TrayPage
import com.getcode.ui.components.tray.TrayStack
import com.getcode.ui.components.tray.rememberTrayFlow
import com.getcode.ui.core.bottomEdgePadding
import com.getcode.ui.theme.CodeScaffold
import com.getcode.util.resources.icons.CentralIcon
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/**
 * The group's own profile, reached from the info card at the head of its transcript: a public
 * group's cover-coloured page ([PublicGroupProfile]), or a private group's shared profile layout.
 * A group not yet loaded gets a plain page, so neither layout draws and then swaps.
 *
 * Driven by the conversation's [ChatViewModel] rather than one of its own: the title, picture,
 * rules and membership are state the transcript already holds and keeps current. What is specific
 * to this screen (who is chatting, the pinned action's standing, the names of the tokens the rules
 * ask for) is loaded or derived there too, keyed off [ChatViewModel.Event.GroupProfileOpened].
 *
 * Leave Chat ends the scroll for a member. Opened from the chat, nothing is pinned, since the chat
 * is one back away; otherwise Open Chat is pinned.
 */
@Composable
internal fun GroupProfileScreen(viewModel: ChatViewModel) {
    val flowNavigator = rememberFlowNavigator<ChatStep, Parcelable>()
    val openMemberStep = rememberMemberStepOpener(viewModel) { flowNavigator.navigateTo(it) }
    val navigator = LocalCodeNavigator.current
    val state by viewModel.stateFlow.collectAsStateWithLifecycle()
    val group = state.subject as? ChatSubject.Group
    val viewerId = LocalUserManager.current?.accountId
    val isMember = group?.isMember == true
    val inviteHost = hiltViewModel<InviteHostViewModel>()
    val canInviteByChat by inviteHost.canInvite.collectAsStateWithLifecycle()
    val inviteAnswer by inviteHost.answeredFor.collectAsStateWithLifecycle()
    // The answer is the server's, not the cached chat's, and it is asked for again when the
    // viewer's own grant moves under an open page.
    val accessKey = inviteAccessKey(state)
    val canInvite = accessKey != null && inviteAnswer == accessKey && canInviteByChat[accessKey.chatId] == true
    LaunchedEffect(accessKey) { inviteHost.resolveAccess(accessKey) }
    // While a private leave is out this page goes nowhere: its answer replaces the whole stack.
    val unlessLeaving: (() -> Unit) -> Unit = { action ->
        if (viewModel.stateFlow.value.privateLeave == null) action()
    }
    val moderation = state.viewerState?.permissions?.moderation
    val canModerate = isMember && (moderation?.canSilence == true || moderation?.canBan == true)

    // Each time the screen is entered, not once per flow: the view model outlives this screen, and
    // who is chatting moves between visits.
    LaunchedEffect(viewModel, state.chatId) {
        if (state.chatId != null) viewModel.dispatchEvent(ChatViewModel.Event.GroupProfileOpened)
    }

    // Leaving exits the whole chat flow rather than popping this screen, landing back on the chat
    // list: a group you have left is not a conversation you are still in, and closing to the
    // transcript would leave you reading it from behind the gate you just put yourself outside of.
    // FlowHost.onExit pops the Chat route.
    LaunchedEffect(viewModel) {
        viewModel.eventFlow
            .filterIsInstance<ChatViewModel.Event.LeftChat>()
            .collect { flowNavigator.exitCanceled() }
    }

    // Back is held while a private leave is out. The landing itself is the flow's
    // (PrivateLeaveLandingEffect).
    BackHandler(enabled = state.privateLeave != null) {}

    // The chat is usually the screen underneath. A flow opened on the profile
    // (AppRoute.Messaging.Chat.openOnProfile) has nothing underneath, so the transcript is pushed on
    // top and back from it returns here, as iOS does. Read once: back pops the stack before this
    // screen finishes animating out, and a live read would bring the pinned bar back for the exit.
    val openedFromChat = remember { flowNavigator.canGoBack }

    val openChat: () -> Unit = {
        if (openedFromChat) {
            flowNavigator.back()
        } else {
            flowNavigator.navigateTo(ChatStep.Conversation)
        }
    }
    val leave: () -> Unit = { viewModel.dispatchEvent(ChatViewModel.Event.LeaveChat) }
    val share: () -> Unit = {
        viewModel.dispatchEvent(ChatViewModel.Event.InviteSheetOpened(GroupInviteSheetSource.PROFILE))
        // A host sees the link card sheet (frame 1m); a member without can_invite keeps the single
        // join link.
        navigator.openGroupInfoInvite(inviteHost.isAuthorized(inviteAccessKey(viewModel.stateFlow.value))) {
            flowNavigator.navigateTo(ChatStep.ManageInvites)
        }
    }
    // Server-computed, and absent for a non-member, so an unresolved viewer state reads as "may
    // not edit" rather than a permission re-derived here.
    val canEdit = state.viewerState?.permissions?.canEdit == true
    // A wrong key keeps the page it had; a member on the way out keeps this one until they land.
    val joinedPrivate = group?.isPrivate == true && !state.wrongKey && (isMember || state.privateLeave != null)
    val menu: @Composable (hazeState: HazeState?) -> Unit = { hazeState ->
        GroupProfileOverflow(
            group = group,
            items = if (joinedPrivate) {
                joinedPrivateMenuActions(
                    isLobbyHost = state.isLobbyHost,
                    waiting = state.joinRequests.size,
                    canInvite = canInvite,
                    canModerate = canModerate,
                )
            } else {
                groupProfileMenuActions(isMember, canModerate = canModerate)
            },
            waiting = state.joinRequests.size,
            hazeState = hazeState,
            onSilenced = { unlessLeaving { flowNavigator.navigateTo(ChatStep.SilencedMembers) } },
            onRemoved = { unlessLeaving { flowNavigator.navigateTo(ChatStep.RemovedMembers) } },
            onItem = { item ->
                unlessLeaving { when (item) {
                    GroupProfileMenuAction.Moderation -> Unit
                    GroupProfileMenuAction.JoinRequests -> flowNavigator.navigateTo(ChatStep.JoinRequests)
                    GroupProfileMenuAction.InviteLinks ->
                        if (inviteHost.isAuthorized(inviteAccessKey(viewModel.stateFlow.value))) {
                            flowNavigator.navigateTo(ChatStep.ManageInvites)
                        }
                    GroupProfileMenuAction.Encryption -> navigator.push(
                        if (group?.isPrivate == true) {
                            AppRoute.Messaging.E2eePrivateGroupInfo
                        } else {
                            AppRoute.Messaging.E2eeGroupInfo
                        }
                    )
                    // The picker handles muting and unmuting both; pushed on the outer navigator,
                    // as it is a top-level route.
                    GroupProfileMenuAction.Mute -> state.chatId?.let { chatId ->
                        navigator.push(AppRoute.Messaging.MuteChat(chatId, ChatType.GROUP))
                    }
                    GroupProfileMenuAction.Report,
                    GroupProfileMenuAction.ReportGroup -> state.chatId?.let { chatId ->
                        navigator.push(AppRoute.Messaging.Report(ReportSubject.Chat(chatId)))
                    }
                } }
            },
        )
    }

    val openChatter: (SampledChatter) -> Unit = { chatter ->
        chatter.userProfile.userId?.let { userId ->
            // Straight to the person's sheet: resolving a DM destination first would send a tap on
            // a portrait to a chat.
            openMemberStep(
                memberTapStep(
                    participant = ChatParticipant.TipUser(userId, chatter.userProfile),
                    origin = ProfileOrigin.GroupMember,
                    viewerId = viewerId,
                )
            )
        }
    }

    when {
        group == null -> CodeScaffold { padding ->
            Box(Modifier.fillMaxSize().padding(padding).testTag("group_profile_screen")) {
                AppBarWithTitle(onBackIconClicked = { flowNavigator.back() })
            }
        }

        !group.isPrivate -> PublicGroupScreen(
            group = group,
            state = state,
            isMember = isMember,
            canEdit = canEdit,
            foot = GroupProfileFoot.resolve(isMember = isMember, openedFromChat = openedFromChat, privateJoin = null),
            onBack = { flowNavigator.back() },
            onOpenChat = openChat,
            onLeave = leave,
            onShare = share,
            onEdit = { flowNavigator.navigateTo(ChatStep.EditGroup) },
            onToken = { token -> navigator.push(AppRoute.Token.Info(token.mint, TokenInfoEntry.Chat)) },
            onOpenChatter = openChatter,
            menu = { menu(null) },
        )

        joinedPrivate -> JoinedPrivateGroupScreen(
            viewModel = viewModel,
            state = state,
            group = group,
            canEdit = canEdit,
            foot = GroupProfileFoot.resolve(isMember = true, openedFromChat = openedFromChat, privateJoin = null),
            viewerId = viewerId,
            onBack = { if (state.privateLeave == null) flowNavigator.back() },
            onOpenChat = { unlessLeaving(openChat) },
            onInvite = { unlessLeaving(share) },
            onEdit = { unlessLeaving { flowNavigator.navigateTo(ChatStep.EditGroup) } },
            onMembers = { unlessLeaving { flowNavigator.navigateTo(ChatStep.Members) } },
            onOpenMember = { step -> unlessLeaving { openMemberStep(step) } },
            menu = { menu(it) },
        )

        else -> PrivateGroupScreen(
            state = state,
            group = group,
            isMember = isMember,
            canEdit = canEdit,
            openedFromChat = openedFromChat,
            viewerId = viewerId,
            onBack = { flowNavigator.back() },
            onOpenChat = openChat,
            onLeave = leave,
            onShare = share,
            onEdit = { flowNavigator.navigateTo(ChatStep.EditGroup) },
            onJoinRequests = { flowNavigator.navigateTo(ChatStep.JoinRequests) },
            onMembers = { flowNavigator.navigateTo(ChatStep.Members) },
            onOpenMember = openMemberStep,
            onRequestToJoin = { viewModel.dispatchEvent(ChatViewModel.Event.RequestToJoin) },
            onCancelRequest = { viewModel.dispatchEvent(ChatViewModel.Event.CancelJoinRequest) },
            menu = { menu(it) },
        )
    }
}

/**
 * A public group's profile: the requirements and pulse cards on the cover-coloured page, the
 * chatters tray behind the facepile, and the tray's pick opened only once the tray has gone.
 */
@Composable
private fun PublicGroupScreen(
    group: ChatSubject.Group,
    state: ChatViewModel.State,
    isMember: Boolean,
    canEdit: Boolean,
    foot: GroupProfileFoot,
    onBack: () -> Unit,
    onOpenChat: () -> Unit,
    onLeave: () -> Unit,
    onShare: () -> Unit,
    onEdit: () -> Unit,
    onToken: (PublicGroupToken) -> Unit,
    onOpenChatter: (SampledChatter) -> Unit,
    menu: @Composable () -> Unit,
) {
    val requirements = remember(group.rules) { GroupBalanceRequirements.from(group.rules) }
    val tokens = state.ruleTokens
    // A token the rules name gets a greyed chip until its name lands; one that never resolves
    // stops holding its place after a moment, and the tile reads as a bare amount.
    var namesTimedOut by remember(requirements) { mutableStateOf(false) }
    LaunchedEffect(requirements) {
        delay(RuleNameHold)
        namesTimedOut = true
    }
    val tiles = requirements?.let { PublicGroupRequirementTile.tiles(it) }.orEmpty().map { tile ->
        val token = tile.token(tokens)
        RequirementTileContent(
            purpose = tile.purpose,
            // No token name: the tile names the token beside the amount.
            amount = holdingLabel(tile.rule, tokens, namesToken = false),
            token = token,
            isNamingToken = token == null && tile.mintNeedingName != null && !namesTimedOut,
        )
    }
    val yourBalance = requirements?.let { (it.join ?: it.chat) }?.let { rule ->
        state.profileStanding?.yourBalance?.let { holdingLabel(it, rule.mints.firstOrNull()?.let { m -> Mint(m.bytes) }, tokens) }
    }
    val now by rememberMinuteClock(state.chatters)
    val pulse = remember(state.chatters, now) {
        if (isChattingGridVisible(isPrivate = false, chatters = state.chatters)) PublicGroupPulse.of(state.chatters, now) else null
    }

    var listingChatters by remember { mutableStateOf(false) }
    // The benchmark's content marker waits for the rule tokens' names, or their timeout.
    val namesReady = tiles.none { it.isNamingToken }

    Box(
        Modifier
            .fillMaxSize()
            .then(if (namesReady) Modifier.drawnMarker("group_profile_content") else Modifier),
    ) {
        PublicGroupProfile(
            content = PublicGroupProfileContent(
                title = group.title,
                memberCount = group.memberCount,
                description = group.description,
                cover = group.coverPicture,
                avatar = group.picture,
                access = BlobAccessContext.ChatProfile(group.chatId),
                requirements = tiles,
                yourBalance = yourBalance,
                pulse = pulse,
                host = state.chatters.firstOrNull { it.isCreator },
            ),
            now = now,
            onBack = onBack,
            onSelectPerson = onOpenChatter,
            onSeeChatters = { listingChatters = true },
            onToken = onToken,
            menu = { menu() },
            accessory = {
                val mutedLabel = rememberMutedLabel(state.viewerState)
                if (isMember && mutedLabel != null) {
                    ProfileStatusChip(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .padding(bottom = PublicGroupLook.AvatarRing),
                        icon = Icons.Outlined.NotificationsOff,
                        text = mutedLabel,
                        compactText = stringResource(R.string.label_muted),
                    )
                }
            },
            actions = {
                if (canEdit) {
                    PublicGroupOutlineButton(
                        text = stringResource(R.string.title_editGroup),
                        onClick = onEdit,
                        modifier = Modifier.testTag("chat-profile-edit"),
                    )
                }
                // Always offered: the link is the chat's id, so a non-member can hand it out as
                // well as a member can.
                val shareDescription = stringResource(R.string.action_shareGroup)
                PublicGroupOutlineButton(
                    text = stringResource(R.string.action_share),
                    onClick = onShare,
                    modifier = Modifier
                        .testTag("chat-profile-share")
                        .semantics { contentDescription = shareDescription },
                )
            },
            footer = if (foot.leaves) {
                {
                    PublicGroupClosingButton(
                        text = stringResource(R.string.action_leaveChat),
                        isLoading = state.leaving,
                        onClick = onLeave,
                        modifier = Modifier.testTag("chat-profile-leave"),
                    )
                }
            } else null,
            pinned = if (foot.pinsOpenChat) {
                {
                    // Open Chat in every standing, as in the design: a viewer short of a minimum
                    // is told so, and buys, on the chat's own gate.
                    FlipcashButton(
                        text = stringResource(R.string.action_openChat),
                        onClick = onOpenChat,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("group-profile-cta"),
                    )
                }
            } else null,
        )

        if (listingChatters) {
            ChattersTray(
                chatters = state.chatters,
                onDismiss = { listingChatters = false },
                onPicked = onOpenChatter,
            )
        }
    }
}

/**
 * Everyone in a public group's chatter sample, opened from the pulse card's facepile: the Chatting
 * grid in a tray that scrolls once it outgrows [ChattersTrayMaxGridHeight]. A pick closes the tray
 * first and opens the person only once it has gone, so their sheet never races the tray's exit.
 */
@Composable
internal fun ChattersTray(
    chatters: List<SampledChatter>,
    onDismiss: () -> Unit,
    onPicked: (SampledChatter) -> Unit,
) {
    val sheet = rememberInWindowSheetState()
    val scope = rememberCoroutineScope()
    val flow = rememberTrayFlow(ChattersStep)
    val unknownName = stringResource(R.string.title_unnamedUser)
    val items = remember(chatters, unknownName) { chatters.toGridItems(unknownName) }
    val close: (SampledChatter?) -> Unit = { picked ->
        scope.launch {
            sheet.hide()
            onDismiss()
            picked?.let(onPicked)
        }
    }
    InWindowTraySheet(state = sheet, onDismissRequest = onDismiss) {
        TrayStack(flow = flow, onClose = { close(null) }, actions = { emptyList() }) {
            TrayPage(title = null) {
                Column(
                    Modifier
                        .heightIn(max = ChattersTrayMaxGridHeight)
                        .verticalScroll(rememberScrollState()),
                ) {
                    GroupChattingGrid(
                        chatters = items,
                        onOpen = { item -> close(chatters.firstOrNull { it.userProfile.userId == item.userId }) },
                    )
                }
            }
        }
    }
}

private object ChattersStep

/** The tallest the grid gets before it scrolls: its title and about four rows, which fits the smallest phone. */
private val ChattersTrayMaxGridHeight = 440.dp

/** The sample as the Chatting grid draws it; anyone without an id is left out. */
private fun List<SampledChatter>.toGridItems(unknownName: String): List<ChattingGridItem> = mapNotNull { chatter ->
    val profile = chatter.userProfile
    val userId = profile.userId ?: return@mapNotNull null
    ChattingGridItem(
        userId = userId,
        name = chatterName(profile.displayName, profile.username, unknownName),
        picture = profile.profilePicture,
        isHost = chatter.isCreator,
    )
}

/** An outline pill under the bio, stroked and labelled in the page's secondary colour; iOS's `PublicGroupOutlineButtonStyle`. */
@Composable
internal fun PublicGroupOutlineButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val style = BleedPalette.current.secondaryStyle
    FlipcashButton(
        text = text,
        onClick = onClick,
        style = FlipcashButtonStyle.Outline,
        size = FlipcashButtonSize.Compact,
        contentColor = style.color,
        // The whole pill, stroke and label, draws additively when the palette's secondary is vibrant.
        modifier = modifier.bleedBlend(style),
    )
}

/**
 * The action that closes the stack, Leave Chat: a full-width capsule on the cards' surface, its
 * label in the palette's secondary colour for that surface; iOS's `PublicGroupClosingButtonStyle`.
 */
@Composable
internal fun PublicGroupClosingButton(text: String, isLoading: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val palette = BleedPalette.current
    val label = palette.controlSecondaryStyle
    FlipcashButton(
        onClick = onClick,
        style = FlipcashButtonStyle.Subtle,
        isLoading = isLoading,
        enabled = !isLoading,
        containerColor = palette.controlTint,
        contentColor = label.color,
        modifier = modifier.fillMaxWidth(),
    ) {
        BleedText(text = text, style = label, textStyle = FlipcashButtonDefaults.labelStyle, maxLines = 1)
    }
}

/**
 * A private group's profile: the shared profile header with the group's cover, its members, and
 * the host's join requests. Leave Chat ends the scroll for any member; a non-member asks in, or
 * waits, from the pinned bar.
 */
@Composable
private fun PrivateGroupScreen(
    state: ChatViewModel.State,
    group: ChatSubject.Group,
    isMember: Boolean,
    canEdit: Boolean,
    openedFromChat: Boolean,
    viewerId: ID?,
    onBack: () -> Unit,
    onOpenChat: () -> Unit,
    onLeave: () -> Unit,
    onShare: () -> Unit,
    onEdit: () -> Unit,
    onJoinRequests: () -> Unit,
    onMembers: () -> Unit,
    onOpenMember: (ChatStep) -> Unit,
    onRequestToJoin: () -> Unit,
    onCancelRequest: () -> Unit,
    menu: @Composable (HazeState) -> Unit,
) {
    // A private group's non-member has no chat to open: no envelope, no transcript. The profile is
    // where they ask in, and where they wait.
    val privateJoin = PrivateGroupJoin.resolve(
        isPrivate = true,
        isMember = group.isMember,
        requestedAt = state.lobbyRequestedAt,
    )
    val foot = GroupProfileFoot.resolve(isMember = isMember, openedFromChat = openedFromChat, privateJoin = privateJoin)
    var pinnedHeight by remember { mutableStateOf(0.dp) }
    // Opened from the chat, back already returns to it, so nothing is pinned.
    val clearance = if (openedFromChat && privateJoin == null) 0.dp else pinnedHeight
    val hazeState = rememberHazeState()

    CodeScaffold { padding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .testTag("group_profile_screen"),
        ) {
            val scrollState = rememberScrollState()
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    // The whole page, so the pinned bar and the top edge blur whatever scrolls under them.
                    .hazeSource(hazeState)
                    .verticalScroll(scrollState)
                    // At least a screen tall, so a short page can hold Leave Chat to the bottom.
                    .heightIn(min = maxHeight)
                    .padding(bottom = clearance)
                    .drawnMarker("group_profile_content"),
            ) {
                ProfileHeader(
                    cover = group.coverPicture,
                    access = BlobAccessContext.ChatProfile(group.chatId),
                    avatar = { modifier ->
                        ChatSubjectAvatar(subject = group, modifier = modifier)
                    },
                    title = group.title,
                    // No member count under the name; the avatar row and body carry the group.
                    subtitle = null,
                    body = group.description?.takeIf { it.isNotBlank() },
                    onCover = {
                        val mutedLabel = rememberMutedLabel(state.viewerState)
                        if (isMember && mutedLabel != null) {
                            // On the cover's bottom edge so a late mute state never shifts the
                            // header, and the action row keeps its width for Edit Group and Share.
                            ProfileStatusChip(
                                modifier = Modifier.weight(1f, fill = false),
                                overCover = true,
                                icon = Icons.Outlined.NotificationsOff,
                                text = mutedLabel,
                                compactText = stringResource(R.string.label_muted),
                            )
                        }
                    },
                    actions = {
                        if (canEdit) {
                            ProfileActionButton(
                                text = stringResource(R.string.title_editGroup),
                                onClick = onEdit,
                            )
                        }
                        ProfileActionButton(
                            icon = ImageVector.vectorResource(R.drawable.ic_share_os),
                            contentDescription = stringResource(R.string.action_share),
                            onClick = onShare,
                        )
                    },
                )

                PrivateGroupNote(
                    modifier = Modifier
                        .padding(horizontal = CodeTheme.dimens.inset)
                        .padding(top = CodeTheme.dimens.staticGrid.x3),
                    summary = stringResource(
                        R.string.subtitle_privateGroupMembers,
                        pluralStringResource(
                            R.plurals.subtitle_memberCount,
                            group.memberCount.toInt(),
                            group.memberCount.toString(),
                        ),
                    ),
                    detail = stringResource(R.string.subtitle_hostApprovesJoins),
                )

                // The host's way into Join Requests; gone when nobody is waiting.
                AnimatedVisibility(
                    visible = state.isLobbyHost && state.joinRequests.isNotEmpty(),
                    enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
                    exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
                ) {
                    var shownCount by remember { mutableStateOf(state.joinRequests.size) }
                    if (state.joinRequests.isNotEmpty()) shownCount = state.joinRequests.size
                    JoinRequestsCard(
                        modifier = Modifier
                            .padding(horizontal = CodeTheme.dimens.inset)
                            .padding(top = CodeTheme.dimens.staticGrid.x4),
                        count = shownCount,
                        onClick = onJoinRequests,
                    )
                }

                val unknownName = stringResource(R.string.title_unnamedUser)
                // A private group's members see its roster instead of a sample: creator first,
                // then the newest joins, with the count opening the full list (node 11210:68).
                // Until the server lists the roster, the grid shows who this device knows,
                // without a count: there is no full list to open.
                val hasRoster = state.members.isNotEmpty()
                val gridMembers = if (hasRoster) state.members else state.knownMembers
                val members = remember(gridMembers, unknownName) {
                    gridMembers.take(MembersGridLimit).map { member ->
                        val profile = member.userProfile
                        ChattingGridItem(
                            userId = member.userId,
                            name = chatterName(profile.displayName, profile.username, unknownName),
                            picture = profile.profilePicture,
                            isHost = member.userId == group.creator,
                        )
                    }
                }
                AnimatedVisibility(
                    visible = members.isNotEmpty(),
                    enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
                    exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
                ) {
                    GroupChattingGrid(
                        modifier = Modifier
                            .padding(horizontal = CodeTheme.dimens.inset)
                            .padding(top = CodeTheme.dimens.staticGrid.x6),
                        chatters = members,
                        title = stringResource(R.string.title_members),
                        count = if (hasRoster) group.memberCount.toString() else null,
                        onShowAll = onMembers,
                        onOpen = { item ->
                            val member = gridMembers.firstOrNull { it.userId == item.userId }
                                ?: return@GroupChattingGrid
                            onOpenMember(
                                memberTapStep(
                                    participant = ChatParticipant.TipUser(item.userId, member.userProfile),
                                    origin = ProfileOrigin.GroupMember,
                                    viewerId = viewerId,
                                )
                            )
                        },
                    )
                }

                if (foot.leaves) {
                    // Takes up whatever the page leaves over; nothing once it scrolls.
                    Spacer(modifier = Modifier.weight(1f))
                    FlipcashButton(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = CodeTheme.dimens.inset)
                            .padding(top = CodeTheme.dimens.staticGrid.x6)
                            .testTag("chat-profile-leave"),
                        style = FlipcashButtonStyle.Subtle,
                        text = stringResource(R.string.action_leaveChat),
                        isLoading = state.leaving,
                        enabled = !state.leaving,
                        onClick = onLeave,
                    )
                }
                Box(
                    modifier = Modifier
                        .then(if (openedFromChat) Modifier.navigationBarsPadding() else Modifier)
                        .padding(bottom = if (foot.leaves) CodeTheme.dimens.staticGrid.x2 else CodeTheme.dimens.staticGrid.x6)
                )
            }

            ProfileTopScrollEdge(hazeState = hazeState, scrollState = scrollState)
            if (openedFromChat) {
                BottomScrollEdge(
                    modifier = Modifier.align(Alignment.BottomCenter),
                    hazeState = hazeState,
                    scrollState = scrollState,
                )
            }

            // Over a cover photo the bar's controls take the dark scheme in either appearance, so
            // they read light on dark glass; past it, and in the menu they open, the page's.
            val pageScheme = CodeTheme.colors
            val overCoverPhoto = group.coverPicture != null && isCoverUnderBar(scrollState)
            // The status bar's icons too: light over the photo, the page's own past it.
            SystemBarIcons(lightStatusBarIcons = overCoverPhoto || pageScheme.isDark, lightNavigationBarIcons = null)
            ProvideColorScheme(if (overCoverPhoto) LocalDarkColorScheme.current else pageScheme) {
                CompositionLocalProvider(LocalPageColorScheme provides pageScheme) {
                    AppBarWithTitle(
                        onBackIconClicked = onBack,
                        hazeState = hazeState,
                        glassNavigation = true,
                        endContent = { menu(hazeState) },
                    )
                }
            }

            if (privateJoin != null) {
                PrivateJoinBar(
                    modifier = Modifier.align(Alignment.BottomCenter),
                    join = privateJoin,
                    hostName = state.hostName,
                    lobbyCall = state.lobbyCall,
                    onRequest = onRequestToJoin,
                    onCancel = onCancelRequest,
                    hazeState = hazeState,
                    onHeightChanged = { pinnedHeight = it },
                )
            } else if (foot.pinsOpenChat) {
                ProfilePinnedActionBar(
                    modifier = Modifier.align(Alignment.BottomCenter),
                    text = stringResource(R.string.action_openChat),
                    onClick = onOpenChat,
                    hazeState = hazeState,
                    onHeightChanged = { pinnedHeight = it },
                )
            }
        }
    }
}

/**
 * The ⋯ in a group profile's top bar and its menu. Given the [hazeState] of a page whose cover
 * runs under a glass bar, it is the round glass button that keeps it legible on any photo; without
 * one (the public page's bar, which fills with the page colour) it is the bar's plain control.
 */
@Composable
private fun GroupProfileOverflow(
    group: ChatSubject.Group?,
    items: List<GroupProfileMenuAction>,
    waiting: Int,
    hazeState: HazeState?,
    onSilenced: () -> Unit,
    onRemoved: () -> Unit,
    onItem: (GroupProfileMenuAction) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    var anchorHeight by remember { mutableStateOf(0.dp) }
    val description = stringResource(R.string.action_moreProfileActions)
    Box(modifier = Modifier.onSizeChanged { anchorHeight = with(density) { it.height.toDp() } }) {
        if (hazeState != null) {
            CircularIconButton(modifier = AppBarDefaults.ControlFrame, hazeState = hazeState, onClick = { menuOpen = true }) { size ->
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = description,
                    tint = CodeTheme.colors.textMain,
                    modifier = Modifier.requiredSize(size),
                )
            }
        } else {
            AppBarDefaults.IconAction(onClick = { menuOpen = true }) {
                Icon(painter = painterResource(R.drawable.ic_symbol_more_vert), contentDescription = description)
            }
        }
        ProvidePageColorScheme {
            GroupProfileMenu(
                expanded = menuOpen,
                items = items,
                waiting = waiting,
                isPrivate = group?.isPrivate == true,
                anchorHeight = anchorHeight,
                onDismiss = { menuOpen = false },
                onSilenced = onSilenced,
                onRemoved = onRemoved,
                onItem = onItem,
            )
        }
    }
}

/**
 * The ⋯ button's menu: Encryption and Mute, the host's Moderation row, then a divider and the red
 * Report. Moderation turns the menu into Restricted and Removed; see [SubmenuDropdownMenu].
 */
@Composable
internal fun GroupProfileMenu(
    expanded: Boolean,
    items: List<GroupProfileMenuAction>,
    isPrivate: Boolean,
    anchorHeight: androidx.compose.ui.unit.Dp,
    onDismiss: () -> Unit,
    onItem: (GroupProfileMenuAction) -> Unit,
    onSilenced: () -> Unit,
    onRemoved: () -> Unit,
    /** How many people are waiting to join, drawn under the Join Requests title. */
    waiting: Int = 0,
) {
    SubmenuDropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        offset = DpOffset(x = 0.dp, y = -anchorHeight),
    ) {
        items.forEachIndexed { index, item ->
            if (index > 0 && items[index - 1].isDestructive != item.isDestructive) {
                Item { HorizontalDivider(color = CodeTheme.colors.rowSeparator) }
            }
            if (item == GroupProfileMenuAction.Moderation) {
                Submenu(label = stringResource(item.labelRes()), icon = item.icon(isPrivate)) {
                    ModerationEntry(R.string.title_silencedMembers, Icons.Outlined.MicOff) {
                        onDismiss()
                        onSilenced()
                    }
                    ModerationEntry(R.string.title_removedMembers, Icons.Outlined.PersonRemove) {
                        onDismiss()
                        onRemoved()
                    }
                }
                return@forEachIndexed
            }
            val tint = if (item.isDestructive) CodeTheme.colors.textError else CodeTheme.colors.textMain
            Item {
                DropdownMenuItem(
                    leadingIcon = { Icon(imageVector = item.icon(isPrivate), contentDescription = null, tint = tint) },
                    text = {
                        Column {
                            Text(
                                text = stringResource(item.labelRes()),
                                style = CodeTheme.typography.textSmall,
                                color = tint,
                            )
                            if (item == GroupProfileMenuAction.JoinRequests) {
                                Text(
                                    text = pluralStringResource(R.plurals.subtitle_joinRequestsWaiting, waiting, waiting),
                                    style = CodeTheme.typography.caption,
                                    color = CodeTheme.colors.textSecondary,
                                )
                            }
                        }
                    },
                    onClick = {
                        onDismiss()
                        onItem(item)
                    },
                )
            }
        }
    }
}

@Composable
private fun ModerationEntry(@androidx.annotation.StringRes label: Int, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(
        leadingIcon = { Icon(imageVector = icon, contentDescription = null, tint = CodeTheme.colors.textMain) },
        text = {
            Text(
                text = stringResource(label),
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textMain,
            )
        },
        onClick = onClick,
    )
}

/** How long a requirement tile holds a greyed chip for its token's name before showing the bare amount. */
private val RuleNameHold = 1500.milliseconds

/** Four rows of portraits; the count beside the title opens the rest. */
internal const val MembersGridLimit = 16

/**
 * A line behind a lock under a private group's description, with an optional second line. A
 * member count reads "Private group · 48 members" over "The host approves who joins"; an invite
 * link replaces both ([summary] alone, nodes 12846:59 and 12846:126).
 */
@Composable
internal fun PrivateGroupNote(summary: String, detail: String?, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.staticGrid.x1),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FlipcashIcon(
                icon = CentralIcon.lock,
                size = 14.dp,
                tint = CodeTheme.colors.textSecondary,
            )
            Text(
                text = summary,
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary,
            )
        }
        if (detail != null) {
            Text(
                text = detail,
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary,
            )
        }
    }
}

/**
 * A private group's pinned action for a non-member: Request to Join, or, once asked, how long the
 * request has waited under who approves it, over a subtle Cancel Request.
 */
@Composable
internal fun PrivateJoinBar(
    join: PrivateGroupJoin,
    hostName: String?,
    lobbyCall: LobbyCall?,
    onRequest: () -> Unit,
    onCancel: () -> Unit,
    hazeState: HazeState,
    onHeightChanged: (Dp) -> Unit,
    modifier: Modifier = Modifier,
) {
    when (join) {
        PrivateGroupJoin.Request -> ProfilePinnedActionBar(
            modifier = modifier,
            text = stringResource(R.string.action_requestToJoin),
            onClick = onRequest,
            isLoading = lobbyCall == LobbyCall.Request,
            enabled = lobbyCall == null,
            hazeState = hazeState,
            onHeightChanged = onHeightChanged,
        )
        is PrivateGroupJoin.Requested -> {
            // Ticks so "2m ago" does not stand still while the screen stays up.
            val now by produceState(Clock.System.now()) {
                while (true) {
                    delay(1.minutes)
                    value = Clock.System.now()
                }
            }
            ProfilePinnedActionBar(
                modifier = modifier,
                text = stringResource(R.string.action_cancelRequest),
                style = FlipcashButtonStyle.Subtle,
                onClick = onCancel,
                isLoading = lobbyCall == LobbyCall.Cancel,
                enabled = lobbyCall == null,
                above = {
                    RequestStatus(
                        hostName = hostName,
                        pending = requestedLabel(RequestAge.of(join.at, now)),
                        // 16 from the button, as iOS spaces them; the bar adds its own gap.
                        modifier = Modifier.padding(bottom = RequestStatusGap),
                    )
                },
                hazeState = hazeState,
                onHeightChanged = onHeightChanged,
            )
        }
    }
}

/** "Request Sent" for the first minute, then how long the request has waited. */
@Composable
private fun requestedLabel(age: RequestAge): String = when (age) {
    RequestAge.JustNow -> stringResource(R.string.action_requestSent)
    is RequestAge.Minutes -> stringResource(R.string.action_requestedMinutesAgo, age.count)
    is RequestAge.Hours -> stringResource(R.string.action_requestedHoursAgo, age.count)
    is RequestAge.Days -> stringResource(R.string.action_requestedDaysAgo, age.count)
}

/** Who approves the request over how long it has waited, as status text rather than a disabled button. */
@Composable
private fun RequestStatus(hostName: String?, pending: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = CodeTheme.dimens.inset),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = if (hostName != null) {
                stringResource(R.string.subtitle_requestPendingHost, hostName)
            } else {
                stringResource(R.string.subtitle_requestPendingHostUnnamed)
            },
            style = CodeTheme.typography.textSmall,
            color = CodeTheme.colors.textSecondary,
            textAlign = TextAlign.Center,
        )
        Text(
            text = pending,
            style = CodeTheme.typography.textSmall,
            color = CodeTheme.colors.textSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("group-profile-request-pending"),
        )
    }
}

/** The space from the request status to Cancel Request beyond the pinned bar's own gap: 16 in all, as iOS. */
private val RequestStatusGap = 6.dp

/** Node 11205:68 — the host's Join Requests row: title, "3 people are waiting", grey count, chevron. */
@Composable
private fun JoinRequestsCard(count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(CodeTheme.colors.backgroundRow)
            .clickable(onClick = onClick)
            .padding(horizontal = CodeTheme.dimens.grid.x3, vertical = CodeTheme.dimens.grid.x3),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.title_joinRequests),
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textMain,
            )
            Text(
                text = pluralStringResource(R.plurals.subtitle_joinRequestsWaiting, count, count),
                style = CodeTheme.typography.caption,
                color = CodeTheme.colors.textSecondary,
            )
        }
        // Grey rather than the unread badge's colour: a count of people waiting, not unread messages.
        Box(
            modifier = Modifier
                .heightIn(min = 20.dp)
                .clip(CircleShape)
                .background(CodeTheme.colors.fillControl)
                .padding(horizontal = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = count.toString(),
                style = CodeTheme.typography.caption,
                color = CodeTheme.colors.textMain,
            )
        }
        Icon(
            painter = painterResource(R.drawable.ic_chevron_right),
            contentDescription = null,
            tint = CodeTheme.colors.textSecondary,
        )
    }
}

/** What an invite answer for this page has to be about; null where invite links don't apply. */
private fun inviteAccessKey(state: ChatViewModel.State): InviteAccessKey? {
    val group = state.subject as? ChatSubject.Group ?: return null
    if (!group.isPrivate || group.isMember != true) return null
    val chatId = state.chatId ?: return null
    return InviteAccessKey(chatId, localGrant = state.viewerState?.permissions?.canInvite == true)
}
