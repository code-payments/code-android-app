package com.flipcash.app.messenger.internal.invites

import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.HostInvites
import com.flipcash.shared.chat.InviteVerdict
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Follows the viewer's `can_invite` for a screen already open on the invite links, so a permission
 * taken away under it is seen when the chat's viewer state or the held answer changes, not at the
 * next refused call.
 *
 * Only a known no counts. A viewer nothing is known about keeps the screen, and the server's
 * `DENIED` still covers them.
 */
internal class InviteAccessWatch(
    private val hostInvites: HostInvites,
    private val scope: CoroutineScope,
) {
    private val viewer = MutableStateFlow<InviteAccessKey?>(null)

    /** True while the viewer is known to have lost the permission. */
    val denied: Boolean
        get() = viewer.value.verdict(hostInvites.access.value) == InviteVerdict.Denied

    /** Fires each time the viewer becomes known to have lost the permission. */
    val lost: Flow<Unit> = combine(viewer, hostInvites.access) { key, access -> key.verdict(access) == InviteVerdict.Denied }
        .distinctUntilChanged()
        .filter { it }
        .map { }

    /** The viewer's permission state as the chat holds it now. */
    fun bind(key: InviteAccessKey?) {
        viewer.value = key
        // Nothing to go on for this state (no answer yet, or the state now grants over an old no):
        // ask once, so a no can be seen without waiting for a refused call.
        if (key != null && key.verdict(hostInvites.access.value) == InviteVerdict.Unknown) {
            scope.launch { hostInvites.refreshAccess(key.chatId) }
        }
    }

    /**
     * Records the server's `DENIED` for [chatId] against the viewer state bound here, so a grant
     * stored at that version does not outlast the refusal.
     */
    fun refused(chatId: ChatId) {
        hostInvites.revokeAccess(chatId, viewer.value?.takeIf { it.chatId == chatId }?.revision ?: 0)
    }
}
