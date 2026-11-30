package com.flipcash.app.messenger.internal

import com.flipcash.services.models.chat.TypingState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SelfTypingSignalsTest {

    private val constraints = TypingConstraints(
        enabled = true,
        resolved = true,
        interval = 3.seconds,
        timeout = 5.seconds,
    )

    /** The composer's input, and each signal sent as (virtual seconds, signal). */
    private class Composer(scope: TestScope, constraints: TypingConstraints) {
        private val input = MutableSharedFlow<ComposerTypingInput>()
        val signals = mutableListOf<Pair<Long, TypingState>>()
        private var selfTyping = false

        init {
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
                input.selfTypingSignals({ constraints }, { selfTyping }).collect { signal ->
                    // Mirrors TypingReducer: STARTED and STOPPED flip the composer's typing state.
                    when (signal) {
                        TypingState.STARTED_TYPING -> selfTyping = true
                        TypingState.STOPPED_TYPING -> selfTyping = false
                        else -> Unit
                    }
                    signals += scope.testScheduler.currentTime / 1000 to signal
                }
            }
        }

        suspend fun type(text: String) = input.emit(ComposerTypingInput.Text(text))

        suspend fun dismissKeyboard() = input.emit(ComposerTypingInput.KeyboardDismissed)
    }

    @Test
    fun `typing faster than the heartbeat still sends STILL_TYPING every interval`() = runTest {
        val composer = Composer(this, constraints)

        // One keystroke a second for 12 seconds, each sooner than the 3s heartbeat.
        repeat(12) { i ->
            composer.type("h".repeat(i + 1))
            advanceTimeBy(1.seconds)
        }
        advanceTimeBy(20.seconds)

        assertEquals(
            listOf(
                0L to TypingState.STARTED_TYPING,
                3L to TypingState.STILL_TYPING,
                6L to TypingState.STILL_TYPING,
                9L to TypingState.STILL_TYPING,
                12L to TypingState.STILL_TYPING,
                15L to TypingState.STILL_TYPING,
                // The last keystroke was at 11s, so typing stops 5s later.
                16L to TypingState.STOPPED_TYPING,
            ),
            composer.signals,
        )
    }

    @Test
    fun `a pause stops typing one timeout after the last keystroke`() = runTest {
        val composer = Composer(this, constraints)

        composer.type("h")
        advanceTimeBy(2.seconds)
        composer.type("hi")
        advanceTimeBy(20.seconds)

        assertEquals(
            listOf(
                0L to TypingState.STARTED_TYPING,
                3L to TypingState.STILL_TYPING,
                6L to TypingState.STILL_TYPING,
                // The second keystroke was at 2s, so typing stops 5s later.
                7L to TypingState.STOPPED_TYPING,
            ),
            composer.signals,
        )
    }

    @Test
    fun `clearing the text stops typing at once and ends the heartbeat`() = runTest {
        val composer = Composer(this, constraints)

        composer.type("h")
        advanceTimeBy(1.seconds)
        composer.type("")
        advanceTimeBy(20.seconds)

        assertEquals(
            listOf(
                0L to TypingState.STARTED_TYPING,
                1L to TypingState.STOPPED_TYPING,
            ),
            composer.signals,
        )
    }

    @Test
    fun `dismissing the keyboard stops typing at once and ends the heartbeat`() = runTest {
        val composer = Composer(this, constraints)

        composer.type("h")
        advanceTimeBy(1.seconds)
        composer.dismissKeyboard()
        advanceTimeBy(20.seconds)

        // No STILL_TYPING from the old heartbeat, and no second STOPPED_TYPING from the old
        // idle timer.
        assertEquals(
            listOf(
                0L to TypingState.STARTED_TYPING,
                1L to TypingState.STOPPED_TYPING,
            ),
            composer.signals,
        )
    }

    @Test
    fun `typing after dismissing the keyboard starts again`() = runTest {
        val composer = Composer(this, constraints)

        composer.type("h")
        advanceTimeBy(1.seconds)
        composer.dismissKeyboard()
        advanceTimeBy(1.seconds)
        composer.type("hi")
        advanceTimeBy(20.seconds)

        assertEquals(
            listOf(
                0L to TypingState.STARTED_TYPING,
                1L to TypingState.STOPPED_TYPING,
                2L to TypingState.STARTED_TYPING,
                5L to TypingState.STILL_TYPING,
                // The keystroke was at 2s, so typing stops 5s later.
                7L to TypingState.STOPPED_TYPING,
            ),
            composer.signals,
        )
    }
}
