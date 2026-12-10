package com.getcode.ui.components.tray

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import com.getcode.navigation.scenes.InWindowSheetState
import com.getcode.navigation.scenes.InWindowTraySheet
import com.getcode.navigation.scenes.rememberInWindowSheetState
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A queued tray in an in-window sheet: the tray on screen slides off as a dismiss does, and only
 * then does the next one slide up as an open does. The two are never on screen together.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrayQueueSheetTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var dismissals = 0
    private lateinit var flow: TrayFlow<String>

    private fun showQueue(send: suspend () -> Unit = {}) {
        composeRule.setContent {
            DesignSystem {
                val state: InWindowSheetState = rememberInWindowSheetState()
                InWindowTraySheet(state = state, onDismissRequest = { dismissals += 1 }) {
                    val flow = rememberTrayFlow(root = "bob", upcoming = listOf("carol"))
                    this@TrayQueueSheetTest.flow = flow
                    TrayStack(
                        flow = flow,
                        onClose = { state.dismiss() },
                        actions = {
                            listOf(
                                TrayAction.swipe(
                                    title = "Swipe to Invite",
                                    testTag = SwipeTag,
                                    action = send,
                                    completion = { flow.finish { state.dismiss() } },
                                ),
                            )
                        },
                    ) { name ->
                        TrayPage(title = "Invite @$name")
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `a sent invite slides its tray off before the next one slides up`() {
        showQueue()
        val rootHeight = composeRule.onRoot().fetchSemanticsNode().size.height.toFloat()
        val restingTop = topOf("Invite @bob")!!

        composeRule.mainClock.autoAdvance = false
        dragSwipeToEnd()

        var lowestBobTop = restingTop
        var carolFirstSeenAfterBobHidden: Boolean? = null
        repeat(MaxFrames) { frame ->
            composeRule.mainClock.advanceTimeByFrame()
            val bob = topOf("Invite @bob")
            val carol = topOf("Invite @carol")
            if (bob != null && carol != null) fail("Both trays on screen at frame $frame")
            if (bob != null) lowestBobTop = maxOf(lowestBobTop, bob)
            if (carol != null && carolFirstSeenAfterBobHidden == null) {
                carolFirstSeenAfterBobHidden = lowestBobTop >= rootHeight - 1f
            }
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertEquals(true, carolFirstSeenAfterBobHidden, "carol appeared before bob's sheet was hidden")
        val carolTop = topOf("Invite @carol")
        assertTrue(carolTop != null && carolTop < rootHeight, "carol's tray never presented")
        assertEquals(restingTop, carolTop, 1f, "carol's tray should rest where bob's did")
        assertEquals(0, dismissals)
    }

    @Test
    fun `the last tray's X requests one dismissal after a queued tray took its place`() {
        showQueue()

        composeRule.onNodeWithContentDescription("Close").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Invite @carol").fetchSemanticsNode()
        assertEquals(0, dismissals)

        composeRule.onNodeWithContentDescription("Close").performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissals)
    }

    @Test
    fun `a queue advance mid-send waits for the send before taking the tray down`() {
        val send = CompletableDeferred<Unit>()
        showQueue(send = { send.await() })
        val restingTop = topOf("Invite @bob")!!

        dragSwipeToEnd()
        composeRule.waitForIdle()
        // dave isn't queued, so only the replace can bring him up.
        composeRule.runOnIdle { flow.replace("dave") }
        composeRule.mainClock.advanceTimeBy(3_000)
        composeRule.waitForIdle()

        assertEquals(restingTop, topOf("Invite @bob"), "bob's tray moved while its send was in flight")
        assertEquals(null, topOf("Invite @dave"), "dave presented while bob's send was in flight")

        send.complete(Unit)
        composeRule.waitForIdle()

        assertEquals(null, topOf("Invite @bob"))
        assertEquals(restingTop, topOf("Invite @dave")!!, 1f, "dave's tray should present once bob's send settled")
        assertEquals(0, dismissals)
    }

    @Test
    fun `a queue advance in the same frame the send starts still waits for it`() {
        val send = CompletableDeferred<Unit>()
        var sendStarted = false
        showQueue(send = { sendStarted = true; send.await() })
        val restingTop = topOf("Invite @bob")!!

        composeRule.mainClock.autoAdvance = false
        dragSwipeToEnd()
        var frames = 0
        while (!sendStarted && frames++ < MaxFrames) {
            composeRule.mainClock.advanceTimeByFrame()
        }
        assertTrue(sendStarted, "the swipe never sent")
        // No idle wait: the advance lands before the frame that recomposes the swipe as loading.
        composeRule.runOnUiThread { flow.replace("dave") }
        composeRule.mainClock.advanceTimeBy(3_000)

        assertEquals(restingTop, topOf("Invite @bob"), "bob's tray moved while its send was in flight")
        assertEquals(null, topOf("Invite @dave"), "dave presented while bob's send was in flight")

        composeRule.mainClock.autoAdvance = true
        send.complete(Unit)
        composeRule.waitForIdle()
        assertEquals(restingTop, topOf("Invite @dave")!!, 1f, "dave's tray should present once bob's send settled")
        assertEquals(0, dismissals)
    }

    @Test
    fun `a queue advance as the send's action starts still waits for it`() {
        val gate = CompletableDeferred<Unit>()
        // The earliest an advance can land: from inside the action, before anything recomposes.
        showQueue(send = { flow.replace("dave"); gate.await() })
        val restingTop = topOf("Invite @bob")!!

        dragSwipeToEnd()
        composeRule.mainClock.advanceTimeBy(3_000)
        composeRule.waitForIdle()
        assertEquals(restingTop, topOf("Invite @bob"), "bob's tray moved while its send was in flight")
        assertEquals(null, topOf("Invite @dave"), "dave presented while bob's send was in flight")

        gate.complete(Unit)
        composeRule.waitForIdle()
        assertEquals(restingTop, topOf("Invite @dave")!!, 1f, "dave's tray should present once bob's send settled")
        assertEquals(0, dismissals)
    }

    @Test
    fun `an advance landing just after the swap presents the newest tray without a dismissal`() {
        showQueue()
        val restingTop = topOf("Invite @bob")!!

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithContentDescription("Close").performClick()
        var frames = 0
        while (topOf("Invite @carol") == null && frames++ < MaxFrames) {
            composeRule.mainClock.advanceTimeByFrame()
        }
        assertTrue(frames < MaxFrames, "carol was never swapped in")
        // carol has just been swapped in at hidden; the next advance lands before her sheet rises.
        composeRule.runOnUiThread { flow.replace("dave") }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertEquals(0, dismissals)
        assertEquals(restingTop, topOf("Invite @dave")!!, 1f, "dave's tray should rest where bob's did")
    }

    @Test
    fun `TalkBack can't press the X or the swipe while a queued tray cycles`() {
        var sends = 0
        showQueue(send = { sends += 1 })
        val restingTop = topOf("Invite @bob")!!

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithContentDescription("Close").performClick()
        var frames = 0
        while (topOf("Invite @bob")!! <= restingTop && frames++ < MaxFrames) {
            composeRule.mainClock.advanceTimeByFrame()
        }
        assertTrue(frames < MaxFrames, "bob's tray never started down")
        // bob's tray is on its way down.
        composeRule.onNodeWithContentDescription("Close").assertIsNotEnabled()
        composeRule.onNodeWithTag(SwipeTag).performSemanticsAction(SemanticsActions.OnClick)

        frames = 0
        while (topOf("Invite @carol") == null && frames++ < MaxFrames) {
            composeRule.mainClock.advanceTimeByFrame()
        }
        assertTrue(frames < MaxFrames, "carol was never swapped in")
        // carol has been swapped in; her sheet is still on its way up.
        composeRule.onNodeWithContentDescription("Close").assertIsNotEnabled()
        composeRule.onNodeWithTag(SwipeTag).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertEquals(0, sends, "a swipe pressed mid-cycle sent")
        composeRule.onNodeWithContentDescription("Close").assertIsEnabled()
    }

    private fun topOf(text: String): Float? =
        composeRule.onAllNodesWithText(text).fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.top

    private fun dragSwipeToEnd() {
        composeRule.onNodeWithTag(SwipeTag).performTouchInput {
            val y = centerY
            val startX = left + width * 0.1f
            val endX = right - width * 0.05f
            down(Offset(startX, y))
            val steps = 10
            for (i in 1..steps) {
                advanceEventTime(16L)
                moveTo(Offset(startX + (endX - startX) * (i / steps.toFloat()), y))
            }
            up()
        }
    }

    private companion object {
        const val SwipeTag = "tray_swipe"

        /** Five seconds: the send's check hold, the slide off and the slide up, with room to spare. */
        const val MaxFrames = 5_000 / 16
    }
}
