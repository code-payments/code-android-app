package com.flipcash.app.messenger.internal

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.core.toast.SystemToastController
import com.flipcash.features.messenger.R
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.models.chat.ChatId
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.model.core.ID
import com.getcode.util.resources.ResourceHelper
import com.getcode.utils.trace
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Backs the silence sheet for one member of one group.
 *
 * Like [MuteChatViewModel]: the tray stays up with its CTA loading until the answer is in, then
 * closes, and a failure is reported by the error tray once it has. Nothing is stored on success; the silence
 * is the silenced member's state; it goes out on [GroupRestrictionWrites] for the host's screens
 * that show it.
 */
@HiltViewModel
internal class SilenceUserViewModel @Inject constructor(
    private val chatController: ChatController,
    private val resources: ResourceHelper,
    private val toastController: SystemToastController,
    private val analytics: FlipcashAnalytics,
    private val restrictionWrites: GroupRestrictionWrites,
) : ViewModel() {

    private val _isWorking = MutableStateFlow(false)

    /** True while a silence asked for here is in flight: the tray's CTA shows it loading. */
    val isWorking: StateFlow<Boolean> = _isWorking.asStateFlow()

    /**
     * Silences [userId] for [option], measured from now. [onDone] runs once the answer is in,
     * either way: after the toast on success, after the error tray on failure. A second call while
     * one is in flight does nothing.
     */
    fun silence(chatId: ChatId, userId: ID, firstName: String, option: SilenceOption, onDone: () -> Unit = {}) {
        if (_isWorking.value) return
        _isWorking.value = true
        val silence = option.toSilenceState()
        viewModelScope.launch {
            // Scoped to the tray's entry, which a drag can close before the answer lands.
            withContext(NonCancellable) {
                chatController.silenceUser(chatId, userId, silence).also {
                    analytics.trackMemberSilenced(option, it)
                }.onSuccess {
                    restrictionWrites.silenced(chatId, userId, silence)
                    toastController.showToast(option.toastRes, firstName, replacePrevious = true)
                }.onFailure {
                    trace("failed to silence user - ${it.localizedMessage}")
                    BottomBarManager.showError(
                        title = resources.getString(R.string.error_title_failedToSilence),
                        message = resources.getString(R.string.error_description_failedToSilence),
                    )
                }
            }
            _isWorking.value = false
            onDone()
        }
    }
}
