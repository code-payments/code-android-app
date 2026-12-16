package com.flipcash.app.messenger.internal.screens.profile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the group profile's overflow offers, and to whom.
 *
 * Edit moved out to its own button (shown from the server's `canEdit`, which is not a local guess
 * about membership or creatorship), so the menu is Encryption, Mute for members, and Report.
 */
class GroupProfileOverflowTest {

    @Test
    fun `a member is offered encryption, mute and report in that order`() {
        assertEquals(
            listOf(
                GroupProfileMenuAction.Encryption,
                GroupProfileMenuAction.Mute,
                GroupProfileMenuAction.Report,
            ),
            groupProfileMenuActions(isMember = true),
        )
    }

    @Test
    fun `a non-member is not offered mute but is offered report`() {
        assertEquals(
            listOf(GroupProfileMenuAction.Encryption, GroupProfileMenuAction.Report),
            groupProfileMenuActions(isMember = false),
        )
    }

    @Test
    fun `only the two reports are destructive`() {
        assertEquals(
            listOf(GroupProfileMenuAction.Report, GroupProfileMenuAction.ReportGroup),
            GroupProfileMenuAction.entries.filter { it.isDestructive },
        )
    }

    @Test
    fun `a lobby host with requests waiting leads with join requests, then invite links`() {
        assertEquals(
            listOf(
                GroupProfileMenuAction.JoinRequests,
                GroupProfileMenuAction.InviteLinks,
                GroupProfileMenuAction.Encryption,
                GroupProfileMenuAction.Moderation,
                GroupProfileMenuAction.ReportGroup,
            ),
            joinedPrivateMenuActions(isLobbyHost = true, waiting = 3, canInvite = true, canModerate = true),
        )
    }

    @Test
    fun `invite links leads when nobody is waiting`() {
        assertEquals(
            listOf(
                GroupProfileMenuAction.InviteLinks,
                GroupProfileMenuAction.Encryption,
                GroupProfileMenuAction.ReportGroup,
            ),
            joinedPrivateMenuActions(isLobbyHost = true, waiting = 0, canInvite = true, canModerate = false),
        )
    }

    @Test
    fun `waiting requests are not offered to a viewer who is not the lobby host`() {
        assertEquals(
            listOf(GroupProfileMenuAction.Encryption, GroupProfileMenuAction.ReportGroup),
            joinedPrivateMenuActions(isLobbyHost = false, waiting = 3, canInvite = false, canModerate = false),
        )
    }

    @Test
    fun `invite links needs can_invite`() {
        assertEquals(
            listOf(
                GroupProfileMenuAction.JoinRequests,
                GroupProfileMenuAction.Encryption,
                GroupProfileMenuAction.ReportGroup,
            ),
            joinedPrivateMenuActions(isLobbyHost = true, waiting = 1, canInvite = false, canModerate = false),
        )
    }

    @Test
    fun `no private variant offers mute`() {
        for (host in listOf(true, false)) for (invite in listOf(true, false)) for (moderate in listOf(true, false)) {
            assertTrue(GroupProfileMenuAction.Mute !in joinedPrivateMenuActions(host, 2, invite, moderate))
        }
    }
}
