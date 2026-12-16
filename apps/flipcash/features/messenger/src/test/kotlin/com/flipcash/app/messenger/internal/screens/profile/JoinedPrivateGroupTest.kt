package com.flipcash.app.messenger.internal.screens.profile

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.flipcash.app.core.AppRoute
import com.flipcash.app.messenger.internal.ChatSubject
import com.flipcash.app.messenger.internal.screens.profile.edit.isJoinedPrivateEditor
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.MediaItem
import com.getcode.navigation.core.CodeNavigator
import com.getcode.navigation.core.EmptyCodeNavigator
import io.mockk.every
import io.mockk.mockk
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class JoinedPrivateGroupTest {
    private val host = listOf<Byte>(1)
    private val viewer = listOf<Byte>(2)
    private val other = listOf<Byte>(3)

    private val withPhoto = UserProfile.Empty.copy(profilePicture = mockk<MediaItem>())
    private val noPhoto = UserProfile.Empty.copy(profilePicture = null)

    @Test
    fun `the creator is Host, including when the creator is the viewer`() {
        assertEquals(GroupMemberBadge.Host, groupMemberBadge(host, host, viewer, noPhoto))
        assertEquals(GroupMemberBadge.Host, groupMemberBadge(host, host, host, noPhoto))
    }

    @Test
    fun `the viewer is asked for a photo only once their profile resolved without one`() {
        assertEquals(GroupMemberBadge.AddPhoto, groupMemberBadge(viewer, host, viewer, noPhoto))
        assertEquals(GroupMemberBadge.You, groupMemberBadge(viewer, host, viewer, withPhoto))
        assertEquals(GroupMemberBadge.You, groupMemberBadge(viewer, host, viewer, null))
    }

    @Test
    fun `anyone else has no badge`() {
        assertNull(groupMemberBadge(other, host, viewer, noPhoto))
        assertNull(groupMemberBadge(other, null, null, null))
    }

    private fun member(id: List<Byte>) = ChatMember(id, UserProfile.Empty, emptyList())

    @Test
    fun `fetched members are listed over the known ones`() {
        val roster = joinedRoster(listOf(member(host), member(other)), listOf(member(viewer)), 2)
        assertEquals(listOf(host, other), roster.rows.map { it.userId })
        assertFalse(roster.opensFullList)
    }

    @Test
    fun `the known members stand in until a fetch answers, and the full list stays reachable`() {
        val roster = joinedRoster(emptyList(), listOf(member(viewer)), 12)
        assertEquals(listOf(viewer), roster.rows.map { it.userId })
        assertTrue(roster.opensFullList)
    }

    private fun group(isMember: Boolean?, isPrivate: Boolean) = ChatSubject.Group(
        chatId = ChatId(byteArrayOf(1)),
        groupTitle = "Fixture",
        picture = null,
        memberCount = 3L,
        rules = null,
        isMember = isMember,
        isPrivate = isPrivate,
    )

    @Test
    fun `only a joined private group with a working key gets the photo and name editor`() {
        assertTrue(isJoinedPrivateEditor(group(true, true), wrongKey = false))
        assertFalse(isJoinedPrivateEditor(group(true, true), wrongKey = true))
        assertFalse(isJoinedPrivateEditor(group(true, false), wrongKey = false))
        assertFalse(isJoinedPrivateEditor(group(false, true), wrongKey = false))
        assertFalse(isJoinedPrivateEditor(group(null, true), wrongKey = false))
        assertFalse(isJoinedPrivateEditor(null, wrongKey = false))
    }

    private fun navigator(vararg entries: NavKey): CodeNavigator {
        val backStack = NavBackStack<NavKey>(entries.first())
        entries.drop(1).forEach { backStack.add(it) }
        return CodeNavigator(
            backStack = backStack,
            resultStore = EmptyCodeNavigator.resultStore,
            onRootReached = {},
        )
    }

    private val page = mockk<NavKey>(relaxed = true)
    private val chat = mockk<NavKey>(relaxed = true)

    private fun landedFrom(vararg entries: NavKey): List<NavKey> {
        val root = navigator(*entries)
        landAfterPrivateLeave(root, sheetNavigator = null)
        return root.backStack.toList()
    }

    @Test
    fun `leaving from a chat over the chat list pops back to the list`() {
        assertEquals(listOf<NavKey>(AppRoute.Tabs.Chats), landedFrom(AppRoute.Tabs.Chats, chat, page))
    }

    @Test
    fun `leaving from Archived lands on the chat list, not on Archived`() {
        assertEquals(
            listOf<NavKey>(AppRoute.Tabs.Chats),
            landedFrom(AppRoute.Tabs.Chats, AppRoute.Messaging.ArchivedChats, chat, page),
        )
    }

    @Test
    fun `leaving with no chat list on the stack replaces the stack with it`() {
        assertEquals(listOf<NavKey>(AppRoute.Tabs.Chats), landedFrom(AppRoute.Tabs.Scanner, chat, page))
    }

    @Test
    fun `leaving from a page inside a sheet asks the sheet's owner to take the sheet down`() {
        val owner = navigator(
            AppRoute.Tabs.Scanner,
            AppRoute.Main.Sheet(AppRoute.Sheets.ActivityHistory),
        )
        val inner = navigator(page)
        landAfterPrivateLeave(inner, sheetNavigator = owner)
        assertEquals(listOf(page), inner.backStack.toList())
        assertNotNull(owner.pendingSheetDismiss)
        owner.pendingSheetDismiss?.invoke()
        assertEquals<List<NavKey>>(listOf(AppRoute.Tabs.Chats), owner.backStack.toList())
    }
}
