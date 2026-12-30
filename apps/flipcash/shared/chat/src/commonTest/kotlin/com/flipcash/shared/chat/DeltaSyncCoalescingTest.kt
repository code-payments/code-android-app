package com.flipcash.shared.chat

import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.controllers.EventStreamingController
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.repository.DeltaUpdate
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.ChatStateHolder
import com.flipcash.shared.chat.internal.delegates.EventStreamDelegate
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Feed catch-up, the group feed, unarchive, gap fill and the archived-group catch-up each ask for
 * a delta sync on their own coroutine. One chat has at most one `GetDelta` in flight: a request
 * that lands mid-sync waits for it and gets one more sync from the cursor it reached, because the
 * one in flight read its cursor before that request was made.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DeltaSyncCoalescingTest {

    private val chat = ChatId("aabbccdd")

    /** Each GetDelta's starting cursor, in call order. */
    private val requestedFrom = mutableListOf<Long>()
    private var inFlight = 0
    private var maxInFlight = 0
    private var stored = 0L

    /** The first GetDelta holds its response until this completes. */
    private val releaseFirst = CompletableDeferred<Unit>()

    private val metadataDataSource = mockk<ChatMetadataDataSource>(relaxed = true).also {
        coEvery { it.getLatestEventSequence(chat, any()) } answers { stored }
        coEvery { it.applyCatchUp(chat, any(), any(), any()) } answers {
            stored = maxOf(stored, secondArg<Long>())
        }
    }

    private val messagingController = mockk<ChatMessagingController>(relaxed = true).also {
        every { it.getDelta(chat, any(), any()) } answers {
            val from = secondArg<Long>()
            requestedFrom += from
            val first = requestedFrom.size == 1
            flow {
                inFlight++
                maxInFlight = maxOf(maxInFlight, inFlight)
                try {
                    if (first) releaseFirst.await()
                    val head = from + 10
                    emit(Result.success(DeltaUpdate(messages = emptyList(), latestSequence = head, checkpointSequence = head)))
                } finally {
                    inFlight--
                }
            }
        }
    }

    private val delegate = EventStreamDelegate(
        eventStreamingController = mockk<EventStreamingController>(relaxed = true).also {
            every { it.streamFailures } returns emptyFlow()
        },
        messagingController = messagingController,
        metadataDataSource = metadataDataSource,
        messageDataSource = mockk<ChatMessageDataSource>(relaxed = true),
        memberDataSource = mockk(relaxed = true),
        tokenCoordinator = mockk(relaxed = true),
        userManager = mockk<UserManager>(relaxed = true),
        stateHolder = ChatStateHolder(),
        analytics = mockk(relaxed = true),
        exchange = mockk(relaxed = true),
        liveCash = {},
    ).apply { pinAccount = pinWithoutDatabase }

    @Test
    fun `syncs requested while one is in flight share it and run once more after`() = runTest {
        delegate.initialize(backgroundScope)

        val first = launch { delegate.performDeltaSync(chat) }
        runCurrent()
        val later = List(3) { launch { delegate.performDeltaSync(chat) } }
        runCurrent()

        assertEquals(listOf(0L), requestedFrom, "one GetDelta in flight, not one per caller")

        releaseFirst.complete(Unit)
        (later + first).joinAll()

        assertEquals(listOf(0L, 10L), requestedFrom, "one rerun from the cursor the first sync reached")
        assertEquals(1, maxInFlight)
        assertEquals(20L, stored)
    }

    @Test
    fun `a sync requested after the last one finished runs on its own`() = runTest {
        delegate.initialize(backgroundScope)
        releaseFirst.complete(Unit)

        delegate.performDeltaSync(chat)
        delegate.performDeltaSync(chat)

        assertEquals(listOf(0L, 10L), requestedFrom)
        assertEquals(20L, stored)
    }

    @Test
    fun `cancelling a caller leaves the shared sync running`() = runTest {
        delegate.initialize(backgroundScope)

        // A gap fill is cancelled whenever a newer gap reschedules it; the GetDelta it started
        // still serves the other callers.
        val gapFill = launch { delegate.performDeltaSync(chat) }
        runCurrent()
        gapFill.cancel()
        releaseFirst.complete(Unit)
        runCurrent()

        assertEquals(10L, stored)
    }
}
