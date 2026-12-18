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
import kotlinx.coroutines.flow.MutableStateFlow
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
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.app.core.chat.ChatIdentifier
import androidx.navigation3.runtime.NavKey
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
 * Where a picture in the transcript leads, for the sender the transcript resolved ([participant],
 * null when it could not). A group's sender opens their tray; a DM's keeps the full profile; a sender
 * that did not resolve opens nothing.
 */
internal fun transcriptAvatarStep(
    subject: ChatSubject?,
    participant: ChatParticipant.TipUser?,
    viewerId: ID?,
): ChatStep? = when {
    participant == null -> null
    subject is ChatSubject.Group -> memberTrayStep(participant, ProfileOrigin.Chat, viewerId)
    else -> ChatStep.Profile(participant)
}

/**
 * Where a name tapped in a system line ("Sam joined from an invite link") leads in a group: the
 * tray, for the person the line named. Null leaves the tap to the standalone profile it opened
 * before, for the viewer themselves (their own card), for a person the transcript has not
 * resolved, and for a chat that is not a group, so the tap never ends in nothing.
 */
internal fun systemUserStep(
    subject: ChatSubject?,
    participant: ChatParticipant.TipUser?,
    userId: ID,
    viewerId: ID?,
): ChatStep? = when {
    subject !is ChatSubject.Group -> null
    userId == viewerId -> null
    participant == null || participant.userId != userId -> null
    else -> memberTrayStep(participant, ProfileOrigin.Chat, viewerId)
}

/** Whether a step is the member tray, which reads the group's roster so its host rows can enable. */
internal fun ChatStep.readsMemberRoster(): Boolean = this is ChatStep.GroupAvatarTray

/**
 * What the tray's one capsule does (revision 1276). Message opens a DM that exists, or the shipped
 * pending-DM composer for a confirmed common private group; everything else is View Profile. The
 * tray never starts a payment, a gate, a fee confirmation or a wait, and never unblocks.
 */
internal sealed interface TrayCta {
    /** The capsule's label is Message. */
    val isMessage: Boolean get() = this !is ViewProfile

    /** The shipped full profile, pushed with the origin the tray was opened with. */
    data object ViewProfile : TrayCta

    /** The DM with the member that already exists. */
    data class OpenDm(val chatId: ChatId) : TrayCta

    /** The shipped pending-DM composer, empty, with the group as the membership proof. */
    data class StartDm(val groupChatId: ChatId) : TrayCta
}

/** The inputs [resolveTrayCta] reads, taken from live state at draw time and again at tap time. */
internal data class TrayCtaInputs(
    val viewerId: ID?,
    val memberId: ID,
    /** The block and DM answers read for this member; see [TrayMemberLookup]. */
    val lookup: TrayMemberLookup,
    /** The chat the tray was opened from: a group, or a DM when it came from a mention in one. */
    val groupChatId: ChatId?,
    val isPrivate: Boolean,
    /** Explicit: the group says the viewer is still a member. */
    val viewerIsMember: Boolean,
    val roster: List<ChatMember>?,
    val rosterFailed: Boolean,
)

/**
 * The capsule, in the spec's order. Blocked, or anything not confirmed, is View Profile; never
 * Unblock and never a payment. An existing unblocked DM is Message even in a public group. With no
 * DM, Message needs an explicitly private group, a viewer still in it, and a roster that holds both
 * the viewer and the member.
 */
internal fun resolveTrayCta(inputs: TrayCtaInputs): TrayCta = with(inputs) {
    when {
        viewerId == null || viewerId == memberId -> TrayCta.ViewProfile
        // An answer read for anyone else, or not read yet, is unknown: not Message.
        lookup.memberId != memberId -> TrayCta.ViewProfile
        // An answer read while another account was signed in is not this viewer's.
        lookup.viewerId != viewerId -> TrayCta.ViewProfile
        lookup.blocked != false -> TrayCta.ViewProfile
        lookup.dm is TrayDm.Unknown -> TrayCta.ViewProfile
        // The DM the tray was opened from, for its own counterpart: Message would push the chat
        // on top of itself, so it is View Profile.
        lookup.dm is TrayDm.Exists && lookup.dm.chatId == groupChatId -> TrayCta.ViewProfile
        lookup.dm is TrayDm.Exists -> TrayCta.OpenDm(lookup.dm.chatId)
        isPrivate && viewerIsMember && groupChatId != null &&
            membershipCheck(isPrivate, roster, rosterFailed, memberId) == MembershipCheck.Confirmed &&
            roster?.any { it.userId == viewerId } == true -> TrayCta.StartDm(groupChatId)
        else -> TrayCta.ViewProfile
    }
}

/**
 * The route [cta] opens for [participant]. The pending-DM composer is built here, not through
 * `PayAnotherWay.destination`: that writes a draft into an existing DM. Its draft is empty, and
 * nothing is created or sent until the viewer sends from that screen.
 */
internal fun trayCtaRoute(
    cta: TrayCta,
    participant: ChatParticipant.TipUser,
    origin: ProfileOrigin,
    recipientName: String,
): NavKey = when (cta) {
    is TrayCta.OpenDm -> AppRoute.Messaging.Chat(ChatIdentifier.ByChatId(cta.chatId))
    is TrayCta.StartDm -> AppRoute.Messaging.PendingDm(
        recipient = participant.userId,
        recipientName = recipientName,
        rosterProof = cta.groupChatId,
        draft = "",
        fromTray = true,
    )
    TrayCta.ViewProfile -> ChatStep.Profile(contact = participant, origin = origin)
}

/**
 * The origin View Profile pushes with, judged when it is pushed. The tray's own origin was chosen
 * when it opened, and a DM's participant can hydrate after that: a tray opened before the
 * counterpart was known says [ProfileOrigin.Mention] for the DM's own person. The profile is the
 * chat's own when the member is the live DM's [counterpart], or when the DM held for them is the
 * chat now open ([heldDm] against [currentChatId]); that origin is what gives the profile its chat
 * underneath. Anything else keeps the [captured] origin.
 */
internal fun trayProfileOrigin(
    captured: ProfileOrigin,
    memberId: ID,
    counterpart: ID?,
    currentChatId: ChatId?,
    heldDm: TrayDm,
): ProfileOrigin = when {
    captured == ProfileOrigin.Chat -> ProfileOrigin.Chat
    counterpart != null && counterpart == memberId -> ProfileOrigin.Chat
    currentChatId != null && heldDm is TrayDm.Exists && heldDm.chatId == currentChatId -> ProfileOrigin.Chat
    else -> captured
}

/**
 * The capsule, run the way the tray runs it. [live] reads the capsule from the state at that
 * moment, for the member the tray was opened for, and is read twice: on the tap, and again when
 * [afterDismiss] runs, after the tray's dismiss animation, because a block or a DM can land in
 * between. If either read no longer carries the label that was tapped nothing opens (the tray
 * stays and redraws with the new label, or has gone and the viewer taps again); otherwise the push
 * takes the route of the dispatch-time read. [viewer] reads the signed-in account now: a follow-up
 * runs only for the account that tapped, so a logout or a switch in between opens nothing, even
 * when the scene runs the follow-up as the tray leaves. A tap counts only from the account the tray
 * was presented to ([presentedTo]), so a switch before the tap opens nothing either. One follow-up is held at a time: once
 * [held], a second tap does nothing. Returns whether a follow-up is held now.
 */
internal fun runTrayCta(
    held: Boolean,
    tapped: TrayCta,
    live: () -> TrayCta,
    presentedTo: ID?,
    viewer: () -> ID?,
    route: (TrayCta) -> NavKey,
    afterDismiss: (() -> Unit) -> Unit,
    push: (NavKey) -> Unit,
): Boolean {
    if (held) return true
    val tappedBy = viewer()?.takeIf { it == presentedTo } ?: return false
    if (live().isMessage != tapped.isMessage) return false
    afterDismiss {
        val atDispatch = live()
        if (viewer() == tappedBy && atDispatch.isMessage == tapped.isMessage) push(route(atDispatch))
    }
    return true
}

/** The route Report opens for [userId]. */
internal fun trayReportRoute(userId: ID): AppRoute =
    AppRoute.Messaging.Report(ReportSubject.User(userId))

/**
 * Report, the way the tray runs it: dismiss first, then push the report for [userId]. Like the
 * capsule, it runs only for the account that picked it ([viewer] is read now and after the
 * dismissal), and only when that is the account the tray was presented to ([presentedTo]). Returns whether a follow-up is held.
 */
internal fun runReport(
    userId: ID,
    presentedTo: ID?,
    viewer: () -> ID?,
    afterDismiss: (() -> Unit) -> Unit,
    push: (AppRoute) -> Unit,
): Boolean {
    val pickedBy = viewer()?.takeIf { it == presentedTo } ?: return false
    afterDismiss { if (viewer() == pickedBy) push(trayReportRoute(userId)) }
    return true
}

/**
 * One of Restrict, Lift or Remove, the way the tray runs it. The tray's draw can lag the chat, and
 * the follow-up runs after the dismissal, so the pick is judged twice on live state: when it is
 * picked and again when [dispatch] runs [act]. Both reads need the signed-in account to be the one the tray was presented to ([presentedTo]: a switch before the tap, while the first account's rows are still drawn, is refused), the same
 * group still open, and the grant and roster still allowing the row ([hostRowAllowed]). [dispatch]
 * is the scene's after-dismiss hook, or runs [act] at once. Returns whether the pick took.
 */
internal fun runHostRow(
    row: TrayMenuRow,
    group: ChatId,
    presentedTo: ID?,
    viewer: () -> ID?,
    currentGroup: () -> ChatId?,
    live: () -> MemberActions,
    dispatch: (() -> Unit) -> Unit,
    act: () -> Unit,
): Boolean {
    val pickedBy = viewer()?.takeIf { it == presentedTo } ?: return false
    fun stillAllowed() =
        viewer() == pickedBy && currentGroup() == group && hostRowAllowed(row, live())
    if (!stillAllowed()) return false
    dispatch { if (stillAllowed()) act() }
    return true
}

/**
 * The tray takes one pick: the capsule, Report, Restrict, Lift or Remove. Each pick replaces the
 * navigator's single after-dismiss hook, and the scene runs whichever hook it holds when the sheet
 * has gone, so a second pick before then would swap the first one's action for its own. A pick that
 * took holds the gate; one that did nothing leaves it open.
 */
internal class TrayPickGate {
    private var taken = false

    /** Runs [pick] unless an earlier pick took the gate; a pick that returns true takes it. */
    fun take(pick: () -> Boolean) {
        if (!taken) taken = pick()
    }
}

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
 * trailing and ⋯ leading. [cta] is the one capsule, resolved by [resolveTrayCta].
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
    cta: TrayCta,
    onCta: () -> Unit,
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

        FlipcashButton(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = CodeTheme.dimens.grid.x6)
                .testTag(if (cta.isMessage) "tray_message" else "tray_view_profile"),
            text = stringResource(if (cta.isMessage) R.string.action_message else R.string.action_viewProfile),
            onClick = onCta,
        )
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
                // The host rows wait for the roster, as the tray's picks do; Report never does.
                val enabled = trayMenuRowEnabled(row, actions)
                val tint = trayMenuRowColor(row, enabled, CodeTheme.colors)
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

/** Whether a row can be picked from [actions] as drawn: the host rows wait for the roster. */
internal fun trayMenuRowEnabled(row: TrayMenuRow, actions: MemberActions): Boolean =
    row == TrayMenuRow.Report || actions.groupEnabled

/**
 * A row's icon and label colour: its tint while enabled, the disabled content colour (the main
 * text at 38%, as Material draws a disabled item) while it waits, for the icon and the label alike.
 */
internal fun trayMenuRowColor(row: TrayMenuRow, enabled: Boolean, colors: ColorScheme): Color =
    if (enabled) trayMenuTint(row, colors) else colors.textMain.copy(alpha = 0.38f)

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
 * The one capsule is [TrayCta]: Message opens an existing DM or the empty pending-DM composer,
 * anything else opens the full profile. Every follow-up runs from the scene's after-dismiss hook, as
 * the tray's other picks do, and the capsule is resolved again on the tap, from live state, for this
 * member. The tray starts no payment, gate, fee confirmation or wait. [MemberModerationViewModel] is
 * the flow's, so a Remove confirm made after the tray has gone still has a live scope.
 */
@Composable
internal fun GroupAvatarTrayScreen(contact: ChatParticipant, origin: ProfileOrigin) {
    val participant = contact as? ChatParticipant.TipUser ?: return
    val chatViewModel = flowSharedViewModel<ChatViewModel>()
    val moderation = flowSharedViewModel<MemberModerationViewModel>()
    val lookupViewModel = flowSharedViewModel<TrayLookupViewModel>()
    val state by chatViewModel.stateFlow.collectAsStateWithLifecycle()
    val restrictions by moderation.restrictions.collectAsStateWithLifecycle()
    val rosters by moderation.rosters.collectAsStateWithLifecycle()
    val rosterFailed by moderation.rosterFailed.collectAsStateWithLifecycle()
    val navigator = LocalCodeNavigator.current
    val dismissSheet = LocalBottomSheetDismissDispatcher.current
    val userManager = LocalUserManager.current
    // The account this tray was presented to, fixed for its lifetime: a recomposition after an
    // account change must not retarget the first account's tray (and its rows) to the second.
    val presentedTo = remember { userManager?.trayViewerId() }
    val viewerId = presentedTo
    // The account signed in now. `viewerId` is the one last composed, and nothing recomposes the
    // screen when the account changes, so a tap and the follow-up after the dismissal read this.
    fun viewerNow(): ID? = userManager?.trayViewerId()
    val now by rememberMinuteClock(restrictions)

    val group = state.subject as? ChatSubject.Group
    val chatId: ChatId? = state.chatId
    val isHost = canModerate(state.subject, state.viewerState)
    LaunchedEffect(chatId, isHost) {
        if (isHost && chatId != null) moderation.loadRestrictions(chatId)
    }
    // A removal takes the roster out of the confirmed set until it is read again; read it again now
    // rather than leave the rows on "checking" with nothing in flight.
    val rosterConfirmed = chatId != null && rosters[chatId] != null
    LaunchedEffect(chatId, group?.isPrivate, group?.isMember, rosterConfirmed) {
        if (chatId != null && group?.isPrivate == true && group.isMember == true && !rosterConfirmed) {
            moderation.ensureRoster(chatId)
        }
    }

    // Block and DM answers read for this member alone, unknown until each source has emitted. A
    // different member gets a new holder, so nothing read for the last one carries over.
    val lookupHolder = remember(participant.userId) {
        MutableStateFlow(TrayMemberLookup.unknown(participant.userId))
    }
    LaunchedEffect(lookupViewModel, participant.userId) {
        lookupViewModel.lookup(participant.userId).collect { lookupHolder.value = it }
    }
    val lookup by lookupHolder.collectAsStateWithLifecycle()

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
            viewerId = viewerNow(),
            memberId = participant.userId,
            creatorId = currentGroup?.creator,
            isMember = currentGroup?.isMember == true,
            check = membershipCheck(
                isPrivate = currentGroup?.isPrivate == true,
                roster = currentChatId?.let(moderation::confirmedRoster),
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
    // The capsule from the state now, for this member: drawn from the last composition, and read
    // again by the tap and by the push after the dismissal, so a stale label never takes the wrong
    // route.
    fun ctaNow(): TrayCta {
        val current = chatViewModel.stateFlow.value
        val currentGroup = current.subject as? ChatSubject.Group
        val currentChatId = current.chatId
        return resolveTrayCta(
            TrayCtaInputs(
                viewerId = viewerNow(),
                memberId = participant.userId,
                lookup = lookupHolder.value,
                groupChatId = currentChatId,
                isPrivate = currentGroup?.isPrivate == true,
                viewerIsMember = currentGroup?.isMember == true,
                roster = currentChatId?.let(moderation::confirmedRoster),
                rosterFailed = currentChatId in moderation.rosterFailed.value,
            ),
        )
    }
    val cta = resolveTrayCta(
        TrayCtaInputs(
            viewerId = viewerId,
            memberId = participant.userId,
            lookup = lookup,
            groupChatId = chatId,
            isPrivate = group?.isPrivate == true,
            viewerIsMember = group?.isMember == true,
            roster = chatId?.let { rosters[it] },
            rosterFailed = chatId in rosterFailed,
        ),
    )
    // One pick is held at a time, whichever it is; a pick that finds the state changed holds none.
    val gate = remember { TrayPickGate() }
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
        cta = cta,
        onCta = {
            gate.take {
                runTrayCta(
                    held = false,
                    tapped = cta,
                    live = ::ctaNow,
                    presentedTo = presentedTo,
                    viewer = ::viewerNow,
                    route = {
                        // Read at the push, inside the dismissal's follow-up: the DM's participant
                        // can hydrate while the tray is open or between the tap and the dismissal.
                        val current = chatViewModel.stateFlow.value
                        val profileOrigin = trayProfileOrigin(
                            captured = origin,
                            memberId = participant.userId,
                            counterpart = (current.participant as? ChatParticipant.TipUser)?.userId,
                            currentChatId = current.chatId,
                            heldDm = lookupHolder.value.dm,
                        )
                        trayCtaRoute(it, participant, profileOrigin, name)
                    },
                    afterDismiss = { navigator.pendingSheetDismiss = it },
                    push = navigator::push,
                )
            }
        },
        onReport = {
            gate.take {
                runReport(
                    userId = participant.userId,
                    presentedTo = presentedTo,
                    viewer = ::viewerNow,
                    afterDismiss = { navigator.pendingSheetDismiss = it },
                    push = navigator::push,
                )
            }
        },
        onRestrict = {
            val group = chatId ?: return@GroupAvatarTrayContent
            gate.take {
                runHostRow(
                    row = TrayMenuRow.Restrict,
                    group = group,
                    presentedTo = presentedTo,
                    viewer = ::viewerNow,
                    currentGroup = { chatViewModel.stateFlow.value.chatId },
                    live = ::liveActions,
                    dispatch = { navigator.pendingSheetDismiss = it },
                    act = {
                        navigator.push(AppRoute.Messaging.SilenceUser(group, participant.userId, firstName, groupTitle))
                    },
                )
            }
        },
        onLift = {
            val group = chatId ?: return@GroupAvatarTrayContent
            gate.take {
                runHostRow(
                    row = TrayMenuRow.Lift,
                    group = group,
                    presentedTo = presentedTo,
                    viewer = ::viewerNow,
                    currentGroup = { chatViewModel.stateFlow.value.chatId },
                    live = ::liveActions,
                    // Lift acts at once (the viewer sees it land), then the sheet leaves; it holds no
                    // after-dismiss hook, but still takes the gate so no other pick follows it.
                    dispatch = { lift -> lift(); dismissSheet() },
                    act = { moderation.lift(group, participant.userId, name) },
                )
            }
        },
        onRemove = {
            val group = chatId ?: return@GroupAvatarTrayContent
            gate.take {
                runHostRow(
                    row = TrayMenuRow.Remove,
                    group = group,
                    presentedTo = presentedTo,
                    viewer = ::viewerNow,
                    currentGroup = { chatViewModel.stateFlow.value.chatId },
                    live = ::liveActions,
                    dispatch = { navigator.pendingSheetDismiss = it },
                    act = {
                        moderation.confirmRemove(
                            chatId = group,
                            userId = participant.userId,
                            firstName = firstName,
                            groupTitle = groupTitle,
                            // The alert can outlive the grant or the roster: read both again on confirm.
                            stillAllowed = {
                                viewerNow() == presentedTo &&
                                    chatViewModel.stateFlow.value.chatId == group &&
                                    hostRowAllowed(TrayMenuRow.Remove, liveActions())
                            },
                        )
                    },
                )
            }
        },
        onDismiss = dismissSheet,
    )
}
