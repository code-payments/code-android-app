package com.flipcash.shared.chat

import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ReactionSummary
import com.flipcash.shared.chat.internal.UnreadBasis
import com.getcode.opencode.model.core.ID
import kotlin.time.Instant

data class ChatState(
    // Null until the feed has been read from the database once, so an empty list means "no
    // chats" and never "not read yet".
    val feed: List<ChatMetadata>? = null,
    // The unread stamp on the message each chat's READ pointer names, keyed by chat and that
    // message's id, read alongside [feed] so a row can count its unread messages. A chat whose
    // pointed-at message isn't stored is absent.
    val readStamps: Map<Pair<ChatId, Long>, Long> = emptyMap(),
    /** Chats whose unread check can't read the preview; see [UnreadBasis]. Absent for every other chat. */
    val unreadBases: Map<ChatId, UnreadBasis> = emptyMap(),
    // The same stamps fetched from the server for pointed-at messages the device doesn't store,
    // held for the session and never written to the message table: a lone message there would read
    // as part of the transcript. [readStamps] wins where both hold a key.
    val fetchedReadStamps: Map<Pair<ChatId, Long>, Long> = emptyMap(),
    val typingIndicators: Map<ChatId, Set<ActiveTypist>> = emptyMap(),
    val reactionOverlays: Map<ChatId, Map<Long, ReactionSummary>> = emptyMap(),
    val feedSyncState: FeedSyncState = FeedSyncState.Idle,
    val activeChat: ChatId? = null,
    // The chats the viewer archived, read in the same combine that builds [feed] so the feed and
    // the archive set always change together. `feed` and `archivedFeed` split on it.
    val archived: Set<ChatId> = emptySet(),
    // The chats the viewer marked as unread, read in that same combine for the same reason.
    val markedUnread: Set<ChatId> = emptySet(),
)

data class ChatSummary(
    val metadata: ChatMetadata,
    /** Messages past the viewer's READ pointer: 0 when read, null when unread with no number to show (a dot). */
    val unreadCount: Int?,
    /** The viewer marked the chat as unread. Kept apart from [unreadCount], which stays the real count. */
    val markedUnread: Boolean = false,
) {
    /**
     * Unread messages or a mark. The one test every unread count uses (the Chats tab badge, the
     * Unread chip, Read All), so a marked chat counts once wherever it counts.
     */
    val isUnread: Boolean
        get() = unreadCount != 0 || markedUnread
}

data class ActiveTypist(
    val userId: ID,
    val since: Instant,
    /**
     * Their message has arrived and is on its way into the transcript. They stay listed briefly, so
     * the transcript's dots hold until the message is there to grow out of them.
     */
    val arrived: Boolean = false,
)

enum class FeedSyncState {
    Idle,
    Syncing,
    Synced,
    Error,
}
