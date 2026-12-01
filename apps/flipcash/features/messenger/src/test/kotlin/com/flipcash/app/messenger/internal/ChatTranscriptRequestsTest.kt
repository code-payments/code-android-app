package com.flipcash.app.messenger.internal

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.paging.LoadState
import androidx.paging.LoadStates
import androidx.paging.PagingData
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.persistence.sources.PaymentRequestDataSource
import com.flipcash.services.chat.GroupContentCrypto
import com.flipcash.services.controllers.PaymentRequestController
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.WidgetContent
import com.flipcash.services.models.paymentrequest.PaymentRequestPage
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.PaymentRequests
import com.flipcash.shared.chat.UnreadBoundary
import com.getcode.opencode.model.core.bytes
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * The transcript's first page waits a moment for a chat's stored requests, so a stored card draws
 * filled. A direct chat holds no requests, so its first page doesn't wait for them.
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

    // A request's card.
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
    )

    private fun viewModel() = chatViewModel(
        dispatcher = mainCoroutineRule.dispatcher,
        chatCoordinator = chatCoordinator,
        paymentRequests = paymentRequests,
    )

    @Test
    fun `a direct chat's transcript doesn't wait for stored requests`() = runTest(mainCoroutineRule.dispatcher) {
        coEvery { store.inChat(chatId) } coAnswers { awaitCancellation() }
        val vm = viewModel()
        // Opened from the feed: the chat id is known first, its type after a local lookup.
        vm.dispatchEvent(ChatViewModel.Event.ChatFound(chatId))
        val started = currentTime
        val page = async { vm.messages.first() }
        vm.dispatchEvent(ChatViewModel.Event.OnTipDmDetected)

        page.await()
        assertEquals(0, currentTime - started)
    }
}
