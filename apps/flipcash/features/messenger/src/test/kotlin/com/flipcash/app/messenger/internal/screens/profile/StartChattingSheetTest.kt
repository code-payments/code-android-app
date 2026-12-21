package com.flipcash.app.messenger.internal.screens.profile

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.hasContentDescriptionExactly
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.services.models.UserProfile
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.theme.DesignSystem
import com.getcode.theme.SwipeMetrics
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/**
 * The fee sheet's slide pays the offer it showed when the finger went down. These drag the real
 * sheet's slide past 70%, change the offer under the held finger, and lift: the release must not
 * confirm anything, since the person never saw the new offer on a slide they started.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en")
class StartChattingSheetTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val sally: ID = List(16) { 1 }
    private val bob: ID = List(16) { 2 }
    private val confirmed = mutableListOf<ChatProfileViewModel.PaymentOffer>()
    private var state by mutableStateOf(open(sally, Fiat(1, CurrencyCode.USD), serial = 1))

    @Test
    fun `a full swipe confirms the offer the sheet shows`() {
        setSheet()

        swipeToEnd()

        assertEquals(listOf(state.paymentOffer!!), confirmed)
    }

    @Test
    fun `a fee change under a held drag confirms nothing on release`() {
        setSheet()

        holdPastThreshold()
        state = state.copy(fee = Fiat(2, CurrencyCode.USD))
        composeTestRule.waitForIdle()
        release()

        assertEquals(emptyList(), confirmed)
    }

    @Test
    fun `a reopened sheet under a held drag confirms nothing on release`() {
        setSheet()

        holdPastThreshold()
        state = state.copy(offerSerial = 2)
        composeTestRule.waitForIdle()
        release()

        assertEquals(emptyList(), confirmed)
    }

    @Test
    fun `another person under a held drag confirms nothing on release`() {
        setSheet()

        holdPastThreshold()
        state = open(bob, Fiat(1, CurrencyCode.USD), serial = 1)
        composeTestRule.waitForIdle()
        release()

        assertEquals(emptyList(), confirmed)
    }

    @Test
    fun `after a dropped drag the next swipe confirms the new offer`() {
        setSheet()

        holdPastThreshold()
        state = state.copy(fee = Fiat(2, CurrencyCode.USD))
        composeTestRule.waitForIdle()
        release()
        composeTestRule.mainClock.advanceTimeBy(1_000)
        swipeToEnd()

        assertEquals(listOf(state.paymentOffer!!), confirmed)
        assertEquals(Fiat(2, CurrencyCode.USD), confirmed.single().fee)
    }

    private fun setSheet() {
        composeTestRule.setContent {
            DesignSystem {
                StartChattingSheet(state = state, onConfirm = { confirmed += it }, onDismiss = {})
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun control(): SemanticsNodeInteraction =
        composeTestRule.onNode(hasContentDescriptionExactly("Swipe to Send"))

    private fun TouchInjectionScope.travel(): Float =
        with(density) { width - (8.dp + SwipeMetrics.ThumbWidth).toPx() }

    private fun TouchInjectionScope.grip(): Offset = Offset(with(density) { 40.dp.toPx() }, centerY)

    private fun holdPastThreshold() {
        control().performTouchInput {
            down(grip())
            repeat(20) { moveBy(Offset(travel() * 0.045f, 0f), delayMillis = 16) }
            moveBy(Offset.Zero, delayMillis = 200)
        }
        composeTestRule.waitForIdle()
    }

    private fun release() {
        control().performTouchInput { up() }
        composeTestRule.waitForIdle()
    }

    private fun swipeToEnd() {
        holdPastThreshold()
        release()
    }

    private fun open(recipient: ID, fee: Fiat, serial: Int) = ChatProfileViewModel.State(
        participant = ChatParticipant.TipUser(
            userId = recipient,
            profile = UserProfile(
                displayName = "Sally",
                socialAccounts = emptyList(),
                phoneNumber = null,
                email = null,
                joinedAt = null,
                userId = recipient,
                username = "sally",
            ),
        ),
        profileSettled = true,
        isFullProfileLoaded = true,
        fee = fee,
        paymentSheetVisible = true,
        offerSerial = serial,
    )
}
