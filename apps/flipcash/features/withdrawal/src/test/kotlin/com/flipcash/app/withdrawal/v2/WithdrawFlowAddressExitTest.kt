package com.flipcash.app.withdrawal.v2

import android.content.ClipDescription
import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.model.transactions.WithdrawalAvailability
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.theme.DesignSystem
import com.getcode.ui.components.bars.BottomBarContainer
import com.getcode.ui.components.bars.rememberBarManager
import io.mockk.coEvery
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
 * Address to Amount: the Address stays drawn for the 300 ms it slides out but is no longer a live step. The
 * real [AddressStep] runs inside the real [WithdrawFlowScreen], with the clock held so each check reads the
 * frames of that slide. While it leaves, a second Back belongs to the host that opened the flow (Money), and
 * the step answers no clipboard refresh, no proceed and no change-amount; a step brought back in place asks
 * for each once.
 */
@RunWith(RobolectricTestRunner::class)
class WithdrawFlowAddressExitTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val opening = MutableStateFlow<FlowOpening>(FlowOpening.Idle)
    private val submitState = MutableStateFlow(SubmitState())
    private val submit = mockk<WithdrawSubmitModel>(relaxed = true).also {
        every { it.state } returns submitState
        every { it.effects } returns MutableSharedFlow()
    }
    private val review = mockk<WithdrawReviewModel>(relaxed = true).also {
        every { it.state } returns MutableStateFlow(readyReviewState())
    }
    private val session = WithdrawSession(review, submit)
    private val flow = mockk<WithdrawFlowViewModel>(relaxed = true).also {
        every { it.blocked } returns MutableStateFlow(false)
        every { it.opening } returns opening
        every { it.open(any(), any()) } answers { opening.value = FlowOpening.Ready(session) }
        every { it.close() } answers { opening.value = FlowOpening.Idle }
        every { it.nameOf(any(), any()) } returns "Token A"
    }
    private var amount = WithdrawAmountResult(6_000_000, "USD", 250_000)

    private var clipHasText = false
    private var descriptionReads = 0
    private val clipboard = mockk<ClipboardManager>(relaxed = true).also { cm ->
        every { cm.primaryClipDescription } answers {
            descriptionReads++
            if (clipHasText) ClipDescription("copied", arrayOf(ClipDescription.MIMETYPE_TEXT_PLAIN)) else null
        }
    }
    private val key = PublicKey(List(32) { (it + 1).toByte() })
    private val transactions = mockk<TransactionOperations>(relaxed = true).also {
        coEvery { it.checkWithdrawalAvailability(any(), any<Mint>()) } returns Result.success(
            WithdrawalAvailability(
                destination = key,
                isValid = true,
                kind = WithdrawalAvailability.Kind.OwnerAccount,
                hasResolvedDestination = true,
                resolvedDestination = key,
                requiresInitialization = false,
                feeAmount = null,
            ),
        )
    }
    private val addressVm by lazy {
        WithdrawAddressViewModel(resources = mockk(relaxed = true), transactions = transactions, clipboardManager = clipboard)
    }

    private var windowFocused by mutableStateOf(true)
    private val windowInfo = object : WindowInfo {
        override val isWindowFocused: Boolean get() = windowFocused
    }

    // What the real AddressStep delivers to the flow, and what the host's own Back would have done.
    private var hostBacks = 0
    private var exits = 0
    private var proceeds = 0
    private var changes = 0

    @Before
    @After
    fun clear() = BottomBarManager.clear()

    private fun show() {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalWindowInfo provides windowInfo) {
                DesignSystem {
                    Box(Modifier.fillMaxSize()) {
                        // WithdrawFlowHost's place: Money's own entry, composed before the flow, so the flow's
                        // handlers win while they are enabled and this one is reached only when none is.
                        BackHandler { hostBacks++ }
                        WithdrawFlowScreen(
                            onExit = { exits++ },
                            flow = flow,
                            // AmountStep registers no BackHandler of its own; this one registers none either.
                            amountStep = { _, onNext ->
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .testTag(AMOUNT)
                                        .clickable { onNext(amount) },
                                ) { Text(AMOUNT) }
                            },
                            // The real AddressStep and its real handlers; the lambdas only count what it delivers.
                            addressStep = { a, onBack, onChange, onProceed ->
                                AddressStep(
                                    a,
                                    onBack,
                                    { changes++; onChange() },
                                    { proceeds++; onProceed(it) },
                                    vm = addressVm,
                                )
                            },
                        )
                        BottomBarContainer(rememberBarManager().barMessages)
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

    private fun count(tag: String) = composeTestRule.onAllNodesWithTag(tag).fetchSemanticsNodes().size

    private fun back() {
        composeTestRule.runOnUiThread { composeTestRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeTestRule.waitForIdle()
    }

    /** Back with the clock held, then frames until the Amount is composed and a little way into the slide. */
    private fun backAndHalfway() {
        composeTestRule.mainClock.autoAdvance = false
        back()
        repeat(60) { if (count(AMOUNT) == 0) composeTestRule.mainClock.advanceTimeByFrame() }
        composeTestRule.mainClock.advanceTimeBy(50)
        composeTestRule.waitForIdle()
        // The outgoing Address is drawn but inert, so its semantics are gone: only the Amount is findable. That it
        // stays drawn is WithdrawFlowTransitionTest's and WithdrawFlowReviewExitTest's pixels.
        assertEquals(0, count(ADDRESS_FIELD_TAG), "the leaving Address still answers semantics")
        assertEquals(1, count(AMOUNT), "the Amount is on its way in")
    }

    private fun toAddress() {
        composeTestRule.onNodeWithTag(AMOUNT).performClick()
        settle()
        assertEquals(1, count(ADDRESS_FIELD_TAG))
    }

    /** The address field holds a well-formed address the server accepted, so Next would proceed. */
    private fun validAddress() {
        composeTestRule.runOnUiThread {
            addressVm.onTextChanged(ADDRESS)
            addressVm.onFocusChanged(false)
        }
        settle()
    }

    private fun next() {
        composeTestRule.runOnUiThread { addressVm.onNext() }
        composeTestRule.waitForIdle()
    }

    /** A tap on the Amount while the clock is held: the node's own click, as `WithdrawFlowTransitionTest` does. */
    private fun tapAmountHeld() {
        composeTestRule.onNodeWithTag(AMOUNT).performSemanticsAction(SemanticsActions.OnClick) { it() }
        repeat(3) { composeTestRule.mainClock.advanceTimeByFrame() }
        composeTestRule.waitForIdle()
    }

    @Test
    fun `a second Back while the Address slides out to the Amount reaches the host once`() {
        show()
        toAddress()
        backAndHalfway()
        assertEquals(0, hostBacks, "the first Back is the Address's own")
        back()
        assertEquals(1, hostBacks, "the second Back belongs to the host, not to the Address on its way out")
        settle()
        assertEquals(1, hostBacks)
        assertEquals(1, count(AMOUNT))
        assertEquals(0, count(ADDRESS_FIELD_TAG))
        assertEquals(0, exits)
    }

    @Test
    fun `a proceed that arrives while the Address slides out is dropped and nothing replays after return`() {
        show()
        toAddress()
        validAddress()
        backAndHalfway()
        next()
        assertEquals(0, proceeds, "the leaving Address delivered a proceed")
        settle()
        assertEquals(0, proceeds)
        assertEquals(1, count(AMOUNT), "the Review did not open over the Amount")
        verify(exactly = 0) { flow.open(any(), any()) }
        // Back to the Address: what the held event would have done does not happen, and a real Next once does.
        toAddress()
        assertEquals(0, proceeds, "a held proceed replayed on return")
        verify(exactly = 0) { flow.open(any(), any()) }
        next()
        settle()
        assertEquals(1, proceeds)
        verify(exactly = 1) { flow.open(any(), any()) }
    }

    @Test
    fun `a change-amount that arrives while the Address slides out is dropped`() {
        // The flat fee covers the whole amount, so a Next on a valid address raises the real fee tray.
        amount = WithdrawAmountResult(250_000, "USD", 250_000)
        show()
        toAddress()
        validAddress()
        next()
        val tray = BottomBarManager.messages.value.firstOrNull() ?: error("the fee tray did not open")
        // Put the tray away so Back is the Address's own, then press its "Change amount" while the Address leaves.
        BottomBarManager.clear()
        composeTestRule.waitForIdle()
        backAndHalfway()
        composeTestRule.runOnUiThread { tray.actions.first().onClick() }
        composeTestRule.waitForIdle()
        assertEquals(0, changes, "the leaving Address delivered a change-amount")
        settle()
        assertEquals(0, changes, "a held change-amount replayed")
    }

    @Test
    fun `a step brought back while it slides out is live again with one collector and one refresh`() {
        show()
        toAddress()
        validAddress()
        backAndHalfway()
        // Rapid re-entry: Next on the Amount while the Address is still leaving. It is the same slot, made live.
        tapAmountHeld()
        settle()
        assertEquals(1, count(ADDRESS_FIELD_TAG))
        assertEquals(0, count(AMOUNT))
        next()
        settle()
        assertEquals(1, proceeds, "one collector asks for one proceed")
        verify(exactly = 1) { flow.open(any(), any()) }
        assertEquals(0, hostBacks)
    }

    @Test
    fun `a leaving Address refreshes no clipboard on resume or focus, and the returning one refreshes once`() {
        show()
        toAddress()
        backAndHalfway()
        val before = descriptionReads
        clipHasText = true
        val scenario = composeTestRule.activityRule.scenario
        scenario.moveToState(Lifecycle.State.STARTED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        // The clock is held: frames are what recompose a focus change, and they stay inside the 300 ms slide.
        windowFocused = false
        repeat(2) { composeTestRule.mainClock.advanceTimeByFrame() }
        windowFocused = true
        repeat(2) { composeTestRule.mainClock.advanceTimeByFrame() }
        composeTestRule.waitForIdle()
        assertEquals(before, descriptionReads, "the leaving Address read the clipboard")
        assertTrue(!addressVm.begin(amount).value.canPaste, "the leaving Address changed its Paste state")
        // Back in place: the step is live again and sees the copy made meanwhile.
        tapAmountHeld()
        settle()
        assertTrue(addressVm.begin(amount).value.canPaste, "the returning Address did not refresh")
        assertTrue(descriptionReads > before)
    }

    @Test
    fun `a tray over the Address takes Back before the step does, and the host is not reached`() {
        show()
        toAddress()
        BottomBarManager.showInfo(title = "tray", message = "body")
        composeTestRule.waitForIdle()
        back()
        assertEquals(1, count(ADDRESS_FIELD_TAG), "Back closed the tray and left the Address where it was")
        assertEquals(0, hostBacks)
        assertEquals(0, count(AMOUNT))
    }

    @Test
    fun `a locked Review keeps its Back to itself and the host is not reached`() {
        show()
        toAddress()
        validAddress()
        next()
        settle()
        submitState.value = SubmitState(phase = SubmitPhase.Submitting)
        composeTestRule.waitForIdle()
        back()
        assertEquals(0, hostBacks)
        verify(exactly = 0) { flow.close() }
        assertEquals(0, count(ADDRESS_FIELD_TAG))
    }

    private companion object {
        const val AMOUNT = "amount-step"
        const val ADDRESS = "11111111111111111111111111111111"
    }
}
