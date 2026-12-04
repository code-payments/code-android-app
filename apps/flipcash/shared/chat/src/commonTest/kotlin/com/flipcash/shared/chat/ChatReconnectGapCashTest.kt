package com.flipcash.shared.chat

import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.app.persistence.sources.ContactDataSource
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.controllers.EventStreamingController
import com.flipcash.services.models.chat.ChatEvent
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatMutation
import com.flipcash.services.models.chat.ChatUpdate
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.repository.DeltaUpdate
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
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.solana.keys.Mint
import com.getcode.utils.network.NetworkConnectivityListener
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The recipient keeps a chat open, the event stream drops, a payment is sent during the gap, and
 * the stream comes back. Starts at the drop, not at the sync handler: the failure or the resume is
 * reported through the stream's own callbacks, and the real supervisor, coordinator resync and
 * delta sync run from there.
 *
 * The fake server models the gap as the contract describes it: `GetDelta` serves the events past
 * the cursor, and a reopened stream replays nothing (`StreamEventsRequest.Params` carries no
 * resume cursor, and `EventStreamingController.streamResumes` says the server replays nothing).
 * Whether the real server ever replays on resubscribe is unproven; these tests say what the client
 * does for each answer.
 *
 * These assert the CURRENT behaviour: the gap payment arrives by catch-up and raises no bill.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatReconnectGapCashTest {

    private val selfId = listOf<Byte>(1, 2, 3)
    private val senderId = listOf<Byte>(4, 5, 6)
    private val chatId = ChatId("0badc0de")
    private val mint = Mint("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAaaaaaaaaaaa")

    // What the recipient had applied before the drop: the cursor at event 5, the analytics
    // watermark at message 10, both written by the live stream.
    private var cursor = 5L
    private var countedThrough = 10L

    private val arrivals = mutableListOf<LiveCashArrival>()
    private val upserts = mutableListOf<List<ChatMessage>>()
    private val deltaCalls = mutableListOf<Long>()

    // The fake server's log only holds the payment once a test accepts it, at the gap.
    private var paymentAccepted = false

    private val gapPayment = ChatMessage(
        messageId = 11L,
        senderId = senderId,
        content = listOf(
            MessageContent.Cash(
                intentId = listOf(0),
                amount = Fiat(fiat = 5.0, currencyCode = CurrencyCode.USD),
                mint = mint,
            ),
        ),
        timestamp = Instant.fromEpochSeconds(1000),
        unreadSeq = 0,
        eventSequence = 6L,
    )

    private lateinit var repository: FakeEventStreamingRepository
    private lateinit var stateHolder: ChatStateHolder
    private lateinit var coordinator: RealChatCoordinator
    private lateinit var testDispatchers: TestDispatchers

    @BeforeTest
    fun setUp() {
        val userManager = mockk<UserManager>(relaxed = true)
        every { userManager.accountId } returns selfId
        every { userManager.accountCluster } returns mockk(relaxed = true)

        repository = FakeEventStreamingRepository()
        val eventStreamingController = EventStreamingController(repository, userManager)

        val chatController = mockk<ChatController>(relaxed = true)
        coEvery { chatController.getDmChatFeed(any(), any(), any()) } returns
            Result.failure(RuntimeException("not needed"))

        val metadataDataSource = mockk<ChatMetadataDataSource>(relaxed = true)
        coEvery { metadataDataSource.getLatestEventSequence(chatId) } answers { cursor }
        coEvery { metadataDataSource.getAnalyticsCountedThrough(chatId) } answers { countedThrough }
        coEvery { metadataDataSource.advanceAnalyticsCountedThrough(chatId, any()) } answers {
            countedThrough = maxOf(countedThrough, secondArg())
        }
        coEvery { metadataDataSource.updateLatestEventSequence(chatId, any()) } answers {
            cursor = maxOf(cursor, secondArg())
        }
        coEvery { metadataDataSource.applyCatchUp(chatId, any(), any()) } answers {
            cursor = maxOf(cursor, secondArg())
        }
        coEvery { metadataDataSource.exists(chatId) } returns true

        val messageDataSource = mockk<ChatMessageDataSource>(relaxed = true)
        coEvery { messageDataSource.upsert(chatId, any()) } answers { upserts += secondArg<List<ChatMessage>>() }

        val memberDataSource = mockk<ChatMemberDataSource>(relaxed = true)

        // The fake server: GetDelta serves what the client has not applied, and the log holds the
        // payment sent during the gap.
        val messagingController = mockk<ChatMessagingController>(relaxed = true)
        every { messagingController.getDelta(chatId, any(), any()) } answers {
            val after = secondArg<Long>()
            deltaCalls += after
            val missed = if (paymentAccepted && after < gapPayment.eventSequence) listOf(gapPayment) else emptyList()
            flowOf(
                Result.success(
                    DeltaUpdate(
                        messages = missed,
                        latestSequence = gapPayment.eventSequence,
                        checkpointSequence = gapPayment.eventSequence,
                    ),
                ),
            )
        }

        stateHolder = ChatStateHolder()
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
                liveCash = { arrivals += it },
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

    // The stream is up, the app is in the foreground and the chat is open. The sweep and feed
    // reads of login are past their wait, and the heartbeat is running.
    private suspend fun TestScope.chatOpenAndLive() {
        coordinator.onUserLoggedIn(mockk(relaxed = true))
        coordinator.onStart(mockk(relaxed = true))
        stateHolder.update { it.copy(activeChat = chatId) }
        advanceTimeBy(5.seconds)
        runCurrent()
        repository.opened.last().onStreamActivated()
        runCurrent()
    }

    @Test
    fun `a gap payment after a stream that gave up arrives by delta sync and raises no bill`() =
        runTest(testDispatchers.dispatcher) {
            chatOpenAndLive()
            val opensBeforeDrop = repository.opened.size
            val deltaCallsBeforeDrop = deltaCalls.size
            assertEquals(emptyList(), upserts, "nothing was written before the drop")

            // The drop: the reconnect loop gives up and reports it, with nothing retrying.
            repository.opened.last().onError(RuntimeException("UNAVAILABLE"))
            paymentAccepted = true
            // The payment is sent during the gap: the fake server logs it (event 6) and the dead
            // stream delivers nothing. The supervisor reopens, and the reopened stream replays
            // nothing, so no onEvent is ever called.
            advanceTimeBy(5.seconds)
            runCurrent()
            // The reopened stream goes live too, which fires the resume path on top of catch-up.
            repository.opened.last().onStreamActivated()
            advanceTimeBy(5.seconds)
            runCurrent()
            coordinator.teardown()

            assertEquals(opensBeforeDrop + 1, repository.opened.size, "the supervisor reopened the stream")
            assertEquals(
                5L,
                deltaCalls.drop(deltaCallsBeforeDrop).first(),
                "the reconnect, not open or resume, first fetched the gap from the applied cursor",
            )
            assertEquals(listOf(listOf(gapPayment)), upserts, "the gap payment was written by the catch-up path")
            assertEquals(emptyList(), arrivals, "no live arrival, so the receive bill is never requested")
        }

    @Test
    fun `a gap payment after a stream the reconnect loop brings back arrives by delta sync and raises no bill`() =
        runTest(testDispatchers.dispatcher) {
            chatOpenAndLive()
            val stream = repository.opened.last()
            val opensBeforeDrop = repository.opened.size
            val deltaCallsBeforeDrop = deltaCalls.size
            assertEquals(emptyList(), upserts, "nothing was written before the drop")

            // The attempt drops and the loop reconnects on the same stream: a network blip.
            stream.onStreamDropped()
            // The payment is sent during the gap; nothing reaches the client.
            paymentAccepted = true
            stream.onStreamActivated()
            advanceTimeBy(5.seconds)
            runCurrent()
            coordinator.teardown()

            assertEquals(opensBeforeDrop, repository.opened.size, "the loop resumed the same stream")
            assertEquals(
                listOf(5L),
                deltaCalls.drop(deltaCallsBeforeDrop),
                "the resume, not open, fetched the gap from the applied cursor",
            )
            assertEquals(listOf(listOf(gapPayment)), upserts, "the gap payment was written by the catch-up path")
            assertEquals(emptyList(), arrivals, "no live arrival, so the receive bill is never requested")
        }

    /**
     * Hypothetical, to pin what catch-up leaves behind: delta sync does not advance the analytics
     * watermark, so a server that did replay the message on the reopened stream would raise the
     * bill after all. Nothing in the contract says it does; this is the other side of the answer.
     */
    @Test
    fun `a replay of the gap payment after catch-up would still offer a bill`() =
        runTest(testDispatchers.dispatcher) {
            chatOpenAndLive()
            val stream = repository.opened.last()

            stream.onStreamDropped()
            paymentAccepted = true
            stream.onStreamActivated()
            advanceTimeBy(5.seconds)
            runCurrent()
            assertEquals(emptyList(), arrivals)
            assertEquals(10L, countedThrough, "catch-up left the watermark where the stream put it")

            stream.onEvent(
                ChatUpdate(
                    chatId = chatId,
                    pointerUpdates = emptyList(),
                    typingNotifications = emptyList(),
                    metadataUpdates = emptyList(),
                    events = listOf(
                        ChatEvent(
                            sequence = 6L,
                            count = 1,
                            ts = gapPayment.timestamp,
                            mutations = listOf(ChatMutation.MessageSent(gapPayment)),
                        ),
                    ),
                ),
            )
            advanceTimeBy(1.seconds)
            runCurrent()
            coordinator.teardown()

            assertEquals(listOf(gapPayment.messageId), arrivals.map { it.messageId })
        }
}
