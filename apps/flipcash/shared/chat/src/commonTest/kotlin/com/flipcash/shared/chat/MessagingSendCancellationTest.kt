package com.flipcash.shared.chat

import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.PendingMessage
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ClientMessageId
import com.flipcash.services.models.chat.DeliveryStatus
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.delegates.MessagingDelegate
import com.getcode.opencode.model.core.ID
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * A text send runs in the chat screen's scope, so leaving the chat while the request is in flight
 * cancels it. The row has to end up retryable rather than left `SENDING` with nothing alive to
 * settle it.
 */
class MessagingSendCancellationTest {

    private val chatId = ChatId(ByteArray(32) { 3 })
    private val selfId: ID = List(16) { 1 }
    private val clientMessageId = ClientMessageId(ByteArray(16) { 9 })

    private val controller = mockk<ChatMessagingController>(relaxed = true)
    private val messages = mockk<ChatMessageDataSource>(relaxed = true)
    private var signedIn = selfId
    private val userManager = mockk<UserManager>(relaxed = true).also {
        every { it.accountId } answers { signedIn }
    }

    private val delegate = MessagingDelegate(
        chatController = mockk(relaxed = true),
        messagingController = controller,
        metadataDataSource = mockk(relaxed = true),
        messageDataSource = messages,
        memberDataSource = mockk(relaxed = true),
        notifications = mockk(relaxed = true),
        userManager = userManager,
        stateHolder = mockk(relaxed = true),
        analytics = mockk(relaxed = true),
        senderResolver = mockk(relaxed = true),
    )

    private fun message(id: Long, status: DeliveryStatus = DeliveryStatus.SENT) = ChatMessage(
        messageId = id,
        senderId = selfId,
        content = emptyList(),
        timestamp = Instant.fromEpochSeconds(0),
        unreadSeq = 0,
        eventSequence = 0,
        isFromSelf = true,
        deliveryStatus = status,
    )

    private fun stubPendingRow() {
        val pending = PendingMessage(message(-1, DeliveryStatus.SENDING), clientMessageId)
        coEvery { messages.insertPending(chatId, any(), selfId) } returns pending
        coEvery { messages.insertPending(chatId, any(), selfId, clientMessageId, any()) } returns pending
        coEvery { messages.getPending(chatId, clientMessageId) } returns null
    }

    private suspend fun post() = delegate.postOnce(chatId, "hello", clientMessageId)

    @Test
    fun `a one-shot post that fails discards its row`() = runTest {
        stubPendingRow()
        coEvery { controller.sendMessage(chatId, any(), any()) } returns Result.failure(IllegalStateException())

        assertFalse(post())

        coVerify { messages.discardPending(chatId, clientMessageId) }
    }

    @Test
    fun `a one-shot post cancelled in flight discards its row`() = runTest {
        stubPendingRow()
        coEvery { controller.sendMessage(chatId, any(), any()) } coAnswers { awaitCancellation() }

        val send = launch { post() }
        runCurrent()
        send.cancelAndJoin()

        coVerify { messages.discardPending(chatId, clientMessageId) }
    }

    @Test
    fun `a one-shot post the server takes keeps its row`() = runTest {
        stubPendingRow()
        coEvery { controller.sendMessage(chatId, any(), any()) } returns Result.success(message(5))

        assertTrue(post())

        coVerify(exactly = 0) { messages.discardPending(any(), any()) }
    }

    @Test
    fun `a one-shot post already confirmed is not sent again`() = runTest {
        stubPendingRow()
        coEvery { messages.getPending(chatId, clientMessageId) } returns message(5)

        assertTrue(post())

        coVerify(exactly = 0) { controller.sendMessage(any(), any(), any()) }
    }

    @Test
    fun `a one-shot post retried goes out under the same id`() = runTest {
        stubPendingRow()
        coEvery { controller.sendMessage(chatId, any(), any()) } returnsMany
            listOf(Result.failure(IllegalStateException()), Result.success(message(5)))

        assertFalse(post())
        assertTrue(post())

        coVerify(exactly = 2) { controller.sendMessage(chatId, any(), clientMessageId) }
    }

    @Test
    fun `a one-shot post whose echo beat a failed answer counts as sent`() = runTest {
        stubPendingRow()
        coEvery { messages.getPending(chatId, clientMessageId) } returnsMany listOf(null, message(5))
        coEvery { controller.sendMessage(chatId, any(), any()) } returns Result.failure(IllegalStateException())

        assertTrue(post())
    }

    @Test
    fun `a one-shot post that throws after the server took it counts as sent`() = runTest {
        stubPendingRow()
        coEvery { messages.getPending(chatId, clientMessageId) } returnsMany listOf(null, message(5))
        coEvery { controller.sendMessage(chatId, any(), any()) } returns Result.success(message(5))
        coEvery { messages.confirmPending(any(), any(), any(), any(), any()) } throws IllegalStateException("disk")

        assertTrue(post())
    }

    @Test
    fun `a one-shot post cancelled as its row lands discards it`() = runTest {
        // The write committed; the caller goes before the call hands the row back.
        coEvery { messages.insertPending(chatId, any(), selfId, clientMessageId, any()) } coAnswers {
            awaitCancellation()
        }

        val send = launch { post() }
        runCurrent()
        send.cancelAndJoin()

        coVerify { messages.discardPending(chatId, clientMessageId) }
        coVerify(exactly = 0) { controller.sendMessage(any(), any(), any()) }
    }

    @Test
    fun `a one-shot post whose account changed is not sent`() = runTest {
        stubPendingRow()
        coEvery { messages.insertPending(chatId, any(), selfId, clientMessageId, any()) } coAnswers {
            signedIn = List(16) { 2 }
            PendingMessage(message(-1, DeliveryStatus.SENDING), clientMessageId)
        }

        assertFalse(post())

        coVerify(exactly = 0) { controller.sendMessage(any(), any(), any()) }
    }

    @Test
    fun `a one-shot post answered after an account change writes nothing for it`() = runTest {
        stubPendingRow()
        coEvery { controller.sendMessage(chatId, any(), any()) } coAnswers {
            signedIn = List(16) { 2 }
            Result.success(message(5))
        }

        post()

        coVerify(exactly = 0) { messages.confirmPending(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a send cancelled in flight fails its row`() = runTest {
        stubPendingRow()
        // The request never answers; the screen goes away first.
        coEvery { controller.sendMessage(chatId, any(), any()) } coAnswers { awaitCancellation() }

        val send = launch { delegate.sendMessage(chatId, "hello", replyToMessageId = null) }
        runCurrent()
        send.cancel(CancellationException("chat closed"))
        send.join()

        coVerify { messages.failPending(chatId, clientMessageId) }
    }
}
