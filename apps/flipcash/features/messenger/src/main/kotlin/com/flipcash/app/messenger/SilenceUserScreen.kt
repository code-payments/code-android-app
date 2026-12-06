package com.flipcash.app.messenger

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.messenger.internal.SilenceUserViewModel
import com.flipcash.app.messenger.internal.screens.SilenceUserSheet
import com.flipcash.services.models.chat.ChatId
import com.getcode.navigation.scenes.LocalBottomSheetDismissDispatcher
import com.getcode.opencode.model.core.ID

/**
 * The silence tray behind `AppRoute.Messaging.SilenceUser`, opened from a message or a profile.
 * [groupTitle] rides on the route for the screens that open it; the tray names only the member.
 */
@Composable
fun SilenceUserScreen(chatId: ChatId, userId: ID, firstName: String, groupTitle: String) {
    val viewModel = hiltViewModel<SilenceUserViewModel>()
    val isWorking by viewModel.isWorking.collectAsStateWithLifecycle()
    // Exit through the sheet so it animates down rather than having its scene deleted mid-frame.
    val dismissSheet = LocalBottomSheetDismissDispatcher.current

    SilenceUserSheet(
        firstName = firstName,
        isWorking = isWorking,
        // Down once the answer is in: the CTA loads until then.
        onSilence = { viewModel.silence(chatId, userId, firstName, it, onDone = dismissSheet) },
        onDismiss = dismissSheet,
    )
}
