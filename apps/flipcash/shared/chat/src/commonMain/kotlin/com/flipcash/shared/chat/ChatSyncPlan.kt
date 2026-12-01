package com.flipcash.shared.chat

/** What asks for the chat on screen to be brought up to date. */
enum class ChatSyncTrigger {
    /** The transcript opened. */
    Open,

    /** The app came back to the foreground with the transcript open. */
    Resume,

    /** The event stream reconnected with the transcript open. */
    Reconnect,
}

/** The message call a sync of one chat makes. */
sealed interface ChatMessageCall {
    /** GetMessages for the newest page. Only for a chat whose cursor is 0, which was never loaded. */
    data object NewestPage : ChatMessageCall

    /** GetDelta from [after], the chat's stored cursor. */
    data class Delta(val after: Long) : ChatMessageCall

    /** No message call: the stored transcript is current. */
    data object None : ChatMessageCall
}

/**
 * How a sync of the chat on screen brings its stored transcript current.
 *
 * [refreshReactions] says whether the newest stored messages' reactions are read again. Reactions
 * change without advancing the chat's event log, so neither the cursor nor GetDelta sees them; a
 * newest page carries each message's reactions as of the read, so it needs no second read.
 */
data class ChatSyncPlan(val call: ChatMessageCall, val refreshReactions: Boolean)

/**
 * The shared chat-open-sync rule, the `sync` cases of `test-vectors/chat_open_sync.json`.
 *
 * @param cursor the chat's stored event-log cursor; 0 means it was never loaded.
 * @param feedHead the chat's newest event sequence as held from the feed or the stream, or `null`
 *   when nothing is held for it.
 */
fun planChatSync(trigger: ChatSyncTrigger, cursor: Long, feedHead: Long?): ChatSyncPlan = when {
    cursor <= 0 -> ChatSyncPlan(ChatMessageCall.NewestPage, refreshReactions = false)
    // Only an open trusts the held head. A resume or a reconnect follows a stretch in which the
    // stream may have missed events, so the head held from before it proves nothing.
    trigger == ChatSyncTrigger.Open && feedHead != null && feedHead <= cursor ->
        ChatSyncPlan(ChatMessageCall.None, refreshReactions = true)
    else -> ChatSyncPlan(ChatMessageCall.Delta(after = cursor), refreshReactions = true)
}
