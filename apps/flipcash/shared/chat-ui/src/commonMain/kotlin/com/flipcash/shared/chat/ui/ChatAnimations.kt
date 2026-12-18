package com.flipcash.shared.chat.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.Color

// All chat animation spring specs in one place.
object ChatAnimations {
    // Message bubble insertion — scale from [insertionScale] about the bottom corner on the sender's
    // side, plus opacity and [insertionRise].
    // Matches iOS insertion: .spring(duration: 0.27, bounce: 0.15).
    val insertion: SpringSpec<Float> = spring(dampingRatio = 0.85f, stiffness = 542f)
    const val insertionScale = 0.9f
    // How far below its slot a newly appended row starts, as a share of its own height. It rides
    // up into place rather than fading in over the row above. iOS insertionRise.
    const val insertionRise = 0.35f
    // The transcript riding up to make room for a new row. The same stiffness as [insertion] so the
    // rows and the new message move together, but without the bounce: the list can't scroll past
    // its newest message, so an overshoot would be clipped and the swing back would leave it short.
    val insertionPush: SpringSpec<Float> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 542f)

    // Rows resizing in place (a receipt moving on, a reaction): glides to the new layout and never
    // bounces. Matches iOS reflow: .spring(duration: 0.35, bounce: 0).
    private const val ReflowStiffness = 322f
    internal val reflowIntSize: SpringSpec<IntSize> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = ReflowStiffness)
    internal val reflowFloat: SpringSpec<Float> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = ReflowStiffness)
    val reflowDp: SpringSpec<Dp> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = ReflowStiffness)

    // Typing indicator entry/exit — scale from 0.95 + opacity.
    val typingIndicator: SpringSpec<Float> = spring(dampingRatio = 0.73f, stiffness = Spring.StiffnessHigh)

    // The typing row's own height opening as it joins the transcript and closing as it leaves, the
    // rows above riding with it. The push's spring, so the dots and a message arriving under them
    // move the transcript the same way.
    val typingRowHeight: SpringSpec<Float> = insertionPush

    // An incoming message growing out of the typing bubble it replaces: the bubble's outline grows
    // from the dots' to its own, the content fades in behind it, and the dots fade where they stood.
    // iOS fromTyping: .spring(duration: 0.20, bounce: 0.21), fromTypingTextDelay 0.058,
    // fromTypingTextFade 0.155, fromTypingDotsFade 0.08.
    val fromTyping: SpringSpec<Float> = spring(dampingRatio = 0.79f, stiffness = 987f)
    const val fromTypingTextDelayMs = 58
    const val fromTypingTextFadeMs = 155
    const val fromTypingDotsFadeMs = 80

    // Money menu: iOS .spring(duration: 0.27, bounce: 0.15) in, 0.20 with no bounce out.
    val moneyMenuEnter: SpringSpec<Float> = spring(dampingRatio = 0.85f, stiffness = 542f)
    val moneyMenuExit: SpringSpec<Float> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 987f)
    val moneyMenuDropFade: TweenSpec<Float> = tween(150, easing = EaseOut)

    // Action bar <-> composer swap — scale from 0.95 + opacity.
    val composerSwap: SpringSpec<Float> = spring(dampingRatio = 0.69f, stiffness = Spring.StiffnessHigh)

    // Controls that pop in and out in place: the camera's ··· stack and the + returning after a
    // capture. Scale from [reactionEnterScale] + opacity. iOS swap: .spring(duration: 0.27, bounce: 0.31).
    val swap: SpringSpec<Float> = spring(dampingRatio = 0.69f, stiffness = 541f)

    // Delivered label appearance — scale from 0.95 + opacity.
    // Matches iOS deliveredSpring: .spring(duration: 0.4, bounce: 0.12).
    val delivered: SpringSpec<Float> = spring(dampingRatio = 0.88f, stiffness = 250f)

    // Delivered -> Read label swap — scale + opacity.
    val readSwap: SpringSpec<Float> = spring(dampingRatio = 0.74f, stiffness = Spring.StiffnessHigh)

    // Long-press lift — the row dips under the finger, then springs up while it stands selected.
    // Matches the scale UIKit's context menu gives its preview on iOS.
    val lift: SpringSpec<Float> = spring(dampingRatio = 0.68f, stiffness = 600f)

    // Reply mode entry/exit — the bar grows a strip on top of itself and shrinks back.
    // Matches iOS replySurface: .spring(duration: 0.22, bounce: 0).
    //
    // No bounce, and that is the point: the transcript's bottom inset tracks the bar's height every
    // frame, so an overshoot here drags every message past where it settles and back.
    val replySurface: SpringSpec<Float> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 816f)
    // The same spring for a card that resizes while another one opens or closes beside it: the
    // mention list giving up a row to the reply strip moves with the strip, not ahead of it.
    val replySurfaceDp: SpringSpec<Dp> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 816f)
    val replySurfaceIntOffset: SpringSpec<IntOffset> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 816f)

    // Reply mode and mention list, enter and exit: the card is revealed by this spring running 0 to 1
    // and back, with the content clipped by the moving edge (see ComposerAccessorySlot). Nothing
    // fades in, because the clip edge uncovering the card is the whole effect and a fade on top of
    // it reads as a second animation; going away it does fade, so the card dissolves rather than
    // being sliced off by an edge moving over content that is still fully opaque.
    //
    // Not expandVertically/shrinkVertically: those report their target size to a lookahead pass,
    // and the scaffold reads the bar's height from that pass to inset the transcript, so the
    // transcript would jump to the finished height on the first frame of an enter.

    // The flash a jump leaves on the message it landed on: white at full, held long enough to be
    // caught by an eye still following the scroll, then faded off.
    //
    // A tween rather than a spring, unlike everything above it: this one runs from full to nothing
    // with no competing target to be interrupted by, so there is no settling for a spring to
    // express — only a rate, and a linear one is what reads as a light going out.
    const val attentionHoldMs = 250L
    val attentionFade: TweenSpec<Float> = tween(durationMillis = 750, easing = LinearEasing)

    // The jump-to-bottom button. Stiffness is (2pi / response)^2, damping ratio is 1 - bounce.
    // It fades only, as iOS chat v2's does: a scale under the button's surface reads as a shrinking
    // copy of the screen. Entering — iOS jumpEnter: .spring(response: 0.3, bounce: 0.25).
    val jumpEnter: SpringSpec<Float> = spring(dampingRatio = 0.75f, stiffness = 439f)
    // Leaving — iOS jumpExit: .easeIn(duration: 0.15). An accelerating tween with no bounce, so the
    // button doesn't rebound as it goes.
    val jumpExit: TweenSpec<Float> = tween(durationMillis = 150, easing = FastOutLinearInEasing)
    // Its unread badge arriving, [badgeEnterDelayMs] after the button — iOS badgeEnter:
    // .spring(response: 0.25, bounce: 0.4), from 0, delayed 0.06s. Springs carry no delay in Compose,
    // so the caller holds the badge back that long.
    val badgeEnter: SpringSpec<Float> = spring(dampingRatio = 0.6f, stiffness = 631f)
    const val badgeEnterDelayMs = 60L
    // The badge's 1 -> [badgeBumpScale] -> 1 bump when the count goes up. iOS badgeBump is the same
    // spring as badgeEnter: .spring(response: 0.25, bounce: 0.4).
    val badgeBump: SpringSpec<Float> = spring(dampingRatio = 0.6f, stiffness = 631f)
    const val badgeBumpScale = 1.15f

    // Receipt label exit when a new message is sent — the row closes the gap on [reflow] while the
    // line fades out fast enough to be gone before the bubble below reaches it. iOS
    // receiptExitFade: 0.065 s, easeOut.
    val receiptExit: ExitTransition =
        shrinkVertically(reflowIntSize) + fadeOut(tween(durationMillis = 65, easing = EaseOut))
    // Its arrival on the row below, on the same spring, so one row grows as the other shrinks.
    val receiptEnter: EnterTransition = expandVertically(reflowIntSize) + fadeIn(reflowFloat)

    // Reaction pills, from iOS ChatMotion's reaction springs and scales.
    // A pill arriving — iOS reaction: .spring(duration: 0.32, bounce: 0.35), from 40%.
    val reactionEnter: SpringSpec<Float> = spring(dampingRatio = 0.65f, stiffness = 386f)
    const val reactionEnterScale = 0.4f
    // A pill leaving — iOS reactionExit: .spring(duration: 0.2, bounce: 0), to 60%. Quicker than
    // its arrival and without overshoot, so it doesn't read as the pill coming back.
    val reactionExit: SpringSpec<Float> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 987f)
    const val reactionExitScale = 0.6f
    // Pills sliding to make room and the row resizing — iOS reactionReflow, which is reflow.
    val reactionReflowOffset: SpringSpec<IntOffset> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = ReflowStiffness)
    val reactionReflowHeight: SpringSpec<Int> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = ReflowStiffness)
    // A count or selected state changing in place — iOS reactionChange: .spring(duration: 0.24, bounce: 0).
    val reactionChange: SpringSpec<Float> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 685f)
    val reactionChangeColor: SpringSpec<Color> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 685f)
    val reactionChangeDp: SpringSpec<Dp> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 685f)
    val reactionChangeOffset: SpringSpec<IntOffset> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 685f)
    val reactionChangeSize: SpringSpec<IntSize> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 685f)

    // A chat-list row's subtitle changing (the "Typing…" and last-message swap, a fresh preview) —
    // iOS RecipientRow: .easeInOut(duration: 0.2). A cross-fade with no target to retarget mid-flight.
    val rowSubtitleFade: TweenSpec<Float> = tween(durationMillis = 200, easing = EaseInOut)
}
