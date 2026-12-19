package com.flipcash.app.messenger.internal.screens.components

import androidx.paging.compose.LazyPagingItems
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.MessagePointer
import com.flipcash.services.models.chat.WidgetContent
import com.flipcash.shared.chat.models.ChatListItem
import com.flipcash.shared.chat.models.ReceiptStatus

/**
 * A tombstone anchors nothing. The receipt describes the delivery of a message that is no longer
 * there, so leaving it attached would caption a deleted bubble with "Read".
 */
private val ChatListItem.ContentBubble.carriesReceipt: Boolean
    get() = isFromSelf && content !is MessageContent.Deleted

internal fun effectiveReceiptStatus(
    bubble: ChatListItem.ContentBubble,
    otherReadPointer: MessagePointer?,
): ReceiptStatus? {
    if (!bubble.carriesReceipt) return null
    val base = bubble.receiptStatus ?: return null
    val pointerValue = otherReadPointer?.value ?: 0L
    if (base == ReceiptStatus.SENT && bubble.messageId in 1..pointerValue) {
        return ReceiptStatus.READ
    }
    return base
}

private fun ChatListItem.ContentBubble.isSettling(settlingKey: Any?): Boolean =
    settlingKey != null && messageKey == settlingKey

/**
 * Whether a viewer's request ticket holds a receipt line it does not draw yet.
 *
 * A request lands in the chat with a ticket that flies into its row, and the row has to be as tall
 * as it will end up from the frame it appears in: "Delivered" arriving later must not open a line
 * (under Reduce Motion that is one frame, so the whole stack above it jumps). Until the hold
 * releases, the row keeps the line open and clear; from then on the real line takes the same space.
 * A failed or denied send already shows its own line, and a text send keeps the plain hand-off.
 */
internal fun reservesReceiptLine(bubble: ChatListItem.ContentBubble, settlingKey: Any?): Boolean {
    if (!bubble.carriesReceipt || !bubble.isLastRow) return false
    val request = (bubble.content as? MessageContent.Widget)?.widget is WidgetContent.PaymentRequest
    if (!request) return false
    return when (bubble.receiptStatus) {
        ReceiptStatus.FAILED, ReceiptStatus.DENIED, null -> false
        ReceiptStatus.SENDING -> true
        else -> bubble.isSettling(settlingKey)
    }
}

/** A confirmed send of the viewer's that can hold a line: not a tombstone, not settling. */
private fun ChatListItem.confirmedStatus(
    otherReadPointer: MessagePointer?,
    settlingKey: Any?,
): ReceiptStatus? {
    val bubble = this as? ChatListItem.ContentBubble ?: return null
    if (bubble.isSettling(settlingKey)) return null
    return effectiveReceiptStatus(bubble, otherReadPointer)
        ?.takeIf { it == ReceiptStatus.SENT || it == ReceiptStatus.READ }
}

internal fun shouldShowReceiptLabel(
    index: Int,
    item: ChatListItem.ContentBubble,
    messages: LazyPagingItems<ChatListItem>,
    otherReadPointer: MessagePointer?,
    settlingKey: Any? = null,
    releaseAtInsertion: Boolean = false,
): Boolean = shouldShowReceiptLabel(index, item, messages::peek, otherReadPointer, settlingKey, releaseAtInsertion)

/**
 * Whether [item] carries a status line, following iOS: the viewer's newest confirmed send shows
 * its status, and the newest one the counterpart has read shows "Read" even when a newer one is
 * only delivered, so the two lines sit under their own bubbles. A failed send always shows its own.
 *
 * [settlingKey] is the viewer's newest send while it settles: from the moment it is sent until it
 * is confirmed and the settle floor has passed. It takes no line in that time, and the line above
 * it stays put, so the receipt moves down in one step when the hold releases rather than dropping
 * at confirmation and reappearing a beat later.
 *
 * With [releaseAtInsertion] (animations off) a newer request that holds a line takes it from this
 * row at once instead of at the hold's release; see [reservesReceiptLine].
 *
 * Rows are newest first, as the reversed transcript holds them: [peek] of `index - 1` is newer.
 */
internal fun shouldShowReceiptLabel(
    index: Int,
    item: ChatListItem.ContentBubble,
    peek: (Int) -> ChatListItem?,
    otherReadPointer: MessagePointer?,
    settlingKey: Any? = null,
    releaseAtInsertion: Boolean = false,
): Boolean {
    if (!item.carriesReceipt) return false
    // A split message's receipt goes under its last row only; the rows above share its status.
    if (!item.isLastRow) return false
    val status = effectiveReceiptStatus(item, otherReadPointer) ?: return false
    if (status == ReceiptStatus.FAILED || status == ReceiptStatus.DENIED) return true
    val confirmed = item.confirmedStatus(otherReadPointer, settlingKey) ?: return false

    // Walking toward the newest: it keeps its line while nothing newer takes it -- no newer send
    // at all, or, for a read one, only newer sends that are delivered.
    for (i in index - 1 downTo 0) {
        // With animations off the hold would release in one frame, later, dropping every older row
        // by the line's height. A request that holds a line takes it from the row above at once, in
        // the frame it lands, when the stack is already moving.
        if (releaseAtInsertion) {
            val holder = peek(i) as? ChatListItem.ContentBubble
            if (holder != null && reservesReceiptLine(holder, settlingKey)) return false
        }
        val newer = peek(i)?.confirmedStatus(otherReadPointer, settlingKey) ?: continue
        if (newer == ReceiptStatus.READ || confirmed != ReceiptStatus.READ) return false
    }
    return true
}
