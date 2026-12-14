@file:OptIn(ExperimentalPagingApi::class)

package com.flipcash.shared.chat

import androidx.paging.ExperimentalPagingApi
import androidx.paging.PagingData
import com.flipcash.app.core.contacts.DeviceContact
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ClientMessageId
import com.flipcash.services.models.chat.InviteParameters
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.Pin
import com.flipcash.services.models.chat.PinSummary
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatterSample
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.EditChatParameters
import com.flipcash.services.models.chat.IdempotencyKey
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.MessagePointer
import com.flipcash.services.models.PagingToken
import com.flipcash.services.models.chat.MuteState
import com.flipcash.services.models.chat.ReactionSummary
import com.flipcash.services.models.chat.StartChatParameters
import com.flipcash.services.models.chat.TypingState
import com.flipcash.services.repository.ReactorsPage
import com.flipcash.shared.chat.link.OutgoingLinkPreview
import com.flipcash.shared.chat.media.ChatMediaSending
import com.flipcash.shared.chat.reactions.ReactionError
import com.flipcash.shared.chat.reactions.ReactionPill
import com.flipcash.shared.chat.reactions.SelfReaction
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** The main and archived lists from one read of the feed. See [FeedOperations.feedWithArchived]. */
data class ChatFeeds(val main: List<ChatSummary>, val archived: List<ChatSummary>)

/**
 * Feed-level operations: observing the conversation list and its unread state.
 *
 * Implemented by [com.flipcash.shared.chat.internal.delegates.FeedSyncDelegate].
 */
interface FeedOperations {
    /**
     * Reactive list of conversations of any of [chatTypes], sorted by last activity.
     *
     * Several types at once because a group and a DM share one list on screen; asking for one
     * type is still the common case and reads the same as it did.
     */
    fun feed(vararg chatTypes: ChatType): Flow<List<ChatSummary>>

    /**
     * What [feed] would emit right now, or null while it would emit nothing yet. Lets a screen
     * built after the feed is ready draw it on its first frame instead of waiting for a collector.
     */
    fun currentFeed(vararg chatTypes: ChatType): List<ChatSummary>?

    /** Emits the number of conversations of any of [chatTypes] that have unread messages. */
    fun observeUnreadConversations(vararg chatTypes: ChatType): Flow<Int>

    /**
     * [feed]'s counterpart: the same rows for the chats the viewer archived, newest first. Emits
     * nothing until the list is known, like [feed].
     */
    fun archivedFeed(vararg chatTypes: ChatType): Flow<List<ChatSummary>>

    /** [currentFeed]'s counterpart for archived chats. */
    fun currentArchivedFeed(vararg chatTypes: ChatType): List<ChatSummary>?

    /**
     * [feed] and [archivedFeed] read from one state, for a screen that draws both. Collecting the
     * two separately can pair a new main list with a stale archived one: archiving the last main
     * chat would briefly show both empty. Emits only when either list changes.
     */
    fun feedWithArchived(vararg chatTypes: ChatType): Flow<ChatFeeds>

    /** [feedWithArchived]'s current value, or null while it would emit nothing yet. */
    fun currentFeedWithArchived(vararg chatTypes: ChatType): ChatFeeds?

    /**
     * The same conversations as [feed], paged.
     *
     * Room is the page source and [com.flipcash.app.persistence.sources.mediator.ChatFeedRemoteMediator]
     * fetches more when the local rows run out, so the list is not bounded by what one sync put in
     * memory. Unlike [feed] it does not read [ChatState.feed], so the two can be collected at once
     * without one starving the other.
     */
    fun feedPaged(vararg chatTypes: ChatType): Flow<PagingData<ChatSummary>>

    /** Triggers a server-side feed sync. Safe to call redundantly. */
    fun refreshFeed()

    /**
     * Locally sets [chatId]'s hidden flag so it drops out of / returns to the feed immediately
     * (optimistic — e.g. right after blocking or unblocking the other member), without waiting for
     * the next server sync.
     */
    suspend fun setChatHidden(chatId: ChatId, hidden: Boolean)
}

/**
 * Ephemeral real-time observations derived from the server event stream.
 *
 * Typing indicators and reaction overlays are held in memory only — they are
 * not persisted to Room.
 *
 * Implemented by [com.flipcash.shared.chat.internal.delegates.EventStreamDelegate].
 */
interface EventStreamOperations {
    /** Emits the set of users currently typing in [chatId]. */
    fun observeTypingIndicators(chatId: ChatId): Flow<Set<ActiveTypist>>

    /** Emits the current reaction summary for a specific message, or `null` if none. */
    fun observeReactions(chatId: ChatId, messageId: Long): Flow<ReactionSummary?>

    /**
     * Whether the Archived screen is on screen. While it is, or while a group the server holds as
     * archived is open, the event stream also carries archived groups.
     */
    fun setArchiveVisible(visible: Boolean)
}

/**
 * One message's reactions as the transcript draws them: pills already in display order, and which
 * of them the viewer is shown reacting with — the pending tap, if one has not settled yet,
 * otherwise the confirmed state.
 */
data class MessageReactions(
    val pills: List<ReactionPill>,
    val selfReactions: List<SelfReaction>,
) {
    companion object {
        /**
         * Builds [MessageReactions] straight from a persisted [ReactionSummary] — no pending taps,
         * no in-flight calls. This is the ViewModel's fallback for a message
         * [ReactionOperations.observeChatReactions] has no live override for: apply this to
         * [com.flipcash.services.models.chat.ChatMessage.reactions] and let a live override, when
         * present, win. Goes through [com.flipcash.shared.chat.reactions.ReactionState] so the
         * count-0-tombstone filtering and pill ordering match the live path exactly.
         */
        fun from(summary: ReactionSummary?): MessageReactions {
            val state = com.flipcash.shared.chat.reactions.ReactionState()
            summary?.let {
                state.applySummary(
                    it.reactions.map { reaction ->
                        com.flipcash.shared.chat.reactions.ReactionState.SummaryEntry(
                            emoji = reaction.emoji.value,
                            count = reaction.count,
                            selfReacted = reaction.selfReactor != null,
                            version = reaction.version,
                            selfReactedAt = reaction.selfReactor?.reactedAt,
                            boost = reaction.boostCents,
                            selfBoost = reaction.selfReactor?.boostCents ?: 0,
                        )
                    },
                )
            }
            return MessageReactions(pills = state.pills, selfReactions = state.selfReactions)
        }
    }
}

/**
 * Reaction taps and lookups for a single message: toggling, refreshing confirmed state from the
 * server, and paging the "who reacted" sheet.
 *
 * Implemented by [com.flipcash.shared.chat.internal.delegates.ReactionsDelegate].
 */
interface ReactionOperations {
    /**
     * Reactive **live overrides** for reactions in [chatId], keyed by message id — not one entry
     * per message in the chat. A message appears here once this device has a pending tap, an
     * in-flight call, or a confirmed overlay for it (an [EventStreamOperations] reaction update, or
     * an explicit [refreshReactions]); a message whose reactions have only ever been seen via a
     * paged Room read, or attached to a server-fetched [com.flipcash.services.models.chat.ChatMessage],
     * is absent from this map even though it may well have reactions.
     *
     * The **ViewModel is responsible for completeness**: for a message missing from this map, fall
     * back to [MessageReactions.from] applied to that message's own
     * [com.flipcash.services.models.chat.ChatMessage.reactions] (the Room-decoded confirmed
     * summary), and let an entry here win when both exist. This works because a write to
     * `reactions_json` (a merge, or a plain message upsert that carries a summary) goes through
     * Room, and Room invalidates the `chat_messages` `PagingSource` on any write to that table, so
     * the paged message list already re-emits with the fresh summary — no separate signal needed
     * for the Room-only case.
     */
    fun observeChatReactions(chatId: ChatId): Flow<Map<Long, MessageReactions>>

    /**
     * Flips the viewer's reaction to [emoji] on [messageId] and sends the resulting add or remove
     * to the server, coalescing a follow-up tap made before the first call answers into one more
     * call rather than a queue of them. A tap while a call for the same emoji is already in flight
     * is recorded and sent once that call answers, without another call now.
     *
     * Optimistic: [observeChatReactions] reflects the tap immediately. A successful add records
     * [emoji] to the recents ranking; a remove does not. A failure rolls the pill back and, unless
     * the failure is [com.flipcash.shared.chat.reactions.ReactionFailure.MESSAGE_NOT_FOUND] or
     * [com.flipcash.shared.chat.reactions.ReactionFailure.CANNOT_REACT] (both silent — the message
     * or the viewer's standing in the chat has moved on since the tap), is also reported on
     * [reactionErrors].
     */
    suspend fun toggleReaction(chatId: ChatId, messageId: Long, emoji: String)

    /** Reaction failures the user should be told about, for a snackbar or similar. */
    val reactionErrors: SharedFlow<ReactionError>

    /**
     * Fetches confirmed reaction summaries for [messageIds] from the server and merges them into
     * both the persisted store and [observeChatReactions] — for a page of messages that just
     * entered view without one already arriving via the event stream or the initial load.
     *
     * Skips ids already read since the app last went to the background, the stream last came back
     * after a gap, or an open's sync last asked for this chat's reactions, including ids a newest
     * page carried: the stream keeps them current.
     */
    suspend fun refreshReactions(chatId: ChatId, messageIds: List<Long>): Result<Unit>

    /**
     * Reads the reactions on the chat's newest persisted messages, for a caller that knows the
     * chat is about to open: started at the row tap, the read returns before the transcript's
     * first frame instead of popping reactions in after it.
     */
    suspend fun refreshNewestReactions(chatId: ChatId) = Unit

    /**
     * One page of the users who reacted to [messageId] with [emoji], for the "who reacted" sheet.
     * [limit] defaults to the reactors sheet's own page size (decision 4), not the
     * general-purpose [com.flipcash.services.models.QueryOptions] default.
     */
    suspend fun getReactorsPage(
        chatId: ChatId,
        messageId: Long,
        emoji: String,
        token: PagingToken? = null,
        limit: Int = REACTORS_PAGE_SIZE,
    ): Result<ReactorsPage>

    companion object {
        const val REACTORS_PAGE_SIZE = 50
    }
}

/**
 * Resolves the [ChatId] of a DM from its participants, independent of any single
 * conversation. Two ways to arrive at an id:
 *
 * - **Derive** ([generateChatId]) — compute the canonical DM id from the
 *   participants alone. Deterministic and order-independent, so either user
 *   reaches the same id without a prior lookup, matching the server's
 *   `MustDeriveDmChatID`. Works even before a chat has been initialized.
 * - **Look up** ([getChatId]) — return the id of an *already-initialized* DM
 *   from local persistence, failing with [NoDmChatInitializedException] if none
 *   exists yet.
 *
 * Only tip DMs are derivable client-side: derivation needs the counterparty's
 * `UserId`, which the client has for a tip target but not for a phone [contact]
 * (`FlipcashContact` carries no user id). Contact DMs don't need it anyway — the
 * server pre-derives their id and delivers it via `GetFlipcashContacts`, so a
 * contact's id is always resolved through [getChatId], never derived.
 *
 * Implemented by [com.flipcash.shared.chat.internal.delegates.DmChatResolverDelegate].
 */
interface DmChatResolver {
    /** Derives the canonical TIP_DM [ChatId] between the current user and [userId]. */
    suspend fun generateChatId(userId: ID): Result<ChatId>

    /** Resolves the [ChatId] for an existing DM with [contact]. */
    suspend fun getChatId(contact: DeviceContact): Result<ChatId>

    /** Resolves the [ChatId] for an existing DM with [userId] (tip chat). */
    suspend fun getChatId(userId: ID): Result<ChatId>
}

/**
 * Per-chat messaging operations: sending, receiving, and read receipts.
 *
 * All methods target a single conversation identified by [ChatId]. Resolving
 * *which* [ChatId] to operate on is [DmChatResolver]'s job.
 *
 * Implemented by [com.flipcash.shared.chat.internal.delegates.MessagingDelegate].
 */
interface MessagingOperations {
    /**
     * Returns the other member of a DM (fetching from the server and persisting
     * if not cached locally), or `null` if it can't be resolved. Chat-type
     * agnostic — the returned [ChatMember] carries the counterparty's
     * [com.flipcash.services.models.UserProfile] (display name, avatar) for
     * rendering a sender without a phone contact.
     */
    suspend fun getOtherMember(chatId: ChatId): ChatMember?

    /** Returns the E.164 phone number of the other member in a DM, or `null` if unknown. */
    suspend fun getOtherMemberE164(chatId: ChatId): String?

    /** Marks [chatId] as the currently-viewed chat (used to suppress notifications). */
    fun setActiveChatId(chatId: ChatId?)

    /**
     * Releases [chatId] as the currently-viewed chat, if it still is. A null [chatId] releases
     * nothing.
     *
     * The conditional is the point. A chat screen claims the active chat on open and releases it
     * on teardown, but the two do not interleave in that order when one chat is opened directly
     * from another: both entries are alive at once and the outgoing one is disposed after the
     * incoming one has already claimed the chat. Clearing unconditionally there would clear the
     * chat the user is looking at, and every push for it would notify.
     */
    fun clearActiveChat(chatId: ChatId?)

    /**
     * Says whether a full-screen destination (a profile, an amount screen, another route) covers
     * [chatId]'s conversation. The chat stays the active chat underneath, but a received bill must
     * not be offered for payments that arrive while it is out of sight, so a cover ends the watch
     * that decides it. Sheets, dialogs and menus are not covers and are not reported here.
     */
    fun setChatCovered(chatId: ChatId, covered: Boolean) {}

    /** Returns `true` if [chatId] is the currently-viewed chat. */
    fun isActiveChat(chatId: ChatId): Boolean

    /** Cancels any pending system notifications for [chatId]. */
    fun dismissNotifications(chatId: ChatId)

    /** Observes all messages in [chatId] as a flat list. */
    fun observeMessages(chatId: ChatId): Flow<List<ChatMessage>>

    /** Observes messages in [chatId] via Paging 3, with remote-mediated page loads. */
    fun observeMessagesPaged(chatId: ChatId): Flow<PagingData<ChatMessage>>

    /**
     * The stored message [messageId] in [chatId], or `null` if this device has never stored it.
     *
     * A local read only. A reply citing a message from before this device's history resolves to
     * `null`, which the transcript renders as a reply with no citation rather than as an error.
     */
    suspend fun getMessage(chatId: ChatId, messageId: Long): ChatMessage?

    /**
     * How far back [messageId] sits from the newest message in [chatId], or `null` when this
     * device has not stored it. Bounds the walk that scrolls a quote's citation into view.
     */
    suspend fun distanceFromNewest(chatId: ChatId, messageId: Long): Int?

    /**
     * Stores the history of [chatId] back through [messageId], fetching older pages from the
     * server until one reaches it. True once [messageId] is stored, false if the server has no
     * such message or the walk gave up.
     *
     * Pages from the oldest stored message rather than fetching [messageId] alone: the transcript
     * pages older history from its last loaded row, so a lone message stored past a gap would leave
     * the gap unfilled and its distance from the newest message undercounted. A message link to
     * old history is the caller.
     */
    suspend fun loadHistoryThrough(chatId: ChatId, messageId: Long): Boolean

    /**
     * Where the "N unread" divider sits in [chatId], read from the viewer's stored READ pointer.
     * [UnreadBoundary.None] when the viewer's own member row is not stored or nothing inbound is
     * unread. Read once per visit: later pointer writes must not move it.
     */
    suspend fun resolveUnreadBoundary(chatId: ChatId): UnreadBoundary

    /**
     * How many inbound messages in [chatId] sit past the viewer's stored READ pointer, live — the
     * jump-to-bottom badge. Read from the same pointer the read reporter advances and counted with
     * the divider's own query, so the two cannot disagree. 0 when the divider would resolve to
     * [UnreadBoundary.None] for want of a pointer, which includes a viewer outside the group.
     */
    fun observeUnreadBelow(chatId: ChatId): Flow<Int>

    /**
     * The newest inbound, non-deleted message id stored in [chatId], or `null` when there is none.
     * Read when a chat opens: inbound messages past it are the ones that arrived after the open.
     * Suspends until the account and the database are ready, so `null` only ever means "ready, and none".
     */
    suspend fun newestInboundId(chatId: ChatId): Long?

    /**
     * The viewer's stored READ pointer in [chatId], or `null` when their member row is not stored.
     * Read with [newestInboundId] when a chat opens: history older than the pointer is not an
     * arrival even when it loads after the open. Suspends until the account and database are ready.
     */
    suspend fun selfReadPointer(chatId: ChatId): Long?

    /**
     * How many inbound, non-deleted messages in [chatId] sit past [afterId], live, whatever the
     * read pointer says. [afterId] below every stored id counts them all.
     */
    fun observeInboundAfter(chatId: ChatId, afterId: Long): Flow<Int>

    /** How many stored messages in [chatId] sit past [messageId]. Bounds the walk to the unread divider. */
    suspend fun countMessagesAfter(chatId: ChatId, messageId: Long): Int

    /** Observes the member list for [chatId]. */
    fun observeMembers(chatId: ChatId): Flow<List<ChatMember>>

    /**
     * One chat's metadata and this device's membership of it, re-emitted on change, or `null`
     * while the chat is not stored locally.
     *
     * Rebuilt per emission the way the feed builds a summary: the row supplies title, picture,
     * roster summary and rules, the member table supplies the roster subset, and the message table
     * supplies the last message.
     */
    fun observeMetadata(chatId: ChatId): Flow<ChatMembership?>

    /**
     * Fetches [chatId] from the server for a chat this device holds no row for, so a conversation
     * reached by invite link or push tap can render before it has ever been synced.
     *
     * Returns [ChatHydration.Stored] without a round trip when the row is already stored —
     * [observeMetadata] is answering in that case, and a second copy would only race it. A fetch
     * the server answers NOT_FOUND is [ChatHydration.Absent], told apart from any other failure
     * because a chat that does not exist has no transcript to load.
     *
     * Deliberately not persisted. `GetChat` returns the chat, not the caller's relationship to it,
     * and the row's membership column has to be written with something, so storing this would
     * record a guess: `true` opens a group the viewer has not joined, `false` gates a member whose
     * feed has not synced yet. The result carries membership as `null` instead, and the join path
     * writes the row once the server has confirmed it.
     */
    suspend fun hydrateChat(chatId: ChatId): ChatHydration

    /**
     * Rereads a stored group's moderation grants from the server; does nothing for any other chat.
     * A chat stored before the moderation columns existed holds no grant until something else
     * moves, which hides the host's Silence and Remove, so the screen calls this on open. The same
     * read writes the cover when it holds one, as [refreshCover] would. It writes only the grant
     * and cover columns, so it can run alongside [loadMessages].
     */
    suspend fun refreshViewerState(chatId: ChatId)

    /**
     * Every profile this device holds, keyed by user-id hex.
     *
     * The group transcript indexes into this by a bubble's `senderId` to draw a name and avatar.
     * A DM never reads it: its only other participant is already the screen's subject.
     */
    fun observeSenderProfiles(): Flow<Map<String, UserProfile>>

    /**
     * The last read of the profiles [observeSenderProfiles] emits, or null before the first read
     * lands. For a caller that must draw synchronously and would otherwise leave a group preview
     * without its sender's name until the first emission.
     */
    fun currentSenderProfiles(): Map<String, UserProfile>?

    /**
     * Asks for [userId]'s profile if nothing has asked already, for a sender the roster subset
     * does not cover or whose cached profile has no name. Returns immediately; the answer arrives
     * through [observeSenderProfiles].
     */
    fun requestSenderProfile(userId: ID)

    /** Observes the other member's read pointer in [chatId] (for read receipts). */
    fun observeOtherReadPointer(chatId: ChatId): Flow<MessagePointer?>

    /**
     * The id of the oldest stored message in [chatId] that arrived end-to-end encrypted, or `null`
     * when none did. The transcript's Encrypted marker sits above it.
     */
    fun observeOldestEncryptedMessageId(chatId: ChatId): Flow<Long?>

    /**
     * Persists a message the server delivered inside a push payload, without an RPC.
     *
     * Idempotent on `eventSequence`: a copy that is not newer than the stored row is
     * dropped, so re-delivery of the same push and a following [ChatCoordinator.loadMessages]
     * converge on the same transcript.
     */
    suspend fun applyPushedMessage(chatId: ChatId, message: ChatMessage)

    /**
     * The plaintext of an end-to-end encrypted message a push is for, opened on this device, for
     * the notification to show in place of the server's body. The push carries [message], or only
     * [messageId], in which case the message is read from storage or fetched with `GetMessage`.
     *
     * `null` when the message isn't encrypted, isn't text, or can't be opened or fetched: the
     * notification keeps the server's body. Nothing is stored; the push's sync work does that.
     */
    suspend fun openPushedMessage(chatId: ChatId, message: ChatMessage?, messageId: Long?): String?

    /**
     * The end-to-end encrypted message a push is for, opened on this device, with its content in
     * the clear, so the push can be read for what it is (a reply, a mention) and not just shown.
     * Resolves [message] or [messageId] the way [openPushedMessage] does.
     *
     * `null` when the message isn't encrypted or can't be opened or fetched. Nothing is stored.
     */
    suspend fun openPushedChatMessage(chatId: ChatId, message: ChatMessage?, messageId: Long?): ChatMessage?

    /**
     * [messageId] in a chat the viewer belongs to, readable: the stored copy when there is one,
     * otherwise fetched and, if it is end-to-end encrypted, opened on this device. Nothing is stored.
     *
     * Fails with the fetch's error (`GetMessageError.NotFound`, `Denied`). Succeeds with a message
     * that is still sealed when this device can't open it; the caller checks [ChatMessage.encryption].
     */
    suspend fun readMessage(chatId: ChatId, messageId: Long): Result<ChatMessage>

    /**
     * [messageId] as a viewer outside the chat may see it: `GetMessage` in `FULL_OR_REDACTED`, which
     * keeps the sender, timestamp and reactions and swaps a withheld body for a same-shape
     * placeholder, flagged [ChatMessage.redacted]. Nothing is stored: this is for a group whose
     * transcript is withheld, where storing it would put it under the blur.
     */
    suspend fun peekMessage(chatId: ChatId, messageId: Long): Result<ChatMessage>

    /**
     * Every pin in [chatId], most recently pinned first. Each [Pin.message] is readable the way
     * [readMessage] makes it: the stored copy when there is one, otherwise the server's copy,
     * opened on this device if it is end-to-end encrypted. Nothing is stored; a pinned message can
     * be far older than the stored transcript.
     *
     * Pins whose message was deleted come back as tombstones; callers hide them.
     */
    suspend fun getPinnedMessages(chatId: ChatId): Result<PinnedMessages>

    /**
     * Pins [messageId] in [chatId] and returns the chat's updated pin summary. Re-pinning a pinned
     * message is a no-op on the server. Fails with `PinMessageError.TooManyPins` at the server's cap.
     */
    suspend fun pinMessage(chatId: ChatId, messageId: Long): Result<PinSummary>

    /** Unpins [messageId] in [chatId] and returns the chat's updated pin summary. */
    suspend fun unpinMessage(chatId: ChatId, messageId: Long): Result<PinSummary>

    /**
     * Sends a text message to [chatId]. Returns the server-confirmed [ChatMessage].
     *
     * [replyToMessageId] cites a message in the same chat, which wraps the body in
     * [MessageContent.Reply]. It defaults to `null` so a caller with no message to cite — the
     * notification quick-reply replies to a conversation, not to a message — is unchanged.
     *
     * [linkPreview] rides on the text when its url stands in [content] as a whole link, and is
     * dropped otherwise. Its image is waited for after the pending row is written, so the text
     * shows as sending at once; an image that fails to upload sends the preview without it.
     *
     * A `Denied` answer settles the row as denied, with no retry. [retryableIfDenied] settles it as
     * failed instead, so the row offers "Not Delivered. Tap to retry" and a retry asks the server
     * again: the first message of a DM the payer was sent to write, whose permission may be restored.
     */
    suspend fun sendMessage(
        chatId: ChatId,
        content: String,
        replyToMessageId: Long? = null,
        linkPreview: OutgoingLinkPreview? = null,
        retryableIfDenied: Boolean = false,
    ): Result<ChatMessage>

    /**
     * Sends [content] as one attempt, for a send whose caller reports the failure and offers the
     * retry itself: one that doesn't go through leaves no row behind to retry from.
     *
     * A retry passes the same [clientMessageId], so a try whose answer was lost is not sent twice.
     *
     * @return whether the server took it.
     */
    suspend fun postOnce(chatId: ChatId, content: String, clientMessageId: ClientMessageId): Boolean

    /**
     * Whether a DM payment request widget in [chatId] can be sealed right now: encryption policy is
     * on and the peer's public key can be resolved to build a seal.
     */
    suspend fun canSealDm(chatId: ChatId): Boolean = false

    /**
     * Posts the widget for payment request [requestId] to [chatId], once the request exists. A
     * failed send is retried on the same pending row; after the last retry the failure is a
     * [PaymentRequestNotSent] naming that row, so it can be retried again with [retryMessage].
     * The request is never created twice for one post.
     */
    suspend fun sendPaymentRequest(chatId: ChatId, requestId: ID): Result<ChatMessage>

    /** Retries a failed pending message: resets to SENDING and re-sends to the server. */
    suspend fun retryMessage(chatId: ChatId, pendingClientIdHex: String, content: List<MessageContent>): Result<ChatMessage>

    /**
     * Replaces [messageId]'s body with [text], optimistically.
     *
     * The change is visible immediately as a [PendingMutation] over the stored row; the row itself
     * is only written once the server agrees. Returns the server's version of the message.
     */
    suspend fun editMessage(chatId: ChatId, messageId: Long, text: String): Result<ChatMessage>

    /**
     * Deletes [messageId] for everyone, optimistically.
     *
     * "For everyone" is the only delete the wire models — there is no local-only variant to choose
     * between. Same overlay-then-reconcile path as [editMessage].
     */
    suspend fun deleteMessage(chatId: ChatId, messageId: Long): Result<ChatMessage>

    /**
     * Emits the edits and deletes in [chatId] that the server has not answered yet, keyed by
     * message id, for composing over the stored transcript with
     * [applying][com.flipcash.shared.chat.applying].
     */
    fun observePendingMutations(chatId: ChatId): Flow<Map<Long, PendingMutation>>

    /** Advances the local and remote read pointer for [chatId] to [messageId]. */
    suspend fun advanceReadPointer(chatId: ChatId, messageId: Long): Result<Unit>

    /** Marks [chatId] as fully read (advances pointer to the latest message). */
    suspend fun markAsRead(chatId: ChatId): Result<Unit>

    /**
     * Marks each of [chatIds] fully read as [markAsRead] does, with one BatchAdvancePointer call
     * per 100 chats instead of one call per chat. Returns each chat's result; a chat with no
     * message to read is skipped and absent.
     */
    suspend fun markChatsAsRead(chatIds: Collection<ChatId>): Map<ChatId, Result<Unit>>

    /** Notifies the server of the user's typing state in [chatId]. */
    suspend fun notifyTyping(chatId: ChatId, typingState: TypingState): Result<Unit>

    /**
     * Mutes [chatId] for this viewer, [mute] saying until when or indefinitely, and stores the
     * viewer state the server answers with.
     *
     * Not optimistic, unlike the leave: the stored state is versioned, and the version that decides
     * whether a later stream update wins is the server's to mint. Writing a guess at it would
     * either lose to the echo of this very call or shut a genuinely newer update out.
     */
    suspend fun mute(chatId: ChatId, mute: MuteState): Result<Unit>

    /**
     * Clears the mute on [chatId] for this viewer.
     *
     * Its own call rather than a zero-length [mute]: the contract has two mute shapes, a deadline
     * and forever, and neither of them says "not muted".
     */
    suspend fun unmute(chatId: ChatId): Result<Unit>
}

/**
 * Unified facade for the chat subsystem, composing [FeedOperations],
 * [EventStreamOperations], [DmChatResolver], and [MessagingOperations].
 *
 * The concrete implementation is
 * [RealChatCoordinator][com.flipcash.shared.chat.internal.RealChatCoordinator],
 * which delegates each sub-interface to a focused singleton and wires
 * cross-delegate events in its `init` block.
 *
 * @see com.flipcash.shared.chat.internal.RealChatCoordinator
 */
/**
 * Membership of a group chat.
 *
 * Implemented by [com.flipcash.shared.chat.internal.delegates.GroupFeedDelegate].
 */
interface GroupOperations {
    /**
     * Creates a group from [parameters], caching it so it is in the list before the next sync, and
     * returns the chat the server created.
     *
     * [idempotencyKey] is the caller's to mint, once, where the intent to create originates — the
     * server derives the chat's identity from the caller and this key, so the same key retried
     * returns the chat the first attempt created instead of a second chat. Minting it here would
     * make every retry a new chat.
     */
    suspend fun create(
        parameters: StartChatParameters,
        idempotencyKey: IdempotencyKey,
    ): Result<ChatMetadata>

    /**
     * Applies [parameters] to [chatId] and stores the chat the server answers with.
     *
     * A partial update: [EditChatParameters] leaves every unset field alone, so editing the title
     * cannot clear the picture. Requires `ViewerState.Permissions.canEdit`, which is the server's
     * to compute — a caller without it gets `DENIED` rather than a local refusal.
     *
     * The post-edit metadata is persisted from the response rather than refetched, and the
     * `titleChanged` / `pictureChanged` echo that follows carries the same absolute values and is
     * applied unconditionally, so the two converge instead of compounding. Suppressing the echo
     * would be the wrong fix: it cannot be told apart from a *different* editor's change arriving
     * in the same window, which is a change this device does need.
     */
    suspend fun editChat(
        chatId: ChatId,
        parameters: EditChatParameters,
    ): Result<ChatMetadata>

    /** Joins [chatId], caching the chat so it is in the list before the next sync. */
    suspend fun join(chatId: ChatId): Result<Unit>

    /**
     * Joins private group [chatId] with an invite link, caching the chat as [join] does. Returns
     * the inviter's user ID when the group's join notice carries it, else null. The failures are
     * `JoinChatError`'s, including the three dead-invite ones; the caller decides what each looks like.
     */
    suspend fun joinWithInvite(chatId: ChatId, invite: InviteParameters): Result<ID?>

    /**
     * Leaves [chatId]. The chat drops out of the list immediately and comes back if the call
     * fails.
     */
    suspend fun leave(chatId: ChatId): Result<Unit>

    /**
     * A sample of [chatId]'s recent chatters, in the order the server returns them. Denied for a
     * private group, which is the caller's to skip. Nothing is stored: the profile that asks
     * reads it fresh each time it opens.
     */
    suspend fun sampleChatters(chatId: ChatId): Result<ChatterSample>

    /**
     * Stores the cover picture `GetChat` holds for [chatId], when it holds one.
     *
     * The feed RPCs may leave a cover unset even when one exists, so a row that arrived through
     * them can lack the cover its profile shows. Writes only a cover that came back, so a failed
     * or cover-less answer leaves whatever is stored alone.
     */
    suspend fun refreshCover(chatId: ChatId)

    /**
     * Stores the rules `GetChat` holds for [chatId].
     *
     * A member follows rules changes through `RulesChanged`, but a viewer outside the group, as
     * after a leave, receives no events for it, so the stored rules can be older than the ones a
     * join is judged against. Writes only rules that came back, so a failed answer leaves the
     * stored ones alone.
     */
    suspend fun refreshRules(chatId: ChatId)
}

interface ChatCoordinator :
    FeedOperations,
    EventStreamOperations,
    DmChatResolver,
    MessagingOperations,
    GroupOperations,
    ReactionOperations,
    ChatMediaSending {
    /** Full observable snapshot of chat state (feed, typing, reactions, active chat). */
    val state: StateFlow<ChatState>

    /**
     * Brings [chatId]'s stored transcript up to its server head by its cursor: the newest page for
     * a chat never loaded (cursor 0), otherwise `GetDelta` from the cursor. A chat already loaded
     * never gets a newest page here, since its stored messages are the older part of that page.
     */
    suspend fun loadMessages(chatId: ChatId)

    /**
     * Brings the chat on screen up to date for [trigger], making the message call [planChatSync]
     * picks from its cursor and its held feed head. [onPlanned] gets the plan before that call
     * is made, so the screen can act on it while the call is in flight.
     */
    suspend fun syncChat(chatId: ChatId, trigger: ChatSyncTrigger, onPlanned: (ChatSyncPlan) -> Unit = {})

    /**
     * Emits a chat's id each time its stored transcript is caught up with the server: a newest
     * page stored, a `GetDelta` that reached the head, or a [syncChat] that needed no call. Any
     * path counts (an open, the feed sync, a push, an outside reader). Never replays and emits
     * nothing for a failed load, so a collector started before the load sees only what follows.
     */
    fun transcriptCatchUps(): Flow<ChatId>

    /**
     * Closes connections, cancels jobs, and drops in-memory state.
     *
     * Deliberately leaves the persisted cache alone. The Room database is per-account
     * (`FlipcashDatabase.init` names the file from the account entropy), so signing out does not
     * have to erase anything to keep the next account's data separate — logging in swaps to a
     * different file. Keeping the cache lets a re-login reconcile what it already has via the
     * feed sync's catch-up instead of rebuilding from nothing, which is what the "send a tip"
     * onboarding milestone was silently losing.
     *
     * The image loader's caches are the exception and are emptied. They hold opened photos from
     * sealed chats, and one cache serves every account on the device.
     *
     * @see clearCache for the one caller that does want the data gone.
     */
    suspend fun teardown()

    /**
     * Erases this account's persisted chat history — metadata, messages, and members.
     *
     * Account deletion only. Ordinary logout and account switching go through [teardown] and
     * keep the cache.
     */
    suspend fun clearCache()
}

class NoDmChatInitializedException(e164: String) : Exception("No DM chat for $e164")

/** The local chat store couldn't be asked, so whether a DM exists is unknown. */
class DmLookupUnavailableException : Exception("The chat store is unavailable")
class FailedToGenerateChatIdException(identifier: String?) : Exception("Failed to generate chat ID for $identifier")

/**
 * A payment request's widget message that still failed after its retries. The request itself
 * exists; retry the pending row [pendingClientIdHex] with [ChatCoordinator.retryMessage].
 */
class PaymentRequestNotSent(val pendingClientIdHex: String, cause: Throwable) :
    Exception("payment request message not sent", cause)
