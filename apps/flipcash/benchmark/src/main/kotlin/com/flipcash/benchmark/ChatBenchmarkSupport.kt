package com.flipcash.benchmark

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.Until
import org.junit.Assume.assumeTrue

/**
 * Navigation shared by the chat frame-timing benchmarks.
 *
 * The chat comes from the signed-in account, named by its title in the `CHAT_TITLE`
 * instrumentation argument (spaces as underscores, like `SEED_PHRASE`):
 * ```
 * -e CHAT_TITLE XCTest_Bed
 * ```
 * Pick a chat with a few hundred messages, photos and reactions. Frame times depend on what
 * the rows hold, so compare runs only on the same chat.
 */
internal object ChatBenchmark {
    const val PACKAGE_NAME = "com.flipcash.app.android"
    const val TIMEOUT = 5_000L
    const val OPEN_TIMEOUT = 15_000L
    const val MESSAGE_LIST = "chat_message_list"

    /** Skips the test, rather than failing it, when no chat is named, so a whole-module run still passes. */
    val chatTitle: String
        get() {
            val title = InstrumentationRegistry.getArguments().getString("CHAT_TITLE")
                ?.replace('_', ' ')
                ?.takeIf { it.isNotBlank() }
            assumeTrue("Pass the chat to open as the CHAT_TITLE instrumentation argument", title != null)
            return title!!
        }
}

/**
 * Brings the app up on the Groups tab and opens [title] fresh, so every iteration starts at the
 * newest message with the list laid out the same way. A chat left open by the last iteration is
 * closed first: reopening it is what resets the scroll position.
 */
internal fun MacrobenchmarkScope.openChat(title: String) {
    startActivityAndWait()
    for (attempt in 0 until MAX_BACKS) {
        if (device.hasObject(By.res("chats_screen")) || !device.hasObject(By.res(ChatBenchmark.MESSAGE_LIST))) break
        device.pressBack()
        device.waitForIdle()
    }
    if (!device.hasObject(By.res("chats_screen"))) {
        device.wait(Until.findObject(By.res("nav_chats")), ChatBenchmark.TIMEOUT)?.click()
        checkNotNull(device.wait(Until.findObject(By.res("chats_screen")), ChatBenchmark.OPEN_TIMEOUT)) {
            "Groups tab not shown; the device must be signed in"
        }
    }

    val row = By.res("send_contact_row").hasDescendant(By.text(title))
    for (attempt in 0 until MAX_ROW_FLINGS) {
        if (device.hasObject(row)) break
        device.findObject(By.res("chat_list"))?.scrollSafely(Direction.DOWN)
    }
    checkNotNull(device.findObject(row)) { "No chat titled \"$title\" in the Groups list" }.click()
    checkNotNull(device.wait(Until.findObject(By.res(ChatBenchmark.MESSAGE_LIST)), ChatBenchmark.OPEN_TIMEOUT)) {
        "Chat \"$title\" did not open"
    }
    device.waitForIdle()
}

/** Flings the open chat's message list once, re-finding it because a recomposition makes a held one stale. */
internal fun MacrobenchmarkScope.flingMessages(direction: Direction) {
    val list = device.findObject(By.res(ChatBenchmark.MESSAGE_LIST)) ?: return
    try {
        list.setGestureMargin(device.displayWidth / 5)
        list.fling(direction)
    } catch (_: StaleObjectException) {
        // Recomposed mid-fling; the next call re-finds it.
    }
    device.waitForIdle()
}

private fun androidx.test.uiautomator.UiObject2.scrollSafely(direction: Direction) {
    try {
        scroll(direction, 0.8f)
    } catch (_: StaleObjectException) {
        // The list recomposed; the caller re-finds it.
    }
}

private const val MAX_ROW_FLINGS = 8
private const val MAX_BACKS = 3
