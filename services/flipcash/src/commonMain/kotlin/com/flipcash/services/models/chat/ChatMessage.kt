package com.flipcash.services.models.chat

import com.flipcash.services.chat.MessageEncryption
import com.getcode.opencode.model.core.ID
import kotlin.time.Instant

data class ChatMessage(
    val messageId: Long,
    val senderId: ID?,
    val content: List<MessageContent>,
    val timestamp: Instant,
    val unreadSeq: Long,
    val lastEditedTs: Instant? = null,
    val eventSequence: Long = 0,
    val reactions: ReactionSummary? = null,
    val isFromSelf: Boolean = false,
    val deliveryStatus: DeliveryStatus = DeliveryStatus.SENT,
    val pendingClientIdHex: String? = null,
    // Set when this copy was redacted for the viewer: it exists, but its content is a
    // placeholder. See messaging.v1.Message.redacted.
    val redacted: Boolean = false,
    // Null for a plaintext message. For an end-to-end encrypted one, whether it was opened on this
    // device; [content] holds the plaintext only when it was.
    val encryption: MessageEncryption? = null,
    // The id the sender gave SendMessage, from messaging.v1.Message.client_message_id. Null on a
    // message the server wrote (cash, system, Flipcash team), one sent before the field existed,
    // and a redacted copy. Not unique: match it only against this device's own pending sends, by
    // [senderId] and value. Separate from [pendingClientIdHex], which is this device's local
    // optimistic send.
    val clientMessageId: ClientMessageId? = null,
)
