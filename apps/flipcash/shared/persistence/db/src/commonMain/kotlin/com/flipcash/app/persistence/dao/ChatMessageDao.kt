package com.flipcash.app.persistence.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.RoomRawQuery
import androidx.room.ColumnInfo
import androidx.room.Transaction
import com.flipcash.app.persistence.converters.mergeReactionsJson
import com.flipcash.app.persistence.entities.ChatMessageEntity
import com.flipcash.app.persistence.entities.EncryptionState
import com.flipcash.app.persistence.entities.MessageStatus
import kotlinx.coroutines.flow.Flow

/**
 * Matches a cash message that pays a payment request share (`MessageContent.paysRequestShare`).
 *
 * `content_json` is serialized with defaults, so a cash entry always carries `"paymentRequestId"`:
 * `null` unless it paid a share. The widget that shows a request carries the same key under another
 * type, hence the `"cash"` test. An unescaped `"` cannot come from message text, which is escaped.
 */
private const val IS_REQUEST_SHARE =
    "COALESCE(content_json, '') LIKE '%\"type\":\"cash\"%' " +
        "AND COALESCE(content_json, '') LIKE '%\"paymentRequestId\":\"%'"

/**
 * Excludes a share payment the viewer did not receive from the unread queries. The transcript draws
 * a row for every share payment and the chat list previews it, but it is unread, an arrival and a
 * divider anchor only for its receiver, the request's creator.
 *
 * `:selfReceiver` is the viewer's user id in base58, the form `"receiver"` is stored in. A share
 * payment has a single receiver, so the key appears once.
 */
private const val COUNTS_AS_UNREAD =
    "AND NOT ($IS_REQUEST_SHARE " +
        "AND COALESCE(content_json, '') NOT LIKE '%\"receiver\":\"' || :selfReceiver || '\"%') "

/** One row of [ChatMessageDao.getUncountedShareIds]. */
data class MessageIdRow(@ColumnInfo(name = "message_id") val messageId: Long)

/** One row of [ChatMessageDao.getNewestVouchedBelow] and [ChatMessageDao.getNewestBelow]. */
data class StoredMessageRow(
    @ColumnInfo(name = "message_id") val messageId: Long,
    @ColumnInfo(name = "event_sequence") val eventSequence: Long,
)

/** Keys per statement in [ChatMessageDao.getUnreadSeqs]: two bind variables each, under 999. */
internal const val UNREAD_SEQ_CHUNK = 400

/** One row of [ChatMessageDao.getUnreadSeqs]. */
data class UnreadSeqRow(
    @ColumnInfo(name = "chat_id_hex") val chatIdHex: String,
    @ColumnInfo(name = "message_id") val messageId: Long,
    @ColumnInfo(name = "unread_seq") val unreadSeq: Long?,
)

@Dao
interface ChatMessageDao {

    @Query("SELECT * FROM chat_messages WHERE chat_id_hex = :chatIdHex AND (encryption_state IS NULL OR encryption_state != 'KEY_PENDING') ORDER BY timestamp_epoch_ms ASC, message_id ASC")
    fun observeMessages(chatIdHex: String): Flow<List<ChatMessageEntity>>

    /**
     * `message_id` breaks ties because `timestamp_epoch_ms` alone is not a total order: messages
     * sent in a burst, or stamped from one server clock read, share a millisecond. A paged read
     * re-queries per page, so an unstable order there duplicates or skips a row across the seam.
     *
     * While the chat has an open `chat_history_gap`, rows below its `before_id` are left out: they
     * are not contiguous with the page above, so showing them would hide the hole. A pending send
     * (negative id) always shows. The floor is a subquery so the pager invalidates when the gap
     * moves or closes.
     */
    @Query(
        "SELECT * FROM chat_messages WHERE chat_id_hex = :chatIdHex " +
            "AND (encryption_state IS NULL OR encryption_state != 'KEY_PENDING') " +
            "AND (message_id < 0 OR message_id >= " +
            "COALESCE((SELECT before_id FROM chat_history_gap WHERE chat_id_hex = :chatIdHex), 0)) " +
            "ORDER BY timestamp_epoch_ms DESC, message_id DESC"
    )
    fun observeMessagesPaged(chatIdHex: String): PagingSource<Int, ChatMessageEntity>

    /**
     * The newest [limit] messages across every chat that Search can read: not tombstones, not
     * empty, and either plaintext or opened on this device. Matching happens in Kotlin, not here:
     * `content_json` is serialized JSON, and Search folds case and diacritics, which LIKE cannot.
     */
    @Query(
        "SELECT * FROM chat_messages WHERE is_deleted = 0 " +
            "AND content_json IS NOT NULL AND content_json != '[]' " +
            "AND (encryption_state IS NULL OR encryption_state = 'DECRYPTED') " +
            "ORDER BY timestamp_epoch_ms DESC, message_id DESC LIMIT :limit"
    )
    suspend fun getSearchable(limit: Int): List<ChatMessageEntity>

    /**
     * [getSearchable] over [chatIdHexes] only, and every message of theirs, not a capped few: a
     * message that is stored must not be reported as "No results" because it is old. There is no
     * SQL filter on the text for the reason above.
     */
    @Query(
        "SELECT * FROM chat_messages WHERE chat_id_hex IN (:chatIdHexes) AND is_deleted = 0 " +
            "AND content_json IS NOT NULL AND content_json != '[]' " +
            "AND (encryption_state IS NULL OR encryption_state = 'DECRYPTED') " +
            "ORDER BY timestamp_epoch_ms DESC, message_id DESC"
    )
    suspend fun getSearchableIn(chatIdHexes: List<String>): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE chat_id_hex = :chatIdHex ORDER BY timestamp_epoch_ms DESC LIMIT 1")
    suspend fun getLatest(chatIdHex: String): ChatMessageEntity?

    /**
     * The highest server-assigned message id stored for [chatIdHex], tombstones and empty rows
     * included, or `null` when there is none. Mark as Read moves READ here.
     *
     * By id, not by timestamp: the unread count compares the READ pointer by id against the newest
     * visible message, so an anchor picked by timestamp lands short whenever the two orders disagree
     * (two messages in one millisecond, or an unsent placeholder stamped with a device clock that
     * runs ahead). Placeholders carry negative ids and are excluded; the server never saw them.
     */
    @Query("SELECT MAX(message_id) FROM chat_messages WHERE chat_id_hex = :chatIdHex AND message_id > 0")
    suspend fun getNewestMessageId(chatIdHex: String): Long?

    /** The ids of the newest [limit] server messages in [chatIdHex], newest first. */
    @Query("SELECT message_id FROM chat_messages WHERE chat_id_hex = :chatIdHex AND message_id > 0 ORDER BY message_id DESC LIMIT :limit")
    suspend fun getNewestMessageIds(chatIdHex: String, limit: Int): List<Long>

    /** The lowest message id stored for [chatIdHex], where paging back toward older history resumes. */
    @Query("SELECT MIN(message_id) FROM chat_messages WHERE chat_id_hex = :chatIdHex")
    suspend fun getOldestMessageId(chatIdHex: String): Long?

    /**
     * The lowest server-assigned message id stored for [chatIdHex], or `null` when there is none.
     * Pending sends (negative ids) are excluded: a stored id of 1 is the chat's first message.
     */
    @Query("SELECT MIN(message_id) FROM chat_messages WHERE chat_id_hex = :chatIdHex AND message_id >= 1")
    suspend fun getOldestServerMessageId(chatIdHex: String): Long?

    /**
     * The newest stored row below [pageOldest] whose event sequence [heldCursor] covers, the stored
     * history a newest page can anchor its gap on. An event sequence of 0 is never vouched.
     */
    @Query(
        "SELECT message_id, event_sequence FROM chat_messages WHERE chat_id_hex = :chatIdHex " +
            "AND message_id >= 1 AND message_id < :pageOldest " +
            "AND event_sequence > 0 AND event_sequence <= :heldCursor " +
            "ORDER BY message_id DESC LIMIT 1"
    )
    suspend fun getNewestVouchedBelow(chatIdHex: String, pageOldest: Long, heldCursor: Long): StoredMessageRow?

    /** The newest stored server row below [pageOldest], vouched or not. */
    @Query(
        "SELECT message_id, event_sequence FROM chat_messages WHERE chat_id_hex = :chatIdHex " +
            "AND message_id >= 1 AND message_id < :pageOldest " +
            "ORDER BY message_id DESC LIMIT 1"
    )
    suspend fun getNewestBelow(chatIdHex: String, pageOldest: Long): StoredMessageRow?

    /** Deletes [chatIdHex]'s server rows with ids in `fromId until untilId`. Pending sends stay. */
    @Query(
        "DELETE FROM chat_messages WHERE chat_id_hex = :chatIdHex " +
            "AND message_id >= MAX(:fromId, 1) AND message_id < :untilId"
    )
    suspend fun deleteIdRange(chatIdHex: String, fromId: Long, untilId: Long)

    /**
     * The newest message that still has content — tombstones skipped, and so is a message whose
     * content list is empty (`'[]'`; a NULL column too), such as a system notice with no text.
     * Nothing renders such a message, so it must not become a blank preview or an unread dot.
     *
     * This is what the conversation list previews, so deleting the newest message falls the row back
     * to the one before it instead of reading "Message deleted". A share payment is a preview for
     * every member; whether it is unread is [getLatestCountable]'s question.
     * Deliberately separate from the identity-keyed anchors ([getNewestMessageId] for mark-read,
     * [getLatest] for the receive buzz): they need the newest id including tombstones, or a delete
     * would regress the read pointer and leave the chat unread forever.
     */
    @Query("SELECT * FROM chat_messages WHERE chat_id_hex = :chatIdHex AND is_deleted = 0 AND content_json IS NOT NULL AND content_json != '[]' AND (encryption_state IS NULL OR encryption_state != 'KEY_PENDING') ORDER BY timestamp_epoch_ms DESC, message_id DESC LIMIT 1")
    suspend fun getLatestVisible(chatIdHex: String): ChatMessageEntity?

    /**
     * [getLatestVisible] less the share payments [selfReceiver] did not receive: the newest message
     * the chat list's unread check may read. It differs from the preview only while the preview is
     * such a share payment.
     */
    @Query(
        "SELECT * FROM chat_messages WHERE chat_id_hex = :chatIdHex AND is_deleted = 0 " +
            "AND content_json IS NOT NULL AND content_json != '[]' " +
            "AND (encryption_state IS NULL OR encryption_state != 'KEY_PENDING') " +
            COUNTS_AS_UNREAD +
            "ORDER BY timestamp_epoch_ms DESC, message_id DESC LIMIT 1"
    )
    suspend fun getLatestCountable(chatIdHex: String, selfReceiver: String): ChatMessageEntity?

    /**
     * The share payments in [chatIdHex] past [afterId], up to [throughId], that [selfReceiver] did
     * not receive. The server's unread stamp counts them like any cash message, so the chat list
     * takes them back off the difference of two stamps.
     */
    @Query(
        "SELECT message_id FROM chat_messages " +
            "WHERE chat_id_hex = :chatIdHex AND is_deleted = 0 " +
            "AND message_id > :afterId AND message_id <= :throughId " +
            "AND $IS_REQUEST_SHARE " +
            "AND COALESCE(content_json, '') NOT LIKE '%\"receiver\":\"' || :selfReceiver || '\"%'"
    )
    suspend fun getUncountedShareIds(
        chatIdHex: String,
        selfReceiver: String,
        afterId: Long,
        throughId: Long,
    ): List<MessageIdRow>

    /**
     * [getLatestVisible] for every chat at once: one row per chat that has a `chat_metadata` row and
     * a message with content. Messages of a chat with no metadata row are left out; the list builds
     * only from metadata rows, so it never reads them.
     *
     * Driven from `chat_metadata` rather than `SELECT DISTINCT chat_id_hex FROM chat_messages`,
     * which walks an index over every stored message to find the chats.
     *
     * The conversation list needs this for every chat it builds, and one query per chat costs a
     * round trip each. A correlated subquery rather than a window function, which needs SQLite 3.25
     * (API 30) and minSdk ships 3.22.
     */
    @Query(
        "SELECT * FROM chat_messages WHERE rowid IN (" +
            "SELECT (SELECT m.rowid FROM chat_messages m " +
            "WHERE m.chat_id_hex = c.chat_id_hex AND m.is_deleted = 0 " +
            "AND m.content_json IS NOT NULL AND m.content_json != '[]' " +
            "AND (m.encryption_state IS NULL OR m.encryption_state != 'KEY_PENDING') " +
            "ORDER BY m.timestamp_epoch_ms DESC, m.message_id DESC LIMIT 1) " +
            "FROM chat_metadata c)"
    )
    suspend fun getLatestVisibleForAllChats(): List<ChatMessageEntity>

    /**
     * [getLatestVisibleForAllChats] as a stream. The conversation list previews these rows, so it
     * rebuilds when they change; a caller that de-duplicates the emissions rebuilds only when a
     * chat's preview did, not on every message write.
     */
    @Query(
        "SELECT * FROM chat_messages WHERE rowid IN (" +
            "SELECT (SELECT m.rowid FROM chat_messages m " +
            "WHERE m.chat_id_hex = c.chat_id_hex AND m.is_deleted = 0 " +
            "AND m.content_json IS NOT NULL AND m.content_json != '[]' " +
            "AND (m.encryption_state IS NULL OR m.encryption_state != 'KEY_PENDING') " +
            "ORDER BY m.timestamp_epoch_ms DESC, m.message_id DESC LIMIT 1) " +
            "FROM chat_metadata c)"
    )
    fun observeLatestVisibleForAllChats(): Flow<List<ChatMessageEntity>>

    @Query(
        "SELECT * FROM chat_messages " +
            "WHERE chat_id_hex = :chatIdHex " +
            "AND sender_id_hex IS NOT NULL AND sender_id_hex != :selfIdHex " +
            "AND message_id > :afterId AND message_id <= :throughId " +
            "ORDER BY message_id ASC"
    )
    suspend fun getInboundMessagesInRange(
        chatIdHex: String,
        selfIdHex: String,
        afterId: Long,
        throughId: Long,
    ): List<ChatMessageEntity>

    /**
     * How many messages in [chatIdHex] someone else sent after [afterId] that still have content —
     * the count the unread divider shows. A range rather than a lookup of [afterId], so the
     * read-through message itself need not be stored.
     */
    @Query(
        "SELECT COUNT(*) FROM chat_messages " +
            "WHERE chat_id_hex = :chatIdHex " +
            "AND sender_id_hex IS NOT NULL AND sender_id_hex != :selfIdHex " +
            "AND is_deleted = 0 AND message_id > :afterId " +
            COUNTS_AS_UNREAD
    )
    suspend fun countInboundAfter(chatIdHex: String, selfIdHex: String, selfReceiver: String, afterId: Long): Int

    /**
     * [countInboundAfter] as a stream, for the jump-to-bottom badge. The WHERE clause is the same
     * on purpose: the badge opens at the divider's count and must never drift from it.
     */
    @Query(
        "SELECT COUNT(*) FROM chat_messages " +
            "WHERE chat_id_hex = :chatIdHex " +
            "AND sender_id_hex IS NOT NULL AND sender_id_hex != :selfIdHex " +
            "AND is_deleted = 0 AND message_id > :afterId " +
            COUNTS_AS_UNREAD
    )
    fun observeInboundCountAfter(chatIdHex: String, selfIdHex: String, selfReceiver: String, afterId: Long): Flow<Int>

    /**
     * The newest inbound, non-deleted message id in [chatIdHex], or `null` when there is none. Same
     * WHERE clause as [countInboundAfter]: "an arrival" and "unread" must mean the same rows.
     */
    @Query(
        "SELECT MAX(message_id) FROM chat_messages " +
            "WHERE chat_id_hex = :chatIdHex " +
            "AND sender_id_hex IS NOT NULL AND sender_id_hex != :selfIdHex " +
            "AND is_deleted = 0 " +
            COUNTS_AS_UNREAD
    )
    suspend fun newestInboundId(chatIdHex: String, selfIdHex: String, selfReceiver: String): Long?

    /**
     * The first stored message in [chatIdHex] after [afterId] that [selfIdHex] did not send,
     * tombstones included, or `null` when only the viewer's own messages follow. The unread divider
     * sits above it: the viewer's own messages right after their pointer are not unread.
     *
     * Senderless rows, such as system notices, are stepped over like the viewer's own, matching
     * [countInboundAfter], so the divider lands above the first message that was counted.
     */
    @Query(
        "SELECT MIN(message_id) FROM chat_messages " +
            "WHERE chat_id_hex = :chatIdHex AND message_id > :afterId " +
            "AND sender_id_hex IS NOT NULL AND sender_id_hex != :selfIdHex " +
            COUNTS_AS_UNREAD
    )
    suspend fun firstNotSentByAfter(chatIdHex: String, selfIdHex: String, selfReceiver: String, afterId: Long): Long?

    /**
     * Whether any message in [chatIdHex] at or below [id] is stored, tombstones included. Without one,
     * older unread messages may never have been fetched, so a count past [id] can come out short.
     */
    @Query("SELECT EXISTS(SELECT 1 FROM chat_messages WHERE chat_id_hex = :chatIdHex AND message_id <= :id)")
    suspend fun hasAtOrBelow(chatIdHex: String, id: Long): Boolean

    /**
     * How many stored messages in [chatIdHex] come after [afterId], of any sender and including
     * tombstones — every row the transcript draws between the newest message and that id.
     */
    @Query("SELECT COUNT(*) FROM chat_messages WHERE chat_id_hex = :chatIdHex AND message_id > :afterId")
    suspend fun countAfter(chatIdHex: String, afterId: Long): Int

    @Query("SELECT * FROM chat_messages WHERE chat_id_hex = :chatIdHex AND pending_client_id_hex = :clientIdHex LIMIT 1")
    suspend fun getByClientId(chatIdHex: String, clientIdHex: String): ChatMessageEntity?

    @Query("""
        SELECT EXISTS(SELECT 1 FROM chat_messages
        WHERE chat_id_hex = :chatIdHex AND pending_client_id_hex = :clientIdHex AND message_id != :messageId)
    """)
    suspend fun isClientIdHeldElsewhere(chatIdHex: String, clientIdHex: String, messageId: Long): Boolean

    /** The newest [limit] confirmed messages [selfIdHex] sent in [chatIdHex]. */
    @Query("""
        SELECT * FROM chat_messages
        WHERE chat_id_hex = :chatIdHex AND sender_id_hex = :selfIdHex AND message_id > 0
        ORDER BY message_id DESC LIMIT :limit
    """)
    suspend fun getRecentSentBy(chatIdHex: String, selfIdHex: String, limit: Int): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE chat_id_hex = :chatIdHex AND message_id = :messageId LIMIT 1")
    suspend fun getMessage(chatIdHex: String, messageId: Long): ChatMessageEntity?

    /**
     * How many messages in [chatIdHex] are newer than [timestampEpochMs] — the distance back from
     * the newest message, which is what bounds the walk to a quoted message.
     */
    @Query("SELECT COUNT(*) FROM chat_messages WHERE chat_id_hex = :chatIdHex AND timestamp_epoch_ms > :timestampEpochMs")
    suspend fun countNewerThan(chatIdHex: String, timestampEpochMs: Long): Int

    /** Rows in [chatIdHex] still waiting on a key to be opened; see [EncryptionState.KEY_PENDING]. */
    @Query("SELECT * FROM chat_messages WHERE chat_id_hex = :chatIdHex AND encryption_state = 'KEY_PENDING'")
    suspend fun getKeyPending(chatIdHex: String): List<ChatMessageEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM chat_messages WHERE chat_id_hex = :chatIdHex AND encryption_state = 'KEY_PENDING')")
    suspend fun hasKeyPending(chatIdHex: String): Boolean

    @Query("SELECT DISTINCT chat_id_hex FROM chat_messages WHERE encryption_state = 'KEY_PENDING'")
    suspend fun chatsWithKeyPending(): List<String>

    /**
     * The oldest message in [chatIdHex] that arrived end-to-end encrypted and is shown, opened or
     * not. The transcript's Encrypted marker sits above it. Ordered as the transcript is.
     */
    @Query(
        "SELECT message_id FROM chat_messages " +
            "WHERE chat_id_hex = :chatIdHex AND encryption_state IS NOT NULL " +
            "AND encryption_state != 'KEY_PENDING' " +
            "ORDER BY timestamp_epoch_ms ASC, message_id ASC LIMIT 1"
    )
    fun observeOldestEncrypted(chatIdHex: String): Flow<Long?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: ChatMessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entities: List<ChatMessageEntity>)

    @Query("SELECT pending_client_id_hex FROM chat_messages WHERE chat_id_hex = :chatIdHex AND message_id = :messageId")
    suspend fun getPendingClientId(chatIdHex: String, messageId: Long): String?

    @Query("SELECT event_sequence FROM chat_messages WHERE chat_id_hex = :chatIdHex AND message_id = :messageId")
    suspend fun getEventSequence(chatIdHex: String, messageId: Long): Long?

    @Query("SELECT reactions_json FROM chat_messages WHERE chat_id_hex = :chatIdHex AND message_id = :messageId")
    suspend fun getReactionsJson(chatIdHex: String, messageId: Long): String?

    @Query("SELECT EXISTS(SELECT 1 FROM chat_messages WHERE chat_id_hex = :chatIdHex AND message_id = :messageId)")
    suspend fun exists(chatIdHex: String, messageId: Long): Boolean

    /** The ids among [messageIds] that already have a row in [chatIdHex]. Keep the list under SQLite's variable limit. */
    @Query("SELECT message_id FROM chat_messages WHERE chat_id_hex = :chatIdHex AND message_id IN (:messageIds)")
    suspend fun existingIds(chatIdHex: String, messageIds: List<Long>): List<Long>

    /** Every row in [chatIdHex] stamped at or after [sinceEpochMs], oldest first. */
    @Query("SELECT * FROM chat_messages WHERE chat_id_hex = :chatIdHex AND timestamp_epoch_ms >= :sinceEpochMs ORDER BY timestamp_epoch_ms ASC, message_id ASC")
    suspend fun getSince(chatIdHex: String, sinceEpochMs: Long): List<ChatMessageEntity>

    /**
     * Reactions-only write: touches `reactions_json` alone, leaving every other column — content,
     * status, event_sequence — untouched. A row must already exist; a stream reaction event for a
     * message not yet stored is dropped by the caller (mirrors iOS's `updateReactions`, which skips
     * unstored messages rather than writing a bare row).
     */
    @Query("UPDATE chat_messages SET reactions_json = :reactionsJson WHERE chat_id_hex = :chatIdHex AND message_id = :messageId")
    suspend fun updateReactionsJson(chatIdHex: String, messageId: Long, reactionsJson: String?)

    /**
     * Merges [incomingJson] onto the message's stored `reactions_json`, per emoji, keeping
     * whichever side has the higher `version` (see [mergeReactionsJson]), then writes the result
     * back. Does nothing if the message isn't stored. This is the reactions-only counterpart of
     * the merge [upsert] already does for a full-row write — used when a reaction summary arrives
     * on its own (a stream `ReactionUpdate`, or a batch summary refresh) rather than attached to a
     * message.
     */
    @Transaction
    suspend fun mergeReactionsJson(chatIdHex: String, messageId: Long, incomingJson: String) {
        if (!exists(chatIdHex, messageId)) return
        val stored = getReactionsJson(chatIdHex, messageId)
        val merged = mergeReactionsJson(stored, incomingJson)
        // An unchanged row is not written: Room invalidates the table on any UPDATE, and each
        // invalidation re-pages the open transcript.
        if (merged != stored) updateReactionsJson(chatIdHex, messageId, merged)
    }

    /**
     * [mergeReactionsJson] for several messages of one chat in a single transaction, so a batch
     * summary refresh invalidates the table once rather than once per message.
     */
    @Transaction
    suspend fun mergeReactionsJson(chatIdHex: String, incomingByMessageId: Map<Long, String>) {
        for ((messageId, incomingJson) in incomingByMessageId) {
            mergeReactionsJson(chatIdHex, messageId, incomingJson)
        }
    }

    @Query("SELECT unread_seq FROM chat_messages WHERE chat_id_hex = :chatIdHex AND message_id = :messageId")
    suspend fun getUnreadSeq(chatIdHex: String, messageId: Long): Long?

    @RawQuery
    suspend fun queryUnreadSeqs(query: RoomRawQuery): List<UnreadSeqRow>

    /**
     * [getUnreadSeq] for many (chat id hex, message id) keys. A key whose message isn't stored, or
     * whose stamp is null, is absent from the result.
     *
     * One statement per [UNREAD_SEQ_CHUNK] keys rather than one per key: the conversation list
     * reads a stamp for every chat on every rebuild. The chunk keeps a statement under the 999
     * bind variables of the SQLite that minSdk ships.
     */
    @Transaction
    suspend fun getUnreadSeqs(keys: Collection<Pair<String, Long>>): Map<Pair<String, Long>, Long> {
        if (keys.isEmpty()) return emptyMap()
        val stamps = HashMap<Pair<String, Long>, Long>(keys.size)
        for (chunk in keys.distinct().chunked(UNREAD_SEQ_CHUNK)) {
            val values = chunk.joinToString(",") { "(?,?)" }
            val query = RoomRawQuery(
                "SELECT m.chat_id_hex, m.message_id, m.unread_seq FROM (VALUES $values) k " +
                    "JOIN chat_messages m ON m.chat_id_hex = k.column1 AND m.message_id = k.column2",
            ) { statement ->
                chunk.forEachIndexed { i, (chatIdHex, messageId) ->
                    statement.bindText(2 * i + 1, chatIdHex)
                    statement.bindLong(2 * i + 2, messageId)
                }
            }
            for (row in queryUnreadSeqs(query)) {
                row.unreadSeq?.let { stamps[row.chatIdHex to row.messageId] = it }
            }
        }
        return stamps
    }

    @Transaction
    suspend fun upsert(entity: ChatMessageEntity) {
        // Event-sequence guard: skip if the stored sequence is strictly newer (last-writer-wins).
        // messaging.v1 tells clients to ignore a copy at or below the version they hold; the
        // comparison here is strict instead, because a confirmed send needs the equal case.
        // confirmPendingMessage stamps the server's event_sequence onto the optimistic row without
        // replacing the content written locally, so the server's canonical copy of that message
        // arrives at a sequence equal to the one already stored. Dropping it would pin the
        // optimistic content forever.
        //
        // Passthrough when eventSequence == 0: a legacy row or an optimistic one the server has
        // not echoed yet. The server cannot send 0 — messaging.v1 constrains event_sequence to >= 1.
        val stored = getMessage(entity.chatIdHex, entity.messageId)
        if (entity.eventSequence > 0 && stored != null && stored.eventSequence > entity.eventSequence) {
            return
        }

        val existingPendingId = stored?.pendingClientIdHex
        var merged = if (existingPendingId != null && entity.pendingClientIdHex == null) {
            entity.copy(pendingClientIdHex = existingPendingId)
        } else entity

        // One row per client id per chat. The id is the transcript's item key, and two rows under
        // one key crash the list on every open. The write that would add a second holder keeps the
        // row's own stored id, or none.
        val claimedId = merged.pendingClientIdHex
        if (claimedId != null && isClientIdHeldElsewhere(merged.chatIdHex, claimedId, merged.messageId)) {
            merged = merged.copy(pendingClientIdHex = existingPendingId?.takeIf { it != claimedId })
        }

        // Reactions: never let this write clobber a newer confirmed reaction with an older or
        // absent one. mergeReactionsJson keeps the stored side when entity carries none, and
        // per-emoji picks whichever side's `version` is higher otherwise.
        merged = merged.copy(
            reactionsJson = mergeReactionsJson(stored?.reactionsJson, entity.reactionsJson),
        )

        // An unchanged row is not written: Room invalidates the table on any write, and each
        // invalidation re-pages the open transcript. A feed sync re-sends every chat's preview.
        if (merged == stored) return

        insert(merged)
    }

    @Transaction
    suspend fun upsert(entities: List<ChatMessageEntity>) {
        for (entity in entities) upsert(entity)
    }

    /** Spares a `SENT` row: the server has that message, whatever the request's answer was. */
    @Query("DELETE FROM chat_messages WHERE chat_id_hex = :chatIdHex AND pending_client_id_hex = :clientIdHex AND status != 'SENT'")
    suspend fun deletePending(chatIdHex: String, clientIdHex: String)

    /** Spares `SENT` rows, for the reason given on [confirmPendingMessage]. */
    @Query("DELETE FROM chat_messages WHERE chat_id_hex = :chatIdHex AND pending_client_id_hex = :clientIdHex AND message_id != :keepMessageId AND status != 'SENT'")
    suspend fun deletePendingExcept(chatIdHex: String, clientIdHex: String, keepMessageId: Long)

    // A queued photo is excluded from this, so the content pass of the rescue never replaces it: it
    // can sit in SENDING for as long as an upload takes, while a refresh triggered by an earlier
    // photo of the same batch arrives. Deleting it would drop a photo whose upload is still
    // running. Its own confirmation settles it, see [confirmPendingMessage], unless the server's
    // copy arrives first carrying its client id, see [getUnsentByClientIds].
    @Query("""
        SELECT * FROM chat_messages
        WHERE chat_id_hex = :chatIdHex AND status = 'SENDING' AND pending_client_id_hex IS NOT NULL
          AND pending_client_id_hex NOT IN (SELECT client_id_hex FROM pending_media)
        ORDER BY timestamp_epoch_ms ASC, message_id ASC
    """)
    suspend fun getPendingRows(chatIdHex: String): List<ChatMessageEntity>

    /**
     * The rows [senderIdHex] has not had confirmed in [chatIdHex] under any of [clientIdHexes]:
     * `SENDING`, `SENDING_ONCE` or `FAILED`, photos still in `pending_media` included. A server
     * copy that carries one of these ids is that row's message, so nothing about the row's content
     * or upload state needs to agree with it.
     *
     * `FAILED` is included because a send can land after the device gave up on it: a process
     * killed mid-send has its row swept to `FAILED` at the next launch, and a request that timed
     * out may still have reached the server. Keeping the row next to its server copy would show
     * the message twice. `DENIED` is left out: the server refused that send, so no server copy
     * is it.
     */
    @Query("""
        SELECT * FROM chat_messages
        WHERE chat_id_hex = :chatIdHex AND sender_id_hex = :senderIdHex
          AND status IN ('SENDING', 'SENDING_ONCE', 'FAILED')
          AND pending_client_id_hex IN (:clientIdHexes)
    """)
    suspend fun getUnsentByClientIds(
        chatIdHex: String,
        senderIdHex: String,
        clientIdHexes: List<String>,
    ): List<ChatMessageEntity>

    /**
     * Which of [clientIdHexes] are on a `SENT` row from [senderIdHex] in [chatIdHexes]. The server
     * copy that settles a send keeps its client id, so a send whose request failed shows here once
     * its echo arrives. The chats let the client id index answer the query on every write it sees.
     */
    @Query("""
        SELECT pending_client_id_hex FROM chat_messages
        WHERE chat_id_hex IN (:chatIdHexes) AND pending_client_id_hex IN (:clientIdHexes)
          AND sender_id_hex = :senderIdHex AND status = 'SENT'
    """)
    fun observeSentClientIds(
        chatIdHexes: List<String>,
        senderIdHex: String,
        clientIdHexes: List<String>,
    ): Flow<List<String>>

    /** Deletes the `SENDING` rows of [clientIdHexes], whose server copies are about to replace them. */
    @Query("""
        DELETE FROM chat_messages
        WHERE chat_id_hex = :chatIdHex AND status = 'SENDING' AND pending_client_id_hex IN (:clientIdHexes)
    """)
    suspend fun deleteReplacedPending(chatIdHex: String, clientIdHexes: List<String>)

    /**
     * Fails every row still marked `SENDING`, in every chat.
     *
     * A send is only ever marked failed by the coroutine that issued it, so a process killed
     * mid-send leaves its row `SENDING` on disk with nothing left alive to move it. The transcript
     * shows that row spinning, since retry is offered for `FAILED`, not `SENDING`, until a refresh
     * pairs it with a server copy in [upsertRescuingPending] and replaces it.
     *
     * Run once per process before the first refresh. The rescue only replaces `SENDING` rows, so a
     * row swept here survives every later refresh and picks up the retry affordance that already
     * exists. `pending_client_id_hex` is untouched, and it is what the retry
     * re-sends under — the same `client_message_id` the server dedupes on, so the re-send replaces
     * the original rather than duplicating it.
     *
     * Deliberately not scoped to a chat: the caller runs at login, before it knows which chats exist.
     *
     * A photo whose `pending_media` entry says its bytes are already stored is left `SENDING`: what
     * is left to do is poll and post, which the launch reconciliation does without being asked, and
     * flipping the row to failed and back would flash a retry button at the viewer. A photo not yet
     * stored is swept like any other, since its retry is the viewer's to ask for.
     */
    @Query("""
        UPDATE chat_messages SET status = 'FAILED'
        WHERE status = 'SENDING'
          AND (pending_client_id_hex IS NULL OR pending_client_id_hex NOT IN (
                SELECT client_id_hex FROM pending_media WHERE stored_blob_id_hex IS NOT NULL))
    """)
    suspend fun failInterruptedSends()

    /**
     * [failInterruptedSends], sparing the rows whose client id is in [answering]: sends this
     * process still has an answer for or is still waiting on, so they are not interrupted.
     */
    @Query("""
        UPDATE chat_messages SET status = 'FAILED'
        WHERE status = 'SENDING'
          AND (pending_client_id_hex IS NULL OR (
                pending_client_id_hex NOT IN (:answering)
                AND pending_client_id_hex NOT IN (
                    SELECT client_id_hex FROM pending_media WHERE stored_blob_id_hex IS NOT NULL)))
    """)
    suspend fun failInterruptedSendsExcept(answering: List<String>)

    /**
     * Deletes every row still marked `SENDING_ONCE`, in every chat.
     *
     * Such a row belongs to a send posted once, which only the coroutine that issued it settles.
     * A process that died with the request out, or holding its answer for an account that was not
     * signed in, leaves the row with nothing alive to settle it. [failInterruptedSends] would offer
     * a retry, and its caller offers none: the send may have been taken or refused already. So the
     * row goes. If the server took the message, its copy comes back with the chat's next sync.
     */
    @Query("DELETE FROM chat_messages WHERE status = 'SENDING_ONCE'")
    suspend fun deleteInterruptedOneShots()

    /** [deleteInterruptedOneShots], sparing [answering] as [failInterruptedSendsExcept] does. */
    @Query("""
        DELETE FROM chat_messages
        WHERE status = 'SENDING_ONCE'
          AND (pending_client_id_hex IS NULL OR pending_client_id_hex NOT IN (:answering))
    """)
    suspend fun deleteInterruptedOneShotsExcept(answering: List<String>)

    /**
     * Leaves one row per client id per chat, for installs that stored two before [upsert] refused
     * to (Bugsnag 6ac2ccde: a rescue racing a confirm put one id on two messages, and the chat
     * crashed on every open).
     *
     * A row still pending keeps the id, since its retry re-sends under it. Between two sent rows
     * the higher `message_id` keeps it, since the misassigned row is the older message. Between two
     * unsent rows, whose ids are `-nowMs`, it is only a deterministic pick: nothing on disk says
     * which one the id belongs to. A sent row that loses the id gives up only its item key's
     * stability across SENDING→SENT, which it is long past; an unsent row gives up its retry.
     *
     * Run once per process before the first refresh, beside [failInterruptedSends].
     *
     * Checked first with [hasDuplicateClientIds], because the repair's correlated subquery
     * searches the whole chat for every row holding a client id, which is every message this
     * device has sent: 40 chats of 1,000 rows took 1.1 s on the JVM's SQLite, against 8 ms for the
     * check's one pass. Nothing writes a duplicate any more, so after the first login on this
     * version only the check runs.
     */
    @Transaction
    suspend fun clearDuplicateClientIds() {
        if (hasDuplicateClientIds()) clearDuplicateClientIdsUnchecked()
    }

    /** Whether any chat holds two rows under one client id. See [clearDuplicateClientIds]. */
    @Query("""
        SELECT EXISTS(
            SELECT 1 FROM chat_messages
            WHERE pending_client_id_hex IS NOT NULL
            GROUP BY chat_id_hex, pending_client_id_hex
            HAVING COUNT(*) > 1
        )
    """)
    suspend fun hasDuplicateClientIds(): Boolean

    /** The repair itself, without the check. Call [clearDuplicateClientIds]. */
    @Query("""
        UPDATE chat_messages SET pending_client_id_hex = NULL
        WHERE pending_client_id_hex IS NOT NULL
          AND EXISTS (
            SELECT 1 FROM chat_messages AS other
            WHERE other.chat_id_hex = chat_messages.chat_id_hex
              AND other.pending_client_id_hex = chat_messages.pending_client_id_hex
              AND other.message_id != chat_messages.message_id
              AND (
                (other.status != 'SENT' AND chat_messages.status = 'SENT')
                OR ((other.status != 'SENT') = (chat_messages.status != 'SENT')
                    AND other.message_id > chat_messages.message_id)
              )
          )
    """)
    suspend fun clearDuplicateClientIdsUnchecked()

    /**
     * The optimistic row is written before the server has stamped the message, so every
     * server-assigned field is written here — `event_sequence` included. Leaving it at the pending
     * row's 0 would keep a sent message looking unacknowledged until some later fetch of the chat
     * overwrote the row, which is what the edit/delete guards and last-writer-wins read it for.
     */
    @Query("""
        UPDATE chat_messages
        SET message_id = :newMessageId,
            timestamp_epoch_ms = :newTimestampMs,
            unread_seq = :newUnreadSeq,
            event_sequence = :newEventSequence,
            status = 'SENT'
        WHERE chat_id_hex = :chatIdHex AND pending_client_id_hex = :clientIdHex AND status != 'SENT'
    """)
    suspend fun updatePendingToConfirmed(
        chatIdHex: String,
        clientIdHex: String,
        newMessageId: Long,
        newTimestampMs: Long,
        newUnreadSeq: Long,
        newEventSequence: Long,
    )

    /**
     * Settles the pending row of [clientIdHex] as [serverMessage].
     *
     * [replaceContent] is for a photo, whose optimistic row carries the local file rather than the
     * blob; the confirmed row takes the server's content. When the server's copy of the message
     * already arrived over the event stream, which a long upload makes likely, the pending row is
     * dropped in its favour instead of being renumbered onto an existing key.
     *
     * Only an unsent row is settled. The rescue in [upsertRescuingPending] can hand [clientIdHex]
     * to the server's copy of a different message: a photo excluded from the pending rows leaves
     * a text with no content match, and the oldest-first pass gives the text's id to the photo's
     * copy. Matching that `SENT` row here would renumber the photo into the text's message, or
     * delete it, and an encrypted send would pair the photo's plaintext with the text's
     * ciphertext.
     *
     * [followingClientIdHexes] are the rows posted after this one in the same send, in order. They
     * still carry the time the send was tapped, which is earlier than the server's time for this
     * row by the length of the upload, so confirming this row alone would move it below them. They
     * take the server's time plus their place in the send instead, in the same transaction, so the
     * send keeps its order and its stack on every frame. Sends tapped after this one, in this send or
     * a later one, move by [keepLaterSendsBelow] first, so a later text stays after the photos.
     */
    @Transaction
    suspend fun confirmPendingMessage(
        chatIdHex: String,
        clientIdHex: String,
        serverMessage: ChatMessageEntity,
        replaceContent: Boolean = false,
        followingClientIdHexes: List<String> = emptyList(),
    ) {
        getUnsentByClientId(chatIdHex, clientIdHex)?.let { keepLaterSendsBelow(it, serverMessage.timestampEpochMs) }
        followingClientIdHexes.forEachIndexed { i, following ->
            restampUnsent(chatIdHex, following, serverMessage.timestampEpochMs + i + 1)
        }
        if (exists(chatIdHex, serverMessage.messageId)) {
            // The stream's copy can carry the same client id, so only the pending row goes.
            deletePendingExcept(chatIdHex, clientIdHex, serverMessage.messageId)
            return
        }
        updatePendingToConfirmed(
            chatIdHex = chatIdHex,
            clientIdHex = clientIdHex,
            newMessageId = serverMessage.messageId,
            newTimestampMs = serverMessage.timestampEpochMs,
            newUnreadSeq = serverMessage.unreadSeq,
            newEventSequence = serverMessage.eventSequence,
        )
        // An encrypted send went out as ciphertext; the row keeps its plaintext and gains the
        // ciphertext beside it. Written as a row rather than in the UPDATE above, since Room would
        // expand a list parameter into an IN clause.
        if (serverMessage.encryptionState != null || replaceContent) {
            // By message id, not client id: when the UPDATE matched nothing, the client id can
            // still be on a sent row that isn't this message.
            val confirmed = getMessage(chatIdHex, serverMessage.messageId) ?: return
            insert(
                confirmed.copy(
                    contentJson = if (replaceContent) serverMessage.contentJson else confirmed.contentJson,
                    ciphertextJson = serverMessage.ciphertextJson,
                    encryptionState = serverMessage.encryptionState,
                )
            )
        }
    }

    /** The row of [clientIdHex] in [chatIdHex] if it is not yet `SENT`. One row holds a client id per chat. */
    @Query("SELECT * FROM chat_messages WHERE chat_id_hex = :chatIdHex AND pending_client_id_hex = :clientIdHex AND status != 'SENT' LIMIT 1")
    suspend fun getUnsentByClientId(chatIdHex: String, clientIdHex: String): ChatMessageEntity?

    /** [senderIdHex]'s rows in [chatIdHex] not yet `SENT` that sort after the given position, in transcript order. */
    @Query("""
        SELECT * FROM chat_messages
        WHERE chat_id_hex = :chatIdHex AND sender_id_hex = :senderIdHex AND status != 'SENT'
          AND (timestamp_epoch_ms > :timestampMs OR (timestamp_epoch_ms = :timestampMs AND message_id > :messageId))
        ORDER BY timestamp_epoch_ms ASC, message_id ASC
    """)
    suspend fun getUnsentAfter(chatIdHex: String, senderIdHex: String, timestampMs: Long, messageId: Long): List<ChatMessageEntity>

    @Query("UPDATE chat_messages SET timestamp_epoch_ms = :timestampMs WHERE chat_id_hex = :chatIdHex AND message_id = :messageId")
    suspend fun setTimestamp(chatIdHex: String, messageId: Long, timestampMs: Long)

    /**
     * Keeps the sends tapped after [settled] below it once it takes the server's time,
     * [serverTimestampMs]. Call before [settled] is replaced or renumbered, since its position is
     * read from it.
     *
     * An unsent row holds the time its send was tapped. The server's time for a settled send is
     * later by at least the round trip, and by the upload for a photo, so a later send still in
     * flight would otherwise sit above it until its own echo or confirm. Each of the sender's unsent
     * rows after [settled] takes the later of its own time and one past the row before it. Nothing
     * moves earlier, so the order between them holds whichever of the echo and the confirm lands
     * first.
     */
    @Transaction
    suspend fun keepLaterSendsBelow(settled: ChatMessageEntity, serverTimestampMs: Long) {
        val senderIdHex = settled.senderIdHex ?: return
        var previous = serverTimestampMs
        for (row in getUnsentAfter(settled.chatIdHex, senderIdHex, settled.timestampEpochMs, settled.messageId)) {
            previous = maxOf(row.timestampEpochMs, previous + 1)
            if (previous != row.timestampEpochMs) setTimestamp(row.chatIdHex, row.messageId, previous)
        }
    }

    /** The latest time among [senderIdHex]'s rows in [chatIdHex], leaving out the rows under [clientIdHex]. */
    @Query("""
        SELECT MAX(timestamp_epoch_ms) FROM chat_messages
        WHERE chat_id_hex = :chatIdHex AND sender_id_hex = :senderIdHex
          AND (pending_client_id_hex IS NULL OR pending_client_id_hex != :clientIdHex)
    """)
    suspend fun latestTimestampFrom(chatIdHex: String, senderIdHex: String, clientIdHex: String): Long?

    /**
     * Writes a send's optimistic row below every row its sender already has in the chat, and
     * returns the row as written.
     *
     * The row holds the time the send was tapped, while an earlier send that has settled holds the
     * server's time, which is later by the round trip and any lead of the server's clock over this
     * device's. A send tapped before that time but written after the earlier one settled would sit
     * above it until its own echo; [keepLaterSendsBelow] can't move it, since the row didn't exist
     * yet. It takes one past the sender's latest row instead. A rewrite of the same send, under its
     * client id, doesn't count itself.
     *
     * A one-shot written again under its client id, as a post tried again is, has one row. The row
     * an earlier try left unsent is replaced by this one: [upsert] would otherwise write this one
     * without the id, a second row nothing settles until the sweep at the next login. A row the
     * server confirmed is the send's row already, so it is returned and nothing is written.
     */
    @Transaction
    suspend fun insertPending(entity: ChatMessageEntity): ChatMessageEntity {
        val senderIdHex = entity.senderIdHex
        val clientIdHex = entity.pendingClientIdHex
        if (entity.status == MessageStatus.SENDING_ONCE && clientIdHex != null) {
            getByClientId(entity.chatIdHex, clientIdHex)?.takeIf { it.status == MessageStatus.SENT }?.let { return it }
            deletePendingExcept(entity.chatIdHex, clientIdHex, keepMessageId = entity.messageId)
        }
        val latest = if (senderIdHex != null && clientIdHex != null) {
            latestTimestampFrom(entity.chatIdHex, senderIdHex, clientIdHex)
        } else null
        val placed = if (latest != null && latest >= entity.timestampEpochMs) {
            entity.copy(timestampEpochMs = latest + 1)
        } else entity
        upsert(placed)
        return placed
    }

    /** Moves the unsent row of [clientIdHex] to [timestampMs]; a confirmed row keeps the server's time. */
    @Query(
        "UPDATE chat_messages SET timestamp_epoch_ms = :timestampMs " +
            "WHERE chat_id_hex = :chatIdHex AND pending_client_id_hex = :clientIdHex " +
            "AND status IN ('SENDING', 'SENDING_ONCE', 'FAILED')"
    )
    suspend fun restampUnsent(chatIdHex: String, clientIdHex: String, timestampMs: Long)

    /**
     * [upsert] for a write that carries the viewer's own messages. A pending row paired with a
     * server copy in [entities] is replaced by it, and its id moves onto that copy, so the row
     * keeps its item key from SENDING to SENT.
     *
     * Only the paired rows go. A send whose copy is not in this write, typically one still in
     * flight when the stream delivers an earlier send's copy, stays `SENDING` until its own
     * confirm or failure settles it.
     *
     * The read and the write share this transaction. Read outside it, a send confirmed in between
     * keeps its id on the confirmed row while the rescue hands the same id to a second message.
     *
     * [echoedClientIds] maps the message id of a copy in [entities] to the client id the server
     * echoed on it, the one its sender passed with the send. An own copy that carries one pairs by
     * that id alone: with this device's sending or failed row holding it ([getUnsentByClientIds])
     * whatever the row's content or upload state, or else with nothing, and it is stored like any
     * other message. It never enters the content pass below, which could hand it the id of a
     * different send of the same text. Sends tapped after the row it settles stay below it, see
     * [keepLaterSendsBelow].
     *
     * The content pass is for own copies without an echoed id: messages sent before the server
     * echoed one, or by a client that sent none. Only a message this device has not stored can be
     * a pending row's server copy there; a stored one was confirmed already or came from another
     * device. A pending row first takes the unstored message with the same content, which holds
     * for text since both sides serialize the same content. Photos still sending are excluded from
     * that pass by the `pending_media` filter, so a row left over is a text send whose content
     * matched nothing: usually its own copy is not on this page, or the server normalised the
     * text. Leftovers pair with the remaining unstored messages oldest first, because in-flight
     * sends arrive in send order. That pass can hand the id to any of them, including another
     * device's message, a photo's copy, or an encrypted copy still waiting for its key.
     *
     * A row whose client id is in [pairedByEchoOnly] takes no part in that pass: only a copy
     * echoing the id settles it.
     */
    @Transaction
    suspend fun upsertRescuingPending(
        chatIdHex: String,
        selfIdHex: String,
        entities: List<ChatMessageEntity>,
        echoedClientIds: Map<Long, String> = emptyMap(),
        pairedByEchoOnly: () -> Set<String> = { emptySet() },
    ) {
        val own = entities.filter { it.senderIdHex == selfIdHex }
        val rescued = HashMap<Long, String>()

        val echoes = own.filter { it.messageId in echoedClientIds }
        if (echoes.isNotEmpty()) {
            val unsent = getUnsentByClientIds(chatIdHex, selfIdHex, echoes.map { echoedClientIds.getValue(it.messageId) })
                .mapNotNullTo(HashSet()) { it.pendingClientIdHex }
            for (echo in echoes) {
                val clientIdHex = echoedClientIds.getValue(echo.messageId)
                if (clientIdHex !in unsent) continue
                // Read again, not from the query above: an earlier echo in this write can have moved it.
                getUnsentByClientId(chatIdHex, clientIdHex)?.let { keepLaterSendsBelow(it, echo.timestampEpochMs) }
                deletePendingExcept(chatIdHex, clientIdHex, keepMessageId = echo.messageId)
                rescued[echo.messageId] = clientIdHex
            }
        }

        // Read after the deletes above, so a row already settled by its id is not paired twice.
        // Asked after the rows are read, so it covers every row among them.
        val pendingRows = getPendingRows(chatIdHex).let { rows ->
            val exact = pairedByEchoOnly()
            rows.filterNot { it.pendingClientIdHex in exact }
        }
        val claimants = own
            .filter { it.messageId !in echoedClientIds && it.pendingClientIdHex == null && !exists(chatIdHex, it.messageId) }
            .sortedWith(compareBy<ChatMessageEntity> { it.timestampEpochMs }.thenBy { it.messageId })
            .toMutableList()
        val byContent = HashMap<Long, String>()
        val unmatched = ArrayList<ChatMessageEntity>()
        for (row in pendingRows) {
            val match = claimants.firstOrNull { it.contentJson == row.contentJson }
            if (match != null) {
                claimants.remove(match)
                byContent[match.messageId] = row.pendingClientIdHex!!
            } else {
                unmatched += row
            }
        }
        unmatched.zip(claimants).forEach { (row, claimant) -> byContent[claimant.messageId] = row.pendingClientIdHex!! }
        if (byContent.isNotEmpty()) deleteReplacedPending(chatIdHex, byContent.values.toList())
        rescued += byContent
        upsert(entities.map { entity -> rescued[entity.messageId]?.let { entity.copy(pendingClientIdHex = it) } ?: entity })
    }

    /**
     * Sets the status of the unsent row holding [clientIdHex] and returns how many rows changed. A
     * `SENT` row is left alone: its echo got there before the request's own answer, so the server
     * has the message whatever that answer says. Returns 0 then, and when no row holds the id.
     *
     * A `SENDING_ONCE` row is left alone too when [status] is `FAILED` or `SENDING`: failed, the
     * transcript would offer a retry its send has none for, and `SENDING` is where a retry starts.
     */
    @Query("""
        UPDATE chat_messages SET status = :status
        WHERE chat_id_hex = :chatIdHex AND pending_client_id_hex = :clientIdHex AND status != 'SENT'
          AND NOT (status = 'SENDING_ONCE' AND :status IN ('SENDING', 'FAILED'))
    """)
    suspend fun updatePendingStatus(chatIdHex: String, clientIdHex: String, status: MessageStatus): Int

    @Query("DELETE FROM chat_messages")
    suspend fun deleteAll()
}
