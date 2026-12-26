package com.flipcash.app.withdrawal.v2

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.down
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.up
import androidx.test.core.app.ApplicationProvider
import com.getcode.manager.BottomBarManager
import com.getcode.theme.CodeTheme
import com.getcode.theme.DesignSystem
import com.getcode.util.resources.LocalSystemSettings
import com.getcode.util.resources.SettingsHelper
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Review that slides out on Back or Change amount keeps drawing what it showed (R.10, F2). The outgoing
 * step is inert and hidden from accessibility, so nothing here can read it from the semantics tree: these
 * compare the pixels of the leaving frame with the Review at rest, shifted by how far the incoming step has
 * pushed it. A Review that blanks as `close()` clears its session fails the comparison.
 *
 * Left at mdpi, so a dp is a pixel.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-mdpi")
class WithdrawFlowReviewExitTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val opening = MutableStateFlow<FlowOpening>(FlowOpening.Idle)
    private val submitState = MutableStateFlow(SubmitState())
    private val effects = MutableSharedFlow<SubmitEffect>(extraBufferCapacity = 4)
    private val reviewState = MutableStateFlow(readyReviewState())
    private val submit = mockk<WithdrawSubmitModel>(relaxed = true).also {
        every { it.state } returns submitState
        every { it.effects } returns effects
    }
    private val review = mockk<WithdrawReviewModel>(relaxed = true).also {
        every { it.state } returns reviewState
    }
    private val session = WithdrawSession(review, submit)
    private val flow = mockk<WithdrawFlowViewModel>(relaxed = true).also {
        every { it.blocked } returns MutableStateFlow(false)
        every { it.opening } returns opening
        every { it.open(any(), any()) } answers { opening.value = FlowOpening.Ready(session) }
        every { it.close() } answers { opening.value = FlowOpening.Idle }
        every { it.nameOf(any(), any()) } returns "Token A"
    }
    private val amount = WithdrawAmountResult(6_000_000, "USD", 250_000)

    // One result for every Next, so a Review asked for again is for the address it already had.
    private val picked = WithdrawAddressResult("ADDRESS", amount.amountMicros, mockk(relaxed = true), mockk(relaxed = true))
    private val addressVm by lazy {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WithdrawAddressViewModel(
            resources = mockk(relaxed = true),
            transactions = mockk(relaxed = true),
            clipboardManager = context.getSystemService(ClipboardManager::class.java),
        )
    }
    private var exits = 0
    private var ground: Color = Color.Unspecified

    @Before
    @After
    fun clear() = BottomBarManager.clear()

    private fun settings(scale: Float) = object : SettingsHelper {
        override fun getGlobalIntSettingsValue(key: String): Int? = null
        override fun getGlobalFloatSettingsValue(key: String): Float? = scale
    }

    private fun show(scale: Float = 1f) {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalSystemSettings provides settings(scale)) {
                DesignSystem {
                    ground = CodeTheme.colors.backgroundMain
                    Box(Modifier.fillMaxSize()) {
                        WithdrawFlowScreen(
                            onExit = { exits++ },
                            flow = flow,
                            amountStep = { _, onNext ->
                                Box(Modifier.fillMaxSize().testTag("amount-step").clickable { onNext(amount) }) {
                                    Text("amount-step")
                                }
                            },
                            addressStep = { a, onBack, onChange, onProceed ->
                                Box {
                                    AddressStep(a, onBack, onChange, onProceed, vm = addressVm)
                                    Text("go-review", Modifier.testTag("go-review").clickable { onProceed(picked) })
                                }
                            },
                        )
                    }
                }
            }
        }
        settle()
    }

    private fun settle() {
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()
    }

    private fun atReview() {
        composeTestRule.onNodeWithTag("amount-step").performClick()
        settle()
        composeTestRule.onNodeWithTag("go-review").performClick()
        settle()
        assertEquals(1, count(REVIEW_SURFACE_TAG), "the Review is up and at rest")
    }

    private fun count(tag: String) = composeTestRule.onAllNodesWithTag(tag).fetchSemanticsNodes().size

    /** Where the node starts, unclipped. */
    private fun left(tag: String) = composeTestRule.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.x

    private fun frame(): PixelMap = composeTestRule.onRoot().captureToImage().toPixelMap()

    /** Runs frames until [tag] is composed, then a short way into the motion. */
    private fun midway(tag: String) {
        repeat(60) { if (count(tag) == 0) composeTestRule.mainClock.advanceTimeByFrame() }
        composeTestRule.mainClock.advanceTimeBy(50)
        composeTestRule.waitForIdle()
    }

    private fun backHeld() {
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.runOnUiThread { composeTestRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeTestRule.waitForIdle()
    }

    private fun Color.near(other: Color, tolerance: Float) =
        abs(red - other.red) <= tolerance && abs(green - other.green) <= tolerance && abs(blue - other.blue) <= tolerance

    /**
     * The strip of [now] that the leaving Review still covers ([shift] px in from the start edge) must be the
     * Review [rest] drew, moved right by [shift]. Returns how many content pixels that strip held.
     */
    private fun assertLeavingReviewDrawn(rest: PixelMap, now: PixelMap, shift: Int, what: String): Int {
        assertTrue(shift in 40 until rest.width - 40, "$what: the incoming step is partly in, shift=$shift of ${rest.width}")
        var content = 0
        var kept = 0
        for (x in shift until now.width) for (y in 0 until now.height) {
            val was = rest[x - shift, y]
            if (!was.near(ground, 0.04f)) {
                content++
                if (now[x, y].near(was, 0.06f)) kept++
            }
        }
        assertTrue(content > 300, "$what: the strip holds enough Review content to compare, content=$content")
        assertTrue(kept >= content * 0.95, "$what: the Review sliding out was drawn, kept=$kept of $content")
        return content
    }

    private fun touchRaw(x: Float, y: Float) {
        composeTestRule.onRoot().performTouchInput {
            down(Offset(x, y))
            up()
        }
        repeat(3) { composeTestRule.mainClock.advanceTimeByFrame() }
    }

    /** The centre of the Review's top-left control, its back arrow, read while the Review is at rest. */
    private fun reviewBackArrow(): Offset {
        val node = composeTestRule
            .onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag(REVIEW_SURFACE_TAG)))
            .fetchSemanticsNodes()
            .minWith(compareBy({ it.positionInRoot.y }, { it.positionInRoot.x }))
        return Offset(node.positionInRoot.x + node.size.width / 2f, node.positionInRoot.y + node.size.height / 2f)
    }

    @Test
    fun `Back keeps the real Review on screen while it slides out, inert, with the session already cleared`() {
        show()
        atReview()
        val rest = frame()
        val arrow = reviewBackArrow()
        backHeld()
        midway("go-review")

        // The Address pushed in from the start edge; the Review is going out to the end.
        val shift = left("go-review").toInt() + rest.width
        assertLeavingReviewDrawn(rest, frame(), shift, "Back")

        // Prompt: the session is gone the moment Back is pressed, while the frame is still drawn.
        verify(exactly = 1) { flow.close() }
        assertEquals(FlowOpening.Idle, opening.value)
        // Inert: hidden from accessibility, and a touch on its back arrow does nothing.
        composeTestRule.onAllNodesWithText("Withdrawal amount").assertCountEquals(0)
        touchRaw(arrow.x + shift, arrow.y)
        verify(exactly = 1) { flow.close() }
        // One live copy, not two.
        assertTrue(effects.subscriptionCount.value <= 1, "effects collectors mid-pop=${effects.subscriptionCount.value}")
        assertTrue(reviewState.subscriptionCount.value <= 1, "review state collectors mid-pop=${reviewState.subscriptionCount.value}")

        settle()
        assertEquals(0, count(REVIEW_SURFACE_TAG))
        assertEquals(0, effects.subscriptionCount.value, "the Review's collector goes with its frame")
        assertEquals(0, reviewState.subscriptionCount.value)
        verify(exactly = 1) { flow.open(any(), any()) }
        verify(exactly = 1) { flow.close() }
        assertEquals(0, exits)
    }

    @Test
    fun `a second system Back while the Review is leaving belongs to the Address, not to the frame going out`() {
        show()
        atReview()
        backHeld()
        midway("go-review")
        verify(exactly = 1) { flow.close() }

        // This one steps the Address back to the amount. The Address, composed after the frame going out, takes
        // priority on its own: dropping the leaving Review's `!leaving` Back gates leaves this green, so they
        // are belt and braces, and this test pins who owns Back rather than guarding the gates.
        composeTestRule.runOnUiThread { composeTestRule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()

        assertEquals(1, count("amount-step"), "the Address handled Back and the amount is showing")
        assertEquals(0, count(REVIEW_SURFACE_TAG))
        assertEquals(0, effects.subscriptionCount.value)
        verify(exactly = 1) { flow.close() }
        verify(exactly = 1) { flow.open(any(), any()) }
        assertEquals(0, exits)
    }

    @Test
    fun `Change amount keeps the real Review on screen while it slides out to the amount`() {
        show()
        atReview()
        val rest = frame()
        composeTestRule.mainClock.autoAdvance = false
        // Whatever Change amount is raised by, its step is the same: close the session, show the amount.
        composeTestRule.runOnUiThread { effects.tryEmit(SubmitEffect.ChangeAmount) }
        midway("amount-step")

        val shift = left("amount-step").toInt() + rest.width
        assertLeavingReviewDrawn(rest, frame(), shift, "Change amount")
        verify(exactly = 1) { flow.close() }
        assertEquals(FlowOpening.Idle, opening.value)

        settle()
        assertEquals(1, count("amount-step"))
        assertEquals(0, count(REVIEW_SURFACE_TAG))
        assertEquals(0, effects.subscriptionCount.value)
        verify(exactly = 1) { flow.open(any(), any()) }
        assertEquals(0, exits)
    }

    @Test
    fun `Next again on the same address while the Review is still leaving asks for it once more`() {
        show()
        atReview()
        backHeld()
        midway("go-review")
        verify(exactly = 1) { flow.close() }

        // The leaving Review is the step the same Next brings back: one live copy, reused, with a fresh session.
        composeTestRule.onNodeWithTag("go-review").performSemanticsAction(SemanticsActions.OnClick) { it() }
        settle()

        assertEquals(1, count(REVIEW_SURFACE_TAG), "the Review is back and drawn")
        composeTestRule.onAllNodesWithText("Withdrawal amount").assertCountEquals(1)
        assertEquals(1, effects.subscriptionCount.value, "one collector, not the old frame's plus a new one")
        assertEquals(1, reviewState.subscriptionCount.value)
        verify(exactly = 2) { flow.open(any(), any()) }
        verify(exactly = 1) { flow.close() }
        assertTrue(opening.value is FlowOpening.Ready)
        assertEquals(0, exits)
    }

    @Test
    fun `under the system animation scale at zero the Review leaves in the same steps and leaves nothing behind`() {
        show(scale = 0f)
        atReview()
        backHeld()
        midway("go-review")
        verify(exactly = 1) { flow.close() }
        settle()
        assertEquals(0, count(REVIEW_SURFACE_TAG))
        assertEquals(1, count("go-review"))
        assertEquals(0, effects.subscriptionCount.value)
        verify(exactly = 1) { flow.open(any(), any()) }
        assertEquals(0, exits)
    }
}
