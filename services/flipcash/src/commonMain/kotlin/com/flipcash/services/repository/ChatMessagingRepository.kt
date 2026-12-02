package com.flipcash.services.repository

import com.flipcash.services.models.QueryOptions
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
import com.flipcash.services.models.chat.Reactor
import com.flipcash.services.models.chat.TypingState
import com.flipcash.services.models.chat.ViewMode
import com.getcode.ed25519kmp.Ed25519.KeyPair
import kotlinx.coroutines.flow.Flow

interface ChatMessagingRepository {
    suspend fun getMessage(
        owner: KeyPair,
        chatId: ChatId,
        messageId: Long,
        viewMode: ViewMode = ViewMode.FULL,
    ): Result<ChatMessage>

    suspend fun getCashMessageReturnStatus(
        owner: KeyPair,
        chatId: ChatId,
        messageId: Long,
    ): Result<CashMessageReturnStatus>

    suspend fun getMessages(
        owner: KeyPair,
        chatId: ChatId,
        queryOptions: QueryOptions,
        viewMode: ViewMode = ViewMode.FULL,
    ): Result<List<ChatMessage>>

    suspend fun getMessagesByIds(
        owner: KeyPair,
        chatId: ChatId,
        messageIds: List<Long>,
        viewMode: ViewMode = ViewMode.FULL,
    ): Result<List<ChatMessage>>

    fun getDelta(
        owner: KeyPair,
        chatId: ChatId,
        afterSequence: Long,
        viewMode: ViewMode = ViewMode.FULL,
    ): Flow<Result<DeltaUpdate>>

    suspend fun sendMessage(
        owner: KeyPair,
        chatId: ChatId,
        content: List<MessageContent>,
        clientMessageId: ClientMessageId,
    ): Result<ChatMessage>

    suspend fun editMessage(
        owner: KeyPair,
        chatId: ChatId,
        messageId: Long,
        content: List<MessageContent>,
        expectedEventSequence: Long,
    ): Result<ChatMessage>

    suspend fun deleteMessage(
        owner: KeyPair,
        chatId: ChatId,
        messageId: Long,
        expectedEventSequence: Long,
    ): Result<ChatMessage>

    suspend fun addReaction(
        owner: KeyPair,
        chatId: ChatId,
        messageId: Long,
        emoji: Emoji,
    ): Result<EmojiReaction>

    suspend fun removeReaction(
        owner: KeyPair,
        chatId: ChatId,
        messageId: Long,
        emoji: Emoji,
    ): Result<EmojiReaction>

    suspend fun getReactors(
        owner: KeyPair,
        chatId: ChatId,
        messageId: Long,
        emoji: Emoji,
        queryOptions: QueryOptions,
    ): Result<ReactorsPage>

    suspend fun getReactionSummary(
        owner: KeyPair,
        chatId: ChatId,
        messageId: Long,
    ): Result<ReactionSummary>

    suspend fun getReactionSummaries(
        owner: KeyPair,
        chatId: ChatId,
        queryOptions: QueryOptions,
    ): Result<List<ReactionSummary>>

    /**
     * Fetches reaction summaries for specific messages. [messageIds] must be non-empty and at
     * most 100 long — the server rejects a larger batch; callers with more ids chunk and merge
     * (see [com.flipcash.services.controllers.ChatMessagingController.getReactionSummariesByIds]).
     */
    suspend fun getReactionSummariesByIds(
        owner: KeyPair,
        chatId: ChatId,
        messageIds: List<Long>,
    ): Result<List<ReactionSummary>>

    suspend fun advancePointer(
        owner: KeyPair,
        chatId: ChatId,
        pointerType: PointerType,
        messageId: Long,
    ): Result<Unit>

    /**
     * Moves every pointer in [advances] in one BatchAdvancePointer call. [advances] holds 1 to 100
     * entries; callers with more chunk them (see
     * [com.flipcash.services.controllers.ChatMessagingController.advancePointers]).
     *
     * The outer result is the call; on success the inner results line up with [advances], each
     * mapped as [advancePointer] maps its single result.
     */
    suspend fun batchAdvancePointer(
        owner: KeyPair,
        advances: List<PointerAdvance>,
    ): Result<List<Result<Unit>>>

    suspend fun notifyIsTyping(
        owner: KeyPair,
        chatId: ChatId,
        state: TypingState,
    ): Result<Unit>
}

data class DeltaUpdate(
    val messages: List<ChatMessage>,
    val latestSequence: Long,
    val checkpointSequence: Long,
)

data class ReactorsPage(
    val reactors: List<Reactor>,
    val hasMore: Boolean,
    /** Pass as `queryOptions.token` on the next [ChatMessagingRepository.getReactors] call. Set only when [hasMore]. */
    val nextToken: com.flipcash.services.models.PagingToken? = null,
)
