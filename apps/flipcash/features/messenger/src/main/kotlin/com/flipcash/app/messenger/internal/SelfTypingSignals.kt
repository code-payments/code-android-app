package com.flipcash.app.messenger.internal

import com.flipcash.services.models.chat.TypingState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch

/**
 * The typing signals the viewer's composer sends, from each change to its text and each time the
 * keyboard is dismissed.
 *
 * STILL_TYPING goes out every [TypingConstraints.interval] from STARTED_TYPING, on its own timer;
 * a keystroke only pushes back the [TypingConstraints.timeout] that sends STOPPED_TYPING. The
 * receiver expires a typist it hasn't heard from in 10s, so a heartbeat that restarted with each
 * keystroke sent nothing after STARTED_TYPING while someone typed faster than the interval.
 *
 * [isSelfTyping] reads whether the viewer is currently shown as typing, which this flow's own
 * signals change.
 */
internal fun Flow<ComposerTypingInput>.selfTypingSignals(
    constraints: () -> TypingConstraints,
    isSelfTyping: () -> Boolean,
): Flow<TypingState> = channelFlow {
    var heartbeat: Job? = null
    var idle: Job? = null
    fun stopTimers() {
        heartbeat?.cancel()
        heartbeat = null
        idle?.cancel()
        idle = null
    }

    collect { input ->
        val text = when (input) {
            is ComposerTypingInput.Text -> input.text
            // Ends typing the way an empty composer does, timers included.
            ComposerTypingInput.KeyboardDismissed -> ""
        }

        if (!constraints().enabled) {
            stopTimers()
            return@collect
        }

        if (text.isEmpty()) {
            stopTimers()
            if (isSelfTyping()) {
                send(TypingState.STOPPED_TYPING)
            }
            return@collect
        }

        if (!isSelfTyping()) {
            send(TypingState.STARTED_TYPING)
        }

        val current = constraints()
        if (heartbeat == null) {
            heartbeat = launch {
                while (true) {
                    delay(current.interval)
                    send(TypingState.STILL_TYPING)
                }
            }
        }
        idle?.cancel()
        idle = launch {
            delay(current.timeout)
            heartbeat?.cancel()
            heartbeat = null
            idle = null
            send(TypingState.STOPPED_TYPING)
        }
    }
}

/** What [selfTypingSignals] reacts to, in the order the composer produced it. */
internal sealed interface ComposerTypingInput {
    /** The composer's text after a change. */
    data class Text(val text: String) : ComposerTypingInput

    /** The keyboard closed, which ends typing whatever the text holds. */
    data object KeyboardDismissed : ComposerTypingInput
}
