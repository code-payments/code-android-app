package com.flipcash.shared.chat

import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.MessagePointer
import com.flipcash.services.models.chat.PointerType
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.ChatStateHolder
import com.flipcash.shared.chat.internal.delegates.FeedSyncDelegate
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * A feed write waits up to `READ_STAMP_WAIT` (1.5 s) for the stamps its chats' counts need, so the
 * list paints exact counts. A READ pointer that carries its own `unread_seq` needs none, so a feed
 * whose pointers all carry one writes straight away. Each test's lookup never answers unless it
 * says otherwise, so any lookup shows up as the full wait.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FeedReadStampHoldTest {

    private val selfId = listOf<Byte>(1, 2, 3)
    private val otherId = listOf<Byte>(4, 5, 6)
    private val chatIds = listOf("11223344", "55667788", "99aabbcc").map(::ChatId)

    // Stamped with its own id, so the newest (9) is four past a pointer at 5.
    private fun message(messageId: Long) = ChatMessage(
        messageId = messageId,
        senderId = otherId,
        content = listOf(MessageContent.Text("hi")),
        timestamp = Instant.fromEpochSeconds(messageId),
        unreadSeq = messageId,
    )

    private fun readPointer(value: Long, unreadSeq: Long?) = MessagePointer(
        type = PointerType.READ,
        userId = selfId,
        value = value,
        timestamp = Instant.fromEpochSeconds(1_000),
        unreadSeq = unreadSeq,
    )

    private fun chat(chatId: ChatId, read: MessagePointer, newest: ChatMessage = message(9)) = ChatMetadata(
        chatId = chatId,
        type = ChatType.GROUP,
        members = listOf(
            ChatMember(userId = selfId, userProfile = UserProfile.Empty, pointers = listOf(read)),
            ChatMember(userId = otherId, userProfile = UserProfile.Empty, pointers = emptyList()),
        ),
        lastMessage = newest,
        lastActivity = Instant.fromEpochSeconds(2_000),
    )

    /**
     * [rowAfterWrite] is the READ pointer a chat's self row will hold once the write lands, where
     * it isn't the server's copy: the row's own pointer, when that is ahead of or level with it.
     */
    private inner class Harness(
        private val rowAfterWrite: Map<ChatId, MessagePointer> = emptyMap(),
        fetch: suspend () -> Result<ChatMessage> = { awaitCancellation() },
    ) {
        val messagingController = mockk<ChatMessagingController>().also {
            coEvery { it.getMessage(any(), any(), any()) } coAnswers { fetch() }
        }

        val delegate = FeedSyncDelegate(
            messagingController = messagingController,
            chatController = mockk<ChatController>(relaxed = true),
            metadataDataSource = mockk<ChatMetadataDataSource>(relaxed = true),
            // No pointer's message is stored on the device.
            messageDataSource = mockk<ChatMessageDataSource>(relaxed = true).also {
                coEvery { it.getUnreadSeq(any(), any()) } returns null
            },
            memberDataSource = mockk<ChatMemberDataSource>(relaxed = true).also {
                coEvery { it.selfReadPointersAfterWrite(any(), any()) } answers {
                    secondArg<Map<ChatId, MessagePointer?>>().mapValues { (chatId, copy) -> rowAfterWrite[chatId] ?: copy }
                }
            },
            stateHolder = ChatStateHolder(),
            userManager = mockk<UserManager>(relaxed = true).also {
                every { it.accountId } returns selfId
                every { it.profile } returns null
            },
        )
    }

    @Test
    fun `a feed whose READ pointers carry unread_seq writes without a lookup or a wait`() = runTest {
        val harness = Harness()

        harness.delegate.writeFeed(chatIds.map { chat(it, readPointer(5, unreadSeq = 5)) })

        assertEquals(0L, currentTime)
        coVerify(exactly = 0) { harness.messagingController.getMessage(any(), any(), any()) }
    }

    @Test
    fun `a dot chat whose pointer carries unread_seq writes without a lookup or a wait`() = runTest {
        // Unread by ids (9 is past 5) but not by stamps: the newest message doesn't count, so the
        // row shows a dot. Its count is known from the pointer's own stamp, so nothing is fetched.
        val harness = Harness()
        val notCounting = message(9).copy(unreadSeq = 5)

        harness.delegate.writeFeed(listOf(chat(chatIds[0], readPointer(5, unreadSeq = 5), newest = notCounting)))

        assertEquals(0L, currentTime)
        coVerify(exactly = 0) { harness.messagingController.getMessage(any(), any(), any()) }
    }

    @Test
    fun `a pointer without unread_seq holds the write no longer than READ_STAMP_WAIT`() = runTest {
        val harness = Harness()

        harness.delegate.writeFeed(listOf(chat(chatIds[0], readPointer(5, unreadSeq = null))))

        assertEquals(1_500L, currentTime)
        coVerify(exactly = 1) { harness.messagingController.getMessage(chatIds[0], 5, any()) }
    }

    @Test
    fun `only the chats whose pointers lack unread_seq are looked up`() = runTest {
        val harness = Harness(fetch = { Result.success(message(5)) })

        harness.delegate.writeFeed(
            listOf(
                chat(chatIds[0], readPointer(5, unreadSeq = 5)),
                chat(chatIds[1], readPointer(5, unreadSeq = null)),
                chat(chatIds[2], readPointer(9, unreadSeq = null)),
            ),
        )

        coVerify(exactly = 1) { harness.messagingController.getMessage(any(), any(), any()) }
        coVerify(exactly = 1) { harness.messagingController.getMessage(chatIds[1], 5, any()) }
    }

    @Test
    fun `the row's own stamp at the same message spares the lookup`() = runTest {
        // Read here and advanced locally: the server's copy names the same message without a stamp
        // and is ignored whole, so the row keeps its own.
        val harness = Harness(rowAfterWrite = mapOf(chatIds[0] to readPointer(5, unreadSeq = 5)))

        harness.delegate.writeFeed(listOf(chat(chatIds[0], readPointer(5, unreadSeq = null))))

        assertEquals(0L, currentTime)
        coVerify(exactly = 0) { harness.messagingController.getMessage(any(), any(), any()) }
    }

    @Test
    fun `a row ahead of the server without a stamp is looked up though the server's copy has one`() = runTest {
        // The row was advanced to 7 before pointers carried a stamp, and the server hasn't seen it.
        val harness = Harness(
            rowAfterWrite = mapOf(chatIds[0] to readPointer(7, unreadSeq = null)),
            fetch = { Result.success(message(7)) },
        )

        harness.delegate.writeFeed(listOf(chat(chatIds[0], readPointer(5, unreadSeq = 5))))

        coVerify(exactly = 1) { harness.messagingController.getMessage(chatIds[0], 7, any()) }
    }
}
