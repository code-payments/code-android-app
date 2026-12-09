package com.flipcash.app.tipping.internal.search

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import com.flipcash.shared.chat.ui.media.rememberReducedMotion
import kotlinx.coroutines.launch

/**
 * The timings of the search field rising to the top and back.
 *
 * A critically damped spring settles in about `2π / sqrt(stiffness)` seconds, so the stiffness for a
 * target duration is `(2π / duration)²`. The framework's named stiffnesses land on 0.31 s and 0.16 s
 * instead of the 0.30 s and 0.22 s the move is meant to take.
 */
internal object GroupSearchMotion {
    const val RISE_MS = 300
    const val CANCEL_MS = 220
    const val BAR_FADE_MS = 150

    /** The move under Reduce Motion: a 0.2 s smooth ease both ways, in place of the springs. */
    const val REDUCED_MS = 200

    private fun stiffnessFor(seconds: Float): Float {
        val w = (2 * kotlin.math.PI / seconds).toFloat()
        return w * w
    }

    val OpenSpring = spring<Float>(Spring.DampingRatioNoBouncy, stiffnessFor(RISE_MS / 1000f))
    val CloseSpring = spring<Float>(Spring.DampingRatioNoBouncy, stiffnessFor(CANCEL_MS / 1000f))
}

/** The two values the search drives: the field's rise (0 at rest, 1 docked) and the bar's alpha. */
internal class GroupSearchMotionState(
    val rise: Animatable<Float, *>,
    val barAlpha: Animatable<Float, *>,
)

/**
 * Runs the field's rise and the title bar's fade for [searching], both read only where they are
 * drawn or laid out.
 *
 * Animations turned off in the system (animator scale 0) is Reduce Motion here. The scale is the
 * user's: nothing overrides it, so Compose ends every animation on its first frame, the 0.2 s ease
 * the rise is given here included, and the move is a cut. The title comes back at once rather than
 * fading in. Whether Reduce Motion should instead play a stand-in under a scale of 1 is a design
 * call (see the 2026-11-29 row in flipcash-design's design-decisions.md); this follows the parity
 * review's instruction not to force the scale.
 */
@Composable
internal fun rememberGroupSearchMotion(searching: Boolean): GroupSearchMotionState {
    val reduced = rememberReducedMotion()
    val state = remember {
        GroupSearchMotionState(
            rise = Animatable(if (searching) 1f else 0f),
            barAlpha = Animatable(if (searching) 0f else 1f),
        )
    }
    LaunchedEffect(searching, reduced) {
        val target = if (searching) 1f else 0f
        launch {
            if (reduced) state.barAlpha.snapTo(1f - target)
            else state.barAlpha.animateTo(1f - target, tween(GroupSearchMotion.BAR_FADE_MS))
        }
        val spec = when {
            reduced -> tween(GroupSearchMotion.REDUCED_MS, easing = FastOutSlowInEasing)
            searching -> GroupSearchMotion.OpenSpring
            else -> GroupSearchMotion.CloseSpring
        }
        state.rise.animateTo(target, spec)
    }
    return state
}
