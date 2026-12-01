package com.flipcash.app.persistence.sources.mediator

import androidx.paging.ExperimentalPagingApi
import androidx.paging.LoadType
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.RemoteMediator
import com.flipcash.app.persistence.entities.ChatHistoryGapEntity
import com.flipcash.app.persistence.entities.ChatMessageEntity
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.models.GetMessagesError
import com.flipcash.services.models.QueryOptions
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.MessageContent
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.time.Instant

/**
 * A failed older-page fetch has to reach Paging as an error. Reported as "end of pagination" it
 * reads as the start of the chat: older messages stop loading and Paging never asks again.
 */
@OptIn(ExperimentalPagingApi::class)
class ChatMessageRemoteMediatorTest {

    private val chatId = ChatId("01")
    private val controller = mockk<ChatMessagingController>()
    private val dataSource = mockk<ChatMessageDataSource>(relaxed = true)

    private fun mediator() = ChatMessageRemoteMediator(chatId, controller, dataSource)

    @Before
    fun noGap() {
        // A relaxed mock answers a nullable entity with a mock, which reads as an open gap.
        coEvery { dataSource.historyGap(chatId) } returns null
    }

    private val oldest = mockk<ChatMessageEntity> { every { messageId } returns 42L }

    private val loadedState = PagingState(
        pages = listOf(
            PagingSource.LoadResult.Page<Int, ChatMessageEntity>(
                data = listOf(oldest),
                prevKey = null,
                nextKey = null,
            ),
        ),
        anchorPosition = null,
        config = PagingConfig(pageSize = 20),
        leadingPlaceholderCount = 0,
    )

    @Test
    fun `a failed fetch is an error, not the end of the chat`() = runTest {
        val failure = java.io.IOException("offline")
        coEvery { controller.getMessages(chatId, any()) } returns Result.failure(failure)

        val result = mediator().load(LoadType.APPEND, loadedState)

        assertSame(failure, (result as RemoteMediator.MediatorResult.Error).throwable)
        coVerify(exactly = 0) { dataSource.upsert(any(), any()) }
        coVerify(exactly = 0) { dataSource.storeOlderPage(any(), any(), any()) }
    }

    @Test
    fun `a failed server result is an error, not a crash`() = runTest {
        // CodeServerError extends Throwable, not Exception.
        val failure = GetMessagesError.Denied()
        coEvery { controller.getMessages(chatId, any()) } returns Result.failure(failure)

        val result = mediator().load(LoadType.APPEND, loadedState)

        assertSame(failure, (result as RemoteMediator.MediatorResult.Error).throwable)
    }

    @Test
    fun `not found on an older page is the end of the chat`() = runTest {
        coEvery { controller.getMessages(chatId, any()) } returns
            Result.failure(GetMessagesError.NotFound())

        val result = mediator().load(LoadType.APPEND, loadedState)

        assertEquals(true, (result as RemoteMediator.MediatorResult.Success).endOfPaginationReached)
        coVerify(exactly = 0) { dataSource.upsert(any(), any()) }
        coVerify(exactly = 0) { dataSource.storeOlderPage(any(), any(), any()) }
    }

    @Test
    fun `an empty page is the end of the chat`() = runTest {
        coEvery { controller.getMessages(chatId, any()) } returns Result.success(emptyList())

        val result = mediator().load(LoadType.APPEND, loadedState)

        assertEquals(true, (result as RemoteMediator.MediatorResult.Success).endOfPaginationReached)
    }

    @Test
    fun `cancellation is rethrown, not reported as an error`() = runTest {
        coEvery { controller.getMessages(chatId, any()) } throws CancellationException("scope gone")

        assertThrows(CancellationException::class.java) {
            kotlinx.coroutines.runBlocking { mediator().load(LoadType.APPEND, loadedState) }
        }
    }

    @Test
    fun `with no gap open, a stored first message ends paging without a fetch`() = runTest {
        coEvery { dataSource.oldestServerMessageId(chatId) } returns 1L

        val result = mediator().load(LoadType.APPEND, loadedState)

        assertEquals(true, (result as RemoteMediator.MediatorResult.Success).endOfPaginationReached)
        coVerify(exactly = 0) { controller.getMessages(any(), any()) }
    }

    @Test
    fun `with a gap open, the older page is fetched below the gap, not below the oldest row`() = runTest {
        coEvery { dataSource.historyGap(chatId) } returns ChatHistoryGapEntity("01", afterId = 0, beforeId = 101)
        val page = (100L downTo 81L).map(::message)
        coEvery { controller.getMessages(chatId, any()) } returns Result.success(page)

        val result = mediator().load(LoadType.APPEND, loadedState)

        coVerify { controller.getMessages(chatId, match<QueryOptions> { it.token == 101L.toToken() }) }
        coVerify { dataSource.storeOlderPage(chatId, 101L, page) }
        assertEquals(false, (result as RemoteMediator.MediatorResult.Success).endOfPaginationReached)
    }

    @Test
    fun `a short page that leaves the gap open does not end paging`() = runTest {
        // The next fetch below the gap answers empty or not found, and that is what closes it.
        coEvery { dataSource.historyGap(chatId) } returns ChatHistoryGapEntity("01", afterId = 40, beforeId = 101)
        coEvery { controller.getMessages(chatId, any()) } returns Result.success(listOf(message(100)))

        val result = mediator().load(LoadType.APPEND, loadedState)

        assertEquals(false, (result as RemoteMediator.MediatorResult.Success).endOfPaginationReached)
    }

    @Test
    fun `not found below an open gap closes it and ends paging`() = runTest {
        coEvery { dataSource.historyGap(chatId) } returns ChatHistoryGapEntity("01", afterId = 40, beforeId = 101)
        coEvery { controller.getMessages(chatId, any()) } returns Result.failure(GetMessagesError.NotFound())

        val result = mediator().load(LoadType.APPEND, loadedState)

        assertEquals(true, (result as RemoteMediator.MediatorResult.Success).endOfPaginationReached)
        coVerify { dataSource.storeOlderPage(chatId, 101L, emptyList()) }
    }

    private fun message(id: Long) = ChatMessage(
        messageId = id,
        senderId = listOf<Byte>(4, 5, 6),
        content = listOf(MessageContent.Text("msg-$id")),
        timestamp = Instant.fromEpochSeconds(id),
        unreadSeq = id,
    )

    private fun Long.toToken(): List<Byte> = ByteBuffer.allocate(Long.SIZE_BYTES).putLong(this).array().toList()
}
