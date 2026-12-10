package com.getcode.ui.components.tray

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith

/**
 * Every animation a tray runs, iOS's `TrayMotion` springs converted to Android's: `dampingRatio =
 * 1 - bounce`, `stiffness = (2π / duration)²` (the shared tokens' spring model).
 *
 * The card animates its own height ([Resize]); the sheet under it never animates its measure: it
 * jumps up at once to a taller card and drops after a shorter one settles (#1929).
 */
object TrayMotion {

    /** The card's height as a step changes: iOS 0.35 s, bounce 0. */
    val Resize: SpringSpec<Float> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 322f)

    /** How long a queued tray's resize takes to settle before taps are re-enabled: iOS 0.35 s. */
    const val RESIZE_SETTLE_MILLIS: Long = 350L

    /** The incoming page fading and growing into place: iOS 0.27 s, bounce 0. */
    const val CONTENT_IN_STIFFNESS: Float = 541.5f

    /** The outgoing page clearing, quicker than the entrance: iOS 0.20 s, bounce 0. */
    const val CONTENT_OUT_STIFFNESS: Float = 987f

    /** How long the incoming page waits, so it lands as the outgoing one clears. */
    const val CONTENT_IN_DELAY_MILLIS: Int = 50

    /** The action's old title clearing: iOS 0.17 s, bounce 0. */
    const val LABEL_OUT_STIFFNESS: Float = 1366f

    /** The action's new title settling: iOS 0.34 s, bounce 0.1. */
    const val LABEL_IN_STIFFNESS: Float = 341.5f
    const val LABEL_IN_DAMPING: Float = 0.9f

    /** How long the new title waits, so it lands as the old one clears. */
    const val LABEL_IN_DELAY_MILLIS: Int = 45

    /** The scale a page leaves at and arrives from, about its centre. */
    const val PAGE_SCALE: Float = 0.96f

    /**
     * A page change: the old page fades and shrinks to [PAGE_SCALE] while the new one fades and
     * grows from it after [CONTENT_IN_DELAY_MILLIS]. No blur (iOS blurs 2 pt; RenderEffect needs API
     * 31). With [reducedMotion] only the fade is left. The region takes the new page's height at
     * once: the card's own [Resize] animates the change, and the old page stops taking room.
     */
    fun <S> pageTransition(reducedMotion: Boolean): AnimatedContentTransitionScope<S>.() -> ContentTransform = {
        val inSpec = delayed(CONTENT_IN_DELAY_MILLIS, spring<Float>(stiffness = CONTENT_IN_STIFFNESS))
        val outSpec = spring<Float>(stiffness = CONTENT_OUT_STIFFNESS)
        val enter = if (reducedMotion) {
            fadeIn(inSpec)
        } else {
            fadeIn(inSpec) + scaleIn(inSpec, initialScale = PAGE_SCALE)
        }
        val exit = if (reducedMotion) {
            fadeOut(outSpec)
        } else {
            fadeOut(outSpec) + scaleOut(outSpec, targetScale = PAGE_SCALE)
        }
        (enter togetherWith exit) using SizeTransform(clip = false) { _, _ -> snap() }
    }

    /** A header title change: a fade alone, on the page's timing, so it reads as the same line. */
    fun <S> headerTitleTransition(): AnimatedContentTransitionScope<S>.() -> ContentTransform = {
        val inSpec = delayed(CONTENT_IN_DELAY_MILLIS, spring<Float>(stiffness = CONTENT_IN_STIFFNESS))
        val outSpec = spring<Float>(stiffness = CONTENT_OUT_STIFFNESS)
        (fadeIn(inSpec) togetherWith fadeOut(outSpec)) using SizeTransform(clip = false) { _, _ -> snap() }
    }

    /** An action's title change: the old one clears while the new one lands in the same spot. */
    fun <S> labelTransition(): AnimatedContentTransitionScope<S>.() -> ContentTransform = {
        val inSpec = delayed(
            LABEL_IN_DELAY_MILLIS,
            spring<Float>(dampingRatio = LABEL_IN_DAMPING, stiffness = LABEL_IN_STIFFNESS),
        )
        val outSpec = spring<Float>(stiffness = LABEL_OUT_STIFFNESS)
        (fadeIn(inSpec) togetherWith fadeOut(outSpec)) using SizeTransform(clip = false) { _, _ -> snap() }
    }
}

/** [spec], started [delayMillis] late: a spring has no delay of its own. */
internal fun <T> delayed(delayMillis: Int, spec: FiniteAnimationSpec<T>): FiniteAnimationSpec<T> =
    DelayedSpec(delayMillis, spec)

private class DelayedSpec<T>(
    private val delayMillis: Int,
    private val spec: FiniteAnimationSpec<T>,
) : FiniteAnimationSpec<T> {

    override fun <V : AnimationVector> vectorize(converter: TwoWayConverter<T, V>): VectorizedFiniteAnimationSpec<V> =
        DelayedVectorizedSpec(delayMillis * 1_000_000L, spec.vectorize(converter))

    override fun equals(other: Any?): Boolean =
        other is DelayedSpec<*> && other.delayMillis == delayMillis && other.spec == spec

    override fun hashCode(): Int = 31 * delayMillis + spec.hashCode()
}

private class DelayedVectorizedSpec<V : AnimationVector>(
    private val delayNanos: Long,
    private val spec: VectorizedFiniteAnimationSpec<V>,
) : VectorizedFiniteAnimationSpec<V> {

    override fun getValueFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V =
        if (playTimeNanos < delayNanos) {
            initialValue
        } else {
            spec.getValueFromNanos(playTimeNanos - delayNanos, initialValue, targetValue, initialVelocity)
        }

    override fun getVelocityFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V =
        if (playTimeNanos < delayNanos) {
            initialVelocity
        } else {
            spec.getVelocityFromNanos(playTimeNanos - delayNanos, initialValue, targetValue, initialVelocity)
        }

    override fun getDurationNanos(initialValue: V, targetValue: V, initialVelocity: V): Long =
        delayNanos + spec.getDurationNanos(initialValue, targetValue, initialVelocity)
}
