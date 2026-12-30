package com.flipcash.shared.chat

import androidx.lifecycle.LifecycleOwner
import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.app.persistence.sources.ContactDataSource
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.controllers.EventStreamingController
import com.flipcash.services.models.GetDeltaError
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.ChatEvent
import com.flipcash.services.models.chat.ChatFeedPage
import com.flipcash.services.models.chat.ChatFolder
import com.flipcash.services.models.chat.ChatMutation
import com.flipcash.services.models.chat.ChatUpdate
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.repository.DeltaUpdate
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.ChatIdGenerator
import com.flipcash.shared.chat.internal.ChatStateHolder
import com.flipcash.shared.chat.internal.RealChatCoordinator
import com.flipcash.shared.chat.internal.delegates.DmChatResolverDelegate
import com.flipcash.shared.chat.internal.delegates.EventStreamDelegate
import com.flipcash.shared.chat.internal.delegates.FeedSyncDelegate
import com.flipcash.shared.chat.internal.delegates.GroupFeedDelegate
import com.flipcash.shared.chat.internal.delegates.MessagingDelegate
import com.flipcash.shared.chat.internal.delegates.ReactionsDelegate
import com.flipcash.shared.chat.testing.TestDispatchers
import com.getcode.utils.network.ConnectionType
import com.getcode.utils.network.NetworkConnectivityListener
import com.getcode.utils.network.NetworkState
import com.getcode.utils.network.SignalStrength
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Opening a stored chat makes a message call only when the stored transcript is behind (the
 * rules in [planChatSync]): none when the held feed head is at the cursor, GetDelta from the
 * cursor when the head is ahead or unknown, and the newest page only for a chat never loaded.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatOpenSyncTest {

    private val chat = ChatId("aabbccdd")
    private val testDispatchers = TestDispatchers(TestCoroutineScheduler())

    private var cursor = 0L
    private var streamActive = true
    private val deltaFrom = mutableListOf<Long>()
    private var newestPages = 0

    /** When set, the first GetDelta holds its response until this completes. */
    private var holdDelta: CompletableDeferred<Unit>? = null

    /** When set, GetDelta answers with this failure instead of reaching the head. */
    private var deltaFailure: Throwable? = null

    /**
     * When set, the group feed read waits for this and then lists the chat at sequence 9.
     * Otherwise it lists nothing.
     */
    private var groupFeedGate: CompletableDeferred<Unit>? = null
    private val groupFeedDelegate = mockk<GroupFeedDelegate>(relaxed = true) {
        every { events } returns emptyFlow()
        coEvery { fetchGroupFeed(any()) } coAnswers {
            groupFeedGate?.let { gate ->
                gate.await()
                listOf(
                    ChatMetadata(
                        chatId = chat,
                        type = ChatType.GROUP,
                        members = emptyList(),
                        lastMessage = null,
                        lastActivity = Instant.fromEpochSeconds(1000),
                        latestEventSequence = 9,
                    ),
                )
            }
        }
    }

    /**
     * When set, the inbox contact DM feed waits for [dmFeedGate] and then lists the chat at this
     * sequence. Otherwise the DM feed read fails.
     */
    private var dmFeedHead: Long? = null
    private var dmFeedGate: CompletableDeferred<Unit>? = null

    private val stateHolder = ChatStateHolder()
    private val metadataDataSource = mockk<ChatMetadataDataSource>(relaxed = true)
    private val messagingController = mockk<ChatMessagingController>(relaxed = true)
    private val eventStreamingController = mockk<EventStreamingController>(relaxed = true)
    private val messageDataSource = mockk<ChatMessageDataSource>(relaxed = true)
    private val reactionsDelegate = mockk<ReactionsDelegate>(relaxed = true)
    private val updates = Channel<ChatUpdate>(Channel.UNLIMITED)
    private val resumes = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    private val networkState = MutableStateFlow(NetworkState.Default)
    private val unarchived = MutableSharedFlow<ChatId>(extraBufferCapacity = 4)
    private lateinit var eventStreamDelegate: EventStreamDelegate
    private lateinit var coordinator: RealChatCoordinator

    private fun message(id: Long, eventSequence: Long) = ChatMessage(
        messageId = id,
        senderId = listOf<Byte>(4, 5, 6),
        content = listOf(MessageContent.Text("msg-$id")),
        timestamp = Instant.fromEpochSeconds(1000 + id),
        unreadSeq = 0,
        eventSequence = eventSequence,
    )

    @BeforeTest
    fun setUp() {
        coEvery { metadataDataSource.getLatestEventSequence(chat, any()) } answers { cursor }
        coEvery { metadataDataSource.applyCatchUp(chat, any(), any(), any()) } answers {
            cursor = maxOf(cursor, secondArg<Long>())
        }
        coEvery { messagingController.getMessages(chat, any()) } answers {
            newestPages++
            Result.success(listOf(message(id = 1, eventSequence = 7)))
        }
        every { messagingController.getDelta(chat, any(), any()) } answers {
            val from = secondArg<Long>()
            deltaFrom += from
            val hold = holdDelta.takeIf { deltaFrom.size == 1 }
            flow {
                hold?.await()
                val failure = deltaFailure
                if (failure != null) {
                    emit(Result.failure(failure))
                } else {
                    val head = from + 3
                    emit(Result.success(DeltaUpdate(messages = emptyList(), latestSequence = head, checkpointSequence = head)))
                }
            }
        }
        every { eventStreamingController.isStreamActive } answers { streamActive }
        every { eventStreamingController.streamFailures } returns emptyFlow()
        every { eventStreamingController.streamResumes } returns resumes
        every { eventStreamingController.chatUpdates } returns updates.receiveAsFlow()

        val userManager = mockk<UserManager>(relaxed = true)
        every { userManager.accountId } returns listOf<Byte>(1, 2, 3)
        val memberDataSource = mockk<ChatMemberDataSource>(relaxed = true)
        // The list's first read from disk, which sign-in waits on before its sync. Answered at
        // once, as a device's is, so the sync starts in the order it does there.
        every { metadataDataSource.observeAll() } returns flowOf(emptyList())
        every { memberDataSource.observeAll() } returns flowOf(emptyMap())
        val chatController = mockk<ChatController>(relaxed = true)
        coEvery { chatController.getDmChatFeed(any(), any(), any()) } coAnswers {
            val head = dmFeedHead
            if (head == null || firstArg<ChatType>() != ChatType.CONTACT_DM || thirdArg<ChatFolder>() != ChatFolder.INBOX) {
                Result.failure(RuntimeException("not needed"))
            } else {
                dmFeedGate?.await()
                val listed = ChatMetadata(
                    chatId = chat,
                    type = ChatType.CONTACT_DM,
                    members = emptyList(),
                    lastMessage = null,
                    lastActivity = Instant.fromEpochSeconds(1000),
                    latestEventSequence = head,
                )
                Result.success(ChatFeedPage(chats = listOf(listed), pagingToken = null, hasMore = false))
            }
        }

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
        ).apply { pinAccount = pinWithoutDatabase }
        val networkObserver = mockk<NetworkConnectivityListener>(relaxed = true)
        every { networkObserver.state } returns networkState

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
            eventStreamDelegate = eventStreamDelegate,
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
            groupFeedDelegate = groupFeedDelegate,
            reactionsDelegate = reactionsDelegate,
            stateHolder = stateHolder,
            draftStore = mockk(relaxed = true),
            userManager = userManager,
            networkObserver = networkObserver,
            dispatchers = testDispatchers,
            archiveStore = mockk<ChatArchiveStore>(relaxed = true) {
                every { unarchivedGroups() } returns unarchived
            },
        )
    }

    /** A stream update carrying one event at [sequence] for the chat. */
    private fun streamEvent(sequence: Long) = ChatUpdate(
        chatId = chat,
        pointerUpdates = emptyList(),
        typingNotifications = emptyList(),
        metadataUpdates = emptyList(),
        events = listOf(
            ChatEvent(
                sequence = sequence,
                count = 1,
                ts = Instant.fromEpochSeconds(2000),
                mutations = listOf(ChatMutation.MessageSent(message(id = sequence, eventSequence = sequence))),
            ),
        ),
    )

    private fun holdHead(sequence: Long) {
        stateHolder.heads.record(chat, sequence, stateHolder.heads.currentGeneration)
    }

    private suspend fun open(): ChatSyncPlan {
        var planned: ChatSyncPlan? = null
        coordinator.syncChat(chat, ChatSyncTrigger.Open) { planned = it }
        return checkNotNull(planned) { "the plan is published" }
    }

    @Test
    fun `opening a chat whose held head is at its cursor makes no message call`() =
        runTest(testDispatchers.dispatcher) {
            cursor = 9
            holdHead(9)

            val plan = open()

            assertEquals(ChatSyncPlan(ChatMessageCall.None, refreshReactions = true), plan)
            assertEquals(emptyList(), deltaFrom)
            assertEquals(0, newestPages)
        }

    @Test
    fun `opening a chat behind its held head makes one GetDelta from the cursor`() =
        runTest(testDispatchers.dispatcher) {
            cursor = 9
            holdHead(12)

            val plan = open()

            assertEquals(ChatSyncPlan(ChatMessageCall.Delta(after = 9), refreshReactions = true), plan)
            assertEquals(listOf(9L), deltaFrom)
            assertEquals(0, newestPages)
        }

    @Test
    fun `opening a chat with no held head makes one GetDelta from the cursor`() =
        runTest(testDispatchers.dispatcher) {
            cursor = 9

            open()

            assertEquals(listOf(9L), deltaFrom)
            assertEquals(0, newestPages)
        }

    @Test
    fun `a head held while the stream is down is not trusted`() =
        runTest(testDispatchers.dispatcher) {
            cursor = 9
            holdHead(9)
            streamActive = false

            open()

            assertEquals(listOf(9L), deltaFrom)
        }

    @Test
    fun `an archived chat's held head is not trusted`() =
        runTest(testDispatchers.dispatcher) {
            cursor = 9
            holdHead(9)
            stateHolder.update { it.copy(archived = setOf(chat)) }

            open()

            assertEquals(listOf(9L), deltaFrom)
        }

    @Test
    fun `opening a chat never loaded fetches the newest page and asks for no reactions`() =
        runTest(testDispatchers.dispatcher) {
            cursor = 0

            val plan = open()

            assertEquals(ChatSyncPlan(ChatMessageCall.NewestPage, refreshReactions = false), plan)
            assertEquals(1, newestPages)
            assertEquals(emptyList(), deltaFrom)
        }

    @Test
    fun `the plan is published before the message call answers`() =
        runTest(testDispatchers.dispatcher) {
            cursor = 9
            holdDelta = CompletableDeferred()
            var planned: ChatSyncPlan? = null

            val sync = launch { coordinator.syncChat(chat, ChatSyncTrigger.Open) { planned = it } }
            runCurrent()

            assertEquals(ChatMessageCall.Delta(after = 9), planned?.call)
            holdDelta?.complete(Unit)
            sync.join()
        }

    @Test
    fun `loading a chat with a stored cursor never fetches the newest page`() =
        runTest(testDispatchers.dispatcher) {
            cursor = 9

            coordinator.loadMessages(chat)

            assertEquals(listOf(9L), deltaFrom)
            assertEquals(0, newestPages)
        }

    @Test
    fun `loading a chat never loaded fetches the newest page`() =
        runTest(testDispatchers.dispatcher) {
            cursor = 0

            coordinator.loadMessages(chat)

            assertEquals(1, newestPages)
            assertEquals(emptyList(), deltaFrom)
        }

    @Test
    fun `a delta that reaches the head holds it for the next open`() =
        runTest(testDispatchers.dispatcher) {
            cursor = 9

            coordinator.loadMessages(chat)
            open()

            assertEquals(12L, stateHolder.heads[chat])
            assertEquals(listOf(9L), deltaFrom, "the second open trusts the head the delta reached")
        }

    @Test
    fun `an open joins a GetDelta already in flight for the chat`() =
        runTest(testDispatchers.dispatcher) {
            eventStreamDelegate.initialize(backgroundScope)
            cursor = 9
            holdDelta = CompletableDeferred()

            val catchUp = launch { eventStreamDelegate.performDeltaSync(chat) }
            runCurrent()
            val opening = launch { open() }
            runCurrent()
            holdDelta?.complete(Unit)
            catchUp.join()
            opening.join()

            assertEquals(listOf(9L), deltaFrom, "one GetDelta, shared")
        }

    /**
     * The other order: the open's GetDelta is in flight when the feed lands with the chat's head.
     * The feed's catch-up wants that head, and the delta in flight reaches it.
     */
    @Test
    fun `a feed catch-up that lands during an open's GetDelta waits for it`() =
        runTest(testDispatchers.dispatcher) {
            cursor = 9
            holdDelta = CompletableDeferred()
            dmFeedHead = 12
            dmFeedGate = CompletableDeferred()
            signedIn {
                val opening = launch { open() }
                runCurrent()
                dmFeedGate?.complete(Unit)
                runCurrent()
                holdDelta?.complete(Unit)
                opening.join()
                runCurrent()

                assertEquals(listOf(9L), deltaFrom, "the open's GetDelta reached the feed's head")
                assertEquals(12L, stateHolder.heads[chat])
            }
        }

    @Test
    fun `a feed catch-up past where an open's GetDelta ends asks again from there`() =
        runTest(testDispatchers.dispatcher) {
            cursor = 9
            holdDelta = CompletableDeferred()
            dmFeedHead = 15
            dmFeedGate = CompletableDeferred()
            signedIn {
                val opening = launch { open() }
                runCurrent()
                dmFeedGate?.complete(Unit)
                runCurrent()
                holdDelta?.complete(Unit)
                opening.join()
                runCurrent()

                assertEquals(listOf(9L, 12L), deltaFrom, "the open's GetDelta stopped at 12, short of 15")
            }
        }

    @Test
    fun `a reset the delta reports still loads the newest page`() =
        runTest(testDispatchers.dispatcher) {
            cursor = 9
            deltaFailure = GetDeltaError.ResetRequired()

            coordinator.loadMessages(chat)
            advanceUntilIdle()

            assertEquals(listOf(9L), deltaFrom)
            assertEquals(1, newestPages)
        }

    @Test
    fun `an open that needs no call, a delta at the head and a newest page each report the transcript caught up`() =
        runTest(testDispatchers.dispatcher) {
            val caughtUp = async { coordinator.transcriptCatchUps().first { it == chat } }
            runCurrent()
            cursor = 9
            holdHead(9)
            open()
            assertEquals(chat, caughtUp.await())

            val afterDelta = async { coordinator.transcriptCatchUps().first { it == chat } }
            runCurrent()
            holdHead(20)
            open()
            assertEquals(chat, afterDelta.await())

            cursor = 0
            val afterPage = async { coordinator.transcriptCatchUps().first { it == chat } }
            runCurrent()
            open()
            assertEquals(chat, afterPage.await())
        }

    @Test
    fun `a feed read started before the heads were cleared records nothing`() {
        val generation = stateHolder.heads.currentGeneration
        stateHolder.heads.clear()

        stateHolder.heads.record(chat, 9, generation)

        assertNull(stateHolder.heads[chat])
    }

    @Test
    fun `a reset forgets every held head`() {
        holdHead(9)

        stateHolder.reset()

        assertNull(stateHolder.heads[chat])
    }

    @Test
    fun `going to the background forgets every held head`() =
        runTest(testDispatchers.dispatcher) {
            holdHead(9)

            coordinator.onStop(mockk<LifecycleOwner>(relaxed = true))

            assertNull(stateHolder.heads[chat])
        }

    /** The stream drops in the background, so the newest window's ask on return reads again. */
    @Test
    fun `going to the background forgets which reactions were read`() =
        runTest(testDispatchers.dispatcher) {
            coordinator.onStop(mockk<LifecycleOwner>(relaxed = true))

            coVerify(exactly = 1) { reactionsDelegate.forgetCarried(null) }
        }

    @Test
    fun `a stream event raises the chat's held head`() =
        runTest(testDispatchers.dispatcher) {
            eventStreamDelegate.initialize(backgroundScope)
            eventStreamDelegate.open()
            cursor = 9
            holdHead(9)

            updates.send(streamEvent(12))
            runCurrent()

            assertEquals(12L, stateHolder.heads[chat])
        }

    @Test
    fun `a stream event holds no head where none was held`() =
        runTest(testDispatchers.dispatcher) {
            eventStreamDelegate.initialize(backgroundScope)
            eventStreamDelegate.open()
            cursor = 9

            // Heard after a clear, an event says nothing about what the stream missed before it.
            updates.send(streamEvent(8))
            runCurrent()

            assertNull(stateHolder.heads[chat])
            open()
            assertEquals(listOf(9L), deltaFrom)
        }

    @Test
    fun `coming back to the foreground catches the chat on screen up by GetDelta`() =
        runTest(testDispatchers.dispatcher) {
            signedIn {
                coordinator.setActiveChatId(chat)
                cursor = 9
                holdHead(9)
                val offScreen = ChatId("11223344")
                stateHolder.heads.record(offScreen, 5, stateHolder.heads.currentGeneration)
                deltaFrom.clear()

                coordinator.onStart(mockk(relaxed = true))
                runCurrent()

                assertEquals(listOf(9L), deltaFrom)
                assertEquals(0, newestPages)
                assertNull(stateHolder.heads[offScreen], "a resync forgets every held head")
            }
        }

    @Test
    fun `a foreground during the launch sync keeps the heads it reads`() =
        runTest(testDispatchers.dispatcher) {
            cursor = 9
            groupFeedGate = CompletableDeferred()
            signedIn {
                // The launch sync is still waiting on the group feed. No stop came before this
                // start, so there is no gap for the sync to have missed.
                coordinator.onStart(mockk(relaxed = true))
                runCurrent()
                groupFeedGate?.complete(Unit)
                runCurrent()

                coVerify(exactly = 1) { groupFeedDelegate.fetchGroupFeed(any()) }
                assertEquals(9L, stateHolder.heads[chat])
                assertEquals(ChatMessageCall.None, open().call)
                assertEquals(emptyList(), deltaFrom)
                assertEquals(0, newestPages)
            }
        }

    @Test
    fun `a stream that comes back catches the chat on screen up and refreshes its newest reactions`() =
        runTest(testDispatchers.dispatcher) {
            coEvery { messageDataSource.getNewestMessageIds(chat, any()) } returns listOf(7L, 8L)
            signedIn {
                coordinator.setActiveChatId(chat)
                cursor = 9
                holdHead(9)
                deltaFrom.clear()

                resumes.emit(Unit)
                runCurrent()
                assertNull(stateHolder.heads[chat], "forgotten as soon as the stream is back")
                advanceTimeBy(2.seconds)
                runCurrent()

                assertEquals(listOf(9L), deltaFrom)
                assertEquals(0, newestPages)
                coVerify(exactly = 1) { reactionsDelegate.refreshReactions(chat, listOf(7L, 8L)) }
            }
        }

    @Test
    fun `signing in on a connected network does not catch the chat on screen up again`() =
        runTest(testDispatchers.dispatcher) {
            coEvery { messageDataSource.getNewestMessageIds(chat, any()) } returns listOf(7L, 8L)
            // The group feed answers at once with the head the chat is already caught up to.
            groupFeedGate = CompletableDeferred(Unit)
            networkState.value = NetworkState(true, SignalStrength.Good, ConnectionType.Wifi)
            cursor = 9
            // A cold launch from a notification reaches the foreground, and puts the chat on
            // screen, before sign-in.
            coordinator.onStart(mockk(relaxed = true))
            coordinator.setActiveChatId(chat)
            runCurrent()
            signedIn {
                // The network was up before sign-in, so nothing reconnected.
                advanceTimeBy(2.seconds)
                runCurrent()

                assertEquals(emptyList(), deltaFrom)
                assertEquals(9L, stateHolder.heads[chat])
                coVerify(exactly = 0) { reactionsDelegate.refreshReactions(chat, any()) }
                // The feed is still read again once the stream is open: sign-in's read ran
                // before it, and the stream's first open is not a resume.
                coVerify(exactly = 2) { groupFeedDelegate.fetchGroupFeed(any()) }
            }
        }

    @Test
    fun `a network that comes back catches the chat on screen up`() =
        runTest(testDispatchers.dispatcher) {
            coordinator.onStart(mockk(relaxed = true))
            runCurrent()
            signedIn {
                coordinator.setActiveChatId(chat)
                cursor = 9
                holdHead(9)
                deltaFrom.clear()

                networkState.value = NetworkState(true, SignalStrength.Good, ConnectionType.Wifi)
                advanceTimeBy(2.seconds)
                runCurrent()

                assertEquals(listOf(9L), deltaFrom)
            }
        }

    /** Signs in, runs [block], and tears down even when it fails, so a failure reports rather than hangs. */
    private suspend fun TestScope.signedIn(block: suspend TestScope.() -> Unit) {
        coordinator.onUserLoggedIn(mockk(relaxed = true))
        runCurrent()
        try {
            block()
        } finally {
            coordinator.teardown()
        }
    }

    @Test
    fun `a chat taken out of the archive drops its held head and catches up`() =
        runTest(testDispatchers.dispatcher) {
            eventStreamDelegate.initialize(backgroundScope)
            cursor = 9
            holdHead(9)
            holdDelta = CompletableDeferred()

            unarchived.emit(chat)
            runCurrent()
            assertNull(stateHolder.heads[chat], "an open while the catch-up runs must not trust it")
            holdDelta?.complete(Unit)
            runCurrent()

            assertEquals(listOf(9L), deltaFrom)
            assertEquals(12L, stateHolder.heads[chat], "the head the delta reached")
        }

    @Test
    fun `opening a current chat leaves its reactions to be asked again`() =
        runTest(testDispatchers.dispatcher) {
            cursor = 9
            holdHead(9)

            open()

            coVerify(exactly = 1) { reactionsDelegate.forgetCarried(chat) }
        }

    @Test
    fun `a newest page marks the reactions it carried before storing them`() =
        runTest(testDispatchers.dispatcher) {
            val order = mutableListOf<String>()
            every { reactionsDelegate.markCarried(chat, any()) } answers { order += "marked" }
            coEvery { messageDataSource.writePrepared(any(), any()) } answers { order += "stored" }

            open()

            assertEquals(listOf("marked", "stored"), order.distinct())
        }
}
