package com.getcode.ui.components

import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.getcode.theme.DesignSystem
import com.getcode.theme.SwipeMetrics
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The swipe commits money, so these pin when it commits (the rule iOS uses: past 70%, or past 50%
 * with a fling, never a fling from rest) and that it commits once per idle swipe through every
 * route: a drag, TalkBack, and the loading and success gate. Gestures replay what a finger does.
 *
 * NEEDS ANDROID DEV SIGN-OFF before merge (redesign plan §7 call 9).
 */
@RunWith(RobolectricTestRunner::class)
class SlideToConfirmTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    // ---------------------------------------------------------------
    // The rule, as iOS's SwipeControlTests pin it
    // ---------------------------------------------------------------

    private val minimum = 200f

    @Test
    fun `past 70 percent of the track commits at any speed`() {
        assertTrue(SlideToConfirmDefaults.shouldCommit(0.71f, flingDistance = 0f, minimumFlingDistance = minimum))
        assertTrue(SlideToConfirmDefaults.shouldCommit(1f, flingDistance = -500f, minimumFlingDistance = minimum))
    }

    @Test
    fun `at or below 70 percent a slow release snaps back`() {
        assertFalse(SlideToConfirmDefaults.shouldCommit(0.69f, flingDistance = 0f, minimumFlingDistance = minimum))
        assertFalse(SlideToConfirmDefaults.shouldCommit(0.7f, flingDistance = 200f, minimumFlingDistance = minimum))
    }

    @Test
    fun `past 50 percent a fling headed more than the minimum further commits`() {
        assertTrue(SlideToConfirmDefaults.shouldCommit(0.51f, flingDistance = 201f, minimumFlingDistance = minimum))
        assertFalse(SlideToConfirmDefaults.shouldCommit(0.51f, flingDistance = 200f, minimumFlingDistance = minimum))
    }

    @Test
    fun `at or below 50 percent even a fast fling snaps back`() {
        assertFalse(SlideToConfirmDefaults.shouldCommit(0.49f, flingDistance = 1000f, minimumFlingDistance = minimum))
        assertFalse(SlideToConfirmDefaults.shouldCommit(0.5f, flingDistance = 1000f, minimumFlingDistance = minimum))
        assertFalse(SlideToConfirmDefaults.shouldCommit(0f, flingDistance = 100_000f, minimumFlingDistance = minimum))
    }

    @Test
    fun `the old fling threshold no longer reaches the fling assist on its own`() {
        // 1250 dp/s used to commit from anywhere. Under the new rule it still needs half the track,
        // and what it adds is measured with the platform's own fling decay.
        val density = Density(1f)
        val distance = splineBasedDecay<Float>(density).calculateTargetValue(0f, 1250f)
        assertTrue(distance > SwipeMetrics.VelocityAssistMinimum.value, "1250 dp/s flings $distance dp")
        assertFalse(SlideToConfirmDefaults.shouldCommit(0.3f, distance, SwipeMetrics.VelocityAssistMinimum.value))
    }

    // ---------------------------------------------------------------
    // Replayed gestures
    // ---------------------------------------------------------------

    private class Harness {
        var confirms = 0
        var enabled by mutableStateOf(true)
        var isLoading by mutableStateOf(false)
        var isSuccess by mutableStateOf(false)
        var isFailure by mutableStateOf(false)
        var progress = 0f

        /** Loading turns into failure in one step, as a caller's progress state would report it. */
        fun fail() = Snapshot.withMutableSnapshot {
            isLoading = false
            isFailure = true
        }
    }

    private fun setSwipe(harness: Harness = Harness(), onConfirm: (Harness) -> Unit = {}): Harness {
        composeTestRule.setContent {
            DesignSystem {
                Box(Modifier.width(TRACK)) {
                    SlideToConfirm(
                        onConfirm = {
                            harness.confirms++
                            onConfirm(harness)
                        },
                        modifier = Modifier.testTag(TAG),
                        enabled = harness.enabled,
                        isLoading = harness.isLoading,
                        isSuccess = harness.isSuccess,
                        isFailure = harness.isFailure,
                        label = "Swipe to Send",
                        onProgress = { harness.progress = it },
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        return harness
    }

    private fun control(): SemanticsNodeInteraction = composeTestRule.onNodeWithTag(TAG)

    /** The thumb's travel: the track less its insets and the 84 dp thumb. */
    private fun TouchInjectionScope.travel(): Float = with(density) { (TRACK - 8.dp - SwipeMetrics.ThumbWidth).toPx() }

    private fun TouchInjectionScope.grip(): Offset = Offset(with(density) { 40.dp.toPx() }, centerY)

    /** Drags the thumb to [fraction] of its travel in small steps, then stops and lifts. */
    private fun slowDrag(fraction: Float) = control().performTouchInput {
        down(grip())
        val distance = travel() * fraction
        val steps = 20
        repeat(steps) { moveBy(Offset(distance / steps, 0f), delayMillis = 16) }
        // A finger that comes to rest before it lifts leaves no velocity.
        moveBy(Offset.Zero, delayMillis = 200)
        up()
    }

    /** Flicks the thumb [fraction] of its travel in 40 ms and lifts while still moving. */
    private fun fling(fraction: Float) = control().performTouchInput {
        val start = grip()
        swipe(start, start + Offset(travel() * fraction, 0f), durationMillis = 40)
    }

    @Test
    fun `a slow release past 70 percent commits once`() {
        val harness = setSwipe()
        slowDrag(0.8f)
        composeTestRule.waitForIdle()
        assertEquals(1, harness.confirms)
    }

    @Test
    fun `a slow release at 60 percent snaps back without committing`() {
        val harness = setSwipe()
        slowDrag(0.6f)
        composeTestRule.waitForIdle()
        assertEquals(0, harness.confirms)
        assertEquals(0f, harness.progress)
    }

    @Test
    fun `a fling from rest never commits`() {
        val harness = setSwipe()
        fling(0.3f)
        composeTestRule.waitForIdle()
        assertEquals(0, harness.confirms)
        assertEquals(0f, harness.progress)
    }

    @Test
    fun `a fling released past half the track commits once`() {
        val harness = setSwipe()
        control().performTouchInput {
            down(grip())
            val half = travel() * 0.55f
            repeat(10) { moveBy(Offset(half / 10, 0f), delayMillis = 16) }
            // Then a fast flick before lifting.
            repeat(3) { moveBy(Offset(travel() * 0.05f, 0f), delayMillis = 8) }
            up()
        }
        composeTestRule.waitForIdle()
        assertEquals(1, harness.confirms)
    }

    @Test
    fun `holding the thumb at the end commits only when the finger lifts`() {
        val harness = setSwipe()
        control().performTouchInput {
            down(grip())
            repeat(20) { moveBy(Offset(travel() * 0.06f, 0f), delayMillis = 16) }
        }
        composeTestRule.waitForIdle()
        assertEquals(0, harness.confirms)
        control().performTouchInput { up() }
        composeTestRule.waitForIdle()
        assertEquals(1, harness.confirms)
    }

    @Test
    fun `a partial reveal then a full swipe commits once`() {
        val harness = setSwipe()
        slowDrag(0.4f)
        composeTestRule.waitForIdle()
        assertEquals(0, harness.confirms)
        slowDrag(0.9f)
        composeTestRule.waitForIdle()
        assertEquals(1, harness.confirms)
    }

    @Test
    fun `a second swipe while the commit waits on the caller fires nothing`() {
        val harness = setSwipe(onConfirm = { it.isLoading = true })
        slowDrag(0.9f)
        composeTestRule.waitForIdle()
        slowDrag(0.9f)
        composeTestRule.waitForIdle()
        assertEquals(1, harness.confirms)
    }

    @Test
    fun `loading then success then idle allows exactly one more commit`() {
        val harness = setSwipe(onConfirm = { it.isLoading = true })
        slowDrag(0.9f)
        composeTestRule.waitForIdle()
        assertEquals(1f, harness.progress)

        harness.isLoading = false
        harness.isSuccess = true
        composeTestRule.waitForIdle()
        slowDrag(0.9f)
        control().performSemanticsClick()
        composeTestRule.waitForIdle()
        assertEquals(1, harness.confirms)
        assertEquals(1f, harness.progress)

        harness.isSuccess = false
        composeTestRule.waitForIdle()
        assertEquals(0f, harness.progress)
        slowDrag(0.9f)
        composeTestRule.waitForIdle()
        assertEquals(2, harness.confirms)
    }

    @Test
    fun `a commit the caller never picks up returns to rest after 200 ms`() {
        val harness = setSwipe()
        composeTestRule.mainClock.autoAdvance = false
        slowDrag(0.9f)
        composeTestRule.mainClock.advanceTimeBy(100)
        assertEquals(1, harness.confirms)
        assertTrue(harness.progress > 0.5f)

        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()
        assertEquals(0f, harness.progress)
        slowDrag(0.9f)
        composeTestRule.waitForIdle()
        assertEquals(2, harness.confirms)
    }

    @Test
    fun `TalkBack's double tap commits once, through the same gate`() {
        val harness = setSwipe(onConfirm = { it.isLoading = true })
        control().assertIsEnabled()
        control().performSemanticsClick()
        control().performSemanticsClick()
        composeTestRule.waitForIdle()
        assertEquals(1, harness.confirms)
        // Parked, the hint is gone, but TalkBack still hears what the control is.
        control().assertIsNotEnabled().assertContentDescriptionEquals("Swipe to Send")
    }

    @Test
    fun `a caller that never loads still gets one commit per swipe within the 200 ms window`() {
        // SendBackSheet's shape: onConfirm dismisses and never sets loading.
        val harness = setSwipe()
        composeTestRule.mainClock.autoAdvance = false
        val action = control().fetchSemanticsNode().config[SemanticsActions.OnClick].action
        composeTestRule.runOnUiThread {
            action?.invoke()
            action?.invoke()
        }
        slowDrag(0.9f)
        composeTestRule.mainClock.advanceTimeBy(100)
        assertEquals(1, harness.confirms)
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()
        assertEquals(1, harness.confirms)
    }

    @Test
    fun `a disabled swipe commits through no route`() {
        val harness = setSwipe(Harness().apply { enabled = false })
        slowDrag(1f)
        fling(1f)
        control().assertIsNotEnabled().performSemanticsClick()
        composeTestRule.waitForIdle()
        assertEquals(0, harness.confirms)
    }

    @Test
    fun `a loading or succeeding swipe commits through no route`() {
        val harness = setSwipe(Harness().apply { isLoading = true })
        slowDrag(1f)
        control().performSemanticsClick()
        harness.isLoading = false
        harness.isSuccess = true
        composeTestRule.waitForIdle()
        slowDrag(1f)
        control().performSemanticsClick()
        composeTestRule.waitForIdle()
        assertEquals(0, harness.confirms)
    }

    @Test
    fun `progress follows the finger and returns to 0 on a snap back`() {
        val harness = setSwipe()
        control().performTouchInput {
            down(grip())
            repeat(10) { moveBy(Offset(travel() * 0.04f, 0f), delayMillis = 16) }
        }
        composeTestRule.waitForIdle()
        assertTrue(harness.progress in 0.3f..0.5f, "progress ${harness.progress}")
        control().performTouchInput {
            moveBy(Offset.Zero, delayMillis = 200)
            up()
        }
        composeTestRule.waitForIdle()
        assertEquals(0f, harness.progress)
    }

    @Test
    fun `a failure returns the thumb to rest and allows exactly one more commit`() {
        val harness = setSwipe(onConfirm = { it.isLoading = true })
        slowDrag(0.9f)
        composeTestRule.waitForIdle()
        harness.fail()
        composeTestRule.mainClock.advanceTimeBy(100)
        control().assertIsNotEnabled()
        // The beat holds the cross for a while, then the thumb returns on its own.
        composeTestRule.mainClock.advanceTimeBy(SwipeMetrics.FailureHoldMillis + 1000L)
        composeTestRule.waitForIdle()
        assertEquals(0f, harness.progress)
        control().assertIsEnabled()

        harness.isFailure = false
        composeTestRule.waitForIdle()
        slowDrag(0.9f)
        control().performSemanticsClick()
        composeTestRule.waitForIdle()
        assertEquals(2, harness.confirms)
    }

    @Test
    fun `a failure the caller clears within the beat still returns the thumb to rest`() {
        val harness = setSwipe(onConfirm = { it.isLoading = true })
        slowDrag(0.9f)
        composeTestRule.waitForIdle()
        composeTestRule.mainClock.autoAdvance = false
        harness.fail()
        composeTestRule.mainClock.advanceTimeBy(100)
        control().assertIsNotEnabled()
        harness.isFailure = false
        // Past the rest of the beat: idling alone doesn't advance a bare delay.
        composeTestRule.mainClock.advanceTimeBy(SwipeMetrics.FailureHoldMillis + 1000L)
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()
        assertEquals(0f, harness.progress)
        control().assertIsEnabled()

        slowDrag(0.9f)
        composeTestRule.waitForIdle()
        assertEquals(2, harness.confirms)
    }

    @Test
    fun `a drag the system cancels past 70 percent never commits`() {
        val harness = setSwipe()
        control().performTouchInput {
            down(grip())
            repeat(20) { moveBy(Offset(travel() * 0.04f, 0f), delayMillis = 16) }
            cancel()
        }
        composeTestRule.waitForIdle()
        assertEquals(0, harness.confirms)
        assertEquals(0f, harness.progress)

        slowDrag(0.9f)
        composeTestRule.waitForIdle()
        assertEquals(1, harness.confirms)
    }

    // ---------------------------------------------------------------
    // Touches while the thumb returns to Start
    // ---------------------------------------------------------------

    /** A bare touch-down and lift, with no movement. */
    private fun tap() {
        control().performTouchInput {
            down(grip())
            up()
        }
    }

    /** A drag shorter than the touch slop, released while still moving. */
    private fun shortDrag() {
        control().performTouchInput {
            down(grip())
            repeat(2) { moveBy(Offset(with(density) { 3.dp.toPx() }, 0f), delayMillis = 16) }
            up()
        }
    }

    /** Every way in: a tap, a short drag and TalkBack's double tap. */
    private val touches: List<Pair<String, () -> Unit>> = listOf(
        "tap" to ::tap,
        "short drag" to ::shortDrag,
        "TalkBack" to { control().performSemanticsClick() },
    )

    /** Steps the clock a frame at a time until the thumb is seen heading back to Start. */
    private fun advanceUntilReturning(harness: Harness) {
        var furthest = harness.progress
        repeat(200) {
            composeTestRule.mainClock.advanceTimeByFrame()
            if (harness.progress < furthest) return
            furthest = harness.progress
        }
        error("The thumb never started back to Start")
    }

    /** Lets every animation finish, then checks the thumb rests at Start after [expected] commits. */
    private fun settle(harness: Harness, expected: Int, case: String) {
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()
        assertEquals(expected, harness.confirms, case)
        assertEquals(0f, harness.progress, case)
    }

    @Test
    fun `a touch while the thumb returns from a declined commit fires nothing`() {
        val harness = setSwipe()
        var expected = 0
        for ((name, touch) in touches) {
            for (frames in 0..6) {
                composeTestRule.mainClock.autoAdvance = false
                slowDrag(0.9f)
                expected++
                advanceUntilReturning(harness)
                repeat(frames) { composeTestRule.mainClock.advanceTimeByFrame() }
                touch()
                settle(harness, expected, "$name $frames frames into the return")
            }
        }
        // Settled at Start, a real swipe still commits exactly once.
        slowDrag(0.9f)
        composeTestRule.waitForIdle()
        assertEquals(expected + 1, harness.confirms)
    }

    @Test
    fun `a touch while the thumb returns after loading ends fires nothing`() {
        val harness = setSwipe(onConfirm = { it.isLoading = true })
        var expected = 0
        for ((name, touch) in touches) {
            for (frames in 1..6) {
                slowDrag(0.9f)
                composeTestRule.waitForIdle()
                expected++
                assertEquals(1f, harness.progress)
                composeTestRule.mainClock.autoAdvance = false
                Snapshot.withMutableSnapshot { harness.isLoading = false }
                repeat(frames) { composeTestRule.mainClock.advanceTimeByFrame() }
                touch()
                settle(harness, expected, "$name $frames frames after loading ended")
                // A stray commit would have turned loading on again.
                harness.isLoading = false
                composeTestRule.waitForIdle()
            }
        }
        slowDrag(0.9f)
        composeTestRule.waitForIdle()
        assertEquals(expected + 1, harness.confirms)
    }

    @Test
    fun `a touch while the thumb returns from a failure fires nothing`() {
        val harness = setSwipe(onConfirm = { it.isLoading = true })
        var expected = 0
        for ((name, touch) in touches) {
            for (frames in 0..6) {
                slowDrag(0.9f)
                composeTestRule.waitForIdle()
                expected++
                composeTestRule.mainClock.autoAdvance = false
                harness.fail()
                composeTestRule.mainClock.advanceTimeBy(SwipeMetrics.FailureHoldMillis - 100L)
                harness.isFailure = false
                advanceUntilReturning(harness)
                repeat(frames) { composeTestRule.mainClock.advanceTimeByFrame() }
                touch()
                settle(harness, expected, "$name $frames frames into the return")
                harness.isLoading = false
                composeTestRule.waitForIdle()
            }
        }
        slowDrag(0.9f)
        composeTestRule.waitForIdle()
        assertEquals(expected + 1, harness.confirms)
    }

    /** Calls the node's accessibility click as TalkBack would, whether or not it is enabled. */
    private fun SemanticsNodeInteraction.performSemanticsClick() {
        val action = fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.action
        composeTestRule.runOnUiThread { action?.invoke() }
    }

    private companion object {
        const val TAG = "swipe"
        val TRACK = 300.dp
    }
}
