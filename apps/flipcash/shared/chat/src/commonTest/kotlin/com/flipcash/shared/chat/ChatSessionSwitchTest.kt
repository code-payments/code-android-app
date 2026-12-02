package com.flipcash.shared.chat

import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.app.persistence.sources.ContactDataSource
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.controllers.EventStreamingController
import com.flipcash.services.models.chat.BlobUpdate
import com.flipcash.services.models.chat.ChatEvent
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatMutation
import com.flipcash.services.models.chat.ChatUpdate
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.repository.FakeEventStreamingRepository
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.ChatIdGenerator
import com.flipcash.shared.chat.internal.ChatStateHolder
import com.flipcash.shared.chat.internal.RealChatCoordinator
import com.flipcash.shared.chat.internal.delegates.DmChatResolverDelegate
import com.flipcash.shared.chat.internal.delegates.EventStreamDelegate
import com.flipcash.shared.chat.internal.delegates.FeedSyncDelegate
import com.flipcash.shared.chat.internal.delegates.MessagingDelegate
import com.flipcash.shared.chat.testing.TestDispatchers
import com.getcode.utils.network.NetworkConnectivityListener
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * [EventStreamingController] is a singleton, so its update queues outlive the session that filled
 * them. An update that one account's stream delivered and that account's collector had not applied
 * yet stayed queued through logout, and the next account's collector applied it into the next
 * account's database.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatSessionSwitchTest {

    private val chatId = ChatId("0badc0de")
    private lateinit var repository: FakeEventStreamingRepository
    private lateinit var eventStreamingController: EventStreamingController
    private lateinit var messageDataSource: ChatMessageDataSource
    private lateinit var coordinator: RealChatCoordinator
    private lateinit var testDispatchers: TestDispatchers

    @BeforeTest
    fun setUp() {
        val userManager = mockk<UserManager>(relaxed = true)
        every { userManager.accountId } returns listOf<Byte>(1, 2, 3)
        // The controller reads the stream's owner from the signed-in account.
        every { userManager.accountCluster } returns mockk(relaxed = true)

        repository = FakeEventStreamingRepository()
        eventStreamingController = EventStreamingController(repository, userManager)

        val chatController = mockk<ChatController>(relaxed = true)
        coEvery { chatController.getDmChatFeed(any(), any(), any()) } returns
            Result.failure(RuntimeException("not needed"))

        val metadataDataSource = mockk<ChatMetadataDataSource>(relaxed = true)
        messageDataSource = mockk(relaxed = true)
        val memberDataSource = mockk<ChatMemberDataSource>(relaxed = true)
        val messagingController = mockk<ChatMessagingController>(relaxed = true)
        val stateHolder = ChatStateHolder()
        testDispatchers = TestDispatchers(TestCoroutineScheduler())

        coordinator = RealChatCoordinator(
            feedDelegate = FeedSyncDelegate(
                messagingController = mockk(relaxed = true),
                chatController = chatController,
                metadataDataSource = metadataDataSource,
                messageDataSource = messageDataSource,
                memberDataSource = memberDataSource,
                stateHolder = stateHolder,
                userManager = userManager,
            ),
            eventStreamDelegate = EventStreamDelegate(
                eventStreamingController = eventStreamingController,
                messagingController = messagingController,
                metadataDataSource = metadataDataSource,
                messageDataSource = messageDataSource,
                memberDataSource = memberDataSource,
                tokenCoordinator = mockk<TokenCoordinator>(relaxed = true),
                userManager = userManager,
                stateHolder = stateHolder,
                analytics = mockk(relaxed = true),
                exchange = mockk(relaxed = true),
            ),
            dmChatResolverDelegate = DmChatResolverDelegate(
                chatIdGenerator = ChatIdGenerator(),
                userManager = userManager,
                contactDataSource = mockk<ContactDataSource>(relaxed = true),
                memberDataSource = memberDataSource,
            ),
            messagingDelegate = MessagingDelegate(
                chatController = chatController,
                messagingController = messagingController,
                metadataDataSource = metadataDataSource,
                messageDataSource = messageDataSource,
                memberDataSource = memberDataSource,
                notifications = mockk(relaxed = true),
                userManager = userManager,
                stateHolder = stateHolder,
                analytics = mockk(relaxed = true),
                senderResolver = mockk(relaxed = true),
            ),
            stateHolder = stateHolder,
            draftStore = mockk<ChatDraftStore>(relaxed = true),
            userManager = userManager,
            networkObserver = mockk<NetworkConnectivityListener>(relaxed = true),
            dispatchers = testDispatchers,
            groupFeedDelegate = mockk(relaxed = true),
            reactionsDelegate = mockk(relaxed = true),
        )
    }

    // Steps with runCurrent rather than advanceUntilIdle, and tears down before asserting: the
    // heartbeat each login starts is an unbounded timed loop.
    @Test
    fun `updates the last session never applied are not applied by the next`() =
        runTest(testDispatchers.dispatcher) {
            coordinator.onUserLoggedIn(mockk(relaxed = true))
            // The first account's stream delivers before its collector has run.
            val firstStream = repository.opened.single()
            firstStream.onEvent(messageUpdate())
            firstStream.onBlobUpdate(BlobUpdate(blobs = emptyList()))

            coordinator.teardown()
            coordinator.onUserLoggedIn(mockk(relaxed = true))
            runCurrent()
            coordinator.teardown()

            // The second login opened its own stream, and its collector ran.
            assertEquals(2, repository.opened.size)
            coVerify(exactly = 0) { messageDataSource.upsert(chatId, any()) }
            assertNull(withTimeoutOrNull(1.seconds) { eventStreamingController.blobUpdates.first() })
        }

    /**
     * The same for the failure signal. Teardown cancels the session before it closes the stream,
     * so a stream attempt still waiting on its first send can end before close() runs: the
     * reconnect loop reports the cancellation, and the controller drops that stream and queues a
     * failure for it. The queue outlives the session, and the next session's supervisor would take
     * that failure for its own stream going down and reopen it.
     */
    @Test
    fun `a failure from the last session's stream does not reopen the next one`() =
        runTest(testDispatchers.dispatcher) {
            // The real reconnect loop, run inline, so it reports inside teardown's cancel.
            repository.attemptDispatcher = UnconfinedTestDispatcher(testScheduler)
            coordinator.onUserLoggedIn(mockk(relaxed = true))
            val firstStream = repository.opened.single()

            coordinator.teardown()

            assertIs<CancellationException>(repository.errors.single())
            assertFalse(eventStreamingController.isConnected)
            assertFalse(firstStream.job.isActive)

            coordinator.onUserLoggedIn(mockk(relaxed = true))
            // Short of the heartbeat's tick, so only a failure signal could wake it.
            advanceTimeBy(5.seconds)
            runCurrent()
            coordinator.teardown()

            // The next login's stream, and no reopen of it.
            assertEquals(2, repository.opened.size)
        }

    private fun messageUpdate(): ChatUpdate {
        val message = ChatMessage(
            messageId = 1,
            senderId = listOf(9),
            content = listOf(MessageContent.Text("for the first account")),
            timestamp = Instant.fromEpochSeconds(1000),
            unreadSeq = 0,
        )
        return ChatUpdate(
            chatId = chatId,
            events = listOf(
                ChatEvent(
                    sequence = 1,
                    count = 1,
                    ts = message.timestamp,
                    mutations = listOf(ChatMutation.MessageSent(message)),
                ),
            ),
        )
    }
}
