package com.flipcash.app.messenger.internal.screens.profile

import android.os.Parcelable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.core.chat.ChatStep
import com.flipcash.app.core.chat.ReportSubject
import com.flipcash.app.messenger.internal.MemberModerationViewModel
import com.flipcash.app.messenger.internal.MuteChatViewModel
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.BlobAccessContext
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatType
import com.flipcash.shared.common.ui.ContactAvatar
import com.flipcash.shared.common.ui.profile.ProfilePinnedActionBar
import com.flipcash.shared.common.ui.profile.ProfileTopScrollEdge
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.navigation.flow.rememberFlowNavigator
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.AppBarDefaults
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.components.BottomScrollEdge
import com.getcode.ui.components.CircularIconButton
import com.getcode.ui.core.drawnMarker
import com.getcode.ui.theme.CodeScaffold
import com.getcode.util.resources.icons.CentralIcon
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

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

/** The same person page is used from a chat, a group member and a standalone lookup. */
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
    val muteViewModel = hiltViewModel<MuteChatViewModel>()
    val muteWorking by muteViewModel.isWorking.collectAsStateWithLifecycle()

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
        onConfirm = { offer -> viewModel.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting(offer)) },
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
        Box(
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
                    .statusBarsPadding()
                    .then(if (pinned == null) Modifier.navigationBarsPadding() else Modifier)
                    .padding(bottom = clearance + CodeTheme.dimens.staticGrid.x6)
                    .then(if (state.participant != null) Modifier.drawnMarker("profile_content") else Modifier),
            ) {
                state.participant?.let { participant ->
                    val title = participant.name ?: stringResource(R.string.title_unnamedUser)
                    ProfileIdentityHeader(
                        title = title,
                        subtitle = participant.handle?.takeUnless { it == title },
                        topPadding = 60.dp,
                    ) { modifier ->
                        ContactAvatar(
                            image = person?.profile?.profilePicture,
                            displayName = title,
                            access = person?.let { BlobAccessContext.profile(it.userId) }
                                ?: BlobAccessContext.Owned,
                            modifier = modifier,
                        )
                    }
                }
                if (person != null) {
                    PersonProfileActions(
                        state = state,
                        muteWorking = muteWorking,
                        onMute = { navigator.push(AppRoute.Messaging.MuteChat(it, ChatType.TIP_DM)) },
                        onUnmute = { muteViewModel.unmute(it, ChatType.TIP_DM) },
                        onShare = {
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
            }

            ProfileTopScrollEdge(hazeState = hazeState, scrollState = scrollState)
            if (pinned == null) {
                BottomScrollEdge(
                    modifier = Modifier.align(Alignment.BottomCenter),
                    hazeState = hazeState,
                    scrollState = scrollState,
                )
            }

            AppBarWithTitle(
                onBackIconClicked = onBack,
                hazeState = hazeState,
                glassNavigation = true,
                endContent = {
                    if (person != null && !isSelf) {
                        val density = LocalDensity.current
                        var menuAnchorHeight by remember { mutableStateOf(0.dp) }
                        Box(modifier = Modifier.onSizeChanged { menuAnchorHeight = with(density) { it.height.toDp() } }) {
                            CircularIconButton(
                                modifier = AppBarDefaults.ControlFrame.testTag("profile-overflow"),
                                hazeState = hazeState,
                                onClick = { menuOpen = true },
                            ) { size ->
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = stringResource(R.string.action_moreProfileActions),
                                    tint = CodeTheme.colors.textMain,
                                    modifier = Modifier.requiredSize(size),
                                )
                            }
                            ProfileMenu(
                                expanded = menuOpen,
                                items = state.menuItems(group),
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
                                        ChatProfileAction.Encryption ->
                                            navigator.push(AppRoute.Messaging.E2eeDmInfo)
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
                },
            )

            if (pinned != null) {
                ProfilePinnedActionBar(
                    modifier = Modifier.align(Alignment.BottomCenter).testTag("profile-pinned-action"),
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
internal fun PersonProfileActions(
    state: ChatProfileViewModel.State,
    muteWorking: Boolean,
    onMute: (ChatId) -> Unit,
    onUnmute: (ChatId) -> Unit,
    onShare: () -> Unit,
) {
    ProfileActionRow(stacked = stackPersonProfileActions) {
        state.muteChatId?.let { chatId ->
            ProfileMuteAction(
                viewerState = state.viewerState,
                resolved = state.viewerStateResolved,
                muteWorking = muteWorking,
                tag = "chat-profile-mute",
                onMute = { onMute(chatId) },
                onUnmute = { onUnmute(chatId) },
                wrapLabel = true,
            )
        }
        JoinedActionColumn(
            icon = CentralIcon.shareOs,
            label = stringResource(R.string.action_share),
            tag = "profile-share",
            onClick = onShare,
            wrapLabel = true,
        )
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
