package com.flipcash.app.messenger.internal

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.paging.LoadState
import androidx.paging.LoadStates
import androidx.paging.PagingData
import androidx.paging.testing.asSnapshot
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.messenger.internal.request.requestCardsChatId
import com.flipcash.app.persistence.sources.PaymentRequestDataSource
import com.flipcash.libs.coroutines.TestDispatcherProvider
import com.flipcash.services.chat.GroupContentCrypto
import com.flipcash.services.controllers.PaymentRequestController
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.WidgetContent
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestPage
import com.flipcash.services.models.paymentrequest.PaymentRequestStatus
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import com.flipcash.services.models.paymentrequest.Share
import com.flipcash.services.models.paymentrequest.Split
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.ChatMembership
import com.flipcash.shared.chat.ChatState
import com.flipcash.shared.chat.PaymentRequests
import com.flipcash.shared.chat.RequestCardState
import com.flipcash.shared.chat.UnreadBoundary
import com.flipcash.shared.chat.models.ChatListItem
import com.flipcash.shared.chat.requestCardState
import com.getcode.opencode.model.core.bytes
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * The transcript lays out the first page it gets. A request stored on disk must be in that page,
 * with its closed row in place and its card's data held, so nothing fills in after the first frame
 * and moves the rows around it. A direct chat holds no requests, so its first page doesn't wait
 * for them. A chat opened before anything says what it is draws its request widgets as a group's.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatTranscriptRequestsTest {

    @get:Rule
    var instantExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val chatId = ChatId(UUID.randomUUID().bytes)
    private val creator = List<Byte>(16) { 1 }
    private val requestId = List<Byte>(16) { 9 }

    private val closed = PaymentRequest(
        id = requestId,
        creator = creator,
        createdAt = Instant.fromEpochSeconds(1_000),
        status = PaymentRequestStatus.Closed,
        closedAt = Instant.fromEpochSeconds(2_000),
        version = 2,
        kind = PaymentRequest.Kind.GroupSplit(
            chatId = chatId,
            split = Split(
                text = PaymentRequestText.Plain("Dinner", "Tacos"),
                currency = CurrencyCode.USD,
                endsAt = Instant.fromEpochSeconds(4_000_000_000),
                shares = listOf(Share(List(16) { 2 }, Fiat(quarks = 10_000_000, currencyCode = CurrencyCode.USD), null)),
            ),
        ),
    )

    // The request's card, sent before it closed.
    private val widget = ChatMessage(
        messageId = 1,
        senderId = creator,
        content = listOf(MessageContent.Widget(WidgetContent.PaymentRequest(requestId))),
        timestamp = Instant.fromEpochSeconds(1_000),
        unreadSeq = 0,
        eventSequence = 1,
        isFromSelf = false,
    )

    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true) {
        // Loaded to both ends, so the separator pass also runs above the newest message.
        val loaded = LoadState.NotLoading(endOfPaginationReached = true)
        every { observeMessagesPaged(chatId) } returns
            flowOf(PagingData.from(listOf(widget), LoadStates(loaded, loaded, loaded)))
        every { observeMediaSendProgress() } returns emptyFlow()
        // The transcript holds its first page until these land; a relaxed mock's flow never emits.
        coEvery { resolveUnreadBoundary(chatId) } returns UnreadBoundary.None
        every { observeOldestEncryptedMessageId(chatId) } returns flowOf(null)
        every { observePendingMutations(chatId) } returns flowOf(emptyMap())
        coEvery { sampleChatters(any()) } returns Result.failure(IllegalStateException("not sampled"))
        coEvery { getPinnedMessages(any()) } returns Result.failure(IllegalStateException("no pins"))
    }

    private val store = mockk<PaymentRequestDataSource>(relaxed = true)

    private val paymentRequests = PaymentRequests(
        controller = mockk<PaymentRequestController> {
            coEvery { getChatPaymentRequests(any(), any(), any()) } returns
                Result.success(PaymentRequestPage(emptyList(), null, false))
        },
        crypto = mockk<GroupContentCrypto>(relaxed = true),
        store = store,
        dispatchers = TestDispatcherProvider(mainCoroutineRule.dispatcher),
    )

    private fun viewModel() = chatViewModel(
        dispatcher = mainCoroutineRule.dispatcher,
        chatCoordinator = chatCoordinator,
        paymentRequests = paymentRequests,
    )

    private val group = ChatViewModel.Event.OnGroupResolved(
        ChatMembership(
            metadata = mockk<ChatMetadata>(relaxed = true) {
                every { this@mockk.chatId } returns this@ChatTranscriptRequestsTest.chatId
                every { rules } returns null
            },
            isMember = true,
        ),
    )

    @Test
    fun `a stored request draws filled in the transcript's first page`() = runTest(mainCoroutineRule.dispatcher) {
        coEvery { store.inChat(chatId, any()) } coAnswers {
            delay(100)
            listOf(closed)
        }
        val vm = viewModel()
        vm.dispatchEvent(group)
        vm.dispatchEvent(ChatViewModel.Event.ChatFound(chatId))

        val rows = flowOf(vm.messages.first()).asSnapshot()

        val notice = rows.filterIsInstance<ChatListItem.RequestNotice>().single()
        assertEquals(requestId, notice.requestId)
        assertTrue(notice.kind is ChatListItem.RequestNotice.Kind.Closed, "closed row, got ${notice.kind}")
        assertTrue(
            rows.filterIsInstance<ChatListItem.ContentBubble>().any { it.content == widget.content.single() },
            "the request's card",
        )
        // The card reads the held request; it is held by the time the page lands.
        val card = requestCardState(paymentRequests.state.value[requestId], missing = false, chatId, creator)
        assertEquals(RequestCardState.Ready(closed, "Dinner"), card)
    }

    @Test
    fun `a group opened from a notification draws its stored card on the first frame`() = runTest(mainCoroutineRule.dispatcher) {
        coEvery { store.inChat(chatId, any()) } coAnswers {
            delay(100)
            listOf(closed)
        }
        // The feed isn't read yet, and nothing that could say the chat is a group answers.
        every { chatCoordinator.state } returns MutableStateFlow(ChatState())
        every { chatCoordinator.observeMetadata(chatId) } returns flow { awaitCancellation() }
        coEvery { chatCoordinator.hydrateChat(chatId) } coAnswers { awaitCancellation() }
        every { chatCoordinator.transcriptCatchUps() } returns MutableSharedFlow()
        val vm = chatViewModel(
            dispatcher = mainCoroutineRule.dispatcher,
            chatCoordinator = chatCoordinator,
            contactCoordinator = mockk(relaxed = true) {
                coEvery { lookupContactByDmChatId(any()) } coAnswers { awaitCancellation() }
            },
            paymentRequests = paymentRequests,
            identifier = ChatIdentifier.ByChatId(chatId),
        )

        val rows = flowOf(vm.messages.first()).asSnapshot()

        // Still unknown: it draws as a group meanwhile, so the widget is a card, not unsupported.
        val state = vm.stateFlow.value
        assertEquals(ChatType.UNKNOWN, state.chatType)
        assertEquals(chatId, requestCardsChatId(state))
        val notice = rows.filterIsInstance<ChatListItem.RequestNotice>().single()
        assertTrue(notice.kind is ChatListItem.RequestNotice.Kind.Closed, "closed row, got ${notice.kind}")
        assertTrue(
            rows.filterIsInstance<ChatListItem.ContentBubble>().any { it.content == widget.content.single() },
            "the request's card",
        )
        val card = requestCardState(paymentRequests.state.value[requestId], missing = false, chatId, creator)
        assertEquals(RequestCardState.Ready(closed, "Dinner"), card)
    }

    @Test
    fun `a direct chat's transcript doesn't wait for stored requests`() = runTest(mainCoroutineRule.dispatcher) {
        coEvery { store.inChat(chatId, any()) } coAnswers { awaitCancellation() }
        val vm = viewModel()
        // Opened from the feed: the chat id is known first, its type after a local lookup.
        vm.dispatchEvent(ChatViewModel.Event.ChatFound(chatId))
        val started = currentTime
        val page = async { vm.messages.first() }
        runCurrent()
        coVerify { store.inChat(chatId, any()) }
        assertFalse(page.isCompleted)

        vm.dispatchEvent(ChatViewModel.Event.OnTipDmDetected)

        page.await()
        assertEquals(0, currentTime - started)
    }

    @Test
    fun `a contact DM in the feed doesn't wait for stored requests while its lookup runs`() = runTest(mainCoroutineRule.dispatcher) {
        coEvery { store.inChat(chatId, any()) } coAnswers { awaitCancellation() }
        val row = mockk<ChatMetadata>(relaxed = true) {
            every { this@mockk.chatId } returns this@ChatTranscriptRequestsTest.chatId
            every { type } returns ChatType.CONTACT_DM
        }
        every { chatCoordinator.state } returns MutableStateFlow(ChatState(feed = listOf(row)))
        // The lookup that says which kind of DM it is, and anything else that could, never answers.
        every { chatCoordinator.observeMetadata(chatId) } returns flow { awaitCancellation() }
        coEvery { chatCoordinator.hydrateChat(chatId) } coAnswers { awaitCancellation() }
        every { chatCoordinator.transcriptCatchUps() } returns MutableSharedFlow()
        val started = currentTime
        val vm = chatViewModel(
            dispatcher = mainCoroutineRule.dispatcher,
            chatCoordinator = chatCoordinator,
            contactCoordinator = mockk(relaxed = true) {
                coEvery { lookupContactByDmChatId(any()) } coAnswers { awaitCancellation() }
            },
            paymentRequests = paymentRequests,
            identifier = ChatIdentifier.ByChatId(chatId),
        )

        vm.messages.first()

        coVerify(exactly = 0) { store.inChat(chatId, any()) }
        assertEquals(ChatType.UNKNOWN, vm.stateFlow.value.chatType)
        assertEquals(0, currentTime - started)
    }
}
