package com.flipcash.app.messenger.internal

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.ViewerState
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.currentArchivedChatListFeed
import com.flipcash.shared.chat.currentChatListFeed
import com.getcode.manager.BottomBarManager
import com.getcode.util.resources.ResourceHelper
import com.getcode.utils.trace
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Backs the mute sheet for one chat, named by id rather than read off a chat flow's view model.
 *
 * The sheet is opened from the chat list as well as from the profiles, and the list has no
 * conversation behind it, so everything here is keyed by the id the route carries. Previously the
 * requests lived on `ChatViewModel`, which only the profiles could reach.
 */
@HiltViewModel
internal class MuteChatViewModel @Inject constructor(
    private val chatCoordinator: ChatCoordinator,
    private val resources: ResourceHelper,
    private val analytics: FlipcashAnalytics,
) : ViewModel() {

    /**
     * The viewer state the feed already holds for [chatId], read without waiting.
     *
     * Seeds [observeViewerState] so the sheet opens with its unmute row already decided. Starting
     * from `null` would open it without the row and then grow it by one as the store answered.
     * An archived chat is only in the archived list, so that is searched too.
     */
    fun currentViewerState(chatId: ChatId): ViewerState? =
        (chatCoordinator.currentChatListFeed().orEmpty() + chatCoordinator.currentArchivedChatListFeed().orEmpty())
            .firstOrNull { it.metadata.chatId == chatId }
            ?.metadata?.viewerState

    /**
     * Observed rather than read once: a mute made on another device arrives on the stream, and a
     * timed one can lapse under the open sheet.
     */
    fun observeViewerState(chatId: ChatId): Flow<ViewerState?> =
        chatCoordinator.observeMetadata(chatId)
            .map { it?.metadata?.viewerState }
            .distinctUntilChanged()

    private val _isWorking = MutableStateFlow(false)

    /** True while a mute or unmute asked for here is in flight: the tray's CTA shows it loading. */
    val isWorking: StateFlow<Boolean> = _isWorking.asStateFlow()

    /**
     * Nothing to report on success: `mute` stores the viewer state it answers with, and every
     * surface showing the mute reads that store. [onDone] runs once the answer is in, either way;
     * a failure has already raised the error tray by then.
     */
    fun mute(chatId: ChatId, chatType: ChatType, option: MuteOption, onDone: () -> Unit = {}) =
        request(onDone) { muteOne(chatId, chatType, option) }

    /**
     * The chat list's bulk Mute: [option] applied to every chat in [chatIds], already muted ones
     * included, all at once. [chatTypes] pairs with [chatIds] by index, for each chat's own mute
     * event. [onDone] runs once every answer is in.
     */
    fun muteAll(chatIds: List<ChatId>, chatTypes: List<ChatType>, option: MuteOption, onDone: () -> Unit = {}) =
        request(onDone) {
            coroutineScope {
                chatIds.zip(chatTypes)
                    .map { (chatId, chatType) -> async { muteOne(chatId, chatType, option) } }
                    .awaitAll()
            }
        }

    fun unmute(chatId: ChatId, chatType: ChatType, onDone: () -> Unit = {}) = request(onDone) {
        report(R.string.error_title_failedToUnmute, R.string.error_description_failedToUnmute) {
            chatCoordinator.unmute(chatId)
                .also { analytics.trackUnmuted(chatType, it) }
        }
    }

    private suspend fun muteOne(chatId: ChatId, chatType: ChatType, option: MuteOption) =
        report(R.string.error_title_failedToMute, R.string.error_description_failedToMute) {
            chatCoordinator.mute(chatId, option.toMuteState())
                .also { analytics.trackMuted(chatType, option, it) }
        }

    private suspend fun report(errorTitle: Int, errorDescription: Int, call: suspend () -> Result<Unit>) {
        call().onFailure {
            trace("failed to change chat mute - ${it.localizedMessage}")
            BottomBarManager.showError(
                title = resources.getString(errorTitle),
                message = resources.getString(errorDescription),
            )
        }
    }

    /** Runs [work] unless a request is already in flight, then [onDone]. */
    private fun request(onDone: () -> Unit, work: suspend () -> Unit) {
        if (_isWorking.value) return
        _isWorking.value = true
        viewModelScope.launch {
            // Scoped to the tray's entry, which a drag can close mid-request. Cancelling there
            // would drop the answer the store is written from, and the error tray with it.
            withContext(NonCancellable) { work() }
            _isWorking.value = false
            onDone()
        }
    }
}

