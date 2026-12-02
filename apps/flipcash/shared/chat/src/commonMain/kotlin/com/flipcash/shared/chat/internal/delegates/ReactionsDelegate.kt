package com.flipcash.shared.chat.internal.delegates

import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.models.AddReactionError
import com.flipcash.services.models.PagingToken
import com.flipcash.services.models.QueryOptions
import com.flipcash.services.models.RemoveReactionError
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.Emoji
import com.flipcash.services.models.chat.EmojiReaction
import com.flipcash.services.models.chat.ReactionSummary
import com.flipcash.services.models.chat.Reactor
import com.flipcash.services.repository.ReactorsPage
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.MessageReactions
import com.flipcash.shared.chat.ReactionOperations
import com.flipcash.shared.chat.internal.ChatStateHolder
import com.flipcash.shared.chat.reactions.ReactionCall
import com.flipcash.shared.chat.reactions.ReactionError
import com.flipcash.shared.chat.reactions.ReactionFailure
import com.flipcash.shared.chat.reactions.ReactionResult
import com.flipcash.shared.chat.reactions.ReactionState
import com.getcode.libs.emojis.reactions.RecentReactionsStore
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Clock

/**
 * Per-message reaction taps and lookups: toggling, refreshing confirmed state from the server, and
 * paging the "who reacted" sheet.
 *
 * Holds one [ReactionState] per message this device has looked at — [snapshot] creates it lazily
 * and folds in whatever [ChatStateHolder] currently has confirmed for that message (kept current by
 * [EventStreamDelegate]'s own stream-driven reducer, and by [refreshReactions]'s explicit fetch).
 * Only that fold is ever repeated; [ReactionState.applySummary] accepts by version, so replaying the
 * same or older confirmed state over a pending tap never disturbs it. This mirrors the iOS
 * reference (`ConversationReactions`): pending/in-flight state stays in memory only, and only the
 * confirmed side is persisted, via [ChatMessageDataSource.mergeReactions].
 *
 * @see com.flipcash.shared.chat.internal.RealChatCoordinator
 */
@Singleton
class ReactionsDelegate @Inject constructor(
    private val messagingController: ChatMessagingController,
    private val messageDataSource: ChatMessageDataSource,
    private val recentReactionsStore: RecentReactionsStore,
    private val userManager: UserManager,
    private val stateHolder: ChatStateHolder,
) : ReactionOperations {

    /** One [ReactionState] per message this device has looked at, keyed by chat then message id. */
    private val liveStates: MutableMap<ChatId, MutableMap<Long, ReactionState>> = mutableMapOf()

    /**
     * Bumped on every local tap/respond so [observeChatReactions] re-emits — a pending tap or an
     * in-flight call changes [liveStates] without touching [ChatStateHolder.state], which is the
     * only thing [observeChatReactions] would otherwise be reacting to.
     */
    private val localVersion = MutableStateFlow(0)

    private val _reactionErrors = MutableSharedFlow<ReactionError>(extraBufferCapacity = 1)
    override val reactionErrors: SharedFlow<ReactionError> = _reactionErrors.asSharedFlow()

    override fun observeChatReactions(chatId: ChatId): Flow<Map<Long, MessageReactions>> =
        combine(stateHolder.state, localVersion) { state, _ ->
            val overlayIds = state.reactionOverlays[chatId]?.keys.orEmpty()
            val liveIds = liveStates[chatId]?.keys.orEmpty()
            val ids = overlayIds + liveIds
            val result = mutableMapOf<Long, MessageReactions>()
            for (messageId in ids) {
                val reactionState = snapshot(chatId, messageId)
                result[messageId] = MessageReactions(pills = reactionState.pills, selfReactions = reactionState.selfReactions)
            }
            result
        }.distinctUntilChanged()

    override suspend fun toggleReaction(chatId: ChatId, messageId: Long, emoji: String) {
        val state = snapshot(chatId, messageId)
        // Recorded at tap time, as iOS does: the snapshot knows reactions stored in Room, so a tap
        // that takes back an existing reaction is not counted as a use.
        val wasReacted = state.selfReactions.any { it.emoji == emoji }
        val call = state.tap(emoji, Clock.System.now())
        if (!wasReacted) recentReactionsStore.record(emoji)
        localVersion.update { it + 1 }
        if (call != null) sendCall(chatId, messageId, state, call)
    }

    // Ids of messages whose reactions were read since the last forget, per chat: a newest page
    // carries them, and a refresh reads them. The stream keeps them current after that, so a
    // refresh asked for them again would read the same reactions.
    private val carriedLock = Any()
    private val carried = HashMap<ChatId, MutableSet<Long>>()

    // Bumped by each forget, so a read that started before one is not marked as current.
    private var carriedGeneration = 0L

    /** Marks [messageIds] as stored with their reactions, so [refreshReactions] skips them. */
    internal fun markCarried(chatId: ChatId, messageIds: List<Long>) {
        synchronized(carriedLock) { carried.getOrPut(chatId) { HashSet() }.addAll(messageIds) }
    }

    /**
     * Forgets what [markCarried] and [refreshReactions] marked for [chatId], or for every chat when
     * it is `null`: a sync that asks for reactions again, or a gap in which they may have changed.
     */
    internal fun forgetCarried(chatId: ChatId? = null) {
        synchronized(carriedLock) {
            carriedGeneration++
            if (chatId == null) carried.clear() else carried.remove(chatId)
        }
    }

    /**
     * Reads the reactions of the [messageIds] not yet carried, and marks them carried once stored.
     * The transcript asks for its newest window on every resume, and only a forget (the app going
     * to the background, a reconnect, a sync that asks again) lets the same ids be read twice.
     */
    override suspend fun refreshReactions(chatId: ChatId, messageIds: List<Long>): Result<Unit> {
        val (wanted, generation) = synchronized(carriedLock) {
            val held = carried[chatId]
            (if (held == null) messageIds else messageIds.filterNot { it in held }) to carriedGeneration
        }
        if (wanted.isEmpty()) return Result.success(Unit)
        val summaries = messagingController.getReactionSummariesByIds(chatId, wanted)
            .getOrElse { return Result.failure(it) }
        // Persisted and published as one batch: a write and an overlay update per message would
        // re-page and re-map the open transcript once per message in the window.
        val confirmed = summaries.map { summary ->
            val state = snapshot(chatId, summary.messageId)
            state.applySummary(summary.reactions.map { it.toSummaryEntry() })
            state.confirmedSummary(summary.messageId)
        }
        persist(chatId, confirmed)
        localVersion.update { it + 1 }
        synchronized(carriedLock) {
            if (carriedGeneration == generation) carried.getOrPut(chatId) { HashSet() }.addAll(wanted)
        }
        return Result.success(Unit)
    }

    override suspend fun getReactorsPage(
        chatId: ChatId,
        messageId: Long,
        emoji: String,
        token: PagingToken?,
        limit: Int,
    ): Result<ReactorsPage> =
        messagingController.getReactors(
            chatId,
            messageId,
            Emoji(emoji),
            QueryOptions(token = token, limit = limit),
        )

    /** Drops all in-memory reaction state (pending taps, in-flight calls, confirmed cache). */
    fun clearAll() {
        liveStates.clear()
        localVersion.value = 0
        forgetCarried()
    }

    /**
     * Sends [call], settles it against [state], persists confirmed state on success, reports a
     * non-silent failure on [reactionErrors], and loops once more if settling produced a coalesced follow-up call — the same shape as the iOS
     * reference's tap → send → respond cycle. Returns the result of [call] itself.
     */
    private suspend fun sendCall(chatId: ChatId, messageId: Long, state: ReactionState, call: ReactionCall): ReactionResult {
        val result = performCall(chatId, messageId, call)
        val (followUp, error) = state.respond(call.emoji, result)
        if (result is ReactionResult.Ok) {
            persist(chatId, messageId, state)
        }
        localVersion.update { it + 1 }
        error?.let { _reactionErrors.emit(it) }
        if (followUp != null) sendCall(chatId, messageId, state, followUp)
        return result
    }

    private suspend fun performCall(chatId: ChatId, messageId: Long, call: ReactionCall): ReactionResult {
        val emoji = Emoji(call.emoji)
        val result = when (call.op) {
            ReactionCall.Op.ADD -> messagingController.addReaction(chatId, messageId, emoji)
            ReactionCall.Op.REMOVE -> messagingController.removeReaction(chatId, messageId, emoji)
        }
        return result.fold(
            onSuccess = { reaction ->
                ReactionResult.Ok(
                    count = reaction.count,
                    selfReacted = reaction.selfReactor != null,
                    version = reaction.version,
                    selfReactedAt = reaction.selfReactor?.reactedAt,
                )
            },
            onFailure = { error -> ReactionResult.Failed(failureOf(call.op, error)) },
        )
    }

    private fun failureOf(op: ReactionCall.Op, error: Throwable): ReactionFailure = when (op) {
        ReactionCall.Op.ADD -> when (error) {
            is AddReactionError.Denied -> ReactionFailure.DENIED
            is AddReactionError.MessageNotFound -> ReactionFailure.MESSAGE_NOT_FOUND
            is AddReactionError.CannotReact -> ReactionFailure.CANNOT_REACT
            is AddReactionError.TooManyReactionTypes -> ReactionFailure.TOO_MANY_REACTION_TYPES
            else -> ReactionFailure.NETWORK
        }
        ReactionCall.Op.REMOVE -> when (error) {
            is RemoveReactionError.Denied -> ReactionFailure.DENIED
            is RemoveReactionError.MessageNotFound -> ReactionFailure.MESSAGE_NOT_FOUND
            is RemoveReactionError.CannotRemoveBoosted -> ReactionFailure.CANNOT_REMOVE_BOOSTED
            else -> ReactionFailure.NETWORK
        }
    }

    /**
     * Gets or creates the message's [ReactionState] and folds in the latest confirmed overlay.
     *
     * A freshly-created state is first seeded from Room: after a relaunch the confirmed reactions
     * for a message this device already knew about live only on disk, not in [ChatStateHolder] —
     * without this, the first tap on an emoji the user already reacted with would compute an ADD
     * instead of a REMOVE. Only done once per message (the `getOrPut` below only runs the seed
     * block when creating), since after that [ChatStateHolder]'s overlay (kept current by
     * [EventStreamDelegate] and [refreshReactions]) is the live source of truth.
     */
    private suspend fun snapshot(chatId: ChatId, messageId: Long): ReactionState {
        val chatStates = liveStates.getOrPut(chatId) { mutableMapOf() }
        val state = chatStates[messageId] ?: ReactionState().also { fresh ->
            messageDataSource.getMessage(chatId, messageId)?.reactions?.let { summary ->
                fresh.applySummary(summary.reactions.map { it.toSummaryEntry() })
            }
            chatStates[messageId] = fresh
        }
        stateHolder.current.reactionOverlays[chatId]?.get(messageId)?.let { summary ->
            state.applySummary(summary.reactions.map { it.toSummaryEntry() })
        }
        return state
    }

    /** Persists [state]'s confirmed side and mirrors it into [ChatStateHolder.state]'s overlay. */
    private suspend fun persist(chatId: ChatId, messageId: Long, state: ReactionState) {
        val summary = state.confirmedSummary(messageId)
        messageDataSource.mergeReactions(chatId, messageId, summary)
        publish(chatId, listOf(summary))
    }

    /** [persist] for a batch: one Room transaction and one overlay update for all of [summaries]. */
    private suspend fun persist(chatId: ChatId, summaries: List<ReactionSummary>) {
        if (summaries.isEmpty()) return
        messageDataSource.mergeReactions(chatId, summaries)
        publish(chatId, summaries)
    }

    private fun publish(chatId: ChatId, summaries: List<ReactionSummary>) {
        stateHolder.update { current ->
            val chatOverlays = (current.reactionOverlays[chatId] ?: emptyMap()) +
                summaries.associateBy { it.messageId }
            current.copy(reactionOverlays = current.reactionOverlays + (chatId to chatOverlays))
        }
    }

    private fun ReactionState.confirmedSummary(messageId: Long): ReactionSummary {
        val selfId = userManager.accountId
        return ReactionSummary(
            messageId = messageId,
            reactions = summaryEntries.map { it.toEmojiReaction(selfId) },
        )
    }

    private fun EmojiReaction.toSummaryEntry(): ReactionState.SummaryEntry = ReactionState.SummaryEntry(
        emoji = emoji.value,
        count = count,
        selfReacted = selfReactor != null,
        version = version,
        selfReactedAt = selfReactor?.reactedAt,
        boost = boostCents,
        selfBoost = selfReactor?.boostCents ?: 0,
    )

    private fun ReactionState.SummaryEntry.toEmojiReaction(selfId: ID?): EmojiReaction = EmojiReaction(
        emoji = Emoji(emoji),
        count = count,
        selfReactor = if (selfReacted && selfId != null) {
            Reactor(userId = selfId, reactedAt = selfReactedAt ?: Clock.System.now(), version = version, boostCents = selfBoost)
        } else {
            null
        },
        sampleReactors = emptyList(),
        version = version,
        boostCents = boost,
    )
}
