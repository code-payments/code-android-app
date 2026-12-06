package com.flipcash.app.core.backup

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * What the "Notifications are off" card needs to decide whether to show (spec B4): when
 * notifications were first seen off, when the card was last dismissed, and the moment the card was
 * last evaluated. The card judges against [State.evaluatedAt] rather than the wall clock, so it
 * changes on a refresh (the screen's resume) and never while it is being read.
 *
 * Whether notifications are on and whether the Access Key prompt allows a push ask are the caller's
 * to pass, since both live on Android types; the cadence is [NotificationsCardCadence].
 */
class NotificationsCardModel(
    private val store: PushPromptStore,
    private val now: () -> Long,
) {
    data class State(
        val deniedAt: Long? = null,
        val dismissedAt: Long? = null,
        val evaluatedAt: Long = 0L,
    )

    private val writes = Mutex()
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Reads what the install stored. Call once before the first [isVisible]. */
    suspend fun load() = writes.withLock {
        _state.value = State(
            deniedAt = store.deniedAt(),
            dismissedAt = store.dismissedAt(),
            evaluatedAt = now(),
        )
    }

    /**
     * Records the first time notifications are seen off, keeping that date on every later call, then
     * re-evaluates. Call on every resume with the current setting.
     */
    suspend fun observe(notificationsEnabled: Boolean) = writes.withLock {
        val current = _state.value
        val time = now()
        val denied = NotificationsCardCadence.recordingDenial(current.deniedAt, notificationsEnabled, time)
        if (denied != null && denied != current.deniedAt) store.setDeniedAt(denied)
        _state.value = current.copy(deniedAt = denied, evaluatedAt = time)
    }

    /** Hides the card until the cadence's dismissal wait has passed. */
    suspend fun dismiss() = writes.withLock {
        val time = now()
        store.setDismissedAt(time)
        _state.update { it.copy(dismissedAt = time, evaluatedAt = time) }
    }

    /** Re-evaluates against the current time without touching what is stored. */
    fun refresh() {
        _state.update { it.copy(evaluatedAt = now()) }
    }

    /** Clears everything the install stored and hides the card, for the debug "Reset Push Prompts" action. */
    suspend fun reset() = writes.withLock {
        store.reset()
        _state.value = State(evaluatedAt = now())
    }

    fun isVisible(
        notificationsEnabled: Boolean,
        allowsPushAsk: Boolean,
        cadence: NotificationsCardCadence,
        state: State = _state.value,
    ): Boolean = cadence.isVisible(
        notificationsEnabled = notificationsEnabled,
        deniedAt = state.deniedAt,
        dismissedAt = state.dismissedAt,
        allowsPushAsk = allowsPushAsk,
        now = state.evaluatedAt,
    )

    /** The earliest moment the card may show, or null before a denial is observed. */
    fun dueAt(cadence: NotificationsCardCadence, state: State = _state.value): Long? =
        state.deniedAt?.let { cadence.dueAt(it, state.dismissedAt) }

    /**
     * How long until the card comes due, so a refresh can be scheduled for that moment: null when no
     * denial is recorded or the card is already due as of [State.evaluatedAt] (the state itself
     * already shows it), zero when it came due since the last evaluation.
     */
    fun millisUntilDue(cadence: NotificationsCardCadence, state: State = _state.value): Long? {
        val due = dueAt(cadence, state) ?: return null
        if (due <= state.evaluatedAt) return null
        return (due - now()).coerceAtLeast(0L)
    }
}
