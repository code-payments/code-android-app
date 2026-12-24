package com.flipcash.app.withdrawal.v2

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.getcode.theme.DesignSystem
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

/** The flow has nothing to offer while an earlier withdrawal has no end: it goes back to Money. */
@RunWith(RobolectricTestRunner::class)
class WithdrawFlowBlockedTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `an unresolved withdrawal sends the flow back to Money once`() {
        val flow = mockk<WithdrawFlowViewModel> { every { blocked } returns MutableStateFlow(true) }
        var exits = 0
        composeTestRule.setContent { DesignSystem { WithdrawFlowScreen(onExit = { exits++ }, flow = flow) } }
        composeTestRule.waitForIdle()
        assertEquals(1, exits)
    }
}
