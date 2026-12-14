package com.flipcash.app.messenger.internal

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.tokens.TokenPurpose
import com.flipcash.app.messenger.internal.invites.mention.MentionInviteOffers
import com.flipcash.app.messenger.internal.screens.components.MentionInviteTrayHost
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.navigation.core.CodeNavigator
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The tray host leaves the offers when the conversation goes off screen, and only then. */
@RunWith(RobolectricTestRunner::class)
class MentionInviteLeaveTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val offers = mockk<MentionInviteOffers>(relaxed = true) {
        every { tray } returns MutableStateFlow(null)
    }
    private val navigator = mockk<CodeNavigator>(relaxed = true)
    private var onScreen by mutableStateOf(true)

    private fun show() {
        composeRule.setContent {
            FlipcashTheme {
                if (onScreen) MentionInviteTrayHost(offers, navigator, onRestoreKeyboard = {})
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `leaving the screen leaves the offers`() {
        show()
        verify(exactly = 0) { offers.leave() }

        onScreen = false
        composeRule.waitForIdle()

        verify(exactly = 1) { offers.leave() }
    }

    @Test
    fun `a currency picker the tray did not open ends the visit`() {
        show()
        every { navigator.rootNavigator.currentRouteKey } returns
            AppRoute.Sheets.TokenSelection(TokenPurpose.Select)

        onScreen = false
        composeRule.waitForIdle()

        verify(exactly = 1) { offers.leave() }
    }
}
