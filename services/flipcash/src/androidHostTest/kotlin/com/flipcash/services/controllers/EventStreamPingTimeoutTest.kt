package com.flipcash.services.controllers

import com.codeinc.flipcash.gen.events.v1.EventStreamingService as RpcEventStreamingService
import com.codeinc.flipcash.gen.events.v1.Model as EventModel
import com.flipcash.services.internal.network.api.EventStreamingApi
import com.flipcash.services.internal.network.services.EventStreamingService
import com.flipcash.services.internal.repositories.InternalEventStreamingRepository
import com.flipcash.services.user.UserManager
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.model.accounts.AccountCluster
import com.google.protobuf.Duration
import com.google.protobuf.Timestamp
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The chat open trusts a held head only while [EventStreamingController.isStreamActive] is true
 * (`ChatOpenSyncTest` covers that side). This covers the other side: a server that stops pinging
 * turns the flag off once twice its ping delay has passed, through the real service and stream
 * reference rather than a fake.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EventStreamPingTimeoutTest {

    private val api = mockk<EventStreamingApi>()
    private val userManager = mockk<UserManager>(relaxed = true)
    private val controller = EventStreamingController(
        InternalEventStreamingRepository(EventStreamingService(api)),
        userManager,
    )

    @Test
    fun `a missed ping leaves the stream inactive`() = runTest {
        val owner = Ed25519.createKeyPair(ByteArray(32) { it.toByte() })
        every { userManager.accountCluster } returns mockk<AccountCluster>(relaxed = true) {
            every { authority } returns mockk { every { keyPair } returns owner }
        }
        // The server answers the stream's opening request with one ping, then goes silent.
        every { api.streamEvents(any()) } answers {
            val requests = firstArg<Flow<RpcEventStreamingService.StreamEventsRequest>>()
            channelFlow {
                launch { requests.collect { } }
                send(ping(delaySeconds = PING_DELAY_SECONDS))
                awaitClose()
            }
        }

        controller.open(backgroundScope)
        runCurrent()
        assertTrue(controller.isStreamActive, "the ping activates the stream")

        // A ping sets the timeout to twice its delay.
        val timeoutMillis = PING_DELAY_SECONDS * 2 * 1_000L
        advanceTimeBy(timeoutMillis - 1)
        runCurrent()
        assertTrue(controller.isStreamActive, "still inside the timeout")

        advanceTimeBy(2)
        runCurrent()
        assertFalse(controller.isStreamActive, "the missed ping times the stream out")
    }

    private fun ping(delaySeconds: Long) = RpcEventStreamingService.StreamEventsResponse.newBuilder()
        .setPing(
            EventModel.ServerPing.newBuilder()
                .setTimestamp(Timestamp.newBuilder().setSeconds(1_762_000_000L))
                .setPingDelay(Duration.newBuilder().setSeconds(delaySeconds)),
        )
        .build()

    private companion object {
        const val PING_DELAY_SECONDS = 5L
    }
}
