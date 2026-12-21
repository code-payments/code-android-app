package com.getcode.ui.components.tray

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.getcode.navigation.scenes.LocalTraySheetKeyboard
import com.getcode.navigation.scenes.TraySheetKeyboard
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A change of step that shows or hides the keyboard moves the card's top edge once, in one
 * direction, with the keyboard: the card never shrinks ahead of a keyboard that has yet to arrive
 * (its top dropping, then rising), and never grows under one that has yet to leave.
 *
 * The numbers are the request tray's on a 1080 x 2400 screen: cards of 1681 (amount), 746 (title)
 * and 974 px (review), a keyboard that lifts the sheet 820 px, and a keyboard that starts moving
 * 116 ms (warm) or 433 ms (first show) after the step changes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h800dp-xxhdpi")
open class TrayKeyboardRideTest {

    /** Whether the stack shares a part between its pages, as the request tray does. */
    protected open val sharesElements: Boolean = false

    @get:Rule
    val composeRule = createComposeRule()

    private enum class Step { Amount, Title, Review }

    /** [gap] is the empty space between the page's foot and the action's top, in pixels. */
    private class Sample(
        val millis: Long,
        val top: Int,
        val lift: Int,
        val gap: Int,
        val ahead: Int = 0,
        val blank: Int = 0,
    ) {
        override fun toString() = "$millis ms: top $top, lift $lift, ahead $ahead, gap $gap, blank $blank"
    }

    private lateinit var flow: TrayFlow<Step>
    private val keyboard = ScriptedKeyboard()
    private var pageHeights by mutableStateOf(mapOf<Step, Int>())
    private var containerHeight = 0
    private var cardHeight = 0
    private var page: LayoutCoordinates? = null
    private var card: LayoutCoordinates? = null
    private val pages = mutableMapOf<Step, LayoutCoordinates>()
    private var layerMeasures = 0
    private var clock = 0L

    /** From the card's top edge to its page, the same on every step. */
    private var pageInset = 0

    // Read when sampled, not when positioned: the sheet lifts the card in a layer, which moves it
    // without positioning it again.
    private val pageTop: Int get() = page?.takeIf { it.isAttached }?.positionInRoot()?.y?.roundToInt() ?: 0

    private val cardTop: Int get() = pageTop - pageInset

    private val pageBottom: Int
        get() = page?.takeIf { it.isAttached }?.let { it.positionInRoot().y.roundToInt() + it.size.height } ?: 0

    private val actionTop: Int
        get() = composeRule.onNodeWithText("Next").fetchSemanticsNode().boundsInRoot.top.roundToInt()

    private fun show(first: Step = Step.Amount) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            DesignSystem {
                flow = rememberTrayFlow(first)
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                    SheetLayer {
                        TrayStack(
                            flow = flow,
                            onClose = {},
                            sharesElements = sharesElements,
                            actions = { listOf(TrayAction("Next") {}) },
                            modifier = Modifier
                                .onSizeChanged { cardHeight = it.height }
                                .onGloballyPositioned { card = it },
                            showsKeyboard = { it == Step.Title },
                        ) { step -> Page(step) }
                    }
                }
            }
        }
        frames(5)
        // With empty pages the card is its fixed parts: size each page so the cards match the device's.
        val fixed = cardHeight
        pageInset = pageTop - (containerHeight - cardHeight)
        pageHeights = mapOf(
            Step.Amount to AMOUNT_CARD - fixed,
            Step.Title to TITLE_CARD - fixed,
            Step.Review to REVIEW_CARD - fixed,
        )
        Snapshot.sendApplyNotifications()
        settle()
    }

    /**
     * What `TraySheetLayer` does with the card: the keyboard lifts it by an offset, outside the
     * measure, and it is measured under a cap that keeps its top [TOP_GAP] below the screen's.
     */
    @Composable
    private fun SheetLayer(content: @Composable () -> Unit) {
        // The test clock lays out only in frames something waits for, and the keyboard's lift alone
        // waits for none: keep one going, as the window's own frames do on a device.
        LaunchedEffect(Unit) { while (true) withFrameNanos { } }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { containerHeight = it.height }
                .offset { IntOffset(0, -keyboard.lift) },
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(
                Modifier.fillMaxWidth().layout { measurable, constraints ->
                    layerMeasures++
                    val lift = if (keyboard.fitsItself) 0 else maxOf(keyboard.sourceLift, keyboard.targetLift)
                    val cap = (constraints.maxHeight - TOP_GAP - lift).coerceAtLeast(0)
                    val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = cap))
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                }
            ) {
                CompositionLocalProvider(LocalTraySheetKeyboard provides keyboard, content = content)
            }
        }
    }

    @Composable
    private fun Page(step: Step) {
        if (step == Step.Title) {
            // The title field: it takes focus as the page appears, which asks for the keyboard, and
            // losing it as the page leaves sends the keyboard away.
            LaunchedEffect(Unit) { keyboard.show() }
            DisposableEffect(Unit) { onDispose { keyboard.hide() } }
        }
        val height = with(composeRule.density) { (pageHeights[step] ?: 0).toDp() }
        Box(
            Modifier
                .fillMaxWidth()
                .height(height)
                .onGloballyPositioned {
                    pages[step] = it
                    if (step == flow.current) page = it
                }
        ) {
            // A part every page shows somewhere else, like the request's amount: it flies between
            // them while the card rides the keyboard.
            LocalTraySharedElements.current?.let { shared ->
                Box(
                    Modifier
                        .offset(x = (16 + 80 * step.ordinal).dp)
                        .size(24.dp)
                        .then(with(shared) { Modifier.sharedText("part") }),
                )
            }
        }
    }

    /** How far the card's bottom sits above the keyboard's top: the sheet lifting it ahead of the keyboard. */
    private val ahead: Int
        get() = card?.takeIf { it.isAttached }
            ?.let { containerHeight - (it.positionInRoot().y.roundToInt() + it.size.height) - keyboard.lift } ?: 0

    /**
     * The empty space above the action: from the foot of the lowest page on screen (the leaving
     * one too, while it is still drawn) to the action's top.
     */
    private val blank: Int
        get() {
            val foot = pages.values.filter { it.isAttached }
                .maxOfOrNull { it.positionInRoot().y.roundToInt() + it.size.height } ?: return 0
            return actionTop - foot
        }

    private fun frames(count: Int): List<Sample> = List(count) {
        keyboard.tick(clock)
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        clock += FRAME_MILLIS
        Sample(clock, cardTop, keyboard.lift, actionTop - pageBottom, ahead, blank)
    }

    /** One frame that takes [duration] to produce, as a cold compose does. */
    private fun jankFrame(duration: Long): List<Sample> {
        keyboard.tick(clock)
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeBy(duration)
        clock += duration
        return listOf(Sample(clock, cardTop, keyboard.lift, actionTop - pageBottom, ahead, blank))
    }

    private fun millis(duration: Long): List<Sample> = frames((duration / FRAME_MILLIS).toInt())

    /** Past every spring and keyboard move. */
    private fun settle() {
        millis(2_000)
    }

    private fun go(change: () -> Unit) {
        composeRule.runOnUiThread(change)
        Snapshot.sendApplyNotifications()
    }

    private fun restingTop(card: Int, lift: Int = 0) = containerHeight - card - lift

    private fun assertOneMove(samples: List<Sample>, from: Int, to: Int) {
        val tops = samples.map { it.top }
        val series = samples.joinToString("\n")
        assertEquals(to, tops.last(), "The card's top should come to rest at $to:\n$series")
        val low = minOf(from, to)
        val high = maxOf(from, to)
        assertTrue(tops.all { it in low..high }, "The card's top left $from..$to:\n$series")
        val steps = tops.zipWithNext { a, b -> b - a }
        val turnsBack = if (to >= from) steps.any { it < 0 } else steps.any { it > 0 }
        assertTrue(!turnsBack, "The card's top turned back on its way from $from to $to:\n$series")
    }

    @Test
    fun `the card tells its sheet it keeps itself below the status bar`() {
        show()

        assertTrue(keyboard.fitsItself)
    }

    @Test
    fun `a step to a keyboard page moves the top once, with a warm keyboard`() {
        keyboard.showLatency = WARM_SHOW_MILLIS
        show()
        assertEquals(restingTop(AMOUNT_CARD), cardTop)

        go { flow.push(Step.Title) }
        val samples = millis(1_500)

        assertOneMove(samples, from = restingTop(AMOUNT_CARD), to = restingTop(TITLE_CARD, LIFT))
    }

    @Test
    fun `a step to a keyboard page moves the top once, on the keyboard's first show`() {
        keyboard.showLatency = COLD_SHOW_MILLIS
        show()

        go { flow.push(Step.Title) }
        val samples = millis(1_500)

        assertOneMove(samples, from = restingTop(AMOUNT_CARD), to = restingTop(TITLE_CARD, LIFT))
    }

    /**
     * The step's first frame composes the next page, and on a cold device it runs long (65 ms in the
     * trace). The container still has the leaving page's size for that frame, and the springs, which
     * run on the frame clock, are a quarter through by the next. A card that took the container's
     * size for its target sends its surface toward the wrong height and its lift toward its own,
     * and the top edge, their difference, climbs above where it started, then drops.
     */
    @Test
    fun `a long first frame of the step does not lift the card ahead of its surface`() {
        keyboard.showLatency = WARM_SHOW_MILLIS
        show()

        go { flow.push(Step.Title) }
        val long = jankFrame(JANK_MILLIS)
        val samples = long + millis(1_500)

        assertOneMove(samples, from = restingTop(AMOUNT_CARD), to = restingTop(TITLE_CARD, LIFT))
    }

    @Test
    fun `a step back from a keyboard page hides the keyboard at once and moves the top once`() {
        show()
        go { flow.push(Step.Title) }
        settle()
        assertEquals(restingTop(TITLE_CARD, LIFT), cardTop)
        val hidesBefore = keyboard.hides

        go { flow.back() }
        val first = frames(1)
        assertEquals(hidesBefore + 1, keyboard.hides, "The keyboard should be sent away as the step changes")
        val samples = first + millis(1_500)

        assertOneMove(samples, from = restingTop(TITLE_CARD, LIFT), to = restingTop(AMOUNT_CARD))
    }

    @Test
    fun `a step on from a keyboard page moves the top once`() {
        show()
        go { flow.push(Step.Title) }
        settle()

        // As the request tray's Next does: it sends the keyboard away, then moves on.
        go {
            keyboard.hide()
            flow.push(Step.Review)
        }
        val samples = millis(1_500)

        assertOneMove(samples, from = restingTop(TITLE_CARD, LIFT), to = restingTop(REVIEW_CARD))
    }

    @Test
    fun `a step back to a keyboard page moves the top once`() {
        show()
        go { flow.push(Step.Title) }
        settle()
        go {
            keyboard.hide()
            flow.push(Step.Review)
        }
        settle()
        assertEquals(restingTop(REVIEW_CARD), cardTop)

        go { flow.back() }
        val samples = millis(1_500)

        assertOneMove(samples, from = restingTop(REVIEW_CARD), to = restingTop(TITLE_CARD, LIFT))
    }

    @Test
    fun `the keyboard coming and going on one page lifts the card without measuring the sheet`() {
        show()
        go { flow.push(Step.Title) }
        settle()

        go { keyboard.hide() }
        frames(1)
        val measuresBeforeHide = layerMeasures
        val hiding = millis(1_000)
        assertOneMove(hiding, from = restingTop(TITLE_CARD, LIFT), to = restingTop(TITLE_CARD))
        assertTrue(
            layerMeasures - measuresBeforeHide <= 2,
            "The sheet measured ${layerMeasures - measuresBeforeHide} times while the keyboard left",
        )

        go { keyboard.show() }
        frames(1)
        val measuresBeforeShow = layerMeasures
        val showing = millis(1_000)
        assertOneMove(showing, from = restingTop(TITLE_CARD), to = restingTop(TITLE_CARD, LIFT))
        assertTrue(
            layerMeasures - measuresBeforeShow <= 2,
            "The sheet measured ${layerMeasures - measuresBeforeShow} times while the keyboard came",
        )
    }

    @Test
    fun `a step with the keyboard moving measures the sheet a handful of times, not every frame`() {
        show()
        val before = layerMeasures

        go { flow.push(Step.Title) }
        millis(1_500)

        assertTrue(layerMeasures - before <= 6, "The sheet measured ${layerMeasures - before} times over one step")
    }

    /**
     * A hardware keyboard, or none: the step waits for a keyboard that never comes, then lets the
     * page and the card settle on their own, from where they were.
     */
    @Test
    fun `with no keyboard coming the card holds, then settles on the page`() {
        keyboard.showLatency = Long.MAX_VALUE / 2
        show()

        go { flow.push(Step.Title) }
        val samples = millis(2_500)

        val series = samples.joinToString("\n")
        val held = samples.takeWhile { it.millis - samples.first().millis < TrayMotion.KEYBOARD_WAIT_MILLIS - 2 * FRAME_MILLIS }
        assertTrue(held.all { it.top == restingTop(AMOUNT_CARD) }, "The card moved before the wait ran out:\n$series")
        assertEquals(restingTop(TITLE_CARD), samples.last().top, "The card should settle on the page:\n$series")
        assertEquals(Step.Title, flow.current)
    }

    /** Back while the step waits for its keyboard: the card never moved, so it stays where it is. */
    @Test
    fun `a step back before the keyboard starts leaves the card where it is`() {
        keyboard.showLatency = COLD_SHOW_MILLIS
        show()

        go { flow.push(Step.Title) }
        val waiting = frames(4)
        go { flow.back() }
        val samples = waiting + millis(1_000)

        val series = samples.joinToString("\n")
        assertTrue(samples.all { it.top == restingTop(AMOUNT_CARD) }, "The card moved:\n$series")
        assertTrue(samples.all { it.lift == 0 }, "The keyboard came up after the step back:\n$series")
        assertNoBlankBand(samples)
    }

    /**
     * The expected lift is a guess on the keyboard's first ever show (the last real one is kept
     * after that). A card that moved on the guess turned back when the real lift arrived; one that
     * waits for the keyboard and rides it has no guess to undo.
     */
    @Test
    fun `a first show that guesses the lift short moves the card's top one way only`() = coldFirstShow(LIFT - 100)

    @Test
    fun `a first show that guesses the lift long moves the card's top one way only`() = coldFirstShow(LIFT + 100)

    /**
     * On a device the very first show took 1.1 s to start, past the usual wait: the card held up,
     * dropped when the wait ran out, and rose again with the keyboard. A cold first show waits longer.
     */
    @Test
    fun `a first show that starts slowly does not drop the card and raise it again`() =
        coldFirstShow(LIFT - 100, latency = SLOW_COLD_SHOW_MILLIS, window = 3_000L)

    private fun coldFirstShow(guess: Int, latency: Long = COLD_SHOW_MILLIS, window: Long = 2_000L) {
        keyboard.showLatency = latency
        show()
        keyboard.expectedLift = guess
        keyboard.expectedLiftRange = (containerHeight * 0.28f).toInt()..(containerHeight * 0.42f).toInt()

        go { flow.push(Step.Title) }
        val samples = millis(window)

        assertEquals(restingTop(TITLE_CARD, LIFT), samples.last().top)
        val reversal = samples.maxReversal()
        assertTrue(reversal <= 2, "The top turned back by $reversal px:\n${samples.joinToString("\n")}")
    }

    /** The most the top turned back against the way it was going overall, in pixels. */
    private fun List<Sample>.maxReversal(): Int {
        val tops = map { it.top }
        val down = tops.last() >= tops.first()
        var extreme = tops.first()
        var worst = 0
        for (top in tops) {
            if (down) { extreme = maxOf(extreme, top); worst = maxOf(worst, extreme - top) }
            else { extreme = minOf(extreme, top); worst = maxOf(worst, top - extreme) }
        }
        return worst
    }

    @Test
    fun `a tall page under the keyboard keeps the card's top below the status bar`() {
        show()
        pageHeights = pageHeights + (Step.Title to containerHeight)
        Snapshot.sendApplyNotifications()

        go { flow.push(Step.Title) }
        val samples = millis(1_500)

        assertTrue(samples.all { it.top >= TOP_GAP }, "The card's top went above $TOP_GAP:\n${samples.joinToString("\n")}")
        assertEquals(TOP_GAP, samples.last().top)
    }

    /**
     * The card rides the keyboard that is really there, not the one it expects: its bottom stays on
     * the keyboard's top on every frame, and its top edge does not move before the keyboard does. On
     * a device the step to What's It For? raised the card to the expected lift some 170 ms (warm) to
     * 420 ms (first show) before the keyboard started, with the chat showing under the card.
     */
    private fun assertRidesKeyboard(samples: List<Sample>, from: Int, to: Int) {
        val series = samples.joinToString("\n")
        val ahead = samples.filter { it.ahead > 2 }
        assertTrue(ahead.isEmpty(), "The card rose above the keyboard on ${ahead.size} frames:\n$series")
        val early = samples.takeWhile { it.lift == 0 }.filter { kotlin.math.abs(it.top - from) > 2 }
        assertTrue(early.isEmpty(), "The card's top moved before the keyboard did:\n$series")
        val reversal = samples.maxReversal()
        assertTrue(reversal <= 2, "The top turned back by $reversal px:\n$series")
        assertEquals(to, samples.last().top, "The card's top should come to rest at $to:\n$series")
    }

    /** The leaving page fills the card until the keyboard takes it over: no empty band opens above the action. */
    private fun assertNoBlankBand(samples: List<Sample>) {
        val resting = with(composeRule.density) { TrayMetrics.ContentToActions.roundToPx() }
        val open = samples.filter { it.blank > resting + 2 }
        assertTrue(open.isEmpty(), "An empty band opened above the action ($resting px at rest):\n${samples.joinToString("\n")}")
    }

    @Test
    fun `a delayed keyboard after a long first frame lifts the card with it, never ahead of it`() {
        keyboard.showLatency = DELAYED_SHOW_MILLIS
        show()
        // The last keyboard's lift, which this one rises past.
        keyboard.expectedLift = LIFT - 120
        keyboard.expectedLiftRange = keyboard.expectedLift..keyboard.expectedLift

        go { flow.push(Step.Title) }
        val samples = jankFrame(JANK_MILLIS) + millis(1_500)

        assertRidesKeyboard(samples, from = restingTop(AMOUNT_CARD), to = restingTop(TITLE_CARD, LIFT))
        assertNoBlankBand(samples)
    }

    @Test
    fun `a warm keyboard lifts the card with it, never ahead of it`() {
        keyboard.showLatency = WARM_SHOW_MILLIS
        show()

        go { flow.push(Step.Title) }
        val samples = millis(1_500)

        assertRidesKeyboard(samples, from = restingTop(AMOUNT_CARD), to = restingTop(TITLE_CARD, LIFT))
        assertNoBlankBand(samples)
    }

    @Test
    fun `a keyboard's first show lifts the card with it, never ahead of it`() {
        keyboard.showLatency = COLD_SHOW_MILLIS
        show()
        keyboard.expectedLift = (containerHeight * 0.30f).toInt()
        keyboard.expectedLiftRange = (containerHeight * 0.28f).toInt()..(containerHeight * 0.42f).toInt()

        go { flow.push(Step.Title) }
        val samples = jankFrame(JANK_MILLIS) + millis(2_000)

        assertRidesKeyboard(samples, from = restingTop(AMOUNT_CARD), to = restingTop(TITLE_CARD, LIFT))
        assertNoBlankBand(samples)
    }

    /** The surface's height on a sample: the card's bottom sits on the keyboard's top. */
    private val Sample.surface: Int get() = containerHeight - top - lift

    /**
     * The surface never moves against the keyboard: while the keyboard [rises], no frame grows the
     * surface by more than 2 px, and while it falls, no frame shrinks it. A step that turns the
     * keyboard mid-move once made the surface jump to the new page's height in one frame.
     */
    private fun assertSurfaceFollows(samples: List<Sample>, rises: Boolean) {
        val jumps = samples.zipWithNext().filter { (a, b) ->
            if (rises) b.lift >= a.lift && b.surface - a.surface > 2 else b.lift <= a.lift && a.surface - b.surface > 2
        }
        assertTrue(
            jumps.isEmpty(),
            "The surface moved against the keyboard: ${jumps.map { (a, b) -> "${b.millis} ms ${a.surface} -> ${b.surface}" }}\n" +
                samples.joinToString("\n") { "$it surface ${it.surface}" },
        )
    }

    @Test
    fun `a step on while the card waits for the keyboard moves the card at once`() {
        show()
        go { flow.push(Step.Title) }
        frames(3)
        go { keyboard.hide(); flow.push(Step.Review) }
        val samples = millis(1_200)

        // A ride cut short left its linear specs behind: the card stood still some 290 ms, then slid.
        val moved = samples.indexOfFirst { it.top > restingTop(AMOUNT_CARD) + 2 }
        assertTrue(moved in 0..(100 / FRAME_MILLIS).toInt(), "The card waited ${moved * FRAME_MILLIS} ms to move:\n${samples.joinToString("\n")}")
        assertEquals(restingTop(REVIEW_CARD), samples.last().top)
    }

    @Test
    fun `a step back while the keyboard rises keeps the surface where it was`() {
        show()
        go { flow.push(Step.Title) }
        val rise = mutableListOf<Sample>()
        while (keyboard.lift < LIFT / 2) rise += frames(1)
        go { flow.back() }
        val samples = rise.takeLast(1) + millis(1_200)

        assertSurfaceFollows(samples, rises = true)
        val series = samples.joinToString("\n")
        assertTrue(samples.all { it.top >= restingTop(AMOUNT_CARD) - 2 }, "The card's top went past Amount's:\n$series")
        assertEquals(restingTop(AMOUNT_CARD), samples.last().top)
    }

    @Test
    fun `a step back on while the keyboard falls keeps the surface where it was`() {
        show()
        go { flow.push(Step.Title) }
        settle()
        go { flow.back() }
        val fall = mutableListOf<Sample>()
        while (keyboard.lift > LIFT / 2) fall += frames(1)
        go { flow.push(Step.Title); keyboard.show() }
        val samples = fall.takeLast(1) + millis(1_500)

        assertSurfaceFollows(samples, rises = false)
        assertEquals(restingTop(TITLE_CARD, LIFT), samples.last().top)
    }

    /**
     * The sheet's keyboard, and the controller that shows and hides it. It moves as the system's
     * does: asked to show or hide, it takes [showLatency] (a frame, for a hide) to start, reports
     * where it is heading, waits [START_DELAY_MILLIS], then moves over [MOVE_MILLIS] on a curve.
     */
    private class ScriptedKeyboard : TraySheetKeyboard, SoftwareKeyboardController {
        override var sourceLift by mutableIntStateOf(0)
        override var targetLift by mutableIntStateOf(0)
        override var lift by mutableIntStateOf(0)
        override var fitsItself by mutableStateOf(false)
        override var expectedLift: Int = LIFT
        override var expectedLiftRange: IntRange = LIFT..LIFT

        var showLatency = WARM_SHOW_MILLIS
        var hides = 0
            private set

        private var asked: Int? = null
        private var flipAt: Long? = null
        private var flippedAt: Long? = null
        private var wanted = 0

        override fun show() {
            if (wanted != LIFT) {
                wanted = LIFT
                asked = LIFT
            }
        }

        override fun hide() {
            hides++
            if (wanted != 0) {
                wanted = 0
                asked = 0
            }
        }

        fun tick(now: Long) {
            asked?.let { to ->
                asked = null
                flipAt = now + if (to == 0) FRAME_MILLIS else showLatency
            }
            flipAt?.takeIf { now >= it }?.let {
                flipAt = null
                if (wanted != targetLift) {
                    sourceLift = lift
                    targetLift = wanted
                    flippedAt = now
                }
            }
            val start = flippedAt ?: return
            val moved = ((now - start - START_DELAY_MILLIS).toFloat() / MOVE_MILLIS).coerceIn(0f, 1f)
            lift = (sourceLift + (targetLift - sourceLift) * FastOutSlowInEasing.transform(moved)).roundToInt()
            if (moved == 1f) {
                sourceLift = targetLift
                flippedAt = null
            }
        }
    }

    private companion object {
        const val FRAME_MILLIS = 16L
        const val AMOUNT_CARD = 1681
        const val TITLE_CARD = 746
        const val REVIEW_CARD = 974

        const val JANK_MILLIS = 64L
        const val LIFT = 820

        /** The status bar and the gap the card keeps below it. */
        const val TOP_GAP = 139
        const val WARM_SHOW_MILLIS = 116L
        const val COLD_SHOW_MILLIS = 433L
        const val DELAYED_SHOW_MILLIS = 300L
        const val SLOW_COLD_SHOW_MILLIS = 1_100L
        const val START_DELAY_MILLIS = 50L
        const val MOVE_MILLIS = 280L
    }
}

/** The same rides, with the stack sharing a part between its pages: the shared pass changes no move. */
class TrayKeyboardRideSharedTest : TrayKeyboardRideTest() {
    override val sharesElements: Boolean = true
}
