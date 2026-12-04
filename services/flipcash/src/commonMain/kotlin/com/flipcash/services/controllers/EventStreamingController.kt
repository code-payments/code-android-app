package com.flipcash.services.controllers

import com.flipcash.services.EventStreamLiveness
import com.flipcash.services.internal.network.services.EventStreamReference
import com.flipcash.services.internal.network.services.FollowArchiveSender
import com.flipcash.services.models.chat.BlobUpdate
import com.flipcash.services.models.chat.ChatUpdate
import com.flipcash.services.repository.EventStreamingRepository
import com.flipcash.services.user.UserManager
import com.getcode.utils.trace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EventStreamingController @Inject constructor(
    private val repository: EventStreamingRepository,
    private val userManager: UserManager,
) : EventStreamLiveness {
    private val _chatUpdates = Channel<ChatUpdate>(capacity = Channel.UNLIMITED)
    val chatUpdates: Flow<ChatUpdate> = _chatUpdates.receiveAsFlow()

    private val _blobUpdates = Channel<BlobUpdate>(capacity = Channel.UNLIMITED)
    val blobUpdates: Flow<BlobUpdate> = _blobUpdates.receiveAsFlow()

    // Conflated: the signal is "there is no stream any more", which two failures state no better
    // than one, and it has to survive being emitted while the consumer is between waits.
    private val _streamFailures = Channel<Unit>(capacity = Channel.CONFLATED)

    /**
     * Emits when a stream ends with nothing retrying it — a status outside the reconnect loop's
     * retryable set, or the loop exhausting its attempts. Reopening is the consumer's call; this
     * only says the connection is gone, so a supervisor need not poll to find out.
     */
    val streamFailures: Flow<Unit> = _streamFailures.receiveAsFlow()

    // Conflated for the same reason as [_streamFailures].
    private val _streamResumes = Channel<Unit>(capacity = Channel.CONFLATED)

    /**
     * Emits when the reconnect loop brings a dropped stream back. The server replays nothing the
     * stream missed while it was down, so a consumer re-reads what it shows. The first connect
     * after [open] does not emit: whoever opened the stream syncs before it.
     */
    val streamResumes: Flow<Unit> = _streamResumes.receiveAsFlow()

    // Guards all reads/writes of [streamRef]. open()/close() are invoked
    // concurrently from multiple triggers (login, lifecycle onStart, network
    // reconnect, feature-flag, heartbeat) on the multi-threaded IO scope, so
    // the check-then-act on streamRef must be atomic — otherwise two threads
    // both observe a null ref and each open a stream, producing a second
    // orphaned gRPC stream and the server's "ABORTED: stream already exists".
    private val lock = Any()
    private var streamRef: EventStreamReference? = null

    // Whether the client wants the stream to follow the archive. Held here, not on a stream, so
    // it outlives close()/open() and the reconnect loop's attempts: each new stream starts not
    // following, and is told to follow again right after Params. Guarded by [lock].
    private var wantsArchive = false
    // The current stream attempt's sender and its seq bookkeeping. Guarded by [lock].
    private var followSender: FollowArchiveSender? = null
    private val followSequencer = FollowArchiveSequencer()

    private val _followArchiveAcks = MutableSharedFlow<Boolean>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * The follow state each stream confirms, from the ack for the latest FollowArchive sent on it.
     * Acks for an earlier seq are dropped. `true` arrives again after every reconnect while
     * [setFollowArchive] is on: the server replays nothing a stream missed, so a consumer that
     * re-reads on `true` covers the gap.
     */
    val followArchiveAcks: Flow<Boolean> = _followArchiveAcks.asSharedFlow()

    /**
     * Asks the stream to carry archived groups ([follow] true) or to stop. Survives reconnects
     * until changed. A stream that is not up yet is told when it starts.
     */
    fun setFollowArchive(follow: Boolean) = synchronized(lock) {
        if (wantsArchive == follow) return@synchronized
        wantsArchive = follow
        // A stream that never followed has nothing to turn off.
        val sender = followSender ?: return@synchronized
        sender(follow, followSequencer.next(follow))
    }

    /**
     * Called with each server ping's timestamp (epoch milliseconds) from the current stream, on
     * the stream's thread and while the controller's lock is held, so it must not block or call
     * back into the controller. Pings from a closed or replaced stream are dropped. One listener.
     */
    @Volatile
    var pingListener: ((serverTimeMs: Long) -> Unit)? = null

    private val _live = MutableStateFlow(false)

    /**
     * True while the current stream's attempt is connected: from its first response until the
     * attempt drops, the stream fails, or [close]. Only the current stream moves it.
     */
    override val live: StateFlow<Boolean> = _live.asStateFlow()

    val isConnected: Boolean get() = synchronized(lock) { streamRef != null }

    val isStreamActive: Boolean get() = synchronized(lock) { streamRef?.isActive == true }

    fun open(scope: CoroutineScope): Boolean = synchronized(lock) {
        if (streamRef != null) {
            trace("EventStreamingController: Stream already open, skipping")
            return true
        }

        // A caller that resumed after its session ended still holds that session's cancelled
        // scope. A stream opened on it never runs and never reports an error, so its ref would sit
        // here and the next session's open would skip as "already open". Checked before the
        // drains below, so a refused open leaves a real failure signal queued.
        if (!scope.isActive) {
            trace("EventStreamingController: Scope is cancelled, not opening stream")
            return false
        }

        // A pending failure or resume describes the stream being replaced here. Left queued, a
        // failure would wake the supervisor against the new stream before it has had a chance to
        // connect, and a resume would re-sync what this open's caller has just synced.
        while (_streamFailures.tryReceive().isSuccess) Unit
        while (_streamResumes.tryReceive().isSuccess) Unit

        val owner = userManager.accountCluster?.authority?.keyPair ?: run {
            trace("EventStreamingController: No account cluster, cannot open stream")
            return false
        }

        _live.value = false
        lateinit var openedRef: EventStreamReference
        // Attempts of this stream that have connected. Guarded by [lock].
        var activations = 0
        openedRef = repository.openEventStream(
            scope = scope,
            owner = owner,
            // A closed or replaced stream can still hand over an update it had in flight. The
            // queues outlive the session, so one accepted after close() could reach the next
            // account's collector.
            onEvent = { update ->
                synchronized(lock) {
                    if (streamRef !== openedRef) return@synchronized
                    trace("EventStreamingController: Received chat update, events=${update.events.size}")
                    _chatUpdates.trySend(update)
                }
            },
            onBlobUpdate = { update ->
                synchronized(lock) {
                    if (streamRef !== openedRef) return@synchronized
                    trace("EventStreamingController: Received blob update, blobs=${update.blobs.size}")
                    _blobUpdates.trySend(update)
                }
            },
            onStreamStarted = { sender ->
                synchronized(lock) {
                    if (streamRef !== openedRef) return@synchronized
                    followSequencer.reset()
                    followSender = sender
                    if (wantsArchive) sender(true, followSequencer.next(true))
                }
            },
            onStreamActivated = {
                synchronized(lock) {
                    if (streamRef !== openedRef) return@synchronized
                    _live.value = true
                    if (activations++ > 0) _streamResumes.trySend(Unit)
                }
            },
            onStreamDropped = {
                synchronized(lock) {
                    if (streamRef !== openedRef) return@synchronized
                    _live.value = false
                }
            },
            // Delivered inline under the lock, in stream order with the events around it. A buffered
            // or replaying flow would hand a late reader a ping from an earlier watch.
            onPing = { serverTimeMs ->
                synchronized(lock) {
                    if (streamRef !== openedRef) return@synchronized
                    pingListener?.invoke(serverTimeMs)
                }
            },
            onFollowArchiveAck = { seq ->
                synchronized(lock) {
                    if (streamRef !== openedRef) return@synchronized
                    followSequencer.ack(seq)?.let { _followArchiveAcks.tryEmit(it) }
                }
            },
            onError = { error ->
                trace("EventStreamingController: Stream error: ${error.message}")
                // Clear the ref so the next heartbeat, lifecycle, or network
                // event creates a fresh stream. Only clear if it is still THIS
                // stream — never null out a newer ref opened after us.
                synchronized(lock) {
                    if (streamRef === openedRef) {
                        streamRef = null
                        followSender = null
                        _live.value = false
                        _streamFailures.trySend(Unit)
                    }
                }
            },
        )
        streamRef = openedRef
        return true
    }

    fun close() = synchronized(lock) {
        streamRef?.destroy()
        streamRef = null
        followSender = null
        _live.value = false
    }

    /**
     * Drops updates the collector has not taken yet. For the end of a session only, after [close]:
     * the queues outlive the session that filled them, and the next account's collector would
     * apply what is left. A close for backgrounding or a reconnect keeps them, because the same
     * session's collector takes them when it starts again.
     */
    fun discardPendingUpdates() = synchronized(lock) {
        while (_chatUpdates.tryReceive().isSuccess) Unit
        while (_blobUpdates.tryReceive().isSuccess) Unit
    }
}
