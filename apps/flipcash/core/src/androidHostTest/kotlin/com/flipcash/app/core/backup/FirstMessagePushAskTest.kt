package com.flipcash.app.core.backup

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FirstMessagePushAskTest {

    private class MemoryPushPromptStore(var askDone: Boolean = false) : PushPromptStore {
        var denied: Long? = null
        var dismissed: Long? = null
        override suspend fun firstMessageAskDone() = askDone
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

    @Test
    fun `B3 - begin with no ask raised returns false`() = runTest {
        val ask = FirstMessagePushAsk(MemoryPushPromptStore(), allowsPushAsk = { true })
        assertEquals(false, ask.begin())
    }

    @Test
    fun `the none observer does nothing`() = runTest {
        MessageSendObserver.None.messageAccepted()
    }
}
