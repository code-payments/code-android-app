package com.flipcash.services.internal.repositories

import com.flipcash.services.internal.network.extensions.toChatMessage
import com.flipcash.services.internal.network.services.ChatMessagingService
import com.flipcash.services.models.QueryOptions
import com.flipcash.services.models.GetCashMessageReturnStatusError
import com.flipcash.services.models.chat.CashMessageReturnStatus
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ClientMessageId
import com.flipcash.services.models.chat.Emoji
import com.flipcash.services.models.chat.EmojiReaction
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.PointerAdvance
import com.flipcash.services.models.chat.PointerType
import com.flipcash.services.models.chat.ReactionSummary
import com.flipcash.services.models.chat.TypingState
import com.flipcash.services.models.chat.ViewMode
import com.flipcash.services.repository.ChatMessagingRepository
import com.flipcash.services.repository.DeltaUpdate
import com.flipcash.services.repository.ReactorsPage
import com.getcode.ed25519kmp.Ed25519.KeyPair
import com.getcode.utils.ErrorUtils
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

internal class InternalChatMessagingRepository(
    private val service: ChatMessagingService,
) : ChatMessagingRepository {

    override suspend fun getMessage(
        owner: KeyPair,
        chatId: ChatId,
        messageId: Long,
        viewMode: ViewMode,
    ): Result<ChatMessage> = service.getMessage(owner, chatId, messageId, viewMode)
        .onFailure { ErrorUtils.handleError(it) }
        .map { it.toChatMessage() }

    override suspend fun getCashMessageReturnStatus(
        owner: KeyPair,
        chatId: ChatId,
        messageId: Long,
    ): Result<CashMessageReturnStatus> = service.getCashMessageReturnStatus(owner, chatId, messageId)
        .onFailure { if (it !is GetCashMessageReturnStatusError.NotFound) ErrorUtils.handleError(it) }

    override suspend fun getMessages(
        owner: KeyPair,
        chatId: ChatId,
        queryOptions: QueryOptions,
        viewMode: ViewMode,
    ): Result<List<ChatMessage>> = service.getMessages(owner, chatId, queryOptions, viewMode)
        .onFailure { ErrorUtils.handleError(it) }
        .map { messages -> messages.map { it.toChatMessage() } }

    override suspend fun getMessagesByIds(
        owner: KeyPair,
        chatId: ChatId,
        messageIds: List<Long>,
        viewMode: ViewMode,
    ): Result<List<ChatMessage>> = service.getMessagesByIds(owner, chatId, messageIds, viewMode)
        .onFailure { ErrorUtils.handleError(it) }
        .map { messages -> messages.map { it.toChatMessage() } }

    override fun getDelta(
        owner: KeyPair,
        chatId: ChatId,
        afterSequence: Long,
        viewMode: ViewMode,
    ): Flow<Result<DeltaUpdate>> = service.getDelta(owner, chatId, afterSequence, viewMode)
        .map { result ->
            result
                .onFailure { ErrorUtils.handleError(it) }
                .map { delta ->
                    DeltaUpdate(
                        messages = delta.messages.map { it.toChatMessage() },
                        latestSequence = delta.latestSequence,
                        checkpointSequence = delta.checkpointSequence,
                    )
                }
        }

    override suspend fun sendMessage(
        owner: KeyPair,
        chatId: ChatId,
        content: List<MessageContent>,
        clientMessageId: ClientMessageId,
    ): Result<ChatMessage> = service.sendMessage(owner, chatId, content, clientMessageId)
        .onFailure { ErrorUtils.handleError(it) }
        .map { it.toChatMessage() }

    override suspend fun editMessage(
        owner: KeyPair,
        chatId: ChatId,
        messageId: Long,
        content: List<MessageContent>,
        expectedEventSequence: Long,
    ): Result<ChatMessage> = service.editMessage(owner, chatId, messageId, content, expectedEventSequence)
        .onFailure { ErrorUtils.handleError(it) }
        .map { it.toChatMessage() }

    override suspend fun deleteMessage(
        owner: KeyPair,
        chatId: ChatId,
        messageId: Long,
        expectedEventSequence: Long,
    ): Result<ChatMessage> = service.deleteMessage(owner, chatId, messageId, expectedEventSequence)
        .onFailure { ErrorUtils.handleError(it) }
        .map { it.toChatMessage() }

    override suspend fun addReaction(
        owner: KeyPair,
        chatId: ChatId,
        messageId: Long,
        emoji: Emoji,
    ): Result<EmojiReaction> = service.addReaction(owner, chatId, messageId, emoji)
        .onFailure { ErrorUtils.handleError(it) }

    override suspend fun removeReaction(
        owner: KeyPair,
        chatId: ChatId,
        messageId: Long,
        emoji: Emoji,
    ): Result<EmojiReaction> = service.removeReaction(owner, chatId, messageId, emoji)
        .onFailure { ErrorUtils.handleError(it) }

    override suspend fun getReactors(
        owner: KeyPair,
        chatId: ChatId,
        messageId: Long,
        emoji: Emoji,
        queryOptions: QueryOptions,
    ): Result<ReactorsPage> = service.getReactors(owner, chatId, messageId, emoji, queryOptions)
        .onFailure { ErrorUtils.handleError(it) }
        .map { ReactorsPage(reactors = it.reactors, hasMore = it.hasMore, nextToken = it.pagingToken) }

    override suspend fun getReactionSummary(
        owner: KeyPair,
        chatId: ChatId,
        messageId: Long,
    ): Result<ReactionSummary> = service.getReactionSummary(owner, chatId, messageId)
        .onFailure { ErrorUtils.handleError(it) }

    override suspend fun getReactionSummaries(
        owner: KeyPair,
        chatId: ChatId,
        queryOptions: QueryOptions,
    ): Result<List<ReactionSummary>> = service.getReactionSummaries(owner, chatId, queryOptions)
        .onFailure { ErrorUtils.handleError(it) }

    override suspend fun getReactionSummariesByIds(
        owner: KeyPair,
        chatId: ChatId,
        messageIds: List<Long>,
    ): Result<List<ReactionSummary>> = service.getReactionSummariesByIds(owner, chatId, messageIds)
        .onFailure { ErrorUtils.handleError(it) }

    override suspend fun advancePointer(
        owner: KeyPair,
        chatId: ChatId,
        pointerType: PointerType,
        messageId: Long,
    ): Result<Unit> = service.advancePointer(owner, chatId, pointerType, messageId)
        .onFailure { ErrorUtils.handleError(it) }

    // A failed call is reported once; on success each failed entry is reported as its own single
    // advancePointer failure would be.
    override suspend fun batchAdvancePointer(
        owner: KeyPair,
        advances: List<PointerAdvance>,
    ): Result<List<Result<Unit>>> = service.batchAdvancePointer(owner, advances)
        .onFailure { ErrorUtils.handleError(it) }
        .onSuccess { results -> results.forEach { result -> result.onFailure { ErrorUtils.handleError(it) } } }

    override suspend fun notifyIsTyping(
        owner: KeyPair,
        chatId: ChatId,
        state: TypingState,
    ): Result<Unit> = service.notifyIsTyping(owner, chatId, state)
        .onFailure { ErrorUtils.handleError(it) }
}
