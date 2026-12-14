package com.flipcash.app.tokens

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The rule a payment leans on at the instant it submits: a stamp is given only while no write to
 * the selected token is in flight, and no two stamps around a write are equal.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SelectionClockTest {

    private val clock = SelectionClock()

    @Test
    fun `no stamp is given from the start of a write until it has returned`() = runTest {
        val before = assertNotNull(clock.stamp())
        val landed = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()

        val writing = launch {
            clock.writing {
                landed.complete(Unit)
                returned.await()
            }
        }
        runCurrent()

        // The store holds the new value and its writer has not been told.
        landed.await()
        assertNull(clock.stamp())

        returned.complete(Unit)
        writing.join()
        assertNotEquals(before, assertNotNull(clock.stamp()))
    }

    @Test
    fun `a write that began and returned between two stamps shows in them`() = runTest {
        val before = assertNotNull(clock.stamp())

        clock.writing { }

        assertNotEquals(before, assertNotNull(clock.stamp()))
    }

    @Test
    fun `no stamp is given while any of several writes is in flight`() = runTest {
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val one = launch { clock.writing { first.await() } }
        val two = launch { clock.writing { second.await() } }
        runCurrent()

        first.complete(Unit)
        one.join()
        assertNull(clock.stamp())

        second.complete(Unit)
        two.join()
        assertNotNull(clock.stamp())
    }

    @Test
    fun `a write that fails still returns the stamp`() = runTest {
        val before = assertNotNull(clock.stamp())

        assertFailsWith<IllegalStateException> { clock.writing<Unit> { error("the store refused") } }

        assertNotEquals(before, assertNotNull(clock.stamp()))
    }

    @Test
    fun `two stamps with no write between them are equal`() = runTest {
        val value = async { clock.writing { 7 } }.await()

        assertEquals(7, value)
        assertEquals(clock.stamp(), clock.stamp())
    }
}
