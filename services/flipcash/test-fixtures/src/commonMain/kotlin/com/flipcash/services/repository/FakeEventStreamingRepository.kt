package com.flipcash.services.repository

import com.codeinc.flipcash.gen.events.v1.EventStreamingService.StreamEventsRequest
import com.codeinc.flipcash.gen.events.v1.EventStreamingService.StreamEventsResponse
import com.flipcash.services.internal.network.services.EventStreamReference
import com.flipcash.services.internal.network.services.FollowArchiveSender
import com.flipcash.services.models.chat.BlobUpdate
import com.flipcash.services.models.chat.ChatUpdate
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.internal.bidi.openBidirectionalStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.plus

/**
 * An [EventStreamingRepository] with no network. Each open returns a reference on the caller's
 * scope, as the real stream does, and records the callbacks the caller passed so a test can play
 * server events into that stream. The reference never connects on its own.
 */
class FakeEventStreamingRepository : EventStreamingRepository {

    /** One call to [openEventStream]: the scope it was given and the callbacks it registered. */
    class OpenedStream(
        val scope: CoroutineScope,
        val ref: EventStreamReference,
        val onEvent: (ChatUpdate) -> Unit,
        val onBlobUpdate: (BlobUpdate) -> Unit,
        val onError: (Throwable) -> Unit,
        /** The attempt connected; a second call is the reconnect loop bringing the stream back. */
        val onStreamActivated: () -> Unit = {},
        /** The attempt dropped and the reconnect loop is about to try again. */
        val onStreamDropped: () -> Unit = {},
        /** A server ping, with its timestamp in epoch milliseconds. */
        val onPing: (serverTimeMs: Long) -> Unit = {},
    ) {
        /** The reference's own job: every attempt and timer of this stream runs under it. */
        val job: Job get() = ref.coroutineScope.coroutineContext.job
    }

    private val lock = Any()
    private val _opened = mutableListOf<OpenedStream>()
    private val _errors = mutableListOf<Throwable>()

    /** Every stream opened so far, oldest first. */
    val opened: List<OpenedStream> get() = synchronized(lock) { _opened.toList() }

    /**
     * When set, each open also runs the real reconnect loop on this dispatcher, against a server
     * that never takes the stream's first request. The attempt waits in that send until the
     * stream's job is cancelled, and the loop reports the cancellation through onError as it
     * would for a real stream. With a dispatcher that runs inline, the report lands inside the
     * call that cancelled the job.
     */
    var attemptDispatcher: CoroutineDispatcher? = null

    /** What the reconnect loop reported through onError, oldest first. */
    val errors: List<Throwable> get() = synchronized(lock) { _errors.toList() }

    override fun openEventStream(
        scope: CoroutineScope,
        owner: Ed25519.KeyPair,
        onEvent: (ChatUpdate) -> Unit,
        onBlobUpdate: (BlobUpdate) -> Unit,
        onError: (Throwable) -> Unit,
        onStreamStarted: (sendFollowArchive: FollowArchiveSender) -> Unit,
        onFollowArchiveAck: (seq: Long) -> Unit,
        onStreamActivated: () -> Unit,
        onStreamDropped: () -> Unit,
        onPing: (serverTimeMs: Long) -> Unit,
    ): EventStreamReference {
        val dispatcher = attemptDispatcher
        // The caller's job either way, so cancelling the caller's scope still reaches the stream.
        val ref = EventStreamReference(if (dispatcher != null) scope + dispatcher else scope, "fake")
        synchronized(lock) {
            _opened += OpenedStream(scope, ref, onEvent, onBlobUpdate, onError, onStreamActivated, onStreamDropped, onPing)
        }
        if (dispatcher != null) {
            openBidirectionalStream(
                streamRef = ref,
                apiCall = { _: Flow<StreamEventsRequest> -> flow<StreamEventsResponse> { awaitCancellation() } },
                initialRequest = { StreamEventsRequest.getDefaultInstance() },
                responseHandler = { _, _ -> },
                onError = { error ->
                    synchronized(lock) { _errors += error }
                    onError(error)
                },
                // As EventStreamingService opens the real stream.
                reconnectOnUnavailable = true,
                reconnectOnCancelled = true,
                reconnectOnAborted = true,
                reconnectDelayMs = 1_000L,
                maxReconnectDelayMs = 30_000L,
            )
        }
        return ref
    }
}
