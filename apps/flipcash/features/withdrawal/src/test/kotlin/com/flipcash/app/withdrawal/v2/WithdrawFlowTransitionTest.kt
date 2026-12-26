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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.down
import androidx.compose.ui.test.up
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import com.flipcash.shared.payments.withdrawal.WithdrawalReceipt
import com.getcode.manager.BottomBarManager
import com.getcode.solana.keys.PublicKey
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
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The flow's local steps move like the app's own navigation: a step forward pushes in from the end, a step
 * back mirrors it, and with the system's animation scale at zero they fade instead (D2.10, F8). The receipt
 * cross-fades in at either scale. While a step is on its way out it takes no taps and answers no
 * accessibility service, and a step has one live copy, so a collector or a swipe is never doubled.
 */
@RunWith(RobolectricTestRunner::class)
class WithdrawFlowTransitionTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val opening = MutableStateFlow<FlowOpening>(FlowOpening.Idle)
    private val submitState = MutableStateFlow(SubmitState())
    private val effects = MutableSharedFlow<SubmitEffect>()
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
    private val addressVm by lazy {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WithdrawAddressViewModel(
            resources = mockk(relaxed = true),
            transactions = mockk(relaxed = true),
            clipboardManager = context.getSystemService(ClipboardManager::class.java),
        )
    }
    private var exits = 0
    private var amountTaps = 0

    @Before
    @After
    fun clear() = BottomBarManager.clear()

    private fun settings(scale: Float) = object : SettingsHelper {
        override fun getGlobalIntSettingsValue(key: String): Int? = null
        override fun getGlobalFloatSettingsValue(key: String): Float? = scale
    }

    private fun show(scale: Float) {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalSystemSettings provides settings(scale)) {
                DesignSystem {
                    Box(Modifier.fillMaxSize()) {
                        WithdrawFlowScreen(
                            onExit = { exits++ },
                            flow = flow,
                            amountStep = { _, onNext ->
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .testTag("amount-step")
                                        .clickable {
                                            amountTaps++
                                            onNext(amount)
                                        },
                                ) { Text("amount-step") }
                            },
                            addressStep = { a, onBack, onChange, onProceed ->
                                Box {
                                    AddressStep(a, onBack, onChange, onProceed, vm = addressVm)
                                    Text(
                                        "go-review",
                                        Modifier.testTag("go-review").clickable {
                                            onProceed(WithdrawAddressResult("ADDRESS", a.amountMicros, mockk(relaxed = true), mockk(relaxed = true)))
                                        },
                                    )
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

    /**
     * Taps [tag] with the clock held, so the animation it starts can be read frame by frame. A held clock does
     * not run the gesture detector, so the tap is the node's own click action.
     */
    private fun tapHeld(tag: String) {
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick) { it() }
    }

    /** Runs frames until [tag] is on screen (the model needs a few to compose it), then a short way into its motion. */
    private fun midway(tag: String) {
        repeat(60) { if (count(tag) == 0) composeTestRule.mainClock.advanceTimeByFrame() }
        composeTestRule.mainClock.advanceTimeBy(50)
        composeTestRule.waitForIdle()
    }

    /** Where the node starts, unclipped: `boundsInRoot` clips a step that is still off the start edge to zero. */
    private fun left(tag: String) = composeTestRule.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.x

    private fun count(tag: String) = composeTestRule.onAllNodesWithTag(tag).fetchSemanticsNodes().size

    private fun back() {
        composeTestRule.runOnUiThread { composeTestRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeTestRule.waitForIdle()
    }

    /** Presses Back with the clock held, so the animation it starts can be read frame by frame. */
    private fun backHeld() {
        composeTestRule.mainClock.autoAdvance = false
        back()
    }

    @Test
    fun `a step forward pushes the next step in from the end`() {
        show(scale = 1f)
        tapHeld("amount-step")
        midway("go-review")
        assertTrue(left("go-review") > 0f, "the address step is still sliding in, left=${left("go-review")}")
        settle()
        assertEquals(0f, left("go-review"))
    }

    @Test
    fun `a step back mirrors the push`() {
        show(scale = 1f)
        composeTestRule.onNodeWithTag("amount-step").performClick()
        settle()
        backHeld()
        midway("amount-step")
        assertTrue(left("amount-step") < 0f, "the amount step is sliding back in from the start, left=${left("amount-step")}")
        settle()
        assertEquals(0f, left("amount-step"))
    }

    @Test
    fun `with the animation scale at zero a step fades in place instead of sliding`() {
        show(scale = 0f)
        tapHeld("amount-step")
        midway("go-review")
        assertEquals(0f, left("go-review"), "no slide under Reduce Motion")
        settle()
        backHeld()
        midway("amount-step")
        assertEquals(0f, left("amount-step"), "no slide back under Reduce Motion")
    }

    @Test
    fun `the step on its way out takes no tap and is hidden from accessibility`() {
        show(scale = 1f)
        tapHeld("amount-step")
        midway("go-review")
        composeTestRule.onAllNodesWithText("amount-step").assertCountEquals(0)
        settle()
        composeTestRule.onAllNodesWithText("amount-step").assertCountEquals(0)
    }

    @Test
    fun `Back during a push lands on the amount once and never leaves the flow`() {
        show(scale = 1f)
        tapHeld("amount-step")
        midway("go-review")
        back()
        settle()
        assertEquals(1, count("amount-step"))
        assertEquals(0, count(ADDRESS_FIELD_TAG))
        assertEquals(0, exits)
    }

    private fun receiptCrossFades(scale: Float) {
        show(scale)
        composeTestRule.onNodeWithTag("amount-step").performClick()
        settle()
        composeTestRule.onNodeWithTag("go-review").performClick()
        settle()
        composeTestRule.mainClock.autoAdvance = false
        submitState.value = SubmitState(receipt = receipt())
        midway(RECEIPT_SURFACE_TAG)
        assertEquals(1, count(RECEIPT_SURFACE_TAG), "the receipt is up at scale $scale")
        assertEquals(1, count(REVIEW_SURFACE_TAG), "the review is still fading out at scale $scale")
        assertEquals(0f, left(RECEIPT_SURFACE_TAG), "the receipt fades in place at scale $scale")
        settle()
        assertEquals(0, count(REVIEW_SURFACE_TAG), "the review is gone once the fade ends at scale $scale")
    }

    @Test
    fun `the receipt cross-fades in over the review and never slides`() = receiptCrossFades(scale = 1f)

    @Test
    fun `the receipt cross-fades in under Reduce Motion too`() = receiptCrossFades(scale = 0f)

    @Test
    fun `the Breakdown pushes in and back mirrors it`() {
        show(scale = 1f)
        composeTestRule.onNodeWithTag("amount-step").performClick()
        settle()
        composeTestRule.onNodeWithTag("go-review").performClick()
        settle()
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.onNodeWithText("Withdrawal amount").performSemanticsAction(SemanticsActions.OnClick) { it() }
        midway(BREAKDOWN_SURFACE_TAG)
        assertTrue(left(BREAKDOWN_SURFACE_TAG) > 0f, "the Breakdown is sliding in, left=${left(BREAKDOWN_SURFACE_TAG)}")
        settle()
        backHeld()
        midway(REVIEW_SURFACE_TAG)
        assertTrue(left(REVIEW_SURFACE_TAG) < 0f, "the review is sliding back in, left=${left(REVIEW_SURFACE_TAG)}")
        settle()
        assertEquals(0, count(BREAKDOWN_SURFACE_TAG))
    }

    @Test
    fun `one step has one live copy so the review is never doubled mid-transition`() {
        show(scale = 1f)
        composeTestRule.onNodeWithTag("amount-step").performClick()
        settle()
        tapHeld("go-review")
        midway(REVIEW_SURFACE_TAG)
        assertEquals(1, count(REVIEW_SURFACE_TAG))
        assertEquals(0, count("go-review"), "the address step goes quiet while the review comes in")
    }

    /** A raw touch at [x], [y] of the root, with the clock held: the gesture detectors need frames to see it. */
    private fun touchRaw(x: Float, y: Float) {
        composeTestRule.onRoot().performTouchInput {
            down(Offset(x, y))
            up()
        }
        repeat(3) { composeTestRule.mainClock.advanceTimeByFrame() }
    }

    @Test
    fun `a touch lands on a resting step, so the check below can tell a consumed one`() {
        show(scale = 1f)
        composeTestRule.mainClock.autoAdvance = false
        touchRaw(10f, 10f)
        assertEquals(1, amountTaps)
    }

    @Test
    fun `a touch on the step on its way out is consumed`() {
        show(scale = 1f)
        tapHeld("amount-step")
        midway("go-review")
        val before = amountTaps
        // The incoming step is still off to the end; x = 10 is over the outgoing one.
        touchRaw(10f, 10f)
        assertEquals(before, amountTaps, "the outgoing step took a touch")
    }

    /** The centre of the review's top-left control, its back arrow, read while the review is at rest. */
    private fun reviewBackArrow(): Offset {
        val node = composeTestRule
            .onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag(REVIEW_SURFACE_TAG)))
            .fetchSemanticsNodes()
            .minWith(compareBy({ it.positionInRoot.y }, { it.positionInRoot.x }))
        return Offset(node.positionInRoot.x + node.size.width / 2f, node.positionInRoot.y + node.size.height / 2f)
    }

    @Test
    fun `the review's back arrow works at rest, so the check below can tell a consumed touch`() {
        show(scale = 1f)
        composeTestRule.onNodeWithTag("amount-step").performClick()
        settle()
        composeTestRule.onNodeWithTag("go-review").performClick()
        settle()
        val arrow = reviewBackArrow()
        composeTestRule.mainClock.autoAdvance = false
        touchRaw(arrow.x, arrow.y)
        verify(exactly = 1) { flow.close() }
    }

    @Test
    fun `a touch on the review sliding out under the Breakdown is consumed`() {
        show(scale = 1f)
        composeTestRule.onNodeWithTag("amount-step").performClick()
        settle()
        composeTestRule.onNodeWithTag("go-review").performClick()
        settle()
        val arrow = reviewBackArrow()
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.onNodeWithText("Withdrawal amount").performSemanticsAction(SemanticsActions.OnClick) { it() }
        // Frames until the Breakdown exists and no further, so the review has barely left and its arrow is still on screen.
        repeat(60) { if (count(BREAKDOWN_SURFACE_TAG) == 0) composeTestRule.mainClock.advanceTimeByFrame() }
        composeTestRule.waitForIdle()
        // The review is sliding out to the start: aim where its arrow is now, which the Breakdown has not reached.
        val x = arrow.x + left(REVIEW_SURFACE_TAG)
        assertTrue(x > 0f && left(BREAKDOWN_SURFACE_TAG) > x, "the arrow is over the leaving review, x=$x")
        touchRaw(x, arrow.y)
        verify(exactly = 0) { flow.close() }
    }

    @Test
    fun `leaving the review closes it once and opens it once, and Back twice still lands on the amount`() {
        show(scale = 1f)
        composeTestRule.onNodeWithTag("amount-step").performClick()
        settle()
        composeTestRule.onNodeWithTag("go-review").performClick()
        settle()
        backHeld()
        midway(ADDRESS_FIELD_TAG)
        // Back again while the review is still sliding out: the address owns it, the review is quiet.
        back()
        settle()
        assertEquals(1, count("amount-step"))
        assertEquals(0, count(REVIEW_SURFACE_TAG))
        assertEquals(0, exits)
        verify(exactly = 1) { flow.open(any(), any()) }
        verify(exactly = 1) { flow.close() }
        assertEquals(FlowOpening.Idle, opening.value)
    }

    @Test
    fun `the review has one collector, one foreground hook and one open across the Breakdown and the receipt`() {
        show(scale = 1f)
        composeTestRule.onNodeWithTag("amount-step").performClick()
        settle()
        composeTestRule.onNodeWithTag("go-review").performClick()
        settle()
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.onNodeWithText("Withdrawal amount").performSemanticsAction(SemanticsActions.OnClick) { it() }
        midway(BREAKDOWN_SURFACE_TAG)
        assertEquals(1, effects.subscriptionCount.value, "effects while the Breakdown pushes in")
        assertEquals(1, reviewState.subscriptionCount.value, "review state while the Breakdown pushes in")
        settle()
        backHeld()
        midway(REVIEW_SURFACE_TAG)
        assertEquals(1, effects.subscriptionCount.value, "effects while the Breakdown pops out")
        settle()
        verify(exactly = 0) { submit.onPresented() }
        composeTestRule.mainClock.autoAdvance = false
        submitState.value = SubmitState(receipt = receipt())
        midway(RECEIPT_SURFACE_TAG)
        assertEquals(1, effects.subscriptionCount.value, "effects while the receipt fades in")
        assertEquals(1, reviewState.subscriptionCount.value, "review state while the receipt fades in")
        settle()
        verify(exactly = 1) { flow.open(any(), any()) }
        verify(exactly = 1) { submit.onForeground() }
        // The receipt is on screen once, however many frames the fade took.
        verify(exactly = 1) { submit.onPresented() }
    }

    @Test
    fun `a review sliding out does not raise a tray for an outcome that lands on it`() {
        show(scale = 1f)
        composeTestRule.onNodeWithTag("amount-step").performClick()
        settle()
        composeTestRule.onNodeWithTag("go-review").performClick()
        settle()
        // Back starts the step transition; a few frames in, the review is still composed (hidden from semantics) and leaving.
        backHeld()
        repeat(3) { composeTestRule.mainClock.advanceTimeByFrame() }
        composeTestRule.waitForIdle()
        // The answer to a send the leaving review no longer owns arrives now.
        submitState.value = SubmitState(tray = SubmitTray.SendFailed)
        composeTestRule.mainClock.advanceTimeByFrame()
        composeTestRule.mainClock.advanceTimeByFrame()
        composeTestRule.waitForIdle()
        assertTrue(BottomBarManager.messages.value.isEmpty(), "a tray went up while the review was leaving")
    }

    private fun receipt() = WithdrawalReceipt(
        authorizationId = "auth",
        netUsdMicros = 5_000_000,
        netUsdcCents = 500,
        destination = PublicKey(List(32) { (it + 1).toByte() }),
        destinationOwner = PublicKey(List(32) { (it + 2).toByte() }),
    )
}
