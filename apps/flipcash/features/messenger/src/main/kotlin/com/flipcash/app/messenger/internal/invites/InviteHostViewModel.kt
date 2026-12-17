package com.flipcash.app.messenger.internal.invites

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.app.core.chat.ChatStep
import com.flipcash.app.messenger.internal.ChatSubject
import com.flipcash.app.messenger.internal.ChatViewModel
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ViewerState
import com.flipcash.shared.chat.ApproveNewMembersStore
import com.flipcash.shared.chat.HostInvites
import com.flipcash.shared.chat.InviteAccess
import com.flipcash.shared.chat.InviteVerdict
import com.flipcash.shared.chat.verdict
import com.getcode.opencode.model.core.ID
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * What a `can_invite` answer was given for: the chat, and the viewer state the screen held when it
 * asked. [revision] is that state's version, so a grant taken away and a state that says the same
 * `false` as before are still different keys.
 */
internal data class InviteAccessKey(val chatId: ChatId, val localGrant: Boolean, val revision: Long = 0)

/** What an invite answer for this chat has to be about; null where invite links don't apply. */
internal fun ChatViewModel.State.inviteAccessKey(): InviteAccessKey? {
    val group = subject as? ChatSubject.Group ?: return null
    if (!group.isPrivate || group.isMember != true) return null
    val chatId = chatId ?: return null
    return InviteAccessKey(
        chatId = chatId,
        localGrant = viewerState?.permissions?.canInvite == true,
        revision = viewerState?.version ?: 0,
    )
}

/** A missing creator or viewer is unresolved. Never treat it as a guest and change links later. */
internal fun ChatViewModel.State.groupInfoInvite(viewerId: ID?): ChatStep.GroupInfoInvite? {
    val group = subject as? ChatSubject.Group ?: return null
    if (wrongKey || privateLeave != null || group.chatId != chatId || viewerId == null || group.creator == null) return null
    if (inviteAccessKey() == null) return null
    return ChatStep.GroupInfoInvite(group.chatId, isCreator = group.creator == viewerId)
}

internal fun ChatViewModel.State.manageInvitesKey(viewerId: ID?): InviteAccessKey? =
    inviteAccessKey()?.takeIf {
        viewerState?.permissions?.canEdit == true && groupInfoInvite(viewerId)?.isCreator == true
    }

/** The held answer for this key's chat, weighed against the viewer state the key was read from. */
internal fun InviteAccessKey?.verdict(access: Map<ChatId, InviteAccess>): InviteVerdict =
    if (this == null) InviteVerdict.Unknown else access[chatId].verdict(viewerVersion = revision, viewerCanInvite = localGrant)

/**
 * Whether a confirmed [answered] still speaks for [key]. It does for the same key, and for a later
 * state of the same chat that still grants: the state moved for another reason.
 */
private fun InviteAccessKey?.covers(key: InviteAccessKey): Boolean =
    this == key || (this != null && chatId == key.chatId && key.localGrant && revision <= key.revision)

/**
 * Whether [key] may use the invite links: the server confirmed it ([answered]), and nothing newer
 * in [access] or in the key's own viewer state says no.
 */
internal fun inviteAuthorized(
    key: InviteAccessKey?,
    answered: InviteAccessKey?,
    access: Map<ChatId, InviteAccess>,
): Boolean = key != null && answered.covers(key) && key.verdict(access) == InviteVerdict.Granted

/** Join Requests' rule: the server's answer for this chat, unless the chat's newer viewer state says no. */
internal fun ChatViewModel.State.invitesGrantedBy(access: Map<ChatId, InviteAccess>): Boolean {
    val chatId = chatId ?: return false
    val viewer = viewerState
    return access[chatId].verdict(viewer?.version ?: 0, viewer?.permissions?.canInvite == true) == InviteVerdict.Granted
}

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

    /** Each checked chat's `can_invite` answer; a chat not checked yet is absent. */
    val access: StateFlow<Map<ChatId, InviteAccess>> = hostInvites.access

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
     * ask, never the answer. A confirmed viewer whose state only moved on, still granting, keeps
     * the answer while the new one is fetched.
     */
    fun resolveAccess(key: InviteAccessKey?) {
        check?.cancel()
        if (key == null || !answered.value.covers(key)) answered.value = null
        if (key == null) return
        check = viewModelScope.launch { confirm(key) }
    }

    /** A new tray or editor must wait for its own answer, even when this entry was restored. */
    suspend fun confirmGroupInfoAccess(key: InviteAccessKey): Boolean {
        answered.value = null
        confirm(key)
        return isAuthorized(key)
    }

    private suspend fun confirm(key: InviteAccessKey) {
        val allowed = hostInvites.refreshAccess(key.chatId).getOrDefault(false)
        currentCoroutineContext().ensureActive()
        // A yes older than the state it was asked for is not a yes for that state.
        answered.value = key.takeIf { allowed && it.verdict(hostInvites.access.value) == InviteVerdict.Granted }
    }

    /** Whether [key] may open the invite links, read at the moment of a tap. */
    fun isAuthorized(key: InviteAccessKey?): Boolean = inviteAuthorized(key, answered.value, hostInvites.access.value)

    /** [invitesGrantedBy] on the answers held now, for a tap that waited on something else first. */
    fun grantsNow(state: ChatViewModel.State): Boolean = state.invitesGrantedBy(hostInvites.access.value)

    /**
     * The chat's own Invite People: the store's `can_invite`, as it was built on, unless the
     * server has since refused this viewer at that state or a newer one. It asks nothing; a viewer
     * without the invite link still gets the plain one.
     */
    fun mayShareInviteLink(chatId: ChatId?, viewer: ViewerState?): Boolean {
        if (chatId == null || viewer?.permissions?.canInvite != true) return false
        return hostInvites.access.value[chatId].verdict(viewer.version, viewerCanInvite = true) != InviteVerdict.Denied
    }

    /** Whether Approve New Members is on for [chatId] on this device. */
    suspend fun approveOn(chatId: ChatId): Boolean = approveStore.observe(chatId).first()
}
