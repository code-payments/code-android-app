package com.flipcash.app.messenger.internal.invites

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.ApproveNewMembersStore
import com.flipcash.shared.chat.HostInvites
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What a `can_invite` answer was given for. A change to either part needs a new answer. */
internal data class InviteAccessKey(val chatId: ChatId, val localGrant: Boolean)

/**
 * Whether the viewer can invite (`can_invite`), for the screens that hand the group out: a host
 * gets the link card sheet ([com.flipcash.app.core.chat.ChatStep.InviteHost]), a member the plain link.
 *
 * Kept out of the conversation's view model: nothing here is about the transcript.
 */
@HiltViewModel
internal class InviteHostViewModel @Inject constructor(
    private val hostInvites: HostInvites,
    private val approveStore: ApproveNewMembersStore,
) : ViewModel() {

    /** Each checked chat's `can_invite`; a chat not checked yet reads as false. */
    val canInvite: StateFlow<Map<ChatId, Boolean>> = hostInvites.canInvite

    /** Asks the server whether the viewer can invite to [chatId]. */
    fun refresh(chatId: ChatId) {
        viewModelScope.launch { hostInvites.refreshAccess(chatId) }
    }

    private val answered = MutableStateFlow<InviteAccessKey?>(null)

    /** The permission state the server last confirmed `can_invite` for, or null. */
    val answeredFor: StateFlow<InviteAccessKey?> = answered.asStateFlow()

    private var check: Job? = null

    /**
     * Asks the server again for [key]. Until it answers yes, and after a no or a failure, a key that
     * has not been confirmed gets no direct invites: the viewer's own grant moving is a reason to
     * ask, never the answer.
     */
    fun resolveAccess(key: InviteAccessKey?) {
        check?.cancel()
        if (answered.value != key) answered.value = null
        if (key == null) return
        check = viewModelScope.launch {
            val allowed = hostInvites.refreshAccess(key.chatId).getOrDefault(false)
            ensureActive()
            answered.value = key.takeIf { allowed }
        }
    }

    /** Whether [key] may open the invite links, read at the moment of a tap. */
    fun isAuthorized(key: InviteAccessKey?): Boolean =
        key != null && answered.value == key && hostInvites.canInvite.value[key.chatId] == true

    /** Whether Approve New Members is on for [chatId] on this device. */
    suspend fun approveOn(chatId: ChatId): Boolean = approveStore.observe(chatId).first()
}
