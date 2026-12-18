package com.flipcash.app.messenger.internal.screens.components

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.core.chat.ChatStep
import com.flipcash.app.messenger.internal.ChatSubject
import com.flipcash.app.messenger.internal.chatNothingOnTop
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.services.models.chat.ChatId
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w412dp-h800dp-mdpi")
class MoneyMenuTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val group = ChatSubject.Group(ChatId(byteArrayOf(3)), null, null, 0, null, true, isPrivate = true)
    private var count by mutableStateOf(0L)
    private var open by mutableStateOf(true)
    private var closed = false
    private val picks = mutableListOf<MoneyMenuAction>()
    private val request get() = compose.onNodeWithTag("money_menu_request")
    private val send get() = compose.onNodeWithTag("money_menu_send")
    private val panel get() = compose.onNodeWithTag("money_menu").fetchSemanticsNode().boundsInRoot

    private fun show(dark: Boolean = false, reduced: Boolean = false, typing: Boolean = false) {
        compose.setContent {
            FlipcashTheme(darkTheme = dark) {
                Box(Modifier.fillMaxSize()) {
                    if (typing) {
                        val focus = remember { FocusRequester() }
                        BasicTextField("", {}, Modifier.focusRequester(focus).testTag("input"))
                        LaunchedEffect(Unit) { focus.requestFocus() }
                    }
                    MoneyMenuOverlay(
                        anchor = Rect(330f, 500f, 380f, 550f),
                        isOpen = open,
                        dropInPlace = false,
                        keyboardUp = typing,
                        canSend = group.copy(memberCount = count).mayHaveOthers,
                        onDismiss = { open = false },
                        onClosed = { closed = true },
                        onPick = { picks += it },
                        reducedMotion = reduced,
                    )
                }
            }
        }
    }

    @Test
    fun lightMenuAnchorsAboveCashAndOffersRequestFirst() {
        show()
        assertEquals(Rect(140f, 344f, 380f, 484f), panel)
        request.assertTextEquals("Request").assertIsFocused()
        send.assertTextEquals("Send").assertIsEnabled()
        assertTrue(request.fetchSemanticsNode().boundsInRoot.bottom <= send.fetchSemanticsNode().boundsInRoot.top)
        request.performTouchInput { click() }
        assertEquals(listOf(MoneyMenuAction.Request), picks)
    }

    @Test
    fun darkMenuDisablesOnlySoloSendAndUpdatesWhenMembersArrive() {
        show(dark = true)
        send.assertIsEnabled()
        compose.runOnIdle { count = 1 }
        send.assertIsNotEnabled().performTouchInput { click() }
        request.assertIsEnabled()
        assertTrue(picks.isEmpty())
        compose.runOnIdle { count = 2 }
        send.assertIsEnabled().performTouchInput { click() }
        assertEquals(listOf(MoneyMenuAction.Send), picks)
    }

    @Test
    fun guardsEarlyTapAndReversesAnInterruptedDismissal() {
        compose.mainClock.autoAdvance = false
        show()
        compose.mainClock.advanceTimeBy(32)
        send.performTouchInput { click() }
        assertTrue(picks.isEmpty())
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { open = false }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(64)
        compose.runOnIdle { open = true }
        compose.mainClock.advanceTimeBy(500)
        send.performTouchInput { click() }
        assertEquals(listOf(MoneyMenuAction.Send), picks)
        assertFalse(closed)
    }

    @Test
    fun reducedMotionKeepsBoundsAndInputFocusAndAllowsImmediatePick() {
        compose.mainClock.autoAdvance = false
        show(reduced = true, typing = true)
        compose.mainClock.advanceTimeBy(32)
        compose.onNodeWithTag("input").assertIsFocused()
        val entering = panel
        request.performTouchInput { click() }
        assertEquals(listOf(MoneyMenuAction.Request), picks)
        compose.mainClock.advanceTimeBy(200)
        assertEquals(entering, panel)
        compose.runOnIdle { open = false }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(64)
        assertFalse(closed)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertTrue(closed)
    }

    @Test
    fun outsideAndBackDismissAndReleaseTheReceivedBill() {
        val route = AppRoute.Messaging.Chat(ChatIdentifier.ByChatId(group.chatId))
        show()
        assertFalse(chatNothingOnTop(route, ChatStep.Conversation, overlaysShowing = open))
        compose.onRoot().performTouchInput { click(topLeft + center / 4f) }
        compose.waitForIdle()
        assertTrue(chatNothingOnTop(route, ChatStep.Conversation, overlaysShowing = open))
        compose.runOnIdle { open = true }
        compose.waitForIdle()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertFalse(open)
    }
}
