package com.flipcash.app.messenger.internal.screens.components

import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.MessagePointer
import com.flipcash.services.models.chat.PointerType
import com.flipcash.services.models.chat.WidgetContent
import com.flipcash.shared.chat.models.ChatListItem
import com.flipcash.shared.chat.models.ReceiptStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * While the viewer's newest send settles, the receipt stays on the row above it, and moves down in
 * one step when the hold releases. Rows are newest first, as the reversed transcript holds them.
 */
class ReceiptHandoffTest {

    private fun mine(id: Long, status: ReceiptStatus, clientId: String? = null) = ChatListItem.ContentBubble(
        messageId = id,
        contentIndex = 0,
        content = MessageContent.Text("m$id"),
        isFromSelf = true,
        timestamp = Instant.fromEpochSeconds(id * 60),
        receiptStatus = status,
        pendingClientIdHex = clientId,
    )

    private fun theirs(id: Long) = ChatListItem.ContentBubble(
        messageId = id,
        contentIndex = 0,
        content = MessageContent.Text("t$id"),
        isFromSelf = false,
        timestamp = Instant.fromEpochSeconds(id * 60),
    )

    private fun readUpTo(id: Long) = MessagePointer(
        type = PointerType.READ,
        userId = listOf(2.toByte()),
        value = id,
        timestamp = Instant.fromEpochSeconds(0),
    )

    private fun shown(
        rows: List<ChatListItem.ContentBubble>,
        settlingKey: Any? = null,
        read: MessagePointer? = null,
        releaseAtInsertion: Boolean = false,
    ): List<Boolean> = rows.indices.map { i ->
        shouldShowReceiptLabel(i, rows[i], { rows.getOrNull(it) }, read, settlingKey, releaseAtInsertion)
    }

    @Test
    fun `a confirmed send that is still settling leaves the line on the row above`() {
        val send = mine(2, ReceiptStatus.SENT, clientId = "c2")
        val rows = listOf(send, mine(1, ReceiptStatus.SENT))
        assertEquals(listOf(false, true), shown(rows, settlingKey = send.messageKey))
    }

    @Test
    fun `once the hold releases the line is on the new row only`() {
        val rows = listOf(mine(2, ReceiptStatus.SENT, clientId = "c2"), mine(1, ReceiptStatus.SENT))
        assertEquals(listOf(true, false), shown(rows, settlingKey = null))
    }

    @Test
    fun `a send still in flight behind the hold leaves the line above as it was`() {
        val send = mine(0, ReceiptStatus.SENDING, clientId = "c2")
        val rows = listOf(send, mine(1, ReceiptStatus.SENT))
        assertEquals(listOf(false, true), shown(rows, settlingKey = send.messageKey))
    }

    @Test
    fun `a failed send shows its own line during the hold and keeps the one above`() {
        val send = mine(0, ReceiptStatus.FAILED, clientId = "c2")
        val rows = listOf(send, mine(1, ReceiptStatus.SENT))
        assertEquals(listOf(true, true), shown(rows, settlingKey = send.messageKey))
    }

    @Test
    fun `a denied send always shows its line`() {
        val send = mine(0, ReceiptStatus.DENIED, clientId = "c2")
        val rows = listOf(send, mine(1, ReceiptStatus.SENT))
        assertEquals(listOf(true, true), shown(rows, settlingKey = send.messageKey))
    }

    @Test
    fun `a first send that is settling shows no line anywhere`() {
        val send = mine(1, ReceiptStatus.SENT, clientId = "c1")
        assertEquals(listOf(false), shown(listOf(send), settlingKey = send.messageKey))
    }

    @Test
    fun `Read stays on the last read message while a newer one shows Delivered`() {
        val rows = listOf(mine(3, ReceiptStatus.SENT), mine(2, ReceiptStatus.SENT), mine(1, ReceiptStatus.SENT))
        assertEquals(listOf(true, true, false), shown(rows, read = readUpTo(2)))
    }

    @Test
    fun `when the newest message is read it carries the only line`() {
        val rows = listOf(mine(2, ReceiptStatus.SENT), mine(1, ReceiptStatus.SENT))
        assertEquals(listOf(true, false), shown(rows, read = readUpTo(2)))
    }

    @Test
    fun `Read skips the counterpart's messages to land on the last read one of mine`() {
        val rows = listOf(mine(3, ReceiptStatus.SENT), theirs(2), mine(1, ReceiptStatus.SENT))
        assertEquals(listOf(true, false, true), shown(rows, read = readUpTo(2)))
    }

    @Test
    fun `older delivered sends show nothing, however far back`() {
        val rows = listOf(mine(5, ReceiptStatus.SENT), theirs(4), mine(3, ReceiptStatus.SENT), theirs(2), mine(1, ReceiptStatus.SENT))
        assertEquals(listOf(true, false, false, false, false), shown(rows))
    }

    @Test
    fun `a settling send keeps the Read line where it is`() {
        val send = mine(2, ReceiptStatus.SENT, clientId = "c2")
        val rows = listOf(send, mine(1, ReceiptStatus.SENT))
        assertEquals(listOf(false, true), shown(rows, settlingKey = send.messageKey, read = readUpTo(1)))
    }

    @Test
    fun `a notice takes no receipt and does not take one from a send`() {
        val notice = ChatListItem.SystemMessage(messageId = 3, contentIndex = 0, timestamp = Instant.fromEpochSeconds(180), text = "Sam left")
        val rows: List<ChatListItem> = listOf(notice, mine(2, ReceiptStatus.SENT), mine(1, ReceiptStatus.SENT))
        // Newest first. The notice is newer than both sends and takes no line itself; the send just
        // below it keeps the line, and the older send still yields to it.
        assertEquals(
            listOf(true, false),
            listOf(1, 2).map { i ->
                shouldShowReceiptLabel(i, rows[i] as ChatListItem.ContentBubble, { rows.getOrNull(it) }, null, null)
            },
        )
    }

    private fun request(id: Long, status: ReceiptStatus, clientId: String? = null, fromSelf: Boolean = true) =
        ChatListItem.ContentBubble(
            messageId = id,
            contentIndex = 0,
            content = MessageContent.Widget(WidgetContent.PaymentRequest(listOf<Byte>(7))),
            isFromSelf = fromSelf,
            timestamp = Instant.fromEpochSeconds(id * 60),
            receiptStatus = status,
            pendingClientIdHex = clientId,
        )

    // A request ticket's row is as tall as it will end up from the frame it lands in the chat, so
    // "Delivered" arriving later fades in instead of opening a line that shifts the stack (a hand-off
    // under Reduce Motion is a single frame, so any height change there is a visible jump).

    @Test
    fun `a request still sending already holds its line`() {
        val send = request(0, ReceiptStatus.SENDING, clientId = "c2")
        assertTrue(reservesReceiptLine(send, settlingKey = null))
        assertTrue(reservesReceiptLine(send, settlingKey = send.messageKey))
    }

    @Test
    fun `a delivered request keeps holding its line while the hold is on`() {
        val send = request(2, ReceiptStatus.SENT, clientId = "c2")
        assertTrue(reservesReceiptLine(send, settlingKey = send.messageKey))
    }

    @Test
    fun `once the hold releases the line is the real one and nothing more is held`() {
        assertFalse(reservesReceiptLine(request(2, ReceiptStatus.SENT, clientId = "c2"), settlingKey = null))
    }

    @Test
    fun `a failed or denied request shows its own line so holds none`() {
        assertFalse(reservesReceiptLine(request(0, ReceiptStatus.FAILED, clientId = "c2"), settlingKey = null))
        assertFalse(reservesReceiptLine(request(0, ReceiptStatus.DENIED, clientId = "c2"), settlingKey = null))
    }

    @Test
    fun `a text send or someone else's request holds no line`() {
        assertFalse(reservesReceiptLine(mine(0, ReceiptStatus.SENDING, clientId = "c2"), settlingKey = null))
        assertFalse(reservesReceiptLine(request(0, ReceiptStatus.SENDING, fromSelf = false), settlingKey = null))
    }

    // With animations off, the line above collapses in a single frame. Left to the hold, that frame
    // comes a beat after the request lands and drops every older row by the line's height, so the
    // line leaves in the frame the row arrives in, when the stack is already moving.

    @Test
    fun `with animations off a request still sending takes the line off the row above at once`() {
        val send = request(0, ReceiptStatus.SENDING, clientId = "c2")
        val older = mine(1, ReceiptStatus.SENT)
        val rows = listOf<ChatListItem.ContentBubble>(send, older)
        assertEquals(listOf(false, false), shown(rows, settlingKey = null, releaseAtInsertion = true))
        assertEquals(listOf(false, false), shown(rows, settlingKey = send.messageKey, releaseAtInsertion = true))
    }

    @Test
    fun `with animations off a delivered request behind the hold has still taken the line from above`() {
        val send = request(2, ReceiptStatus.SENT, clientId = "c2")
        val rows = listOf<ChatListItem.ContentBubble>(send, mine(1, ReceiptStatus.SENT))
        assertEquals(listOf(false, false), shown(rows, settlingKey = send.messageKey, releaseAtInsertion = true))
    }

    @Test
    fun `with animations on the line above stays through the hold`() {
        val send = request(0, ReceiptStatus.SENDING, clientId = "c2")
        val rows = listOf<ChatListItem.ContentBubble>(send, mine(1, ReceiptStatus.SENT))
        assertEquals(listOf(false, true), shown(rows, settlingKey = send.messageKey, releaseAtInsertion = false))
    }

    @Test
    fun `with animations off a text send or a failed request leaves the line above as it was`() {
        val text = mine(0, ReceiptStatus.SENDING, clientId = "c2")
        assertEquals(
            listOf(false, true),
            shown(listOf(text, mine(1, ReceiptStatus.SENT)), settlingKey = text.messageKey, releaseAtInsertion = true),
        )
        val failed = request(0, ReceiptStatus.FAILED, clientId = "c3")
        assertEquals(
            listOf(true, true),
            shown(listOf(failed, mine(1, ReceiptStatus.SENT)), settlingKey = failed.messageKey, releaseAtInsertion = true),
        )
    }
}
