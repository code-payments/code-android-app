package com.flipcash.shared.chat

import com.getcode.utils.network.ConnectionType
import com.getcode.utils.network.NetworkState
import com.getcode.utils.network.SignalStrength
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A bill that is ready before the connectivity observer reports the network back waits for it,
 * and is dropped without the session's offline dialog when it never does.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatCashBillPresenterTest {
    private fun state(connected: Boolean) =
        NetworkState(connected, SignalStrength.Unknown, ConnectionType.Wifi)

    private class Probe {
        var decideOk = true
        var built = 0
        val shown = mutableListOf<String>()
    }

    private suspend fun present(
        probe: Probe,
        network: MutableStateFlow<NetworkState>,
        priced: Boolean = true,
        showResult: Boolean = true,
        whilePricing: () -> Unit = {},
    ) = presentChatCashBill<String, String>(
        network = network,
        decide = { if (probe.decideOk) "share" else null },
        build = { probe.built++; whilePricing(); if (priced) "bill" else null },
        show = { probe.shown += it; showResult },
    )

    @Test
    fun connectedOnArrival_showsOnceWithoutWaiting() = runTest {
        val probe = Probe()
        val shown = present(probe, MutableStateFlow(state(true)))
        assertTrue(shown)
        assertEquals(listOf("bill"), probe.shown)
        assertEquals(0L, currentTime)
    }

    @Test
    fun connectivityReturnsAfterTheOffer_showsTheBillOnce() = runTest {
        val probe = Probe()
        val network = MutableStateFlow(state(false))
        var result: Boolean? = null
        launch { result = present(probe, network) }

        advanceTimeBy(2_500)
        assertEquals(emptyList(), probe.shown, "nothing shows while offline")
        assertEquals(0, probe.built, "nothing is priced while offline")

        network.value = state(true)
        testScheduler.advanceUntilIdle()

        assertEquals(true, result)
        assertEquals(listOf("bill"), probe.shown)
    }

    @Test
    fun connectivityNeverReturns_dropsTheBillWithoutShowingOrRefusing() = runTest {
        val probe = Probe()
        val shown = present(probe, MutableStateFlow(state(false)))

        assertFalse(shown)
        assertEquals(CHAT_CASH_BILL_CONNECTIVITY_WAIT_MS, currentTime)
        // `show` is the session call that raises the offline dialog; it is never reached.
        assertEquals(emptyList(), probe.shown)
        assertEquals(0, probe.built)
    }

    @Test
    fun chatClosesDuringTheWait_showsNoBill() = runTest {
        val probe = Probe()
        val network = MutableStateFlow(state(false))
        var result: Boolean? = null
        launch { result = present(probe, network) }

        advanceTimeBy(1_000)
        probe.decideOk = false // the chat closed, or something opened over it
        network.value = state(true)
        testScheduler.advanceUntilIdle()

        assertEquals(false, result)
        assertEquals(emptyList(), probe.shown)
        assertEquals(0, probe.built, "a declined bill is not priced")
    }

    @Test
    fun connectivityDropsWhilePricing_dropsTheBillWithoutShowing() = runTest {
        val probe = Probe()
        val network = MutableStateFlow(state(true))
        val shown = present(probe, network, whilePricing = { network.value = state(false) })

        assertFalse(shown)
        assertEquals(1, probe.built)
        // `show` is the session call that raises the offline dialog; it is never reached.
        assertEquals(emptyList(), probe.shown)
    }

    @Test
    fun theChatClosesWhilePricing_showsNoBill() = runTest {
        val probe = Probe()
        val shown = present(probe, MutableStateFlow(state(true)), whilePricing = { probe.decideOk = false })

        assertFalse(shown)
        assertEquals(emptyList(), probe.shown)
    }

    @Test
    fun declinedOnArrival_neverWaitsOrPrices() = runTest {
        val probe = Probe().apply { decideOk = false }
        val shown = present(probe, MutableStateFlow(state(false)))

        assertFalse(shown)
        assertEquals(0L, currentTime)
        assertEquals(0, probe.built)
    }

    @Test
    fun showRefused_isLoggedAsNotShown() = runTest {
        val probe = Probe()
        val shown = present(probe, MutableStateFlow(state(true)), showResult = false)

        assertFalse(shown)
    }
}
