package com.getcode.ui.components.tray

import android.content.Context
import android.provider.Settings
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import com.getcode.navigation.scenes.LocalTraySheetKeyboard
import com.getcode.navigation.scenes.TraySheetKeyboard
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

    private enum class Step { First, Second, Third }

    private lateinit var flow: TrayFlow<Step>

    /** Whether each composition of a page was handed the shared scope. */
    private val handedScope = mutableListOf<Boolean>()

    @After
    fun animationsOn() = setAnimatorScale(1f)

    /** A keyboard that moves only when the test moves it; the second page asks for it when [keyboardPage]. */
    private val keyboard = StillKeyboard()

    private var sharesValue = false

    /** Whether the page shares the square only while a step is underway, as the request tray does. */
    private var sharesOnlyMidStep = false

    /** Whether the square's share is turned off for every step. */
    private var sharesNever = false

    /** Each composed page's shared scope, by its step. */
    private val pages = mutableMapOf<Step, TraySharedElements>()

    private fun show(sharesElements: Boolean = true, keyboardPage: Boolean = false) {
        composeRule.setContent {
            // The app's settings, as MainActivity provides them: the stub reads every animator scale as 1.
            CompositionLocalProvider(
                LocalSystemSettings provides AndroidSettingsHelper(composeRule.activity),
                LocalTraySheetKeyboard provides keyboard,
            ) {
                DesignSystem {
                    flow = rememberTrayFlow(Step.First)
                    TrayStack(
                        flow = flow,
                        onClose = {},
                        sharesElements = sharesElements,
                        actions = { listOf(TrayAction("Next") { flow.push(Step.Second) }) },
                        headerTitle = { it.name },
                        showsKeyboard = { keyboardPage && it == Step.Second },
                    ) { step ->
                        TrayPage(title = null) {
                            val shared = LocalTraySharedElements.current
                            handedScope += shared != null
                            if (shared != null) {
                                DisposableEffect(shared) {
                                    pages[step] = shared
                                    onDispose { if (pages[step] === shared) pages.remove(step) }
                                }
                            }
                            val share = shared?.let {
                                val enabled = { !sharesNever && (!sharesOnlyMidStep || it.other != null) }
                                with(it) { if (sharesValue) Modifier.sharedValue(SquareKey, enabled) else Modifier.sharedText(SquareKey, enabled) }
                            } ?: Modifier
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

    /**
     * The red pixels drawn: how many, and the box around them, in root px. [faint] counts any pixel
     * leaning red, for a square part way through a fade.
     */
    private fun drawn(faint: Boolean = false): Pair<Int, Rect?> {
        val map = composeRule.onRoot().captureToImage().toPixelMap()
        var count = 0
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        var right = Int.MIN_VALUE
        var bottom = Int.MIN_VALUE
        for (y in 0 until map.height) for (x in 0 until map.width) {
            val c = map[x, y]
            val red = if (faint) c.red - maxOf(c.green, c.blue) > 0.08f else c.red > 0.8f && c.green < 0.25f && c.blue < 0.25f && c.alpha > 0.8f
            if (red) {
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
    fun `a step to a keyboard page holds the square where it was until the keyboard starts, then carries it on its progress`() =
        keyboardStep()

    @Test
    fun `a step to a keyboard page holds a shared value where it was until the keyboard starts`() {
        sharesValue = true
        keyboardStep()
    }

    @Test
    fun `a value shared only while a step is underway still leaves from where it was`() {
        sharesValue = true
        sharesOnlyMidStep = true
        keyboardStep()
    }

    @Test
    fun `a share turned off for the step leaves the square on its page`() {
        sharesNever = true
        show()
        val first = laidOut()
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread { flow.push(Step.Second) }
        val frames = (1..20).map {
            composeRule.mainClock.advanceTimeByFrame()
            redColumns()
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        val second = laidOut()
        // Each page's square moves only with its page's slide, never across the gap between them.
        val reach = with(composeRule.density) { 48.dp.toPx() } + first.width / 2
        frames.forEachIndexed { i, columns ->
            val stray = columns.filter { abs(it - first.center.x) > reach && abs(it - second.center.x) > reach }
            assertEquals(emptyList(), stray, "columns drawn red between the pages on frame ${i + 1}")
        }
    }

    @Test
    fun `a step turned back before it lands pairs only the pages at its two ends`() {
        show()
        composeRule.runOnUiThread { flow.push(Step.Second) }
        composeRule.waitForIdle()
        composeRule.runOnUiThread { flow.push(Step.Third) }
        composeRule.waitForIdle()

        // Back twice in quick succession: the page left between the two backs is still on its way out.
        composeRule.mainClock.autoAdvance = false
        back { onBackPressed() }
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
        back { onBackPressed() }
        val frames = (1..30).map {
            composeRule.mainClock.advanceTimeByFrame()
            var seen: Map<Step, Any?> = emptyMap()
            composeRule.runOnUiThread { seen = pages.mapValues { it.value.other } }
            seen
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertTrue(frames.any { it.size == 3 }, "a frame with three pages composed: $frames")
        // Only the step's two ends pair, each with the other: never a page still on its way out from
        // the step that was turned back.
        frames.forEachIndexed { i, seen ->
            val paired = seen.filterValues { it != null }
            assertTrue(paired.size <= 2, "frame ${i + 1}: more than two pages pair ($seen)")
            paired.forEach { (step, other) ->
                if (other in seen) {
                    assertEquals(step, seen[other], "frame ${i + 1}: $step pairs with $other, which pairs with ${seen[other]} ($seen)")
                }
            }
        }
    }

    /** The x of every column with a pixel leaning red, in root px. */
    private fun redColumns(): List<Float> {
        val map = composeRule.onRoot().captureToImage().toPixelMap()
        return (0 until map.width).filter { x ->
            (0 until map.height).any { y -> map[x, y].let { it.red - maxOf(it.green, it.blue) > 0.08f } }
        }.map { it + 0.5f }
    }

    private fun keyboardStep() {
        show(keyboardPage = true)
        val first = laidOut()
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread { flow.push(Step.Second) }
        // A first show: the keyboard takes a while to start, and the page waits for it.
        val waiting = (1..20).map {
            composeRule.mainClock.advanceTimeByFrame()
            drawn()
        }
        val area = (first.width * first.height).toInt()
        waiting.forEachIndexed { i, (count, box) ->
            assertEquals(area.toFloat(), count.toFloat(), area * 0.03f, "red pixels on waiting frame ${i + 1}")
            assertEquals(first.center.x, requireNotNull(box).center.x, 2f, "square's x on waiting frame ${i + 1}")
        }

        // The keyboard starts and gets halfway: so does the square.
        composeRule.runOnUiThread { keyboard.targetLift = KeyboardLift }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnUiThread { keyboard.lift = KeyboardLift / 2 }
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
        // A value is part way through its fade-through by then, so count any pixel leaning red.
        val (_, half) = drawn(faint = sharesValue)
        composeRule.runOnUiThread { keyboard.lift = KeyboardLift }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        val second = laidOut()
        val halfway = (first.center.x + second.center.x) / 2
        assertEquals(halfway, requireNotNull(half).center.x, abs(second.center.x - first.center.x) * 0.1f, "square's x with the keyboard halfway")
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

    /** The sheet's keyboard, still until a test moves it. */
    private class StillKeyboard : TraySheetKeyboard {
        override var sourceLift by mutableIntStateOf(0)
        override var targetLift by mutableIntStateOf(0)
        override var lift by mutableIntStateOf(0)
        override var fitsItself by mutableStateOf(false)
        override var expectedLift: Int = KeyboardLift
        override var expectedLiftRange: IntRange = KeyboardLift / 2..KeyboardLift
    }

    private companion object {
        const val KeyboardLift = 800
        const val SquareTag = "square"
        const val SquareKey = "square"
        /** The spatial spring's overshoot past a 224dp move, at 3x: about 3dp. */
        const val OvershootPx = 15f
        val SquareSize = 48.dp
        val PageHeight = 220.dp
        val Red = Color(0xFFFF0000) // colour-literal: a test fill the tray's own colours never use
    }
}
