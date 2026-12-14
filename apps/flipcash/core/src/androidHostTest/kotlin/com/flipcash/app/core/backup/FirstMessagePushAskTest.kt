package com.flipcash.app.core.backup

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FirstMessagePushAskTest {

    private class MemoryPushPromptStore(var askDone: Boolean = false) : PushPromptStore {
        var denied: Long? = null
        var dismissed: Long? = null
        var readGate: CompletableDeferred<Unit>? = null
        override suspend fun firstMessageAskDone(): Boolean {
            readGate?.await()
            return askDone
        }
        override suspend fun markFirstMessageAskDone() { askDone = true }
        override suspend fun deniedAt() = denied
        override suspend fun setDeniedAt(time: Long) { denied = time }
        override suspend fun dismissedAt() = dismissed
        override suspend fun setDismissedAt(time: Long) { dismissed = time }
        override suspend fun reset() { askDone = false; denied = null; dismissed = null }
    }

    @Test
    fun `B3 - the first accepted message raises the ask without marking it done`() = runTest {
        val store = MemoryPushPromptStore()
        val ask = FirstMessagePushAsk(store, allowsPushAsk = { true })

        ask.messageAccepted()

        assertFalse(store.askDone)
        assertTrue(ask.pending.value)
        assertTrue(ask.begin())
        assertFalse(ask.pending.value)
        assertFalse(store.askDone)
    }

    @Test
    fun `B3 - the ask is done only once the permission decision returns`() = runTest {
        val store = MemoryPushPromptStore()
        val ask = FirstMessagePushAsk(store, allowsPushAsk = { true })

        ask.messageAccepted()
        ask.begin()
        ask.decisionReturned()

        assertTrue(store.askDone)
        ask.messageAccepted()
        assertFalse(ask.pending.value)
    }

    @Test
    fun `B3 - a message after the ask is done raises nothing`() = runTest {
        val store = MemoryPushPromptStore(askDone = true)
        val ask = FirstMessagePushAsk(store, allowsPushAsk = { true })

        ask.messageAccepted()

        assertFalse(ask.pending.value)
        assertFalse(ask.begin())
    }

    @Test
    fun `B3 - while the Access Key prompt is pending the ask is skipped and the flag stays unset`() = runTest {
        val store = MemoryPushPromptStore()
        var gateOpen = false
        val ask = FirstMessagePushAsk(store, allowsPushAsk = { gateOpen })

        ask.messageAccepted()
        assertFalse(store.askDone)
        assertFalse(ask.pending.value)

        // The next accepted send asks once the gate opens.
        gateOpen = true
        ask.messageAccepted()
        assertTrue(ask.pending.value)
    }

    @Test
    fun `B3 - a gate that closes before the OS request drops the ask and leaves it undone`() = runTest {
        val store = MemoryPushPromptStore()
        var gateOpen = true
        val ask = FirstMessagePushAsk(store, allowsPushAsk = { gateOpen })

        ask.messageAccepted()
        gateOpen = false

        assertFalse(ask.begin())
        assertFalse(ask.pending.value)
        assertFalse(store.askDone)

        // Once the gate reopens the next accepted send asks again.
        gateOpen = true
        ask.messageAccepted()
        assertTrue(ask.begin())
    }

    @Test
    fun `B3 - a send while a request is out raises no second ask`() = runTest {
        val store = MemoryPushPromptStore()
        val ask = FirstMessagePushAsk(store, allowsPushAsk = { true })

        ask.messageAccepted()
        assertTrue(ask.begin())
        ask.messageAccepted()

        assertFalse(ask.pending.value)
        assertFalse(ask.begin())
    }

    @Test fun `B3 - a hold taken while the ask is being decided keeps it waiting`() = runTest {
        val store = MemoryPushPromptStore()
        val ask = FirstMessagePushAsk(store, allowsPushAsk = { true })
        val screen = Any()
        ask.messageAccepted()
        val read = CompletableDeferred<Unit>()
        store.readGate = read
        val begun = async { ask.begin() }
        runCurrent()
        ask.setHeld(screen, true)
        read.complete(Unit)
        runCurrent()
        assertFalse(begun.isCompleted)
        assertTrue(ask.pending.value)
        ask.setHeld(screen, false)
        assertTrue(begun.await())
    }

    @Test fun `B3 - a held ask reaches the OS only after every holder lets go`() = runTest {
        val ask = FirstMessagePushAsk(MemoryPushPromptStore(), allowsPushAsk = { true })
        val first = Any()
        val second = Any()
        ask.setHeld(first, true)
        ask.setHeld(second, true)
        ask.messageAccepted()
        val begun = async { ask.begin() }
        runCurrent()
        ask.setHeld(first, false)
        runCurrent()
        assertFalse(begun.isCompleted)
        assertTrue(ask.pending.value)
        ask.setHeld(second, false)
        assertTrue(begun.await())
    }

    @Test
    fun `B3 - begin with no ask raised returns false`() = runTest {
        val ask = FirstMessagePushAsk(MemoryPushPromptStore(), allowsPushAsk = { true })
        assertEquals(false, ask.begin())
    }

    // ---------------------------------------------------------------
    // Ticket hold: a payment request sent from the tray waits for its ticket to settle
    // ---------------------------------------------------------------

    private val ticket = listOf<Byte>(1, 2, 3)
    private val otherTicket = listOf<Byte>(9, 9, 9)

    @Test
    fun `ticket hold - the real order raises the ask only after the ticket settles`() = runTest {
        val store = MemoryPushPromptStore()
        val ask = FirstMessagePushAsk(store, allowsPushAsk = { true })

        // Arm before the send, accept while the flight does not exist yet, settle when it lands.
        ask.holdForTicket(ticket)
        ask.messageAccepted()
        assertFalse(ask.pending.value, "accepted but the ticket is still in the air")
        assertFalse(ask.begin())

        ask.ticketSettled(ticket)
        assertTrue(ask.pending.value)
        assertTrue(ask.begin())
        assertFalse(store.askDone)
    }

    @Test
    fun `ticket hold - a settle before the server accepts raises nothing then acceptance raises at once`() = runTest {
        val ask = FirstMessagePushAsk(MemoryPushPromptStore(), allowsPushAsk = { true })

        ask.holdForTicket(ticket)
        ask.ticketSettled(ticket)
        assertFalse(ask.pending.value)

        ask.messageAccepted()
        assertTrue(ask.pending.value)
    }

    @Test
    fun `ticket hold - a failed send releases without raising and a retry asks at once`() = runTest {
        val ask = FirstMessagePushAsk(MemoryPushPromptStore(), allowsPushAsk = { true })

        // The send never reached the server: the hold is released with nothing accepted.
        ask.holdForTicket(ticket)
        ask.ticketSettled(ticket)
        assertFalse(ask.pending.value)

        // The manual retry carries no hold, so its acceptance raises immediately.
        ask.messageAccepted()
        assertTrue(ask.pending.value)
    }

    @Test
    fun `ticket hold - a duplicate settle raises the ask once`() = runTest {
        val ask = FirstMessagePushAsk(MemoryPushPromptStore(), allowsPushAsk = { true })

        ask.holdForTicket(ticket)
        ask.messageAccepted()
        ask.ticketSettled(ticket)
        assertTrue(ask.begin())
        ask.ticketSettled(ticket)

        assertFalse(ask.pending.value)
        assertFalse(ask.begin())
    }

    @Test
    fun `ticket hold - a settle for another request is ignored`() = runTest {
        val ask = FirstMessagePushAsk(MemoryPushPromptStore(), allowsPushAsk = { true })

        ask.holdForTicket(ticket)
        ask.messageAccepted()
        ask.ticketSettled(otherTicket)
        assertFalse(ask.pending.value)

        ask.ticketSettled(ticket)
        assertTrue(ask.pending.value)
    }

    @Test
    fun `ticket hold - a closed gate at acceptance parks nothing`() = runTest {
        var gateOpen = false
        val ask = FirstMessagePushAsk(MemoryPushPromptStore(), allowsPushAsk = { gateOpen })

        ask.holdForTicket(ticket)
        ask.messageAccepted()
        gateOpen = true
        ask.ticketSettled(ticket)

        assertFalse(ask.pending.value)
    }

    @Test
    fun `ticket hold - a gate that closes while parked still drops the ask at begin`() = runTest {
        val store = MemoryPushPromptStore()
        var gateOpen = true
        val ask = FirstMessagePushAsk(store, allowsPushAsk = { gateOpen })

        ask.holdForTicket(ticket)
        ask.messageAccepted()
        gateOpen = false
        ask.ticketSettled(ticket)

        assertTrue(ask.pending.value)
        assertFalse(ask.begin())
        assertFalse(store.askDone)
    }

    @Test
    fun `ticket hold - an ordinary message accepted during the hold waits and raises once`() = runTest {
        val ask = FirstMessagePushAsk(MemoryPushPromptStore(), allowsPushAsk = { true })

        ask.holdForTicket(ticket)
        ask.messageAccepted()
        ask.messageAccepted()
        assertFalse(ask.pending.value)

        ask.ticketSettled(ticket)
        assertTrue(ask.begin())
        assertFalse(ask.begin())
    }

    @Test
    fun `ticket hold - a newer hold replaces the older and the older id no longer releases`() = runTest {
        val ask = FirstMessagePushAsk(MemoryPushPromptStore(), allowsPushAsk = { true })

        ask.holdForTicket(ticket)
        ask.holdForTicket(otherTicket)
        ask.messageAccepted()
        ask.ticketSettled(ticket)
        assertFalse(ask.pending.value)

        ask.ticketSettled(otherTicket)
        assertTrue(ask.pending.value)
    }

    @Test
    fun `ticket hold - an acceptance parked before a newer hold carries over to it`() = runTest {
        val ask = FirstMessagePushAsk(MemoryPushPromptStore(), allowsPushAsk = { true })

        ask.holdForTicket(ticket)
        ask.messageAccepted()
        ask.holdForTicket(otherTicket)
        ask.ticketSettled(ticket)
        assertFalse(ask.pending.value, "the older id no longer releases")

        ask.ticketSettled(otherTicket)
        assertTrue(ask.pending.value, "the parked acceptance survived the replacement")
        assertTrue(ask.begin())
        assertFalse(ask.begin())
    }

    @Test
    fun `ticket hold - messages with no hold are unchanged`() = runTest {
        val ask = FirstMessagePushAsk(MemoryPushPromptStore(), allowsPushAsk = { true })

        ask.ticketSettled(ticket)
        ask.messageAccepted()

        assertTrue(ask.pending.value)
    }
}
