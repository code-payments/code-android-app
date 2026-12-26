package com.flipcash.app.withdrawal.v2

import org.junit.Test
import kotlin.test.assertEquals

/**
 * The red cross and shake of 3.6 play inside the thumb that was committed, so a refresh that starts under
 * the commit (a pool fee moving on a mixed card) must not replace that thumb. These pin when the key moves.
 */
class SwipeKeyTest {

    @Test
    fun `the key follows the generation while no commit is waiting`() {
        val key = SwipeKey()

        assertEquals(1, key.keyFor(1, locked = false))
        assertEquals(2, key.keyFor(2, locked = false))
    }

    @Test
    fun `a refresh under a commit leaves the committed thumb in place`() {
        val key = SwipeKey()
        key.keyFor(3, locked = false)

        // Submitting, then the pool fee refresh moves the generation twice, then the failure beat.
        assertEquals(3, key.keyFor(3, locked = true))
        assertEquals(3, key.keyFor(4, locked = true))
        assertEquals(3, key.keyFor(5, locked = true))
    }

    @Test
    fun `once the beat is over the thumb is replaced by one at rest on the current generation`() {
        val key = SwipeKey()
        key.keyFor(3, locked = false)
        key.keyFor(5, locked = true)

        // The hold after a refusal moved the generation on and the submit state went back to idle.
        assertEquals(6, key.keyFor(6, locked = false))
    }

    @Test
    fun `a drag in flight with nothing committed is still dropped by a refresh`() {
        val key = SwipeKey()
        val before = key.keyFor(1, locked = false)

        assertEquals(before + 1, key.keyFor(2, locked = false))
    }
}
