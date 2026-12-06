package com.flipcash.app.core.backup

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Told when the server accepts a message send, so the first one can raise a push ask (spec B3). */
interface MessageSendObserver {

    suspend fun messageAccepted()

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

    /** True from the moment an ask is due until the host takes it with [begin]. */
    val pending: StateFlow<Boolean> = _pending.asStateFlow()

    /**
     * Nothing once done or while a request is out. Nothing while the gate is closed, so the next
     * accepted send asks. Otherwise raises the ask, without marking it done.
     */
    override suspend fun messageAccepted() = decision.withLock {
        if (inFlight || store.firstMessageAskDone()) return@withLock
        if (!allowsPushAsk()) return@withLock
        _pending.value = true
    }

    /**
     * Takes the raised ask and re-checks the live gate right before the OS request: false when none
     * was raised, or when the Access Key backup now wins, which drops the ask with the flag unset.
     * A true result must be followed by [decisionReturned].
     */
    suspend fun begin(): Boolean = decision.withLock {
        if (!_pending.compareAndSet(expect = true, update = false)) return@withLock false
        if (inFlight || store.firstMessageAskDone() || !allowsPushAsk()) return@withLock false
        inFlight = true
        true
    }

    /** The permission decision returned (or none was needed): the ask is done for good. */
    suspend fun decisionReturned() = decision.withLock {
        inFlight = false
        store.markFirstMessageAskDone()
    }
}
