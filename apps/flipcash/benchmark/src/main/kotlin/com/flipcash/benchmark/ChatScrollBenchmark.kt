package com.flipcash.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.uiautomator.Direction
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Frame timing for scrolling an open chat: MessageList, MessageRow and the bubbles, photos and
 * reaction pills they draw. Each iteration reopens the chat at its newest message, flings back
 * through older pages, then forward to the newest again.
 *
 * Needs a signed-in device and the `CHAT_TITLE` argument (see [ChatBenchmark]). View-only:
 * nothing is sent or typed.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class ChatScrollBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun scroll() {
        val title = ChatBenchmark.chatTitle
        var warmed = false
        rule.measureRepeated(
            packageName = ChatBenchmark.PACKAGE_NAME,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.Partial(baselineProfileMode = BaselineProfileMode.Require),
            iterations = ITERATIONS,
            setupBlock = {
                openChat(title)
                if (!warmed) {
                    // One unmeasured pass, so no iteration times the first network fetch and
                    // decode of the chat's photos or the first load of its older pages.
                    repeat(FLINGS) { flingMessages(Direction.UP) }
                    repeat(FLINGS) { flingMessages(Direction.DOWN) }
                    warmed = true
                    openChat(title)
                }
            },
        ) {
            repeat(FLINGS) { flingMessages(Direction.UP) }
            repeat(FLINGS) { flingMessages(Direction.DOWN) }
        }
    }

    private companion object {
        const val ITERATIONS = 5
        const val FLINGS = 4
    }
}
