package com.flipcash.services.internal.network.services

import com.codeinc.flipcash.gen.events.v1.EventStreamingService as RpcEventStreamingService
import com.codeinc.flipcash.gen.events.v1.Model as EventModel
import com.flipcash.services.internal.network.api.EventStreamingApi
import com.flipcash.services.internal.network.extensions.authenticate
import com.flipcash.services.internal.network.extensions.toBlobUpdate
import com.flipcash.services.internal.network.extensions.toChatUpdate
import com.flipcash.services.models.StreamEventsError
import com.flipcash.services.models.chat.BlobUpdate
import com.flipcash.services.models.chat.ChatUpdate
import com.getcode.ed25519kmp.Ed25519.KeyPair
import com.getcode.opencode.internal.bidi.BidirectionalStreamReference
import com.getcode.opencode.internal.bidi.openBidirectionalStream
import com.getcode.utils.ClockSource
import com.getcode.utils.TraceManager
import com.getcode.utils.TraceType
import com.getcode.utils.trace
import com.google.protobuf.Timestamp
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.datetime.Instant
import kotlinx.coroutines.launch
import javax.inject.Inject

typealias EventStreamReference = BidirectionalStreamReference<RpcEventStreamingService.StreamEventsRequest, RpcEventStreamingService.StreamEventsResponse>

/** Puts a FollowArchive(follow, seq) on the stream attempt it was handed out for. */
typealias FollowArchiveSender = (follow: Boolean, seq: Long) -> Unit

internal class EventStreamingService @Inject constructor(
    private val api: EventStreamingApi,
) {
    fun openEventStream(
        scope: CoroutineScope,
        owner: KeyPair,
        onEvent: (ChatUpdate) -> Unit,
        onBlobUpdate: (BlobUpdate) -> Unit = {},
        onError: (Throwable) -> Unit = {},
        onStreamStarted: (sendFollowArchive: FollowArchiveSender) -> Unit = {},
        onFollowArchiveAck: (seq: Long) -> Unit = {},
        onStreamActivated: () -> Unit = {},
        onStreamDropped: () -> Unit = {},
        onPing: (serverTimeMs: Long) -> Unit = {},
    ): EventStreamReference {
        trace(tag = "event-stream", message = "Opening stream.")
        val streamReference = EventStreamReference(scope, "event-streaming")

        streamReference.retain()
        streamReference.timeoutHandler = {
            trace(tag = "event-stream", message = "Timed out, signaling error for reconnect")
            streamReference.destroy()
            onError(IllegalStateException("Event stream timed out"))
        }

        streamReference.coroutineScope.launch {
            openStream(
                scope, owner, streamReference, onEvent, onBlobUpdate, onError,
                onStreamStarted, onFollowArchiveAck, onStreamActivated, onStreamDropped, onPing,
            )
        }

        return streamReference
    }

    private fun openStream(
        scope: CoroutineScope,
        owner: KeyPair,
        streamRef: EventStreamReference,
        onEvent: (ChatUpdate) -> Unit,
        onBlobUpdate: (BlobUpdate) -> Unit,
        onError: (Throwable) -> Unit,
        onStreamStarted: (sendFollowArchive: FollowArchiveSender) -> Unit,
        onFollowArchiveAck: (seq: Long) -> Unit,
        onStreamActivated: () -> Unit,
        onStreamDropped: () -> Unit,
        onPing: (serverTimeMs: Long) -> Unit,
    ) {
        openBidirectionalStream(
            streamRef = streamRef,
            apiCall = api::streamEvents,
            initialRequest = {
                val params = RpcEventStreamingService.StreamEventsRequest.Params.newBuilder()
                    .setTs(currentTimestamp())
                    .apply { setAuth(authenticate(owner)) }
                    .build()

                RpcEventStreamingService.StreamEventsRequest.newBuilder()
                    .setParams(params)
                    .build()
            },
            reconnectOnUnavailable = true,
            reconnectOnCancelled = true,
            reconnectOnAborted = true,
            reconnectDelayMs = 1_000L,
            maxReconnectDelayMs = 30_000L,
            onError = { onError(it) },
            onStreamActivated = onStreamActivated,
            onReconnectAttempt = { _, _ -> onStreamDropped() },
            // Right after Params on every attempt, so a reconnect can restore following.
            onInitialRequestSent = { sendRequest ->
                onStreamStarted { follow, seq ->
                    val followArchive = RpcEventStreamingService.StreamEventsRequest.FollowArchive.newBuilder()
                        .setFollow(follow)
                        .setSeq(seq)
                        .build()
                    sendRequest(
                        RpcEventStreamingService.StreamEventsRequest.newBuilder()
                            .setFollowArchive(followArchive)
                            .build()
                    )
                    trace(tag = "event-stream", message = "FollowArchive(follow=$follow, seq=$seq) sent")
                }
            },
            responseHandler = { response, sendRequest ->
                when (response.typeCase) {
                    RpcEventStreamingService.StreamEventsResponse.TypeCase.PING -> {
                        val pong = RpcEventStreamingService.StreamEventsRequest.newBuilder()
                            .setPong(
                                EventModel.ClientPong.newBuilder()
                                    .setTimestamp(currentTimestamp())
                            )
                            .build()

                        streamRef.receivedPing(updatedTimeout = response.ping.pingDelay.seconds * 1_000L)
                        sendRequest(pong)
                        val serverTime = Instant.fromEpochSeconds(response.ping.timestamp.seconds, response.ping.timestamp.nanos)
                        val driftMillis = Clock.System.now().toEpochMilliseconds() - serverTime.toEpochMilliseconds()
                        TraceManager.recordClockDrift(driftMillis, source = ClockSource.EventStream)
                        trace(tag = "event-stream", message = "Pong. Server timestamp: $serverTime (drift ${driftMillis}ms)")
                        // A ping without a timestamp would read as the epoch and anchor a watch
                        // at 1970, so only a stamped ping is passed on.
                        if (response.ping.hasTimestamp()) onPing(serverTime.toEpochMilliseconds())
                    }

                    RpcEventStreamingService.StreamEventsResponse.TypeCase.EVENTS -> {
                        response.events.eventsList.forEach { event ->
                            when (event.typeCase) {
                                EventModel.Event.TypeCase.CHAT_UPDATE -> {
                                    onEvent(event.chatUpdate.toChatUpdate())
                                }
                                EventModel.Event.TypeCase.BLOB_UPDATE -> {
                                    onBlobUpdate(event.blobUpdate.toBlobUpdate())
                                }
                                else -> {
                                    trace(
                                        tag = "event-stream",
                                        message = "Received unhandled event type: ${event.typeCase}",
                                        type = TraceType.Log,
                                    )
                                }
                            }
                        }
                    }

                    RpcEventStreamingService.StreamEventsResponse.TypeCase.ERROR -> {
                        val error = when (response.error.code) {
                            RpcEventStreamingService.StreamEventsResponse.StreamError.Code.DENIED ->
                                StreamEventsError.Denied()
                            RpcEventStreamingService.StreamEventsResponse.StreamError.Code.INVALID_TIMESTAMP ->
                                StreamEventsError.InvalidTimestamp()
                            else -> StreamEventsError.Unrecognized()
                        }
                        onError(error)
                        trace(
                            tag = "event-stream",
                            message = "Error: ${response.error.code}",
                            type = TraceType.Error,
                        )
                    }

                    RpcEventStreamingService.StreamEventsResponse.TypeCase.FOLLOW_ARCHIVE_ACK -> {
                        trace(tag = "event-stream", message = "FollowArchiveAck(seq=${response.followArchiveAck.seq})")
                        onFollowArchiveAck(response.followArchiveAck.seq)
                    }

                    RpcEventStreamingService.StreamEventsResponse.TypeCase.TYPE_NOT_SET -> {
                        trace(
                            tag = "event-stream",
                            message = "Received empty message.",
                            type = TraceType.Error,
                        )
                    }

                    // A response type newer than this build. Not an error: the server added it.
                    null -> {
                        trace(
                            tag = "event-stream",
                            message = "Received unknown response type.",
                            type = TraceType.Log,
                        )
                    }
                }
            }
        )
    }

    private fun currentTimestamp(): Timestamp {
        val now = Clock.System.now()
        return Timestamp.newBuilder()
            .setSeconds(now.epochSeconds)
            .setNanos(now.nanosecondsOfSecond)
            .build()
    }
}
