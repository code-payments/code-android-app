package com.flipcash.app.messenger.internal.screens.components

import androidx.compose.foundation.layout.Arrangement
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.tokens.TokenPurpose
import com.flipcash.app.core.ui.TokenSelectionPill
import com.flipcash.app.messenger.internal.invites.mention.MentionInviteOffer
import com.flipcash.app.messenger.internal.invites.mention.MentionInviteOffers
import com.flipcash.app.messenger.internal.invites.mention.PaidSendOutcome
import com.flipcash.features.messenger.R
import com.getcode.navigation.core.CodeNavigator
import com.getcode.navigation.scenes.InWindowTraySheet
import com.getcode.navigation.scenes.rememberInWindowSheetState
import com.getcode.opencode.model.financial.Token
import com.getcode.theme.CodeTheme
import com.getcode.theme.SwipeMetrics
import com.getcode.ui.components.SwipeControlFailure
import com.getcode.ui.components.SwipeRetry
import com.getcode.ui.components.tray.LocalTraySendInFlight
import com.getcode.ui.components.tray.TrayAction
import com.getcode.ui.components.tray.TrayMetrics
import com.getcode.ui.components.tray.TrayPage
import com.getcode.ui.components.tray.TrayStack
import com.getcode.ui.components.tray.rememberTrayFlow
import com.getcode.ui.utils.rememberKeyboardController
import kotlinx.coroutines.delay

/** Ends a swipe without a cross or a retry: the tray already says what happened, or nothing did. */
private class SwipeRestsSilently : Exception()

/** The offer whose tray last opened the currency picker. */
private class PickerLaunch {
    var offer: MentionInviteOffer? = null
}

/**
 * The paid invite's tray, over the conversation while [MentionInviteOffers.tray] holds an offer.
 * It takes the keyboard down, and gives it back through [onRestoreKeyboard] when the sender closes
 * it. A tray dropped from outside, as the screen leaves, restores nothing.
 *
 * It also tells [offers] when the conversation leaves the screen: popped, or covered by another
 * destination. The currency picker it opens through [navigator] is not leaving, nor is recreation.
 *
 * What a send holds shut and how it closes come from the offer, not from the swipe control, so a
 * tray composed again mid-send is still busy and still finishes.
 */
@Composable
internal fun MentionInviteTrayHost(
    offers: MentionInviteOffers,
    navigator: CodeNavigator,
    onRestoreKeyboard: () -> Unit,
) {
    val current by offers.tray.collectAsState()
    val keyboard = rememberKeyboardController()
    val activity = LocalActivity.current
    val picker = remember(offers) { PickerLaunch() }
    val onSelectToken: () -> Unit = {
        picker.offer = current
        navigator.push(AppRoute.Sheets.TokenSelection(TokenPurpose.Select))
    }

    DisposableEffect(offers) {
        onDispose {
            // The tray's own picker is a root sheet that takes the chat out of composition; the
            // sender comes straight back to the tray, so that is not leaving. A picker opened from
            // anywhere else is.
            val picking = picker.offer != null && picker.offer === offers.tray.value &&
                navigator.rootNavigator.currentRouteKey is AppRoute.Sheets.TokenSelection
            if (!picking && activity?.isChangingConfigurations != true) offers.leave()
        }
    }

    val offer = current ?: return
    key(offer.key) {
        LaunchedEffect(Unit) {
            if (offer.keyboardWasUp == null) offer.keyboardWasUp = keyboard.visible
            keyboard.hide()
        }

        val state by offer.state.collectAsState()
        // Shut for as long as money is out, and on the two outcomes only the X may dismiss.
        val sheet = rememberInWindowSheetState(isLocked = { state.phase != MentionInviteOffer.Phase.Ready })
        val closed: () -> Unit = {
            offers.finish(offer)
            offers.trayGone()
            if (offer.keyboardWasUp == true) onRestoreKeyboard()
        }

        // Whether this composition's swipe control is the one running the send.
        var swipedHere by remember { mutableStateOf(false) }
        val terminal = state.phase == MentionInviteOffer.Phase.PaymentUnknown ||
            state.phase == MentionInviteOffer.Phase.PaymentSent
        // The X on a final state, which the locked sheet would refuse to act on itself.
        var dismissed by remember { mutableStateOf(false) }
        val sent = state.phase == MentionInviteOffer.Phase.Sent
        // Closes once, after a success or that X, however many times the tray is composed.
        LaunchedEffect(sent || dismissed) {
            if (!sent && !dismissed) return@LaunchedEffect
            if (sent) delay(SwipeMetrics.SuccessHoldMillis)
            sheet.hide()
            closed()
        }
        val fee by remember { offers.fee(offer) }.collectAsState(initial = null)
        // Read here, so the swipe pays with the token the sender is looking at.
        val token by remember { offers.paymentToken() }.collectAsState(initial = null)
        val swipeTitle = stringResource(R.string.action_swipeToInvite)
        val tryAgain = stringResource(R.string.action_tryAgain)
        val retry = SwipeRetry(
            title = tryAgain,
            announcement = stringResource(R.string.error_mentionInviteNotSent),
        )

        val busy = state.phase == MentionInviteOffer.Phase.Sending ||
            state.phase == MentionInviteOffer.Phase.Sent

        InWindowTraySheet(state = sheet, onDismissRequest = closed) {
            TrayStack(
                flow = rememberTrayFlow(offer),
                onClose = { if (terminal) dismissed = true else sheet.dismiss() },
                // A tray composed again mid-send has no swipe to hold its X shut.
                sendInFlight = busy,
                actions = {
                    when {
                        terminal -> emptyList()

                        // A send the swipe control here didn't start: it can only be shown.
                        busy && !swipedHere -> listOf(
                            TrayAction(
                                title = swipeTitle,
                                isLoading = state.phase == MentionInviteOffer.Phase.Sending,
                                isSuccess = state.phase == MentionInviteOffer.Phase.Sent,
                                testTag = "mention_invite_busy",
                                onClick = {},
                            )
                        )

                        else -> listOf(
                            TrayAction.swipe(
                                // A tray composed again after a failure still says to try again.
                                title = if (state.failureId != null) tryAgain else swipeTitle,
                                retry = retry,
                                // A paid offer retries the link alone, which needs no price.
                                enabled = fee != null || offer.paid,
                                testTag = "mention_invite_swipe",
                                action = {
                                    swipedHere = true
                                    when (offers.sendPaid(offer, fee, token?.address)) {
                                        PaidSendOutcome.Sent -> Unit
                                        PaidSendOutcome.Failed -> throw SwipeControlFailure()
                                        PaidSendOutcome.Silent -> throw SwipeRestsSilently()
                                    }
                                },
                            )
                        )
                    }
                },
            ) {
                when (state.phase) {
                    MentionInviteOffer.Phase.PaymentUnknown -> TrayPage(
                        title = stringResource(R.string.title_mentionInvitePaymentUnknown),
                        message = stringResource(R.string.description_mentionInvitePaymentUnknown),
                    ) {}

                    MentionInviteOffer.Phase.PaymentSent -> TrayPage(
                        title = stringResource(R.string.title_mentionInvitePaymentSent),
                        message = stringResource(R.string.description_mentionInvitePaymentSent),
                    ) {}

                    else -> TrayPage(
                        title = stringResource(R.string.title_mentionInvite, offer.typedName),
                        message = stringResource(R.string.description_mentionInviteNotInGroup),
                    ) {
                        fee?.let {
                            MentionInviteFeeLine(
                                fee = it.formatted(),
                                token = token,
                                onSelectToken = onSelectToken,
                                locked = state.phase != MentionInviteOffer.Phase.Ready,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * The price with the token selector on the same line, dimmed and shut while a send is out. Large
 * text drops the selector under the price rather than wrapping the token's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MentionInviteFeeLine(
    fee: String,
    token: Token?,
    onSelectToken: () -> Unit,
    locked: Boolean,
) {
    val sending = LocalTraySendInFlight.current || locked

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.subtitle_mentionInviteFee, fee),
            style = CodeTheme.typography.textSmall,
            color = CodeTheme.colors.textSecondary,
        )
        // With no token to show, an empty wallet's, there is nothing to tap; the swipe offers cash.
        if (token != null) TokenSelectionPill(
            token = token,
            modifier = Modifier
                .heightIn(min = 44.dp)
                .alpha(if (sending) TrayMetrics.CloseSendingAlpha else 1f)
                .semantics { if (sending) disabled() }
                .testTag("mention_invite_token"),
            background = CodeTheme.colors.fillControl,
            textStyle = CodeTheme.typography.textMedium,
            imageSize = CodeTheme.dimens.staticGrid.x3,
            contentPadding = PaddingValues(
                horizontal = CodeTheme.dimens.grid.x1 + 1.dp,
                vertical = CodeTheme.dimens.grid.x1 - 1.dp,
            ),
            onClick = { if (!sending) onSelectToken() },
        )
    }
}
