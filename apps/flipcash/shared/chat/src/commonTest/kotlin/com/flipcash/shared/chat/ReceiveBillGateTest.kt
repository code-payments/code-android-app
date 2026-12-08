package com.flipcash.shared.chat

import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.internal.BillCandidate
import com.flipcash.shared.chat.internal.ReceiveBillGate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Gate behaviour the shared vector does not cover. The vector's model adds every live message to
 * seen; these cases hold the Android gate to that for a chat that is not being watched.
 */
class ReceiveBillGateTest {

    private var clockMs = 0L
    private val gate = ReceiveBillGate(elapsedRealtimeMs = { clockMs })
    private val chat = ChatId(hex = "c1")
    private val payment = BillCandidate(messageId = 41, timestampMs = 100_000, billable = true)

    @Test
    fun `a live payment for an unwatched chat is seen, so the open and reconnect after it bill nothing`() {
        gate.onPing(100_000)

        assertFalse(gate.live(chat, payment, storedBefore = false), "no chat is open")
        gate.setActiveChat(chat)

        assertNull(gate.recover(chat, listOf(payment)), "recovery must not bill a payment live already decided")
    }

    @Test
    fun `a live payment for an unwatched chat is seen when the first ping of the watch shares its timestamp`() {
        assertFalse(gate.live(chat, payment, storedBefore = false), "no chat is open")
        gate.setActiveChat(chat)
        gate.onPing(100_000)

        assertNull(gate.recover(chat, listOf(payment)))
    }

    @Test
    fun `a payment stored after the watch started and not delivered live still bills on recovery`() {
        gate.onPing(100_000)
        clockMs = 20_000
        gate.setActiveChat(chat)

        val later = BillCandidate(messageId = 42, timestampMs = 130_000, billable = true)
        assertEquals(42L, gate.recover(chat, listOf(payment, later)))
    }

    @Test
    fun `a later ping with a smaller delay raises the offset, so the anchor is the freshest estimate`() {
        clockMs = 8_000
        gate.onPing(100_000) // offset 92_000
        clockMs = 10_000
        gate.onPing(110_000) // offset 100_000: the first sample was read 2 s late
        clockMs = 20_000
        gate.setActiveChat(chat) // anchor 120_000; the first sample alone would give 112_000

        val early = BillCandidate(messageId = 50, timestampMs = 115_000, billable = true)
        val atAnchor = BillCandidate(messageId = 51, timestampMs = 120_000, billable = true)
        assertFalse(gate.live(chat, early, storedBefore = true), "115_000 is before the anchor")
        assertTrue(gate.live(chat, atAnchor, storedBefore = true), "120_000 is at the anchor")
    }
}
