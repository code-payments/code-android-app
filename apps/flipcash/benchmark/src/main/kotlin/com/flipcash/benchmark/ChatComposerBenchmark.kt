package com.flipcash.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiObject2
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Frame timing for the keyboard in an open chat, with the message list on screen. Each cycle
 * focuses the composer, waits for the keyboard to finish opening, types a line, deletes it and
 * closes the keyboard, so the measured frames cover the inset animation both ways and a
 * recomposition per keystroke. A scroll benchmark never opens the keyboard.
 *
 * Needs a signed-in device and the `CHAT_TITLE` argument (see [ChatBenchmark]). Nothing is
 * sent, and the field is emptied before the keyboard closes so no draft is left behind. Typing
 * does send typing indicators to the chat's members, so point it at a test chat.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class ChatComposerBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun typeWithKeyboard() {
        val title = ChatBenchmark.chatTitle
        rule.measureRepeated(
            packageName = ChatBenchmark.PACKAGE_NAME,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.Partial(baselineProfileMode = BaselineProfileMode.Require),
            iterations = ITERATIONS,
            setupBlock = { openChat(title) },
        ) {
            repeat(CYCLES) { typeAndDismiss() }
        }
    }

    private fun MacrobenchmarkScope.typeAndDismiss() {
        val closedTop = composerTop()
        composerField().click()
        awaitComposer("keyboard to open") { it < closedTop - MIN_KEYBOARD_PX }
        device.waitForIdle()

        device.executeShellCommand("input text $TYPED")
        device.waitForIdle()
        // Move to the end, then one delete per typed character.
        device.executeShellCommand("input keyevent KEYCODE_MOVE_END")
        device.executeShellCommand("input keyevent " + List(TYPED.replace("%s", " ").length) { "KEYCODE_DEL" }.joinToString(" "))
        device.waitForIdle()

        device.pressBack()
        awaitComposer("keyboard to close") { it >= closedTop - CLOSED_SLOP_PX }
        device.waitForIdle()
    }

    private fun MacrobenchmarkScope.composerField(): UiObject2 =
        checkNotNull(device.findObject(By.res(COMPOSER).hasDescendant(By.clazz(EDIT_TEXT)))?.findObject(By.clazz(EDIT_TEXT))) {
            "No composer text field in the open chat"
        }

    private fun MacrobenchmarkScope.composerTop(): Int =
        checkNotNull(device.findObject(By.res(COMPOSER))) { "No composer in the open chat" }.visibleBounds.top

    /** Polls the composer's top edge, which rides on the keyboard, until [done] holds. */
    private fun MacrobenchmarkScope.awaitComposer(what: String, done: (Int) -> Boolean) {
        val deadline = System.currentTimeMillis() + ChatBenchmark.TIMEOUT
        while (System.currentTimeMillis() < deadline) {
            val top = device.findObject(By.res(COMPOSER))?.visibleBounds?.top
            if (top != null && done(top)) return
            Thread.sleep(POLL_MS)
        }
        error("Timed out waiting for the $what")
    }

    private companion object {
        const val ITERATIONS = 5
        const val CYCLES = 3
        const val COMPOSER = "chat_message_input"
        const val EDIT_TEXT = "android.widget.EditText"

        // `input text` reads %s as a space.
        const val TYPED = "frame%stiming%scheck%sone%stwo%sthree"
        const val MIN_KEYBOARD_PX = 300
        const val CLOSED_SLOP_PX = 8
        const val POLL_MS = 50L
    }
}
