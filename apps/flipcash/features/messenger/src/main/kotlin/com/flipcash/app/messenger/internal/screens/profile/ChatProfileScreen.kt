package com.flipcash.app.messenger.internal.screens.profile

import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import android.os.Parcelable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flipcash.app.core.AppRoute
import com.flipcash.app.messenger.internal.MemberModerationViewModel
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.core.chat.ReportSubject
import com.flipcash.app.messenger.internal.rememberMutedLabel
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.BlobAccessContext
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatType
import com.flipcash.shared.common.ui.ContactAvatar
import com.flipcash.shared.common.ui.profile.FeaturedGroupsSection
import com.flipcash.shared.common.ui.profile.ProfileActionButton
import com.flipcash.shared.common.ui.profile.ProfileHeader
import com.flipcash.shared.common.ui.profile.ProfilePinnedActionBar
import com.flipcash.shared.common.ui.profile.ProfileStatsCard
import com.flipcash.shared.common.ui.profile.ProfileStatusChip
import com.flipcash.shared.common.ui.profile.ProfileTopScrollEdge
import com.flipcash.shared.common.ui.profile.isCoverUnderBar
import com.flipcash.shared.common.ui.profile.joinedLabel
import com.flipcash.shared.common.ui.profile.rememberFeaturedGroupItems
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.navigation.flow.rememberFlowNavigator
import com.getcode.theme.CodeTheme
import com.getcode.theme.LocalDarkColorScheme
import com.getcode.theme.ProvideColorScheme
import com.getcode.theme.SystemBarIcons
import com.getcode.ui.components.AppBarDefaults
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.components.BottomScrollEdge
import com.getcode.ui.components.CircularIconButton
import com.getcode.ui.core.drawnMarker
import com.getcode.ui.theme.CodeScaffold
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import com.flipcash.app.core.chat.ChatStep

/**
 * A DM counterparty's profile, hosted inside the chat's flow so back returns to the chat.
 *
 * The chat is the flow's [ChatViewModel], but nothing here reads it: this screen's own
 * [ChatProfileViewModel] works out for itself whether a DM with this person exists, and every row
 * and the pinned button act on that.
 */
@Composable
internal fun ChatProfileScreen(
    viewModel: ChatProfileViewModel,
    chatUnderneath: ChatId?,
    onOpenChat: (ChatId) -> Unit,
    group: ProfileGroup? = null,
) {
    val flowNavigator = rememberFlowNavigator<ChatStep, Parcelable>()
    PersonProfileScreen(
        viewModel = viewModel,
        onBack = { flowNavigator.back() },
        onOpenChat = onOpenChat,
        chatUnderneath = chatUnderneath,
        group = group,
    )
}

/**
 * Another person's profile, from a chat or from a link: the shared header with the Blocked and
 * Muted chips and Share, the stats card, and the one action pinned to the bottom (Start Chatting,
 * Open Chat or Unblock). Mute, Report and Block are behind the top bar's ⋯.
 */
@Composable
internal fun PersonProfileScreen(
    viewModel: ChatProfileViewModel,
    onBack: () -> Unit,
    onOpenChat: (ChatId) -> Unit,
    /** The chat this profile was opened from, when it is the DM with this person; null otherwise. */
    chatUnderneath: ChatId? = null,
    /** The group chat this profile sits in, when it sits in one; adds the host's Silence and Remove. */
    group: ProfileGroup? = null,
) {
    val navigator = LocalCodeNavigator.current
    val moderation = if (group != null) hiltViewModel<MemberModerationViewModel>() else null
    val state by viewModel.stateFlow.collectAsStateWithLifecycle()

    // The host decides what opening the chat means (pop back to it, or push it); everything else
    // the profile can ask for is the same wherever it is.
    val currentOnOpenChat by rememberUpdatedState(onOpenChat)
    LaunchedEffect(viewModel) {
        viewModel.eventFlow.collect { event ->
            when (event) {
                is ChatProfileViewModel.Event.OpenChat -> currentOnOpenChat(event.chatId)
                is ChatProfileViewModel.Event.OpenScreen -> navigator.push(event.route)
                else -> Unit
            }
        }
    }

    // Paying and waiting for the chat to open: there is no leaving until it has.
    BackHandler(enabled = state.paymentInProgress) {}

    StartChattingSheet(
        state = state,
        onConfirm = { viewModel.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting) },
        onDismiss = { viewModel.dispatchEvent(ChatProfileViewModel.Event.DismissPaymentSheet) },
    )

    val person = state.participant as? ChatParticipant.TipUser
    val isSelf = person != null && person.userId == state.selfId
    val pinned = state.pinnedAction
        ?.takeUnless { isSelf || it.opensChatUnderneath(state.dmChatId, chatUnderneath) }
    var menuOpen by remember { mutableStateOf(false) }

    var pinnedHeight by remember { mutableStateOf(0.dp) }
    // Nothing is pinned, so nothing for the content to leave room for. The bar registers its own
    // toast clearance while it is shown.
    val clearance = if (pinned != null) pinnedHeight else 0.dp

    val hazeState = rememberHazeState()

    CodeScaffold { padding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .testTag("profile_screen"),
        ) {
            val scrollState = rememberScrollState()
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    // The whole page, so the pinned bar and the top edge blur whatever scrolls under them.
                    .hazeSource(hazeState)
                    .verticalScroll(scrollState)
                    // At least a screen tall, so a short page can hold the encryption note to the bottom.
                    .heightIn(min = maxHeight)
                    .padding(bottom = clearance)
                    .then(if (state.participant != null) Modifier.drawnMarker("profile_content") else Modifier),
            ) {
                ProfileHeader(
                    cover = person?.profile?.coverPicture,
                    access = person?.let { BlobAccessContext.profile(it.userId) } ?: BlobAccessContext.Owned,
                    avatar = { modifier ->
                        ContactAvatar(
                            image = person?.profile?.profilePicture,
                            displayName = person?.displayName.orEmpty(),
                            access = person?.let { BlobAccessContext.profile(it.userId) }
                                ?: BlobAccessContext.Owned,
                            modifier = modifier,
                        )
                    },
                    title = state.participant?.let {
                        it.name ?: stringResource(R.string.title_unnamedUser)
                    }.orEmpty(),
                    subtitle = state.participant?.handle?.takeIf { it != state.participant?.name },
                    // Until the whole profile is here a missing bio means nothing, so it is not shown.
                    body = person?.profile?.bio?.takeIf { state.isFullProfileLoaded },
                    // On the cover's bottom edge beside the avatar: the cover is a fixed height, so
                    // a mute state that arrives late never shifts the header, and Share keeps the row.
                    onCover = {
                        // "Muted until 5:56 PM" for a timed mute, and gone once it lapses.
                        val mutedLabel = rememberMutedLabel(state.viewerState)
                        Row(
                            modifier = Modifier.weight(1f, fill = false),
                            horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.staticGrid.x2),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (state.isBlocked) {
                                ProfileStatusChip(
                                    icon = Icons.Outlined.Block,
                                    text = stringResource(R.string.label_blocked),
                                    overCover = true,
                                )
                            }
                            if (mutedLabel != null) {
                                ProfileStatusChip(
                                    modifier = Modifier.weight(1f, fill = false),
                                    icon = Icons.Outlined.NotificationsOff,
                                    text = mutedLabel,
                                    compactText = stringResource(R.string.label_muted),
                                    overCover = true,
                                )
                            }
                        }
                    },
                    actions = {
                        if (person != null) {
                            ProfileActionButton(
                                icon = ImageVector.vectorResource(R.drawable.ic_share_os),
                                contentDescription = stringResource(R.string.action_share),
                                onClick = {
                                    // The DM is what "Open Chat" opens, so it is the one chat
                                    // that has nothing to gain from being sent this person.
                                    navigator.push(
                                        AppRoute.Messaging.ShareProfileToChats(
                                            userId = person.userId,
                                            username = person.profile.username,
                                            displayName = person.profile.displayName,
                                            directChatId = state.dmChatId,
                                        )
                                    )
                                },
                            )
                        }
                    },
                )
                ProfileStatsCard(
                    modifier = Modifier
                        .padding(horizontal = CodeTheme.dimens.inset)
                        .padding(top = CodeTheme.dimens.staticGrid.x4),
                    // The fee is a field of the full profile; before it settles there is no honest number.
                    minimumToChat = state.fee?.takeIf { state.profileSettled }?.formatted(),
                    joined = joinedLabel(state.joinDate),
                )
                FeaturedGroupsSection(
                    modifier = Modifier
                        .padding(horizontal = CodeTheme.dimens.inset)
                        .padding(top = CodeTheme.dimens.staticGrid.x4),
                    groups = rememberFeaturedGroupItems(state.featuredGroups),
                    onOpen = { chatId ->
                        navigator.push(
                            AppRoute.Messaging.Chat(
                                identifier = ChatIdentifier.ByChatId(chatId),
                                openOnProfile = true,
                            )
                        )
                    },
                )
                // The encryption note closes the page, under the pinned button rather than on it.
                if (state.dmExists && state.isEncrypted) {
                    // With nothing pinned, the note takes the bottom of a short page.
                    if (pinned == null) Spacer(modifier = Modifier.weight(1f))
                    E2eeFooter(
                        modifier = Modifier.padding(top = CodeTheme.dimens.staticGrid.x4),
                        isEncrypted = true,
                        onLearnMore = { navigator.push(AppRoute.Messaging.E2eeDmInfo) },
                        // The pinned button's clearance already covers the system bar.
                        clearNavigationBar = pinned == null,
                    )
                }
            }

            ProfileTopScrollEdge(hazeState = hazeState, scrollState = scrollState)
            if (pinned == null) {
                BottomScrollEdge(
                    modifier = Modifier.align(Alignment.BottomCenter),
                    hazeState = hazeState,
                    scrollState = scrollState,
                )
            }

            // Over a cover photo the bar's controls take the dark scheme in either appearance, so
            // they read light on dark glass; past it, and in the menu they open, the page's.
            val pageScheme = CodeTheme.colors
            val overCoverPhoto = person?.profile?.coverPicture != null && isCoverUnderBar(scrollState)
            // The status bar's icons too: light over the photo, the page's own past it.
            SystemBarIcons(lightStatusBarIcons = overCoverPhoto || pageScheme.isDark, lightNavigationBarIcons = null)
            ProvideColorScheme(if (overCoverPhoto) LocalDarkColorScheme.current else pageScheme) {
                CompositionLocalProvider(LocalPageColorScheme provides pageScheme) {
                    AppBarWithTitle(
                        onBackIconClicked = onBack,
                        hazeState = hazeState,
                        glassNavigation = true,
                        endContent = {
                            if (person != null && !isSelf) {
                                val density = LocalDensity.current
                                var menuAnchorHeight by remember { mutableStateOf(0.dp) }
                                Box(modifier = Modifier.onSizeChanged { menuAnchorHeight = with(density) { it.height.toDp() } }) {
                                    CircularIconButton(modifier = AppBarDefaults.ControlFrame, hazeState = hazeState, onClick = { menuOpen = true }) { size ->
                                        Icon(
                                            imageVector = Icons.Rounded.MoreVert,
                                            contentDescription = stringResource(R.string.action_moreProfileActions),
                                            tint = CodeTheme.colors.textMain,
                                            modifier = Modifier.requiredSize(size),
                                        )
                                    }
                                    ProvidePageColorScheme {
                                        ProfileMenu(
                                            expanded = menuOpen,
                                            items = profileMenuItems(
                                                isBlocked = state.isBlocked,
                                                hasDm = state.dmExists,
                                                group = group,
                                                userId = person.userId,
                                            ),
                                            groupTitle = group?.title,
                                            disabled = disabledProfileItems(group, person.userId),
                                            anchorHeight = menuAnchorHeight,
                                            onDismiss = { menuOpen = false },
                                            onItem = { item ->
                                                viewModel.dispatchEvent(ChatProfileViewModel.Event.MenuActionPicked(item))
                                                when (item) {
                                                    ChatProfileAction.Block ->
                                                        viewModel.dispatchEvent(ChatProfileViewModel.Event.BlockUser)
                                                    ChatProfileAction.Unblock ->
                                                        viewModel.dispatchEvent(ChatProfileViewModel.Event.Unblock)
                                                    // The picker is where muting and unmuting both live. Pushed
                                                    // on the outer navigator: it is a top-level route.
                                                    ChatProfileAction.Mute -> state.dmChatId?.let { chatId ->
                                                        navigator.push(AppRoute.Messaging.MuteChat(chatId, ChatType.TIP_DM))
                                                    }
                                                    ChatProfileAction.Silence -> group?.let {
                                                        navigator.push(
                                                            AppRoute.Messaging.SilenceUser(
                                                                it.chatId, person.userId, person.firstName(), it.title,
                                                            )
                                                        )
                                                    }
                                                    ChatProfileAction.Remove -> group?.let {
                                                        moderation?.confirmRemove(it.chatId, person.userId, person.firstName(), it.title)
                                                    }
                                                    ChatProfileAction.Report ->
                                                        navigator.push(
                                                            AppRoute.Messaging.Report(ReportSubject.User(person.userId))
                                                        )
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        },
                    )
                }
            }

            if (pinned != null) {
                ProfilePinnedActionBar(
                    modifier = Modifier.align(Alignment.BottomCenter),
                    text = pinned.label(),
                    isLoading = pinned == ProfilePinnedAction.OpeningChat,
                    onClick = { viewModel.dispatchEvent(ChatProfileViewModel.Event.PinnedActionTapped) },
                    hazeState = hazeState,
                    onHeightChanged = { pinnedHeight = it },
                )
            }
        }
    }
}

@Composable
private fun ProfilePinnedAction.label(): String = when (this) {
    is ProfilePinnedAction.StartChatting -> stringResource(labelRes(), fee.formatted())
    else -> stringResource(labelRes())
}

/** The first word of the person's name, as the confirm and the duration sheet address them. */
private fun ChatParticipant.TipUser.firstName(): String {
    val name = displayName
    return name.substringBefore(' ').ifEmpty { name }
}
