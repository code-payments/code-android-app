package com.flipcash.app.withdrawal.v2

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.navigation3.runtime.NavKey
import com.flipcash.app.core.AppRoute
import com.getcode.solana.keys.Mint
import com.getcode.theme.DesignSystem
import io.mockk.every
import io.mockk.mockk
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The flow has nothing to offer while an earlier withdrawal has no end: it goes back to the opener. */
@RunWith(RobolectricTestRunner::class)
class WithdrawFlowBlockedTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `an unresolved withdrawal sends the flow back to Dollars once`() {
        val flow = mockk<WithdrawFlowViewModel> { every { blocked } returns MutableStateFlow(true) }
        val opener = AppRoute.Token.Info(Mint.usdf)
        val stack = mutableListOf<NavKey>(AppRoute.Tabs.Wallet, opener, AppRoute.Transfers.Withdrawal(null))
        val exit = WithdrawExit(top = { stack.last() }, pop = { stack.removeAt(stack.lastIndex) })
        composeTestRule.setContent { DesignSystem { WithdrawFlowScreen(onExit = exit::leave, flow = flow) } }
        composeTestRule.waitForIdle()
        assertEquals(opener, stack.last())
    }
}
