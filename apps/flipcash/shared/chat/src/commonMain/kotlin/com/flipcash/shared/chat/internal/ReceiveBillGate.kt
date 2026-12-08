package com.flipcash.shared.chat.internal

import com.flipcash.services.models.chat.ChatId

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
 * The **anchor** is the server time when the watch started, as this device estimates it, and is
 * compared with message timestamps. The estimate is `elapsedRealtimeMs() + offsetMs`, where the
 * offset is the largest `ping time - clock reading` over every ping heard in this process, in a
 * watch or not: a ping can only be read at or after the moment the server stamped it, so the
 * largest sample is the one with the least delay, and a ping read late is ignored. Until the
 * process has heard a ping there is no offset, the watch starts with no anchor, and the first ping
 * heard in it sets the anchor. A set anchor never moves. The offset is never persisted. A message
 * sent before the anchor is something the viewer was not there for, and is not billed.
 *
 * [elapsedRealtimeMs] must keep counting while the device sleeps; a clock that stops in sleep
 * makes a payment sent while the app was away look newer than the anchor.
 *
 * **Seen** holds (chat, message id) for the life of the process, so each message is decided at
 * most once and a stream replay after a catch-up cannot bill it again.
 *
 * The gate decides only whether a message bills. Whether a bill may appear (the flag, a sheet on
 * top, a bill already up) is the screen's call, made after the gate has recorded the message, so a
 * payment dropped there is never queued.
 */
internal class ReceiveBillGate(
    private val elapsedRealtimeMs: () -> Long = ::deviceElapsedRealtimeMs,
) {
    private val lock = Any()
    private val seen = HashSet<Pair<ChatId, Long>>()

    private var activeChat: ChatId? = null
    private var foreground = true
    private var covered = false
    private val coveredChats = HashSet<ChatId>()

    private var watchChat: ChatId? = null
    private var anchorMs: Long? = null

    /** The largest `ping time - clock reading` heard in this process; null before the first ping. */
    private var offsetMs: Long? = null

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

    /**
     * A ping from the stream; [serverTimeMs] is its server timestamp. Every ping feeds the offset. A
     * running watch with no anchor (the process had heard no ping when it started) takes this one.
     */
    fun onPing(serverTimeMs: Long) = synchronized(lock) {
        val sample = serverTimeMs - elapsedRealtimeMs()
        val best = offsetMs
        if (best == null || sample > best) offsetMs = sample
        if (watchChat != null && anchorMs == null) {
            anchorMs = serverTimeMs
        }
    }

    /**
     * A message delivered live. Returns true if it earns a bill. It joins seen whatever chat it
     * is in and whether or not it bills, so a payment that arrives live just before its chat is
     * opened cannot bill later from the recovery read.
     *
     * @param storedBefore whether a row for it was stored before this write.
     */
    fun live(chatId: ChatId, message: BillCandidate, storedBefore: Boolean): Boolean =
        synchronized(lock) {
            when {
                !seen.add(chatId to message.messageId) -> false
                chatId != watchChat -> false
                !message.billable -> false
                !storedBefore -> true
                anchorMs == null -> false
                else -> message.timestampMs >= anchorMs!!
            }
        }

    /**
     * A recovery catch-up (reconnect or gap fill) finished writing [stored], the messages of
     * [chatId] now in the store. Everything at or after the anchor that is not yet seen joins
     * seen; the highest billable id of them is returned. Null when there is nothing to bill, or no
     * watch with an anchor is running on [chatId].
     */
    fun recover(chatId: ChatId, stored: List<BillCandidate>): Long? =
        synchronized(lock) {
            val anchor = anchorMs
            if (chatId != watchChat || anchor == null) return null
            var chosen: Long? = null
            for (message in stored) {
                if (message.timestampMs < anchor) continue
                if (!seen.add(chatId to message.messageId)) continue
                if (message.billable && (chosen == null || message.messageId > chosen)) chosen = message.messageId
            }
            chosen
        }

    /** Messages of [chatId] stored at or after the watch's anchor, so a caller knows what to read. */
    fun anchorFor(chatId: ChatId): Long? = synchronized(lock) {
        if (chatId == watchChat) anchorMs else null
    }

    private fun refreshWatch() {
        val visible = if (foreground && !covered && activeChat !in coveredChats) activeChat else null
        if (visible == watchChat) return
        watchChat = visible
        anchorMs = if (visible == null) null else offsetMs?.let { elapsedRealtimeMs() + it }
    }
}
