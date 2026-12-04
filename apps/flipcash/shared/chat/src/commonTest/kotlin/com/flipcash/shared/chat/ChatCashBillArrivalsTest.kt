package com.flipcash.shared.chat

import com.getcode.utils.network.ConnectionType
import com.getcode.utils.network.NetworkState
import com.getcode.utils.network.SignalStrength
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A bill arriving while another is being prepared is dropped, not queued: nothing shows late, and
 * nothing shows after the first one's preparation fails.
 *
 * The collector runs in `backgroundScope`, which `advanceUntilIdle` does not drive, so each step
 * ends in `runCurrent`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatCashBillArrivalsTest {
    private val network = MutableStateFlow(NetworkState(true, SignalStrength.Unknown, ConnectionType.Wifi))

    // Production's shape: a hot flow with a small buffer and no replay.
    private val arrivals = MutableSharedFlow<Int>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    // Each arrival's preparation, held open until the test says how it ends: true prices it, false cannot.
    private val pricing = mutableMapOf<Int, CompletableDeferred<Boolean>>()
    private val built = mutableListOf<Int>()
    private val shown = mutableListOf<Int>()

    private fun pricingOf(id: Int) = pricing.getOrPut(id) { CompletableDeferred() }

    private suspend fun present(id: Int) {
        presentChatCashBill<Int, Int>(
            chatLabel = "chat",
            network = network,
            decide = { id },
            build = { share ->
                built += share
                if (pricingOf(share).await()) share else null
            },
            show = { shown += it; true },
            nowMs = { 0L },
            log = {},
        )
    }

    @Test
    fun anArrivalDuringPreparation_isDroppedWhenTheFirstBillShows() = runTest {
        backgroundScope.launch { collectChatCashBillArrivals(arrivals) { present(it) } }
        runCurrent()

        arrivals.emit(41)
        runCurrent()
        arrivals.emit(42)
        runCurrent()
        pricingOf(41).complete(true)
        runCurrent()
        pricingOf(42).complete(true)
        runCurrent()

        assertEquals(listOf(41), shown, "42 does not show after 41")
        assertEquals(listOf(41), built, "42 was never priced")
    }

    @Test
    fun anArrivalDuringPreparation_isDroppedWhenTheFirstBillFails() = runTest {
        backgroundScope.launch { collectChatCashBillArrivals(arrivals) { present(it) } }
        runCurrent()

        arrivals.emit(41)
        runCurrent()
        arrivals.emit(42)
        runCurrent()
        pricingOf(41).complete(false)
        runCurrent()
        pricingOf(42).complete(true)
        runCurrent()

        assertEquals(emptyList(), shown, "42 does not take the slot 41 gave up")
        assertEquals(listOf(41), built, "42 was never priced")
    }

    @Test
    fun anArrivalAfterPreparationEnds_isPresentedNormally() = runTest {
        backgroundScope.launch { collectChatCashBillArrivals(arrivals) { present(it) } }
        runCurrent()

        arrivals.emit(41)
        runCurrent()
        pricingOf(41).complete(true)
        runCurrent()
        arrivals.emit(43)
        runCurrent()
        pricingOf(43).complete(true)
        runCurrent()

        assertEquals(listOf(41, 43), shown)
    }
}
