package com.flipcash.services.controllers

import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.BlobVerdict
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where the event stream reports a blob reaching READY or REJECTED. Delivery is best-effort: a
 * receiver that hears nothing still polls GetBlobs, and drops a verdict for a blob it isn't
 * waiting on.
 */
fun interface BlobVerdictSink {
    fun settled(verdict: BlobVerdict)

    companion object {
        val None = BlobVerdictSink { }
    }
}

/**
 * The event stream's verdicts, handed to whoever waits on that blob. A waiter opens a [Watch] on a
 * blob id before the server can finish it, so a verdict that lands early is kept. Any number of
 * watches can share an id: [settled] completes each open one and drops a verdict nobody watches.
 *
 * [BlobStorageController] opens a watch when it reserves a blob and parks it here once the bytes are
 * stored, for the wait on that blob to [claim]. It parks here, not on the controller, because the
 * controller is unscoped: the store and the wait can run on different instances.
 */
@Singleton
class BlobVerdicts @Inject constructor() : BlobVerdictSink {

    private val lock = Any()
    private val open = HashMap<BlobId, MutableList<Watch>>()
    private val parked = HashMap<BlobId, Watch>()

    /** One wait on [blobId]. [close] it when the wait ends, however it ends. */
    inner class Watch internal constructor(val blobId: BlobId) {
        private val _verdict = CompletableDeferred<BlobVerdict>()

        /** Completes with the first verdict the stream reports for [blobId] while this is open. */
        val verdict: Deferred<BlobVerdict> get() = _verdict

        internal fun complete(verdict: BlobVerdict) {
            _verdict.complete(verdict)
        }

        /** Stops this watch. Other watches on the same id keep theirs. */
        fun close() = synchronized(lock) {
            open[blobId]?.let { watches ->
                watches.removeAll { it === this }
                if (watches.isEmpty()) open.remove(blobId)
            }
            if (parked[blobId] === this) parked.remove(blobId)
        }
    }

    /** Opens a watch on [blobId]. A verdict that arrives before this call is not replayed. */
    fun watch(blobId: BlobId): Watch = synchronized(lock) {
        Watch(blobId).also { open.getOrPut(blobId) { mutableListOf() } += it }
    }

    /** Holds [watch] for the wait on its blob to [claim]. */
    internal fun park(watch: Watch) = synchronized(lock) {
        val previous = parked.put(watch.blobId, watch)
        if (previous != null && previous !== watch) previous.close()
    }

    /** Takes the watch parked for [blobId], or null when none is (the blob was stored earlier). */
    internal fun claim(blobId: BlobId): Watch? = synchronized(lock) { parked.remove(blobId) }

    override fun settled(verdict: BlobVerdict) {
        val watching = synchronized(lock) { open[verdict.blobId]?.toList() } ?: return
        watching.forEach { it.complete(verdict) }
    }

    /** How many watches are open, across all ids. */
    internal val openWatches: Int get() = synchronized(lock) { open.values.sumOf { it.size } }
}
