package com.flipcash.app.messenger.internal

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.flipcash.app.contacts.ContactCoordinator
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.messenger.internal.request.requestCardsChatId
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.ChatHydration
import com.flipcash.shared.chat.ChatMembership
import com.flipcash.shared.chat.ChatMessageCall
import com.flipcash.shared.chat.ChatState
import com.flipcash.shared.chat.ChatSyncPlan
import com.flipcash.shared.chat.ChatSyncTrigger
import com.flipcash.shared.chat.FeaturedGroupsStore
import com.flipcash.shared.payments.TipPaymentDelegate
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.bytes
import com.getcode.opencode.model.financial.Rate
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import kotlin.time.Instant

/**
 * Which chat opens fetch a transcript. A DM opened on its derived id before either side has written
 * in it does not exist on the server, and asking for its messages comes back DENIED, so that open
 * must not ask. Every other outcome still loads as it did.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatOpenTranscriptTest {

    @get:Rule
    var instantExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true) {
        coEvery { getPinnedMessages(any()) } returns Result.failure(IllegalStateException("no pins in this test"))
        every { observeMediaSendProgress() } returns kotlinx.coroutines.flow.emptyFlow()
        // No load ever lands unless a test emits one.
        every { transcriptCatchUps() } returns MutableSharedFlow()
    }
    private val tipPaymentDelegate = mockk<TipPaymentDelegate>(relaxed = true)
    private val transactionController = mockk<TransactionController>(relaxed = true)
    private val exchange = mockk<Exchange>(relaxed = true)
    private val userManager = mockk<UserManager>(relaxed = true)

    private val chatId = ChatId(UUID.randomUUID().bytes)
    private val contactCoordinator = mockk<ContactCoordinator>(relaxed = true)
    private val openChat = ChatViewModel.Event.OnChatOpened(ChatIdentifier.ByChatId(chatId))
    private val featuredGroups = FeaturedGroupsStore(mockk(relaxed = true))

    @Before
    fun setUp() {
        BottomBarManager.clear()

        every { userManager.accountCluster } returns mockk<AccountCluster>(relaxed = true)
        every { exchange.preferredRate } returns Rate.oneToOne
        every { transactionController.limits } returns MutableStateFlow(null)
        every { tipPaymentDelegate.startChattingFee(any()) } returns flowOf(null)
        every { chatCoordinator.observeMetadata(chatId) } returns flowOf(null)
        coEvery { contactCoordinator.lookupContactByDmChatId(any()) } returns null
        coEvery { chatCoordinator.sampleChatters(any()) } returns Result.failure(Exception("offline"))
    }

    @After
    fun tearDown() {
        BottomBarManager.clear()
    }

    private fun createViewModel(
        identifier: ChatIdentifier? = null,
    ): ChatViewModel = chatViewModel(
        dispatcher = mainCoroutineRule.dispatcher,
        chatCoordinator = chatCoordinator,
        contactCoordinator = contactCoordinator,
        tipPaymentDelegate = tipPaymentDelegate,
        transactionController = transactionController,
        exchange = exchange,
        userManager = userManager,
        featuredGroups = featuredGroups,
        identifier = identifier,
    )

    private fun fetched(type: ChatType) = ChatHydration.Fetched(
        ChatMembership(
            metadata = mockk<ChatMetadata>(relaxed = true) { every { this@mockk.type } returns type },
            isMember = null,
        ),
    )

    @Test
    fun `a DM the server has no record of is not fetched`() = runTest {
        coEvery { chatCoordinator.hydrateChat(chatId) } returns ChatHydration.Absent

        createViewModel().dispatchEvent(openChat)
        advanceUntilIdle()

        coVerify(exactly = 0) { chatCoordinator.loadMessages(any()) }
        coVerify(exactly = 0) { chatCoordinator.syncChat(any(), any(), any()) }
    }

    @Test
    fun `a chat the server has no record of is marked not found`() = runTest {
        coEvery { chatCoordinator.hydrateChat(chatId) } returns ChatHydration.Absent

        val viewModel = createViewModel()
        viewModel.dispatchEvent(openChat)
        advanceUntilIdle()

        assertTrue(viewModel.stateFlow.value.chatNotFound)
    }

    @Test
    fun `a chat on the device is not marked not found`() = runTest {
        coEvery { chatCoordinator.hydrateChat(chatId) } returns ChatHydration.Stored

        val viewModel = createViewModel()
        viewModel.dispatchEvent(openChat)
        advanceUntilIdle()

        assertFalse(viewModel.stateFlow.value.chatNotFound)
    }

    @Test
    fun `a chat already on the device is fetched`() = runTest {
        coEvery { chatCoordinator.hydrateChat(chatId) } returns ChatHydration.Stored

        createViewModel().dispatchEvent(openChat)
        advanceUntilIdle()

        coVerify(exactly = 1) { chatCoordinator.syncChat(chatId, ChatSyncTrigger.Open, any()) }
        coVerify(exactly = 0) { chatCoordinator.loadMessages(any()) }
    }

    @Test
    fun `a stored chat's transcript fetch does not wait on its grants refresh`() = runTest {
        coEvery { chatCoordinator.hydrateChat(chatId) } returns ChatHydration.Stored
        coEvery { chatCoordinator.refreshViewerState(chatId) } coAnswers { awaitCancellation() }

        createViewModel().dispatchEvent(openChat)
        advanceUntilIdle()

        coVerify(exactly = 1) { chatCoordinator.refreshViewerState(chatId) }
        coVerify(exactly = 1) { chatCoordinator.syncChat(chatId, ChatSyncTrigger.Open, any()) }
        coVerify(exactly = 0) { chatCoordinator.loadMessages(any()) }
    }

    /**
     * `refreshViewerState` and `refreshCover` each make a GetChat. A stored group from the feed has
     * no cover, and its open used to make both; the grants refresh now writes the cover too.
     */
    @Test
    fun `opening a stored group without a cover reads the chat once`() = runTest {
        val group = ChatMetadata(
            chatId = chatId,
            type = ChatType.GROUP,
            members = emptyList(),
            lastMessage = null,
            lastActivity = Instant.fromEpochSeconds(1_000),
        )
        every { chatCoordinator.observeMetadata(chatId) } returns flowOf(ChatMembership(metadata = group, isMember = true))
        coEvery { chatCoordinator.hydrateChat(chatId) } returns ChatHydration.Stored

        createViewModel().dispatchEvent(openChat)
        advanceUntilIdle()

        coVerify(exactly = 1) { chatCoordinator.refreshViewerState(chatId) }
        coVerify(exactly = 0) { chatCoordinator.refreshCover(any()) }
    }

    @Test
    fun `a failed lookup still fetches, since it says nothing about the chat`() = runTest {
        coEvery { chatCoordinator.hydrateChat(chatId) } returns ChatHydration.Unavailable

        createViewModel().dispatchEvent(openChat)
        advanceUntilIdle()

        coVerify(exactly = 1) { chatCoordinator.syncChat(chatId, ChatSyncTrigger.Open, any()) }
        coVerify(exactly = 0) { chatCoordinator.loadMessages(any()) }
    }

    @Test
    fun `a fetched DM is fetched`() = runTest {
        coEvery { chatCoordinator.hydrateChat(chatId) } returns fetched(ChatType.TIP_DM)

        createViewModel().dispatchEvent(openChat)
        advanceUntilIdle()

        coVerify(exactly = 1) { chatCoordinator.syncChat(chatId, ChatSyncTrigger.Open, any()) }
        coVerify(exactly = 0) { chatCoordinator.loadMessages(any()) }
    }

    @Test
    fun `a featured group draws from the row that was tapped before GetChat answers`() = runTest {
        featuredGroups.remember(
            listOf(
                mockk<ChatMetadata>(relaxed = true) {
                    every { this@mockk.chatId } returns this@ChatOpenTranscriptTest.chatId
                    every { type } returns ChatType.GROUP
                    every { title } returns "Moony"
                },
            ),
        )
        coEvery { chatCoordinator.hydrateChat(chatId) } coAnswers { awaitCancellation() }

        val viewModel = createViewModel()
        viewModel.dispatchEvent(openChat)
        runCurrent()

        coVerify { chatCoordinator.sampleChatters(chatId) }
        val group = viewModel.stateFlow.value.subject as ChatSubject.Group
        assertEquals("Moony", group.groupTitle)
        assertNull(group.isMember)
    }

    @Test
    fun `a stored chat is not drawn from the featured row`() = runTest {
        featuredGroups.remember(
            listOf(mockk<ChatMetadata>(relaxed = true) { every { this@mockk.chatId } returns this@ChatOpenTranscriptTest.chatId }),
        )
        every { chatCoordinator.observeMetadata(chatId) } returns flowOf(mockk(relaxed = true))
        coEvery { chatCoordinator.hydrateChat(chatId) } coAnswers { awaitCancellation() }

        val viewModel = createViewModel()
        viewModel.dispatchEvent(openChat)
        runCurrent()

        assertNull(viewModel.stateFlow.value.subject as? ChatSubject.Group)
    }

    @Test
    fun `a group in the feed is drawn from its feed row as soon as it opens`() = runTest {
        val row = mockk<ChatMetadata>(relaxed = true) {
            every { this@mockk.chatId } returns this@ChatOpenTranscriptTest.chatId
            every { type } returns ChatType.GROUP
            every { title } returns "Moony"
        }
        every { chatCoordinator.state } returns MutableStateFlow(ChatState(feed = listOf(row)))
        coEvery { chatCoordinator.hydrateChat(chatId) } coAnswers { awaitCancellation() }

        val viewModel = createViewModel(ChatIdentifier.ByChatId(chatId))

        // Read before anything runs: the first frame composes from this.
        val state = viewModel.stateFlow.value
        val group = state.subject as ChatSubject.Group
        assertEquals("Moony", group.groupTitle)
        // The feed holds only chats the viewer is in, so a member's transcript is never blurred.
        assertEquals(true, group.isMember)
        assertEquals(ChatType.GROUP, state.chatType)
    }

    @Test
    fun `a chat missing from the feed is not seeded`() = runTest {
        every { chatCoordinator.state } returns MutableStateFlow(ChatState(feed = emptyList()))
        coEvery { chatCoordinator.hydrateChat(chatId) } coAnswers { awaitCancellation() }

        val viewModel = createViewModel(ChatIdentifier.ByChatId(chatId))
        runCurrent()

        assertNull(viewModel.stateFlow.value.subject)
    }

    private fun feedRow(type: ChatType) = mockk<ChatMetadata>(relaxed = true) {
        every { this@mockk.chatId } returns this@ChatOpenTranscriptTest.chatId
        every { this@mockk.type } returns type
    }

    @Test
    fun `a tip DM in the feed has its kind as soon as it opens`() = runTest {
        every { chatCoordinator.state } returns MutableStateFlow(ChatState(feed = listOf(feedRow(ChatType.TIP_DM))))
        // Nothing that could say what the chat is answers.
        coEvery { contactCoordinator.lookupContactByDmChatId(any()) } coAnswers { awaitCancellation() }
        every { chatCoordinator.observeMetadata(chatId) } returns flow { awaitCancellation() }
        coEvery { chatCoordinator.hydrateChat(chatId) } coAnswers { awaitCancellation() }

        val viewModel = createViewModel(ChatIdentifier.ByChatId(chatId))

        // Read before anything runs: the first frame composes from this.
        val state = viewModel.stateFlow.value
        assertEquals(ChatType.TIP_DM, state.chatType)
        assertEquals(chatId, state.chatId)
        // A tip DM carries DM payment requests, so it draws their cards from the first frame.
        assertEquals(chatId, requestCardsChatId(state))
    }

    @Test
    fun `a tip DM in the feed never reads as unknown while its kind resolves`() = runTest {
        every { chatCoordinator.state } returns MutableStateFlow(ChatState(feed = listOf(feedRow(ChatType.TIP_DM))))
        // The lookup reads Room, so it answers after the first frame.
        coEvery { contactCoordinator.lookupContactByDmChatId(any()) } coAnswers {
            delay(10)
            null
        }
        coEvery { chatCoordinator.hydrateChat(chatId) } returns fetched(ChatType.TIP_DM)

        val viewModel = createViewModel(ChatIdentifier.ByChatId(chatId))
        val seen = mutableListOf<Pair<ChatType, ChatId?>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.stateFlow.map { it.chatType to requestCardsChatId(it) }.distinctUntilChanged().toList(seen)
        }
        advanceUntilIdle()

        // The kind is a tip DM from the first frame, never unknown first, so its request cards
        // draw for this chat from that frame on.
        assertEquals(listOf(ChatType.TIP_DM to chatId), seen)
    }

    @Test
    fun `a contact DM in the feed draws no request cards while its kind resolves`() = runTest {
        every { chatCoordinator.state } returns MutableStateFlow(ChatState(feed = listOf(feedRow(ChatType.CONTACT_DM))))
        // Only the contact lookup can say it is a contact DM; until it answers the kind is unknown.
        coEvery { contactCoordinator.lookupContactByDmChatId(any()) } coAnswers { awaitCancellation() }
        coEvery { chatCoordinator.hydrateChat(chatId) } coAnswers { awaitCancellation() }

        val viewModel = createViewModel(ChatIdentifier.ByChatId(chatId))
        runCurrent()

        val state = viewModel.stateFlow.value
        assertEquals(ChatType.UNKNOWN, state.chatType)
        assertNull(requestCardsChatId(state))
    }

    @Test
    fun `the badge cutoff is recorded once the transcript first catches up, not on open`() = runTest {
        val loads = MutableSharedFlow<ChatId>(extraBufferCapacity = 8)
        var newestInbound: Long? = null
        every { chatCoordinator.transcriptCatchUps() } returns loads
        coEvery { chatCoordinator.hydrateChat(chatId) } returns ChatHydration.Stored
        coEvery { chatCoordinator.selfReadPointer(chatId) } returns null
        coEvery { chatCoordinator.newestInboundId(chatId) } coAnswers { newestInbound }

        val viewModel = createViewModel()
        viewModel.dispatchEvent(openChat)
        advanceUntilIdle()
        // Opened, nothing loaded yet: no cutoff, so nothing counts as an arrival.
        assertNull(viewModel.stateFlow.value.newestInboundIdAtOpen)

        // A backfill page stores history, and a load for another chat lands. Neither is the
        // newest page of this chat, so the cutoff still waits.
        newestInbound = 12
        loads.emit(ChatId(UUID.randomUUID().bytes))
        advanceUntilIdle()
        assertNull(viewModel.stateFlow.value.newestInboundIdAtOpen)

        // The newest page lands: the history it stored is behind the cutoff.
        loads.emit(chatId)
        advanceUntilIdle()
        assertEquals(12L, viewModel.stateFlow.value.newestInboundIdAtOpen)

        // Later loads do not move it.
        newestInbound = 15
        loads.emit(chatId)
        advanceUntilIdle()
        assertEquals(12L, viewModel.stateFlow.value.newestInboundIdAtOpen)
    }

    @Test
    fun `an open that needs no call records the badge cutoff from the catch-up it reports itself`() = runTest {
        // No replay, as in the coordinator: a catch-up nobody is waiting for is gone.
        val loads = MutableSharedFlow<ChatId>(extraBufferCapacity = 8)
        every { chatCoordinator.transcriptCatchUps() } returns loads
        coEvery { chatCoordinator.hydrateChat(chatId) } returns ChatHydration.Stored
        coEvery { chatCoordinator.selfReadPointer(chatId) } returns null
        coEvery { chatCoordinator.newestInboundId(chatId) } returns 12
        // A current chat: the plan makes no call and the catch-up goes out inside syncChat.
        coEvery { chatCoordinator.syncChat(chatId, ChatSyncTrigger.Open, any()) } coAnswers {
            thirdArg<(ChatSyncPlan) -> Unit>().invoke(ChatSyncPlan(ChatMessageCall.None, refreshReactions = true))
            loads.tryEmit(chatId)
        }

        val viewModel = createViewModel()
        viewModel.dispatchEvent(openChat)
        advanceUntilIdle()

        assertEquals(12L, viewModel.stateFlow.value.newestInboundIdAtOpen)
    }

    private fun openPlanned(plan: ChatSyncPlan) {
        coEvery { chatCoordinator.hydrateChat(chatId) } returns ChatHydration.Stored
        coEvery { chatCoordinator.syncChat(chatId, ChatSyncTrigger.Open, any()) } coAnswers {
            thirdArg<(ChatSyncPlan) -> Unit>().invoke(plan)
        }
    }

    private val window = ChatViewModel.Event.RefreshReactionIds(listOf(3L, 2L, 1L), newestWindow = true)

    @Test
    fun `a never-loaded chat drops the opening window's reaction ask, since its newest page carries them`() = runTest {
        openPlanned(ChatSyncPlan(ChatMessageCall.NewestPage, refreshReactions = false))

        val viewModel = createViewModel()
        viewModel.dispatchEvent(openChat)
        advanceUntilIdle()
        viewModel.dispatchEvent(window)
        advanceUntilIdle()

        coVerify(exactly = 0) { chatCoordinator.refreshReactions(any(), any()) }
    }

    @Test
    fun `only the first window ask is dropped, so a resume still refreshes`() = runTest {
        openPlanned(ChatSyncPlan(ChatMessageCall.NewestPage, refreshReactions = false))

        val viewModel = createViewModel()
        viewModel.dispatchEvent(openChat)
        advanceUntilIdle()
        viewModel.dispatchEvent(window)
        viewModel.dispatchEvent(window)
        advanceUntilIdle()

        coVerify(exactly = 1) { chatCoordinator.refreshReactions(chatId, listOf(3L, 2L, 1L)) }
    }

    @Test
    fun `a page served from Room is still refreshed on a never-loaded open`() = runTest {
        openPlanned(ChatSyncPlan(ChatMessageCall.NewestPage, refreshReactions = false))

        val viewModel = createViewModel()
        viewModel.dispatchEvent(openChat)
        advanceUntilIdle()
        viewModel.dispatchEvent(ChatViewModel.Event.RefreshReactionIds(listOf(9L), newestWindow = false))
        advanceUntilIdle()

        coVerify(exactly = 1) { chatCoordinator.refreshReactions(chatId, listOf(9L)) }
    }

    @Test
    fun `a current chat's open keeps the window's reaction ask`() = runTest {
        openPlanned(ChatSyncPlan(ChatMessageCall.None, refreshReactions = true))

        val viewModel = createViewModel()
        viewModel.dispatchEvent(openChat)
        advanceUntilIdle()
        viewModel.dispatchEvent(window)
        advanceUntilIdle()

        coVerify(exactly = 1) { chatCoordinator.refreshReactions(chatId, listOf(3L, 2L, 1L)) }
    }

    @Test
    fun `a window ask that lands before the plan waits for it`() = runTest {
        var publish: ((ChatSyncPlan) -> Unit)? = null
        coEvery { chatCoordinator.hydrateChat(chatId) } returns ChatHydration.Stored
        coEvery { chatCoordinator.syncChat(chatId, ChatSyncTrigger.Open, any()) } coAnswers {
            publish = thirdArg()
            awaitCancellation()
        }

        val viewModel = createViewModel()
        viewModel.dispatchEvent(openChat)
        advanceUntilIdle()
        viewModel.dispatchEvent(window)
        advanceUntilIdle()
        coVerify(exactly = 0) { chatCoordinator.refreshReactions(any(), any()) }

        publish!!.invoke(ChatSyncPlan(ChatMessageCall.Delta(after = 4), refreshReactions = true))
        advanceUntilIdle()

        coVerify(exactly = 1) { chatCoordinator.refreshReactions(chatId, listOf(3L, 2L, 1L)) }
    }

    @Test
    fun `an open the server has no record of still lets the window ask through`() = runTest {
        coEvery { chatCoordinator.hydrateChat(chatId) } returns ChatHydration.Absent

        val viewModel = createViewModel()
        viewModel.dispatchEvent(openChat)
        advanceUntilIdle()
        viewModel.dispatchEvent(window)
        advanceUntilIdle()

        coVerify(exactly = 1) { chatCoordinator.refreshReactions(chatId, listOf(3L, 2L, 1L)) }
    }

    @Test
    fun `a sync that returns without planning still lets the window ask through`() = runTest {
        // The relaxed coordinator's syncChat returns without calling onPlanned.
        coEvery { chatCoordinator.hydrateChat(chatId) } returns ChatHydration.Stored

        val viewModel = createViewModel()
        viewModel.dispatchEvent(openChat)
        advanceUntilIdle()
        viewModel.dispatchEvent(window)
        advanceUntilIdle()

        coVerify(exactly = 1) { chatCoordinator.refreshReactions(chatId, listOf(3L, 2L, 1L)) }
    }
}
