package com.flipcash.shared.chat.internal

import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.ChatState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ChatStateHolder @Inject constructor() {
    private val _state = MutableStateFlow(ChatState())
    val state: StateFlow<ChatState> = _state.asStateFlow()
    val current: ChatState get() = _state.value

    fun update(transform: (ChatState) -> ChatState) {
        _state.update(transform)
    }

    /**
     * Each chat's newest event sequence as last heard from the feed, the stream or a delta. Held
     * apart from [state] so a stream event does not rebuild everything that observes it.
     */
    internal val heads = HeldHeads()

    /**
     * Which incoming cash earns a receive bill. Its seen set lasts for the process, so [reset] ends
     * the watch (the active chat goes with the state) and keeps what was seen.
     */
    internal val billGate = ReceiveBillGate()

    fun reset() {
        _state.value = ChatState()
        heads.clear()
        billGate.setActiveChat(null)
    }
}

/**
 * The newest event sequence heard for each chat, which says whether opening it needs a message
 * call. Only ever raised for a chat, and only by a reading made since the last [clear]: a feed
 * read that started before a clear carries a generation [record] refuses, so a head from before
 * the stream went away is never taken for one heard while it was up.
 */
internal class HeldHeads {
    private val lock = Any()
    private val heads = HashMap<ChatId, Long>()
    private var generation = 0L

    /** The generation a reading started now records under. */
    val currentGeneration: Long get() = synchronized(lock) { generation }

    fun record(chatId: ChatId, sequence: Long, generation: Long) = synchronized(lock) {
        if (generation != this.generation) return@synchronized
        val held = heads[chatId]
        if (held == null || sequence > held) heads[chatId] = sequence
    }

    /**
     * Raises a head already held for [chatId] to [sequence], and holds none where none is held.
     * For a stream event, which says the head is at least [sequence] but, heard after a clear, not
     * that nothing above it was missed while the stream was down.
     */
    fun raise(chatId: ChatId, sequence: Long) = synchronized(lock) {
        val held = heads[chatId] ?: return@synchronized
        if (sequence > held) heads[chatId] = sequence
    }

    operator fun get(chatId: ChatId): Long? = synchronized(lock) { heads[chatId] }

    /** Forgets [chatId]'s head until a reading made after this raises it again. */
    fun forget(chatId: ChatId) = synchronized(lock) { heads.remove(chatId) }

    /** Forgets every head; a reading started before this records nothing. */
    fun clear() = synchronized(lock) {
        heads.clear()
        generation++
    }
}
