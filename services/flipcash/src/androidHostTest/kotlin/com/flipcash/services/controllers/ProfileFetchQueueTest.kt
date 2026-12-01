package com.flipcash.services.controllers

import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileFetchQueueTest {

    private val batches = mutableListOf<List<ID>>()

    private fun TestScope.queue(
        fetch: suspend (List<ID>) -> Unit = { batches += it },
    ) = ProfileFetchQueue(this, window = WINDOW, fetch = fetch)

    @Test
    fun `ids asked for one at a time within the window go out as one batch`() = runTest {
        val queue = queue()

        queue.enqueue(id(1))
        advanceTimeBy(WINDOW / 2)
        queue.enqueue(id(2))
        queue.enqueue(id(3))
        advanceUntilIdle()

        assertEquals(listOf(listOf(id(1), id(2), id(3))), batches)
    }

    @Test
    fun `an id asked for twice before its batch goes out is sent once`() = runTest {
        val queue = queue()

        queue.enqueue(id(1))
        queue.enqueue(listOf(id(2), id(1)))
        advanceUntilIdle()

        assertEquals(listOf(listOf(id(1), id(2))), batches)
    }

    @Test
    fun `ids asked for while a batch is on the network wait for it and go out next`() = runTest {
        val release = CompletableDeferred<Unit>()
        var running = 0
        var maxRunning = 0
        val queue = queue { ids ->
            running++
            maxRunning = maxOf(maxRunning, running)
            batches += ids
            if (batches.size == 1) release.await()
            running--
        }

        queue.enqueue(id(1))
        advanceUntilIdle()
        queue.enqueue(id(2))
        queue.enqueue(id(3))
        advanceUntilIdle()
        assertEquals(listOf(listOf(id(1))), batches)

        release.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(listOf(id(1)), listOf(id(2), id(3))), batches)
        assertEquals(1, maxRunning)
    }

    @Test
    fun `clear drops the waiting ids and the next ask starts a new batch`() = runTest {
        val queue = queue()

        queue.enqueue(id(1))
        queue.clear()
        advanceUntilIdle()
        assertEquals(emptyList(), batches)

        queue.enqueue(id(2))
        advanceUntilIdle()

        assertEquals(listOf(listOf(id(2))), batches)
    }

    @Test
    fun `a batch that throws does not stop the ones after it`() = runTest {
        val queue = queue { ids ->
            batches += ids
            if (ids == listOf(id(1))) error("boom")
        }

        queue.enqueue(id(1))
        advanceUntilIdle()
        queue.enqueue(id(2))
        advanceUntilIdle()

        assertEquals(listOf(listOf(id(1)), listOf(id(2))), batches)
    }

    private fun id(n: Int): ID = listOf(n.toByte())

    private companion object {
        val WINDOW = 50.milliseconds
    }
}
