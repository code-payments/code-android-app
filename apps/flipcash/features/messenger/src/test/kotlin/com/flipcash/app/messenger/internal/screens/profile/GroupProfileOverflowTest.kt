package com.flipcash.app.messenger.internal.screens.profile

import com.flipcash.features.messenger.R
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
    fun `a lobby host with requests waiting leads with join requests`() {
        assertEquals(
            listOf(
                GroupProfileMenuAction.JoinRequests,
                GroupProfileMenuAction.Encryption,
                GroupProfileMenuAction.Moderation,
                GroupProfileMenuAction.ReportGroup,
            ),
            joinedPrivateMenuActions(isLobbyHost = true, waiting = 3, canModerate = true),
        )
    }

    @Test
    fun `encryption leads when nobody is waiting`() {
        assertEquals(
            listOf(
                GroupProfileMenuAction.Encryption,
                GroupProfileMenuAction.Moderation,
                GroupProfileMenuAction.ReportGroup,
            ),
            joinedPrivateMenuActions(isLobbyHost = true, waiting = 0, canModerate = true),
        )
    }

    @Test
    fun `waiting requests are not offered to a viewer who is not the lobby host`() {
        assertEquals(
            listOf(GroupProfileMenuAction.Encryption, GroupProfileMenuAction.ReportGroup),
            joinedPrivateMenuActions(isLobbyHost = false, waiting = 3, canModerate = false),
        )
    }

    @Test
    fun `no menu row is titled invite links`() {
        // Manage Invites keeps the title. A host opens it from Invite People, so no row carries it.
        assertTrue(GroupProfileMenuAction.entries.none { it.labelRes() == R.string.title_inviteLinks })
    }

    @Test
    fun `no private variant offers mute`() {
        for (host in listOf(true, false)) for (waiting in listOf(0, 2)) for (moderate in listOf(true, false)) {
            assertTrue(GroupProfileMenuAction.Mute !in joinedPrivateMenuActions(host, waiting, moderate))
        }
    }
}
