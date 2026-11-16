package com.flipcash.client

import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.transport.GrpcStatusException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlin.random.Random

/**
 * Exponential backoff with jitter: attempt n waits a random time in [half, full] of
 * `min(maxMillis, baseMillis * 2^n)`. The attempt count resets once a stream delivers a message.
 */
data class Backoff(
    val baseMillis: Long = 500,
    val maxMillis: Long = 30_000,
    val random: Random = Random.Default,
) {
    fun delayFor(attempt: Int): Long {
        val full = (baseMillis shl attempt.coerceAtMost(20)).coerceIn(baseMillis, maxMillis)
        return full / 2 + random.nextLong(full / 2 + 1)
    }
}

/** The server refused the stream's auth; reconnecting with the same key won't change that. */
class EventStreamDeniedException : Exception("event stream: DENIED")

/**
 * [EventStreamClient.events], reopened after the stream ends or fails with a status Android's
 * `openBidirectionalStream` retries (UNAVAILABLE, CANCELLED, ABORTED) or a DEADLINE_EXCEEDED. Each
 * reopen signs a fresh open request. [onRetry] runs before each wait with the attempt, the delay
 * and why; a caller reseeds anything it derived from the stream there, since events in the gap are
 * not replayed. A DENIED error event ends the flow with [EventStreamDeniedException]; other
 * failures end it with their own exception.
 */
fun EventStreamClient.reconnectingEvents(
    owner: Ed25519.KeyPair,
    backoff: Backoff = Backoff(),
    onRetry: (attempt: Int, delayMillis: Long, reason: String) -> Unit = { _, _, _ -> },
): Flow<StreamEvent> = flow {
    var attempt = 0
    // retryWhen sees only upstream failures, so an exception thrown by the collector is never retried.
    val resilient = flow {
        emitAll(events(owner))
        throw StreamEnded()
    }.onEach { event ->
        attempt = 0
        if (event is StreamEvent.Error && event.code == StreamEvent.Error.Code.DENIED) throw EventStreamDeniedException()
    }.retryWhen { cause, _ ->
        val reason = when {
            cause is StreamEnded -> "stream ended"
            cause is GrpcStatusException && cause.code in RETRIED_CODES -> "status ${cause.code}"
            else -> return@retryWhen false
        }
        val wait = backoff.delayFor(attempt)
        attempt++
        onRetry(attempt, wait, reason)
        delay(wait)
        true
    }
    emitAll(resilient)
}

private class StreamEnded : Exception("stream ended")

// CANCELLED, DEADLINE_EXCEEDED, ABORTED, UNAVAILABLE.
private val RETRIED_CODES = setOf(1, 4, 10, 14)
