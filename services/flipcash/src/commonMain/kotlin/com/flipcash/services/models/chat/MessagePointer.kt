package com.flipcash.services.models.chat

import com.getcode.opencode.model.core.ID
import kotlin.time.Instant

data class MessagePointer(
    val type: PointerType,
    val userId: ID,
    val value: Long,
    val timestamp: Instant,
    // The unread_seq of the message at [value], from messaging.v1.Pointer.unread_seq. Set only on a
    // READ pointer the server recorded it for, never on DELIVERED. Null means absent; 0 is a real
    // value.
    val unreadSeq: Long? = null,
)

/**
 * One pointer move in a BatchAdvancePointer call: the [type] pointer in [chatId] moves to
 * [messageId]. The server takes DELIVERED and READ only.
 */
data class PointerAdvance(
    val chatId: ChatId,
    val type: PointerType,
    val messageId: Long,
)

enum class PointerType {
    UNKNOWN,
    SENT,
    DELIVERED,
    READ,
}
