package com.flipcash.app.messenger.internal.screens.profile

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.flipcash.app.messenger.internal.screens.cash.ChatInitPaymentSheet
import com.getcode.opencode.model.financial.Token
import com.getcode.theme.CodeTheme
import com.getcode.view.LoadingSuccessState

/**
 * The fee confirmation, held by the profile itself rather than pushed as a route.
 *
 * In-screen on purpose: once the payment lands the profile is still the top entry, so opening the
 * DM is a push (or a pop back to the chat) from where the person is standing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StartChattingSheet(
    state: ChatProfileViewModel.State,
    onConfirm: (ChatProfileViewModel.PaymentOffer) -> Unit,
    onDismiss: () -> Unit,
) {
    // Read at the time of each gesture or hide, not captured: the view model lifts the lock just
    // before it asks the sheet to go.
    val locked by rememberUpdatedState(state.paymentInProgress)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { !locked },
    )
    // The sheet stays composed until it has slid away, so a dismissal from the view model (a
    // payment that landed) animates out like a swipe does rather than vanishing.
    var composed by remember { mutableStateOf(false) }
    LaunchedEffect(state.paymentSheetVisible) {
        if (state.paymentSheetVisible) {
            composed = true
        } else if (composed) {
            sheetState.hide()
            composed = false
        }
    }
    // The fee drawn and the offer the slide hands back are the same value, read in the same
    // composition. While the sheet slides away it keeps showing the offer it last had; a slide
    // then still names that offer, and the view model refuses it because the sheet is down.
    var lastOffer by remember { mutableStateOf<ChatProfileViewModel.PaymentOffer?>(null) }
    val liveOffer = state.paymentOffer
    SideEffect { if (liveOffer != null) lastOffer = liveOffer }
    val offer = if (state.paymentSheetVisible) liveOffer else lastOffer
    if (!composed) return
    ModalBottomSheet(
        onDismissRequest = { if (!locked) onDismiss() },
        sheetState = sheetState,
        containerColor = CodeTheme.colors.backgroundMain,
        properties = sheetBarIconProperties(),
    ) {
        StartChattingConfirmation(
            offer = offer,
            token = state.token,
            sendProgress = state.sendProgress,
            onConfirm = onConfirm,
        )
    }
}

/**
 * The fee and the slide, keyed by the offer they show. A fee, recipient or serial change during a
 * drag recreates the slide, which drops the drag, so a release can only confirm the offer that was
 * on screen when the finger went down. Once a payment is out the key holds until it finishes, so
 * its progress plays through on one slide and the fee drawn stays the one being paid.
 */
@Composable
internal fun StartChattingConfirmation(
    offer: ChatProfileViewModel.PaymentOffer?,
    token: Token?,
    sendProgress: LoadingSuccessState,
    onConfirm: (ChatProfileViewModel.PaymentOffer) -> Unit,
) {
    val held = remember { HeldOffer(offer) }
    if (sendProgress.isIdle) held.offer = offer
    val shown = held.offer
    key(shown) {
        ChatInitPaymentSheet(
            fee = shown?.fee?.formatted(),
            token = token,
            sendProgress = sendProgress,
            onConfirm = { shown?.let(onConfirm) },
            onSendComplete = {},
        )
    }
}

/** Plain, not snapshot state: it only follows the composition's own inputs. */
private class HeldOffer(var offer: ChatProfileViewModel.PaymentOffer?)
