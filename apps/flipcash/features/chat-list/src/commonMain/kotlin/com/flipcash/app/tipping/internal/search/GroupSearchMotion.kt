package com.flipcash.app.tipping.internal.search

import androidx.compose.animation.core.Animatable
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
 * Animations turned off in the system (animator scale 0) is Reduce Motion here. Its path keeps the
 * title's fade and drops the field's movement, the house rule in `.claude/docs/design/implementation.md`
 * (as ChatSelectionBar does). The scale is the user's and nothing overrides it, so Compose also ends
 * the fade on its first frame: the field and the title both cut. Whether Reduce Motion should instead
 * play a stand-in under a scale of 1 is a design call (see the 2026-11-29 row in flipcash-design's
 * design-decisions.md); this follows the parity review's instruction not to force the scale.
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
        launch { state.barAlpha.animateTo(1f - target, tween(GroupSearchMotion.BAR_FADE_MS)) }
        when {
            reduced -> state.rise.snapTo(target)
            searching -> state.rise.animateTo(target, GroupSearchMotion.OpenSpring)
            else -> state.rise.animateTo(target, GroupSearchMotion.CloseSpring)
        }
    }
    return state
}
