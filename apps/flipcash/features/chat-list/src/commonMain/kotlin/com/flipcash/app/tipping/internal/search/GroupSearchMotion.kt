package com.flipcash.app.tipping.internal.search

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.MotionDurationScale
import com.flipcash.shared.chat.ui.media.rememberReducedMotion
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.EmptyCoroutineContext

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

private object FullSpeed : MotionDurationScale {
    override val scaleFactor: Float = 1f
}

/**
 * Runs the field's rise and the title bar's fade for [searching], both read only where they are
 * drawn or laid out.
 *
 * With animations turned off in the system (animator scale 0) Compose would snap both. The move is
 * still the point of the change, so it plays instead as an ease, which Reduce Motion asks for in
 * place of a cut.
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
        withContext(if (reduced) FullSpeed else EmptyCoroutineContext) {
            val target = if (searching) 1f else 0f
            launch {
                state.barAlpha.animateTo(1f - target, tween(GroupSearchMotion.BAR_FADE_MS))
            }
            val spec = when {
                reduced -> tween(if (searching) GroupSearchMotion.RISE_MS else GroupSearchMotion.CANCEL_MS, easing = FastOutSlowInEasing)
                searching -> GroupSearchMotion.OpenSpring
                else -> GroupSearchMotion.CloseSpring
            }
            state.rise.animateTo(target, spec)
        }
    }
    return state
}
