package com.flipcash.app.e2e

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.flipcash.app.MainActivity
import java.math.BigInteger
import java.security.SecureRandom
import org.junit.After
import org.junit.Rule
import org.junit.Test

/**
 * The `chat-send-retry` scenario against the real app: a throwaway login deep link, the real
 * onboarding screens, the Money tab at `$25`, then a group chat where the first send fails and
 * the retry delivers. The scripted server answers every RPC; see [ScriptedMode].
 *
 * Nothing here logs or asserts on the login key or the access-key screen: screens that show
 * secrets are only probed with `fetchSemanticsNodes().isNotEmpty()`, because a failed Compose
 * assertion prints the semantics tree.
 */
@OptIn(ExperimentalTestApi::class)
class ScriptedChatSmokeTest {

    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.POST_NOTIFICATIONS,
        Manifest.permission.READ_CONTACTS,
    )

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    private var scenario: ActivityScenario<MainActivity>? = null
    private val screensSeen = mutableListOf<String>()

    @After
    fun tearDown() {
        Log.i(TAG, "onboarding screens seen: ${screensSeen.size} ${screensSeen}")
        scenario?.close()
        ScriptedMode.exportLog()
    }

    @Test
    fun chatSendRetry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        scenario = ActivityScenario.launch(loginIntent(context))

        walkOnboarding()

        // Money shows the static, polled balance.
        click(tag = "nav_wallet", what = "Money tab")
        await("Money balance \$25") { hasText("\$25") }

        // The group chat: the peer's message, then a failed send and its retry.
        click(tag = "nav_chats", what = "Groups tab")
        await("Scripted Group row") { hasText("Scripted Group") }
        clickText("Scripted Group", "Scripted Group row")
        await("peer message") { hasText("Welcome") }

        compose.onNodeWithTag("chat_message_input").performTextInput("Scripted hello")
        click(tag = "chat_send_icon", what = "send")
        await("failed receipt") { hasText("Not Delivered. Tap to retry") }

        clickText("Not Delivered. Tap to retry", "retry")
        await("delivered receipt") { hasText("Delivered") }
    }

    /**
     * Walks whichever onboarding screen is up until the tab bar shows, and records each distinct
     * screen it sees in order. A screen it has no probe for is recorded as `unknown` and, if it
     * never moves on, fails the walk by that name.
     */
    private fun walkOnboarding() {
        val deadline = System.currentTimeMillis() + ONBOARDING_TIMEOUT_MS
        var lastScreen = ""
        while (System.currentTimeMillis() < deadline) {
            val screen = when {
                hasTag("nav_wallet") -> "main"
                hasText(SKIP_ACCESS_KEY) -> "access-key"
                hasText(NAME_TITLE) -> "display-name"
                hasTag("login_screen") -> "login"
                else -> "unknown"
            }
            if (screen != lastScreen) {
                lastScreen = screen
                if (screen != "main") screensSeen += screen
            }
            when (screen) {
                "main" -> return
                "access-key" -> skipAccessKey()
                "display-name" -> enterName()
                else -> Thread.sleep(POLL_MS)
            }
        }
        saveScreenshot("onboarding-stuck.png")
        throw AssertionError("onboarding did not reach the tab bar; screens seen: $screensSeen")
    }

    /** Failure evidence only: the throwaway account never reaches a screen that shows its key. */
    private fun saveScreenshot(name: String) {
        val dir = ScriptedMode.exportDir ?: return
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        java.io.File(dir, name).outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun enterName() {
        compose.onNode(hasSetTextAction()).performTextInput("Scripted Tester")
        clickText("Next", "name Next")
        // Let the name step leave before the loop probes again.
        val deadline = System.currentTimeMillis() + 15_000
        while (hasText(NAME_TITLE) && System.currentTimeMillis() < deadline) Thread.sleep(POLL_MS)
    }

    private fun skipAccessKey() {
        // The skip button, then the same text again as the confirmation alert's action.
        clickLastText(SKIP_ACCESS_KEY, "skip access key")
        await("confirm alert") { hasText(ALERT_TITLE) }
        clickLastText(SKIP_ACCESS_KEY, "confirm skip")
        // Let the access-key screen leave before the loop probes again.
        val deadline = System.currentTimeMillis() + 10_000
        while (hasText(ALERT_TITLE) && System.currentTimeMillis() < deadline) Thread.sleep(POLL_MS)
    }

    private fun hasText(text: String): Boolean =
        compose.onAllNodesWithText(text, substring = false).fetchSemanticsNodes().isNotEmpty()

    private fun hasTag(tag: String): Boolean =
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun await(what: String, timeoutMs: Long = STEP_TIMEOUT_MS, probe: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (probe()) return
            Thread.sleep(POLL_MS)
        }
        throw AssertionError("timed out waiting for $what")
    }

    private fun click(tag: String, what: String) {
        await(what) { hasTag(tag) }
        compose.onNode(hasTestTag(tag)).performClick()
    }

    private fun clickText(text: String, what: String) {
        await(what) { hasText(text) }
        compose.onAllNodesWithText(text)[0].performClick()
    }

    private fun clickLastText(text: String, what: String) {
        await(what) { hasText(text) }
        val nodes = compose.onAllNodesWithText(text)
        nodes[nodes.fetchSemanticsNodes().size - 1].performClick()
    }

    /** A VIEW deep link carrying a throwaway key, plus the two extras the debug cross-check needs. */
    private fun loginIntent(context: Context): Intent {
        val entropy = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return Intent(Intent.ACTION_VIEW, Uri.parse("$LOGIN_URL/e=${base58(entropy)}")).apply {
            setClass(context, MainActivity::class.java)
            putExtra("ui_testing", true)
            putExtra("e2e_scenario", "chat-send-retry")
        }
    }

    private fun base58(bytes: ByteArray): String {
        var n = BigInteger(1, bytes)
        val base = BigInteger.valueOf(58)
        val out = StringBuilder()
        while (n.signum() > 0) {
            val (q, r) = n.divideAndRemainder(base)
            out.append(ALPHABET[r.toInt()])
            n = q
        }
        for (b in bytes) {
            if (b.toInt() != 0) break
            out.append(ALPHABET[0])
        }
        return out.reverse().toString()
    }

    private companion object {
        const val TAG = "ScriptedChatSmokeTest"
        const val LOGIN_URL = "https://app.flipcash.com/login"
        const val ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
        const val SKIP_ACCESS_KEY = "Wrote the 12 Words Down Instead?"
        const val ALERT_TITLE = "Are You Sure?"
        const val NAME_TITLE = "What's your name?"
        const val POLL_MS = 250L
        const val STEP_TIMEOUT_MS = 30_000L
        const val ONBOARDING_TIMEOUT_MS = 90_000L
    }
}
