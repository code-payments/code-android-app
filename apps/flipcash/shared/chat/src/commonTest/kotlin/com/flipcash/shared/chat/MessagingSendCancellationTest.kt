package com.flipcash.shared.chat

import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.PendingMessage
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ClientMessageId
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.delegates.MessagingDelegate
import com.getcode.opencode.model.core.ID
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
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
    private val userManager = mockk<UserManager>(relaxed = true).also {
        every { it.accountId } returns selfId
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

    @Test
    fun `a send cancelled in flight fails its row`() = runTest {
        coEvery { messages.insertPending(chatId, any(), selfId) } returns PendingMessage(
            ChatMessage(
                messageId = -1,
                senderId = selfId,
                content = emptyList(),
                timestamp = Instant.fromEpochSeconds(0),
                unreadSeq = 0,
                eventSequence = 0,
                isFromSelf = true,
            ),
            clientMessageId,
        )
        // The request never answers; the screen goes away first.
        coEvery { controller.sendMessage(chatId, any(), any()) } coAnswers { awaitCancellation() }

        val send = launch { delegate.sendMessage(chatId, "hello", replyToMessageId = null) }
        runCurrent()
        send.cancel(CancellationException("chat closed"))
        send.join()

        coVerify { messages.failPending(chatId, clientMessageId) }
    }
}
