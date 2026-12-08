package com.getcode.ui.components.bars

import com.getcode.manager.BottomBarManager.BottomBarMessage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BarManagerTest {

    private fun message(title: String, owner: String? = null) =
        BottomBarMessage(title = title, showCancel = false, owner = owner)

    private val ordinary = message("ordinary")
    private val prompt = message("prompt", owner = "backup")
    private val otherOverlay = message("other", owner = "other")

    @Test
    fun `ordinary hosts show only messages with no owner`() {
        val queue = listOf(prompt, ordinary)

        assertEquals(ordinary, nextBottomBar(queue, host = null, holder = null))
    }

    @Test
    fun `an overlay's host shows only its own messages`() {
        val queue = listOf(ordinary, otherOverlay, prompt)

        assertEquals(prompt, nextBottomBar(queue, host = "backup", holder = null))
        assertNull(nextBottomBar(listOf(ordinary), host = "backup", holder = null))
    }

    @Test
    fun `ordinary hosts show nothing while an overlay holds the bars`() {
        val queue = listOf(ordinary, prompt)

        assertNull(nextBottomBar(queue, host = null, holder = "backup"))
        // The overlay still answers its own message, and the held one shows once it is released.
        assertEquals(prompt, nextBottomBar(queue, host = "backup", holder = null))
        assertEquals(ordinary, nextBottomBar(queue, host = null, holder = null))
    }

    @Test
    fun `the first message raised for a host shows first`() {
        val second = message("second")

        assertEquals(ordinary, nextBottomBar(listOf(ordinary, second), host = null, holder = null))
    }
}
