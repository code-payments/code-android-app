package com.flipcash.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.Metric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Frame timing while flinging the chat list and the activity list, and the older pages each
 * fling pulls in.
 *
 * Every iteration starts from a fresh process with the list at its top, then flings toward older
 * rows and back. Pages a mediator fetched stay in the database, so after the first run the older
 * rows usually come from there: [PageLoadMetric]'s count says which. Every journey only reads.
 */
@OptIn(ExperimentalMetricApi::class)
@RunWith(AndroidJUnit4::class)
@LargeTest
class ListScrollBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun chatList() = scroll(
        list = "chat_list",
        metrics = listOf(FrameTimingMetric()),
        setup = {
            device.wait(Until.findObject(By.res("nav_chats")), TIMEOUT)?.click()
            device.wait(Until.hasObject(By.res("send_contact_row")), TIMEOUT)
        },
    )

    @Test
    fun activity() = scroll(
        list = "activity_history_list",
        metrics = listOf(FrameTimingMetric(), PageLoadMetric("feed")),
        setup = {
            device.wait(Until.findObject(By.res("nav_wallet")), TIMEOUT)?.click()
            device.wait(Until.hasObject(By.res("wallet_content")), TIMEOUT)
            // Money opens the history from its See More button, drawn only when the account has more
            // than the ten rows it lists (so this account needs eleven or more entries); the classic
            // wallet opens it from the header.
            val entry =
                if (device.hasObject(By.res("money_activity"))) By.res("money_see_more") else By.text(RECENT_ACTIVITY)
            for (i in 0 until MAX_SCROLLS) {
                if (device.hasObject(entry)) break
                try {
                    device.findObject(By.res("wallet_content"))?.scroll(Direction.DOWN, 0.8f)
                } catch (_: StaleObjectException) {
                    // Recomposed; the next pass re-finds it.
                }
            }
            checkNotNull(device.findObject(entry)) { "No way into $RECENT_ACTIVITY in the wallet (Money needs more than ten entries for See More)" }.click()
            device.wait(Until.hasObject(By.res("activity_history_list").hasChild(By.depth(1))), TIMEOUT)
        },
    )

    /**
     * Older messages in a long chat, named by `-e CHAT_TITLE`. The list is reversed, so older is up.
     * Only the page loads: frame timing in the transcript belongs to `ChatScrollBenchmark`.
     */
    @Test
    fun chatHistory() = scroll(
        list = ChatBenchmark.MESSAGE_LIST,
        metrics = listOf(PageLoadMetric("chat")),
        older = Direction.UP,
        setup = { openChat(ChatBenchmark.chatTitle) },
    )

    private fun scroll(
        list: String,
        metrics: List<Metric>,
        older: Direction = Direction.DOWN,
        setup: MacrobenchmarkScope.() -> Unit,
    ) = rule.measureRepeated(
        packageName = PACKAGE_NAME,
        metrics = metrics,
        compilationMode = CompilationMode.Partial(baselineProfileMode = BaselineProfileMode.Require),
        iterations = ITERATIONS,
        setupBlock = {
            killProcess()
            startActivityAndWait()
            setup()
            checkNotNull(device.wait(Until.findObject(By.res(list)), TIMEOUT)) { "$list not shown" }
            device.waitForIdle()
        },
    ) {
        val back = if (older == Direction.DOWN) Direction.UP else Direction.DOWN
        repeat(FLINGS) { fling(list, older) }
        repeat(FLINGS) { fling(list, back) }
    }

    /** Re-finds the list each time: a recomposition makes a held one stale. */
    private fun MacrobenchmarkScope.fling(list: String, direction: Direction) {
        val node = device.findObject(By.res(list)) ?: return
        try {
            node.setGestureMargin(device.displayWidth / 5)
            node.fling(direction)
        } catch (_: StaleObjectException) {
            // Recomposed mid-fling; the next call re-finds it.
        }
        device.waitForIdle()
    }

    private companion object {
        const val PACKAGE_NAME = "com.flipcash.app.android"
        const val ITERATIONS = 5
        const val TIMEOUT = 15_000L
        const val FLINGS = 4
        const val MAX_SCROLLS = 8
        const val RECENT_ACTIVITY = "Recent Activity"
    }
}
