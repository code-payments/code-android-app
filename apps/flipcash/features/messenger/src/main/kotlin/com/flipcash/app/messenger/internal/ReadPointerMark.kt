package com.flipcash.app.messenger.internal

import com.flipcash.services.models.chat.ChatId

/**
 * Which read to send for one chat: the newest message seen, the newest sent or in flight, and
 * the newest the server took. Only a read the server took counts as made, so after a failure the
 * next report sends the newest message seen again. Never sends below a read already sent: the
 * device stores the pointer before the call, and an older one would move it back.
 */
internal class ReadPointerMark {
    private var chatId: ChatId? = null
    private var seen = 0L
    private var sent = 0L
    private var taken = 0L

    /** Records [messageId] as seen in [chatId]; the read to send, or null when none is due. */
    fun report(chatId: ChatId, messageId: Long): Long? {
        if (chatId != this.chatId) {
            this.chatId = chatId
            seen = 0L
            sent = 0L
            taken = 0L
        }
        seen = maxOf(seen, messageId)
        if (seen <= sent) return null
        sent = seen
        return seen
    }

    /** The server took the read of [messageId] in [chatId]. */
    fun taken(chatId: ChatId, messageId: Long) {
        if (chatId == this.chatId) taken = maxOf(taken, messageId)
    }

    /** The read of [messageId] in [chatId] failed; a newer one sent since it still stands. */
    fun failed(chatId: ChatId, messageId: Long) {
        if (chatId == this.chatId && sent == messageId) sent = taken
    }
}
