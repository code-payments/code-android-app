package com.flipcash.app.core.backup

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Told when the server accepts a message send, so the first one can raise a push ask (spec B3). */
interface MessageSendObserver {

    suspend fun messageAccepted()

    /**
     * A payment request is about to be sent from the create tray and will fly to its place in the
     * chat. A send the server accepts while this is held waits for [ticketSettled] before it can
     * raise the ask, so the system prompt does not land on top of the ticket's flight.
     */
    fun holdForTicket(requestId: List<Byte>) = Unit

    /**
     * The held request's ticket has settled in the chat, or will never fly (the send failed, the tray
     * closed without a flight, the flight was cancelled). Idempotent; ignored for an id that is not
     * the held one.
     */
    fun ticketSettled(requestId: List<Byte>) = Unit

    /** Observes nothing, for platforms without the ask and for tests. */
    object None : MessageSendObserver {
        override suspend fun messageAccepted() = Unit
    }
}

/**
 * The one-time push ask after the first message the server accepts (spec B3).
 *
 * It decides whether the ask is due and raises [pending]; the host shows the native prompt, since
 * only it knows the API level and whether the permission is already granted. The ask counts as done
 * only once the permission decision returns ([decisionReturned]), so a request the gate cancels or a
 * process death mid-prompt leaves it due for the next accepted send.
 */
class FirstMessagePushAsk(
    private val store: PushPromptStore,
    private val allowsPushAsk: () -> Boolean,
) : MessageSendObserver {

    private val decision = Mutex()
    private val _pending = MutableStateFlow(false)

    /** True from [begin] until [decisionReturned]; no new ask is raised while a request is out. */
    private var inFlight = false

    /** Whoever is asking for the screen to itself. The raised ask waits until there is nobody. */
    private val holds = MutableStateFlow<Set<Any>>(emptySet())

    /** True from the moment an ask is due until the host takes it with [begin]. */
    val pending: StateFlow<Boolean> = _pending.asStateFlow()

    /**
     * The request whose ticket is in flight, and whether a send was accepted while it was. Written
     * from the main thread (the flight) and under [decision] (acceptance), so it is a flow to
     * compare-and-set rather than a field behind the mutex.
     */
    private val held = MutableStateFlow<Hold?>(null)

    private data class Hold(val requestId: List<Byte>, val parked: Boolean)

    override fun holdForTicket(requestId: List<Byte>) {
        held.update { Hold(requestId, parked = it?.parked ?: false) }
    }

    override fun ticketSettled(requestId: List<Byte>) {
        while (true) {
            val hold = held.value ?: return
            if (hold.requestId != requestId) return
            if (!held.compareAndSet(hold, null)) continue
            if (hold.parked) _pending.value = true
            return
        }
    }

    /** Marks the held request as having an accepted send waiting on it; false when nothing is held. */
    private fun parkIfHeld(): Boolean {
        while (true) {
            val hold = held.value ?: return false
            if (held.compareAndSet(hold, hold.copy(parked = true))) return true
        }
    }

    /**
     * Nothing once done or while a request is out. Nothing while the gate is closed, so the next
     * accepted send asks. Otherwise raises the ask, without marking it done, unless a request's
     * ticket is still in flight: then the ask waits for [ticketSettled]. Any send accepted during
     * the hold waits with it; one ask is raised either way.
     */
    override suspend fun messageAccepted() = decision.withLock {
        if (inFlight || store.firstMessageAskDone()) return@withLock
        if (!allowsPushAsk()) return@withLock
        if (!parkIfHeld()) _pending.value = true
    }

    /**
     * Takes the raised ask and re-checks the live gate right before the OS request: false when none
     * was raised, or when the Access Key backup now wins, which drops the ask with the flag unset.
     * A true result must be followed by [decisionReturned]. Suspends while anyone holds the ask.
     */
    suspend fun begin(): Boolean {
        while (true) {
            holds.first { it.isEmpty() }
            val taken = decision.withLock {
                if (!_pending.value) return@withLock false
                val due = !inFlight && !store.firstMessageAskDone() && allowsPushAsk()
                // The store read suspends, so someone may have taken the screen meanwhile: the
                // ask stays raised and waits for them, outside the lock.
                if (due && holds.value.isNotEmpty()) return@withLock null
                _pending.value = false
                inFlight = inFlight || due
                due
            }
            if (taken != null) return taken
        }
    }

    /**
     * Keeps a raised ask from reaching the OS while [owner] is about to put something of its own in
     * front of the sender, and lets it through once every owner has let go.
     */
    fun setHeld(owner: Any, held: Boolean) = holds.update { if (held) it + owner else it - owner }

    /** The permission decision returned (or none was needed): the ask is done for good. */
    suspend fun decisionReturned() = decision.withLock {
        inFlight = false
        store.markFirstMessageAskDone()
    }
}
