package com.getcode.navigation.scenes

import android.view.View
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onRoot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.composeunstyled.SheetDetent
import com.getcode.theme.CodeTheme
import com.getcode.theme.DesignSystem
import com.getcode.theme.LocalSystemBarIcons
import com.getcode.theme.SystemBarIconsState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val CardTag = "tray-card"

/**
 * An in-window tray is modal to TalkBack and dismisses once: the screen behind it drops out of the
 * accessibility tree while it is up, it carries a dismiss action, and every close, however many
 * taps or catches, requests one dismissal.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h800dp")
// Compose computes what a layer covers with android.graphics.Region, which only works natively.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InWindowTraySheetTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var open by mutableStateOf(true)
    private var dismissals = 0
    private var locked = false
    private lateinit var view: View
    private lateinit var dispatcher: OnBackPressedDispatcher

    private fun showTray() {
        composeTestRule.setContent {
            view = LocalView.current
            dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            DesignSystem {
                Box(Modifier.fillMaxSize()) {
                    Text("Behind")
                    if (open) {
                        val state = rememberInWindowSheetState(isLocked = { locked })
                        InWindowTraySheet(state = state, onDismissRequest = { dismissals++; open = false }) {
                            Column(
                                Modifier.fillMaxWidth().height(240.dp).background(Color.Gray).testTag(CardTag),
                            ) {
                                Text("Card")
                                Text("X", Modifier.clickable { state.dismiss() })
                            }
                        }
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    @Test
    fun `the tray keys the navigation bar's icons to its own appearance while it is up`() {
        var themeDark = false
        lateinit var icons: SystemBarIconsState
        composeTestRule.setContent {
            DesignSystem {
                themeDark = CodeTheme.colors.isDark
                // The app's own appearance is the other one, so the tray's request shows.
                icons = remember { SystemBarIconsState(appIsDark = !themeDark) }
                CompositionLocalProvider(LocalSystemBarIcons provides icons) {
                    if (open) {
                        InWindowTraySheet(state = rememberInWindowSheetState(), onDismissRequest = {}) {
                            Box(Modifier.fillMaxWidth().height(240.dp))
                        }
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        assertEquals(themeDark, icons.lightNavigationBarIcons)
        assertEquals(!themeDark, icons.lightStatusBarIcons)

        open = false
        composeTestRule.waitForIdle()

        assertEquals(!themeDark, icons.lightNavigationBarIcons)
    }

    /** Whether TalkBack gets a node for [text]: none for one a modal layer covers. */
    private fun reachable(text: String): Boolean {
        shadowOf(view.context.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
        val id = composeTestRule.onNodeWithText(text).fetchSemanticsNode().id
        return view.accessibilityNodeProvider!!.createAccessibilityNodeInfo(id) != null
    }

    @Test
    fun `the screen behind the tray is out of TalkBack's reach while it is up, and back after`() {
        showTray()

        assertTrue(reachable("Card"))
        assertFalse(reachable("Behind"))

        composeTestRule.onNodeWithText("X").performClick()
        composeTestRule.waitForIdle()

        assertFalse(open)
        assertTrue(reachable("Behind"))
    }

    @Test
    fun `the scrim is no TalkBack stop`() {
        showTray()

        composeTestRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick) and
            SemanticsMatcher.keyNotDefined(SemanticsProperties.Text)).assertDoesNotExist()
    }

    @Test
    fun `the card carries a dismiss action that closes it once`() {
        showTray()

        composeTestRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
            .performSemanticsAction(SemanticsActions.Dismiss)
        composeTestRule.waitForIdle()

        assertEquals(1, dismissals)
    }

    @Test
    fun `a double tap on the X dismisses once`() {
        showTray()
        composeTestRule.mainClock.autoAdvance = false

        composeTestRule.onNodeWithText("X").performClick()
        composeTestRule.mainClock.advanceTimeByFrame()
        composeTestRule.onNodeWithText("X").performClick()
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()

        assertEquals(1, dismissals)
    }

    @Test
    fun `the X then the dismiss action dismiss once`() {
        showTray()
        composeTestRule.mainClock.autoAdvance = false

        composeTestRule.onNodeWithText("X").performClick()
        composeTestRule.mainClock.advanceTimeByFrame()
        composeTestRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
            .performSemanticsAction(SemanticsActions.Dismiss)
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()

        assertEquals(1, dismissals)
    }

    @Test
    fun `a catch while the X closes the card can't stop it, and it dismisses once`() {
        showTray()
        composeTestRule.mainClock.autoAdvance = false

        composeTestRule.onNodeWithText("X").performClick()
        composeTestRule.mainClock.advanceTimeBy(48)
        composeTestRule.onNodeWithTag(CardTag).performTouchInput {
            down(Offset(centerX, 20f))
            moveBy(Offset(0f, -40f))
            moveBy(Offset(0f, -40f))
            up()
        }
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()

        assertEquals(1, dismissals)
        assertFalse(open)
    }

    @Test
    fun `a card caught after a drag down stays open, and a later close dismisses once`() {
        showTray()

        composeTestRule.onNodeWithTag(CardTag).performTouchInput {
            down(Offset(centerX, 20f))
            moveBy(Offset(0f, 60f))
            moveBy(Offset(0f, -60f))
            up()
        }
        composeTestRule.waitForIdle()

        assertEquals(0, dismissals)
        composeTestRule.onNodeWithTag(CardTag).assertIsDisplayed()

        composeTestRule.onNodeWithText("X").performClick()
        composeTestRule.waitForIdle()

        assertEquals(1, dismissals)
    }

    private fun back(block: OnBackPressedDispatcher.() -> Unit) = composeTestRule.runOnUiThread { dispatcher.block() }

    private fun event(progress: Float) = BackEventCompat(0f, 0f, progress, BackEventCompat.EDGE_LEFT)

    private fun cardWidth() = composeTestRule.onNodeWithTag(CardTag).getBoundsInRoot().let { it.right - it.left }

    private fun settle() = composeTestRule.mainClock.advanceTimeBy(2_000)

    @Test
    fun `a back gesture draws the card in, springs it back when cancelled, and dismisses once committed`() {
        showTray()
        val whole = cardWidth()
        composeTestRule.mainClock.autoAdvance = false

        back { dispatchOnBackStarted(event(0f)) }
        back { dispatchOnBackProgressed(event(0.5f)) }
        settle()
        assertTrue(cardWidth() < whole, "drawn in to ${cardWidth()} from $whole")

        back { dispatchOnBackCancelled() }
        settle()
        assertEquals(whole, cardWidth())
        assertEquals(0, dismissals)

        back { dispatchOnBackStarted(event(0f)) }
        back { dispatchOnBackProgressed(event(0.5f)) }
        settle()
        back { onBackPressed() }
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()
        assertEquals(1, dismissals)
    }

    @Test
    fun `a back gesture on a locked card shows nothing and closes nothing`() {
        locked = true
        showTray()
        val whole = cardWidth()
        composeTestRule.mainClock.autoAdvance = false

        back { dispatchOnBackStarted(event(0f)) }
        back { dispatchOnBackProgressed(event(0.5f)) }
        settle()
        assertEquals(whole, cardWidth())
        back { onBackPressed() }
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()

        assertEquals(0, dismissals)
        composeTestRule.onNodeWithText("Card").assertIsDisplayed()
    }

    @Test
    fun `a cycle cut short on its way down by another move of the sheet still brings the next card up`() {
        var label by mutableStateOf("first")
        var cycleEnded = false
        lateinit var state: InWindowSheetState
        lateinit var scope: CoroutineScope
        composeTestRule.setContent {
            DesignSystem {
                state = rememberInWindowSheetState()
                scope = rememberCoroutineScope()
                InWindowTraySheet(state = state, onDismissRequest = { dismissals++ }) {
                    Box(Modifier.fillMaxWidth().height(240.dp).background(Color.Gray).testTag(CardTag)) {
                        Text(label)
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        val root = composeTestRule.onRoot().getBoundsInRoot()

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.runOnIdle {
            scope.launch {
                try {
                    state.cycle { label = "second" }
                } finally {
                    cycleEnded = true
                }
            }
        }
        composeTestRule.mainClock.advanceTimeBy(48)
        composeTestRule.runOnIdle { scope.launch { state.sheet.animateTo(state.wrapContent.detent) } }
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitUntil(5_000) { cycleEnded }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("second").assertExists()
        assertEquals(root.bottom, composeTestRule.onNodeWithTag(CardTag).getBoundsInRoot().bottom)
        assertEquals(0, dismissals)
    }

    @Test
    fun `a hide that cuts a cycle short leaves the sheet down`() {
        var cycleEnded = false
        lateinit var state: InWindowSheetState
        lateinit var scope: CoroutineScope
        composeTestRule.setContent {
            DesignSystem {
                state = rememberInWindowSheetState()
                scope = rememberCoroutineScope()
                InWindowTraySheet(state = state, onDismissRequest = { dismissals++ }) {
                    Box(Modifier.fillMaxWidth().height(240.dp).background(Color.Gray).testTag(CardTag))
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.runOnIdle {
            scope.launch {
                try {
                    state.cycle {}
                } finally {
                    cycleEnded = true
                }
            }
        }
        composeTestRule.mainClock.advanceTimeBy(48)
        composeTestRule.runOnIdle { scope.launch { state.hide() } }
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitUntil(5_000) { cycleEnded }
        composeTestRule.waitForIdle()

        // Once the sheet is hidden the card reads its resting bounds again (a plain hide does too),
        // so read the sheet.
        composeTestRule.runOnIdle {
            assertEquals(SheetDetent.Hidden, state.sheet.currentDetent, "the sheet rose again after the hide")
            assertTrue(state.sheet.isIdle)
        }
        assertEquals(0, dismissals)
    }
}
