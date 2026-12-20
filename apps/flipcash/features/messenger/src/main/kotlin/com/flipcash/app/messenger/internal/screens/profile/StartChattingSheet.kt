package com.flipcash.app.messenger.internal.screens.profile

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.flipcash.app.messenger.internal.screens.cash.ChatInitPaymentSheet
import com.getcode.theme.CodeTheme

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
        ChatInitPaymentSheet(
            fee = offer?.fee?.formatted(),
            token = state.token,
            sendProgress = state.sendProgress,
            onConfirm = { offer?.let(onConfirm) },
            onSendComplete = {},
        )
    }
}
