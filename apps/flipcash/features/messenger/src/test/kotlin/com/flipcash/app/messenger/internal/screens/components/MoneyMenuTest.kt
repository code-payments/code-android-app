package com.flipcash.app.messenger.internal.screens.components

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.lerp
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.core.chat.ChatStep
import com.flipcash.app.messenger.internal.ChatSubject
import com.flipcash.app.messenger.internal.chatNothingOnTop
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.services.models.chat.ChatId
import com.getcode.theme.CodeTheme
import com.getcode.theme.accentRoles
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w412dp-h800dp-mdpi")
class MoneyMenuTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val group = ChatSubject.Group(ChatId(byteArrayOf(3)), null, null, 0, null, true, isPrivate = true)
    private var count by mutableStateOf(0L)
    private var open by mutableStateOf(true)
    private var closed = false
    private var drop by mutableStateOf(false)
    private val button = Rect(330f, 500f, 380f, 550f)
    private val expanded = Rect(140f, 410f, 380f, 550f)
    private val picks = mutableListOf<MoneyMenuAction>()
    private val request get() = compose.onNodeWithTag("money_menu_request")
    private val send get() = compose.onNodeWithTag("money_menu_send")
    private val panel get() = compose.onNodeWithTag("money_menu").fetchSemanticsNode().boundsInRoot

    private fun show(
        dark: Boolean = false,
        reduced: Boolean = false,
        typing: Boolean = false,
        rtl: Boolean = false,
        fontScale: Float = 1f,
        drawCashUnderlay: Boolean = false,
    ) {
        compose.setContent {
            FlipcashTheme(darkTheme = dark) {
                Box(Modifier.fillMaxSize().background(CodeTheme.colors.backgroundMain)) {
                    if (drawCashUnderlay) {
                        // Match the fill under the circular clip so antialiasing can't mimic a border.
                        val fill = CodeTheme.accentRoles.container
                        Box(Modifier.fillMaxSize().drawBehind { drawRect(fill, button.topLeft, button.size) })
                    }
                    if (typing) {
                        val focus = remember { FocusRequester() }
                        BasicTextField("", {}, Modifier.focusRequester(focus).testTag("input"))
                        LaunchedEffect(Unit) { focus.requestFocus() }
                    }
                    CompositionLocalProvider(
                        LocalDensity provides Density(LocalDensity.current.density, fontScale),
                        LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                    ) {
                        MoneyMenuOverlay(
                            anchor = if (rtl) Rect(32f, 500f, 82f, 550f) else button,
                            cashSymbol = "$",
                            isOpen = open,
                            dropInPlace = drop,
                            keyboardUp = typing,
                            canSend = group.copy(memberCount = count).mayHaveOthers,
                            onDismiss = { open = false },
                            onReopen = { open = true },
                            onClosed = { closed = true },
                            onPick = { picks += it },
                            reducedMotion = reduced,
                        )
                    }
                }
            }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun outsideTapDismissesWithoutDimmingTheChatDuringEitherTransition() {
        compose.mainClock.autoAdvance = false
        show()
        fun outsidePixel() = compose.onRoot().captureToImage().toPixelMap()[32, 100]
        val chat = outsidePixel()
        compose.mainClock.advanceTimeBy(80)
        assertEquals(chat, outsidePixel())
        compose.mainClock.advanceTimeBy(500)
        assertEquals(expanded, panel)
        assertEquals(chat, outsidePixel())
        compose.onRoot().performTouchInput { click(topLeft + center / 4f) }
        compose.waitForIdle()
        assertFalse(open)
        compose.mainClock.advanceTimeUntil(500) { panel.width < expanded.width }
        assertTrue(panel.width > button.width, "Expected a closing frame, got $panel")
        assertEquals(chat, outsidePixel())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun collapsedDarkCashButtonHasACircularFill() {
        compose.mainClock.autoAdvance = false
        show(dark = true)
        assertEquals(button, panel)

        val pixels = compose.onRoot().captureToImage().toPixelMap()
        val left = button.left.toInt()
        val y = button.top.toInt() + 4
        val background = pixels[left - 4, y]
        assertNotEquals(background, pixels[button.center.x.toInt(), y])
        assertEquals(background, pixels[left + 4, y])
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun darkBorderAppearsOnTheMenuButNotTheCashButton() {
        compose.mainClock.autoAdvance = false
        show(dark = true, drawCashUnderlay = true)
        fun edgeContrast(): Float {
            val bounds = panel
            val pixels = compose.onRoot().captureToImage().toPixelMap()
            val x = bounds.center.x.toInt()
            val y = bounds.top.toInt()
            return pixels[x, y].red - pixels[x, y + 3].red
        }
        assertEquals(button, panel)
        assertEquals(0f, edgeContrast())
        compose.mainClock.advanceTimeBy(600)
        assertEquals(expanded, panel)
        assertTrue(edgeContrast() > 0f)
    }

    @Test
    fun lightMenuCoversCashAndOffersRequestFirst() {
        show()
        assertEquals(expanded, panel)
        request.assertTextEquals("Request").assertIsFocused()
        send.assertTextEquals("Send").assertIsEnabled()
        assertTrue(request.fetchSemanticsNode().boundsInRoot.bottom <= send.fetchSemanticsNode().boundsInRoot.top)
        request.performTouchInput { click() }
        assertEquals(listOf(MoneyMenuAction.Request), picks)
    }

    @Test
    fun largeTypeKeepsSingleLineLabelsAndRtlExpandsFromTheLeft() {
        show(rtl = true, fontScale = 2f)
        assertEquals(32f, panel.left)
        assertEquals(550f, panel.bottom)
        assertEquals(240f, panel.width)
        for (label in listOf("Request", "Send")) {
            val layouts = mutableListOf<TextLayoutResult>()
            val node = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
            assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) == true)
            assertEquals(1, layouts.single().lineCount)
        }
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
    fun growsFromCashAndClosesOntoItWithoutMovingTheTrailingEdge() {
        compose.mainClock.autoAdvance = false
        show(typing = true)
        fun frames(): List<Rect> = List(32) {
            compose.mainClock.advanceTimeByFrame()
            val frame = panel
            // Keep both rows inside the moving clip, including during dismissal when
            // the panel clears its descendants from the merged accessibility tree.
            if (frame.width > button.width) {
                for (action in MoneyMenuAction.entries) {
                    val row = compose.onNodeWithTag(action.tag, useUnmergedTree = true)
                        .fetchSemanticsNode().boundsInRoot
                    assertTrue(row.left > frame.left && row.top > frame.top &&
                        row.right < frame.right && row.bottom < frame.bottom && !row.isEmpty,
                        "$action clipped at $row in $frame")
                }
            }
            frame
        }.distinct()

        assertEquals(button, panel)
        val opening = frames()
        assertEquals(expanded, opening.last())
        compose.onNodeWithTag("input").assertIsFocused()

        compose.runOnIdle { open = false }
        compose.waitForIdle()
        val closing = frames()
        assertEquals(button, closing.last())
        for (motion in listOf(opening, closing.asReversed())) {
            assertTrue(motion.size > 3, "Expected intermediate frames: $motion")
            assertTrue(motion.all { it.bottomRight == button.bottomRight }, "Drifted off button: $motion")
            assertTrue(motion.zipWithNext().all { (a, b) -> a.width <= b.width && a.height <= b.height },
                "Reversed direction: $motion")
        }
        assertTrue(closed)
    }

    @Test
    fun droppingDuringExpansionFadesTheCurrentFrameWithoutJumpingToFullSize() {
        compose.mainClock.autoAdvance = false
        show(typing = true)
        compose.mainClock.advanceTimeBy(80)
        compose.runOnIdle {
            drop = true
            open = false
        }
        compose.mainClock.advanceTimeByFrame()
        val frozen = panel
        assertTrue(frozen.width > button.width && frozen.width < expanded.width)
        compose.mainClock.advanceTimeBy(64)
        assertEquals(frozen, panel)
        assertFalse(closed)
        compose.mainClock.advanceTimeBy(200)
        assertTrue(closed)
    }

    @Test
    fun guardsEarlyTapAndReversesAnInterruptedDismissal() {
        compose.mainClock.autoAdvance = false
        show()
        compose.mainClock.advanceTimeBy(32)
        compose.onRoot().performTouchInput { click(button.center) }
        assertTrue(picks.isEmpty())
        assertTrue(open)
        // Tap again just as the rows start fading in.
        compose.mainClock.advanceTimeUntil(500) { panel.width >= lerp(button.width, expanded.width, 0.6f) }
        send.performTouchInput { click() }
        assertTrue(picks.isEmpty())
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { open = false }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(64)
        compose.onRoot().performTouchInput { click(button.center) }
        assertTrue(open)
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
