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
import com.flipcash.services.models.chat.ChatFeedPage
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatMutation
import com.flipcash.services.models.chat.ChatType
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
import kotlinx.coroutines.delay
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
 * The recipient is watching the chat: it is the visible chat, the app is in the foreground and the
 * stream has pinged. A payment that arrives by catch-up after a reconnect or gap fill earns one
 * bill; the same message replayed afterwards does not; the next live payment does. A payment whose
 * row a push or feed refresh stored first still bills when it is delivered live after the first
 * ping, and does not before it.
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

    // What the store holds, so upsert can say which rows it inserted and getSince can read them back.
    private val store = linkedMapOf<Long, ChatMessage>()
    private val deltaCalls = mutableListOf<Long>()

    // What the DM feed serves, and how long it takes. Empty is a feed that fails, as at login.
    private var feedChats: List<ChatMetadata> = emptyList()
    private var feedDelayMs = 0L

    // The preview rows a feed write was prepared with, landed in the store when it commits.
    private var preparedFeedRows: Map<ChatId, List<ChatMessage>> = emptyMap()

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
        coEvery { chatController.getDmChatFeed(any(), any(), any()) } coAnswers {
            if (feedChats.isEmpty()) {
                Result.failure(RuntimeException("not needed"))
            } else {
                delay(feedDelayMs)
                val served = if (firstArg<ChatType>() == ChatType.CONTACT_DM) feedChats else emptyList()
                Result.success(ChatFeedPage(chats = served, pagingToken = null, hasMore = false))
            }
        }

        val metadataDataSource = mockk<ChatMetadataDataSource>(relaxed = true)
        coEvery { metadataDataSource.getLatestEventSequence(chatId, any()) } answers { cursor }
        coEvery { metadataDataSource.getAnalyticsCountedThrough(chatId) } answers { countedThrough }
        coEvery { metadataDataSource.advanceAnalyticsCountedThrough(chatId, any()) } answers {
            countedThrough = maxOf(countedThrough, secondArg())
        }
        coEvery { metadataDataSource.updateLatestEventSequence(chatId, any()) } answers {
            cursor = maxOf(cursor, secondArg())
        }
        coEvery { metadataDataSource.applyCatchUp(chatId, any(), any(), any()) } answers {
            cursor = maxOf(cursor, secondArg())
        }
        coEvery { metadataDataSource.exists(chatId) } returns true

        val messageDataSource = mockk<ChatMessageDataSource>(relaxed = true)
        coEvery { messageDataSource.upsert(chatId, any(), any()) } answers {
            val written = secondArg<List<ChatMessage>>()
            upserts += written
            val inserted = written.map { it.messageId }.filter { it !in store }.toSet()
            written.forEach { store[it.messageId] = it }
            inserted
        }
        coEvery { messageDataSource.getSince(chatId, any()) } answers {
            val since = secondArg<Long>()
            store.values.filter { it.timestamp.toEpochMilliseconds() >= since }.sortedBy { it.messageId }
        }

        // A feed write lands each chat's last message through prepare and writePrepared.
        coEvery { messageDataSource.prepare(any()) } answers {
            preparedFeedRows = firstArg()
            mockk(relaxed = true)
        }
        coEvery { messageDataSource.writePrepared(any(), any()) } answers {
            preparedFeedRows.values.flatten().forEach { store[it.messageId] = it }
        }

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
            ).apply { pinAccount = pinWithoutDatabase },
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
            ).apply { pinAccount = pinWithoutDatabase },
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
        coordinator.setActiveChatId(chatId)
        advanceTimeBy(5.seconds)
        runCurrent()
        repository.opened.last().onStreamActivated()
        runCurrent()
    }

    /** The server's ping, which anchors the watch. Before the gap payment (1000 s). */
    private fun ping(atSeconds: Long = 900L) =
        repository.opened.last().onPing(Instant.fromEpochSeconds(atSeconds).toEpochMilliseconds())

    private fun liveEvent(message: ChatMessage, sequence: Long) = ChatUpdate(
        chatId = chatId,
        pointerUpdates = emptyList(),
        typingNotifications = emptyList(),
        metadataUpdates = emptyList(),
        events = listOf(
            ChatEvent(
                sequence = sequence,
                count = 1,
                ts = message.timestamp,
                mutations = listOf(ChatMutation.MessageSent(message)),
            ),
        ),
    )

    private fun payment(messageId: Long, sequence: Long, atSeconds: Long) =
        gapPayment.copy(messageId = messageId, eventSequence = sequence, timestamp = Instant.fromEpochSeconds(atSeconds))

    @Test
    fun `a gap payment after a stream that gave up arrives by delta sync and raises one bill`() =
        runTest(testDispatchers.dispatcher) {
            chatOpenAndLive()
            ping()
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
            assertEquals(listOf(gapPayment.messageId), arrivals.map { it.messageId }, "the catch-up raised one bill")
        }

    @Test
    fun `a gap payment after a stream the reconnect loop brings back arrives by delta sync and raises one bill`() =
        runTest(testDispatchers.dispatcher) {
            chatOpenAndLive()
            ping()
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
            assertEquals(listOf(gapPayment.messageId), arrivals.map { it.messageId }, "the catch-up raised one bill")
        }

    /**
     * A server that replayed the message on the reopened stream must not bill it twice: the catch-up
     * decided it, and what was decided stays decided. The analytics watermark is not what stops it
     * and stays where the stream put it.
     */
    @Test
    fun `a replay of the gap payment after catch-up raises no second bill`() =
        runTest(testDispatchers.dispatcher) {
            chatOpenAndLive()
            ping()
            val stream = repository.opened.last()

            stream.onStreamDropped()
            paymentAccepted = true
            stream.onStreamActivated()
            advanceTimeBy(5.seconds)
            runCurrent()
            assertEquals(listOf(gapPayment.messageId), arrivals.map { it.messageId })
            assertEquals(10L, countedThrough, "catch-up left the watermark where the stream put it")

            stream.onEvent(liveEvent(gapPayment, sequence = 6L))
            advanceTimeBy(1.seconds)
            runCurrent()
            coordinator.teardown()

            assertEquals(listOf(gapPayment.messageId), arrivals.map { it.messageId }, "still one bill")
        }

    @Test
    fun `the live payment after a catch-up bill raises its own bill`() =
        runTest(testDispatchers.dispatcher) {
            chatOpenAndLive()
            ping()
            val stream = repository.opened.last()

            stream.onStreamDropped()
            paymentAccepted = true
            stream.onStreamActivated()
            advanceTimeBy(5.seconds)
            runCurrent()

            stream.onEvent(liveEvent(payment(messageId = 12L, sequence = 7L, atSeconds = 1100L), sequence = 7L))
            advanceTimeBy(1.seconds)
            runCurrent()
            coordinator.teardown()

            assertEquals(listOf(11L, 12L), arrivals.map { it.messageId })
        }

    @Test
    fun `a catch-up before the watch has an anchor raises no bill`() =
        runTest(testDispatchers.dispatcher) {
            chatOpenAndLive()
            val stream = repository.opened.last()

            stream.onStreamDropped()
            paymentAccepted = true
            stream.onStreamActivated()
            advanceTimeBy(5.seconds)
            runCurrent()
            coordinator.teardown()

            assertEquals(emptyList(), arrivals, "no ping yet, so the first payment is the accepted gap")
        }

    // A push, a feed refresh or a metadata write stored the row before the stream delivered it.
    @Test
    fun `a payment stored by a push first still bills when it is delivered live after the first ping`() =
        runTest(testDispatchers.dispatcher) {
            chatOpenAndLive()
            ping()
            val stream = repository.opened.last()
            val pushed = payment(messageId = 11L, sequence = 6L, atSeconds = 1000L)
            store[pushed.messageId] = pushed

            stream.onEvent(liveEvent(pushed, sequence = 6L))
            advanceTimeBy(1.seconds)
            runCurrent()
            coordinator.teardown()

            assertEquals(listOf(11L), arrivals.map { it.messageId })
        }

    @Test
    fun `a payment stored by a push first and delivered live before the first ping raises no bill`() =
        runTest(testDispatchers.dispatcher) {
            chatOpenAndLive()
            val stream = repository.opened.last()
            val pushed = payment(messageId = 11L, sequence = 6L, atSeconds = 1000L)
            store[pushed.messageId] = pushed

            stream.onEvent(liveEvent(pushed, sequence = 6L))
            advanceTimeBy(1.seconds)
            runCurrent()
            coordinator.teardown()

            assertEquals(emptyList(), arrivals, "the accepted gap: nothing anchored the watch yet")
        }

    @Test
    fun `a payment stored before the watch began raises no bill when it is delivered live`() =
        runTest(testDispatchers.dispatcher) {
            chatOpenAndLive()
            ping(atSeconds = 1500L)
            val stream = repository.opened.last()
            val pushed = payment(messageId = 11L, sequence = 6L, atSeconds = 1000L)
            store[pushed.messageId] = pushed

            stream.onEvent(liveEvent(pushed, sequence = 6L))
            advanceTimeBy(1.seconds)
            runCurrent()
            coordinator.teardown()

            assertEquals(emptyList(), arrivals, "it predates the anchor")
        }

    // The reconnect refreshes the feed and syncs the open chat at the same time. The delta writes
    // payment 11 first; the feed, which carries payment 12 as the chat's last message, lands after.
    // Offering recovery when the delta finishes bills 11 and leaves 12 in the transcript only.
    @Test
    fun `a payment the reconnect's feed write lands after the delta is the one that bills`() =
        runTest(testDispatchers.dispatcher) {
            chatOpenAndLive()
            ping()
            val stream = repository.opened.last()
            val newest = payment(messageId = 12L, sequence = 7L, atSeconds = 1100L)
            feedChats = listOf(
                ChatMetadata(
                    chatId = chatId,
                    type = ChatType.CONTACT_DM,
                    members = emptyList(),
                    lastMessage = newest,
                    lastActivity = newest.timestamp,
                ),
            )
            feedDelayMs = 1_000L

            stream.onStreamDropped()
            paymentAccepted = true
            stream.onStreamActivated()
            advanceTimeBy(5.seconds)
            runCurrent()
            coordinator.teardown()

            assertEquals(setOf(11L, 12L), store.keys, "the delta wrote 11 and the feed wrote 12")
            assertEquals(listOf(12L), arrivals.map { it.messageId }, "only the newest payment bills")
        }
}
