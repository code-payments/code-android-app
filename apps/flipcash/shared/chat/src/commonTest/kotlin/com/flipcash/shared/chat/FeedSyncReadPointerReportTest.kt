package com.flipcash.shared.chat

import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.models.chat.ChatFeedPage
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.MessagePointer
import com.flipcash.services.models.chat.PointerType
import com.flipcash.services.models.UserProfile
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.ChatStateHolder
import com.flipcash.shared.chat.internal.delegates.FeedSyncDelegate
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * The READ pointer is written locally the moment a message is seen and reported to the server
 * afterwards, and nothing retries a report that fails. The local copy therefore survives — the
 * member row keeps whichever pointer is further ahead — while the server's stays behind, and every
 * other device, plus the pushes this one receives, goes on treating the chat as unread.
 *
 * A feed payload is the server's own copy, so the sync is where the two can be compared.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FeedSyncReadPointerReportTest {

    private val selfId = listOf<Byte>(1, 2, 3)
    private val chatId = ChatId("aabbccdd")

    /** Each chat's READ pointer: the server's copy in the feed, and the one stored locally. */
    private data class Pointers(val server: Long, val local: Long)

    private class Harness(pointers: Map<ChatId, Pointers>, selfId: List<Byte>) {
        val chats = pointers.map { (chatId, pointer) ->
            ChatMetadata(
                chatId = chatId,
                type = ChatType.TIP_DM,
                members = listOf(
                    ChatMember(
                        userId = selfId,
                        userProfile = UserProfile.Empty,
                        pointers = listOf(
                            MessagePointer(
                                type = PointerType.READ,
                                userId = selfId,
                                value = pointer.server,
                                timestamp = Instant.fromEpochSeconds(1_000),
                            )
                        ),
                    )
                ),
                lastMessage = null,
                lastActivity = Instant.fromEpochSeconds(1_000),
            )
        }

        val memberDataSource = mockk<ChatMemberDataSource>(relaxed = true).also { source ->
            coEvery { source.getSelfReadPointer(any(), any()) } answers { pointers.getValue(firstArg()).local }
        }

        val chatController = mockk<ChatController>(relaxed = true).also { controller ->
            coEvery { controller.getDmChatFeed(ChatType.CONTACT_DM, any()) } returns
                Result.success(ChatFeedPage(emptyList(), null, false))
            coEvery { controller.getDmChatFeed(ChatType.TIP_DM, any()) } returns
                Result.success(ChatFeedPage(chats, null, false))
        }

        val delegate = FeedSyncDelegate(
            messagingController = mockk(relaxed = true),
            chatController = chatController,
            metadataDataSource = mockk<ChatMetadataDataSource>(relaxed = true),
            messageDataSource = mockk<ChatMessageDataSource>(relaxed = true),
            memberDataSource = memberDataSource,
            stateHolder = ChatStateHolder(),
            userManager = mockk<UserManager>(relaxed = true).also {
                every { it.accountId } returns selfId
            },
        )

        fun sync(scope: TestScope): List<FeedSyncDelegate.Event> {
            val events = mutableListOf<FeedSyncDelegate.Event>()
            delegate.events.onEach { events += it }.launchIn(scope.backgroundScope)
            delegate.initialize(scope.backgroundScope)
            delegate.syncFeed()
            scope.runCurrent()
            return events
        }
    }

    @Test
    fun `a read the server never took is re-reported`() = runTest {
        val events = Harness(mapOf(chatId to Pointers(server = 3, local = 9)), selfId).sync(this)

        assertEquals(
            listOf(FeedSyncDelegate.Event.ReadPointersUnreported(mapOf(chatId to 9L))),
            events.filterIsInstance<FeedSyncDelegate.Event.ReadPointersUnreported>(),
            "the local pointer is ahead of the server's, so the advance never landed",
        )
    }

    @Test
    fun `a read the server already has is not re-reported`() = runTest {
        val events = Harness(mapOf(chatId to Pointers(server = 9, local = 9)), selfId).sync(this)

        assertTrue(
            events.none { it is FeedSyncDelegate.Event.ReadPointersUnreported },
            "the server is level with the client; there is nothing to report",
        )
    }

    // A4: one event per sync, so the consumer sends one batched call instead of one per chat.
    @Test
    fun `every read the server never took goes out in one event, before the catch-up`() = runTest {
        val behind = ChatId("11aa")
        val level = ChatId("22bb")
        val alsoBehind = ChatId("33cc")
        val events = Harness(
            mapOf(
                behind to Pointers(server = 3, local = 9),
                level to Pointers(server = 9, local = 9),
                alsoBehind to Pointers(server = 1, local = 4),
            ),
            selfId,
        ).sync(this)

        val reports = events.filterIsInstance<FeedSyncDelegate.Event.ReadPointersUnreported>()
        assertEquals(
            listOf(FeedSyncDelegate.Event.ReadPointersUnreported(mapOf(behind to 9L, alsoBehind to 4L))),
            reports,
        )
        val reportAt = events.indexOf(reports.single())
        val firstCatchUp = events.indexOfFirst {
            it is FeedSyncDelegate.Event.LoadMessages || it is FeedSyncDelegate.Event.DeltaSyncNeeded
        }
        assertTrue(firstCatchUp >= 0, "each never-fetched chat still loads")
        assertTrue(reportAt < firstCatchUp, "the re-report goes out before the catch-up loads")
        assertTrue(reportAt < events.indexOf(FeedSyncDelegate.Event.CatchUpComplete))
    }
}
