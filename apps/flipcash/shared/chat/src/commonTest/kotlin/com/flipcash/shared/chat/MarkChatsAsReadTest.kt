package com.flipcash.shared.chat

import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.models.AdvancePointerError
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.MessagePointer
import com.flipcash.services.models.chat.PointerAdvance
import com.flipcash.services.models.chat.PointerType
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.ChatStateHolder
import com.flipcash.shared.chat.internal.delegates.MessagingDelegate
import com.getcode.opencode.model.core.ID
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Marking several chats read in one call (select mode's Mark as Read, Read All) leaves exactly
 * what marking each chat read one at a time leaves — the stored READ pointers, the received
 * analytics, the dismissed notifications and each chat's result — and sends one
 * BatchAdvancePointer instead of one AdvancePointer per chat.
 */
class MarkChatsAsReadTest {

    private val selfId: ID = listOf(1, 2, 3)
    private val otherId: ID = listOf(4, 5, 6)

    private val dm = ChatId("aa00")
    private val group = ChatId("bb00")
    private val alreadyRead = ChatId("cc00")
    private val nothingStored = ChatId("dd00")

    private class Chat(
        val hex: String,
        val type: ChatType,
        val latest: Long?,
        val readThrough: Long,
        val inbound: List<Long>,
    )

    private val chats = mapOf(
        dm to Chat(hex = "aa00", type = ChatType.CONTACT_DM, latest = 3, readThrough = 0, inbound = listOf(1, 2, 3)),
        group to Chat(hex = "bb00", type = ChatType.GROUP, latest = 5, readThrough = 4, inbound = listOf(5)),
        alreadyRead to Chat(hex = "cc00", type = ChatType.CONTACT_DM, latest = 2, readThrough = 2, inbound = emptyList()),
        nothingStored to Chat(hex = "dd00", type = ChatType.CONTACT_DM, latest = null, readThrough = 0, inbound = emptyList()),
    )

    /** The stored pointer without its timestamp, which is the wall clock at the write. */
    private data class StoredRead(val chatId: ChatId, val type: PointerType, val value: Long, val unreadSeq: Long?)

    /** One delegate over the chats above, recording everything a read leaves behind. */
    private inner class Harness(
        accountId: ID? = selfId,
        private val refused: Map<ChatId, Throwable> = emptyMap(),
    ) {
        val analytics = RecordingAnalytics()
        val stored = mutableListOf<StoredRead>()
        val dismissed = mutableListOf<ChatId>()
        val singleCalls = mutableListOf<Pair<ChatId, Long>>()
        val batchCalls = mutableListOf<List<PointerAdvance>>()

        private fun resultFor(chatId: ChatId): Result<Unit> =
            refused[chatId]?.let { Result.failure(it) } ?: Result.success(Unit)

        private val messagingController = mockk<ChatMessagingController>().also { controller ->
            coEvery { controller.advancePointer(any(), PointerType.READ, any()) } answers {
                val chatId = firstArg<ChatId>()
                singleCalls += chatId to thirdArg<Long>()
                resultFor(chatId)
            }
            coEvery { controller.advancePointers(any()) } answers {
                val advances = firstArg<Collection<PointerAdvance>>().toList()
                batchCalls += advances
                advances.associateWith { resultFor(it.chatId) }
            }
        }

        private val memberDataSource = mockk<ChatMemberDataSource>().also { source ->
            coEvery { source.getSelfReadPointer(any(), selfId) } answers { chats.getValue(firstArg()).readThrough }
            coEvery { source.updatePointers(any(), any()) } answers {
                val pointer = secondArg<MessagePointer>()
                stored += StoredRead(firstArg(), pointer.type, pointer.value, pointer.unreadSeq)
            }
        }

        private val messageDataSource = mockk<ChatMessageDataSource>().also { source ->
            coEvery { source.getLatestMessageId(any()) } answers { chats.getValue(firstArg()).latest }
            coEvery { source.getUnreadSeq(any(), any()) } answers { secondArg<Long>() * 10 }
            coEvery { source.getInboundMessagesInRange(any(), selfId, any(), any()) } answers {
                val chat = chats.getValue(firstArg())
                val after = thirdArg<Long>()
                val through = arg<Long>(3)
                chat.inbound.filter { it in (after + 1)..through }.map { inbound(it) }
            }
        }

        private val metadataDataSource = mockk<ChatMetadataDataSource>().also { source ->
            every { source.chatIdHex(any()) } answers { chats.getValue(firstArg()).hex }
            coEvery { source.getChatType(any()) } answers { chats.getValue(firstArg()).type }
        }

        val delegate = MessagingDelegate(
            chatController = mockk(relaxed = true),
            messagingController = messagingController,
            metadataDataSource = metadataDataSource,
            messageDataSource = messageDataSource,
            memberDataSource = memberDataSource,
            notifications = object : ChatNotifications {
                override fun dismiss(chatId: ChatId) { dismissed += chatId }
            },
            userManager = mockk<UserManager>(relaxed = true).also {
                every { it.accountId } returns accountId
            },
            stateHolder = ChatStateHolder(),
            analytics = analytics,
            senderResolver = mockk(relaxed = true),
        )

        private fun inbound(messageId: Long) = ChatMessage(
            messageId = messageId,
            senderId = otherId,
            content = listOf(MessageContent.Text("hello")),
            timestamp = Instant.fromEpochSeconds(1000),
            unreadSeq = 0,
        )
    }

    private val all = listOf(dm, group, alreadyRead, nothingStored)

    /** Marks [chatIds] read one at a time, as the chat list did before the batch. */
    private suspend fun Harness.markEach(chatIds: List<ChatId>): Map<ChatId, Result<Unit>> =
        chatIds.associateWith { delegate.markAsRead(it) }

    private fun assertSameLocalState(singles: Harness, batch: Harness) {
        assertEquals(singles.stored.toSet(), batch.stored.toSet(), "stored READ pointers")
        assertEquals(singles.stored.size, batch.stored.size, "stored READ pointer writes")
        assertEquals(
            singles.analytics.events.groupingBy { it }.eachCount(),
            batch.analytics.events.groupingBy { it }.eachCount(),
            "received analytics",
        )
        assertEquals(singles.dismissed.toSet(), batch.dismissed.toSet(), "dismissed notifications")
    }

    private fun Map<ChatId, Result<Unit>>.outcomes(): Map<ChatId, String> =
        mapValues { (_, result) -> result.exceptionOrNull()?.let { it::class.simpleName + ": " + it.message } ?: "ok" }

    // A3 + A4
    @Test
    fun `marking several chats read leaves what marking each one does, with one batched call`() = runTest {
        val singles = Harness()
        val batch = Harness()

        val singleResults = singles.markEach(all)
        val batchResults = batch.delegate.markChatsAsRead(all)

        assertSameLocalState(singles, batch)
        // A chat with no message to read sends nothing either way; the batch leaves it out.
        assertEquals(singleResults.filterKeys { it != nothingStored }.outcomes(), batchResults.outcomes())

        assertEquals(listOf(dm to 3L, group to 5L, alreadyRead to 2L), singles.singleCalls)
        assertEquals(emptyList(), batch.singleCalls)
        assertEquals(
            listOf(
                listOf(
                    PointerAdvance(dm, PointerType.READ, 3),
                    PointerAdvance(group, PointerType.READ, 5),
                    PointerAdvance(alreadyRead, PointerType.READ, 2),
                )
            ),
            batch.batchCalls,
        )
    }

    // A2 + A3
    @Test
    fun `a chat the server refuses fails alone and keeps its local read, as its single mark does`() = runTest {
        val refused = mapOf<ChatId, Throwable>(group to AdvancePointerError.Denied())
        val singles = Harness(refused = refused)
        val batch = Harness(refused = refused)

        val singleResults = singles.markEach(all)
        val batchResults = batch.delegate.markChatsAsRead(all)

        assertSameLocalState(singles, batch)
        assertEquals(singleResults.filterKeys { it != nothingStored }.outcomes(), batchResults.outcomes())
        assertTrue(batchResults.getValue(group).exceptionOrNull() is AdvancePointerError.Denied)
        assertTrue(batch.stored.any { it.chatId == group && it.value == 5L })
    }

    // A3
    @Test
    fun `without an account every chat fails and its notifications still clear, as each single mark does`() = runTest {
        val singles = Harness(accountId = null)
        val batch = Harness(accountId = null)

        val singleResults = singles.markEach(all)
        val batchResults = batch.delegate.markChatsAsRead(all)

        assertSameLocalState(singles, batch)
        assertEquals(singleResults.filterKeys { it != nothingStored }.outcomes(), batchResults.outcomes())
        assertEquals(emptyList(), batch.batchCalls)
    }

    @Test
    fun `a chat listed twice is read once`() = runTest {
        val batch = Harness()

        batch.delegate.markChatsAsRead(listOf(dm, dm))

        assertEquals(listOf(listOf(PointerAdvance(dm, PointerType.READ, 3))), batch.batchCalls)
        assertEquals(listOf(dm), batch.dismissed)
    }

    @Test
    fun `chats with nothing to read send nothing`() = runTest {
        val batch = Harness()

        val results = batch.delegate.markChatsAsRead(listOf(nothingStored))

        assertEquals(emptyMap(), results)
        assertEquals(emptyList(), batch.batchCalls)
        assertEquals(emptyList(), batch.dismissed)
    }
}
