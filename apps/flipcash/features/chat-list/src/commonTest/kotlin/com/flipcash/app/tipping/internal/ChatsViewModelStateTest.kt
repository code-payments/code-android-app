package com.flipcash.app.tipping.internal

import com.flipcash.app.core.data.Loadable
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.ChatListProjection
import com.flipcash.shared.chat.ui.ConversationReference
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test

class ChatsViewModelStateTest {

    private fun reduce(state: ChatsViewModel.State, event: ChatsViewModel.Event) =
        ChatsViewModel.updateStateForEvent(event)(state)

    private val dm = ConversationReference(chatId = ChatId(byteArrayOf(1)))
    private val group = ConversationReference(chatId = ChatId(byteArrayOf(2)), isGroup = true)
    private val unreadDm = ConversationReference(chatId = ChatId(byteArrayOf(3)))

    private fun ids(vararg chats: ConversationReference) = chats.map { it.chatId.toString() }

    // The projection still carries the chip lists; the screen no longer reads them.
    private val projection = ChatListProjection.Empty.copy(
        main = ids(dm, group, unreadDm),
        unreadChip = ids(group, unreadDm),
        groupsChip = ids(group),
        dmsChip = ids(dm, unreadDm),
        archivedRowVisible = true,
        archivedRowCount = 2,
    )

    private val loaded = reduce(
        ChatsViewModel.State(),
        ChatsViewModel.Event.ChatsUpdated(Loadable.Loaded(listOf(dm, group, unreadDm)), projection),
    )

    @Test
    fun `every main-list row shows in feed order`() {
        assertEquals(listOf(dm, group, unreadDm), loaded.visibleChats)
    }

    @Test
    fun `the Archived row shows when something is archived`() {
        assertTrue(loaded.showsArchivedRow)
        assertFalse(reduce(loaded, ChatsViewModel.Event.ChatsUpdated(Loadable.Loaded(listOf(dm)), ChatListProjection.Empty)).showsArchivedRow)
    }

    @Test
    fun `an empty main list with archived chats is not the no-chats prompt`() {
        val archivedOnly = reduce(
            ChatsViewModel.State(),
            ChatsViewModel.Event.ChatsUpdated(Loadable.Loaded(emptyList()), projection.copy(main = emptyList())),
        )
        assertFalse(archivedOnly.hasNoChatsAtAll)
        assertTrue(archivedOnly.visibleChats.isEmpty())

        val nothing = reduce(
            ChatsViewModel.State(),
            ChatsViewModel.Event.ChatsUpdated(Loadable.Loaded(emptyList()), ChatListProjection.Empty),
        )
        assertTrue(nothing.hasNoChatsAtAll)
    }
}
