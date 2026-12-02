package com.flipcash.shared.chat

import com.flipcash.services.models.chat.ChatId
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Mark as Read, Mark as Unread and Read All, for the chat list. Marks go through
 * [ChatMarkedUnreadStore]; READ goes through the coordinator: [ChatCoordinator.markAsRead] for one
 * chat, [ChatCoordinator.markChatsAsRead] when several move together. Mark as Unread sends nothing.
 */
class ChatReadActions internal constructor(
    private val marks: ChatMarkedUnreadStore,
    private val advanceRead: suspend (ChatId) -> Unit,
    private val advanceReads: suspend (List<ChatId>) -> Unit,
) {

    @Inject
    constructor(coordinator: ChatCoordinator, marks: ChatMarkedUnreadStore) :
        this(
            marks = marks,
            advanceRead = { chatId -> coordinator.markAsRead(chatId) },
            advanceReads = { chatIds -> coordinator.markChatsAsRead(chatIds) },
        )

    suspend fun markUnread(chatId: ChatId) = marks.mark(chatId)

    suspend fun markRead(chat: ChatSummary) {
        val change = chat.markReadChange()
        if (change.clearMark) marks.clear(chat.metadata.chatId)
        if (change.advance) advanceRead(chat.metadata.chatId)
    }

    /** Applies the read toggle to [chats]: [ChatReadToggle.MarkRead] if any is unread. */
    suspend fun toggle(chats: List<ChatSummary>): ChatReadToggle {
        val toggle = bulkReadToggle(chats.map { it.isUnread })
        when (toggle) {
            ChatReadToggle.MarkRead -> {
                val changes = chats.map { it.metadata.chatId to it.markReadChange() }
                coroutineScope {
                    changes.filter { (_, change) -> change.clearMark }
                        .forEach { (chatId, _) -> launch { marks.clear(chatId) } }
                }
                advanceAll(changes.filter { (_, change) -> change.advance }.map { (chatId, _) -> chatId })
            }
            ChatReadToggle.MarkUnread -> coroutineScope {
                chats.forEach { chat -> launch { markUnread(chat.metadata.chatId) } }
            }
        }
        return toggle
    }

    /** Read All over [main], the main list. Returns what it did. */
    suspend fun readAll(main: List<ChatSummary>): ChatReadAllPlan {
        val plan = readAllPlan(main)
        marks.clear(plan.clearMarks)
        advanceAll(plan.advance)
        return plan
    }

    private suspend fun advanceAll(chatIds: List<ChatId>) {
        if (chatIds.isNotEmpty()) advanceReads(chatIds)
    }
}
