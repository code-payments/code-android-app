package com.getcode.ui.components

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A tab home's title is large on the 16dp keyline while its list is at the top, shrinks with the
 * scroll position into a small title centred in the controls' row, and opens again at the top. The
 * actions hold still throughout. Each step replays a finger's drag on a real list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-mdpi")
class LargeTitleTopAppBarTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var behavior: TopAppBarScrollBehavior

    private lateinit var list: LazyListState

    /** [barTakesScroll] false draws a bar that ignores the behavior, as a careless caller might. */
    private fun setBar(barTakesScroll: Boolean = true) {
        composeRule.setContent {
            DesignSystem {
                val scroll = rememberLargeTitleScrollBehavior()
                behavior = scroll
                Column(Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection)) {
                    LargeTitleTopAppBar(
                        title = "Groups",
                        scrollBehavior = scroll.takeIf { barTakesScroll },
                        titleTestTag = TITLE,
                        actions = { Box(Modifier.size(48.dp).testTag(ACTION)) },
                    )
                    list = rememberLazyListState()
                    LazyColumn(Modifier.fillMaxWidth().testTag(LIST), state = list) {
                        items(60) { BasicText("Row $it", Modifier.fillMaxWidth().height(56.dp)) }
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    /** Drags a finger up the list by [dy] and holds it, so no fling or settle follows. */
    private fun dragUp(dy: Float) {
        composeRule.onNodeWithTag(LIST).performTouchInput {
            down(center)
            // Past the touch slop first, so the whole of [dy] reaches the scroll.
            moveBy(androidx.compose.ui.geometry.Offset(0f, -viewConfiguration.touchSlop - 1f))
            repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(0f, -dy / 10f)) }
        }
        composeRule.waitForIdle()
    }

    private fun release() {
        composeRule.onNodeWithTag(LIST).performTouchInput { up() }
        composeRule.waitForIdle()
    }

    private fun titleBounds() = composeRule.onNodeWithTag(TITLE).getUnclippedBoundsInRoot()
    private fun titleFontSize(): Float {
        val results = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithTag(TITLE).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single().layoutInput.style.fontSize.value
    }

    private fun actionLeft() = composeRule.onNodeWithTag(ACTION).getUnclippedBoundsInRoot().left

    private fun assertNear(expected: Dp, actual: Dp, what: String) =
        assertTrue(abs((expected - actual).value) < 1f, "$what: expected $expected, was $actual")

    @Test
    fun `at the top the title is large on the keyline`() {
        setBar()
        val title = titleBounds()
        assertNear(16.dp, title.left, "open title's start")
        assertEquals(0f, behavior.state.collapsedFraction + 0f)
    }

    @Test
    fun `the title follows the scroll position part-way`() {
        setBar()
        dragUp(30f)
        val fraction = behavior.state.collapsedFraction
        assertTrue(fraction > 0f && fraction < 1f, "collapsed fraction mid-drag was $fraction")
        release()
    }

    @Test
    fun `scrolled, the title is small and centred and the actions hold still`() {
        setBar()
        val actionAtTop = actionLeft()
        val openSize = titleFontSize()

        dragUp(400f)
        release()

        assertEquals(1f, behavior.state.collapsedFraction)
        val title = titleBounds()
        val centre = (title.left + title.right) / 2
        assertNear(200.dp, centre, "collapsed title's centre")
        val size = titleFontSize()
        assertTrue(size < openSize, "collapsed title ${size}sp vs open ${openSize}sp")
        assertNear(actionAtTop, actionLeft(), "action's start")
    }

    @Test
    fun `back at the top the title opens on the keyline again`() {
        setBar()
        dragUp(400f)
        release()
        composeRule.onNodeWithTag(LIST).performTouchInput { swipeDown(startY = top + 10f, endY = bottom) }
        composeRule.onNodeWithTag(LIST).performTouchInput { swipeDown(startY = top + 10f, endY = bottom) }
        composeRule.waitForIdle()

        assertEquals(0f, behavior.state.collapsedFraction + 0f)
        assertNear(16.dp, titleBounds().left, "open title's start")
    }

    @Test
    fun `a bar that ignores the behavior leaves every scroll to the list`() {
        setBar(barTakesScroll = false)
        dragUp(100f)
        release()

        assertTrue(list.firstVisibleItemScrollOffset > 0 || list.firstVisibleItemIndex > 0, "the list did not scroll")
        assertEquals(0f, behavior.state.heightOffset + 0f)
    }

    private companion object {
        const val TITLE = "title"
        const val ACTION = "action"
        const val LIST = "list"
    }
}
