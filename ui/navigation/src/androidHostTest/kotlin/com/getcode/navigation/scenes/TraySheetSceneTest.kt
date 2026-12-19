package com.getcode.navigation.scenes

import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import com.getcode.navigation.AppHome
import com.getcode.navigation.NavMetadataKeys
import com.getcode.navigation.Sheet
import com.getcode.navigation.TraySheet
import com.getcode.navigation.core.CodeNavigator
import com.getcode.navigation.core.EmptyCodeNavigator
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.navigation.metadata
import com.getcode.navigation.scrim.LocalScrimController
import com.getcode.navigation.scrim.ScrimController
import com.getcode.navigation.testNavigator
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

private data object DemoTray : Sheet, TraySheet

private const val CardTag = "tray-card"

/**
 * A route marked [TraySheet] draws its content as an edge-to-edge card on the screen's bottom edge,
 * on a sheet with no surface, dismissed by a tap on the scrim or a drag, never by a tap on it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h800dp")
class TraySheetSceneTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var backCount = 0

    private var view: View? = null

    private fun showTray(
        cardHeight: Dp = CardHeight,
        navigator: CodeNavigator = testNavigator(AppHome, DemoTray),
        card: @Composable () -> Unit = {
            Box(Modifier.fillMaxWidth().height(cardHeight).background(Color.Gray).testTag(CardTag))
        },
    ) {
        backCount = 0
        val baseEntry = NavEntry<NavKey>(key = AppHome) { Box(Modifier.fillMaxSize()) }
        val trayEntry = NavEntry<NavKey>(key = DemoTray) { card() }
        val scene = ModalBottomSheetScene(
            key = DemoTray,
            previousEntries = listOf(baseEntry),
            overlaidEntries = listOf(baseEntry),
            entry = trayEntry,
            sheetProperties = BottomSheetProperties(),
            onBack = { backCount++ },
            metadata = DemoTray::class.metadata(),
            navResultStore = EmptyCodeNavigator.resultStore,
            lastNavKey = { AppHome },
        )
        composeTestRule.setContent {
            view = LocalView.current
            DesignSystem {
                CompositionLocalProvider(
                    LocalCodeNavigator provides navigator,
                    LocalScrimController provides ScrimController(),
                ) {
                    // What NavDisplay draws beneath an overlay scene.
                    Box(Modifier.fillMaxSize()) {
                        Text("Behind")
                        scene.content()
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    @Test
    fun `the marker sets the tray key`() {
        assertEquals(true, DemoTray::class.metadata()[NavMetadataKeys.IsTraySheet.key])
    }

    @Test
    fun `the card runs edge to edge on the screen's bottom edge`() {
        showTray()

        val root = composeTestRule.onRoot().getBoundsInRoot()
        val card = composeTestRule.onNodeWithTag(CardTag).getBoundsInRoot()
        assertEquals(root.left, card.left)
        assertEquals(root.right, card.right)
        assertEquals(root.bottom, card.bottom)
        assertEquals(CardHeight, card.bottom - card.top)
    }

    @Test
    fun `a tap on the card does not dismiss it`() {
        showTray()

        composeTestRule.onNodeWithTag(CardTag).performClick()
        composeTestRule.waitForIdle()

        assertEquals(0, backCount)
    }

    @Test
    fun `a tap above the card dismisses it`() {
        showTray()

        // On the scrim: the card runs edge to edge, so nothing of the sheet shows beside it.
        composeTestRule.onNodeWithTag(CardTag).performTouchInput {
            click(Offset(centerX, -4.dp.toPx()))
        }
        composeTestRule.waitForIdle()

        assertEquals(1, backCount)
    }

    @Test
    fun `dragging the card down dismisses it`() {
        showTray()

        composeTestRule.onNodeWithTag(CardTag).performTouchInput { swipeDown() }
        composeTestRule.waitForIdle()

        assertEquals(1, backCount)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Compose finds what a layer covers with Region.
    fun `the screen beneath a tray is out of TalkBack's reach`() {
        showTray()
        val manager = view!!.context.getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(true)

        val provider = view!!.accessibilityNodeProvider!!
        val behind = composeTestRule.onNodeWithText("Behind").fetchSemanticsNode().id
        val card = composeTestRule.onNodeWithTag(CardTag).fetchSemanticsNode().id
        assertNull(provider.createAccessibilityNodeInfo(behind))
        assertNotNull(provider.createAccessibilityNodeInfo(card))
    }

    @Test
    fun `the card's dismiss action pops the tray once, however often it is asked`() {
        showTray()
        composeTestRule.mainClock.autoAdvance = false

        val card = composeTestRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
        card.performSemanticsAction(SemanticsActions.Dismiss)
        composeTestRule.mainClock.advanceTimeByFrame()
        card.performSemanticsAction(SemanticsActions.Dismiss)
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()

        assertEquals(1, backCount)
    }

    @Test
    fun `a tap on the card while it closes neither stops it nor pops it twice`() {
        showTray()
        composeTestRule.mainClock.autoAdvance = false

        composeTestRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
            .performSemanticsAction(SemanticsActions.Dismiss)
        composeTestRule.mainClock.advanceTimeBy(48)
        composeTestRule.onNodeWithTag(CardTag).performClick()
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()

        assertEquals(1, backCount)
    }

    @Test
    fun `with the keyboard up a tall card stops the top inset below the top`() {
        showTray(cardHeight = 760.dp)
        val keyboard = 300.dp
        val keyboardPx = with(composeTestRule.density) { keyboard.roundToPx() }

        composeTestRule.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(
                view!!,
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboardPx))
                    .setVisible(WindowInsetsCompat.Type.ime(), true)
                    .build(),
            )
        }
        composeTestRule.waitForIdle()

        val root = composeTestRule.onRoot().getBoundsInRoot()
        val card = composeTestRule.onNodeWithTag(CardTag).getBoundsInRoot()
        assertEquals(root.bottom - keyboard, card.bottom)
        assertEquals(TraySheetDefaults.TopInset, card.top)
    }

    @Test
    fun `the card's cap leaves the top inset below the status bar, above the keyboard`() {
        assertEquals(
            800 - 24 - 300 - 8,
            trayCardMaxHeight(
                containerHeight = 800,
                statusBarsTop = 24,
                keyboardLift = 300,
                topInset = 8,
            ),
        )
        assertEquals(0, trayCardMaxHeight(100, 24, 300, 8))
    }

    @Test
    fun `the cap takes the larger end of a moving keyboard, and none for a card that fits itself`() {
        val showing = FixedKeyboard(sourceLift = 0, targetLift = 300, lift = 40)
        assertEquals(300, showing.cappedLift())
        val hiding = FixedKeyboard(sourceLift = 300, targetLift = 0, lift = 260)
        assertEquals(300, hiding.cappedLift())

        showing.fitsItself = true
        assertEquals(0, showing.cappedLift())
    }

    private class FixedKeyboard(
        override val sourceLift: Int,
        override val targetLift: Int,
        override val lift: Int,
    ) : TraySheetKeyboard {
        override var fitsItself: Boolean = false
        override val expectedLift: Int = 0
        override var anticipatedLift: () -> Int = { 0 }
    }

    @Test
    fun `a cycle takes the card off screen, swaps it while hidden, and brings the next one up`() {
        var label by mutableStateOf("first")
        var cardTop = Float.NaN
        var topAtSwap = Float.NaN
        var cycleDone = false
        lateinit var startCycle: () -> Unit
        showTray {
            val cycle = assertNotNull(LocalTraySheetCycle.current)
            // A tray mid-send holds the lock; the cycle is the tray's own close and runs through it.
            val lock = LocalTraySheetDismissLock.current
            val scope = rememberCoroutineScope()
            startCycle = {
                lock?.invoke(true)
                scope.launch {
                    cycle {
                        topAtSwap = cardTop
                        label = "second"
                        lock?.invoke(false)
                    }
                    cycleDone = true
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(if (label == "first") CardHeight else NextCardHeight)
                    .background(Color.Gray)
                    .testTag(CardTag)
                    .onGloballyPositioned { cardTop = it.positionInRoot().y },
            ) { Text(label) }
        }
        val root = composeTestRule.onRoot().getBoundsInRoot()

        composeTestRule.runOnIdle { startCycle() }
        composeTestRule.waitUntil(5_000) { cycleDone }
        composeTestRule.waitForIdle()

        val rootBottomPx = with(composeTestRule.density) { root.bottom.toPx() }
        assert(topAtSwap >= rootBottomPx - 1f) { "Swapped at top $topAtSwap, above the screen's bottom $rootBottomPx" }
        val card = composeTestRule.onNodeWithTag(CardTag).getBoundsInRoot()
        assertEquals(root.bottom, card.bottom)
        assertEquals(NextCardHeight, card.bottom - card.top)
        composeTestRule.onNodeWithText("second").assertExists()
        assertEquals(0, backCount)
    }

    @Test
    fun `a dismiss asked for mid-cycle neither pops the tray nor stops the next one coming up`() {
        var cycleDone = false
        lateinit var startCycle: () -> Unit
        lateinit var dismiss: () -> Unit
        showTray {
            val cycle = assertNotNull(LocalTraySheetCycle.current)
            dismiss = LocalBottomSheetDismissDispatcher.current
            val scope = rememberCoroutineScope()
            startCycle = { scope.launch { cycle {}; cycleDone = true } }
            Box(Modifier.fillMaxWidth().height(CardHeight).background(Color.Gray).testTag(CardTag))
        }
        val root = composeTestRule.onRoot().getBoundsInRoot()

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.runOnIdle { startCycle() }
        composeTestRule.mainClock.advanceTimeBy(48)
        composeTestRule.runOnIdle { dismiss() }
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitUntil(5_000) { cycleDone }
        composeTestRule.waitForIdle()

        assertEquals(0, backCount)
        assertEquals(root.bottom, composeTestRule.onNodeWithTag(CardTag).getBoundsInRoot().bottom)
    }

    @Test
    fun `the card's dismiss action reports that it did nothing mid-cycle`() {
        var cycleDone = false
        lateinit var startCycle: () -> Unit
        showTray {
            val cycle = assertNotNull(LocalTraySheetCycle.current)
            val scope = rememberCoroutineScope()
            startCycle = { scope.launch { cycle {}; cycleDone = true } }
            Box(Modifier.fillMaxWidth().height(CardHeight).background(Color.Gray).testTag(CardTag))
        }

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.runOnIdle { startCycle() }
        composeTestRule.mainClock.advanceTimeBy(48)
        val dismissAction = composeTestRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
            .fetchSemanticsNode().config[SemanticsActions.Dismiss].action!!
        var handled: Boolean? = null
        composeTestRule.runOnUiThread { handled = dismissAction() }
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitUntil(5_000) { cycleDone }
        composeTestRule.waitForIdle()

        assertEquals(false, handled, "TalkBack was told a swallowed dismiss went through")
        assertEquals(0, backCount)
    }

    @Test
    fun `a cycle cut short on its way down by the sheet presenting again still brings the next card up`() {
        val navigator = testNavigator(AppHome, DemoTray)
        var label by mutableStateOf("first")
        var cycleEnded = false
        lateinit var startCycle: () -> Unit
        showTray(navigator = navigator) {
            val cycle = assertNotNull(LocalTraySheetCycle.current)
            val scope = rememberCoroutineScope()
            startCycle = {
                scope.launch {
                    try {
                        cycle { label = "second" }
                    } finally {
                        cycleEnded = true
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(CardHeight).background(Color.Gray).testTag(CardTag)) {
                Text(label)
            }
        }
        val root = composeTestRule.onRoot().getBoundsInRoot()

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.runOnIdle { startCycle() }
        composeTestRule.mainClock.advanceTimeBy(48)
        // The host re-presents the sheet (a same-route replace), animating it back to rest mid-descent.
        composeTestRule.runOnIdle { navigator.sheetGeneration++ }
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitUntil(5_000) { cycleEnded }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("second").assertExists()
        assertEquals(root.bottom, composeTestRule.onNodeWithTag(CardTag).getBoundsInRoot().bottom)
        assertEquals(0, backCount)
    }

    private companion object {
        val CardHeight = 240.dp
        val NextCardHeight = 320.dp
    }
}
