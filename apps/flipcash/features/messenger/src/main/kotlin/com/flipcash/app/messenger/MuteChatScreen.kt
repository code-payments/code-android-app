package com.flipcash.app.messenger

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.messenger.internal.MuteChatViewModel
import com.flipcash.app.messenger.internal.screens.MuteChatSheet
import com.flipcash.app.messenger.internal.screens.MuteChoice
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatType
import com.flipcash.shared.chat.ui.rememberIsMuted
import com.getcode.navigation.scenes.LocalBottomSheetDismissDispatcher

/**
 * The mute tray for [chatId], behind `AppRoute.Messaging.MuteChat`, wherever it was opened from:
 * a chat profile, a group profile, or a swipe on the chat list. [chatType] is for the mute events
 * only; the requests themselves are keyed by id.
 */
@Composable
fun MuteChatScreen(chatId: ChatId, chatType: ChatType) {
    val viewModel = hiltViewModel<MuteChatViewModel>()
    val viewerStates = remember(viewModel, chatId) { viewModel.observeViewerState(chatId) }
    val initial = remember(viewModel, chatId) { viewModel.currentViewerState(chatId) }
    val viewerState by viewerStates.collectAsStateWithLifecycle(initialValue = initial)
    val isWorking by viewModel.isWorking.collectAsStateWithLifecycle()
    // Exit through the sheet so it animates down rather than having its scene deleted mid-frame.
    val dismissSheet = LocalBottomSheetDismissDispatcher.current

    MuteChatSheet(
        // Asked per composition rather than passed in as a boolean the caller computed: a timed
        // mute lapses with nothing sent to say so, and the tray's Never row is what would
        // otherwise be left standing over a chat that is already audible again.
        isMuted = rememberIsMuted(viewerState),
        isWorking = isWorking,
        // Down once the answer is in, as iOS's tray: the CTA loads until then, and a failure is
        // reported by the error tray once this one has gone.
        onApply = { choice ->
            when (choice) {
                is MuteChoice.Mute -> viewModel.mute(chatId, chatType, choice.option, onDone = dismissSheet)
                MuteChoice.Unmute -> viewModel.unmute(chatId, chatType, onDone = dismissSheet)
            }
        },
        onDismiss = dismissSheet,
    )
}

/**
 * The mute tray for several chats, behind `AppRoute.Messaging.MuteChats`: the chat list's select
 * mode opens it once for the whole selection. It always offers the durations (the selection holds
 * at least one audible chat, or the bar would have offered Unmute), and the one picked applies to
 * every chat in [chatIds], already muted ones included.
 */
@Composable
fun MuteChatsScreen(chatIds: List<ChatId>, chatTypes: List<ChatType>) {
    val viewModel = hiltViewModel<MuteChatViewModel>()
    val isWorking by viewModel.isWorking.collectAsStateWithLifecycle()
    val dismissSheet = LocalBottomSheetDismissDispatcher.current

    MuteChatSheet(
        isMuted = false,
        isWorking = isWorking,
        onApply = { choice ->
            when (choice) {
                is MuteChoice.Mute -> viewModel.muteAll(chatIds, chatTypes, choice.option, onDone = dismissSheet)
                // Never offered here: isMuted is false.
                MuteChoice.Unmute -> dismissSheet()
            }
        },
        onDismiss = dismissSheet,
    )
}
