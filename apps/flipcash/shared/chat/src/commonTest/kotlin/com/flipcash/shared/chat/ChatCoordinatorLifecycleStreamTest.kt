package com.flipcash.shared.chat

import com.flipcash.shared.chat.testing.TestDispatchers
import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.app.persistence.sources.ContactDataSource
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.controllers.EventStreamingController
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatUpdate
import com.flipcash.services.models.chat.LobbyUpdate
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.ChatIdGenerator
import com.flipcash.shared.chat.internal.ChatStateHolder
import com.flipcash.shared.chat.internal.RealChatCoordinator
import com.flipcash.shared.chat.internal.delegates.DmChatResolverDelegate
import com.flipcash.shared.chat.internal.delegates.EventStreamDelegate
import com.flipcash.shared.chat.internal.delegates.FeedSyncDelegate
import com.flipcash.shared.chat.internal.delegates.MessagingDelegate
import com.flipcash.shared.chat.media.ChatMediaSending
import com.getcode.utils.network.ConnectionType
import com.getcode.utils.network.NetworkConnectivityListener
import com.getcode.utils.network.NetworkState
import com.getcode.utils.network.SignalStrength
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * The event stream is a long-lived bidirectional gRPC stream, and background delivery does not
 * depend on it — a chat that arrives while the app is away comes in over FCM
 * ([com.flipcash.app.notifications.NotificationService]). So the stream belongs to the foreground,
 * which is what [RealChatCoordinator.onStop] closing it says.
 *
 * The network-reconnect collector lives on the session scope rather than the foreground one, and
 * it reopened the stream behind that close: a Bugsnag timeline had `onStop` at 17:09:04 and the
 * stream back up at 17:09:11, feed sync and all, with the app in the background.
 *
 * The same collector also fired every few seconds in the foreground, because it de-duplicated the
 * whole [NetworkState] — signal strength and connection type included — rather than the one field
 * it acts on.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatCoordinatorLifecycleStreamTest {

    private class FakeNetworkObserver : NetworkConnectivityListener {
        val mutableState = MutableStateFlow(NetworkState.Default)
        override val state: StateFlow<NetworkState> = mutableState.asStateFlow()
        override val isConnected: Boolean get() = mutableState.value.connected
        override val type: ConnectionType get() = mutableState.value.type
    }

    /** Counts reloads: updates the stream dropped while down are only recovered by refetching. */
    private class RecordingLobbies : LobbyUpdateSink {
        var reloads = 0
        // Runs inside teardown, between its account cleanup steps.
        var onClear: () -> Unit = {}
        override fun apply(chatId: ChatId, updates: List<LobbyUpdate>) = Unit
        override fun clear() = onClear()
        override suspend fun reload() {
            reloads++
        }
    }

    private val lobbies = RecordingLobbies()
    private lateinit var stateHolder: ChatStateHolder
    private lateinit var eventStreamingController: EventStreamingController
    private var opens = 0
    private var reconciles = 0
    // While set, the send sweep at the start of a login waits on it.
    private var sweepGate: CompletableDeferred<Unit>? = null
    private lateinit var networkObserver: FakeNetworkObserver
    private lateinit var coordinator: RealChatCoordinator
    private lateinit var testDispatchers: TestDispatchers

    @BeforeTest
    fun setUp() {
        val userManager = mockk<UserManager>(relaxed = true)
        every { userManager.accountId } returns listOf<Byte>(1, 2, 3)

        eventStreamingController = mockk(relaxed = true)
        every { eventStreamingController.chatUpdates } returns
            Channel<ChatUpdate>(Channel.UNLIMITED).receiveAsFlow()
        // Never "already connected", so every reopen attempt reaches the controller and can be
        // counted. isStreamActive keeps the heartbeat a no-op supervisor for the whole test.
        every { eventStreamingController.isConnected } returns false
        opens = 0
        every { eventStreamingController.open(any()) } answers { opens++; true }
        every { eventStreamingController.isStreamActive } returns true
        every { eventStreamingController.streamFailures } returns emptyFlow()

        val chatController = mockk<ChatController>(relaxed = true)
        coEvery { chatController.getDmChatFeed(any(), any(), any()) } returns
            Result.failure(RuntimeException("not needed"))

        val metadataDataSource = mockk<ChatMetadataDataSource>(relaxed = true)
        val messageDataSource = mockk<ChatMessageDataSource>(relaxed = true)
        coEvery { messageDataSource.failInterruptedSends() } coAnswers { sweepGate?.await(); Unit }
        val memberDataSource = mockk<ChatMemberDataSource>(relaxed = true)
        val messagingController = mockk<ChatMessagingController>(relaxed = true)
        stateHolder = ChatStateHolder()

        networkObserver = FakeNetworkObserver()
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
            networkObserver = networkObserver,
            dispatchers = testDispatchers,
            groupFeedDelegate = mockk(relaxed = true),
            reactionsDelegate = mockk(relaxed = true),
            lobbyUpdates = lobbies,
            mediaSender = object : ChatMediaSending by ChatMediaSending.None {
                override suspend fun reconcilePendingMedia() {
                    reconciles++
                }
            },
        )
    }

    // Every test tears the coordinator down BEFORE it asserts, and steps with
    // runCurrent()/advanceTimeBy rather than advanceUntilIdle. The heartbeat started in
    // onStart is an unbounded timed loop: "until idle" never arrives, and an assertion that
    // threw before teardown would leave runTest's own drain spinning on virtual time rather
    // than reporting the failure.
    private fun connected(strength: SignalStrength, type: ConnectionType = ConnectionType.Wifi) {
        networkObserver.mutableState.value = NetworkState(true, strength, type)
    }

    private fun disconnected() {
        networkObserver.mutableState.value = NetworkState.Default
    }

    @Test
    fun `signal strength changes while connected do not reopen the stream`() =
        runTest(testDispatchers.dispatcher) {
            coordinator.onUserLoggedIn(mockk(relaxed = true))
            coordinator.onStart(mockk(relaxed = true))
            runCurrent()

            connected(SignalStrength.Good)
            advanceTimeBy(2.seconds)
            runCurrent()

            // What a cellular radio reports every few seconds on a connection that never dropped.
            // Spaced out rather than set back to back: the observer's state is a conflated
            // StateFlow, so wobbles applied in the same instant collapse into one before the
            // collector ever sees them, and the churn under test never happens.
            listOf(
                SignalStrength.Great to ConnectionType.Wifi,
                SignalStrength.Strong to ConnectionType.Cellular,
                SignalStrength.Poor to ConnectionType.Cellular,
                SignalStrength.Good to ConnectionType.Wifi,
            ).forEach { (strength, type) ->
                connected(strength, type)
                advanceTimeBy(3.seconds)
                runCurrent()
            }

            coordinator.teardown()

            // Login, foreground, and the one real connect.
            assertEquals(3, opens)
        }

    @Test
    fun `a reconnect in the background does not reopen the stream`() =
        runTest(testDispatchers.dispatcher) {
            coordinator.onUserLoggedIn(mockk(relaxed = true))
            coordinator.onStart(mockk(relaxed = true))
            connected(SignalStrength.Good)
            advanceTimeBy(2.seconds)
            runCurrent()

            coordinator.onStop(mockk(relaxed = true))
            runCurrent()

            disconnected()
            advanceTimeBy(2.seconds)
            connected(SignalStrength.Good)
            advanceTimeBy(10.seconds)
            runCurrent()

            coordinator.teardown()

            // Still only login, foreground, and the connect from before backgrounding.
            assertEquals(3, opens)
        }

    @Test
    fun `a reconnect in the foreground reopens the stream`() =
        runTest(testDispatchers.dispatcher) {
            coordinator.onUserLoggedIn(mockk(relaxed = true))
            coordinator.onStart(mockk(relaxed = true))
            connected(SignalStrength.Good)
            advanceTimeBy(2.seconds)
            runCurrent()

            val reloadsBefore = lobbies.reloads
            disconnected()
            advanceTimeBy(2.seconds)
            connected(SignalStrength.Good)
            advanceTimeBy(2.seconds)
            runCurrent()

            coordinator.teardown()

            assertEquals(4, opens)
            assertEquals(reloadsBefore + 1, lobbies.reloads)
        }

    /** Backgrounding and then returning still reopens — the gate is the lifecycle, not a latch. */
    @Test
    fun `returning to the foreground reopens the stream`() =
        runTest(testDispatchers.dispatcher) {
            coordinator.onUserLoggedIn(mockk(relaxed = true))
            coordinator.onStart(mockk(relaxed = true))
            connected(SignalStrength.Good)
            advanceTimeBy(2.seconds)
            runCurrent()

            coordinator.onStop(mockk(relaxed = true))
            disconnected()
            advanceTimeBy(2.seconds)
            connected(SignalStrength.Good)
            advanceTimeBy(10.seconds)
            runCurrent()

            val reloadsBefore = lobbies.reloads
            coordinator.onStart(mockk(relaxed = true))
            runCurrent()

            coordinator.teardown()

            assertEquals(4, opens)
            assertEquals(reloadsBefore + 1, lobbies.reloads)
        }

    /**
     * A login runs on a scope that outlives the session, so a logout can land while it waits on
     * the feed read. When the wait ends, the login belongs to a session that no longer exists and
     * must not open a stream for it.
     */
    @Test
    fun `a login that resumes after teardown opens no stream`() =
        runTest(testDispatchers.dispatcher) {
            val login = launch { coordinator.onUserLoggedIn(mockk(relaxed = true)) }
            runCurrent()
            // Waiting on the feed read, which never answers here.
            assertTrue(login.isActive)

            coordinator.teardown()
            advanceTimeBy(4.seconds)
            runCurrent()

            assertFalse(login.isActive)
            assertEquals(0, opens)
        }

    /**
     * The same for a login that resumes while teardown is still running. Teardown cleared the
     * account's state before it cancelled the session, so a login that resumed between the two
     * found its session current and opened a stream for it. Here the feed read answers from inside
     * the lobby clear, one of those cleanup steps, and the login resumes there.
     */
    @Test
    fun `a login that resumes during teardown opens no stream`() =
        runTest(testDispatchers.dispatcher) {
            // Unconfined, so the login resumes inside the call that answers its wait.
            val login = launch(UnconfinedTestDispatcher(testScheduler)) {
                coordinator.onUserLoggedIn(mockk(relaxed = true))
            }
            runCurrent()
            // Waiting on the feed read, which never answers on its own here.
            assertTrue(login.isActive)
            lobbies.onClear = { stateHolder.update { it.copy(feed = emptyList()) } }

            coordinator.teardown()

            assertFalse(login.isActive)
            assertEquals(0, opens)
        }

    /**
     * The same for a logout during the send sweep the login starts with. The feed-wait check above
     * would still keep the stream shut, but the login's work in between runs on whichever session
     * is current when the sweep returns, and by then that can be the next account's.
     */
    @Test
    fun `a login that resumes after teardown does no work in the next session`() =
        runTest(testDispatchers.dispatcher) {
            val sweep = CompletableDeferred<Unit>()
            sweepGate = sweep
            val stale = launch { coordinator.onUserLoggedIn(mockk(relaxed = true)) }
            runCurrent()
            // Waiting on the sweep.
            assertTrue(stale.isActive)

            coordinator.teardown()
            sweepGate = null
            val next = launch { coordinator.onUserLoggedIn(mockk(relaxed = true)) }
            advanceTimeBy(4.seconds)
            runCurrent()
            assertFalse(next.isActive)

            sweep.complete(Unit)
            runCurrent()
            coordinator.teardown()

            // The next login's own reconcile and stream, and nothing from the first.
            assertEquals(1, reconciles)
            assertEquals(1, opens)
        }
}
