package com.flipcash.app.messenger.internal.request

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.GroupRosters
import com.getcode.utils.trace
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Backs the pending DM Pay Another Way opens: a conversation that exists only on this device until
 * the payer sends the first message.
 *
 * The first send is two calls, `StartChat` and then `SendMessage`. A failure in the first leaves
 * the screen as it was with the text kept, and [state] reads [PendingDmStart.State.Failed] for the
 * retry row. A failure in the second is the chat's own: the message is in the conversation by then,
 * as a failed row with its retry.
 */
@HiltViewModel(assistedFactory = PendingDmViewModel.Factory::class)
internal class PendingDmViewModel @AssistedInject constructor(
    @Assisted dm: AppRoute.Messaging.PendingDm,
    private val chatCoordinator: ChatCoordinator,
    groupRosters: GroupRosters,
    private val userManager: UserManager,
) : ViewModel() {

    private val proof = ConfirmedRosterProof(groupRosters) { userManager.accountId }

    private val start = PendingDmStart(dm)
    private val starter = CoordinatorDmStarting(chatCoordinator)

    val state: StateFlow<PendingDmStart.State> = start.state

    private val opened = Channel<AppRoute>(Channel.BUFFERED)

    /** The conversation to show in place of this screen, once the first message is on its way. */
    val open: Flow<AppRoute> = opened.receiveAsFlow()

    /** Whether the screen is still the one the payer is looking at. */
    @Volatile
    private var onScreen = true

    fun onScreenChanged(visible: Boolean) {
        onScreen = visible
    }

    fun send(text: String) {
        val message = text.trim()
        if (message.isEmpty() ||
            state.value == PendingDmStart.State.Starting ||
            state.value == PendingDmStart.State.Started
        ) {
            return
        }
        viewModelScope.launch {
            // The payer can leave while the chat is being made. Dropping the answer then would
            // orphan a chat the server already has, and the typed message with it.
            withContext(NonCancellable) {
                val chatId = start.start(starter, proof, userManager.accountId) ?: return@withContext
                // A refusal here settles the row as failed, not denied: the chat opens on the text
                // with "Not Delivered. Tap to retry", and a tap asks the server again.
                chatCoordinator.sendMessage(chatId, message, retryableIfDenied = true).onFailure {
                    trace("failed to send the first DM message - ${it.localizedMessage}")
                }
                if (onScreen) {
                    opened.trySend(
                        AppRoute.Messaging.Chat(
                            identifier = ChatIdentifier.ByChatId(chatId),
                            openKeyboard = true,
                        )
                    )
                }
            }
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(dm: AppRoute.Messaging.PendingDm): PendingDmViewModel
    }
}
