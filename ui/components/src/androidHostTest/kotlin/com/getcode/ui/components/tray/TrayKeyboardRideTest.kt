package com.getcode.ui.components.tray

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.unit.IntOffset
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
class TrayKeyboardRideTest {

    @get:Rule
    val composeRule = createComposeRule()

    private enum class Step { Amount, Title, Review }

    private class Sample(val millis: Long, val top: Int, val lift: Int) {
        override fun toString() = "$millis ms: top $top, lift $lift"
    }

    private lateinit var flow: TrayFlow<Step>
    private val keyboard = ScriptedKeyboard()
    private var pageHeights by mutableStateOf(mapOf<Step, Int>())
    private var containerHeight = 0
    private var cardHeight = 0
    private var page: LayoutCoordinates? = null
    private var layerMeasures = 0
    private var clock = 0L

    /** From the card's top edge to its page, the same on every step. */
    private var pageInset = 0

    // Read when sampled, not when positioned: the sheet lifts the card in a layer, which moves it
    // without positioning it again.
    private val pageTop: Int get() = page?.takeIf { it.isAttached }?.positionInRoot()?.y?.roundToInt() ?: 0

    private val cardTop: Int get() = pageTop - pageInset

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
                            actions = { listOf(TrayAction("Next") {}) },
                            modifier = Modifier.onSizeChanged { cardHeight = it.height },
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
                .onGloballyPositioned { if (step == flow.current) page = it }
        )
    }

    private fun frames(count: Int): List<Sample> = List(count) {
        keyboard.tick(clock)
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        clock += FRAME_MILLIS
        Sample(clock, cardTop, keyboard.lift)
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

    @Test
    fun `with no keyboard coming the card waits, then springs to its height`() {
        keyboard.showLatency = Long.MAX_VALUE / 2
        show()

        go { flow.push(Step.Title) }
        val waiting = millis(300)
        assertTrue(
            waiting.all { it.top == restingTop(AMOUNT_CARD) },
            "The card should wait for the keyboard:\n${waiting.joinToString("\n")}",
        )
        val springing = millis(2_000)

        assertEquals(restingTop(TITLE_CARD), springing.last().top)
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
     * The sheet's keyboard, and the controller that shows and hides it. It moves as the system's
     * does: asked to show or hide, it takes [showLatency] (a frame, for a hide) to start, reports
     * where it is heading, waits [START_DELAY_MILLIS], then moves over [MOVE_MILLIS] on a curve.
     */
    private class ScriptedKeyboard : TraySheetKeyboard, SoftwareKeyboardController {
        override var sourceLift by mutableIntStateOf(0)
        override var targetLift by mutableIntStateOf(0)
        override var lift by mutableIntStateOf(0)
        override var fitsItself by mutableStateOf(false)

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
        const val LIFT = 820

        /** The status bar and the gap the card keeps below it. */
        const val TOP_GAP = 139
        const val WARM_SHOW_MILLIS = 116L
        const val COLD_SHOW_MILLIS = 433L
        const val START_DELAY_MILLIS = 50L
        const val MOVE_MILLIS = 280L
    }
}
