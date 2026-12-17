package com.flipcash.app.messenger.internal.screens.profile

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.core.chat.ChatParticipant
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.navigation.flow.flowSharedViewModel

/**
 * Where a tray Message's follow-ups land: the group conversation, which is still there once the
 * tray has gone. The give-cash gate's routes and the fee confirmation run here, so declining or
 * cancelling either leaves the member on the group transcript with nothing sent.
 *
 * It only acts while [ChatProfileViewModel.State.messageRecipient] is set, so a screen that hosts
 * the same view model for itself (the full profile) is not handled twice.
 */
@Composable
internal fun GroupMessageHost() {
    val profileViewModel = flowSharedViewModel<ChatProfileViewModel>()
    val state by profileViewModel.stateFlow.collectAsStateWithLifecycle()
    val navigator = LocalCodeNavigator.current
    val currentNavigator by rememberUpdatedState(navigator)

    LaunchedEffect(profileViewModel) {
        profileViewModel.eventFlow.collect { event ->
            val route = groupMessageRoute(event, profileViewModel.stateFlow.value) ?: return@collect
            profileViewModel.dispatchEvent(ChatProfileViewModel.Event.MessageHandled)
            currentNavigator.push(route)
        }
    }

    val hosting = state.messageRecipient != null
    // Paying and waiting for the chat to open: there is no leaving until it has.
    BackHandler(enabled = hosting && state.paymentInProgress) {}
    StartChattingSheet(
        state = groupMessageSheetState(state),
        onConfirm = {
            // For the person the sheet is up for, never whoever the screen holds by the time it lands.
            state.messageRecipient?.let {
                profileViewModel.dispatchEvent(ChatProfileViewModel.Event.ConfirmMessage(it))
            }
        },
        onDismiss = {
            profileViewModel.dispatchEvent(ChatProfileViewModel.Event.DismissPaymentSheet)
            // Not while the payment holds the sheet: the reducer kept it up, and the flow goes on.
            if (!profileViewModel.stateFlow.value.paymentInProgress) {
                profileViewModel.dispatchEvent(ChatProfileViewModel.Event.MessageHandled)
            }
        },
    )
}

/**
 * The route the group conversation takes for a profile view model [event], or null when it is not
 * this screen's: no tray Message is being worked, so the event belongs to whoever else hosts it.
 * An existing or freshly paid DM opens as a push, as does the gate's Add Money or Discover screen
 * (the full profile ignores `asSheet` the same way).
 */
internal fun groupMessageRoute(
    event: ChatProfileViewModel.Event,
    state: ChatProfileViewModel.State,
): AppRoute? {
    if (!state.holdsMessageRecipient()) return null
    return when (event) {
        is ChatProfileViewModel.Event.OpenChat ->
            AppRoute.Messaging.Chat(ChatIdentifier.ByChatId(event.chatId))
        is ChatProfileViewModel.Event.OpenScreen -> event.route
        else -> null
    }
}

/** The fee sheet is the group screen's only while a tray Message asked for it. */
internal fun groupMessageSheetState(state: ChatProfileViewModel.State): ChatProfileViewModel.State =
    if (state.holdsMessageRecipient()) state else state.copy(paymentSheetVisible = false)

/** A tray Message is being worked, and for the person the screen still holds. */
private fun ChatProfileViewModel.State.holdsMessageRecipient(): Boolean {
    val recipient = messageRecipient ?: return false
    return (participant as? ChatParticipant.TipUser)?.userId == recipient
}
