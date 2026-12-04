package com.flipcash.shared.chat

import com.getcode.utils.TraceType
import com.getcode.utils.network.NetworkState
import com.getcode.utils.trace
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/** How long a received bill waits for the device to report a connection before it is dropped. */
const val CHAT_CASH_BILL_CONNECTIVITY_WAIT_MS = 10_000L

/**
 * Runs one cash arrival through pricing and presentation: decide, wait for connectivity, decide
 * again, price, decide again, check connectivity again, show.
 *
 * The wait exists because a bill that arrives by catch-up (a reconnect's delta sync) can be ready
 * before the connectivity observer reports the network back, and the session refuses to show a bill
 * while it reports offline, with an error dialog. Waiting up to [connectivityWaitMs] lets that
 * report land. If it never does the bill is dropped without a dialog; the message bubble still
 * draws. The decision is re-run after the wait, before the bill is priced, and again after pricing,
 * since both suspend; connectivity is re-read just before [show] for the same reason.
 *
 * Returns whether [show] started a bill.
 */
suspend fun <Share : Any, Bill : Any> presentChatCashBill(
    chatLabel: String,
    network: StateFlow<NetworkState>,
    decide: () -> Share?,
    build: suspend (Share) -> Bill?,
    show: suspend (Bill) -> Boolean,
    nowMs: () -> Long,
    connectivityWaitMs: Long = CHAT_CASH_BILL_CONNECTIVITY_WAIT_MS,
    log: (String) -> Unit = ::logBillEffect,
): Boolean {
    val connectedOnArrival = network.value.connected
    log("effect arrival chat=$chatLabel connected=$connectedOnArrival")

    val share = decide()
    if (share == null) {
        log("effect result chat=$chatLabel shown=false reason=declined-on-arrival")
        return false
    }

    if (!connectedOnArrival) {
        val startedMs = nowMs()
        val reached = withTimeoutOrNull(connectivityWaitMs) { network.first { it.connected } } != null
        val waitedMs = nowMs() - startedMs
        if (!reached) {
            log("effect wait chat=$chatLabel outcome=timed-out afterMs=$waitedMs")
            log("effect result chat=$chatLabel shown=false reason=no-connectivity")
            return false
        }
        log("effect wait chat=$chatLabel outcome=connected afterMs=$waitedMs")
    } else {
        log("effect wait chat=$chatLabel outcome=already-connected afterMs=0")
    }

    // The wait suspended, so what was on top of the chat may not be now. Ask before pricing, not after.
    if (decide() == null) {
        log("effect result chat=$chatLabel shown=false reason=declined-after-wait")
        return false
    }

    val bill = build(share)
    if (bill == null) {
        log("effect result chat=$chatLabel shown=false reason=not-priced")
        return false
    }
    // Pricing suspends too.
    if (decide() == null) {
        log("effect result chat=$chatLabel shown=false reason=declined-after-pricing")
        return false
    }
    // So can the connection: `show` raises the offline dialog when it has dropped since the wait.
    if (!network.value.connected) {
        log("effect result chat=$chatLabel shown=false reason=no-connectivity-before-show")
        return false
    }

    val started = show(bill)
    log("effect result chat=$chatLabel shown=$started reason=${if (started) "presented" else "show-refused"}")
    return started
}

/**
 * Feeds arrivals on [arrivals] to [present], one at a time, and drops any that arrive while one is
 * still being presented.
 *
 * Busy is decided when the arrival comes in, not when a collector gets to it: each [present] runs in
 * its own child coroutine, so the collector never suspends inside one and sees the next arrival
 * straight away. A serial collector would queue the second behind the first, and with the
 * connectivity wait it could then show late, or after the first one failed. The bill the user is
 * already being offered is the one they get.
 */
suspend fun <Arrival> collectChatCashBillArrivals(
    arrivals: Flow<Arrival>,
    present: suspend (Arrival) -> Unit,
) = coroutineScope {
    val busy = Mutex()
    arrivals.collect { arrival ->
        if (!busy.tryLock()) return@collect
        launch {
            try {
                present(arrival)
            } finally {
                busy.unlock()
            }
        }
    }
}

private fun logBillEffect(message: String) =
    trace(message = message, tag = "ReceiveBillGate", type = TraceType.Process)
