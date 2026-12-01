package com.flipcash.app.persistence.dao

import androidx.paging.PagingSource
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.flipcash.app.persistence.converters.ChatRulesSerialized
import com.flipcash.app.persistence.entities.ChatMetadataEntity
import com.flipcash.services.models.chat.MediaItem
import kotlinx.coroutines.flow.Flow

/** A chat the server holds as archived for the viewer. */
data class ArchivedChatRow(
    @ColumnInfo(name = "chat_id_hex") val chatIdHex: String,
    @ColumnInfo(name = "archived_at_epoch_ms") val archivedAtEpochMs: Long,
)

@Dao
interface ChatMetadataDao {

    @Query("SELECT * FROM chat_metadata ORDER BY last_activity_epoch_ms DESC")
    fun observeAll(): Flow<List<ChatMetadataEntity>>

    /**
     * The merged conversation list, as a Paging source.
     *
     * One ordering across every type in [chatTypes] — a group ranks against DMs by activity like
     * anything else, so ordering per type and interleaving afterwards would put it in the wrong
     * place. `chat_id_hex` breaks a tie: Paging asks for the next page by offset, and an order
     * that is not total lets two rows swap between page loads, which duplicates one and loses the
     * other.
     *
     * Chats you are not in are filtered here rather than in the projection so they do not consume
     * a page slot.
     */
    @Query(
        "SELECT * FROM chat_metadata WHERE chat_type IN (:chatTypes) " +
            "AND is_hidden = 0 AND is_member = 1 " +
            "ORDER BY last_activity_epoch_ms DESC, chat_id_hex DESC"
    )
    fun observeFeedPaged(chatTypes: List<String>): PagingSource<Int, ChatMetadataEntity>

    /** The chats of [chatType] this device still considers you a member of. */
    @Query("SELECT chat_id_hex FROM chat_metadata WHERE chat_type = :chatType AND is_member = 1")
    suspend fun getChatIdsOfType(chatType: String): List<String>

    /**
     * Sets membership without disturbing the rest of the row. Leaving a group keeps its title,
     * rules and transcript — the gate reads them to decide what a non-member is allowed to see.
     */
    @Query("UPDATE chat_metadata SET is_member = :isMember WHERE chat_id_hex = :chatIdHex")
    suspend fun updateMembership(chatIdHex: String, isMember: Boolean)

    /** The roster version already applied to [chatIdHex], or null when the chat is not stored. */
    @Query("SELECT roster_version FROM chat_metadata WHERE chat_id_hex = :chatIdHex")
    suspend fun getRosterVersion(chatIdHex: String): Long?

    @Query("SELECT * FROM chat_metadata WHERE chat_id_hex = :chatIdHex")
    suspend fun getById(chatIdHex: String): ChatMetadataEntity?

    /**
     * One chat's row, re-emitted whenever it changes.
     *
     * The chrome and the access gate read title, picture, member count, rules and membership off
     * this row, and every one of them moves under the user — a roster event changes the count, a
     * join flips membership. Room re-runs the query on any write to `chat_metadata`, so a screen
     * observing this needs nothing that polls.
     *
     * Emits `null` for a chat this device has not stored, which is the state a chat opened from a
     * link sits in until its sync lands.
     */
    @Query("SELECT * FROM chat_metadata WHERE chat_id_hex = :chatIdHex")
    fun observeById(chatIdHex: String): Flow<ChatMetadataEntity?>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entity: ChatMetadataEntity): Long

    /**
     * Overwrites only the columns the server owns, except that `last_activity_epoch_ms` and
     * `last_message_id` are newer-wins: a feed response that was in flight while a stream event
     * advanced the row is older than the row, and must not roll it back. Activity only moves
     * forward (`MAX`); the message id is replaced only when strictly newer. `latest_event_sequence` and
     * `analytics_counted_through` are client-owned watermarks that no server payload
     * carries, so they are deliberately absent here. The roster and viewer-state columns
     * are absent too — they are versioned, and go through [updateRosterIfNewer] and
     * [updateViewerStateIfNewer].
     */
    @Query(
        "UPDATE chat_metadata SET chat_type = :chatType, " +
            "last_activity_epoch_ms = MAX(last_activity_epoch_ms, :lastActivityEpochMs), " +
            "last_message_id = CASE WHEN :lastMessageId IS NOT NULL " +
            "AND :lastMessageId > COALESCE(last_message_id, 0) " +
            "THEN :lastMessageId ELSE last_message_id END, " +
            "is_hidden = :isHidden, " +
            "title = :title, " +
            "description = :description, " +
            "picture_json = :pictureJson, " +
            "cover_picture_json = COALESCE(:coverPictureJson, cover_picture_json), " +
            // Never cleared: the creator is fixed at creation. Refreshed rather than insert-only so
            // a row stored before the column existed (DB v38) picks it up on the next sync.
            "creator_hex = COALESCE(:creatorHex, creator_hex), " +
            "rules_json = :rulesJson, " +
            "is_member = :isMember, " +
            "use_e2ee = :useE2ee, " +
            // Never cleared: privacy is fixed at creation, so a row rebuilt without it keeps it.
            "is_private = (is_private OR :isPrivate) " +
            "WHERE chat_id_hex = :chatIdHex"
    )
    suspend fun updateServerOwnedFields(
        chatIdHex: String,
        chatType: String,
        lastActivityEpochMs: Long,
        lastMessageId: Long?,
        isHidden: Boolean,
        title: String?,
        description: String?,
        pictureJson: MediaItem?,
        coverPictureJson: MediaItem?,
        creatorHex: String?,
        rulesJson: ChatRulesSerialized?,
        isMember: Boolean,
        useE2ee: Boolean,
        isPrivate: Boolean,
    )

    /**
     * Applies a roster snapshot only when it is strictly newer than the stored one.
     *
     * `RosterSummary.version` advances by exactly one on every membership change, so a write
     * carrying an older or equal version has nothing new to say. Guarding on it here is what
     * stops a `ChatMetadata` rebuilt from the database — which reports version 0 — from
     * clobbering a real member count on its way back through an upsert.
     */
    @Query(
        "UPDATE chat_metadata SET member_count = :memberCount, roster_version = :rosterVersion " +
            "WHERE chat_id_hex = :chatIdHex AND :rosterVersion > roster_version"
    )
    suspend fun updateRosterIfNewer(chatIdHex: String, memberCount: Long, rosterVersion: Long)

    /** The viewer-state version already applied to [chatIdHex], or null when the chat is not stored. */
    @Query("SELECT viewer_state_version FROM chat_metadata WHERE chat_id_hex = :chatIdHex")
    suspend fun getViewerStateVersion(chatIdHex: String): Long?

    /**
     * Applies a viewer state only when it is strictly newer than the stored one.
     *
     * `ViewerState.version` is what makes the state converge: stream delivery is not ordered, so
     * a mute and the unmute that followed it can arrive either way round, and applying the last
     * one to land would leave the wrong answer stored. Guarding on the version is also what stops
     * a [ChatMetadataEntity] rebuilt from this row — which reports the version it was read at —
     * from re-applying itself on the way back through an upsert.
     *
     * Both mute columns are written together so a switch between the two shapes clears the other.
     *
     * The archive rides the gate too: `ViewerState.settings.archive` is versioned with mute, so an
     * archive and the unarchive that followed it converge the same way. Returns the rows changed,
     * so a caller can tell an applied write from one the gate dropped.
     *
     * The viewer's grants ride the same gate. They are part of the same server-owned state and
     * carry no version of their own, so splitting them out would let a stale payload reinstate a
     * grant the newest one had withdrawn.
     *
     * A stored version of zero is the exception, and it has to be: the server only bumps the
     * version when the viewer's state changes, so a chat the viewer has never muted stays at
     * zero forever and a strict `>` would reject its every payload — including the grants riding
     * along with them. That is not hypothetical. `EditChat` is granted on chats at version zero,
     * and gating them out left the edit affordance permanently hidden on a group its owner could
     * in fact edit. Zero means nothing has ever been applied here, so anything the server sends
     * beats it. Ordering is lost for that first write, but two payloads at version zero describe
     * the same unchanged state, and the alternative is storing none of them. The strict gate
     * resumes as soon as a non-zero version lands.
     */
    @Query(
        "UPDATE chat_metadata SET mute_until_epoch_ms = :muteUntilEpochMs, " +
            "mute_forever = :muteForever, viewer_state_version = :version, " +
            "can_edit = :canEdit, can_invite = :canInvite, can_silence = :canSilence, can_ban = :canBan, can_pin = :canPin, " +
            "silence_until_epoch_ms = :silenceUntilEpochMs, silence_forever = :silenceForever, " +
            "archived_at_epoch_ms = :archivedAtEpochMs " +
            "WHERE chat_id_hex = :chatIdHex AND (:version > viewer_state_version OR viewer_state_version = 0)"
    )
    suspend fun updateViewerStateIfNewer(
        chatIdHex: String,
        muteUntilEpochMs: Long?,
        muteForever: Boolean,
        canEdit: Boolean,
        canInvite: Boolean,
        version: Long,
        // No default: a caller that forgot it would unarchive the chat.
        archivedAtEpochMs: Long?,
        canSilence: Boolean = false,
        canBan: Boolean = false,
        silenceUntilEpochMs: Long? = null,
        silenceForever: Boolean = false,
        canPin: Boolean = false,
    ): Int

    /** When the server says the viewer archived [chatIdHex]; null when not archived or not stored. */
    @Query("SELECT archived_at_epoch_ms FROM chat_metadata WHERE chat_id_hex = :chatIdHex")
    suspend fun getArchivedAt(chatIdHex: String): Long?

    /** The chats the server holds as archived for the viewer, with when each was archived. */
    @Query("SELECT chat_id_hex, archived_at_epoch_ms FROM chat_metadata WHERE archived_at_epoch_ms IS NOT NULL")
    fun observeArchived(): Flow<List<ArchivedChatRow>>

    /**
     * Writes the moderation grants alone, whatever version the row holds.
     *
     * The grants are the server's answer to who the viewer is in this chat, not an event with an
     * order to protect, and the columns arrive as 0 on a chat stored before they existed. Going
     * through [updateViewerStateIfNewer] would drop a fresh read whose version the row already holds,
     * which is every upgraded chat whose viewer state has not moved since.
     */
    @Query("UPDATE chat_metadata SET can_silence = :canSilence, can_ban = :canBan WHERE chat_id_hex = :chatIdHex")
    suspend fun updateModerationGrants(chatIdHex: String, canSilence: Boolean, canBan: Boolean)

    /**
     * Drops the viewer state, version and all.
     *
     * Leaving a chat clears the mute server-side, and the server sends nothing to say so. The
     * version goes back to zero with it: a rejoin starts the server's numbering over, so a
     * retained version would make the gate reject the new state and the old mute would survive a
     * chat the user has left and re-entered.
     *
     * The grants go with it. A chat the user is no longer in grants nothing, and leaving one
     * while holding an edit right would otherwise keep the affordance on screen. So does the
     * archive: the server clears it when the viewer leaves or is removed.
     */
    @Query(
        "UPDATE chat_metadata SET mute_until_epoch_ms = NULL, mute_forever = 0, " +
            "viewer_state_version = 0, can_edit = 0, can_invite = 0, can_silence = 0, can_ban = 0, can_pin = 0, " +
            "silence_until_epoch_ms = NULL, silence_forever = 0, archived_at_epoch_ms = NULL " +
            "WHERE chat_id_hex = :chatIdHex"
    )
    suspend fun clearViewerState(chatIdHex: String)

    /**
     * Stores a pin summary read from the server unless the stored one is newer. Equal or higher
     * [version] replaces; a lower one is dropped. A chat that has never had a pin reads as
     * version 0, so any summary beats it, and a metadata carrying no summary (which maps to
     * version 0, count 0, no latest) rewrites only that same empty state: a list RPC that omits
     * the summary can never clear a held one. One statement, so the compare and the write are
     * atomic.
     */
    @Query(
        "UPDATE chat_metadata SET pin_count = :count, pin_version = :version, latest_pin = :latestPin " +
            "WHERE chat_id_hex = :chatIdHex AND :version >= pin_version"
    )
    suspend fun mergePinSummary(chatIdHex: String, count: Int, version: Long, latestPin: ByteArray?)

    /**
     * Applies a `PinsChanged` summary only when [version] is strictly newer than the stored one,
     * returning whether a row changed. False also covers a chat with no row yet; its next feed or
     * `GetChat` read carries the summary.
     */
    @Query(
        "UPDATE chat_metadata SET pin_count = :count, pin_version = :version, latest_pin = :latestPin " +
            "WHERE chat_id_hex = :chatIdHex AND :version > pin_version"
    )
    suspend fun applyPinsChanged(chatIdHex: String, count: Int, version: Long, latestPin: ByteArray?): Int

    /**
     * Inserts a new chat, or refreshes an existing one's server-owned columns in place.
     *
     * Deliberately not a whole-row REPLACE: `latest_event_sequence` is the cursor the
     * client has actually applied from the event log, and `analytics_counted_through`
     * is the replay guard for received-message analytics. Neither is carried by a feed
     * payload, so replacing the row would reset both — the cursor to whatever the server
     * reported as its head (skipping every unapplied event on the next `GetDelta`) and
     * the analytics watermark to zero (re-counting messages already counted).
     */
    @Transaction
    suspend fun upsert(entity: ChatMetadataEntity) {
        if (insertIfAbsent(entity) != -1L) return
        updateServerOwnedFields(
            chatIdHex = entity.chatIdHex,
            chatType = entity.chatType,
            lastActivityEpochMs = entity.lastActivityEpochMs,
            lastMessageId = entity.lastMessageId,
            isHidden = entity.isHidden,
            title = entity.title,
            description = entity.description,
            pictureJson = entity.pictureJson,
            coverPictureJson = entity.coverPictureJson,
            creatorHex = entity.creatorHex,
            rulesJson = entity.rulesJson,
            isMember = entity.isMember,
            useE2ee = entity.useE2ee,
            isPrivate = entity.isPrivate,
        )
        updateRosterIfNewer(
            chatIdHex = entity.chatIdHex,
            memberCount = entity.memberCount,
            rosterVersion = entity.rosterVersion,
        )
        updateViewerStateIfNewer(
            chatIdHex = entity.chatIdHex,
            muteUntilEpochMs = entity.muteUntilEpochMs,
            muteForever = entity.muteForever,
            canEdit = entity.canEdit,
            canInvite = entity.canInvite,
            version = entity.viewerStateVersion,
            archivedAtEpochMs = entity.archivedAtEpochMs,
            canSilence = entity.canSilence,
            canBan = entity.canBan,
            silenceUntilEpochMs = entity.silenceUntilEpochMs,
            silenceForever = entity.silenceForever,
            canPin = entity.canPin,
        )
        mergePinSummary(
            chatIdHex = entity.chatIdHex,
            count = entity.pinCount,
            version = entity.pinVersion,
            latestPin = entity.latestPin,
        )
    }

    @Transaction
    suspend fun upsert(entities: List<ChatMetadataEntity>) {
        for (entity in entities) upsert(entity)
    }

    @Query("SELECT last_activity_epoch_ms FROM chat_metadata WHERE chat_id_hex = :chatIdHex")
    suspend fun getLastActivity(chatIdHex: String): Long?

    @Query("UPDATE chat_metadata SET last_activity_epoch_ms = :epochMs WHERE chat_id_hex = :chatIdHex")
    suspend fun updateLastActivity(chatIdHex: String, epochMs: Long)

    @Query("SELECT last_message_id FROM chat_metadata WHERE chat_id_hex = :chatIdHex")
    suspend fun getLastMessageId(chatIdHex: String): Long?

    @Query("UPDATE chat_metadata SET last_message_id = :messageId WHERE chat_id_hex = :chatIdHex")
    suspend fun updateLastMessageId(chatIdHex: String, messageId: Long)

    /**
     * Raises the chat's cursor to [sequence], never lowers it. The stream reads the cursor before
     * it writes, so a catch-up that lands between the two must not be undone.
     */
    @Query(
        "UPDATE chat_metadata SET latest_event_sequence = MAX(latest_event_sequence, :sequence) " +
            "WHERE chat_id_hex = :chatIdHex"
    )
    suspend fun updateLatestEventSequence(chatIdHex: String, sequence: Long)

    @Query("SELECT latest_event_sequence FROM chat_metadata WHERE chat_id_hex = :chatIdHex")
    suspend fun getLatestEventSequence(chatIdHex: String): Long?

    /**
     * The catch-up write: one statement, so a catch-up costs the list one invalidation instead of
     * three, and idempotent, so one that learns nothing costs it none.
     *
     * - `latest_event_sequence` only moves forward.
     * - `last_message_id` and `last_activity_epoch_ms` move only when [messageId] is strictly newer
     *   than the stored `last_message_id`. A feed sync has usually written the same message
     *   already, and re-stamping its activity from the message's own timestamp (which can differ
     *   from the server's `last_activity`) reordered rows that had nothing new.
     * - Even when the message is newer, `last_activity_epoch_ms` never moves backwards: `MAX`.
     *
     * The `WHERE` guard turns the no-op case into zero changed rows, which SQLite does not report
     * to Room's invalidation tracker. Pass `0` for [latestEventSequence] or [messageId] to leave
     * that half alone.
     */
    @Query(
        "UPDATE chat_metadata SET " +
            "latest_event_sequence = MAX(latest_event_sequence, :latestEventSequence), " +
            "last_activity_epoch_ms = CASE WHEN :messageId > COALESCE(last_message_id, 0) " +
            "THEN MAX(last_activity_epoch_ms, :timestampEpochMs) ELSE last_activity_epoch_ms END, " +
            "last_message_id = CASE WHEN :messageId > COALESCE(last_message_id, 0) " +
            "THEN :messageId ELSE last_message_id END " +
            "WHERE chat_id_hex = :chatIdHex AND (" +
            ":latestEventSequence > latest_event_sequence " +
            "OR :messageId > COALESCE(last_message_id, 0))"
    )
    suspend fun applyCatchUp(
        chatIdHex: String,
        latestEventSequence: Long,
        messageId: Long,
        timestampEpochMs: Long,
    )

    @Query("SELECT chat_type FROM chat_metadata WHERE chat_id_hex = :chatIdHex")
    suspend fun getChatType(chatIdHex: String): String?

    /**
     * A group's name, or null when the chat is not stored or is a DM.
     *
     * The two nulls read the same here on purpose: a DM has no title to return, so a caller that
     * wants one is asking about a group either way.
     */
    @Query("SELECT title FROM chat_metadata WHERE chat_id_hex = :chatIdHex")
    suspend fun getTitle(chatIdHex: String): String?

    @Query("SELECT analytics_counted_through FROM chat_metadata WHERE chat_id_hex = :chatIdHex")
    suspend fun getAnalyticsCountedThrough(chatIdHex: String): Long?

    // MAX() keeps the watermark monotonic even if an out-of-order write lands.
    @Query(
        "UPDATE chat_metadata SET analytics_counted_through = MAX(analytics_counted_through, :messageId) " +
            "WHERE chat_id_hex = :chatIdHex"
    )
    suspend fun advanceAnalyticsCountedThrough(chatIdHex: String, messageId: Long)

    @Query("UPDATE chat_metadata SET is_hidden = :hidden WHERE chat_id_hex = :chatIdHex")
    suspend fun updateHidden(chatIdHex: String, hidden: Boolean)

    /**
     * Applied unconditionally, unlike [updateRosterIfNewer] and [updateViewerStateIfNewer]:
     * `MetadataUpdate.TitleChanged` carries no version, so there is nothing to gate on. Delivery
     * is best-effort; a client that suspects a miss refetches via `GetChat` rather than relying
     * on this to converge on its own.
     */
    @Query("UPDATE chat_metadata SET title = :title WHERE chat_id_hex = :chatIdHex")
    suspend fun updateTitle(chatIdHex: String, title: String)

    /**
     * Unconditional, for the same reason as [updateTitle]: `MetadataUpdate.DescriptionChanged`
     * carries no version. Null clears the column; the caller maps the wire's empty string to it.
     */
    @Query("UPDATE chat_metadata SET description = :description WHERE chat_id_hex = :chatIdHex")
    suspend fun updateDescription(chatIdHex: String, description: String?)

    /** Unconditional, for the same reason as [updateTitle]: `MetadataUpdate.PictureChanged` carries no version. */
    @Query("UPDATE chat_metadata SET picture_json = :pictureJson WHERE chat_id_hex = :chatIdHex")
    suspend fun updatePicture(chatIdHex: String, pictureJson: MediaItem)

    /** Unconditional, like [updatePicture]: `MetadataUpdate.CoverPictureChanged` carries no version. */
    @Query("UPDATE chat_metadata SET cover_picture_json = :coverPictureJson WHERE chat_id_hex = :chatIdHex")
    suspend fun updateCoverPicture(chatIdHex: String, coverPictureJson: MediaItem)

    /**
     * Unconditional, for the same reason as [updateTitle]: `MetadataUpdate.RulesChanged` carries no
     * version. The wire carries the full replacement rules, so this overwrites the column.
     */
    @Query("UPDATE chat_metadata SET rules_json = :rulesJson WHERE chat_id_hex = :chatIdHex")
    suspend fun updateRules(chatIdHex: String, rulesJson: ChatRulesSerialized?)

    @Query("DELETE FROM chat_metadata")
    suspend fun deleteAll()
}
