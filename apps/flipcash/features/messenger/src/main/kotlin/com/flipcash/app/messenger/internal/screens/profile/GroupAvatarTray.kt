package com.flipcash.app.messenger.internal.screens.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.LocalUserManager
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.core.chat.ReportSubject
import com.flipcash.app.messenger.internal.ChatSubject
import com.flipcash.app.messenger.internal.ChatViewModel
import com.flipcash.app.messenger.internal.MemberModerationViewModel
import com.flipcash.app.messenger.internal.memberActions
import com.flipcash.app.messenger.internal.membershipCheck
import com.flipcash.services.models.chat.ChatId
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.navigation.flow.flowSharedViewModel
import com.getcode.navigation.scenes.LocalBottomSheetDismissDispatcher
import com.flipcash.app.core.chat.ChatStep
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.app.messenger.internal.MemberActions
import com.flipcash.app.messenger.internal.MembershipCheck
import com.flipcash.features.messenger.R
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.SilenceState
import com.flipcash.shared.common.ui.ContactAvatar
import com.getcode.opencode.model.core.ID
import com.getcode.theme.CodeTheme
import com.getcode.theme.ColorScheme
import com.getcode.theme.extraLarge
import com.getcode.ui.components.button.FlipcashButton
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Where a tap on a group transcript's gutter avatar leads: the tray for another member, the full
 * profile for the viewer's own picture (D5), as it did before the tray. Mentions, the Members list
 * and the member grids keep going through [memberTapStep] to the member sheet.
 */
internal fun avatarTapStep(
    participant: ChatParticipant.TipUser,
    viewerId: ID?,
): ChatStep = if (participant.userId == viewerId) {
    ChatStep.Profile(contact = participant, origin = ProfileOrigin.Chat)
} else {
    ChatStep.GroupAvatarTray(contact = participant, origin = ProfileOrigin.Chat)
}

/** Whether a step is a member surface that reads the group's roster, so its host rows can enable. */
internal fun ChatStep.readsMemberRoster(): Boolean =
    this is ChatStep.MemberSheet || this is ChatStep.GroupAvatarTray

/** What the tray's Message capsule does. */
internal enum class TrayMessage {
    /** Not drawn: a blocked member's tray has no Message, Unblock being on the profile. */
    Hidden,

    /** Drawn, not tappable: the resolver has no action yet, or the DM is being opened. */
    Disabled,

    Enabled,
}

/**
 * The shipped pinned-action resolver's answer as the tray's one primary capsule. Open Chat and
 * Start Chatting are both "Message" (the fee is shown by the shipped confirmation, not here).
 */
internal fun trayMessage(pinned: ProfilePinnedAction?, bound: Boolean): TrayMessage = when {
    // The flow's profile view model is shared, so its pinned action can still be the last
    // person's: Message waits until it is about the member the tray shows.
    !bound -> TrayMessage.Disabled
    else -> when (pinned) {
        ProfilePinnedAction.Unblock -> TrayMessage.Hidden
        ProfilePinnedAction.OpenChat, is ProfilePinnedAction.StartChatting -> TrayMessage.Enabled
        ProfilePinnedAction.OpeningChat, null -> TrayMessage.Disabled
    }
}

/** Whether the shared profile view model holds [member], the tray's person, rather than another. */
internal fun profileBoundTo(participant: ChatParticipant?, member: ID): Boolean =
    (participant as? ChatParticipant.TipUser)?.userId == member

/**
 * Message, the way the tray runs it: [afterDismiss] is the sheet's after-dismiss hook, so the tray
 * has animated out before the recipient-bound event is dispatched, and dispatched once.
 */
internal fun runMessage(
    recipient: ID,
    afterDismiss: (() -> Unit) -> Unit,
    dispatch: (ChatProfileViewModel.Event) -> Unit,
) = afterDismiss { dispatch(ChatProfileViewModel.Event.MessageTapped(recipient)) }

/** The route Report opens for [userId]. */
internal fun trayReportRoute(userId: ID): AppRoute =
    AppRoute.Messaging.Report(ReportSubject.User(userId))

/** Report, the way the tray runs it: dismiss first, then push the report for [userId]. */
internal fun runReport(
    userId: ID,
    afterDismiss: (() -> Unit) -> Unit,
    push: (AppRoute) -> Unit,
) = afterDismiss { push(trayReportRoute(userId)) }

/** A row of the tray's ⋯ menu. */
internal enum class TrayMenuRow { Report, Restrict, Lift, Remove }

/**
 * Report for a regular member; for a host with grants, the granted rows in its place. Never Block
 * or Mute: both stay on the full profile.
 */
internal fun trayMenuRows(actions: MemberActions): List<TrayMenuRow> = buildList {
    if (actions.report) {
        add(TrayMenuRow.Report)
    } else {
        if (actions.restrict) add(TrayMenuRow.Restrict)
        if (actions.lift) add(TrayMenuRow.Lift)
        if (actions.remove) add(TrayMenuRow.Remove)
    }
}

/**
 * Whether a menu row may still act, judged on [live] actions read at tap time. The tray draws from
 * the last composition, which can still hold a grant the chat has already lost; a tap in that
 * interval must not restrict, lift or remove. Report needs no grant.
 */
internal fun hostRowAllowed(row: TrayMenuRow, live: MemberActions): Boolean = when (row) {
    TrayMenuRow.Report -> true
    TrayMenuRow.Restrict -> live.groupEnabled && live.restrict
    TrayMenuRow.Lift -> live.groupEnabled && live.lift
    TrayMenuRow.Remove -> live.groupEnabled && live.remove
}

private val ControlSize = 36.dp
private val AvatarSize = 88.dp

/**
 * Node 16177:2162 — the member's face, name and handle, then Message, with Close
 * trailing and ⋯ leading. [message] is the resolver's answer mapped by [trayMessage].
 */
@Composable
internal fun GroupAvatarTrayContent(
    profile: UserProfile,
    name: String,
    handle: String?,
    groupTitle: String,
    actions: MemberActions,
    silence: SilenceState?,
    now: Instant,
    message: TrayMessage,
    onMessage: () -> Unit,
    onReport: () -> Unit,
    onRestrict: () -> Unit,
    onLift: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = CodeTheme.dimens.inset)
            .padding(top = CodeTheme.dimens.inset, bottom = CodeTheme.dimens.grid.x4)
            .testTag("group_avatar_tray"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TrayMenu(
                actions = actions,
                groupTitle = groupTitle,
                onReport = onReport,
                onRestrict = onRestrict,
                onLift = onLift,
                onRemove = onRemove,
            )
            TrayControl(
                icon = Icons.Outlined.Close,
                label = stringResource(R.string.cd_close),
                tag = "action_close",
                onClick = onDismiss,
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ContactAvatar(
                userProfile = profile,
                modifier = Modifier
                    .size(AvatarSize)
                    .clip(CircleShape),
            )
            Text(
                modifier = Modifier.padding(top = CodeTheme.dimens.grid.x3),
                text = name,
                style = CodeTheme.typography.textLarge,
                color = CodeTheme.colors.textMain,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (handle != null && handle != name) {
                Text(
                    modifier = Modifier.padding(top = CodeTheme.dimens.grid.x1),
                    text = handle,
                    style = CodeTheme.typography.textSmall,
                    color = CodeTheme.colors.textSecondary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (actions.showsRestriction) {
                restrictionLabel(silence, now)?.let { label ->
                    Text(
                        modifier = Modifier.padding(top = CodeTheme.dimens.grid.x2),
                        text = label,
                        style = CodeTheme.typography.textSmall,
                        color = CodeTheme.colors.warning,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            val why = when (actions.check) {
                MembershipCheck.NotMember -> R.string.subtitle_notInGroup
                MembershipCheck.Failed -> R.string.subtitle_membershipCheckFailed
                else -> null
            }
            if (why != null && actions.hasGroupSection) {
                Text(
                    modifier = Modifier.padding(top = CodeTheme.dimens.grid.x2),
                    text = stringResource(why, name),
                    style = CodeTheme.typography.textSmall,
                    color = CodeTheme.colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        }

        if (message != TrayMessage.Hidden) {
            // One tap: the tray is on its way out once Message is chosen, and a second would
            // queue the same follow-up again.
            var sent by remember { mutableStateOf(false) }
            FlipcashButton(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = CodeTheme.dimens.grid.x6)
                    .testTag("tray_message"),
                text = stringResource(R.string.action_message),
                enabled = message == TrayMessage.Enabled && !sent,
                onClick = {
                    if (!sent) {
                        sent = true
                        onMessage()
                    }
                },
            )
        }
    }
}

/** The ⋯ and its menu; the rows come from [trayMenuRows]. */
@Composable
private fun TrayMenu(
    actions: MemberActions,
    groupTitle: String,
    onReport: () -> Unit,
    onRestrict: () -> Unit,
    onLift: () -> Unit,
    onRemove: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val rows = trayMenuRows(actions)
    Box {
        TrayControl(
            icon = Icons.Filled.MoreHoriz,
            label = stringResource(R.string.action_moreProfileActions),
            tag = "tray_more",
            onClick = { expanded = true },
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = trayMenuContainer(CodeTheme.colors),
            shape = CodeTheme.shapes.extraLarge,
        ) {
            if (TrayMenuRow.Report !in rows) {
                Text(
                    text = stringResource(R.string.title_menuSection_inGroup, groupTitle),
                    style = CodeTheme.typography.caption,
                    color = CodeTheme.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(
                        start = CodeTheme.dimens.inset,
                        end = CodeTheme.dimens.inset,
                        top = CodeTheme.dimens.grid.x2,
                        bottom = CodeTheme.dimens.grid.x1,
                    ),
                )
                HorizontalDivider(color = CodeTheme.colors.rowSeparator)
            }
            rows.forEach { row ->
                val tint = trayMenuTint(row, CodeTheme.colors)
                // The host rows wait for the roster, as the member sheet's do; Report never does.
                val enabled = row == TrayMenuRow.Report || actions.groupEnabled
                DropdownMenuItem(
                    modifier = Modifier.testTag("tray_menu_${row.name.lowercase()}"),
                    enabled = enabled,
                    leadingIcon = { Icon(imageVector = row.icon(), contentDescription = null, tint = tint) },
                    text = {
                        Text(
                            text = stringResource(row.labelRes()),
                            style = CodeTheme.typography.textSmall,
                            color = tint,
                        )
                    },
                    onClick = {
                        expanded = false
                        when (row) {
                            TrayMenuRow.Report -> onReport()
                            TrayMenuRow.Restrict -> onRestrict()
                            TrayMenuRow.Lift -> onLift()
                            TrayMenuRow.Remove -> onRemove()
                        }
                    },
                )
            }
        }
    }
}

/**
 * The ⋯ popup's surface. `brandLight` is #303031 in both appearances, so it put black rows on a
 * near-black popup over the light tray; the elevated surface follows the appearance, and
 * `textMain` and the warning and error tints are read against it.
 */
internal fun trayMenuContainer(colors: ColorScheme): Color = colors.surfaceContainerHigh

/**
 * A row's icon and label colour: amber for Restrict, red (the readable error text colour) for
 * Report and Remove, the main text otherwise.
 */
internal fun trayMenuTint(row: TrayMenuRow, colors: ColorScheme): Color = when (row) {
    TrayMenuRow.Restrict -> colors.textWarning
    TrayMenuRow.Report, TrayMenuRow.Remove -> colors.textError
    TrayMenuRow.Lift -> colors.textMain
}

internal fun TrayMenuRow.icon(): ImageVector = when (this) {
    TrayMenuRow.Report -> Icons.Outlined.Flag
    TrayMenuRow.Restrict -> Icons.Outlined.MicOff
    TrayMenuRow.Lift -> Icons.Outlined.LockOpen
    TrayMenuRow.Remove -> Icons.Outlined.PersonRemove
}

private fun TrayMenuRow.labelRes(): Int = when (this) {
    TrayMenuRow.Report -> R.string.title_report
    TrayMenuRow.Restrict -> R.string.action_silenceMemberShort
    TrayMenuRow.Lift -> R.string.action_liftRestriction
    TrayMenuRow.Remove -> R.string.action_removeFromGroup
}

/** The 36dp round control Close and ⋯ share, with the 44dp tap target the frame notes. */
@Composable
private fun TrayControl(
    icon: ImageVector,
    label: String,
    tag: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .semantics {
                role = Role.Button
                contentDescription = label
            }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(ControlSize)
                .clip(CircleShape)
                .background(CodeTheme.colors.textMain.copy(alpha = 0.05f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                modifier = Modifier.size(20.dp),
                imageVector = icon,
                contentDescription = null,
                tint = CodeTheme.colors.textMain,
            )
        }
    }
}

/**
 * [ChatStep.GroupAvatarTray] on the chat flow's sheet scene.
 *
 * Message closes the tray first, then hands the flow's [ChatProfileViewModel] a [ChatProfileViewModel.Event.MessageTapped]
 * bound to this member: an existing DM opens, and none runs the give-cash gate and then the fee
 * confirmation. Those follow-ups are hosted by the group conversation ([GroupMessageHost]), so
 * declining or cancelling either returns to the transcript. The other follow-ups also run from the
 * scene's after-dismiss hook, as [MemberSheetScreen]'s do; [MemberModerationViewModel] is the flow's, so a Remove confirm made
 * after the tray has gone still has a live scope.
 */
@Composable
internal fun GroupAvatarTrayScreen(contact: ChatParticipant, origin: ProfileOrigin) {
    val participant = contact as? ChatParticipant.TipUser ?: return
    val chatViewModel = flowSharedViewModel<ChatViewModel>()
    val moderation = flowSharedViewModel<MemberModerationViewModel>()
    val profileViewModel = flowSharedViewModel<ChatProfileViewModel>()
    val state by chatViewModel.stateFlow.collectAsStateWithLifecycle()
    val profileState by profileViewModel.stateFlow.collectAsStateWithLifecycle()
    val restrictions by moderation.restrictions.collectAsStateWithLifecycle()
    val rosters by moderation.rosters.collectAsStateWithLifecycle()
    val rosterFailed by moderation.rosterFailed.collectAsStateWithLifecycle()
    val navigator = LocalCodeNavigator.current
    val dismissSheet = LocalBottomSheetDismissDispatcher.current
    val viewerId = LocalUserManager.current?.accountId
    val now by rememberMinuteClock(restrictions)

    val group = state.subject as? ChatSubject.Group
    val chatId: ChatId? = state.chatId
    val isHost = canModerate(state.subject, state.viewerState)
    LaunchedEffect(chatId, isHost) {
        if (isHost && chatId != null) moderation.loadRestrictions(chatId)
    }
    LaunchedEffect(profileViewModel, participant, origin) {
        profileViewModel.dispatchEvent(ChatProfileViewModel.Event.OnParticipantSet(participant, origin = origin))
    }

    val grants = state.viewerState?.permissions?.moderation
    val silence = restrictions[participant.userId]
    val actions = memberActions(
        viewerId = viewerId,
        memberId = participant.userId,
        creatorId = group?.creator,
        isMember = group?.isMember == true,
        check = membershipCheck(
            isPrivate = group?.isPrivate == true,
            roster = chatId?.let { rosters[it] },
            readFailed = chatId in rosterFailed,
            userId = participant.userId,
        ),
        canSilence = grants?.canSilence == true,
        canBan = grants?.canBan == true,
        silence = silence,
        now = now,
    )
    // What a tap acts on: the chat's grants and roster now, not as last drawn (see hostRowAllowed).
    fun liveActions(): MemberActions {
        val current = chatViewModel.stateFlow.value
        val currentGroup = current.subject as? ChatSubject.Group
        val currentGrants = current.viewerState?.permissions?.moderation
        val currentChatId = current.chatId
        return memberActions(
            viewerId = viewerId,
            memberId = participant.userId,
            creatorId = currentGroup?.creator,
            isMember = currentGroup?.isMember == true,
            check = membershipCheck(
                isPrivate = currentGroup?.isPrivate == true,
                roster = currentChatId?.let { moderation.rosters.value[it] },
                readFailed = currentChatId in moderation.rosterFailed.value,
                userId = participant.userId,
            ),
            canSilence = currentGrants?.canSilence == true,
            canBan = currentGrants?.canBan == true,
            silence = moderation.restrictions.value[participant.userId],
            now = Clock.System.now(),
        )
    }
    val name = participant.name ?: stringResource(R.string.title_unnamedUser)
    val firstName = name.substringBefore(' ').ifEmpty { name }
    val groupTitle = group?.title.orEmpty()

    GroupAvatarTrayContent(
        profile = participant.profile,
        name = name,
        handle = participant.handle,
        groupTitle = groupTitle,
        actions = actions,
        silence = silence,
        now = now,
        message = trayMessage(
            pinned = profileState.pinnedAction,
            bound = profileBoundTo(profileState.participant, participant.userId),
        ),
        onMessage = {
            runMessage(
                recipient = participant.userId,
                afterDismiss = { navigator.pendingSheetDismiss = it },
                dispatch = profileViewModel::dispatchEvent,
            )
        },
        onReport = {
            runReport(
                userId = participant.userId,
                afterDismiss = { navigator.pendingSheetDismiss = it },
                push = navigator::push,
            )
        },
        onRestrict = {
            chatId ?: return@GroupAvatarTrayContent
            if (!hostRowAllowed(TrayMenuRow.Restrict, liveActions())) return@GroupAvatarTrayContent
            navigator.pendingSheetDismiss = {
                navigator.push(AppRoute.Messaging.SilenceUser(chatId, participant.userId, firstName, groupTitle))
            }
        },
        onLift = {
            chatId ?: return@GroupAvatarTrayContent
            if (!hostRowAllowed(TrayMenuRow.Lift, liveActions())) return@GroupAvatarTrayContent
            moderation.lift(chatId, participant.userId, name)
            dismissSheet()
        },
        onRemove = {
            chatId ?: return@GroupAvatarTrayContent
            if (!hostRowAllowed(TrayMenuRow.Remove, liveActions())) return@GroupAvatarTrayContent
            navigator.pendingSheetDismiss = {
                moderation.confirmRemove(chatId, participant.userId, firstName, groupTitle)
            }
        },
        onDismiss = dismissSheet,
    )
}
