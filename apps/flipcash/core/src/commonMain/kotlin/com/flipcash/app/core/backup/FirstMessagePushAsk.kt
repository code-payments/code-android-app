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
 * only it knows the API level and whether the permission is already granted.
 */
class FirstMessagePushAsk(
    private val store: PushPromptStore,
    private val allowsPushAsk: () -> Boolean,
) : MessageSendObserver {

    private val decision = Mutex()
    private val _pending = MutableStateFlow(false)

    /** True from the moment an ask is due until the host consumes it. */
    val pending: StateFlow<Boolean> = _pending.asStateFlow()

    /**
     * Nothing once done. Nothing while the gate is closed, with the flag left unset so the next
     * accepted send asks. Otherwise marks the ask done and raises it.
     */
    override suspend fun messageAccepted() = decision.withLock {
        if (store.firstMessageAskDone()) return@withLock
        if (!allowsPushAsk()) return@withLock
        store.markFirstMessageAskDone()
        _pending.value = true
    }

    /** Takes the raised ask, if any. */
    fun consume(): Boolean = _pending.compareAndSet(expect = true, update = false)
}
