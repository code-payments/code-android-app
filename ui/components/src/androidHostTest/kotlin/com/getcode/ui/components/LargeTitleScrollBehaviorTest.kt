package com.getcode.ui.components

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.TopAppBarState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.math.sign

/**
 * A tab home's large title collapses as its content scrolls in and comes back only at the content's
 * rest. The scrolling tests replay a finger's drag on a real list; the settle rules are checked on
 * the behavior directly.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-mdpi")
class LargeTitleScrollBehaviorTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var behavior: TopAppBarScrollBehavior
    private lateinit var list: LazyListState
    private var touchSlop = 0f

    private fun setList(initialIndex: Int = 0, isAtRest: ((LazyListState) -> Boolean)? = null) {
        composeRule.setContent {
            DesignSystem {
                val state = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
                list = state
                touchSlop = LocalViewConfiguration.current.touchSlop
                behavior = rememberLargeTitleScrollBehavior(
                    isAtRest = isAtRest?.let { rest -> { rest(state) } },
                )
                Column(Modifier.fillMaxSize().nestedScroll(behavior.nestedScrollConnection)) {
                    LargeTitleTopAppBar(title = "Chat", scrollBehavior = behavior)
                    LazyColumn(Modifier.fillMaxSize().testTag(LIST), state = state) {
                        items(60) { i ->
                            Box(Modifier.fillMaxWidth().height(ROW)) { BasicText("Row $i") }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    /**
     * A slow drag that scrolls [dy] px (positive pulls the content down), with no fling. The finger
     * travels the touch slop further, since the slop's worth of movement never reaches the scroll.
     */
    private fun drag(dy: Float) {
        val travel = dy + touchSlop * sign(dy)
        composeRule.onNodeWithTag(LIST).performTouchInput {
            val start = if (dy < 0) center.copy(y = bottom - 40f) else center.copy(y = top + 40f)
            down(start)
            val steps = 40
            repeat(steps) { moveBy(Offset(0f, travel / steps), delayMillis = 16) }
            // Holding still before lifting leaves no velocity to fling with.
            repeat(10) { moveBy(Offset.Zero, delayMillis = 16) }
            up()
        }
        composeRule.waitForIdle()
    }

    private val range: Float get() = -behavior.state.heightOffsetLimit

    @Test
    fun `a scroll into the list collapses the title before the list moves`() {
        setList()
        assertTrue(range > 0f, "the bar measured a collapse range")

        // Past halfway, so the release settles the rest of the way closed.
        drag(-range * 0.75f)

        assertEquals(0, list.firstVisibleItemIndex)
        assertEquals(0, list.firstVisibleItemScrollOffset)
        assertEquals(1f, behavior.state.collapsedFraction, 0.001f)
    }

    @Test
    fun `a short scroll settles the title back open`() {
        setList()

        drag(-range * 0.3f)

        assertEquals(0f, behavior.state.collapsedFraction, 0.001f)
    }

    @Test
    fun `the title stays collapsed until the list is back at its start`() {
        setList()
        drag(-(range + 600f))
        assertEquals(1f, behavior.state.collapsedFraction, 0.001f)
        assertTrue(list.firstVisibleItemIndex > 0)

        // Back up, but short of the top: still collapsed.
        drag(300f)
        assertEquals(1f, behavior.state.collapsedFraction, 0.001f)

        // All the way back and on: the title opens.
        drag(600f + range)
        assertEquals(0, list.firstVisibleItemIndex)
        assertEquals(0f, behavior.state.collapsedFraction, 0.001f)
    }

    /**
     * The chat list rests with row 1 at the top (its chips parked above). With that as its rest, the
     * title opens as the list reaches row 1, before any of row 0 shows.
     */
    @Test
    fun `with a rest below the start the title opens at the rest`() {
        val rowPx = ROW.value // mdpi: a dp is a pixel.
        setList(initialIndex = 1) { state ->
            state.firstVisibleItemIndex < 1 ||
                (state.firstVisibleItemIndex == 1 && state.firstVisibleItemScrollOffset == 0)
        }
        drag(-(range + 3 * rowPx))
        assertEquals(1f, behavior.state.collapsedFraction, 0.001f)

        // Back to row 1 and the title's range further: the title takes the extra, and the release
        // at rest opens it the rest of the way.
        drag(3 * rowPx + range)

        assertEquals(0f, behavior.state.collapsedFraction, 0.001f)
        // The rest is checked before each step of the drag moves the list, so the list can run past
        // row 1 by at most the one step that reached it; the chat list's chip reveal stops it exactly.
        val shownOfRow0 = if (list.firstVisibleItemIndex == 0) rowPx - list.firstVisibleItemScrollOffset else 0f
        assertTrue(shownOfRow0 <= 12f, "row 0 showed ${shownOfRow0}px")
    }

    // --- settling, on the behavior itself ---

    private fun behavior(offset: Float, atRest: Boolean? = null) = LargeTitleScrollBehavior(
        state = TopAppBarState(initialHeightOffsetLimit = -200f, initialHeightOffset = offset, initialContentOffset = 0f),
        snapAnimationSpec = null,
        flingAnimationSpec = null,
        isAtRest = { atRest },
    )

    @Test
    fun `a release past halfway settles collapsed, short of it settles open`() {
        assertEquals(-200f, behavior(-150f).settleTarget())
        assertEquals(0f, behavior(-50f).settleTarget())
    }

    @Test
    fun `a release at rest opens the title from anywhere`() {
        assertEquals(0f, behavior(-200f, atRest = true).settleTarget())
        assertEquals(0f, behavior(-150f, atRest = true).settleTarget())
    }

    @Test
    fun `a title already open or collapsed away from rest stays`() {
        assertNull(behavior(0f).settleTarget())
        assertNull(behavior(-200f).settleTarget())
        assertNull(behavior(0f, atRest = true).settleTarget())
    }

    @Test
    fun `before the bar is laid out the behavior takes no scroll`() {
        val unmeasured = LargeTitleScrollBehavior(
            state = TopAppBarState(-Float.MAX_VALUE, 0f, 0f),
            snapAnimationSpec = null,
            flingAnimationSpec = null,
            isAtRest = { null },
        )
        val consumed = unmeasured.nestedScrollConnection.onPreScroll(Offset(0f, -50f), NestedScrollSource.UserInput)
        assertEquals(Offset.Zero, consumed)
        assertEquals(0f, unmeasured.state.heightOffset)
    }

    @Test
    fun `a behavior that can't scroll leaves every scroll and release to the content`() {
        // A bar swapped out keeps its measured limit, so only the gate stops it.
        val gated = LargeTitleScrollBehavior(
            state = TopAppBarState(initialHeightOffsetLimit = -200f, initialHeightOffset = -80f, initialContentOffset = 0f),
            snapAnimationSpec = null,
            flingAnimationSpec = null,
            isAtRest = { true },
            canScroll = { false },
        )
        val connection = gated.nestedScrollConnection
        assertEquals(Offset.Zero, connection.onPreScroll(Offset(0f, -50f), NestedScrollSource.UserInput))
        assertEquals(Offset.Zero, connection.onPreScroll(Offset(0f, 50f), NestedScrollSource.UserInput))
        assertEquals(
            Offset.Zero,
            connection.onPostScroll(Offset.Zero, Offset(0f, 50f), NestedScrollSource.UserInput),
        )
        kotlinx.coroutines.runBlocking { connection.onPostFling(Velocity.Zero, Velocity.Zero) }
        assertEquals(-80f, gated.state.heightOffset)
    }

    private companion object {
        const val LIST = "list"
        val ROW = 60.dp
    }
}
