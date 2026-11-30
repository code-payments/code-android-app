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

    /** The composer's text, and each signal sent as (virtual seconds, signal). */
    private class Composer(scope: TestScope, constraints: TypingConstraints) {
        val text = MutableSharedFlow<String>()
        val signals = mutableListOf<Pair<Long, TypingState>>()
        private var selfTyping = false

        init {
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
                text.selfTypingSignals({ constraints }, { selfTyping }).collect { signal ->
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
    }

    @Test
    fun `typing faster than the heartbeat still sends STILL_TYPING every interval`() = runTest {
        val composer = Composer(this, constraints)

        // One keystroke a second for 12 seconds, each sooner than the 3s heartbeat.
        repeat(12) { i ->
            composer.text.emit("h".repeat(i + 1))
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

        composer.text.emit("h")
        advanceTimeBy(2.seconds)
        composer.text.emit("hi")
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

        composer.text.emit("h")
        advanceTimeBy(1.seconds)
        composer.text.emit("")
        advanceTimeBy(20.seconds)

        assertEquals(
            listOf(
                0L to TypingState.STARTED_TYPING,
                1L to TypingState.STOPPED_TYPING,
            ),
            composer.signals,
        )
    }
}
