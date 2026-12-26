package com.flipcash.app.withdrawal.v2

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Row
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import com.getcode.ui.core.rememberAnimationScale

/** One character of a rolling amount. [from] is null where the character is new. */
internal data class RollCell(val from: Char?, val to: Char) {
    val changed: Boolean get() = from != to
}

internal object RollingAmountPlan {
    const val ROLL_MILLIS = 180

    /**
     * Pairs each character of [to] with the one it replaces in [from], so only the changed digits roll.
     * Characters line up by their distance from the decimal point: the integer part from the right, the
     * fraction from the left, the point itself fixed. "$9.98" to "$10.02" rolls the 9 into 10 and both
     * fraction digits, and leaves the "$" and the point where they are.
     */
    fun cells(from: String, to: String): List<RollCell> {
        val a = Parts.of(from)
        val b = Parts.of(to)
        val cells = ArrayList<RollCell>(to.length)
        b.prefix.forEach { cells += RollCell(it, it) }
        val shift = a.whole.length - b.whole.length
        b.whole.forEachIndexed { i, c -> cells += RollCell(a.whole.getOrNull(i + shift), c) }
        if (b.hasPoint) cells += RollCell('.', '.')
        b.fraction.forEachIndexed { i, c -> cells += RollCell(a.fraction.getOrNull(i), c) }
        return cells
    }

    private class Parts(val prefix: String, val whole: String, val hasPoint: Boolean, val fraction: String) {
        companion object {
            fun of(text: String): Parts {
                val firstDigit = text.indexOfFirst { it.isDigit() }.let { if (it < 0) text.length else it }
                val prefix = text.substring(0, firstDigit)
                val rest = text.substring(firstDigit)
                val point = rest.indexOf('.')
                return if (point < 0) {
                    Parts(prefix, rest, false, "")
                } else {
                    Parts(prefix, rest.substring(0, point), true, rest.substring(point + 1))
                }
            }
        }
    }
}

/**
 * An amount that rolls its changed digits from [rollFrom] to [text] over [RollingAmountPlan.ROLL_MILLIS]
 * ms, with the decimal point fixed. With Reduce Motion on, or without a [rollFrom], it is plain text and
 * the value swaps at once.
 */
@Composable
internal fun RollingAmount(
    text: String,
    rollFrom: String?,
    rollsUp: Boolean,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = rememberAnimationScale().value == 0f
    if (rollFrom == null || reduceMotion || rollFrom == text) {
        Text(modifier = modifier, text = text, style = style, color = color)
        return
    }
    val cells = remember(rollFrom, text) { RollingAmountPlan.cells(rollFrom, text) }
    // One reading for the whole amount, not one per rolling digit.
    val whole = AnnotatedString(text)
    Row(modifier = modifier.clearAndSetSemantics { this.text = whole }) {
        cells.forEachIndexed { index, cell ->
            if (!cell.changed) {
                Text(text = cell.to.toString(), style = style, color = color)
            } else {
                var shown by remember(rollFrom, text, index) { mutableStateOf(cell.from) }
                LaunchedEffect(rollFrom, text, index) { shown = cell.to }
                AnimatedContent(
                    targetState = shown,
                    transitionSpec = {
                        val sign = if (rollsUp) 1 else -1
                        (slideInVertically(tween(RollingAmountPlan.ROLL_MILLIS)) { it * sign } +
                            fadeIn(tween(RollingAmountPlan.ROLL_MILLIS))) togetherWith
                            (slideOutVertically(tween(RollingAmountPlan.ROLL_MILLIS)) { -it * sign } +
                                fadeOut(tween(RollingAmountPlan.ROLL_MILLIS)))
                    },
                    label = "roll",
                ) { char ->
                    Text(text = char?.toString().orEmpty(), style = style, color = color)
                }
            }
        }
    }
}
