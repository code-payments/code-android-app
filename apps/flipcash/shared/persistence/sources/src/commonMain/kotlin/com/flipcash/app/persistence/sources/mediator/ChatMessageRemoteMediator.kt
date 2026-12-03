package com.flipcash.app.persistence.sources.mediator

import androidx.paging.ExperimentalPagingApi
import androidx.paging.LoadType
import androidx.paging.PagingState
import androidx.paging.RemoteMediator
import com.flipcash.app.persistence.entities.ChatMessageEntity
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.models.GetMessagesError
import com.flipcash.services.models.QueryOptions
import com.flipcash.services.models.chat.ChatId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

@OptIn(ExperimentalPagingApi::class)
class ChatMessageRemoteMediator(
    private val chatId: ChatId,
    private val controller: ChatMessagingController,
    private val dataSource: ChatMessageDataSource,
) : RemoteMediator<Int, ChatMessageEntity>() {

    override suspend fun initialize(): InitializeAction {
        return InitializeAction.SKIP_INITIAL_REFRESH
    }

    override suspend fun load(
        loadType: LoadType,
        state: PagingState<Int, ChatMessageEntity>,
    ): MediatorResult = tracePageLoad("chat", loadType) { loadPage(loadType, state) }

    private suspend fun loadPage(
        loadType: LoadType,
        state: PagingState<Int, ChatMessageEntity>,
    ): MediatorResult {
        return try {
            val before: Long? = when (loadType) {
                LoadType.REFRESH -> null
                LoadType.PREPEND -> return MediatorResult.Success(endOfPaginationReached = true)
                LoadType.APPEND -> {
                    // An open gap hides the rows under it, so paging back starts at its upper bound.
                    val gap = dataSource.historyGap(chatId)
                    if (gap != null) {
                        gap.beforeId
                    } else {
                        val lastItem = state.lastItemOrNull()
                            ?: return MediatorResult.Success(endOfPaginationReached = true)
                        // Ids start at 1 with none skipped, so message 1 stored is the whole chat.
                        if (dataSource.oldestServerMessageId(chatId) == 1L) {
                            return MediatorResult.Success(endOfPaginationReached = true)
                        }
                        lastItem.messageId
                    }
                }
            }

            val queryOptions = QueryOptions(
                limit = state.config.pageSize,
                token = before?.toPagingToken(),
                descending = true,
            )

            val messages = controller.getMessages(chatId, queryOptions)
                .getOrElse { error ->
                    // The server answers a page past the oldest message with NOT_FOUND, not an empty page.
                    if (error is GetMessagesError.NotFound) {
                        if (before != null && dataSource.historyGap(chatId) != null) {
                            withContext(Dispatchers.IO) { dataSource.storeOlderPage(chatId, before, emptyList()) }
                        }
                        return MediatorResult.Success(endOfPaginationReached = true)
                    }
                    throw error
                }

            val gapOpen = withContext(Dispatchers.IO) {
                dataSource.storeOlderPage(chatId, before, messages)
                dataSource.historyGap(chatId) != null
            }

            // A short page that leaves the gap open is not the start of the chat: the next fetch
            // below the gap answers empty, and that closes it.
            MediatorResult.Success(endOfPaginationReached = messages.size < state.config.pageSize && !gapOpen)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Throwable, not Exception: CodeServerError extends Throwable, and one escaping here
            // crashes the paging coroutine.
            // Reported, not folded into end-of-pagination: a failed page is not the start of the chat.
            MediatorResult.Error(e)
        }
    }
}

private fun Long.toPagingToken(): List<Byte> {
    return ByteBuffer.allocate(Long.SIZE_BYTES).putLong(this).array().toList()
}
