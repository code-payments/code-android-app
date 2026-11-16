package com.flipcash.client

import com.codeinc.flipcash.wire.events.v1.ServerPing
import com.codeinc.flipcash.wire.events.v1.StreamEventsResponse
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.transport.GrpcStatusException
import com.getcode.opencode.transport.GrpcTransport
import com.squareup.wire.durationOfSeconds
import com.squareup.wire.ofEpochSecond
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** [reconnectingEvents] under virtual time, over a transport that scripts each stream attempt. */
class ReconnectingEventsTest {

    private val owner = Ed25519.createKeyPair(ByteArray(32) { 1 })
    private val clock = object : kotlin.time.Clock {
        override fun now() = kotlin.time.Instant.fromEpochSeconds(1_763_000_000)
    }
    // No jitter: each wait is exactly half the capped exponential delay.
    private val backoff = Backoff(baseMillis = 1_000, maxMillis = 8_000, random = object : Random() {
        override fun nextBits(bitCount: Int) = 0
    })

    @Test
    fun reopensAfterTheStreamEndsAndAfterRetriedStatuses() = runTest {
        val transport = ScriptedStreams(
            Attempt.Messages(ping(1)),
            Attempt.Fail(GrpcStatusException(14, "UNAVAILABLE")),
            Attempt.Fail(GrpcStatusException(1, "CANCELLED")),
            Attempt.Messages(ping(2)),
        )
        val retries = mutableListOf<Triple<Int, Long, String>>()
        val events = EventStreamClient(transport, clock)
            .reconnectingEvents(owner, backoff) { attempt, wait, reason -> retries += Triple(attempt, wait, reason) }
            .take(2).toList()

        assertEquals(listOf(1L, 2L), events.map { (it as StreamEvent.Ping).pingDelaySeconds })
        assertEquals(4, transport.opened)
        // Reset after ping 1, then 500, 1000, 2000 ms; the first wait follows the ended stream.
        assertEquals(
            listOf(Triple(1, 500L, "stream ended"), Triple(2, 1_000L, "status 14"), Triple(3, 2_000L, "status 1")),
            retries,
        )
        assertEquals(3_500L, currentTime)
    }

    @Test
    fun eachReopenSignsAFreshOpenRequest() = runTest {
        val transport = ScriptedStreams(Attempt.Messages(), Attempt.Messages(ping(1)))
        EventStreamClient(transport, clock).reconnectingEvents(owner, backoff).take(1).collect()
        assertEquals(2, transport.firstRequests.size)
        assertTrue(transport.firstRequests.all { it.isNotEmpty() })
    }

    @Test
    fun deniedEndsTheFlow() = runTest {
        val transport = ScriptedStreams(Attempt.Messages(ping(1), denied()), Attempt.Messages(ping(2)))
        val seen = mutableListOf<StreamEvent>()
        assertFailsWith<EventStreamDeniedException> {
            EventStreamClient(transport, clock).reconnectingEvents(owner, backoff).collect { seen += it }
        }
        assertEquals(1, seen.size)
        assertEquals(1, transport.opened)
    }

    @Test
    fun otherStatusesEndTheFlow() = runTest {
        val transport = ScriptedStreams(Attempt.Fail(GrpcStatusException(16, "UNAUTHENTICATED")))
        val error = assertFailsWith<GrpcStatusException> { EventStreamClient(transport, clock).reconnectingEvents(owner, backoff).collect() }
        assertEquals(16, error.code)
        assertEquals(1, transport.opened)
    }

    /** A collector that throws is not a stream failure: it must not be retried. */
    @Test
    fun collectorFailuresAreNotRetried() = runTest {
        val transport = ScriptedStreams(Attempt.Messages(ping(1)), Attempt.Messages(ping(2)))
        assertFailsWith<IllegalStateException> {
            EventStreamClient(transport, clock).reconnectingEvents(owner, backoff).collect { error("handler bug") }
        }
        assertEquals(1, transport.opened)
    }

    @Test
    fun backoffCapsAndJitters() {
        val fixed = Backoff(baseMillis = 500, maxMillis = 30_000, random = Random(7))
        for (attempt in 0..40) {
            val full = minOf(30_000L, 500L shl minOf(attempt, 20))
            val wait = fixed.delayFor(attempt)
            assertTrue(wait in full / 2..full, "attempt $attempt waited $wait, full $full")
        }
    }

    private fun ping(delaySeconds: Long) = StreamEventsResponse(
        ping = ServerPing(timestamp = ofEpochSecond(1_763_000_000, 0), ping_delay = durationOfSeconds(delaySeconds, 0)),
    ).encode()

    private fun denied() = StreamEventsResponse(error = StreamEventsResponse.StreamError(code = StreamEventsResponse.StreamError.Code.DENIED)).encode()
}

private sealed interface Attempt {
    class Messages(vararg val messages: ByteArray) : Attempt
    class Fail(val error: Throwable) : Attempt
}

/** Each [bidiStream] collection plays the next [Attempt]; collecting past the script fails the test. */
private class ScriptedStreams(vararg attempts: Attempt) : GrpcTransport {
    private val script = ArrayDeque(attempts.toList())
    var opened = 0
    val firstRequests = mutableListOf<ByteArray>()

    override fun bidiStream(method: String, requests: Flow<ByteArray>): Flow<ByteArray> = flow {
        opened++
        // The open request is the first thing written; take it so each attempt's is recorded.
        requests.take(1).collect { firstRequests += it }
        when (val attempt = script.removeFirstOrNull() ?: error("no attempt scripted for stream ${opened}")) {
            is Attempt.Messages -> attempt.messages.forEach { emit(it) }
            is Attempt.Fail -> throw attempt.error
        }
    }

    override suspend fun unary(method: String, request: ByteArray): ByteArray = error("unary $method")
    override fun close() = Unit
}
