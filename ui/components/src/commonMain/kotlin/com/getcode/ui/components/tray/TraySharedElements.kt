package com.getcode.ui.components.tray

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.SharedTransitionScope.SharedContentConfig
import androidx.compose.animation.SharedTransitionScope.SharedContentState
import androidx.compose.animation.SharedTransitionScope.ResizeMode.Companion.scaleToBounds
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.ContentScale

/**
 * What a page of a [TrayStack] with `sharesElements` needs to share an element with the page it
 * steps to: the stack's [transitionScope] and this page's [visibilityScope]. Read it from
 * [LocalTraySharedElements]; it is null outside such a stack and with animations off, so a page
 * that finds none draws its elements in place and the step is the page's own cross-fade.
 *
 * The page transition is seeked for a back gesture and for the keyboard's ride ([linear]); the
 * [boundsTransform] and any enter or exit of a shared element must then be the same linear tween as
 * the page ([spec]), so the shared element moves on the same progress as everything else and the
 * transition's length is unchanged.
 *
 * Each modifier stays on its element at rest too, matching only while [enabled]: an element must
 * be laid out under its key before a step starts, or the step has no place for it to leave from
 * and it is drawn at its destination from the first frame.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Stable
class TraySharedElements internal constructor(
    val transitionScope: SharedTransitionScope,
    val visibilityScope: AnimatedVisibilityScope,
    private val isLinear: () -> Boolean,
    private val spatial: FiniteAnimationSpec<Rect>,
    private val otherStep: () -> Any?,
) {
    /**
     * The step on the other side of the change this page is part of: the one it steps to or from,
     * or null at rest. A page shares only what that step has too.
     */
    val other: Any? get() = otherStep()

    /** True while the page transition is seeked (a back gesture, the keyboard's ride). */
    val linear: Boolean get() = isLinear()

    /** True for the page being stepped to, false for the one leaving. */
    val entering: Boolean get() = visibilityScope.transition.targetState == EnterExitState.Visible

    /** The shared bounds' motion: the theme's spatial spring, or the page's linear tween when seeked. */
    val boundsTransform: BoundsTransform = BoundsTransform { _, _ -> if (isLinear()) scrubSpec() else spatial }

    /**
     * [fraction] of the page's linear tween, starting [delayFraction] in, while seeked; [normal]
     * otherwise. For an element's enter or exit, so it stays inside the page transition's length.
     */
    fun <T> spec(normal: FiniteAnimationSpec<T>, fraction: Float = 1f, delayFraction: Float = 0f): FiniteAnimationSpec<T> =
        if (isLinear()) {
            tween(
                durationMillis = (TrayMotion.ScrubDurationMillis * fraction).toInt(),
                delayMillis = (TrayMotion.ScrubDurationMillis * delayFraction).toInt(),
                easing = LinearEasing,
            )
        } else {
            normal
        }

    /**
     * The same text on both pages under [key] (a label, a typed title): only the page being stepped
     * to draws it, moving from where the other page measured it to its own place, at its own size,
     * so it is never drawn twice, stretched or wrapped again on the way.
     */
    @Composable
    fun Modifier.sharedText(key: Any, enabled: () -> Boolean = { true }): Modifier = with(transitionScope) {
        this@sharedText
            // The page around it is laid out as it rests; only the drawing travels.
            .skipToLookaheadSize()
            .sharedElement(
                sharedContentState = sharedContentState(key, enabled),
                animatedVisibilityScope = visibilityScope,
                boundsTransform = boundsTransform,
                zIndexInOverlay = TextZIndex,
            )
            .skipToLookaheadSize()
    }

    /**
     * One value drawn two ways under [key] (the keypad's amount and the ticket's): the bounds move
     * from one measured place to the other and the drawing scales uniformly to fit them, the leaving
     * value fading out before the arriving one fades in, so the two never show together.
     */
    @Composable
    fun Modifier.sharedValue(key: Any, enabled: () -> Boolean = { true }): Modifier = with(transitionScope) {
        this@sharedValue.skipToLookaheadSize().sharedBounds(
            sharedContentState = sharedContentState(key, enabled),
            animatedVisibilityScope = visibilityScope,
            enter = fadeIn(spec(tween(ValueInMillis, delayMillis = ValueOutMillis), ValueInFraction, ValueOutFraction)),
            exit = fadeOut(spec(tween(ValueOutMillis), ValueOutFraction)),
            boundsTransform = boundsTransform,
            resizeMode = scaleToBounds(ContentScale.Fit, Alignment.Center),
            zIndexInOverlay = TextZIndex,
        )
    }

    /**
     * A surface under [key] that a larger one grows from (a band into a ticket): both hold their top
     * edge and their own size through the step instead of sliding with their pages. The one that
     * [covers] fades in and out over the other, which stays opaque beneath it, so the fill never dips.
     */
    @Composable
    fun Modifier.sharedSurface(key: Any, covers: Boolean, enabled: () -> Boolean = { true }): Modifier = with(transitionScope) {
        this@sharedSurface.skipToLookaheadSize().sharedBounds(
            sharedContentState = sharedContentState(key, enabled),
            animatedVisibilityScope = visibilityScope,
            enter = if (covers) fadeIn(spec(tween(SurfaceFadeMillis))) else EnterTransition.None,
            exit = if (covers) fadeOut(spec(tween(SurfaceFadeMillis))) else ExitTransition.None,
            boundsTransform = boundsTransform,
            resizeMode = scaleToBounds(ContentScale.FillWidth, Alignment.TopCenter),
            zIndexInOverlay = if (covers) 1f else 0f,
        )
    }

    /** [key]'s state, matching only while [enabled]: read as the step's match is made, not at composition. */
    @Composable
    private fun SharedTransitionScope.sharedContentState(key: Any, enabled: () -> Boolean): SharedContentState {
        val isEnabled by rememberUpdatedState(enabled)
        val config = remember {
            object : SharedContentConfig {
                override val SharedContentState.isEnabled: Boolean get() = isEnabled()
            }
        }
        return rememberSharedContentState(key, config)
    }

    private fun scrubSpec(): FiniteAnimationSpec<Rect> = tween(TrayMotion.ScrubDurationMillis, easing = LinearEasing)

    private companion object {
        /** Above the surfaces, which are 0 and 1. */
        const val TextZIndex = 2f

        /** A value's fade-through: out over the first [ValueOutFraction], then in over the rest. */
        const val ValueOutFraction = 0.3f
        const val ValueInFraction = 0.7f
        const val ValueOutMillis = 90
        const val ValueInMillis = 210
        const val SurfaceFadeMillis = 300
    }
}

/** The current tray page's shared elements; see [TraySharedElements]. */
val LocalTraySharedElements = staticCompositionLocalOf<TraySharedElements?> { null }
