package com.getcode.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI

/**
 * A spring as iOS writes it, a settle [duration] in seconds and a [bounce], with the Compose
 * values it maps to: `dampingRatio = 1 − bounce` and `stiffness = (2π / duration)²`.
 */
@Immutable
data class DurationBounce(val duration: Float, val bounce: Float) {
    /** The Compose damping ratio: 1 never overshoots. */
    val dampingRatio: Float get() = 1f - bounce

    /** The Compose stiffness. */
    val stiffness: Float get() = (2f * PI.toFloat() / duration).let { it * it }
}

/**
 * The slide-to-confirm control's metrics, from the shared tokens' `metrics.swipe`, its springs
 * (`springs.SwipeMetrics.*`) and its timings. Fixed dp, not scaled with the window size class.
 * Held to the tokens by `SwipeTokenConformanceTest`.
 */
object SwipeMetrics {
    /** The track's height: a capsule taller than the 56 dp buttons. */
    val Height: Dp = 64.dp

    /** Between the thumb and the track's edge. */
    val ThumbInset: Dp = 4.dp

    /** The thumb's width; wider than it is tall, so the thumb is a capsule. */
    val ThumbWidth: Dp = 84.dp

    /** The thumb's arrow, spinner, check and failure cross. */
    val ArrowSize: Dp = 26.dp

    /** The track's `action` wash. */
    const val TrackAlpha: Float = 0.075f

    /** The whole control's opacity while disabled. */
    const val DisabledOpacity: Float = 0.4f

    /** How far the label shrinks to fit one line before it ellipsizes. */
    const val LabelMinimumScale: Float = 0.7f

    /** How far the idle nudge pushes the thumb along the track. */
    val NudgeDistance: Dp = 16.dp

    /** The thumb's scale under the finger. */
    const val PressScale: Float = 1.3f

    /** The thumb's opacity under the finger when motion is reduced, standing in for the scale. */
    const val PressDim: Float = 0.8f

    /** How far the failure shake swings either side. */
    val ShakeDistance: Dp = 8.dp

    /** How many swings the failure shake plays. */
    const val ShakeCount: Int = 3

    /** The `bannerError` wash on the track while it shows a failure. */
    const val FailureTint: Float = 0.35f

    // The commit rule. It decides when money moves: change it only with an Android dev's sign-off.

    /** The share of the track past which a release commits at any speed. */
    const val CommitFraction: Float = 0.7f

    /** The share of the track past which a fast release commits. */
    const val VelocityAssistFraction: Float = 0.5f

    /**
     * How far ahead of the finger a fast release's fling must be headed to commit, measured with
     * the platform's fling decay; iOS measures its predicted end the same way, in points.
     */
    val VelocityAssistMinimum: Dp = 200.dp

    // Motion.

    /** The thumb settling: back from a short drag, parking at the end, returning after a send. */
    val SnapBack = DurationBounce(duration = 0.4f, bounce = 0f)

    /** The thumb lifting under the finger and settling on release. */
    val Press = DurationBounce(duration = 0.3f, bounce = 0.25f)

    /** The idle nudge's push and return. */
    val Nudge = DurationBounce(duration = 0.25f, bounce = 0f)

    /** The crossfade that stands in for the thumb's travel when motion is reduced. */
    const val ReduceMotionFadeMillis: Int = 200

    /** The whole failure shake, on one linear curve. */
    const val ShakeDurationMillis: Int = 400

    /** The failure tint fading onto the track and off it. */
    const val FailureTintFadeMillis: Int = 150

    /** How long the failure shows before the control returns to rest. */
    const val FailureHoldMillis: Long = 600

    /** How long the check shows before the completion runs. */
    const val SuccessHoldMillis: Long = 1000

    /**
     * How long the check stays after the completion before the control resets, so a caller that
     * dismisses on its own clock leaves before the thumb returns.
     */
    const val SuccessRestMillis: Long = 1000

    /** One shimmer sweep across the label, whatever the label's length. */
    const val ShimmerPeriodMillis: Int = 2750

    /** The shimmer band fading away when the sweep pauses, and back when it resumes. */
    const val ShimmerFadeMillis: Int = 200

    /** The shimmer band's width. */
    val ShimmerBandWidth: Dp = 30.dp

    /** The shimmer band's tilt, in degrees. */
    const val ShimmerAngle: Float = 15f

    /** The label's opacity outside the shimmer band, which leaves the band room to read brighter. */
    const val ShimmerLabelAlpha: Float = 0.6f

    /** The wait before the first idle nudge. */
    const val NudgeFirstDelayMillis: Long = 3000

    /** How long each nudge holds the thumb out. */
    const val NudgeHoldMillis: Long = 150

    /** Between nudges. */
    const val NudgeIntervalMillis: Long = 4000
}
