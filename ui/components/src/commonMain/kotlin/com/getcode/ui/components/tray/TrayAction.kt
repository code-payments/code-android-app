package com.getcode.ui.components.tray

import androidx.compose.animation.AnimatedContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import com.getcode.ui.components.button.ButtonLabel
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonDefaults
import com.getcode.ui.components.button.FlipcashButtonStyle
import com.getcode.theme.ButtonMetrics

/**
 * One of a tray's capsule buttons: its [title], its [role], its progress and what it does.
 *
 * A tray holds one or two, side by side with the secondary on the left, or stacked with the primary
 * on top when a title wouldn't fit whole in its half. The right-hand action keeps its place across a
 * flow's steps, and a change of title cross-fades in place. While [isLoading] or [isSuccess] the
 * button shows progress and never calls [onClick] (`FlipcashButton`'s gate).
 */
@Immutable
data class TrayAction(
    val title: String,
    val role: Role = Role.Primary,
    val enabled: Boolean = true,
    val isLoading: Boolean = false,
    val isSuccess: Boolean = false,
    val testTag: String? = null,
    val onClick: () -> Unit,
) {
    /** How an action is weighted against the other action in its tray. */
    enum class Role {
        /** The `action` capsule on the right: the action the tray exists for. */
        Primary,

        /** The quiet capsule on the left: the alternative, such as declining. */
        Secondary,

        /** The primary's place in a `bannerError` capsule: an action that can't be undone. */
        Destructive,
    }

    /**
     * The action's place in the bar, left to right. The primary and the destructive share one, so a
     * step that swaps them keeps the same capsule.
     */
    internal val slot: Int
        get() = when (role) {
            Role.Secondary -> 0
            Role.Primary, Role.Destructive -> 1
        }

    internal val buttonStyle: FlipcashButtonStyle
        get() = when (role) {
            Role.Primary -> FlipcashButtonStyle.Filled
            Role.Secondary -> FlipcashButtonStyle.Subtle
            Role.Destructive -> FlipcashButtonStyle.Destructive
        }

    internal companion object {
        /** [actions] in the bar's left-to-right order. */
        fun ordered(actions: List<TrayAction>): List<TrayAction> = actions.sortedBy { it.slot }
    }
}

/**
 * A tray's [actions] (at most two) side by side at equal widths, the secondary on the left, or
 * stacked full width with the primary on top when a title wouldn't fit whole in its share. Each is a
 * [FlipcashButton]: its label shrinks to 0.8x before it ellipsizes, and a new title cross-fades in
 * place on the label springs.
 */
@Composable
fun TrayActionBar(actions: List<TrayAction>, modifier: Modifier = Modifier) {
    val ordered = TrayAction.ordered(actions).take(MAX_ACTIONS)
    // Each button's width with its whole title at full size: the shrink-to-fit label reports no
    // useful intrinsic width, so the bar measures the titles itself.
    val measurer = rememberTextMeasurer()
    val labelStyle = FlipcashButtonDefaults.labelStyle
    val sidePadding = with(LocalDensity.current) { (ButtonMetrics.HorizontalInset * 2).roundToPx() }
    val idealWidths = ordered.map { measurer.measure(it.title, labelStyle, maxLines = 1).size.width + sidePadding }
    TrayActionLayout(spacing = TrayMetrics.ActionGap, idealWidths = idealWidths, modifier = modifier) {
        ordered.forEach { action ->
            key(action.slot) {
                FlipcashButton(
                    onClick = action.onClick,
                    modifier = action.testTag?.let { Modifier.testTag(it) } ?: Modifier,
                    style = action.buttonStyle,
                    enabled = action.enabled,
                    isLoading = action.isLoading,
                    isSuccess = action.isSuccess,
                ) {
                    AnimatedContent(
                        targetState = action.title,
                        transitionSpec = TrayMotion.labelTransition(),
                        contentAlignment = Alignment.Center,
                        label = "TrayAction title",
                    ) { title ->
                        ButtonLabel(title)
                    }
                }
            }
        }
    }
}

/**
 * Lays the bar's buttons, given left to right, side by side at equal widths when every one's
 * [idealWidths] entry (its whole title at full size) fits its share, and otherwise stacked full
 * width with the last, the primary, on top.
 */
@Composable
internal fun TrayActionLayout(
    spacing: Dp,
    idealWidths: List<Int>,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        if (measurables.isEmpty()) return@Layout layout(constraints.minWidth, 0) {}
        val gap = spacing.roundToPx()
        val width = constraints.maxWidth
        val gaps = gap * (measurables.size - 1)
        val widest = idealWidths.maxOrNull() ?: 0
        val fitsSideBySide = width == Constraints.Infinity || widest * measurables.size + gaps <= width
        if (fitsSideBySide) {
            val share = (width - gaps) / measurables.size
            val placeables = measurables.map {
                it.measure(Constraints.fixedWidth(share).copy(maxHeight = constraints.maxHeight))
            }
            val height = placeables.maxOf { it.height }
            layout(width, height) {
                var x = 0
                placeables.forEach {
                    it.placeRelative(x, (height - it.height) / 2)
                    x += share + gap
                }
            }
        } else {
            val placeables = measurables.map {
                it.measure(Constraints.fixedWidth(width).copy(maxHeight = constraints.maxHeight))
            }
            val height = placeables.sumOf { it.height } + gaps
            layout(width, height) {
                var y = 0
                placeables.asReversed().forEach {
                    it.placeRelative(0, y)
                    y += it.height + gap
                }
            }
        }
    }
}

private const val MAX_ACTIONS = 2
