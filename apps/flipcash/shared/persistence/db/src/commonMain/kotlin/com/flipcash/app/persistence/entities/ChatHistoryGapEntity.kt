package com.flipcash.app.persistence.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Message ids the server holds below a chat's newest stored page that are not stored: the hole a
 * newest page leaves when it lands above stored history. One open gap per chat.
 *
 * Both bounds are exclusive: the hole is `after_id + 1 until before_id`. An [afterId] of 0 means
 * the hole runs down to the chat's first message (message ids start at 1).
 *
 * While the row exists, the transcript serves nothing below [beforeId] except pending rows, and
 * paging back fetches from [beforeId] until a page reaches [afterId] and closes it.
 */
@Entity(tableName = "chat_history_gap")
data class ChatHistoryGapEntity(
    @PrimaryKey
    @ColumnInfo(name = "chat_id_hex")
    val chatIdHex: String,
    @ColumnInfo(name = "after_id")
    val afterId: Long,
    @ColumnInfo(name = "before_id")
    val beforeId: Long,
)
