package com.flipcash.app.tipping.internal.search

import com.flipcash.shared.chat.ui.ConversationReference
import com.getcode.opencode.model.core.ID

/** A chat the query names: by its name (then [person] is null), or by someone in it. */
internal data class ChatResult(
    val chat: ConversationReference,
    /** The name or @handle that matched, when the chat's own name didn't. */
    val person: String?,
    val personMatch: Span?,
)

internal data class MessageResult(
    val chat: ConversationReference,
    val hit: MessageHit,
    val snippet: Snippet,
)

/**
 * What an open search with a query shows in place of the list. [query] is the text as typed: the
 * no-results title quotes it.
 */
internal data class SearchResults(
    val query: String,
    val chats: List<ChatResult>,
    val messages: List<MessageResult>,
    /** The stored messages are read and scanned for exactly [query]. */
    val isSettled: Boolean,
) {
    val isEmpty: Boolean get() = chats.isEmpty() && messages.isEmpty()

    /** Only a settled search can say nothing matched; before that, the chats found so far show. */
    val showsNoResults: Boolean get() = isSettled && isEmpty
}

/**
 * The results of [state] over the [listed] chats, or null when there is nothing to filter: no
 * search open, or a blank query, which shows the list as it was.
 */
internal fun searchResults(
    state: GroupListSearchModel.State,
    listed: List<ConversationReference>,
    viewerId: ID?,
): SearchResults? {
    val query = state.normalizedQuery ?: return null
    if (!state.isSearching) return null
    val data = state.data
    val senders = data?.messages?.let { GroupListSearch.senders(it) }.orEmpty()

    val chats = GroupListSearch.chats(
        listed = listed,
        query = query,
        name = { it.name },
        people = { chat ->
            if (data == null) emptyList()
            else GroupListSearch.people(
                members = data.members[chat.chatId].orEmpty(),
                viewerId = viewerId,
                senders = senders[chat.chatId].orEmpty(),
                knownName = data.knownName,
            )
        },
    ).map { ChatResult(it.chat, it.person, GroupListSearch.match(it.person, query)) }

    val byId = listed.associateBy { it.chatId }
    // No messages read (not yet, or the read failed): nothing to list, and nothing settles.
    val messages = if (data == null || data.messages == null) emptyList() else {
        GroupListSearch.listedHits(state.visibleHits, byId.keys).mapNotNull { hit ->
            val chat = byId[hit.chatId] ?: return@mapNotNull null
            val members = data.members[hit.chatId].orEmpty()
            MessageResult(
                chat = chat,
                hit = hit,
                snippet = GroupListSearch.snippet(
                    hit = hit,
                    isGroup = chat.isGroup,
                    viewerId = viewerId,
                    memberName = { id -> members.firstOrNull { it.userId == id }?.userProfile?.displayName },
                    knownName = data.knownName,
                    query = query,
                ),
            )
        }
    }
    return SearchResults(state.query, chats, messages, state.isSettled)
}
