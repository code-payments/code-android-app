package com.flipcash.app.e2e

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText as hasTextMatcher
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.flipcash.app.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test

/**
 * The `chat-send-retry` scenario against the real app: a throwaway login, the real onboarding
 * screens, the Money tab at `$25.00`, then a group chat where the first send fails and the retry
 * delivers. The scripted server answers every RPC; see [ScriptedMode].
 *
 * The launch intent carries only [ScriptedLogin.TRIGGER]. Android logs launch intents, so the
 * login key is generated inside the app process and never leaves it; [tearDown] counts the key
 * in logcat and fails on any hit.
 *
 * Every wait goes through `compose.waitUntil`, which advances the Compose test clock. The app's
 * composition-scoped `delay`s run on that clock, so a `Thread.sleep` poll never lets them end.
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

    private var activity: Activity? = null

    /** Set once the tab bar is up: no screen after it shows a secret, so a failure may capture it. */
    private var pastOnboarding = false

    /** Every distinct state the walk saw, in order; `unknown` is a screen with no probe. */
    private val screensSeen = mutableListOf<String>()

    @After
    fun tearDown() {
        val known = screensSeen.filter { it != "unknown" }
        Log.i(TAG, "onboarding screens seen: ${known.size} $known (all states: $screensSeen)")
        activity?.let { InstrumentationRegistry.getInstrumentation().runOnMainSync(it::finish) }
        ScriptedMode.exportLog()

        val logcat = logcat()
        val keyHits = ScriptedLogin.keyOccurrences(logcat)
        Log.i(
            TAG,
            "logcat check: bytes=${logcat.length} keyHits=$keyHits " +
                "loginPathHits=${LOGIN_PATH_KEY.findAll(logcat).count()} " +
                "loginFragmentHits=${LOGIN_FRAGMENT_KEY.findAll(logcat).count()} " +
                "seedHits=${UNREDACTED_SEED.findAll(logcat).count()}",
        )
        assertEquals("the login key reached logcat", 0, keyHits ?: 0)
    }

    @Test
    fun chatSendRetry() {
        // Not ActivityScenario: it tracks the activity by its launch intent, and the trigger is
        // swapped for the login link before `onCreate`, so it would never see the activity start.
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        activity = instrumentation.startActivitySync(loginIntent(instrumentation.targetContext))
        assertNotNull("the scripted login trigger did not fire", ScriptedLogin.keyOccurrences(""))

        walkOnboarding()
        pastOnboarding = true

        // Money shows the static, polled balance.
        click(tag = "nav_wallet", what = "Money tab")
        // The header draws the figure one character per text node, so join them before comparing.
        await("Money balance") { hasTag("money_balance") }
        if (!waitFor(STEP_TIMEOUT_MS) { balanceShown() == BALANCE }) {
            saveScreenshot("step-failed.png")
            throw AssertionError("Money balance shows '${balanceShown()}', expected $BALANCE")
        }

        // The group chat: the peer's message, then a failed send and its retry.
        click(tag = "nav_chats", what = "Groups tab")
        await("Scripted Group row") { hasText("Scripted Group") }
        clickText("Scripted Group", "Scripted Group row")
        await("peer message") { hasText("Welcome") }

        // The tag sits on the composer's container; the editable field is a node inside it.
        compose.onNode(
            hasSetTextAction() and hasAnyAncestor(hasTestTag("chat_message_input")),
            useUnmergedTree = true,
        ).performTextInput(MESSAGE_TEXT)
        click(tag = "chat_send_icon", what = "send")
        await("failed receipt") { hasText(FAILED_RECEIPT) }
        // One outgoing bubble, marked failed, and nothing yet marked delivered.
        assertOutgoing(bubbles = 1, failedReceipts = 1, deliveredReceipts = 0, stage = "after the failed send")

        // The receipt opens the "Message Not Sent" sheet; its Retry button resends.
        clickText(FAILED_RECEIPT, "failed receipt")
        await("sheet Retry") { hasText("Retry") }
        // Exactly the one failed send so far: the app did not resend on its own. The gate is
        // closed until now, so a second send before this tap would already have failed the run.
        val sends = ScriptedMode.loggedCalls(SEND_MESSAGE)
        if (sends != 1) {
            saveScreenshot("step-failed.png")
            throw AssertionError("before the retry tap the log holds $sends SendMessage calls, expected 1")
        }
        tapRetry()
        await("delivered receipt") { hasText(DELIVERED_RECEIPT) }
        await("failed receipt to clear") { !hasText(FAILED_RECEIPT) }
        // The same bubble, now delivered: the retry did not add a second one.
        assertOutgoing(bubbles = 1, failedReceipts = 0, deliveredReceipts = 1, stage = "after the retry")
    }

    /** The outgoing bubble and its receipts, counted outside the composer, which may still hold text. */
    private fun assertOutgoing(bubbles: Int, failedReceipts: Int, deliveredReceipts: Int, stage: String) {
        val actual = Triple(
            count(hasTextMatcher(MESSAGE_TEXT) and !hasAnyAncestor(hasTestTag("chat_message_input")) and !hasSetTextAction()),
            count(hasTextMatcher(FAILED_RECEIPT)),
            count(hasTextMatcher(DELIVERED_RECEIPT)),
        )
        if (actual == Triple(bubbles, failedReceipts, deliveredReceipts)) return
        saveScreenshot("step-failed.png")
        throw AssertionError(
            "$stage: expected $bubbles bubble, $failedReceipts failed and $deliveredReceipts delivered receipts, " +
                "saw ${actual.first}, ${actual.second} and ${actual.third}",
        )
    }

    private fun count(matcher: SemanticsMatcher): Int =
        compose.onAllNodes(matcher).fetchSemanticsNodes(atLeastOneRootRequired = false).size

    /**
     * Walks whichever onboarding screen is up until the tab bar shows, and records each distinct
     * state it sees in order. Each screen is acted on once; one that never moves on fails the
     * walk by name.
     */
    private fun walkOnboarding() {
        val clockStart = compose.mainClock.currentTime
        val wallStart = System.currentTimeMillis()
        val deadline = wallStart + ONBOARDING_TIMEOUT_MS
        var screen = ""
        try {
            while (true) {
                val previous = screen
                val left = deadline - System.currentTimeMillis()
                if (left <= 0 || !waitFor(left) { currentScreen() != previous }) break
                screen = currentScreen()
                if (screen == "main") return
                screensSeen += screen
                when (screen) {
                    "access-key" -> skipAccessKey()
                    "display-name" -> enterName()
                }
            }
        } finally {
            Log.i(
                TAG,
                "onboarding walk: composeClockMs=${compose.mainClock.currentTime - clockStart} " +
                    "wallMs=${System.currentTimeMillis() - wallStart} last=$screen",
            )
        }
        // Failure evidence, and only from screens that show no secret.
        if (screen == "login" || screen == "display-name") saveScreenshot("onboarding-stuck.png")
        throw AssertionError("onboarding stuck on '$screen'; states seen: $screensSeen")
    }

    private fun currentScreen(): String = when {
        hasTag("nav_wallet") -> "main"
        hasText(SKIP_ACCESS_KEY) -> "access-key"
        hasText(NAME_TITLE) -> "display-name"
        hasTag("login_screen") -> "login"
        else -> "unknown"
    }

    private fun saveScreenshot(name: String) {
        val dir = ScriptedMode.exportDir ?: return
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        java.io.File(dir, name).outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun enterName() {
        compose.onNode(hasSetTextAction()).performTextInput("Scripted Tester")
        clickText("Next", "name Next")
        await("name step to leave") { !hasText(NAME_TITLE) }
    }

    private fun skipAccessKey() {
        // The skip button, then the same text again as the confirmation alert's action.
        clickLastTextQuietly(SKIP_ACCESS_KEY, "skip access key")
        await("confirm alert") { hasText(ALERT_TITLE) }
        clickLastTextQuietly(SKIP_ACCESS_KEY, "confirm skip")
        await("access-key screen to leave") { !hasText(SKIP_ACCESS_KEY) }
    }

    private fun hasText(text: String): Boolean =
        compose.onAllNodesWithText(text, substring = false)
            .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    /** Unmerged, because a tag on an icon inside a clickable is merged away (`chat_send_icon`). */
    private fun hasTag(tag: String): Boolean =
        compose.onAllNodesWithTag(tag, useUnmergedTree = true)
            .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    /** True once [probe] holds, false on timeout. `waitUntil` advances the Compose clock. */
    private fun waitFor(timeoutMs: Long, probe: () -> Boolean): Boolean =
        try {
            compose.waitUntil(timeoutMs) { probe() }
            true
        } catch (_: ComposeTimeoutException) {
            false
        }

    private fun await(what: String, timeoutMs: Long = STEP_TIMEOUT_MS, probe: () -> Boolean) {
        if (waitFor(timeoutMs, probe)) return
        if (pastOnboarding) saveScreenshot("step-failed.png")
        throw AssertionError("timed out waiting for $what")
    }

    private fun balanceShown(): String = textsUnder("money_balance").joinToString("")

    /** Every text at or under the nodes tagged [tag], in tree order. */
    private fun textsUnder(tag: String): List<String> {
        fun texts(node: SemanticsNode): List<String> =
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                node.children.flatMap(::texts)
        return compose.onAllNodesWithTag(tag, useUnmergedTree = true)
            .fetchSemanticsNodes(atLeastOneRootRequired = false)
            .flatMap(::texts)
    }

    private fun click(tag: String, what: String) {
        await(what) { hasTag(tag) }
        compose.onNode(hasTestTag(tag), useUnmergedTree = true).performClick()
    }

    private fun clickText(text: String, what: String) {
        await(what) { hasText(text) }
        compose.onAllNodesWithText(text)[0].performClick()
    }

    /**
     * Invokes the Retry button's own click action on the UI thread. The node and its action are
     * resolved while the responder's gate is still closed; the gate opens inside the UI runnable,
     * at the click, and the test fails if the action is missing, returns false or throws.
     */
    private fun tapRetry() {
        await("sheet Retry") { hasText("Retry") }
        val click = compose.onAllNodesWithText("Retry")[0].fetchSemanticsNode()
            .config.getOrNull(SemanticsActions.OnClick)?.action
        if (click == null) {
            saveScreenshot("step-failed.png")
            throw AssertionError("sheet Retry has no click action")
        }
        ScriptedMode.retryTap(
            dispatch = { run -> InstrumentationRegistry.getInstrumentation().runOnMainSync { run() } },
            click = click,
        )
    }

    /** For the access-key screen: a failed Compose click prints the semantics tree, so drop it. */
    private fun clickLastTextQuietly(text: String, what: String) {
        await(what) { hasText(text) }
        val failure = runCatching {
            val nodes = compose.onAllNodesWithText(text)
            nodes[nodes.fetchSemanticsNodes().size - 1].performClick()
        }.exceptionOrNull() ?: return
        throw AssertionError("could not click $what (${failure.javaClass.simpleName})")
    }

    /** The trigger and the two extras the debug cross-check needs. No key: see the class doc. */
    private fun loginIntent(context: Context): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(ScriptedLogin.TRIGGER)).apply {
            setClass(context, MainActivity::class.java)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra("ui_testing", true)
            putExtra("e2e_scenario", "chat-send-retry")
        }

    /** The device log, held in memory only to be counted. */
    private fun logcat(): String {
        val fd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("logcat -d")
        return ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText() }
    }

    private companion object {
        const val TAG = "ScriptedChatSmokeTest"
        const val SKIP_ACCESS_KEY = "Wrote the 12 Words Down Instead?"
        const val ALERT_TITLE = "Are You Sure?"
        const val NAME_TITLE = "What's your name?"
        const val BALANCE = "\$25.00"
        const val MESSAGE_TEXT = "Scripted hello"
        const val FAILED_RECEIPT = "Not Delivered. Tap to retry"
        const val DELIVERED_RECEIPT = "Delivered"
        const val SEND_MESSAGE = "flipcash.messaging.v1.Messaging/SendMessage"
        const val STEP_TIMEOUT_MS = 30_000L
        const val ONBOARDING_TIMEOUT_MS = 90_000L

        val LOGIN_PATH_KEY = Regex("login/e=")
        val LOGIN_FRAGMENT_KEY = Regex("login#/?e=")
        val UNREDACTED_SEED = Regex("seed=(?!<redacted>|null)")
    }
}
