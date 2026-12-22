package com.getcode.ui.components.tray

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.material3.MotionScheme
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.getcode.theme.DurationBounce
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Every animation a tray runs, read from the theme's M3 Expressive [MotionScheme]: the spatial
 * springs move and resize things, the effects springs fade them.
 *
 * The card animates its own height ([MotionScheme.defaultSpatialSpec]); the sheet under it never
 * animates its measure: it jumps up at once to a taller card and drops after a shorter one settles
 * (#1929).
 */
object TrayMotion {

    /** The swipe thumb seating at the end on a commit: 0.2 s, bounce 0 (request send, R5 2a). */
    val Seat = DurationBounce(duration = 0.2f, bounce = 0f)

    /** How far a page travels along the X axis on a change of step: M3's shared-axis distance. */
    val SharedAxisDistance: Dp = 30.dp

    /**
     * How long taps stay blocked after a queued tray takes the old one's place, while the card
     * resizes. A fixed window: the resize itself runs on [MotionScheme.defaultSpatialSpec], a spring,
     * and this is not derived from it.
     */
    const val RESIZE_SETTLE_MILLIS: Long = 350L

    /**
     * How long a card waits for the keyboard to start hiding after a change of step that should
     * send it away (it holds its height until then, so the top edge moves once), and how long a card
     * that shrank ahead of a keyboard it expected to show waits for it before it lets the raised
     * lift go. On an emulator the keyboard started to show 433 ms after the step the first time,
     * and 116 ms after it later.
     */
    const val KEYBOARD_WAIT_MILLIS: Long = 650L

    /** The same wait for the keyboard's very first show, before its lift is known: on a device it began 1.1 s late. */
    const val COLD_KEYBOARD_WAIT_MILLIS: Long = 2_000L

    /**
     * A change of step, M3's shared-axis X: going forward the new page slides in from the end while
     * the old one leaves toward the start, and going back ([isBack]) the other way; both fade as they
     * go. With [reducedMotion] only the fade is left. The region takes the new page's height at once:
     * the card's own resize animates the change, and the old page stops taking room. While
     * [scrubbing], the height is seeked with the rest, so it moves with the finger.
     */
    fun <S> pageTransition(
        motion: MotionScheme,
        density: Density,
        reducedMotion: Boolean,
        isBack: (initial: S, target: S) -> Boolean,
        scrubbing: () -> Boolean = { false },
    ): AnimatedContentTransitionScope<S>.() -> ContentTransform = {
        // A back gesture seeks this transition by fraction of its duration. A spring covers most of
        // its travel early, so a scrub on one would jump home; linear specs make the page track the finger.
        val scrub = scrubbing()
        val fadeIn = fadeIn(if (scrub) scrubSpec() else motion.defaultEffectsSpec())
        val fadeOut = fadeOut(if (scrub) scrubSpec() else motion.fastEffectsSpec())
        val slideSpec = if (scrub) scrubSpec() else motion.defaultSpatialSpec<IntOffset>()
        val transform = if (reducedMotion) {
            fadeIn togetherWith fadeOut
        } else {
            val distance = with(density) { SharedAxisDistance.toPx() }.roundToInt()
            // Toward the start for a step forward, so the new page arrives from the end.
            val towards = if (isBack(initialState, targetState)) SlideDirection.End else SlideDirection.Start
            val enter = slideIntoContainer(towards, slideSpec) { full -> distance * full.sign }
            val exit = slideOutOfContainer(towards, slideSpec) { full -> distance * full.sign }
            (fadeIn + enter) togetherWith (fadeOut + exit)
        }
        // A scrub seeks the height too, so the card follows the finger rather than taking the
        // previous page's height as soon as the gesture starts.
        transform using SizeTransform(clip = false) { _, _ -> if (scrub) scrubSpec() else snap() }
    }

    /** How long a scrubbed page transition lasts, so the rest of a committed gesture plays out over it. */
    const val ScrubDurationMillis: Int = 300

    private fun <T> scrubSpec() = tween<T>(ScrubDurationMillis, easing = LinearEasing)

    /**
     * A header title or an action's title changing: a fade alone, so it reads as the same line. While
     * [scrubbing], the fades are linear for the same reason as [pageTransition]'s: a back gesture
     * seeks them by fraction, and an effects spring is nearly done a third of the way in.
     */
    fun <S> fadeTransition(
        motion: MotionScheme,
        scrubbing: () -> Boolean = { false },
    ): AnimatedContentTransitionScope<S>.() -> ContentTransform = {
        val scrub = scrubbing()
        val fadeIn = fadeIn(if (scrub) scrubSpec() else motion.defaultEffectsSpec())
        val fadeOut = fadeOut(if (scrub) scrubSpec() else motion.fastEffectsSpec())
        (fadeIn togetherWith fadeOut) using SizeTransform(clip = false) { _, _ -> snap() }
    }
}
