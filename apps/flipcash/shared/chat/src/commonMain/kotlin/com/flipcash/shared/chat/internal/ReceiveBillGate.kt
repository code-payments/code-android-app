package com.flipcash.shared.chat.internal

import com.flipcash.services.models.chat.ChatId
import com.getcode.utils.TraceType
import com.getcode.utils.trace

/** What the gate needs to know about a message: its id, server time, and whether it is cash for this user. */
internal class BillCandidate(
    val messageId: Long,
    val timestampMs: Long,
    val billable: Boolean,
)

/**
 * Decides which incoming cash earns a receive bill, from the chat the viewer is watching.
 *
 * A **watch** is one unbroken stretch where one chat is the visible chat and the app is in the
 * foreground. It ends when either stops, or when a full-screen destination covers the chat; a
 * sheet or dialog does not end it. Coming back starts a new watch, never a continuation, so a
 * chat that goes null and back to itself is a new watch.
 *
 * The **anchor** is the server time of the first ping heard in the watch, unset until then. It is
 * compared with message timestamps, never with this device's clock. A message sent before the
 * watch's first ping is something the viewer was not there for, and is not billed.
 *
 * **Seen** holds (chat, message id) for the life of the process, so each message is decided at
 * most once and a stream replay after a catch-up cannot bill it again.
 *
 * The gate decides only whether a message bills. Whether a bill may appear (the flag, a sheet on
 * top, a bill already up) is the screen's call, made after the gate has recorded the message, so a
 * payment dropped there is never queued.
 */
internal class ReceiveBillGate {
    private val lock = Any()
    private val seen = HashSet<Pair<ChatId, Long>>()

    private var activeChat: ChatId? = null
    private var foreground = true
    private var covered = false
    private val coveredChats = HashSet<ChatId>()

    private var watchChat: ChatId? = null
    private var anchorMs: Long? = null

    /** The chat being watched now, if any. */
    val watching: ChatId? get() = synchronized(lock) { watchChat }

    fun setActiveChat(chatId: ChatId?) = synchronized(lock) {
        activeChat = chatId
        refreshWatch()
    }

    fun setForeground(on: Boolean) = synchronized(lock) {
        foreground = on
        refreshWatch()
    }

    /** True while a full-screen destination, or a step that replaces the conversation, is over the chat. */
    fun setCovered(on: Boolean) = synchronized(lock) {
        covered = on
        refreshWatch()
    }

    /**
     * Whether a full-screen destination covers [chatId]'s screen. Kept per chat, so a screen that is
     * torn down after another chat has become the active one cannot mark that chat covered.
     */
    fun setChatCovered(chatId: ChatId, on: Boolean) = synchronized(lock) {
        if (on) coveredChats.add(chatId) else coveredChats.remove(chatId)
        refreshWatch()
    }

    /** A ping from the stream; [serverTimeMs] is its server timestamp. Only the first of a watch counts. */
    fun onPing(serverTimeMs: Long) = synchronized(lock) {
        if (watchChat != null && anchorMs == null) {
            anchorMs = serverTimeMs
            log("anchor set chat=$watchChat anchorTs=$serverTimeMs")
        }
    }

    /**
     * A message delivered live. Returns true if it earns a bill. It joins seen when it is in the
     * watched chat, whether or not it bills.
     *
     * @param storedBefore whether a row for it was stored before this write.
     * @param kind the chat's kind, for the log line only.
     */
    fun live(chatId: ChatId, message: BillCandidate, storedBefore: Boolean, kind: String = "?"): Boolean =
        synchronized(lock) {
            val verdict = when {
                chatId != watchChat -> Verdict("not-watched", false)
                !seen.add(chatId to message.messageId) -> Verdict("already-seen", false)
                !message.billable -> Verdict("not-billable", false)
                !storedBefore -> Verdict("bill:first-time-row", true)
                anchorMs == null -> Verdict("skip:stored-before-no-anchor", false)
                message.timestampMs >= anchorMs!! -> Verdict("bill:stored-before-at-or-after-anchor", true)
                else -> Verdict("skip:stored-before-older-than-anchor", false)
            }
            log(
                "live chat=$chatId kind=$kind msg=${message.messageId} msgTs=${message.timestampMs} " +
                    "storedBefore=$storedBefore seen=${verdict.reason == "already-seen"} anchor=$anchorMs " +
                    "watching=$watchChat verdict=${verdict.reason}",
            )
            verdict.bills
        }

    private class Verdict(val reason: String, val bills: Boolean)

    /**
     * A recovery catch-up (reconnect or gap fill) finished writing [stored], the messages of
     * [chatId] now in the store. Everything at or after the anchor that is not yet seen joins
     * seen; the highest billable id of them is returned. Null when there is nothing to bill, or no
     * watch with an anchor is running on [chatId].
     *
     * @param trigger what ran the catch-up, and @param kind the chat's kind, for the log line only.
     */
    fun recover(chatId: ChatId, stored: List<BillCandidate>, trigger: String = "?", kind: String = "?"): Long? =
        synchronized(lock) {
            val anchor = anchorMs
            if (chatId != watchChat || anchor == null) {
                log("recover chat=$chatId kind=$kind trigger=$trigger watching=$watchChat anchor=$anchorMs billed=none reason=no-watch-or-anchor")
                return null
            }
            var chosen: Long? = null
            val considered = ArrayList<Long>()
            for (message in stored) {
                if (message.timestampMs < anchor) continue
                if (!seen.add(chatId to message.messageId)) continue
                considered += message.messageId
                if (message.billable && (chosen == null || message.messageId > chosen)) chosen = message.messageId
            }
            log(
                "recover chat=$chatId kind=$kind trigger=$trigger anchor=$anchor storedRows=${stored.size} " +
                    "considered=$considered billed=${chosen ?: "none"}",
            )
            chosen
        }

    /** Messages of [chatId] stored at or after the watch's anchor, so a caller knows what to read. */
    fun anchorFor(chatId: ChatId): Long? = synchronized(lock) {
        if (chatId == watchChat) anchorMs else null
    }

    private fun refreshWatch() {
        val visible = if (foreground && !covered && activeChat !in coveredChats) activeChat else null
        if (visible == watchChat) return
        watchChat?.let { log("watch end chat=$it anchor=$anchorMs") }
        watchChat = visible
        anchorMs = null
        visible?.let { log("watch start chat=$it") }
    }

    /** Ids and timestamps only, never amounts, keys or message text. */
    private fun log(message: String) = trace(message = message, tag = TAG, type = TraceType.Process)

    private companion object {
        const val TAG = "ReceiveBillGate"
    }
}
