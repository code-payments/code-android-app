package com.flipcash.services.repository

import com.flipcash.services.internal.network.services.EventStreamReference
import com.flipcash.services.internal.network.services.FollowArchiveSender
import com.flipcash.services.models.chat.BlobUpdate
import com.flipcash.services.models.chat.ChatUpdate
import com.getcode.ed25519kmp.Ed25519
import kotlinx.coroutines.CoroutineScope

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
    )

    private val lock = Any()
    private val _opened = mutableListOf<OpenedStream>()

    /** Every stream opened so far, oldest first. */
    val opened: List<OpenedStream> get() = synchronized(lock) { _opened.toList() }

    override fun openEventStream(
        scope: CoroutineScope,
        owner: Ed25519.KeyPair,
        onEvent: (ChatUpdate) -> Unit,
        onBlobUpdate: (BlobUpdate) -> Unit,
        onError: (Throwable) -> Unit,
        onStreamStarted: (sendFollowArchive: FollowArchiveSender) -> Unit,
        onFollowArchiveAck: (seq: Long) -> Unit,
        onStreamActivated: () -> Unit,
    ): EventStreamReference {
        val ref = EventStreamReference(scope, "fake")
        synchronized(lock) {
            _opened += OpenedStream(scope, ref, onEvent, onBlobUpdate, onError)
        }
        return ref
    }
}
