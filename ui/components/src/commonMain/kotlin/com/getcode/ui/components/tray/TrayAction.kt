package com.getcode.ui.components.tray

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.getcode.theme.ButtonMetrics
import com.getcode.theme.CodeTheme
import com.getcode.theme.LocalDarkColorScheme
import com.getcode.theme.ProvideColorScheme
import com.getcode.theme.SwipeMetrics
import com.getcode.ui.components.SwipeRetry
import com.getcode.ui.components.button.ButtonLabel
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonDefaults
import com.getcode.ui.components.button.FlipcashButtonStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

/**
 * One of a tray's actions: its [title], its [role], its progress and what it does.
 *
 * A tray holds one or two capsule buttons, side by side with the secondary on the left, or stacked
 * with the primary on top when a title wouldn't fit whole in its half. The right-hand action keeps
 * its place across a flow's steps, and a change of title cross-fades in place. While [isLoading]
 * or [isSuccess] the button shows progress and never calls [onClick] (`FlipcashButton`'s gate).
 * A swipe action ([TrayAction.swipe]) stands alone in the bar in place of the buttons.
 */
@Immutable
class TrayAction private constructor(
    val title: String,
    val role: Role,
    val enabled: Boolean,
    val isLoading: Boolean,
    val isSuccess: Boolean,
    val failure: Failure?,
    val testTag: String?,
    /** Draw this button in the dark scheme whatever the page's is: a white primary in light too. */
    val onDark: Boolean,
    internal val perform: Perform,
) {
    /**
     * Creates a tap button; [isLoading] and [isSuccess] show progress and disable the button while
     * active, and a [failure] shows while idle. A tap cannot ask for [Role.Swipe] (coerced to
     * [Role.Primary]); use [TrayAction.swipe] for a swipe action.
     */
    constructor(
        title: String,
        role: Role = Role.Primary,
        enabled: Boolean = true,
        isLoading: Boolean = false,
        isSuccess: Boolean = false,
        failure: Failure? = null,
        testTag: String? = null,
        onDark: Boolean = false,
        onClick: () -> Unit,
    ) : this(
        title = title,
        role = if (role == Role.Swipe) Role.Primary else role,
        enabled = enabled,
        isLoading = isLoading,
        isSuccess = isSuccess,
        failure = failure,
        testTag = testTag,
        onDark = onDark,
        perform = Perform.Tap(onClick),
    )

    /** How an action is weighted against the other action in its tray. */
    enum class Role {
        /** The `action` capsule on the right: the action the tray exists for. */
        Primary,

        /** The quiet capsule on the left: the alternative, such as declining. */
        Secondary,

        /** The primary's place in a `bannerError` capsule: an action that can't be undone. */
        Destructive,

        /**
         * A `SlideToConfirm` across the whole bar, for a send that moves money; the X is the only
         * way out of its tray.
         */
        Swipe,
    }

    /**
     * A failed tap the button shows: it shakes, washes red under its title, relabels itself, and
     * announces [announcement]. Each new [id] plays once; pass a stable counter/id from state when
     * constructing inline during composition so recomposition doesn't replay the beat, or omit [id]
     * when storing the instance in state.
     */
    @Immutable
    data class Failure(
        val title: String,
        val announcement: String,
        val id: Long = nextFailureId(),
    )

    internal sealed interface Perform {
        data class Tap(val onClick: () -> Unit) : Perform
        data class Swipe(
            val retry: SwipeRetry?,
            val action: suspend () -> Unit,
            val completion: (suspend () -> Unit)?,
        ) : Perform
    }

    /**
     * The action's place in the bar, left to right. The primary, destructive and swipe share one,
     * so a step that swaps them keeps the same slot.
     */
    internal val slot: Int
        get() = when (role) {
            Role.Secondary -> 0
            Role.Primary, Role.Destructive, Role.Swipe -> 1
        }

    internal val buttonStyle: FlipcashButtonStyle
        get() = when (role) {
            Role.Primary, Role.Swipe -> FlipcashButtonStyle.Filled
            Role.Secondary -> FlipcashButtonStyle.Subtle
            Role.Destructive -> FlipcashButtonStyle.Destructive
        }

    companion object {
        /**
         * Creates a swipe action that fills the bar alone: runs [action] on commit and [completion]
         * once its check has shown for a second. With [retry], a `SwipeControlFailure` relabels the
         * track and returns the thumb to rest instead of showing the cross. Callers must map
         * user-visible send errors to `SwipeControlFailure`; any other exception resets silently.
         */
        fun swipe(
            title: String,
            retry: SwipeRetry? = null,
            enabled: Boolean = true,
            testTag: String? = null,
            action: suspend () -> Unit,
            completion: (suspend () -> Unit)? = null,
        ): TrayAction = TrayAction(
            title = title,
            role = Role.Swipe,
            enabled = enabled,
            isLoading = false,
            isSuccess = false,
            failure = null,
            testTag = testTag,
                onDark = false,
            perform = Perform.Swipe(retry = retry, action = action, completion = completion),
        )

        /** [actions] in the bar's left-to-right order. */
        internal fun ordered(actions: List<TrayAction>): List<TrayAction> = actions.sortedBy { it.slot }
    }
}

/**
 * A tray's [actions] (at most two) side by side at equal widths, the secondary on the left, or
 * stacked full width with the primary on top when a title wouldn't fit whole in its share. A swipe
 * action stands alone across the whole bar and starts at rest on each new [stepIdentity].
 * [onSendInFlightChanged] covers a swipe's whole send, its check and completion included;
 * [onSendHoldsTrayChanged] reports whether the swipe holds its tray (`SwipeCommit.holdsTray`).
 * While [enabled] is false no action can start, on top of each action's own [TrayAction.enabled].
 */
@Composable
fun TrayActionBar(
    actions: List<TrayAction>,
    modifier: Modifier = Modifier,
    stepIdentity: Any = 0,
    enabled: Boolean = true,
    onSendInFlightChanged: ((Boolean) -> Unit)? = null,
    onSendHoldsTrayChanged: ((Boolean) -> Unit)? = null,
) {
    val swipe = actions.firstOrNull { it.role == TrayAction.Role.Swipe }
    val swipePerform = swipe?.perform as? TrayAction.Perform.Swipe
    if (swipe != null && swipePerform != null) {
        key(stepIdentity) {
            TraySwipeControl(
                title = swipe.title,
                retry = swipePerform.retry,
                enabled = swipe.enabled && enabled,
                testTag = swipe.testTag,
                action = swipePerform.action,
                completion = swipePerform.completion,
                onInFlightChanged = { onSendInFlightChanged?.invoke(it) },
                onHoldsTrayChanged = { onSendHoldsTrayChanged?.invoke(it) },
                modifier = modifier,
            )
        }
        return
    }

    val ordered = TrayAction.ordered(actions).take(MAX_ACTIONS)
    // Each button's width with the wider of its title and failure title at full size, so a failure
    // relabeling never resizes or re-stacks the bar.
    val measurer = rememberTextMeasurer()
    val labelStyle = FlipcashButtonDefaults.labelStyle
    val sidePadding = with(LocalDensity.current) { (ButtonMetrics.HorizontalInset * 2).roundToPx() }
    val idealWidths = ordered.map { action ->
        val baseWidth = measurer.measure(action.title, labelStyle, maxLines = 1).size.width
        val failureWidth = action.failure?.let {
            measurer.measure(it.title, labelStyle, maxLines = 1).size.width
        } ?: 0
        maxOf(baseWidth, failureWidth) + sidePadding
    }
    TrayActionLayout(spacing = TrayMetrics.ActionGap, idealWidths = idealWidths, modifier = modifier) {
        ordered.forEach { action ->
            key(action.slot) {
                if (action.onDark) {
                    // On a light tray the white capsule needs the tray's own outline to show.
                    val edge = if (CodeTheme.colors.isDark) {
                        Modifier
                    } else {
                        Modifier.border(1.dp, CodeTheme.colors.border, CircleShape)
                    }
                    ProvideColorScheme(LocalDarkColorScheme.current) {
                        TrayActionButton(action = action, enabled = action.enabled && enabled, modifier = edge)
                    }
                } else {
                    TrayActionButton(action = action, enabled = action.enabled && enabled)
                }
            }
        }
    }
}

/** One capsule button of the bar, with the shake, red wash and announcement of its failure. */
@Composable
private fun TrayActionButton(action: TrayAction, enabled: Boolean, modifier: Modifier = Modifier) {
    val reducesMotion = rememberTrayReducesMotion()
    val haptics = LocalHapticFeedback.current
    val announcer = rememberTrayAnnouncer()
    val scope = rememberCoroutineScope()
    val shake = remember { Animatable(0f) }
    var isWashed by remember { mutableStateOf(false) }

    LaunchedEffect(action.failure) {
        val failure = action.failure
        if (failure == null) {
            shake.snapTo(0f)
            isWashed = false
            return@LaunchedEffect
        }
        announcer(failure.announcement)
        haptics.performHapticFeedback(HapticFeedbackType.Reject)
        if (!reducesMotion) {
            launch {
                shake.snapTo(0f)
                shake.animateTo(1f, tween(SwipeMetrics.ShakeDurationMillis, easing = LinearEasing))
                shake.snapTo(0f)
            }
        }
        isWashed = true
        delay(SwipeMetrics.FailureHoldMillis)
        isWashed = false
    }

    val washProgress by animateFloatAsState(
        targetValue = if (isWashed) 1f else 0f,
        animationSpec = tween(SwipeMetrics.FailureTintFadeMillis, easing = EaseOut),
        label = "TrayAction failure wash",
    )
    // The wash sits under the label so the title keeps its contrast. On a light-mode Primary
    // capsule, `action` is near-black and 35% red over black reads as muddy brown, so wash to
    // solid `bannerError` while keeping the white `textAction` label crisp throughout the fade.
    val styleColors = FlipcashButtonDefaults.colors(action.buttonStyle)
    val isLightPrimary = !CodeTheme.colors.isDark && action.role == TrayAction.Role.Primary
    val washedFill = if (isLightPrimary) {
        CodeTheme.colors.bannerError
    } else {
        CodeTheme.colors.bannerError
            .copy(alpha = SwipeMetrics.FailureTint)
            .compositeOver(styleColors.containerColor)
    }
    val containerColor = if (washProgress > 0f) {
        lerp(styleColors.containerColor, washedFill, washProgress)
    } else {
        Color.Unspecified
    }

    val displayTitle = action.failure?.title ?: action.title
    FlipcashButton(
        onClick = {
            if (action.perform is TrayAction.Perform.Tap) {
                // Settle a shake still playing, as a tap on Try Again does.
                scope.launch { shake.snapTo(0f) }
                action.perform.onClick()
            }
        },
        modifier = modifier
            .graphicsLayer {
                val p = shake.value
                translationX = SwipeMetrics.ShakeDistance.toPx() *
                    sin(p * SwipeMetrics.ShakeCount * 2f * PI.toFloat()) * (1f - p)
            }
            .then(action.testTag?.let { Modifier.testTag(it) } ?: Modifier),
        style = action.buttonStyle,
        enabled = enabled,
        isLoading = action.isLoading,
        isSuccess = action.isSuccess,
        containerColor = containerColor,
    ) {
        AnimatedContent(
            targetState = displayTitle,
            transitionSpec = TrayMotion.fadeTransition(MaterialTheme.motionScheme),
            contentAlignment = Alignment.Center,
            label = "TrayAction title",
        ) { title ->
            ButtonLabel(title)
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

private var failureSequence = 0L
private fun nextFailureId(): Long = ++failureSequence
