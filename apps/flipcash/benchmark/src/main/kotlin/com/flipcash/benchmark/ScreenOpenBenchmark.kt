package com.flipcash.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.Until
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Tap-to-screen times for the screens people open most, each timed by [ScreenOpenMetric].
 *
 * Every iteration starts from a fresh process: setup kills the app, relaunches it, and walks to
 * the screen one tap short of the target, so each number is a first open after launch rather than
 * a reopen with the screen's state already cached. The measured block taps once and waits for the
 * content. Every journey only reads: nothing is sent, paid, or changed.
 *
 * Needs a signed-in device and the chat to open, by title, as instrumentation arguments (spaces as
 * underscores): `-e CHAT_TITLE XCTest_Bed` for a group, `-e DM_TITLE <name>` for a one-to-one chat.
 */
@OptIn(ExperimentalMetricApi::class)
@RunWith(AndroidJUnit4::class)
@LargeTest
class ScreenOpenBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    /**
     * Back to Groups from Money. A cold launch already opens on Groups, so this is a return to a tab
     * built once; the first open is `StartupBenchmark`'s `launchToChatListMs`.
     */
    @Test
    fun chatsTabReturn() = measure(
        ScreenOpenMetric("chatsReturn", root = "chats_screen", content = "chat_list_row"),
        setup = { openTab("nav_wallet", "wallet_content") },
    ) {
        device.findObject(By.res("nav_chats")).click()
        device.wait(Until.hasObject(By.res("send_contact_row")), OPEN_TIMEOUT)
    }

    @Test
    fun wallet() = measure(
        ScreenOpenMetric("wallet", root = "wallet_screen", content = "wallet_content"),
        setup = { openTab("nav_chats", "chats_screen") },
    ) {
        device.findObject(By.res("nav_wallet")).click()
        device.wait(Until.hasObject(By.res("wallet_content")), OPEN_TIMEOUT)
    }

    @Test
    fun openChat() = measure(
        ScreenOpenMetric("chat", root = "chat_screen", content = "message_row"),
        setup = { findChatRow(ChatBenchmark.chatTitle) },
    ) {
        device.findObject(chatRow(ChatBenchmark.chatTitle)).click()
        device.wait(Until.hasObject(By.res(ChatBenchmark.MESSAGE_LIST).hasChild(By.depth(1))), OPEN_TIMEOUT)
        device.waitForIdle()
    }

    @Test
    fun groupProfile() = measure(
        ScreenOpenMetric("groupProfile", root = "group_profile_screen", content = "group_profile_content"),
        setup = { enterChat(ChatBenchmark.chatTitle) },
    ) {
        device.findObject(By.res("chat_title")).click()
        device.wait(Until.hasObject(By.res("group_profile_screen")), OPEN_TIMEOUT)
        device.waitForIdle()
    }

    @Test
    fun userProfile() {
        val title = dmTitle
        measure(
            ScreenOpenMetric("userProfile", root = "profile_screen", content = "profile_content"),
            setup = { enterChat(title) },
        ) {
            device.findObject(By.res("chat_title")).click()
            device.wait(Until.hasObject(By.res("profile_screen")), OPEN_TIMEOUT)
            device.waitForIdle()
        }
    }

    @Test
    fun activity() = measure(
        ScreenOpenMetric("activity", root = "activity_history_screen", content = "activity_row"),
        setup = {
            openTab("nav_wallet", "wallet_content")
            scrollTo("wallet_content", historyEntry())
        },
    ) {
        device.findObject(historyEntry()).click()
        device.wait(Until.hasObject(By.res("activity_history_list").hasChild(By.depth(1))), OPEN_TIMEOUT)
        device.waitForIdle()
    }

    /** Opens the amount screen for sending a currency. It never goes past it: Next is not pressed. */
    @Test
    fun send() = measure(
        ScreenOpenMetric("send", root = "currency_send_screen", content = "amount_entry_content"),
        setup = {
            openTab("nav_wallet", "wallet_content")
            checkNotNull(device.wait(Until.findObject(By.textContains(CURRENCIES_ROW)), OPEN_TIMEOUT)) {
                "No currencies row in the wallet"
            }.click()
            checkNotNull(device.wait(Until.findObject(By.text(SEND_CURRENCY)), OPEN_TIMEOUT)) {
                "No $SEND_CURRENCY row in the currency list"
            }.click()
            checkNotNull(device.wait(Until.findObject(By.text("Send")), OPEN_TIMEOUT)) {
                "No Send button on the $SEND_CURRENCY screen"
            }
            device.waitForIdle()
        },
    ) {
        device.findObject(By.text("Send")).click()
        device.wait(Until.hasObject(By.res("currency_send_screen")), OPEN_TIMEOUT)
        device.waitForIdle()
    }

    private fun measure(
        metric: ScreenOpenMetric,
        setup: MacrobenchmarkScope.() -> Unit,
        open: MacrobenchmarkScope.() -> Unit,
    ) = rule.measureRepeated(
        packageName = PACKAGE_NAME,
        metrics = listOf(metric),
        compilationMode = compilationMode,
        iterations = ITERATIONS,
        setupBlock = {
            killProcess()
            startActivityAndWait()
            setup()
            device.waitForIdle()
        },
        measureBlock = open,
    )

    /**
     * The shipped baseline profile by default. `-e COMPILATION full` compiles the whole app ahead
     * of time instead, which bounds how much any profile change could save on a screen.
     */
    private val compilationMode: CompilationMode
        get() = when (InstrumentationRegistry.getArguments().getString("COMPILATION")) {
            null, "", "baselineProfile" -> CompilationMode.Partial(baselineProfileMode = BaselineProfileMode.Require)
            "full" -> CompilationMode.Full()
            else -> error("COMPILATION must be baselineProfile or full")
        }

    /** Skips the test, like [ChatBenchmark.chatTitle], when no one-to-one chat is named. */
    private val dmTitle: String
        get() {
            val title = InstrumentationRegistry.getArguments().getString("DM_TITLE")
                ?.replace('_', ' ')
                ?.takeIf { it.isNotBlank() }
            assumeTrue("Pass a one-to-one chat as the DM_TITLE instrumentation argument", title != null)
            return title!!
        }

    private fun MacrobenchmarkScope.openTab(tab: String, anchor: String) {
        if (!device.hasObject(By.res(anchor))) {
            checkNotNull(device.wait(Until.findObject(By.res(tab)), OPEN_TIMEOUT)) {
                "No $tab; the device must be signed in"
            }.click()
        }
        checkNotNull(device.wait(Until.findObject(By.res(anchor)), OPEN_TIMEOUT)) { "$anchor not shown" }
    }

    private fun chatRow(title: String): BySelector = By.res("send_contact_row").hasDescendant(By.text(title))

    private fun MacrobenchmarkScope.findChatRow(title: String) {
        openTab("nav_chats", "chats_screen")
        device.wait(Until.hasObject(By.res("send_contact_row")), OPEN_TIMEOUT)
        scrollTo("chat_list", chatRow(title))
        checkNotNull(device.findObject(chatRow(title))) { "No chat titled \"$title\" in the Groups list" }
    }

    private fun MacrobenchmarkScope.enterChat(title: String) {
        findChatRow(title)
        device.findObject(chatRow(title)).click()
        checkNotNull(device.wait(Until.findObject(By.res("chat_title")), OPEN_TIMEOUT)) {
            "Chat \"$title\" did not open"
        }
    }

    /**
     * What opens the full history: Money's See More button, or the classic wallet's tappable header.
     * Money draws the button only when the account has more than the ten rows it lists, so the
     * benchmark account needs at least eleven activity entries.
     */
    private fun MacrobenchmarkScope.historyEntry(): BySelector =
        if (device.hasObject(By.res("money_activity"))) By.res("money_see_more") else By.text(RECENT_ACTIVITY)

    private fun MacrobenchmarkScope.scrollTo(list: String, target: BySelector) {
        repeat(MAX_SCROLLS) {
            if (device.hasObject(target)) return
            try {
                device.findObject(By.res(list))?.scroll(Direction.DOWN, 0.8f)
            } catch (_: StaleObjectException) {
                // Recomposed; the next pass re-finds it.
            }
        }
    }

    private companion object {
        const val PACKAGE_NAME = "com.flipcash.app.android"
        const val ITERATIONS = 5
        const val OPEN_TIMEOUT = 15_000L
        const val MAX_SCROLLS = 8
        const val RECENT_ACTIVITY = "Recent Activity"

        /** The wallet row that lists held currencies ("1 currency", "3 currencies"). */
        const val CURRENCIES_ROW = "currenc"

        /** A currency the signed-in account holds, so its screen offers Send. */
        const val SEND_CURRENCY = "Dollars"
    }
}
