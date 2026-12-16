package com.flipcash.app.messenger.internal.screens.profile

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.LocalUserManager
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.core.chat.ChatStep
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.app.core.userprofile.UpdateProfileStep
import com.flipcash.app.messenger.internal.ChatSubject
import com.flipcash.app.messenger.internal.ChatViewModel
import com.flipcash.app.messenger.internal.MemberModerationViewModel
import com.flipcash.app.messenger.internal.MuteChatViewModel
import com.flipcash.app.messenger.internal.PrivateLeave
import com.flipcash.app.messenger.internal.memberActions
import com.flipcash.app.messenger.internal.rememberSilenceDeadline
import com.flipcash.app.messenger.internal.screens.components.ChatSubjectAvatar
import com.flipcash.features.messenger.R
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.BlobAccessContext
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.MuteState
import com.flipcash.services.models.chat.ViewerState
import com.flipcash.shared.chat.ui.media.rememberReducedMotion
import com.flipcash.shared.chat.ui.rememberIsMuted
import com.flipcash.shared.common.ui.ContactAvatar
import com.flipcash.shared.common.ui.profile.ProfilePinnedActionBar
import com.flipcash.shared.common.ui.profile.ProfileTopScrollEdge
import com.flipcash.shared.common.ui.profile.chatterName
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.navigation.flow.flowSharedViewModel
import com.getcode.opencode.model.core.ID
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.components.BottomScrollEdge
import com.getcode.ui.components.FlipcashIcon
import com.getcode.ui.components.rememberSwipeRevealGroup
import com.getcode.ui.core.drawnMarker
import com.getcode.ui.theme.CodeCircularProgressIndicator
import com.getcode.ui.theme.CodeScaffold
import com.getcode.util.resources.icons.CentralIcon
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

/** What a member's row says at its trailing edge on a joined private group's page. */
internal enum class GroupMemberBadge { Host, You, AddPhoto }

/**
 * @param viewerProfile the viewer's own profile, or null while it hasn't loaded. Add Photo waits
 * for it, so a viewer who has a photo is never asked for one while their profile is on its way.
 */
internal fun groupMemberBadge(
    memberId: ID,
    creatorId: ID?,
    viewerId: ID?,
    viewerProfile: UserProfile?,
): GroupMemberBadge? = when {
    memberId == creatorId -> GroupMemberBadge.Host
    memberId != viewerId -> null
    viewerProfile != null && viewerProfile.profilePicture == null -> GroupMemberBadge.AddPhoto
    else -> GroupMemberBadge.You
}

/** The people a joined private group's page lists, and whether there are more to open. */
internal data class JoinedRoster(val rows: List<ChatMember>, val opensFullList: Boolean)

/**
 * The server's roster when it has answered, otherwise who this device knows. The full list stays
 * reachable for as long as the page shows fewer people than the group counts.
 */
internal fun joinedRoster(
    members: List<ChatMember>,
    knownMembers: List<ChatMember>,
    memberCount: Long,
): JoinedRoster {
    val rows = members.ifEmpty { knownMembers }
    return JoinedRoster(rows = rows, opensFullList = rows.size < memberCount)
}

/**
 * A private group's Group Info for someone in it: who the group is, Mute and Edit, everyone in it
 * with Invite People first, and Leave Group after the last of them. Non-members, pending requests
 * and a wrong key keep [PrivateGroupScreen].
 */
@Composable
internal fun JoinedPrivateGroupScreen(
    viewModel: ChatViewModel,
    state: ChatViewModel.State,
    group: ChatSubject.Group,
    canEdit: Boolean,
    foot: GroupProfileFoot,
    viewerId: ID?,
    onBack: () -> Unit,
    onOpenChat: () -> Unit,
    onInvite: () -> Unit,
    onEdit: () -> Unit,
    onMembers: () -> Unit,
    onOpenMember: (ChatStep) -> Unit,
    menu: @Composable (HazeState) -> Unit,
) {
    val navigator = LocalCodeNavigator.current
    val muteViewModel = hiltViewModel<MuteChatViewModel>()
    val muteWorking by muteViewModel.isWorking.collectAsStateWithLifecycle()
    val userManager = LocalUserManager.current
    val userState = userManager?.state?.collectAsStateWithLifecycle()
    val viewerProfile = userState?.value?.userProfile

    val moderation = flowSharedViewModel<MemberModerationViewModel>()
    val restrictions by moderation.restrictions.collectAsStateWithLifecycle()
    val isHost = canModerate(group, state.viewerState)
    val grants = state.viewerState?.permissions?.moderation
    LaunchedEffect(state.chatId) { viewModel.dispatchEvent(ChatViewModel.Event.MembersOpened) }
    LaunchedEffect(state.chatId, isHost) {
        val chatId = state.chatId
        if (isHost && chatId != null) moderation.loadRestrictions(chatId)
    }
    val now by rememberMinuteClock(restrictions)
    val revealGroup = rememberSwipeRevealGroup()

    var pinnedHeight by remember { mutableStateOf(0.dp) }
    val clearance = if (foot.pinsOpenChat) pinnedHeight else 0.dp
    val hazeState = rememberHazeState()
    val roster = joinedRoster(state.members, state.knownMembers, group.memberCount)
    val unknownName = stringResource(R.string.title_unnamedUser)
    // Read when the tap lands: Leave Group and another row can be pressed in the same frame.
    val unlessLeaving: (() -> Unit) -> Unit = { action ->
        if (viewModel.stateFlow.value.privateLeave == null) action()
    }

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
                    .hazeSource(hazeState)
                    .verticalScroll(scrollState)
                    .statusBarsPadding()
                    .padding(bottom = clearance)
                    .drawnMarker("group_profile_content"),
            ) {
                JoinedGroupHeader(group = group)

                JoinedGroupActions(
                    viewerState = state.viewerState,
                    resolved = state.viewer.viewerStateResolved,
                    muteWorking = muteWorking,
                    canEdit = canEdit,
                    onMute = {
                        unlessLeaving {
                            state.chatId?.let { navigator.push(AppRoute.Messaging.MuteChat(it, ChatType.GROUP)) }
                        }
                    },
                    onUnmute = {
                        unlessLeaving { state.chatId?.let { muteViewModel.unmute(it, ChatType.GROUP) } }
                    },
                    onEdit = onEdit,
                )

                JoinedMembersHeading(
                    count = group.memberCount,
                    onClick = onMembers.takeIf { roster.opensFullList },
                )

                JoinedListRow(
                    modifier = Modifier.testTag("group-info-invite"),
                    title = stringResource(R.string.title_invitePeople),
                    onClick = onInvite,
                    leading = {
                        Box(
                            modifier = Modifier
                                .size(RowLeadingSize)
                                .background(CodeTheme.colors.backgroundRow, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            FlipcashIcon(CentralIcon.plusLarge, size = 20.dp, tint = CodeTheme.colors.textMain)
                        }
                    },
                )

                roster.rows.forEach { member ->
                    key(member.userId) {
                        JoinedRowDivider()
                        val name = chatterName(member.userProfile.displayName, member.userProfile.username, unknownName)
                        val firstName = name.substringBefore(' ').ifEmpty { name }
                        val badge = groupMemberBadge(member.userId, group.creator, viewerId, viewerProfile)
                        val actions = memberActions(
                            viewerId = viewerId,
                            memberId = member.userId,
                            creatorId = group.creator,
                            isMember = group.isMember == true,
                            canSilence = grants?.canSilence == true,
                            canBan = grants?.canBan == true,
                            silence = restrictions[member.userId],
                            now = now,
                        )
                        val chatId = state.chatId
                        MemberSwipeRow(
                            actions = actions,
                            stateKey = member.userId,
                            revealGroup = revealGroup,
                            onRestrict = {
                                chatId ?: return@MemberSwipeRow
                                unlessLeaving {
                                    navigator.push(AppRoute.Messaging.SilenceUser(chatId, member.userId, firstName, group.title))
                                }
                            },
                            onLift = {
                                chatId ?: return@MemberSwipeRow
                                unlessLeaving { moderation.lift(chatId, member.userId, name) }
                            },
                            onRemove = {
                                chatId ?: return@MemberSwipeRow
                                unlessLeaving { moderation.confirmRemove(chatId, member.userId, firstName, group.title) }
                            },
                        ) {
                            JoinedListRow(
                                title = name,
                                trailing = badge,
                                onClick = {
                                    if (badge == GroupMemberBadge.AddPhoto) {
                                        unlessLeaving {
                                            navigator.push(
                                                AppRoute.UpdateUserProfile(
                                                    origin = AppRoute.Tabs.Chats,
                                                    steps = listOf(UpdateProfileStep.Photo),
                                                )
                                            )
                                        }
                                    } else {
                                        onOpenMember(
                                            memberTapStep(
                                                participant = ChatParticipant.TipUser(member.userId, member.userProfile),
                                                origin = ProfileOrigin.GroupMember,
                                                viewerId = viewerId,
                                            )
                                        )
                                    }
                                },
                                leading = { JoinedMemberAvatar(member = member, name = name) },
                            )
                        }
                    }
                }

                Spacer(Modifier.height(20.dp))
                JoinedLeaveRow(
                    leaving = state.privateLeave != null,
                    onClick = { viewModel.dispatchEvent(ChatViewModel.Event.LeavePrivateGroup) },
                )

                Box(
                    modifier = Modifier
                        .then(if (foot.pinsOpenChat) Modifier else Modifier.navigationBarsPadding())
                        .padding(bottom = CodeTheme.dimens.staticGrid.x6)
                )
            }

            ProfileTopScrollEdge(hazeState = hazeState, scrollState = scrollState)
            if (!foot.pinsOpenChat) {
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
                endContent = { menu(hazeState) },
            )

            if (foot.pinsOpenChat) {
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

@Composable
internal fun JoinedGroupHeader(group: ChatSubject.Group) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 51.dp)
            .padding(horizontal = CodeTheme.dimens.inset),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ChatSubjectAvatar(
            subject = group,
            modifier = Modifier
                .size(88.dp)
                .clip(CircleShape)
                .border(3.dp, CodeTheme.colors.backgroundRow, CircleShape),
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = group.title,
            style = CodeTheme.typography.displaySmall.copy(fontWeight = FontWeight.SemiBold),
            color = CodeTheme.colors.textMain,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = pluralStringResource(
                R.plurals.subtitle_memberCount,
                group.memberCount.toInt(),
                group.memberCount.toString(),
            ),
            style = CodeTheme.typography.textSmall.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium),
            color = CodeTheme.colors.textSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

private val ActionColumnWidth = 88.dp
private val ActionColumnGap = 24.dp
// Wider than its column, so a deadline stays on one line; short of where Edit's label begins.
private val ActionLabelWidth = 176.dp
private const val MuteFadeMillis = 200

@Composable
internal fun JoinedGroupActions(
    viewerState: ViewerState?,
    muteWorking: Boolean,
    canEdit: Boolean,
    onMute: () -> Unit,
    onUnmute: () -> Unit,
    onEdit: () -> Unit,
    resolved: Boolean = viewerState != null,
) {
    val muted = rememberIsMuted(viewerState)
    val until = (viewerState?.mute as? MuteState.Until)?.until
    val deadline = until?.takeIf { muted }?.let { rememberSilenceDeadline(it) }
    val label = when {
        !muted -> stringResource(R.string.action_mute)
        deadline != null -> stringResource(R.string.label_muteUntilShort, deadline)
        else -> stringResource(R.string.label_muted)
    }
    val description = deadline?.let { stringResource(R.string.label_mutedUntil, it) } ?: label
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 36.dp),
        horizontalArrangement = Arrangement.spacedBy(ActionColumnGap, Alignment.CenterHorizontally),
    ) {
        // Keyed on whether the viewer's state has answered, so the first answer is drawn as it is.
        // Without it a muted group fades in from Mute; a later mute or unmute still crossfades.
        key(resolved) {
            JoinedActionColumn(
                icon = CentralIcon.bell2Off,
                label = label,
                description = description,
                selected = muted,
                onClickLabel = if (muted) stringResource(R.string.action_unmute) else null,
                amber = muted,
                // Holds its place until then, so Edit doesn't move when it does.
                visible = resolved,
                enabled = !muteWorking,
                tag = "group-info-mute",
                onClick = if (muted) onUnmute else onMute,
            )
        }
        if (canEdit) {
            JoinedActionColumn(
                icon = CentralIcon.pencil2,
                label = stringResource(R.string.action_edit),
                tag = "group-info-edit",
                onClick = onEdit,
            )
        }
    }
}

@Composable
private fun JoinedActionColumn(
    icon: CentralIcon,
    label: String,
    tag: String,
    onClick: () -> Unit,
    description: String = label,
    selected: Boolean? = null,
    onClickLabel: String? = null,
    amber: Boolean = false,
    visible: Boolean = true,
    enabled: Boolean = true,
) {
    val reduced = rememberReducedMotion()
    val interactions = remember { MutableInteractionSource() }
    val fill by animateColorAsState(
        targetValue = if (amber) CodeTheme.colors.warningSecondary else CodeTheme.colors.backgroundRow,
        animationSpec = if (reduced) snap() else tween(MuteFadeMillis),
        label = "actionFill",
    )
    val tint by animateColorAsState(
        targetValue = if (amber) CodeTheme.colors.warning else CodeTheme.colors.textMain,
        animationSpec = if (reduced) snap() else tween(MuteFadeMillis),
        label = "actionTint",
    )
    Column(
        modifier = Modifier
            .width(ActionColumnWidth)
            .alpha(if (visible) 1f else 0f)
            .then(
                if (visible) {
                    Modifier
                        .testTag(tag)
                        // The press is drawn on the button below: clipping the column to it would
                        // cut off a label wider than the column.
                        .clickable(
                            interactionSource = interactions,
                            indication = null,
                            enabled = enabled,
                            onClickLabel = onClickLabel,
                            role = Role.Button,
                            onClick = onClick,
                        )
                        .semantics(mergeDescendants = true) {
                            contentDescription = description
                            if (selected != null) this.selected = selected
                        }
                } else {
                    Modifier.clearAndSetSemantics { }
                }
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(width = 80.dp, height = 56.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(fill)
                .indication(interactions, LocalIndication.current),
            contentAlignment = Alignment.Center,
        ) {
            FlipcashIcon(icon, size = 24.dp, tint = tint)
        }
        Spacer(Modifier.height(8.dp))
        val labelStyle = CodeTheme.typography.textSmall.copy(fontWeight = FontWeight.Medium)
        // Opacity only. Both labels are one line, centred on the column in the same fixed width, so
        // the swap moves nothing.
        Crossfade(
            targetState = label to amber,
            animationSpec = if (reduced) snap() else tween(MuteFadeMillis),
            label = "actionLabel",
        ) { (text, warm) ->
            Text(
                modifier = Modifier
                    .requiredWidth(ActionLabelWidth)
                    .clearAndSetSemantics { },
                text = text,
                style = labelStyle,
                color = if (warm) CodeTheme.colors.warning else CodeTheme.colors.textMain,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
                autoSize = TextAutoSize.StepBased(
                    minFontSize = labelStyle.fontSize * 0.7f,
                    maxFontSize = labelStyle.fontSize,
                ),
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun JoinedMembersHeading(count: Long, onClick: (() -> Unit)?) {
    val seeAll = pluralStringResource(R.plurals.action_seeAllMembers, count.toInt(), count.toString())
    val style = CodeTheme.typography.textSmall.copy(fontWeight = FontWeight.SemiBold)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) {
                    Modifier
                        .clickable(role = Role.Button, onClick = onClick)
                        .testTag("group-info-members")
                        .semantics { contentDescription = seeAll }
                } else {
                    Modifier
                }
            )
            .padding(horizontal = 20.dp)
            .padding(top = 30.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            modifier = Modifier.weight(1f),
            text = stringResource(R.string.title_members),
            style = style,
            color = CodeTheme.colors.textSecondary,
        )
        if (onClick != null) {
            Text(text = count.toString(), style = style, color = CodeTheme.colors.textSecondary)
            Spacer(Modifier.width(4.dp))
            FlipcashIcon(CentralIcon.chevronRightMedium, size = 16.dp, tint = CodeTheme.colors.textSecondary)
        }
    }
}

private val RowLeadingSize = 30.dp

@Composable
internal fun JoinedMemberAvatar(member: ChatMember, name: String) {
    val modifier = Modifier.size(RowLeadingSize).clip(CircleShape)
    val profile = member.userProfile
    if (profile.displayName.isBlank() && profile.username.isNullOrBlank()) {
        // No name to take initials from.
        ContactAvatar(userProfile = profile, modifier = modifier)
    } else {
        ContactAvatar(
            image = profile.profilePicture,
            displayName = name,
            access = BlobAccessContext.profile(member.userId),
            modifier = modifier,
        )
    }
}

@Composable
internal fun JoinedLeaveRow(leaving: Boolean, onClick: () -> Unit) {
    JoinedListRow(
        modifier = Modifier.testTag("chat-profile-leave"),
        title = stringResource(R.string.action_leaveGroup),
        titleColor = CodeTheme.colors.textError,
        enabled = !leaving,
        onClick = onClick,
        end = if (leaving) {
            {
                CodeCircularProgressIndicator(
                    modifier = Modifier
                        .size(20.dp)
                        .testTag("chat-profile-leave-progress"),
                    color = CodeTheme.colors.textSecondary,
                    strokeWidth = 2.dp,
                )
            }
        } else {
            null
        },
        leading = {
            Box(Modifier.size(RowLeadingSize), contentAlignment = Alignment.Center) {
                FlipcashIcon(CentralIcon.arrowBoxLeft, size = 20.dp, tint = CodeTheme.colors.textError)
            }
        },
    )
}

@Composable
private fun JoinedRowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 62.dp, end = 20.dp),
        thickness = Dp.Hairline,
        color = CodeTheme.colors.rowSeparator,
    )
}

@Composable
private fun JoinedListRow(
    title: String,
    onClick: () -> Unit,
    leading: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    trailing: GroupMemberBadge? = null,
    titleColor: Color = CodeTheme.colors.textMain,
    enabled: Boolean = true,
    end: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            // Opaque, so a swipe's actions show only where the row has moved off them.
            .background(CodeTheme.colors.backgroundMain)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 62.dp)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Spacer(Modifier.width(12.dp))
        Text(
            modifier = Modifier.weight(1f),
            text = title,
            style = CodeTheme.typography.textMedium.copy(fontWeight = FontWeight.Medium),
            color = titleColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            Text(
                text = stringResource(
                    when (trailing) {
                        GroupMemberBadge.Host -> R.string.label_host
                        GroupMemberBadge.You -> R.string.label_you
                        GroupMemberBadge.AddPhoto -> R.string.action_addPhoto
                    }
                ),
                style = CodeTheme.typography.textMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (trailing == GroupMemberBadge.AddPhoto) {
                    CodeTheme.colors.textMain
                } else {
                    CodeTheme.colors.textSecondary
                },
            )
        }
        if (end != null) {
            Spacer(Modifier.width(12.dp))
            end()
        }
    }
}
