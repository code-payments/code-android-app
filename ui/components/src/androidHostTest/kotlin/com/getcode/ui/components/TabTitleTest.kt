package com.getcode.ui.components

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A tab home's large title is the list's first row: at the top it sits in the bar's row, on the
 * 16dp keyline and centred on the pinned action; scrolled, it leaves with the list while the action
 * holds still, and nothing takes its place; back at the top it is where it started.
 *
 * The harness is laid out as the tabs are: the list runs under the bar, padded by the bar's height
 * less the title's row, and after the title come the chat list's two rows that are empty unless
 * there is a notice or an archive. Each step replays a finger on the list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-mdpi")
// Native graphics, so text measures at its real width.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TabTitleTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var list: LazyListState

    private fun setTab(title: String = "Groups") {
        composeRule.setContent {
            DesignSystem {
                list = rememberLazyListState()
                var barHeight by remember { mutableIntStateOf(0) }
                val top = with(LocalDensity.current) { barHeight.toDp() } - TabTitleDefaults.RowHeight
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().testTag(LIST),
                        state = list,
                        contentPadding = PaddingValues(top = top.coerceAtLeast(0.dp)),
                    ) {
                        item(key = "title") { TabLargeTitle(title = title, titleTestTag = TITLE) }
                        item(key = "notice") { Box(Modifier) }
                        item(key = "archived") { Box(Modifier) }
                        items(60) { BasicText("Row $it", Modifier.fillMaxWidth().height(ROW.dp)) }
                    }
                    TabTopAppBar(
                        modifier = Modifier.testTag(BAR).onSizeChanged { barHeight = it.height },
                        actions = { Box(Modifier.size(48.dp).testTag(ACTION)) },
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    /**
     * One finger on the list: down, past the touch slop, [dy] in small steps (negative scrolls into
     * the list), held still so no fling follows, then lifted unless [lift] is false.
     */
    private fun stroke(dy: Float, lift: Boolean = true) {
        composeRule.onNodeWithTag(LIST).performTouchInput {
            down(center)
            val sign = if (dy < 0) -1f else 1f
            moveBy(Offset(0f, sign * (viewConfiguration.touchSlop + 1f)))
            repeat(20) { moveBy(Offset(0f, dy / 20)) }
            repeat(10) {
                advanceEventTime(20)
                moveBy(Offset.Zero)
            }
            if (lift) up()
        }
        composeRule.waitForIdle()
    }

    /** How far the list has scrolled past its top, in pixels (mdpi: dp). */
    private fun scrolled(): Float {
        val index = list.firstVisibleItemIndex
        val above = when {
            index == 0 -> 0f
            index < LEADING_ROWS -> TabTitleDefaults.RowHeight.value
            else -> TabTitleDefaults.RowHeight.value + (index - LEADING_ROWS) * ROW
        }
        return above + list.firstVisibleItemScrollOffset
    }

    private fun title() = composeRule.onNodeWithTag(TITLE).getBoundsInRoot()
    private fun action() = composeRule.onNodeWithTag(ACTION).getBoundsInRoot()
    private fun bar() = composeRule.onNodeWithTag(BAR).getBoundsInRoot()
    private fun DpRect.centreY() = (top + bottom) / 2

    private fun assertNear(expected: Dp, actual: Dp, what: String) =
        assertTrue(abs((expected - actual).value) < 1f, "$what: expected $expected, was $actual")

    private fun assertSame(expected: DpRect, actual: DpRect, what: String) {
        assertNear(expected.left, actual.left, "$what's start")
        assertNear(expected.top, actual.top, "$what's top")
        assertNear(expected.right, actual.right, "$what's end")
        assertNear(expected.bottom, actual.bottom, "$what's bottom")
    }

    @Test
    fun `at the top the title is on the keyline, centred on the action`() {
        setTab()
        val title = title()
        assertNear(16.dp, title.left, "title's start")
        assertNear(action().centreY(), title.centreY(), "title's centre against the action's")
        assertTrue(title.right <= action().left, "title ends at ${title.right}, action starts at ${action().left}")
    }

    @Test
    fun `the row sits below the status bar and the action's circle is on the keyline`() {
        setTab()
        val action = action()
        // The harness has no status bar, so the row starts at TopSpace.
        assertNear(TabTitleDefaults.TopSpace + TabTitleDefaults.RowHeight / 2, action.centreY(), "action's centre")
        // A 48dp IconButton draws its 40dp circle 4dp in from its end.
        assertNear(16.dp, SCREEN_WIDTH - (action.right - 4.dp), "circle's inset from the screen's end")
    }

    @Test
    fun `part-way, the title moves with the list at its full size`() {
        setTab()
        val open = title()
        val actionAtTop = action()

        stroke(-32f, lift = false)

        // Bounds in root are clipped to the list, which starts at the screen's top here, so the
        // title's top is cut off once it passes under the edge: measure by its bottom.
        val title = title()
        val moved = open.bottom - title.bottom
        assertNear(scrolled().dp, moved, "title's travel against the list's")
        assertTrue(moved > 16.dp, "title moved only $moved")
        assertNear(open.left, title.left, "title's start")
        assertNear(open.right, title.right, "title's end")
        assertSame(actionAtTop, action(), "action")
        composeRule.onNodeWithTag(LIST).performTouchInput { up() }
    }

    @Test
    fun `scrolled, the title has left with the list and the action holds still`() {
        setTab()
        val actionAtTop = action()
        val barAtTop = bar()

        stroke(-400f)

        composeRule.onNodeWithTag(TITLE).assertDoesNotExist()
        assertSame(actionAtTop, action(), "action")
        assertSame(barAtTop, bar(), "bar")
    }

    @Test
    fun `a stroke that stops exactly at the list's top puts the title back`() {
        setTab()
        val open = title()
        stroke(-300f)
        stroke(scrolled())

        assertFalse(list.canScrollBackward, "precondition: the list is at its top")
        assertSame(open, title(), "title")
    }

    @Test
    fun `flung back to the top, the title is back on the keyline`() {
        setTab()
        val open = title()
        val actionAtTop = action()
        stroke(-400f)
        repeat(2) {
            composeRule.onNodeWithTag(LIST).performTouchInput { swipeDown(startY = top + 10f, endY = bottom) }
        }
        composeRule.waitForIdle()

        assertFalse(list.canScrollBackward, "precondition: the list is at its top")
        assertSame(open, title(), "title")
        assertSame(actionAtTop, action(), "action")
    }

    @Test
    fun `a long title ellipsizes clear of the action`() {
        setTab(title = "Gruppen und Unterhaltungen mit sehr langem Titel")
        val title = title()
        val action = action()
        assertTrue(title.right <= action.left, "title ends at ${title.right}, action starts at ${action.left}")
        assertNear(16.dp, title.left, "title's start")
    }

    @Test
    fun `inside a list's horizontal padding the title still lands on the keyline`() {
        composeRule.setContent {
            DesignSystem {
                LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp)) {
                    item {
                        TabLargeTitle(title = "Money", titleTestTag = TITLE, listHorizontalPadding = 20.dp)
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertNear(16.dp, title().left, "title's start")
    }

    private companion object {
        const val TITLE = "title"
        const val ACTION = "action"
        const val BAR = "bar"
        const val LIST = "list"
        const val ROW = 56
        val SCREEN_WIDTH = 400.dp
        // The title, then the empty notice and archive rows.
        const val LEADING_ROWS = 3
    }
}
