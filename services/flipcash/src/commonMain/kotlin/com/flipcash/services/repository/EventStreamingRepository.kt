package com.flipcash.services.repository

import com.flipcash.services.internal.network.services.EventStreamReference
import com.flipcash.services.internal.network.services.FollowArchiveSender
import com.flipcash.services.models.chat.BlobUpdate
import com.flipcash.services.models.chat.ChatUpdate
import com.getcode.ed25519kmp.Ed25519.KeyPair
import kotlinx.coroutines.CoroutineScope

interface EventStreamingRepository {
    fun openEventStream(
        scope: CoroutineScope,
        owner: KeyPair,
        onEvent: (ChatUpdate) -> Unit,
        onBlobUpdate: (BlobUpdate) -> Unit = {},
        onError: (Throwable) -> Unit = {},
        // Once per stream attempt, right after Params, with a sender bound to that attempt.
        onStreamStarted: (sendFollowArchive: FollowArchiveSender) -> Unit = {},
        onFollowArchiveAck: (seq: Long) -> Unit = {},
        // Once per stream attempt, on its first response. A second call on one stream means the
        // reconnect loop brought it back after it dropped.
        onStreamActivated: () -> Unit = {},
        // Each time an attempt ends and the reconnect loop retries. Until the next
        // [onStreamActivated] the stream delivers nothing.
        onStreamDropped: () -> Unit = {},
        // Each server ping that carries a timestamp, with that timestamp in epoch milliseconds.
        // Server time, so a caller can compare it with message timestamps without the device clock.
        onPing: (serverTimeMs: Long) -> Unit = {},
    ): EventStreamReference
}
