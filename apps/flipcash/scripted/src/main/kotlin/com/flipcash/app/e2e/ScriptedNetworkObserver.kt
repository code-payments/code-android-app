package com.flipcash.app.e2e

import com.getcode.utils.network.ConnectionType
import com.getcode.utils.network.NetworkConnectivityListener
import com.getcode.utils.network.NetworkState
import com.getcode.utils.network.SignalStrength
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * The network observer of an armed process. A strict withdrawal run is offline on purpose, but its
 * in-process server still answers, so the app must not hold back the calls it makes only when
 * connected. This reports a connection while [ScriptedProcessState.isServingWithdrawal] is true.
 *
 * Otherwise, and whenever the device is connected, every answer is [real]'s. Nothing is kept: a
 * run that stops serving reads as offline again.
 */
internal class ScriptedNetworkObserver(
    private val real: NetworkConnectivityListener,
    private val process: ScriptedProcessState,
) : NetworkConnectivityListener {
    override val state: StateFlow<NetworkState> = ReachableState()

    override val isConnected: Boolean get() = real.isConnected || process.isServingWithdrawal

    override val type: ConnectionType
        get() = if (!real.isConnected && process.isServingWithdrawal) SERVED.type else real.type

    private fun reachable(device: NetworkState) =
        if (!device.connected && process.isServingWithdrawal) SERVED else device

    /**
     * [real]'s state with [reachable] applied. It is its own [StateFlow] because `stateIn` would
     * need a scope that outlives its collectors and would answer [value] from its last collection.
     * Each collector subscribes to [real] for exactly as long as it collects.
     */
    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    private inner class ReachableState : StateFlow<NetworkState> {
        override val value: NetworkState get() = reachable(real.state.value)

        override val replayCache: List<NetworkState> get() = listOf(value)

        override suspend fun collect(collector: FlowCollector<NetworkState>): Nothing {
            combine(real.state, process.servingChanges) { device, _ -> reachable(device) }
                .distinctUntilChanged()
                .collect(collector)
            awaitCancellation()
        }
    }

    private companion object {
        /** An in-process server has no link to measure, so this is the best one the app knows. */
        val SERVED = NetworkState(connected = true, signalStrength = SignalStrength.Strong, type = ConnectionType.Wifi)
    }
}
