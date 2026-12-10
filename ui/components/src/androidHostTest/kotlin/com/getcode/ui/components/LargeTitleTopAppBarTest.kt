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
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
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
 * A tab home's title sits in one row with its actions: large on the 16dp keyline while the list is
 * at its top, shrinking with the scroll position into a small title centred in the same row, and
 * large again whenever the list is back at its top. The row's height and the actions hold still.
 *
 * The harness is laid out as the tabs are: the list runs under the bar, padded by the bar's height,
 * and starts with the chat list's two rows that are empty unless there is a notice or an archive.
 * Each step replays a finger on the list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-mdpi")
// Native graphics, so text measures at its real width.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LargeTitleTopAppBarTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var list: LazyListState

    private fun setBar(title: String = "Groups") {
        composeRule.setContent {
            DesignSystem {
                list = rememberLazyListState()
                var barHeight by remember { mutableIntStateOf(0) }
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().testTag(LIST),
                        state = list,
                        contentPadding = PaddingValues(top = with(LocalDensity.current) { barHeight.toDp() }),
                    ) {
                        item(key = "notice") { Box(Modifier) }
                        item(key = "archived") { Box(Modifier) }
                        items(60) { BasicText("Row $it", Modifier.fillMaxWidth().height(ROW.dp)) }
                    }
                    LargeTitleTopAppBar(
                        title = title,
                        modifier = Modifier.testTag(BAR).onSizeChanged { barHeight = it.height },
                        collapsedFraction = rememberLargeTitleCollapse(list),
                        titleTestTag = TITLE,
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
        val rowsAbove = (list.firstVisibleItemIndex - LEADING_ROWS).coerceAtLeast(0)
        return rowsAbove * ROW + list.firstVisibleItemScrollOffset + 0f
    }

    private fun title() = composeRule.onNodeWithTag(TITLE).getBoundsInRoot()
    private fun action() = composeRule.onNodeWithTag(ACTION).getBoundsInRoot()
    private fun bar() = composeRule.onNodeWithTag(BAR).getBoundsInRoot()
    private fun DpRect.centreX() = (left + right) / 2
    private fun DpRect.centreY() = (top + bottom) / 2

    private fun assertNear(expected: Dp, actual: Dp, what: String) =
        assertTrue(abs((expected - actual).value) < 1f, "$what: expected $expected, was $actual")

    @Test
    fun `at the top the title is large on the keyline, in the actions' row`() {
        setBar()
        val title = title()
        assertNear(16.dp, title.left, "open title's start")
        assertNear(action().centreY(), title.centreY(), "title's centre against the action's")
        assertTrue(title.height > 28.dp, "open title is ${title.height} tall")
    }

    @Test
    fun `the title shrinks part-way with the scroll and the row holds still`() {
        setBar()
        val open = title()
        val barAtTop = bar()

        stroke(-LargeTitleCollapseDistance.value / 2, lift = false)

        val title = title()
        assertTrue(title.left > open.left + 1.dp && title.left < 150.dp, "mid-scroll title start ${title.left}")
        assertTrue(title.height < open.height && title.height > open.height * 0.8f, "mid-scroll title ${title.height}")
        assertNear(barAtTop.height, bar().height, "bar's height")
        assertNear(action().centreY(), title.centreY(), "title's centre against the action's")
        composeRule.onNodeWithTag(LIST).performTouchInput { up() }
    }

    @Test
    fun `scrolled, the title is small and centred and the actions hold still`() {
        setBar()
        val open = title()
        val actionAtTop = action()
        val barAtTop = bar()

        stroke(-400f)

        val title = title()
        assertNear(200.dp, title.centreX(), "collapsed title's centre")
        assertNear(open.height * (22f / 28f), title.height, "collapsed title's height")
        assertNear(actionAtTop.left, action().left, "action's start")
        assertNear(actionAtTop.top, action().top, "action's top")
        assertNear(barAtTop.height, bar().height, "bar's height")
        assertNear(action().centreY(), title.centreY(), "title's centre against the action's")
    }

    // Regression: M3's exit-until-collapsed bar opened only on scroll the list left over at its
    // top, so a stroke that stopped as the list got there left the title collapsed.
    @Test
    fun `a stroke that stops exactly at the list's top opens the title`() {
        setBar()
        val open = title()
        stroke(-300f)
        stroke(scrolled())

        assertFalse(list.canScrollBackward, "precondition: the list is at its top")
        assertNear(open.left, title().left, "title's start")
        assertNear(open.height, title().height, "title's height")
    }

    @Test
    fun `flung back to the top, the title opens on the keyline`() {
        setBar()
        stroke(-400f)
        repeat(2) {
            composeRule.onNodeWithTag(LIST).performTouchInput { swipeDown(startY = top + 10f, endY = bottom) }
        }
        composeRule.waitForIdle()

        assertFalse(list.canScrollBackward, "precondition: the list is at its top")
        assertNear(16.dp, title().left, "open title's start")
    }

    @Test
    fun `a long title ellipsizes clear of the actions at every size`() {
        var fraction by mutableFloatStateOf(0f)
        composeRule.setContent {
            DesignSystem {
                LargeTitleTopAppBar(
                    title = "Gruppen und Unterhaltungen mit sehr langem Titel",
                    collapsedFraction = { fraction },
                    titleTestTag = TITLE,
                    actions = { Box(Modifier.size(48.dp).testTag(ACTION)) },
                )
            }
        }
        for (f in listOf(0f, 0.5f, 1f)) {
            fraction = f
            composeRule.waitForIdle()
            val title = title()
            val action = action()
            assertTrue(title.right <= action.left, "at $f the title ends at ${title.right}, action starts at ${action.left}")
            assertTrue(title.left >= 16.dp - 0.5.dp, "at $f the title starts at ${title.left}")
            if (f == 1f) {
                assertTrue(400.dp - title.right >= action.width, "collapsed title is off centre: ends at ${title.right}")
            }
        }
    }

    private companion object {
        const val TITLE = "title"
        const val ACTION = "action"
        const val BAR = "bar"
        const val LIST = "list"
        const val ROW = 56
        const val LEADING_ROWS = 2
    }
}
