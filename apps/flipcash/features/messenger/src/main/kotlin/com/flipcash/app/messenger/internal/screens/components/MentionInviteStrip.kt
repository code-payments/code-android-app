package com.flipcash.app.messenger.internal.screens.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.flipcash.app.messenger.internal.ChatViewModel
import com.flipcash.app.messenger.internal.invites.mention.MentionInviteAnnouncement
import com.flipcash.app.messenger.internal.invites.mention.MentionInviteOffer
import com.flipcash.app.messenger.internal.invites.mention.MentionInviteOffers
import com.flipcash.features.messenger.R
import com.flipcash.shared.chat.ui.ChatAnimations
import com.getcode.theme.CodeTheme
import com.getcode.theme.SwipeMetrics
import com.getcode.util.resources.icons.CentralIcon
import com.getcode.ui.components.FlipcashIcon
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonDefaults
import com.getcode.ui.components.button.FlipcashButtonSize
import com.getcode.ui.components.button.FlipcashButtonStyle
import com.getcode.ui.components.chat.ChatInputDefaults
import com.getcode.ui.core.rememberAnimationScale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

/**
 * Whether the invite strip steps aside: the composer is in use for something else, or the offer's
 * own tray is up. The offer is kept and the strip returns when this turns false.
 */
internal fun mentionInviteStripYields(
    state: ChatViewModel.State,
    attachSurfaceOut: Boolean,
    trayOpen: Boolean,
): Boolean = state.replyingTo != null ||
    state.editing != null ||
    state.mentionSuggestions.isNotEmpty() ||
    state.composerLink != null ||
    state.composerPhotos.isNotEmpty() ||
    attachSurfaceOut ||
    trayOpen

private val ShakeDistance = 6.dp

/** The strip docked above the composer field, plus what a screen reader hears as offers move. */
@Composable
internal fun MentionInviteStripSlot(
    offers: MentionInviteOffers,
    yields: (trayOpen: Boolean) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val offer by offers.strip.collectAsState()
    val tray by offers.tray.collectAsState()
    MentionInviteAnnouncements(offers)

    // Kept while the slot closes, so it doesn't shrink empty.
    var last by remember(offers) { mutableStateOf(offer) }
    offer?.let { last = it }

    val visible = offer != null && !yields(tray != null)
    // Seen only once the slot is showing it: an offer held back behind a reply was never offered.
    val onScreen = offer.takeIf { visible }
    LaunchedEffect(offers, onScreen) { onScreen?.let(offers::presented) }

    ComposerAccessorySlot(visible = visible) {
        val shown = last ?: return@ComposerAccessorySlot
        Box(
            modifier = modifier
                .fillMaxWidth()
                .clip(CodeTheme.shapes.medium)
                .background(ChatInputDefaults.TonalContainer)
                .heightIn(min = ChatInputDefaults.OutsideSize)
                .testTag("mention_invite_strip"),
            contentAlignment = Alignment.CenterStart,
        ) {
            // The card holds still while the next person fades in.
            AnimatedContent(
                targetState = shown,
                contentKey = { it.key },
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "mention invite",
            ) { current ->
                MentionInviteRow(offers, current)
            }
        }
    }
}

@Composable
private fun MentionInviteAnnouncements(offers: MentionInviteOffers) {
    val view = LocalView.current
    val sending = stringResource(R.string.announce_mentionInviteSending)
    val sent = stringResource(R.string.announce_mentionInviteSent)
    val unknown = stringResource(R.string.announce_mentionInvitePaymentUnknown)
    val paymentSent = stringResource(R.string.announce_mentionInvitePaymentSent)
    LaunchedEffect(offers, view) {
        offers.announcements.collect { announcement ->
            @Suppress("DEPRECATION")
            view.announceForAccessibility(
                when (announcement) {
                    MentionInviteAnnouncement.Sending -> sending
                    MentionInviteAnnouncement.Sent -> sent
                    MentionInviteAnnouncement.PaymentUnknown -> unknown
                    MentionInviteAnnouncement.PaymentSent -> paymentSent
                },
            )
        }
    }
}

@Composable
private fun MentionInviteRow(offers: MentionInviteOffers, offer: MentionInviteOffer) {
    val state by offer.state.collectAsState()
    val fee = if (offer.isPaid) {
        remember(offer) { offers.fee(offer) }.collectAsState(null).value
    } else {
        null
    }

    val view = LocalView.current
    val haptics = LocalHapticFeedback.current
    val reducesMotion by rememberUpdatedState(rememberAnimationScale().value == 0f)
    val failureAnnouncement = stringResource(R.string.error_mentionInviteNotSent)
    val shake = remember(offer) { Animatable(0f) }
    var washed by remember(offer) { mutableStateOf(false) }

    // The tray's swipe plays its own failure, so only the free button answers here.
    val failureId = state.failureId.takeUnless { offer.isPaid }
    LaunchedEffect(offer, failureId) {
        if (failureId == null) {
            shake.snapTo(0f)
            washed = false
            return@LaunchedEffect
        }
        if (offer.playedFailureId == failureId) return@LaunchedEffect
        offer.playedFailureId = failureId
        @Suppress("DEPRECATION")
        view.announceForAccessibility(failureAnnouncement)
        haptics.performHapticFeedback(HapticFeedbackType.Reject)
        if (!reducesMotion) {
            launch {
                shake.snapTo(0f)
                shake.animateTo(1f, tween(SwipeMetrics.ShakeDurationMillis, easing = LinearEasing))
                shake.snapTo(0f)
            }
        }
        washed = true
        delay(SwipeMetrics.FailureHoldMillis)
        washed = false
    }

    val washProgress by animateFloatAsState(
        targetValue = if (washed) 1f else 0f,
        animationSpec = tween(SwipeMetrics.FailureTintFadeMillis, easing = EaseOut),
        label = "mention invite failure wash",
    )

    val inFlight = state.phase == MentionInviteOffer.Phase.Sending ||
        state.phase == MentionInviteOffer.Phase.Sent
    val send = stringResource(R.string.action_sendInvite)
    val retry = stringResource(R.string.action_tryAgain)
    val title = when {
        offer.isPaid -> stringResource(R.string.action_viewInvite)
        failureId != null -> retry
        else -> send
    }
    // The free button holds the width of its longer title, so a failure doesn't move the row.
    val widthTitles = if (offer.isPaid) listOf(title) else listOf(send, retry)

    MentionInviteLayout(
        text = {
            Column {
                Text(
                    text = "@${offer.typedName}",
                    style = CodeTheme.typography.textSmall,
                    color = CodeTheme.colors.textMain,
                )
                Text(
                    text = fee?.let { stringResource(R.string.subtitle_mentionInviteFee, it.formatted()) }
                        ?: stringResource(R.string.subtitle_mentionInviteNotInGroup),
                    style = CodeTheme.typography.caption,
                    color = CodeTheme.colors.textSecondary,
                )
            }
        },
        action = { size ->
            val colors = FlipcashButtonDefaults.colors(FlipcashButtonStyle.Filled)
            // As the tray's buttons wash: a light theme's dark fill goes to solid red.
            val washedFill = if (CodeTheme.colors.isDark) {
                CodeTheme.colors.bannerError
                    .copy(alpha = SwipeMetrics.FailureTint)
                    .compositeOver(colors.containerColor)
            } else {
                CodeTheme.colors.bannerError
            }
            FlipcashButton(
                onClick = {
                    if (offer.isPaid) {
                        offers.openTray(offer)
                    } else {
                        offers.sendFree(offer)
                    }
                },
                modifier = Modifier
                    .graphicsLayer {
                        val p = shake.value
                        translationX = ShakeDistance.toPx() *
                            sin(p * SwipeMetrics.ShakeCount * 2f * PI.toFloat()) * (1f - p)
                    }
                    .testTag("mention_invite_strip_action"),
                size = size,
                enabled = offer.isPaid || state.phase == MentionInviteOffer.Phase.Ready,
                isLoading = !offer.isPaid && state.phase == MentionInviteOffer.Phase.Sending,
                isSuccess = !offer.isPaid && state.phase == MentionInviteOffer.Phase.Sent,
                containerColor = if (washProgress > 0f) {
                    lerp(colors.containerColor, washedFill, washProgress)
                } else {
                    Color.Unspecified
                },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    widthTitles.forEach {
                        Text(
                            text = it,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.alpha(0f).clearAndSetSemantics { },
                        )
                    }
                    Text(text = title, maxLines = 1, softWrap = false)
                }
            }
        },
        close = {
            val label = stringResource(R.string.cd_close)
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(
                        enabled = !inFlight,
                        role = Role.Button,
                        onClickLabel = label,
                        onClick = { offers.finish(offer) },
                    )
                    .alpha(if (inFlight) 0.25f else 1f)
                    .testTag("mention_invite_strip_close"),
                contentAlignment = Alignment.Center,
            ) {
                FlipcashIcon(
                    icon = CentralIcon.crossMedium,
                    contentDescription = label,
                    size = 16.dp,
                    tint = CodeTheme.colors.textSecondary,
                )
            }
        },
    )
}

private enum class Slot { Text, Pill, Wide, Close }

/**
 * One row when the handle, the subtitle and the action all fit at full width; otherwise the handle,
 * subtitle and close above a full-width action, so large type never clips either. Both action sizes
 * are composed and only the one that fits is measured and placed.
 */
@Composable
private fun MentionInviteLayout(
    text: @Composable () -> Unit,
    action: @Composable (FlipcashButtonSize) -> Unit,
    close: @Composable () -> Unit,
) {
    val gap = CodeTheme.dimens.grid.x2

    Layout(
        content = {
            Box(Modifier.layoutId(Slot.Text)) { text() }
            Box(Modifier.layoutId(Slot.Pill), propagateMinConstraints = true) {
                action(FlipcashButtonSize.Pill)
            }
            Box(Modifier.layoutId(Slot.Wide), propagateMinConstraints = true) {
                action(FlipcashButtonSize.Compact)
            }
            Box(Modifier.layoutId(Slot.Close)) { close() }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        val bySlot = measurables.associateBy { it.layoutId as Slot }
        val textSlot = bySlot.getValue(Slot.Text)
        val pillSlot = bySlot.getValue(Slot.Pill)
        val width = constraints.maxWidth
        val startPx = 14.dp.roundToPx()
        val gapPx = gap.roundToPx()
        val closeButton = bySlot.getValue(Slot.Close).measure(Constraints())

        val fits = startPx + textSlot.maxIntrinsicWidth(Constraints.Infinity) + gapPx +
            pillSlot.maxIntrinsicWidth(Constraints.Infinity) + closeButton.width <= width

        if (fits) {
            val pill = pillSlot.measure(Constraints())
            val label = textSlot.measure(
                Constraints(maxWidth = (width - startPx - gapPx - pill.width - closeButton.width).coerceAtLeast(0)),
            )
            val height = maxOf(
                maxOf(label.height, pill.height, closeButton.height) + 8.dp.roundToPx(),
                constraints.minHeight,
            )
            layout(width, height) {
                label.placeRelative(startPx, (height - label.height) / 2)
                pill.placeRelative(width - closeButton.width - pill.width, (height - pill.height) / 2)
                closeButton.placeRelative(width - closeButton.width, (height - closeButton.height) / 2)
            }
        } else {
            val label = textSlot.measure(
                Constraints(maxWidth = (width - startPx - closeButton.width).coerceAtLeast(0)),
            )
            val wide = bySlot.getValue(Slot.Wide).measure(
                Constraints.fixedWidth((width - startPx * 2).coerceAtLeast(0)),
            )
            val top = 10.dp.roundToPx()
            val spacing = 10.dp.roundToPx()
            val head = maxOf(label.height, closeButton.height)
            layout(width, top + head + spacing + wide.height + 12.dp.roundToPx()) {
                label.placeRelative(startPx, top)
                closeButton.placeRelative(width - closeButton.width, top)
                wide.placeRelative(startPx, top + head + spacing)
            }
        }
    }
}
