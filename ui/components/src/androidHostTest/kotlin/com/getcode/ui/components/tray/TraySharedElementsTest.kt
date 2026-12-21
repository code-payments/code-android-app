package com.getcode.ui.components.tray

import android.content.Context
import android.provider.Settings
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.getcode.theme.DesignSystem
import com.getcode.theme.PredictiveBackEasing
import com.getcode.util.resources.AndroidSettingsHelper
import com.getcode.util.resources.LocalSystemSettings
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A part two pages share (`TrayStack(sharesElements = true)`) is drawn once, at its own size, moving
 * from where the outgoing page laid it out to where the incoming one does. With reduced motion, or
 * when a stack doesn't share, no page is handed the shared scope at all.
 *
 * Each page draws one red square, shared under one key, at a different place. The pixels say how many
 * squares are drawn and where.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp-xxhdpi")
class TraySharedElementsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private enum class Step { First, Second }

    private lateinit var flow: TrayFlow<Step>

    /** Whether each composition of a page was handed the shared scope. */
    private val handedScope = mutableListOf<Boolean>()

    @After
    fun animationsOn() = setAnimatorScale(1f)

    private fun show(sharesElements: Boolean = true) {
        composeRule.setContent {
            // The app's settings, as MainActivity provides them: the stub reads every animator scale as 1.
            CompositionLocalProvider(LocalSystemSettings provides AndroidSettingsHelper(composeRule.activity)) {
                DesignSystem {
                    flow = rememberTrayFlow(Step.First)
                    TrayStack(
                        flow = flow,
                        onClose = {},
                        sharesElements = sharesElements,
                        actions = { listOf(TrayAction("Next") { flow.push(Step.Second) }) },
                        headerTitle = { it.name },
                    ) { step ->
                        TrayPage(title = null) {
                            val shared = LocalTraySharedElements.current
                            handedScope += shared != null
                            val share = shared?.let { with(it) { Modifier.sharedText(SquareKey) } } ?: Modifier
                            Box(Modifier.fillMaxWidth().height(PageHeight)) {
                                Box(
                                    Modifier
                                        .offset(
                                            x = if (step == Step.First) 16.dp else 240.dp,
                                            y = if (step == Step.First) 8.dp else 120.dp,
                                        )
                                        .size(SquareSize)
                                        .testTag(SquareTag)
                                        .then(share)
                                        .background(Red),
                                )
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    /** The square's laid-out bounds, in root px: one node at rest. */
    private fun laidOut(): Rect {
        val nodes = composeRule.onAllNodesWithTag(SquareTag).fetchSemanticsNodes()
        assertEquals(1, nodes.size, "squares in the semantics tree at rest")
        return nodes.single().boundsInRoot
    }

    /** The red pixels drawn: how many, and the box around them, in root px. */
    private fun drawn(): Pair<Int, Rect?> {
        val map = composeRule.onRoot().captureToImage().toPixelMap()
        var count = 0
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        var right = Int.MIN_VALUE
        var bottom = Int.MIN_VALUE
        for (y in 0 until map.height) for (x in 0 until map.width) {
            val c = map[x, y]
            if (c.red > 0.8f && c.green < 0.25f && c.blue < 0.25f && c.alpha > 0.8f) {
                count++
                left = minOf(left, x); top = minOf(top, y); right = maxOf(right, x + 1); bottom = maxOf(bottom, y + 1)
            }
        }
        val box = if (count == 0) null else Rect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
        return count to box
    }

    private fun back(block: androidx.activity.OnBackPressedDispatcher.() -> Unit) {
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.block() }
    }

    private fun event(progress: Float) = BackEventCompat(0f, 0f, progress, BackEventCompat.EDGE_LEFT)

    @Test
    fun `a scrub back carries the square with the finger, drawn once, between where each page lays it out`() {
        show()
        val first = laidOut()
        composeRule.runOnUiThread { flow.push(Step.Second) }
        composeRule.waitForIdle()
        val second = laidOut()
        assertTrue(abs(first.center.x - second.center.x) > 100f, "the pages lay the square out apart")
        val area = (second.width * second.height).toInt()

        // A finger moving at a steady pace to halfway, a step a frame.
        composeRule.mainClock.autoAdvance = false
        back { dispatchOnBackStarted(event(0f)) }
        val xs = (1..20).map { i ->
            back { dispatchOnBackProgressed(event(i * 0.025f)) }
            composeRule.mainClock.advanceTimeByFrame()
            val (count, box) = drawn()
            assertEquals(area.toFloat(), count.toFloat(), area * 0.03f, "red pixels at progress ${i * 0.025f}")
            requireNotNull(box)
            assertEquals(second.width, box.width, 2f, "square's width at progress ${i * 0.025f}")
            assertEquals(second.height, box.height, 2f, "square's height at progress ${i * 0.025f}")
            box.center.x
        }
        assertEquals(xs.sortedDescending(), xs, "the square moves only toward the first page's")
        // Held halfway: the square sits where the page transition is, within the page slide's own lead.
        repeat(5) { composeRule.mainClock.advanceTimeByFrame() }
        val (_, held) = drawn()
        val fraction = PredictiveBackEasing.transform(0.5f)
        val expected = second.center + (first.center - second.center) * fraction
        requireNotNull(held)
        assertEquals(expected.x, held.center.x, abs(first.center.x - second.center.x) * 0.02f, "square's x held halfway")
        assertEquals(expected.y, held.center.y, abs(first.center.y - second.center.y) * 0.02f + 1f, "square's y held halfway")

        // Let go: the square lands where the first page lays it out.
        back { onBackPressed() }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals(first, laidOut())
        val (_, landed) = drawn()
        assertEquals(first.center.x, requireNotNull(landed).center.x, 1f, "square's x at rest")
    }

    @Test
    fun `every frame of a step draws the square once, at its size, on its way across`() {
        show()
        val first = laidOut()
        composeRule.mainClock.autoAdvance = false
        handedScope.clear()
        composeRule.runOnUiThread { flow.push(Step.Second) }
        val frames = (1..30).map {
            composeRule.mainClock.advanceTimeByFrame()
            drawn()
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        val second = laidOut()

        val area = (first.width * first.height).toInt()
        frames.forEachIndexed { i, (count, box) ->
            assertEquals(area.toFloat(), count.toFloat(), area * 0.03f, "red pixels on frame ${i + 1}")
            requireNotNull(box)
            assertEquals(first.width, box.width, 2f, "square's width on frame ${i + 1}")
            assertEquals(first.height, box.height, 2f, "square's height on frame ${i + 1}")
        }
        val xs = frames.map { it.second!!.center.x }
        val between = xs.filter { it > first.center.x + 4f && it < second.center.x - 4f }
        assertTrue(between.size >= 3, "frames with the square on its way across: $xs")
        // On the spatial spring: one way until it first reaches the other page's square, then a
        // settle no further past it than the spring's overshoot.
        val arrives = xs.indexOfFirst { it >= second.center.x }
        assertTrue(arrives > 0, "the square reaches the second page's: $xs")
        assertEquals(xs.take(arrives + 1).sorted(), xs.take(arrives + 1), "the square moves one way on its way across")
        assertTrue(xs.all { it <= second.center.x + OvershootPx }, "the square settles within the spring's overshoot: $xs")
        val (_, landed) = drawn()
        assertEquals(second.center.x, requireNotNull(landed).center.x, 1f, "square's x at rest")
        assertTrue(handedScope.any { it }, "a page was handed the shared scope during the step")
    }

    @Test
    fun `with reduced motion no page is handed the shared scope`() {
        setAnimatorScale(0f)
        show()
        composeRule.runOnUiThread { flow.push(Step.Second) }
        composeRule.waitForIdle()
        laidOut()
        assertEquals(emptyList(), handedScope.filter { it }, "compositions handed the shared scope")
    }

    @Test
    fun `a stack that doesn't share hands no page the shared scope`() {
        show(sharesElements = false)
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread { flow.push(Step.Second) }
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals(emptyList(), handedScope.filter { it }, "compositions handed the shared scope")
    }

    private fun setAnimatorScale(scale: Float) {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
    }

    private companion object {
        const val SquareTag = "square"
        const val SquareKey = "square"
        /** The spatial spring's overshoot past a 224dp move, at 3x: about 3dp. */
        const val OvershootPx = 15f
        val SquareSize = 48.dp
        val PageHeight = 220.dp
        val Red = Color(0xFFFF0000) // colour-literal: a test fill the tray's own colours never use
    }
}
