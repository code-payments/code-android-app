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
    fun `B3 - the first accepted message raises the ask and marks it done`() = runTest {
        val store = MemoryPushPromptStore()
        val ask = FirstMessagePushAsk(store, allowsPushAsk = { true })

        ask.messageAccepted()

        assertTrue(store.askDone)
        assertTrue(ask.pending.value)
        assertTrue(ask.consume())
        assertFalse(ask.pending.value)
    }

    @Test
    fun `B3 - a message after the ask is done raises nothing`() = runTest {
        val store = MemoryPushPromptStore(askDone = true)
        val ask = FirstMessagePushAsk(store, allowsPushAsk = { true })

        ask.messageAccepted()

        assertFalse(ask.pending.value)
        assertFalse(ask.consume())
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
        assertTrue(store.askDone)
        assertTrue(ask.pending.value)
    }

    @Test
    fun `B3 - a second message after the ask raises nothing new`() = runTest {
        val store = MemoryPushPromptStore()
        val ask = FirstMessagePushAsk(store, allowsPushAsk = { true })

        ask.messageAccepted()
        assertTrue(ask.consume())
        ask.messageAccepted()

        assertFalse(ask.pending.value)
    }

    @Test
    fun `B3 - consume with no ask raised returns false`() {
        val ask = FirstMessagePushAsk(MemoryPushPromptStore(), allowsPushAsk = { true })
        assertEquals(false, ask.consume())
    }

    @Test
    fun `the none observer does nothing`() = runTest {
        MessageSendObserver.None.messageAccepted()
    }
}
