package com.flipcash.app.messenger.internal.screens.profile

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Feedback
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.ui.graphics.vector.ImageVector
import com.flipcash.features.messenger.R

/**
 * What the group profile's top-right overflow can do, in the order it lists them.
 *
 * Kept apart from the composable that draws the menu so what each viewer is offered can be tested
 * without a screen: Mute follows membership, and Report does not.
 */
internal enum class GroupProfileMenuAction {
    JoinRequests,
    InviteLinks,
    Encryption,
    Mute,
    Moderation,
    Report,

    /** Report as a joined private group's Group Info words and draws it. */
    ReportGroup;

    /** Report is drawn in the destructive colour, after a divider. */
    val isDestructive: Boolean get() = this == Report || this == ReportGroup

    @androidx.annotation.StringRes
    fun labelRes(): Int = when (this) {
        JoinRequests -> R.string.title_joinRequests
        InviteLinks -> R.string.title_inviteLinks
        ReportGroup -> R.string.title_reportGroup
        Encryption -> R.string.title_encryption
        Mute -> R.string.title_muteChat
        Moderation -> R.string.title_moderation
        Report -> R.string.title_report
    }

    /** A private group is end-to-end encrypted, so its Encryption row shows a closed lock. */
    fun icon(isPrivate: Boolean = false): ImageVector = when (this) {
        JoinRequests -> Icons.Outlined.PersonAdd
        InviteLinks -> Icons.Outlined.Link
        ReportGroup -> Icons.Outlined.Flag
        Encryption -> if (isPrivate) Icons.Filled.Lock else Icons.Outlined.LockOpen
        Mute -> Icons.Outlined.NotificationsOff
        Moderation -> Icons.Outlined.Shield
        Report -> Icons.Outlined.Feedback
    }
}

/**
 * The overflow's rows for a viewer.
 *
 * A non-member has no notification setting to change, so Mute is members only. Report is always
 * there: a group you have already left is the one you are most likely to report. Invite, Edit and
 * Leave are not here; they live on the profile's own buttons.
 */
internal fun groupProfileMenuActions(isMember: Boolean, canModerate: Boolean = false): List<GroupProfileMenuAction> = buildList {
    add(GroupProfileMenuAction.Encryption)
    if (isMember) add(GroupProfileMenuAction.Mute)
    if (canModerate) add(GroupProfileMenuAction.Moderation)
    add(GroupProfileMenuAction.Report)
}

/**
 * The overflow's rows on the Group Info of a private group the viewer is in.
 *
 * Mute is not here: it is one of the page's own buttons. Join Requests is the lobby host's, and
 * only while somebody is waiting; Invite Links follows the server's `can_invite`.
 */
internal fun joinedPrivateMenuActions(
    isLobbyHost: Boolean,
    waiting: Int,
    canInvite: Boolean,
    canModerate: Boolean,
): List<GroupProfileMenuAction> = buildList {
    if (isLobbyHost && waiting > 0) add(GroupProfileMenuAction.JoinRequests)
    if (canInvite) add(GroupProfileMenuAction.InviteLinks)
    add(GroupProfileMenuAction.Encryption)
    if (canModerate) add(GroupProfileMenuAction.Moderation)
    add(GroupProfileMenuAction.ReportGroup)
}
