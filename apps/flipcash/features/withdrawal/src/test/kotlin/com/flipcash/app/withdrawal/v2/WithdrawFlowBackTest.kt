package com.flipcash.app.withdrawal.v2

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.Text
import androidx.compose.foundation.clickable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.core.app.ApplicationProvider
import androidx.navigation3.runtime.NavKey
import com.flipcash.app.core.AppRoute
import com.flipcash.shared.payments.withdrawal.WithdrawalReceipt
import com.getcode.solana.keys.Mint
import com.getcode.manager.BottomBarManager
import com.getcode.theme.DesignSystem
import com.getcode.ui.components.bars.BottomBarContainer
import com.getcode.ui.components.bars.rememberBarManager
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

/**
 * R.10 and R.12: Back, the system's and the predictive gesture's alike, walks the flow the way the top bar's
 * arrow does: Review to Address with what was typed kept, Address to Amount. The submit's own escapes
 * (locked, 4.2 and the receipt) and the tray host keep the back they already had.
 */
@RunWith(RobolectricTestRunner::class)
class WithdrawFlowBackTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val opening = MutableStateFlow<FlowOpening>(FlowOpening.Idle)
    private val submitState = MutableStateFlow(SubmitState())
    private val effects = MutableSharedFlow<SubmitEffect>(extraBufferCapacity = 1)
    private val submit = mockk<WithdrawSubmitModel>(relaxed = true).also {
        every { it.state } returns submitState
        every { it.effects } returns effects
        every { it.onExit() } answers { effects.tryEmit(SubmitEffect.Exit); Unit }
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
    private val amount = WithdrawAmountResult(6_000_000, "USD", 250_000)
    private val addressVm by lazy {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WithdrawAddressViewModel(
            resources = mockk(relaxed = true),
            transactions = mockk(relaxed = true),
            clipboardManager = context.getSystemService(ClipboardManager::class.java),
        )
    }
    private val opener = AppRoute.Token.Info(Mint.usdf)
    private val stack = mutableListOf<NavKey>(AppRoute.Tabs.Wallet, opener, AppRoute.Transfers.Withdrawal(null))
    private val exit = WithdrawExit(top = { stack.last() }, pop = { stack.removeAt(stack.lastIndex) })
    private var exits = 0

    @Before
    @After
    fun clear() = BottomBarManager.clear()

    private fun show() {
        composeTestRule.setContent {
            DesignSystem {
                Box(Modifier.fillMaxSize()) {
                    WithdrawFlowScreen(
                        onExit = { exits++; exit.leave() },
                        flow = flow,
                        amountStep = { onBack, onNext ->
                            androidx.activity.compose.BackHandler(onBack = onBack)
                            Text("amount-step", Modifier.clickable { onNext(amount) })
                        },
                        addressStep = { a, onBack, onChange, onProceed ->
                            Box {
                                AddressStep(a, onBack, onChange, onProceed, vm = addressVm)
                                Text(
                                    "go-review",
                                    Modifier.clickable {
                                        onProceed(WithdrawAddressResult("ADDRESS", a.amountMicros, mockk(relaxed = true), mockk(relaxed = true)))
                                    },
                                )
                            }
                        },
                    )
                    // The tray host is composed after the screen, as the app's messaging decorator does.
                    BottomBarContainer(rememberBarManager().barMessages)
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun back() {
        composeTestRule.runOnUiThread { composeTestRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeTestRule.waitForIdle()
    }

    private fun toReview() {
        composeTestRule.onNodeWithText("amount-step").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("go-review").performClick()
        composeTestRule.waitForIdle()
    }

    private fun showsAddress() = composeTestRule.onAllNodesWithTag(ADDRESS_FIELD_TAG).fetchSemanticsNodes().isNotEmpty()
    @Test
    fun `Back at amount returns to Dollars`() {
        show()
        back()
        assertEquals(opener, stack.last())
    }

    @Test
    fun `Done on the receipt returns to Dollars`() {
        show()
        toReview()
        submitState.value = SubmitState(receipt = mockk<WithdrawalReceipt>(relaxed = true))
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("withdraw-receipt-done").performClick()
        composeTestRule.waitForIdle()
        assertEquals(opener, stack.last())
    }

    @Test
    fun `Back on the address step returns to the amount`() {
        show()
        composeTestRule.onNodeWithText("amount-step").performClick()
        composeTestRule.waitForIdle()
        assert(showsAddress())
        back()
        composeTestRule.onNodeWithText("amount-step").assertIsDisplayed()
        assertEquals(0, exits)
    }

    @Test
    fun `Back on an idle review returns to the address with what was typed kept`() {
        show()
        composeTestRule.onNodeWithText("amount-step").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.runOnUiThread { addressVm.textField.edit { replace(0, length, "KeptAddress1111") } }
        toReviewFromAddress()
        back()
        assert(showsAddress()) { "Back on an idle review must land on the address step" }
        assertEquals("KeptAddress1111", addressVm.textField.text.toString())
        verify(exactly = 1) { flow.close() }
        composeTestRule.onNodeWithText("amount-step").assertDoesNotExist()
    }

    private fun toReviewFromAddress() {
        composeTestRule.onNodeWithText("go-review").performClick()
        composeTestRule.waitForIdle()
    }

    @Test
    fun `Back with the Breakdown open closes it first, then the next back leaves the review`() {
        show()
        toReview()
        composeTestRule.onNodeWithText("Withdrawal amount").performClick()
        composeTestRule.waitForIdle()
        assert(composeTestRule.onAllNodesWithTag(BREAKDOWN_ROW_TAG).fetchSemanticsNodes().isNotEmpty())
        back()
        assert(composeTestRule.onAllNodesWithTag(BREAKDOWN_ROW_TAG).fetchSemanticsNodes().isEmpty()) { "Breakdown closes first" }
        verify(exactly = 0) { flow.close() }
        back()
        assert(showsAddress())
        verify(exactly = 1) { flow.close() }
    }

    @Test
    fun `Back does nothing while the swipe submits`() {
        show()
        toReview()
        submitState.value = SubmitState(phase = SubmitPhase.Submitting)
        composeTestRule.waitForIdle()
        back()
        assert(!showsAddress())
        verify(exactly = 0) { flow.close() }
        verify(exactly = 0) { submit.onExit() }
        assertEquals(0, exits)
    }

    @Test
    fun `Back on 4_2 leaves through the submit model, never to the address`() {
        show()
        toReview()
        submitState.value = SubmitState(phase = SubmitPhase.Submitting, tray = SubmitTray.StillProcessing)
        composeTestRule.waitForIdle()
        // The 4.2 tray is up in the real host: its close is Done, which leaves through the model once.
        back()
        composeTestRule.mainClock.advanceTimeBy(2_000)
        composeTestRule.waitForIdle()
        assert(!showsAddress())
        verify(exactly = 0) { flow.close() }
        verify(exactly = 1) { submit.onExit() }
        assertEquals(opener, stack.last())
    }

    @Test
    fun `Back with an error tray up goes to the tray, not to the address`() {
        show()
        toReview()
        submitState.value = SubmitState(phase = SubmitPhase.Idle, tray = SubmitTray.SendFailed)
        composeTestRule.waitForIdle()
        back()
        verify(exactly = 0) { flow.close() }
        assert(!showsAddress())
    }

    @Test
    fun `Back on the receipt is Done`() {
        show()
        toReview()
        submitState.value = SubmitState(receipt = mockk<WithdrawalReceipt>(relaxed = true))
        composeTestRule.waitForIdle()
        back()
        verify(exactly = 1) { submit.onExit() }
        verify(exactly = 0) { flow.close() }
    }
}
