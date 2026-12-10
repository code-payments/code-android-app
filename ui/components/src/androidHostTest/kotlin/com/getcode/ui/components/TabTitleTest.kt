package com.getcode.ui.components

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A tab home's large title is the list's first row: at the top it sits under the bar's row, on the
 * 16dp keyline, where and as large as M3's large flexible bar draws its open title (code/cash's
 * LargeTitleTopAppBar); scrolled, it leaves with the list while the action holds still, and nothing
 * takes its place; back at the top it is where it started.
 *
 * The harness is laid out as the tabs are: the list runs under the bar, padded by the bar's height,
 * and after the title come the chat list's two rows that are empty unless there is a notice or an
 * archive. Each step replays a finger on the list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-mdpi")
// Native graphics, so text measures at its real width.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TabTitleTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var list: LazyListState

    private fun setTab(title: String = "Groups", m3: Boolean = false) {
        composeRule.setContent {
            DesignSystem {
                list = rememberLazyListState()
                var barHeight by remember { mutableIntStateOf(0) }
                val top = with(LocalDensity.current) { barHeight.toDp() }
                Box(Modifier.fillMaxSize()) {
                    // code/cash's tab bar, open, drawn over the same root for comparison.
                    if (m3) M3OpenTitle(title)
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().testTag(LIST),
                        state = list,
                        contentPadding = PaddingValues(top = top),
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
            index < LEADING_ROWS -> TabTitleDefaults.TitleRowHeight.value
            else -> TabTitleDefaults.TitleRowHeight.value + (index - LEADING_ROWS) * ROW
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
    fun `at the top the title is on the keyline, under the bar's row`() {
        setTab()
        val title = title()
        assertNear(16.dp, title.left, "title's start")
        assertNear(bar().bottom, title.top, "title's top against the bar's bottom")
        assertTrue(title.top >= action().bottom, "title starts at ${title.top}, action ends at ${action().bottom}")
    }

    /**
     * code/cash titles its tabs with M3's LargeFlexibleTopAppBar. Open, that bar's title must land
     * where this one rests, at the same size: drawn over the same root, the two match.
     */
    @Test
    fun `at the top the title is where and as large as M3's open large flexible bar's`() {
        setTab(m3 = true)
        val m3 = composeRule.onNodeWithTag(M3_TITLE)
        val ours = composeRule.onNodeWithTag(TITLE)
        assertSame(m3.getBoundsInRoot(), ours.getBoundsInRoot(), "title")

        val m3Style = m3.textStyle()
        val ourStyle = ours.textStyle()
        assertEquals(36f, m3Style.fontSize.value, "M3's open title size, sp")
        assertEquals(m3Style.fontSize, ourStyle.fontSize, "font size")
        assertEquals(m3Style.lineHeight, ourStyle.lineHeight, "line height")
        assertEquals(m3Style.fontWeight, ourStyle.fontWeight, "weight")
        assertEquals(m3Style.lineHeightStyle, ourStyle.lineHeightStyle, "line height style")

        // The content under it starts where M3's bar ends.
        val firstRow = composeRule.onNodeWithText("Row 0").getBoundsInRoot()
        assertNear(composeRule.onNodeWithTag(M3_BAR).getBoundsInRoot().bottom, firstRow.top, "first row's top")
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
    fun `a long title ellipsizes on its own row, as M3's does`() {
        setTab(title = "Gruppen und Unterhaltungen mit sehr langem Titel", m3 = true)
        val title = title()
        assertSame(composeRule.onNodeWithTag(M3_TITLE).getBoundsInRoot(), title, "title")
        assertTrue(title.top >= action().bottom, "title starts at ${title.top}, action ends at ${action().bottom}")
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

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun M3OpenTitle(title: String) {
        LargeFlexibleTopAppBar(
            modifier = Modifier.testTag(M3_BAR),
            title = {
                // As code/cash's LargeTitleTopAppBar styles it.
                Text(
                    modifier = Modifier.testTag(M3_TITLE),
                    text = title,
                    style = LocalTextStyle.current.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            titleHorizontalAlignment = Alignment.Start,
            windowInsets = WindowInsets.statusBars,
        )
    }

    private fun SemanticsNodeInteraction.textStyle(): TextStyle {
        val layouts = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single().layoutInput.style
    }

    private companion object {
        const val M3_TITLE = "m3_title"
        const val M3_BAR = "m3_bar"
        const val TITLE = "title"
        const val ACTION = "action"
        const val BAR = "bar"
        const val LIST = "list"
        const val ROW = 56
        // The title, then the empty notice and archive rows.
        const val LEADING_ROWS = 3
    }
}
