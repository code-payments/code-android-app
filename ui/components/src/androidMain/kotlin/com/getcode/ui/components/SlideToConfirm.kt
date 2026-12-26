package com.getcode.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.snapTo
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.InfiniteAnimationPolicy
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.getcode.theme.CodeTheme
import com.getcode.theme.DesignSystem
import com.getcode.theme.DurationBounce
import com.getcode.theme.SwipeMetrics
import com.getcode.ui.core.rememberAnimationScale
import com.getcode.ui.theme.CodeCircularProgressIndicator
import com.getcode.util.resources.icons.CentralIcon
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

object SlideToConfirmDefaults {
    /**
     * The track's label: one line in `textMedium` that shrinks to 70% before it ellipsizes, fading
     * out as the thumb travels ([swipeFraction] 0 at rest, 1 at the end), with the idle shimmer
     * sweeping across it.
     */
    @Composable
    fun Hint(
        text: String,
        swipeFraction: Float,
        modifier: Modifier = Modifier,
    ) {
        val shimmer = LocalSlideShimmer.current
        val style = CodeTheme.typography.textMedium
        // The band is a DstIn mask: only its alpha counts, so any opaque slot does.
        val mask = CodeTheme.colors.textMain
        val bandVisibility by animateFloatAsState(
            targetValue = if (shimmer.isRunning) 1f else 0f,
            animationSpec = tween(SwipeMetrics.ShimmerFadeMillis, easing = EaseOut),
            label = "shimmer band",
        )
        // The sweep runs only while the band shows; paused, the label sits evenly at the outside alpha.
        val sweep = if (shimmer.isOn && (shimmer.isRunning || bandVisibility > 0f)) {
            rememberInfiniteTransition(label = "shimmer").animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    tween(SwipeMetrics.ShimmerPeriodMillis, easing = LinearEasing),
                    RepeatMode.Restart,
                ),
                label = "shimmer sweep",
            )
        } else {
            null
        }
        Text(
            text = text,
            modifier = modifier
                .graphicsLayer {
                    alpha = 1f - swipeFraction.coerceIn(0f, 1f)
                    // Offscreen, so the band's mask multiplies the label and nothing under it.
                    if (shimmer.isOn) compositingStrategy = CompositingStrategy.Offscreen
                }
                .drawWithContent {
                    drawContent()
                    if (!shimmer.isOn) return@drawWithContent
                    val band = SwipeMetrics.ShimmerBandWidth.toPx()
                    // The band's centre runs from a band's width before the label to one after it.
                    val center = (size.width + band * 2) * (sweep?.value ?: 0f) - band / 2
                    val angle = SwipeMetrics.ShimmerAngle * PI.toFloat() / 180f
                    // Half the band plus the iOS band's 5 pt blur, which softens its edges.
                    val reach = band / 2 + 5.dp.toPx()
                    val axis = Offset(cos(angle), sin(angle)) * reach
                    val mid = Offset(center, size.height / 2)
                    val outside = SwipeMetrics.ShimmerLabelAlpha
                    val peak = outside + (1f - outside) * bandVisibility
                    drawRect(
                        brush = Brush.linearGradient(
                            0f to mask.copy(alpha = outside),
                            0.5f to mask.copy(alpha = peak),
                            1f to mask.copy(alpha = outside),
                            start = mid - axis,
                            end = mid + axis,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                },
            style = style,
            color = CodeTheme.colors.textMain,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            autoSize = TextAutoSize.StepBased(
                minFontSize = style.fontSize * SwipeMetrics.LabelMinimumScale,
                maxFontSize = style.fontSize,
                stepSize = 0.5.sp,
            ),
        )
    }

    /** The share of the track past which a release commits at any speed. */
    const val SnapThreshold = SwipeMetrics.CommitFraction

    /**
     * The commit rule, which decides when money moves: a release commits past 70% of the track at
     * any speed, or past 50% when the fling it starts would carry the thumb more than
     * [minimumFlingDistance] further on. At or below 50% nothing commits however fast, so a fling
     * from rest never sends. [fraction] is the thumb's share of its travel at release, and
     * [flingDistance] how far the platform's fling decay would carry it from there, in the same
     * unit as [minimumFlingDistance]. iOS's `SwipeControl.shouldCommit`.
     *
     * NEEDS ANDROID DEV SIGN-OFF before merge (redesign plan §7 call 9): before this rule, a
     * 1250 dp/s fling committed from anywhere on the track, rest included.
     */
    fun shouldCommit(fraction: Float, flingDistance: Float, minimumFlingDistance: Float): Boolean =
        fraction > SwipeMetrics.CommitFraction ||
            (fraction > SwipeMetrics.VelocityAssistFraction && flingDistance > minimumFlingDistance)
}

/** Whether the label's shimmer is drawn at all ([isOn]) and whether its band is sweeping ([isRunning]). */
@Immutable
private data class SlideShimmer(val isOn: Boolean, val isRunning: Boolean)

private val LocalSlideShimmer = staticCompositionLocalOf { SlideShimmer(isOn = false, isRunning = false) }

private enum class SlideAnchor { Start, End }

/** Where the control is in a commit. Loading and success come from the caller, not from here. */
private enum class SlidePhase {
    /** At rest or under the finger: the only phase that can commit. */
    Rest,

    /** Committed once: `onConfirm` has run and the thumb is parked until the caller finishes. */
    Committed,

    /** The caller reported the commit failed: the failure beat plays, then the control rests. */
    Failure,
}

/**
 * The slide-to-confirm control for a commit that moves money: a 64 dp capsule track with a tonal
 * thumb the user drags to the end. A release past 70% of the track, or past 50% with a fling,
 * calls [onConfirm] once ([SlideToConfirmDefaults.shouldCommit]); TalkBack's double tap calls it
 * through the same gate. A drag the system cancels never commits. The thumb then parks at the end,
 * with a spinner while [isLoading] and a check while [isSuccess]. If neither turns on within
 * 200 ms the commit counts as declined and the thumb returns to rest; otherwise it returns once
 * both are off again.
 *
 * It never calls [onConfirm] while [enabled] is false, while [isLoading] or [isSuccess] is true,
 * while a commit already waits on the caller, or until the thumb has settled back at rest; a drag
 * that began off rest never commits. [isFailure] turning on while a commit waits plays the
 * failure beat (a red track, a cross and a shake) before the thumb returns; the beat runs its full
 * length however soon [isFailure] turns off, and it must be off before the next commit.
 * [onProgress] reports the thumb's travel, 0 at rest to 1 at the end, on every frame it moves.
 * [trackShape] and [trackColor] default to the capsule and its faint `action` wash. [successTint] is
 * the check's colour and defaults to the thumb's `textMain`, as every caller has drawn it.
 */
@Composable
fun SlideToConfirm(
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    trackShape: Shape = CircleShape,
    trackColor: Color = CodeTheme.colors.action.copy(alpha = SwipeMetrics.TrackAlpha),
    enabled: Boolean = true,
    isLoading: Boolean = false,
    isSuccess: Boolean = false,
    successTint: Color = CodeTheme.colors.textMain,
    label: String = stringResource(R.string.action_swipeToPay),
    /** What TalkBack reads for the track in place of [label]; null reads [label]. */
    accessibilityLabel: String? = null,
    hint: @Composable BoxScope.(Float, PaddingValues, String) -> Unit = { swipe, padding, text ->
        SlideToConfirmDefaults.Hint(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(padding),
            swipeFraction = swipe,
            text = text,
        )
    },
    isFailure: Boolean = false,
    isWashed: Boolean = false,
    failureTrigger: Int = 0,
    onProgress: ((Float) -> Unit)? = null,
    /**
     * How the thumb seats at the end once a commit parks it; null seats on the snap-back spring, as
     * the control always has. The request tray seats on 0.2 s so the commit reads as a click.
     */
    seat: DurationBounce? = null,
) {
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val reduceMotion = rememberAnimationScale().value == 0f

    val currentOnConfirm by rememberUpdatedState(onConfirm)
    val currentOnProgress by rememberUpdatedState(onProgress)
    val canCommit = enabled && !isLoading && !isSuccess
    val currentCanCommit by rememberUpdatedState(canCommit)

    var phase by remember { mutableStateOf(SlidePhase.Rest) }
    // Whether the caller has picked up the waiting commit, with loading, success or failure.
    var callerResponded by remember { mutableStateOf(false) }
    val parked = phase != SlidePhase.Rest || isLoading || isSuccess
    val currentParked by rememberUpdatedState(parked)

    val state = remember { AnchoredDraggableState(initialValue = SlideAnchor.Start) }
    val snapSpec = remember(reduceMotion) { SwipeMetrics.SnapBack.spec<Float>(reduceMotion) }
    val seatSpec = remember(reduceMotion, seat) { seat?.spec<Float>(reduceMotion) ?: snapSpec }
    val decay = remember(density) { splineBasedDecay<Float>(density) }
    val minimumFling = with(density) { SwipeMetrics.VelocityAssistMinimum.toPx() }

    val dragInteractions = remember { MutableInteractionSource() }
    val isDragging by dragInteractions.collectIsDraggedAsState()
    var isPressed by remember { mutableStateOf(false) }
    val isTouching = isPressed || isDragging
    val lastGesture = remember { LastGesture() }
    // Whether the thumb has settled at Start since it last parked. Phase returns to Rest as the
    // thumb starts back, so phase alone would let a touch catch it still past 70%.
    var thumbHome by remember { mutableStateOf(true) }
    val canStart = canCommit && phase == SlidePhase.Rest && thumbHome

    // The one way into a commit, from a release or from TalkBack. Money moves only through here.
    val commit: () -> Boolean = {
        if (phase == SlidePhase.Rest && thumbHome && currentCanCommit) {
            phase = SlidePhase.Committed
            callerResponded = false
            haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
            currentOnConfirm()
            true
        } else {
            false
        }
    }
    val currentCommit by rememberUpdatedState(commit)

    val fling = remember(state, decay, snapSpec, minimumFling) {
        CommitFling(
            state = state,
            decay = decay,
            snapSpec = snapSpec,
            onRelease = { fraction, flingDistance ->
                when {
                    // Parked by a commit or by the caller: the parked effect owns the thumb.
                    currentParked -> true
                    // A system cancel (a shade pull, palm rejection) reaches here like a release.
                    lastGesture.lifted && lastGesture.fromStart &&
                        SlideToConfirmDefaults.shouldCommit(fraction, flingDistance, minimumFling) &&
                        currentCommit() -> true
                    else -> {
                        haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                        false
                    }
                }
            },
        )
    }

    var trackWidth by remember { mutableIntStateOf(0) }
    val insetPx = with(density) { SwipeMetrics.ThumbInset.toPx() }
    val innerWidth = (trackWidth - insetPx * 2).coerceAtLeast(0f)
    val innerHeight = with(density) { (SwipeMetrics.Height - SwipeMetrics.ThumbInset * 2).toPx() }
    // Never narrower than tall, so the resting thumb always covers the track's leading end.
    val thumbWidthPx = with(density) { SwipeMetrics.ThumbWidth.toPx() }
        .coerceAtLeast(innerHeight)
        .let { if (innerWidth > 0f) it.coerceAtMost(innerWidth) else it }
    val travel = (innerWidth - thumbWidthPx).coerceAtLeast(0f)
    val thumbWidth = with(density) { thumbWidthPx.toDp() }

    // End sits inside the track, where the thumb stops, so the fraction is the thumb's own travel.
    LaunchedEffect(travel) {
        if (trackWidth > 0) {
            state.updateAnchors(
                DraggableAnchors {
                    SlideAnchor.Start at 0f
                    SlideAnchor.End at travel
                },
                if (currentParked) SlideAnchor.End else SlideAnchor.Start,
            )
        }
    }

    val fraction by remember {
        derivedStateOf {
            val offset = state.offset
            val end = state.anchors.positionOf(SlideAnchor.End)
            if (offset.isNaN() || end.isNaN() || end <= 0f) 0f else (offset / end).coerceIn(0f, 1f)
        }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { fraction }.collect { currentOnProgress?.invoke(it) }
    }

    // The thumb goes to the end while parked and back to rest after. With reduced motion it fades
    // out and back in where it lands, rather than travelling.
    val thumbFade = remember { Animatable(1f) }
    LaunchedEffect(parked, travel) {
        if (parked) thumbHome = false
        if (state.anchors.size == 0) return@LaunchedEffect
        val target = if (parked) SlideAnchor.End else SlideAnchor.Start
        if (reduceMotion) {
            if (state.offset != state.anchors.positionOf(target)) {
                val half = tween<Float>(SwipeMetrics.ReduceMotionFadeMillis / 2, easing = EaseInOut)
                thumbFade.animateTo(0f, half)
                state.snapTo(target)
                thumbFade.animateTo(1f, half)
            }
        } else {
            state.animateTo(target, if (parked) seatSpec else snapSpec)
        }
        if (!parked) thumbHome = true
    }

    // A commit waits on the caller: if it never answers, the commit is declined after 200 ms (a
    // contract SendBackSheet relies on); once it has, the thumb returns as soon as it's done.
    val callerBusy = isLoading || isSuccess || isFailure
    LaunchedEffect(phase, callerBusy) {
        if (phase != SlidePhase.Committed) return@LaunchedEffect
        if (callerBusy) {
            callerResponded = true
            return@LaunchedEffect
        }
        if (!callerResponded) delay(SELF_RESET_MILLIS)
        phase = SlidePhase.Rest
    }

    // The failure beat: a red track, a cross in the thumb, a shake and a reject, then rest. The beat
    // is keyed on the phase alone, so a caller that clears isFailure mid-beat can't strand it.
    val shake = remember { Animatable(0f) }
    LaunchedEffect(phase, isFailure) {
        if (isFailure && phase == SlidePhase.Committed) phase = SlidePhase.Failure
    }
    LaunchedEffect(phase) {
        if (phase != SlidePhase.Failure) return@LaunchedEffect
        haptics.performHapticFeedback(HapticFeedbackType.Reject)
        if (!reduceMotion) {
            launch {
                shake.snapTo(0f)
                shake.animateTo(1f, tween(SwipeMetrics.ShakeDurationMillis, easing = LinearEasing))
            }
        }
        delay(SwipeMetrics.FailureHoldMillis)
        shake.snapTo(0f)
        phase = SlidePhase.Rest
    }
    // External failure trigger (used by SwipeCommit's retry mode, where the thumb returns to rest
    // while the track shakes, flashes red and announces the retry copy).
    LaunchedEffect(failureTrigger) {
        if (failureTrigger <= 0) return@LaunchedEffect
        haptics.performHapticFeedback(HapticFeedbackType.Reject)
        if (!reduceMotion) {
            shake.snapTo(0f)
            shake.animateTo(1f, tween(SwipeMetrics.ShakeDurationMillis, easing = LinearEasing))
            shake.snapTo(0f)
        }
    }
    // A retry swiped while the shake still plays settles the track at once.
    LaunchedEffect(isLoading) {
        if (isLoading && shake.value > 0f) {
            shake.snapTo(0f)
        }
    }

    // The idle nudge: a short push along the track every few seconds while nothing touches it.
    var isNudging by remember { mutableStateOf(false) }
    val nudgeOn = !parked && canCommit && thumbHome && !isTouching && !reduceMotion
    LaunchedEffect(nudgeOn) {
        isNudging = false
        if (nudgeOn) nudgeLoop { isNudging = it }
    }
    val nudge by animateDpAsState(
        targetValue = if (isNudging && nudgeOn) SwipeMetrics.NudgeDistance else 0.dp,
        animationSpec = SwipeMetrics.Nudge.spec(reduceMotion),
        label = "nudge",
    )

    // The thumb lifts under the finger; with reduced motion it dims instead.
    val wantsLift = isTouching && !parked && canCommit && thumbHome
    val lift by animateFloatAsState(
        targetValue = if (wantsLift && !reduceMotion) SwipeMetrics.PressScale else 1f,
        animationSpec = SwipeMetrics.Press.spec(reduceMotion),
        label = "press lift",
    )

    val trackFill by animateColorAsState(
        targetValue = if (phase == SlidePhase.Failure || isWashed) {
            CodeTheme.colors.bannerError.copy(alpha = SwipeMetrics.FailureTint)
        } else {
            trackColor
        },
        animationSpec = tween(SwipeMetrics.FailureTintFadeMillis, easing = EaseOut),
        label = "track fill",
    )
    // Opaque, so the label never shows through the thumb as it passes.
    val thumbColor = CodeTheme.colors.fillSelected
        .compositeOver(trackColor.compositeOver(CodeTheme.colors.backgroundMain))

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(SwipeMetrics.Height)
            .graphicsLayer {
                alpha = if (!enabled && !parked) SwipeMetrics.DisabledOpacity else 1f
                val p = shake.value
                translationX = SwipeMetrics.ShakeDistance.toPx() *
                    sin(p * SwipeMetrics.ShakeCount * 2f * PI.toFloat()) * (1f - p)
            }
            .onSizeChanged { trackWidth = it.width }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                // The label stays named while parked, when the hint is gone; the spinner adds progress.
                contentDescription = accessibilityLabel ?: label
                if (!canStart) disabled()
                onClick(label = label) { currentCommit() }
            }
            .pointerInput(Unit) {
                // Sees touch-down at once, alongside the drag, and never consumes anything.
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    lastGesture.lifted = false
                    // A drag that catches the thumb springing back from a release starts off rest.
                    lastGesture.fromStart = thumbHome &&
                        abs(state.offset - state.anchors.positionOf(SlideAnchor.Start)) < AT_START_TOLERANCE_PX
                    val active = !currentParked && currentCanCommit && thumbHome
                    isPressed = true
                    if (active) haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                    try {
                        var event: PointerEvent
                        do {
                            event = awaitPointerEvent(PointerEventPass.Initial)
                        } while (event.changes.any { it.pressed })
                        // Compose delivers a system cancel as a release that arrives already
                        // consumed; a finger that really lifted arrives here unconsumed.
                        lastGesture.lifted = event.changes.none { it.isConsumed }
                        // A tap that never dragged lets go here; a drag's release is the fling's.
                        if (active && !isDragging && !currentParked) {
                            haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                        }
                    } finally {
                        isPressed = false
                    }
                }
            }
            .anchoredDraggable(
                state = state,
                orientation = Orientation.Horizontal,
                enabled = canStart,
                interactionSource = dragInteractions,
                flingBehavior = fling,
            )
            .background(trackFill, trackShape)
            .padding(SwipeMetrics.ThumbInset),
    ) {
        if (!parked) {
            CompositionLocalProvider(
                LocalSlideShimmer provides SlideShimmer(
                    isOn = !reduceMotion,
                    isRunning = canCommit && !isTouching,
                ),
            ) {
                // Centred in the free track beside the resting thumb, so a large font size gets the
                // whole run before the label ellipsizes.
                hint(fraction, PaddingValues(start = thumbWidth, end = CodeTheme.dimens.staticGrid.x4), label)
            }
        }

        Thumb(
            phase = phase,
            isLoading = isLoading,
            isSuccess = isSuccess,
            successTint = successTint,
            color = thumbColor,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .width(thumbWidth)
                .offset {
                    val offset = state.offset.takeUnless { it.isNaN() } ?: 0f
                    IntOffset(x = offset.roundToInt() + nudge.roundToPx(), y = 0)
                }
                .graphicsLayer {
                    scaleX = lift
                    scaleY = lift
                    alpha = thumbFade.value * (if (wantsLift && reduceMotion) SwipeMetrics.PressDim else 1f)
                },
        )
    }
}

/** The tonal capsule: an arrow at rest, then the commit's spinner, check or cross. Every swap snaps. */
@Composable
private fun Thumb(
    phase: SlidePhase,
    isLoading: Boolean,
    isSuccess: Boolean,
    successTint: Color,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = rememberAnimationScale().value == 0f
    Box(
        modifier = modifier
            .height(SwipeMetrics.Height - SwipeMetrics.ThumbInset * 2)
            .background(color, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        when {
            phase == SlidePhase.Failure -> FlipcashIcon(
                icon = CentralIcon.crossMedium,
                size = SwipeMetrics.ArrowSize,
                tint = CodeTheme.colors.textMain,
            )
            isSuccess -> FlipcashIcon(
                icon = CentralIcon.checkmark1,
                size = StateGlyphSize,
                tint = successTint,
            )
            // Reduce Motion: a still three-quarter ring in place of the spinning one.
            isLoading && reduceMotion -> CodeCircularProgressIndicator(
                progress = 0.75f,
                modifier = Modifier.size(StateGlyphSize),
                color = CodeTheme.colors.textSecondary,
                strokeWidth = CodeTheme.dimens.thickBorder,
            )
            isLoading -> CodeCircularProgressIndicator(
                modifier = Modifier.size(StateGlyphSize),
                color = CodeTheme.colors.textSecondary,
                strokeWidth = CodeTheme.dimens.thickBorder,
            )
            else -> FlipcashIcon(
                icon = CentralIcon.arrowRight,
                size = SwipeMetrics.ArrowSize,
                tint = CodeTheme.colors.textMain,
            )
        }
    }
}

/**
 * The touch gesture last seen on the track: whether it began with the thumb at rest at Start, and
 * whether it ended with a finger lifting rather than a system cancel.
 */
private class LastGesture {
    var fromStart: Boolean = false
    var lifted: Boolean = false
}

/**
 * Applies the commit rule when the finger lifts. [onRelease] gets the thumb's fraction of its
 * travel and how far the release's fling would carry it, and answers whether the thumb stays: a
 * commit stays (the parked effect carries it to the end); anything else springs back to rest on
 * the release's velocity.
 */
private class CommitFling(
    private val state: AnchoredDraggableState<SlideAnchor>,
    private val decay: DecayAnimationSpec<Float>,
    private val snapSpec: AnimationSpec<Float>,
    private val onRelease: (fraction: Float, flingDistance: Float) -> Boolean,
) : FlingBehavior {
    override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
        val offset = state.offset.takeUnless { it.isNaN() } ?: return initialVelocity
        val end = state.anchors.positionOf(SlideAnchor.End)
        val fraction = if (end > 0f) (offset / end).coerceIn(0f, 1f) else 0f
        val flingDistance = decay.calculateTargetValue(0f, initialVelocity)
        if (onRelease(fraction, flingDistance)) return 0f
        var previous = offset
        animate(offset, 0f, initialVelocity, snapSpec) { value, _ ->
            scrollBy(value - previous)
            previous = value
        }
        return 0f
    }
}

/** Nudges every few seconds until cancelled. UI tests skip infinite work, so there it never starts. */
private suspend fun nudgeLoop(setNudging: (Boolean) -> Unit) {
    val loop: suspend () -> Unit = {
        delay(SwipeMetrics.NudgeFirstDelayMillis)
        while (true) {
            setNudging(true)
            delay(SwipeMetrics.NudgeHoldMillis)
            setNudging(false)
            delay(SwipeMetrics.NudgeIntervalMillis)
        }
    }
    val policy = currentCoroutineContext()[InfiniteAnimationPolicy]
    if (policy != null) policy.onInfiniteOperation { loop() } else loop()
}

/** A spring for this duration and bounce; reduced motion keeps the duration and drops the bounce. */
private fun <T> DurationBounce.spec(reduceMotion: Boolean): AnimationSpec<T> =
    spring(dampingRatio = if (reduceMotion) 1f else dampingRatio, stiffness = stiffness)

/** How close to Start counts as there: a release's snap-back sums its steps and can stop a hair off. */
private const val AT_START_TOLERANCE_PX = 0.5f

/** How long a commit waits for the caller to turn on loading before it counts as declined. */
private const val SELF_RESET_MILLIS = 200L

/** The spinner and check, at the size the buttons draw them. */
private val StateGlyphSize = 20.dp

@Preview
@Composable
private fun InteractivePreview() {
    var isLoading by remember { mutableStateOf(false) }
    var isSuccess by remember { mutableStateOf(false) }
    DesignSystem {
        Column(
            modifier = Modifier
                .background(CodeTheme.colors.backgroundMain)
                .padding(horizontal = 20.dp, vertical = 30.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            SlideToConfirm(
                isLoading = isLoading,
                isSuccess = isSuccess,
                onConfirm = { isLoading = true },
                label = "Swipe to Send",
            )

            LaunchedEffect(isLoading) {
                if (isLoading) {
                    delay(1500)
                    isLoading = false
                    isSuccess = true
                }
            }

            LaunchedEffect(isSuccess) {
                if (isSuccess) {
                    delay(1500)
                    isSuccess = false
                }
            }
        }
    }
}

@Preview
@Composable
private fun StatesPreview() {
    DesignSystem {
        Column(
            modifier = Modifier
                .background(CodeTheme.colors.backgroundMain)
                .padding(horizontal = 20.dp, vertical = 30.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            SlideToConfirm(onConfirm = {}, label = "Swipe to Send")
            SlideToConfirm(onConfirm = {}, enabled = false, label = "Disabled")
            SlideToConfirm(onConfirm = {}, isLoading = true, label = "Loading")
            SlideToConfirm(onConfirm = {}, isSuccess = true, label = "Success")
        }
    }
}
