package com.flipcash.app.messenger.internal

import com.flipcash.services.models.chat.ChatId

/**
 * Which read to send for one chat. Only a message newer than any seen sends a read, at most one is
 * in flight, and messages seen during it go as one read of the newest once it ends. A read always
 * names the newest message seen, so it never goes below one already sent: the device stores the
 * pointer before the call, and an older one would move it back.
 *
 * A failed read goes again with the next newer message, as on iOS (`PendingReadPointer`), not on
 * every report: offline, scrolling over rows already seen would send one read per row. A read the
 * server never took is also re-sent by the feed sync's report of unreported pointers.
 *
 * Not thread-safe: the chat's view model calls it only from the main thread.
 */
internal class ReadPointerMark {
    private var chatId: ChatId? = null
    private var seen = 0L
    private var inFlight = false

    /** Records [messageId] as seen in [chatId]; the read to send now, or null when none is due. */
    fun report(chatId: ChatId, messageId: Long): Long? {
        if (chatId != this.chatId) {
            this.chatId = chatId
            seen = 0L
            inFlight = false
        }
        if (messageId <= seen) return null
        seen = messageId
        if (inFlight) return null
        inFlight = true
        return seen
    }

    /**
     * The read of [messageId] in [chatId] ended, taken or not; the read to send next, or null. A
     * newer message seen while it ran goes now, and covers this one whether it failed or not.
     */
    fun ended(chatId: ChatId, messageId: Long): Long? {
        if (chatId != this.chatId) return null
        if (seen > messageId) return seen
        inFlight = false
        return null
    }
}
