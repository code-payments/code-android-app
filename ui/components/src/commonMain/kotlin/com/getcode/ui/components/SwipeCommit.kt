package com.getcode.ui.components

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.getcode.theme.SwipeMetrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Thrown by a swipe control's `action` to trigger the failure beat (shake, red track wash, error
 * haptic, and either a retry relabel or the failure cross). Any other exception resets silently.
 */
class SwipeControlFailure : Exception()

/**
 * What a failed send shows when the user can swipe again at once: the track's [title] and the
 * accessibility [announcement], both already localized.
 */
@Immutable
data class SwipeRetry(
    val title: String,
    val announcement: String,
)

/**
 * Runs a swipe control's send once the thumb commits, and holds what the control shows while it
 * runs: progress, the check for [SwipeMetrics.SuccessHoldMillis] before the completion, and a
 * failure. Mirrors iOS's `SwipeCommit`.
 */
@Stable
class SwipeCommit(
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    /** What the thumb shows. */
    enum class Phase {
        Normal,
        Loading,
        Success,
        Failure,
    }

    /** What the thumb shows; the thumb sits at the end of the track whenever this isn't [Phase.Normal]. */
    var phase: Phase by mutableStateOf(Phase.Normal)
        private set

    /** Whether the label reads the retry title, from a failed send until the next one succeeds. */
    var offersRetry: Boolean by mutableStateOf(false)
        private set

    /** Whether the track shows the red failure wash. */
    var isWashed: Boolean by mutableStateOf(false)
        private set

    /** Bumped by each failed send, which plays the shake, the error haptic and the announcement. */
    var failures: Int by mutableIntStateOf(0)
        private set

    /** Whether the last send that ran to an outcome failed. */
    var lastSendFailed: Boolean by mutableStateOf(false)
        private set

    /** Whether a send is under way, from the commit until the check clears. */
    val isInFlight: Boolean
        get() = phase == Phase.Loading || phase == Phase.Success

    /**
     * Whether the send holds its tray in place, so a queued tray waits to take its place: while its
     * action runs, and from a failure until a send succeeds; false once a send succeeds, so its
     * completion can move the tray on.
     */
    val holdsTray: Boolean
        get() = when (phase) {
            Phase.Loading, Phase.Failure -> true
            Phase.Success -> false
            Phase.Normal -> lastSendFailed
        }

    private var run: Job? = null

    /**
     * Starts a send from rest: parks the thumb and runs [action]. With [retries], a
     * [SwipeControlFailure] returns the thumb to rest under the retry title instead of showing the
     * cross.
     */
    fun start(
        scope: CoroutineScope,
        retries: Boolean,
        action: suspend () -> Unit,
        completion: (suspend () -> Unit)? = null,
    ) {
        if (phase != Phase.Normal) return
        // Ends the last failure's wash early: a retry clears it at once.
        run?.cancel()
        isWashed = false
        phase = Phase.Loading
        run = scope.launch { send(retries = retries, action = action, completion = completion) }
    }

    /**
     * Stops the hold and skips the completion, as when the control leaves the screen. A send
     * already out still runs to its end.
     */
    fun cancel() {
        run?.cancel()
        run = null
    }

    /** The send itself, from progress to reset; [start] runs it. */
    suspend fun send(
        retries: Boolean,
        action: suspend () -> Unit,
        completion: (suspend () -> Unit)? = null,
    ) {
        phase = Phase.Loading
        // NonCancellable so cancelling the hold never cancels a payment that is already out.
        val outcome = withContext(NonCancellable) {
            runCatching { action() }
        }
        if (!currentCoroutineContext().isActive) {
            reset()
            return
        }

        val error = outcome.exceptionOrNull()
        if (error == null) {
            lastSendFailed = false
            phase = Phase.Success
            try {
                sleep(SwipeMetrics.SuccessHoldMillis)
                completion?.invoke()
                sleep(SwipeMetrics.SuccessRestMillis)
            } catch (_: CancellationException) {
                reset()
                return
            } catch (_: Throwable) {
                // Match iOS: completion errors still clear the check and reset.
            }
            offersRetry = false
            reset()
            return
        }

        if (error !is SwipeControlFailure) {
            reset()
            return
        }

        failures += 1
        // Before the phase leaves Loading, so the hold never lets go in between.
        lastSendFailed = true
        isWashed = true
        if (retries) {
            phase = Phase.Normal
            offersRetry = true
            // Only the wash waits; the thumb is back at rest and can be swiped again.
            try {
                sleep(SwipeMetrics.FailureHoldMillis)
                if (currentCoroutineContext().isActive) {
                    isWashed = false
                }
            } catch (_: CancellationException) {
                // Keep offersRetry; wash is cleared by the next start() or cancellation.
            }
        } else {
            phase = Phase.Failure
            try {
                sleep(SwipeMetrics.FailureHoldMillis)
            } catch (_: CancellationException) {
                // Fall through to reset.
            }
            reset()
        }
    }

    private fun reset() {
        phase = Phase.Normal
        isWashed = false
    }
}
