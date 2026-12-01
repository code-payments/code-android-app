package com.flipcash.shared.chat

import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.MessagePointer
import com.flipcash.services.models.chat.PointerType
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.ChatStateHolder
import com.flipcash.shared.chat.internal.delegates.MessagingDelegate
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Advancing our own READ pointer stores the `unread_seq` of the message it moves to, as the
 * server's copy of a pointer carries it. A group echoes no pointer back, so without this every
 * group would count from a lookup until the next feed brought a pointer further ahead.
 */
class ReadPointerAdvanceStampTest {

    private val selfId = listOf<Byte>(1, 2, 3)
    private val chatId = ChatId("aabbccdd")
    private val chatHex = "aabbccdd"

    private val memberDataSource = mockk<ChatMemberDataSource>(relaxed = true)
    private val messageDataSource = mockk<ChatMessageDataSource>(relaxed = true)

    private val delegate = MessagingDelegate(
        chatController = mockk(relaxed = true),
        messagingController = mockk(relaxed = true),
        metadataDataSource = mockk<ChatMetadataDataSource>(relaxed = true).also {
            every { it.chatIdHex(chatId) } returns chatHex
        },
        messageDataSource = messageDataSource,
        memberDataSource = memberDataSource,
        notifications = mockk(relaxed = true),
        userManager = mockk<UserManager>(relaxed = true).also {
            every { it.accountId } returns selfId
        },
        stateHolder = ChatStateHolder(),
        analytics = RecordingAnalytics(),
        senderResolver = mockk(relaxed = true),
    )

    private suspend fun storedPointerAfterAdvancingTo(messageId: Long): MessagePointer {
        val stored = slot<MessagePointer>()
        coEvery { memberDataSource.updatePointers(chatId, capture(stored)) } returns Unit
        delegate.advanceReadPointer(chatId, messageId)
        coVerify(exactly = 1) { memberDataSource.updatePointers(chatId, any()) }
        return stored.captured
    }

    @Test
    fun `the pointer takes the unread_seq of the stored message it moves to`() = runTest {
        coEvery { messageDataSource.getUnreadSeq(chatHex, 7) } returns 4

        val pointer = storedPointerAfterAdvancingTo(7)

        assertEquals(PointerType.READ, pointer.type)
        assertEquals(7, pointer.value)
        assertEquals(4, pointer.unreadSeq)
    }

    @Test
    fun `the pointer's unread_seq stays absent when the message isn't stored`() = runTest {
        coEvery { messageDataSource.getUnreadSeq(chatHex, 7) } returns null

        val pointer = storedPointerAfterAdvancingTo(7)

        assertEquals(7, pointer.value)
        assertNull(pointer.unreadSeq)
    }
}
