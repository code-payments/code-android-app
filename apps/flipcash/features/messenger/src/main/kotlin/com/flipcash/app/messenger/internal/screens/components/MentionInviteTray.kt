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

/** The offer owns the send and keyboard state across tray recreation. */
@Composable
internal fun MentionInviteTrayHost(
    offers: MentionInviteOffers,
    navigator: CodeNavigator,
    onRestoreKeyboard: () -> Unit,
) {
    val current by offers.tray.collectAsState()
    val keyboard = rememberKeyboardController()
    val activity = LocalActivity.current
    var pickerOffer by remember(offers) { mutableStateOf<MentionInviteOffer?>(null) }
    val onSelectToken: () -> Unit = {
        pickerOffer = current
        navigator.push(AppRoute.Sheets.TokenSelection(TokenPurpose.Select))
    }

    DisposableEffect(offers) {
        onDispose {
            // Only this tray’s own picker keeps the visit alive.
            val picking = pickerOffer != null && pickerOffer === offers.tray.value &&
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

        var swipedHere by remember { mutableStateOf(false) }
        val terminal = state.phase == MentionInviteOffer.Phase.PaymentUnknown ||
            state.phase == MentionInviteOffer.Phase.PaymentSent
        // The X on a final state, which the locked sheet would refuse to act on itself.
        var dismissed by remember { mutableStateOf(false) }
        val sent = state.phase == MentionInviteOffer.Phase.Sent

        LaunchedEffect(sent || dismissed) {
            if (!sent && !dismissed) return@LaunchedEffect
            if (sent) delay(SwipeMetrics.SuccessHoldMillis)
            sheet.hide()
            closed()
        }
        val fee by remember { offers.fee(offer) }.collectAsState(initial = null)
        val token by remember { offers.paymentToken() }.collectAsState(initial = null)
        val swipeTitle = stringResource(R.string.action_swipeToInvite)
        val tryAgain = stringResource(R.string.action_tryAgain)
        val retry = SwipeRetry(
            title = tryAgain,
            announcement = stringResource(R.string.error_mentionInviteNotSent),
        )

        val busy = state.phase == MentionInviteOffer.Phase.Sending || sent

        InWindowTraySheet(state = sheet, onDismissRequest = closed) {
            TrayStack(
                flow = rememberTrayFlow(offer),
                onClose = { if (terminal) dismissed = true else sheet.dismiss() },
                sendInFlight = busy,
                actions = {
                    when {
                        terminal -> emptyList()

                        busy && !swipedHere -> listOf(
                            TrayAction(
                                title = swipeTitle,
                                isLoading = state.phase == MentionInviteOffer.Phase.Sending,
                                isSuccess = sent,
                                testTag = "mention_invite_busy",
                                onClick = {},
                            )
                        )

                        else -> listOf(
                            TrayAction.swipe(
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
                            MentionInviteFeeLine(it.formatted(), token, onSelectToken, state.phase != MentionInviteOffer.Phase.Ready)
                        }
                    }
                }
            }
        }
    }
}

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
