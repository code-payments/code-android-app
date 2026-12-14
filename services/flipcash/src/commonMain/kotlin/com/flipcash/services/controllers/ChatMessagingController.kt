package com.flipcash.services.controllers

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
import com.flipcash.services.models.chat.TypingState
import com.flipcash.services.models.chat.ViewMode
import com.flipcash.services.repository.ChatMessagingRepository
import com.flipcash.services.repository.DeltaUpdate
import com.flipcash.services.repository.ReactorsPage
import com.flipcash.services.user.AccountChanged
import com.flipcash.services.user.UserManager
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ChatMessagingController @Inject constructor(
    private val repository: ChatMessagingRepository,
    private val userManager: UserManager,
) {
    private fun requireOwner() = userManager.accountCluster?.authority?.keyPair
        ?: throw IllegalStateException("No account cluster in UserManager")

    /**
     * The key a request is signed with. With [onlyAs], only that account's: [AccountChanged] when
     * another account, or none, is signed in. A caller that suspended on its way here may have
     * outlived the account it started under.
     */
    private fun requireOwner(onlyAs: ID?) =
        if (onlyAs == null) {
            requireOwner()
        } else {
            // The id is read on both sides of the key, so the key is the one that id signed in with.
            if (userManager.accountId != onlyAs) throw AccountChanged()
            requireOwner().also { if (userManager.accountId != onlyAs) throw AccountChanged() }
        }

    suspend fun getMessage(
        chatId: ChatId,
        messageId: Long,
        viewMode: ViewMode = ViewMode.FULL,
    ): Result<ChatMessage> {
        val owner = runCatching { requireOwner() }.getOrElse { return Result.failure(it) }
        return repository.getMessage(owner, chatId, messageId, viewMode)
    }

    /**
     * Whether [messageId]'s payment, in the DM [chatId], can still be returned. A
     * [CashMessageReturnStatus.Status.RETURNED] answer is terminal, so callers can stop asking.
     */
    suspend fun getCashMessageReturnStatus(
        chatId: ChatId,
        messageId: Long,
    ): Result<CashMessageReturnStatus> {
        val owner = runCatching { requireOwner() }.getOrElse { return Result.failure(it) }
        return repository.getCashMessageReturnStatus(owner, chatId, messageId)
    }

    suspend fun getMessages(
        chatId: ChatId,
        queryOptions: QueryOptions = QueryOptions(),
        viewMode: ViewMode = ViewMode.FULL,
    ): Result<List<ChatMessage>> {
        val owner = runCatching { requireOwner() }.getOrElse { return Result.failure(it) }
        return repository.getMessages(owner, chatId, queryOptions, viewMode)
    }

    suspend fun getMessagesByIds(
        chatId: ChatId,
        messageIds: List<Long>,
        viewMode: ViewMode = ViewMode.FULL,
    ): Result<List<ChatMessage>> {
        val owner = runCatching { requireOwner() }.getOrElse { return Result.failure(it) }
        return repository.getMessagesByIds(owner, chatId, messageIds, viewMode)
    }

    fun getDelta(
        chatId: ChatId,
        afterSequence: Long,
        viewMode: ViewMode = ViewMode.FULL,
    ): Flow<Result<DeltaUpdate>> {
        val owner = requireOwner()
        return repository.getDelta(owner, chatId, afterSequence, viewMode)
    }

    suspend fun sendMessage(
        chatId: ChatId,
        content: List<MessageContent>,
        clientMessageId: ClientMessageId,
        onlyAs: ID? = null,
    ): Result<ChatMessage> {
        val owner = runCatching { requireOwner(onlyAs) }.getOrElse { return Result.failure(it) }
        return repository.sendMessage(owner, chatId, content, clientMessageId)
    }

    suspend fun editMessage(
        chatId: ChatId,
        messageId: Long,
        content: List<MessageContent>,
        expectedEventSequence: Long,
    ): Result<ChatMessage> {
        val owner = runCatching { requireOwner() }.getOrElse { return Result.failure(it) }
        return repository.editMessage(owner, chatId, messageId, content, expectedEventSequence)
    }

    suspend fun deleteMessage(
        chatId: ChatId,
        messageId: Long,
        expectedEventSequence: Long,
    ): Result<ChatMessage> {
        val owner = runCatching { requireOwner() }.getOrElse { return Result.failure(it) }
        return repository.deleteMessage(owner, chatId, messageId, expectedEventSequence)
    }

    suspend fun addReaction(
        chatId: ChatId,
        messageId: Long,
        emoji: Emoji,
    ): Result<EmojiReaction> {
        val owner = runCatching { requireOwner() }.getOrElse { return Result.failure(it) }
        return repository.addReaction(owner, chatId, messageId, emoji)
    }

    suspend fun removeReaction(
        chatId: ChatId,
        messageId: Long,
        emoji: Emoji,
    ): Result<EmojiReaction> {
        val owner = runCatching { requireOwner() }.getOrElse { return Result.failure(it) }
        return repository.removeReaction(owner, chatId, messageId, emoji)
    }

    /** [queryOptions]`.limit` (page size) is clamped at [REACTORS_PAGE_SIZE_LIMIT], the server cap. */
    suspend fun getReactors(
        chatId: ChatId,
        messageId: Long,
        emoji: Emoji,
        queryOptions: QueryOptions = QueryOptions(),
    ): Result<ReactorsPage> {
        val owner = runCatching { requireOwner() }.getOrElse { return Result.failure(it) }
        val clamped = queryOptions.copy(limit = queryOptions.limit.coerceAtMost(REACTORS_PAGE_SIZE_LIMIT))
        return repository.getReactors(owner, chatId, messageId, emoji, clamped)
    }

    suspend fun getReactionSummary(
        chatId: ChatId,
        messageId: Long,
    ): Result<ReactionSummary> {
        val owner = runCatching { requireOwner() }.getOrElse { return Result.failure(it) }
        return repository.getReactionSummary(owner, chatId, messageId)
    }

    suspend fun getReactionSummaries(
        chatId: ChatId,
        queryOptions: QueryOptions = QueryOptions(),
    ): Result<List<ReactionSummary>> {
        val owner = runCatching { requireOwner() }.getOrElse { return Result.failure(it) }
        return repository.getReactionSummaries(owner, chatId, queryOptions)
    }

    /**
     * Fetches reaction summaries for [messageIds], chunking into batches of at most
     * [MESSAGE_ID_BATCH_LIMIT] (the server's `MessageIdBatch` cap) and merging the results.
     * Fails fast on the first chunk that fails; earlier chunks already fetched are discarded
     * with it since a partial summary set isn't safe to seed reaction state from.
     */
    suspend fun getReactionSummariesByIds(
        chatId: ChatId,
        messageIds: List<Long>,
    ): Result<List<ReactionSummary>> {
        if (messageIds.isEmpty()) return Result.success(emptyList())
        val owner = runCatching { requireOwner() }.getOrElse { return Result.failure(it) }
        val merged = mutableListOf<ReactionSummary>()
        for (chunk in messageIds.chunked(MESSAGE_ID_BATCH_LIMIT)) {
            val result = repository.getReactionSummariesByIds(owner, chatId, chunk)
            val summaries = result.getOrElse { return Result.failure(it) }
            merged += summaries
        }
        return Result.success(merged)
    }

    companion object {
        private const val MESSAGE_ID_BATCH_LIMIT = 100
        private const val REACTORS_PAGE_SIZE_LIMIT = 100
        internal const val POINTER_BATCH_LIMIT = 100
    }

    suspend fun advancePointer(
        chatId: ChatId,
        pointerType: PointerType,
        messageId: Long,
        onlyAs: ID? = null,
    ): Result<Unit> {
        val owner = runCatching { requireOwner(onlyAs) }.getOrElse { return Result.failure(it) }
        return repository.advancePointer(owner, chatId, pointerType, messageId)
    }

    /**
     * Moves every pointer in [advances] with BatchAdvancePointer.
     *
     * Entries for the same chat and pointer type collapse to the highest message id, and what is
     * left goes out in chunks of at most [POINTER_BATCH_LIMIT]. Advances are independent, so a chunk
     * that fails gives each of its entries that failure and the next chunk still goes out.
     *
     * Returns one result per collapsed advance, keyed by it, in first-seen order. Empty input sends
     * nothing.
     */
    suspend fun advancePointers(
        advances: Collection<PointerAdvance>,
    ): Map<PointerAdvance, Result<Unit>> {
        val collapsed = collapsePointerAdvances(advances)
        if (collapsed.isEmpty()) return emptyMap()
        val owner = runCatching { requireOwner() }
            .getOrElse { cause -> return collapsed.associateWith { Result.failure(cause) } }
        val results = LinkedHashMap<PointerAdvance, Result<Unit>>(collapsed.size)
        for (chunk in collapsed.chunked(POINTER_BATCH_LIMIT)) {
            repository.batchAdvancePointer(owner, chunk).fold(
                onSuccess = { perEntry -> chunk.zip(perEntry).forEach { (advance, result) -> results[advance] = result } },
                onFailure = { cause -> chunk.forEach { advance -> results[advance] = Result.failure(cause) } },
            )
        }
        return results
    }

    suspend fun notifyIsTyping(
        chatId: ChatId,
        state: TypingState,
    ): Result<Unit> {
        val owner = runCatching { requireOwner() }.getOrElse { return Result.failure(it) }
        return repository.notifyIsTyping(owner, chatId, state)
    }
}

/**
 * Collapses [advances] to one entry per chat and pointer type, holding the highest message id, in
 * the order each chat and type first appears. The server keeps the higher value for a pointer
 * anyway; collapsing here only saves the duplicate entries.
 */
internal fun collapsePointerAdvances(advances: Collection<PointerAdvance>): List<PointerAdvance> =
    advances.groupBy { it.chatId to it.type }.values.map { group -> group.maxBy { it.messageId } }
