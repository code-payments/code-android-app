package com.flipcash.app.messenger.internal.invites.mention

import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeRight
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.tokens.TokenPurpose
import com.flipcash.app.messenger.internal.screens.components.MentionInviteStripSlot
import com.flipcash.app.messenger.internal.screens.components.MentionInviteTrayHost
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.navigation.core.CodeNavigator
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.theme.SwipeMetrics
import com.getcode.util.resources.LocalSystemSettings
import com.getcode.util.resources.SettingsHelper
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The paid tray through its states; numbers are the spec's cases. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MentionInviteTrayTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val services = MentionInviteOffersTest.FakeServices()
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private val offers = MentionInviteOffers(services, MentionInviteLedger(), scope, EmptyCoroutineContext)
    private val navigator = mockk<CodeNavigator>(relaxed = true)

    /** The system animator scale the kit reads; 0 is Android's reduced motion. */
    private var animatorScale = 1f
    private val systemSettings = object : SettingsHelper {
        override fun getGlobalIntSettingsValue(key: String): Int? = null
        override fun getGlobalFloatSettingsValue(key: String): Float? =
            animatorScale.takeIf { key == Settings.Global.ANIMATOR_DURATION_SCALE }
    }

    private val group = MentionInviteOffersTest.group

    @After fun tearDown() = scope.cancel()

    /** Takes the tray host out of composition and puts it back, as a covering screen does. */
    private var onScreen by mutableStateOf(true)
    private var composition by mutableIntStateOf(0)

    private fun showHost(host: MentionInviteOffers = offers) {
        composeRule.setContent {
            CompositionLocalProvider(LocalSystemSettings provides systemSettings) {
                FlipcashTheme {
                    if (onScreen) key(composition) {
                        MentionInviteTrayHost(host, navigator, onRestoreKeyboard = {})
                    }
                }
            }
        }
    }

    private fun openPaidTray() {
        showHost()
        composeRule.runOnUiThread { offers.messageSending("@bob", group)(true) }
        composeRule.waitForIdle()
        composeRule.runOnUiThread { offers.openTray(offers.strip.value!!) }
        composeRule.waitForIdle()
    }

    private fun leaveScreen(externalPicker: Boolean) {
        val host = mockk<MentionInviteOffers>(relaxed = true) {
            every { tray } returns MutableStateFlow(null)
        }
        showHost(host)
        composeRule.waitForIdle()
        verify(exactly = 0) { host.leave() }
        if (externalPicker) showPickerRoute()
        onScreen = false
        composeRule.waitForIdle()
        verify(exactly = 1) { host.leave() }
    }

    @Test fun `leaving the screen leaves the offers`() = leaveScreen(externalPicker = false)
    @Test fun `a currency picker the tray did not open ends the visit`() = leaveScreen(externalPicker = true)

    /** Opens the tray's picker, so that taking the tray out of composition next is not leaving. */
    private fun openTrayPicker() {
        composeRule.onNodeWithTag("mention_invite_token").performClick()
        showPickerRoute()
    }

    private fun showPickerRoute() {
        every { navigator.rootNavigator.currentRouteKey } returns
            AppRoute.Sheets.TokenSelection(TokenPurpose.Select)
    }

    /** Composes the tray afresh; the offer and its send carry over, the swipe control does not. */
    private fun recompose() {
        composeRule.runOnUiThread { composition++ }
        composeRule.waitForIdle()
    }

    private fun startHeldPayment(): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        services.payGate = gate
        services.dmAfterPayment = MentionInviteOffersTest.dm(MentionInviteOffersTest.BOB)
        openPaidTray()
        openTrayPicker()
        swipe()
        return gate
    }

    private fun dragDown(on: String) {
        composeRule.onNodeWithText(on).performTouchInput { swipeDown() }
        composeRule.waitForIdle()
    }

    private fun dismissByBack() {
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
    }

    @Test fun `the tray's own currency picker keeps the offers`() {
        openPaidTray()
        openTrayPicker()
        onScreen = false
        composeRule.waitForIdle()
        assertTrue(offers.tray.value != null)
    }

    @Test fun `a tray composed again mid-send is busy and closes when it lands`() {
        val gate = startHeldPayment()
        recompose()
        composeRule.onNodeWithTag("mention_invite_swipe").assertDoesNotExist()
        composeRule.onNodeWithTag("mention_invite_busy").assertExists()
        composeRule.onNodeWithTag("mention_invite_token").assertIsNotEnabled()
        dismissByBack()
        dragDown("Send Invite to @bob?")
        composeRule.onNodeWithContentDescription("Close").assertIsNotEnabled()
        assertTrue(offers.tray.value != null)
        gate.complete(Unit)
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.waitForIdle()
        assertNull(offers.tray.value)
        assertNull(offers.strip.value)
        assertEquals(1, services.payments)
        assertEquals(1, services.posted.size)
    }

    @Test fun `a tray composed again after a refusal still offers Try Again`() {
        services.payResult = Result.failure(SubmitIntentError.Denied(listOf("no")))
        openPaidTray()
        openTrayPicker()
        swipe()
        recompose()
        composeRule.onNodeWithText("Try Again").assertIsDisplayed()
        assertEquals(1, services.payments)
        dragDown("Send Invite to @bob?")
        assertNull(offers.tray.value)
    }

    @Test fun `a tray composed again during the success hold shows success and still closes`() {
        val gate = startHeldPayment()
        val offer = offers.tray.value!!
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread { gate.complete(Unit) }
        composeRule.mainClock.advanceTimeByFrame()
        recompose()
        composeRule.mainClock.advanceTimeBy(SwipeMetrics.SuccessHoldMillis / 2)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mention_invite_swipe").assertDoesNotExist()
        composeRule.onNodeWithTag("mention_invite_busy").assertExists()
        assertEquals(MentionInviteOffer.Phase.Sent, offer.state.value.phase)
        assertTrue(offers.tray.value != null)
        composeRule.mainClock.autoAdvance = true
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.waitForIdle()
        assertNull(offers.tray.value)
        assertEquals(1, services.payments)
    }

    private fun assertOnlyCloseDismisses(status: String) {
        openPaidTray()
        swipe()
        dismissByBack()
        composeRule.onNodeWithText(status).assertIsDisplayed()
        dragDown(status)
        assertTrue(offers.tray.value != null)
        composeRule.onNodeWithContentDescription("Close").performClick()
        composeRule.waitForIdle()
        assertNull(offers.tray.value)
    }

    @Test fun `an unknown payment is dismissed by the X alone`() {
        services.payResult = Result.failure(IllegalStateException("stream closed"))
        assertOnlyCloseDismisses("Payment Status Unknown")
    }

    @Test fun `a sent payment with no chat is dismissed by the X alone`() =
        assertOnlyCloseDismisses("Payment Sent")

    @Test fun `the strip marks an offer seen only once it shows it`() {
        var yields by mutableStateOf(true)
        composeRule.setContent {
            CompositionLocalProvider(LocalSystemSettings provides systemSettings) {
                FlipcashTheme {
                    MentionInviteStripSlot(offers, yields = { yields })
                }
            }
        }
        composeRule.runOnUiThread { offers.messageSending("@bob", group)(true) }
        composeRule.waitForIdle()
        val offer = offers.strip.value!!
        assertFalse(offer.presented)
        yields = false
        composeRule.waitForIdle()
        assertTrue(offer.presented)
    }

    private fun swipe() {
        composeRule.onNodeWithTag("mention_invite_swipe").performTouchInput { swipeRight() }
        composeRule.waitForIdle()
    }

    @Test fun `the paid tray labels the reserve currency as Dollars`() {
        openPaidTray()
        composeRule.onNodeWithText("Dollars").assertIsDisplayed()
        composeRule.onNodeWithText("USDF").assertDoesNotExist()
    }

    @Test fun `the ready tray names the person, the fee and the swipe`() {
        openPaidTray()
        composeRule.onNodeWithText("Send Invite to @bob?").assertIsDisplayed()
        composeRule.onNodeWithText("They aren’t in this group yet").assertIsDisplayed()
        composeRule.onNodeWithText("to start a chat", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("mention_invite_swipe").assertIsDisplayed()
        composeRule.onNodeWithTag("mention_invite_token").assertIsEnabled().performClick()
        verify(exactly = 1) { navigator.push(AppRoute.Sheets.TokenSelection(TokenPurpose.Select)) }
    }

    @Test fun `24 the token selector is shut while a payment is out`() {
        services.payGate = CompletableDeferred()
        openPaidTray()
        swipe()
        assertEquals(1, services.payments)
        composeRule.onNodeWithTag("mention_invite_token").assertIsNotEnabled().performClick()
        verify(exactly = 0) { navigator.push(any()) }
        composeRule.onNodeWithContentDescription("Close").assertIsNotEnabled()
        dragDown("Send Invite to @bob?")
        dismissByBack()
        assertTrue(offers.tray.value != null)
    }

    @Test fun `a wallet with nothing to pay with draws no selector and keeps the swipe`() {
        services.token = null
        openPaidTray()
        composeRule.onNodeWithTag("mention_invite_token").assertDoesNotExist()
        composeRule.onNodeWithTag("mention_invite_swipe").assertIsDisplayed()
    }

    @Test fun `21 a payment with no answer leaves a status page and nothing to swipe`() {
        services.payResult = Result.failure(IllegalStateException("stream closed"))
        openPaidTray()
        swipe()
        composeRule.onNodeWithText("Payment Status Unknown").assertIsDisplayed()
        composeRule.onNodeWithText("Check Activity for the result").assertIsDisplayed()
        composeRule.onNodeWithTag("mention_invite_swipe").assertDoesNotExist()
    }

    /** Where "Try Again" is drawn on each frame after a refused payment. */
    private fun retryLabelPositions(): List<Float> {
        services.payResult = Result.failure(SubmitIntentError.Signature())
        openPaidTray()
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("mention_invite_swipe").performTouchInput { swipeRight() }
        val positions = mutableListOf<Float>()
        repeat(90) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onAllNodesWithText("Try Again", useUnmergedTree = true)
                .fetchSemanticsNodes()
                .firstOrNull()
                ?.let { positions += it.boundsInRoot.left }
        }
        return positions
    }

    @Test fun `a refused payment shakes and offers Try Again`() {
        val positions = retryLabelPositions()
        assertTrue(positions.isNotEmpty(), "Try Again never showed")
        assertTrue(positions.max() - positions.min() > 1f, "the track did not shake: $positions")
    }

    @Test fun `23 with reduced motion Try Again shows without a shake`() {
        animatorScale = 0f
        val positions = retryLabelPositions()
        assertTrue(positions.isNotEmpty(), "Try Again never showed")
        assertEquals(positions.min(), positions.max(), 1f)
    }
}
