package com.flipcash.app.withdrawal.v2

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.manager.SelectedBottomBarAction
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What each submit tray offers, in the order the bar draws it, and where closing it goes. */
@RunWith(RobolectricTestRunner::class)
class WithdrawSubmitTraysTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private val submit = mockk<WithdrawSubmitModel>(relaxed = true)
    private var state by mutableStateOf(SubmitState())
    private val message get() = BottomBarManager.messages.value.single()

    @Before
    @After
    fun clear() = BottomBarManager.clear()

    private fun open(opened: SubmitState) {
        state = opened
        composeTestRule.setContent {
            SubmitTrays(LocalContext.current.resources, submit, state, 3_000_000, 250_000, "USD")
        }
        composeTestRule.waitForIdle()
    }

    private fun close() = message.onClose(SelectedBottomBarAction(-1))

    @Test
    fun `4_2 leads with Check Status, then Done, and closing it leaves`() {
        open(SubmitState(tray = SubmitTray.StillProcessing))
        assertEquals(listOf("Check Status", "Done"), message.actions.map { it.text.toString() })
        message.actions.first().onClick()
        verify(exactly = 1) { submit.onCheckStatus() }
        close()
        verify(exactly = 1) { submit.onExit() }
    }

    @Test
    fun `4_2 goes down by itself when the withdrawal ends`() {
        open(SubmitState(tray = SubmitTray.StillProcessing))
        state = SubmitState(phase = SubmitPhase.Confirmed)
        composeTestRule.waitForIdle()
        assertTrue(BottomBarManager.messages.value.isEmpty())
        verify(exactly = 0) { submit.onExit() }
    }

    @Test
    fun `Cancel on 4_3a stays on the review`() {
        open(SubmitState(tray = SubmitTray.RateUnavailable))
        assertEquals(BottomBarManager.BottomBarMessageType.ERROR, message.type)
        close()
        verify(exactly = 1) { submit.onCancel() }
        verify(exactly = 0) { submit.onExit() }
    }

    @Test
    fun `Cancel on 4_3b goes to Money`() = closingLeaves(SubmitTray.BalanceChanged)

    @Test
    fun `closing 4_3c goes to Money`() = closingLeaves(SubmitTray.SendFailed)

    @Test
    fun `closing 4_3d goes to Money`() = closingLeaves(SubmitTray.PartialConversion)

    @Test
    fun `closing 2_10 goes to Money only when nothing larger can be entered`() {
        open(SubmitState(tray = SubmitTray.FeeExceedsAmount, doneOnly = true, flatFeeMicros = 3_500_000))
        assertTrue("3.50" in message.subtitle.toString(), message.subtitle.toString())
        close()
        verify(exactly = 1) { submit.onExit() }
        BottomBarManager.clear()
        state = SubmitState(tray = SubmitTray.FeeExceedsAmount, doneOnly = false)
        composeTestRule.waitForIdle()
        close()
        verify(exactly = 1) { submit.onCancel() }
    }

    @Test
    fun `the pending tray says another transaction is pending and offers only OK`() {
        open(SubmitState(tray = SubmitTray.OtherTransactionPending))
        assertEquals(BottomBarManager.BottomBarMessageType.ERROR, message.type)
        assertEquals("Another Transaction Is Pending", message.title.toString())
        assertEquals(
            "A pending transaction has to finish before you can make this withdrawal. Try again later.",
            message.subtitle.toString(),
        )
        assertEquals(listOf(BottomBarAction.OK_DESCRIPTOR), message.actions.map { it.text.toString() })
        assertEquals(false, message.showCancel)
    }

    @Test
    fun `OK and closing the pending tray return to the review and never submit or try again`() {
        open(SubmitState(tray = SubmitTray.OtherTransactionPending))
        message.onClose(SelectedBottomBarAction(0))
        verify(exactly = 1) { submit.onCancel() }
        BottomBarManager.clear()
        state = SubmitState(tray = SubmitTray.OtherTransactionPending, trayEpoch = 1)
        composeTestRule.waitForIdle()
        close()
        verify(exactly = 2) { submit.onCancel() }
        verify(exactly = 0) { submit.onExit() }
        verify(exactly = 0) { submit.onTryAgain() }
        verify(exactly = 0) { submit.onConfirm(any()) }
    }

    private fun closingLeaves(tray: SubmitTray) {
        open(SubmitState(tray = tray))
        assertEquals(BottomBarManager.BottomBarMessageType.ERROR, message.type)
        close()
        verify(exactly = 1) { submit.onExit() }
        verify(exactly = 0) { submit.onCancel() }
    }
}
