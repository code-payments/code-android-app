package com.flipcash.app.messenger.internal.invites

import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.HostInvites
import com.flipcash.shared.chat.InviteAccess
import com.flipcash.shared.chat.InviteVerdict
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch

/**
 * Follows the viewer's `can_invite` for a screen already open on the invite links, so a permission
 * taken away under it is seen when the chat's viewer state or the held answer changes, not at the
 * next refused call.
 *
 * Only a known no counts. A viewer nothing is known about keeps the screen, and the server's
 * `DENIED` still covers them. A grant this screen was given and then saw taken away is a known no,
 * whether or not the server ever answered for it.
 */
internal class InviteAccessWatch(
    private val hostInvites: HostInvites,
    private val scope: CoroutineScope,
) {
    /**
     * The viewer state the screen holds, with the last state of that chat it was given that
     * granted. One value, so the two are never read out of step.
     */
    private data class Seen(val key: InviteAccessKey? = null, val granted: InviteAccessKey? = null) {
        fun then(next: InviteAccessKey?): Seen = when {
            next == null -> copy(key = null)
            next.localGrant -> Seen(next, next)
            else -> Seen(next, granted?.takeIf { it.chatId == next.chatId })
        }

        fun verdict(access: Map<ChatId, InviteAccess>): InviteVerdict {
            val held = key.verdict(access)
            if (held != InviteVerdict.Unknown || key == null || key.localGrant) return held
            // No answer is held, and the state does not grant. Seen first, that may be a stale no.
            // Seen after a grant at a state no newer, it is the store taking that grant away.
            return if (granted != null && granted.revision <= key.revision) InviteVerdict.Denied else held
        }
    }

    private val seen = MutableStateFlow(Seen())

    /** True while the viewer is known to have lost the permission. */
    val denied: Boolean
        get() = seen.value.verdict(hostInvites.access.value) == InviteVerdict.Denied

    /** Fires each time the viewer becomes known to have lost the permission. */
    val lost: Flow<Unit> = combine(seen, hostInvites.access) { state, access -> state.verdict(access) == InviteVerdict.Denied }
        .distinctUntilChanged()
        .filter { it }
        .map { }

    /** The viewer's permission state as the chat holds it now. */
    fun bind(key: InviteAccessKey?) {
        val now = seen.updateAndGet { it.then(key) }
        // Nothing to go on for this state (no answer yet, or the state now grants over an old no):
        // ask once, so a no can be seen without waiting for a refused call.
        if (key != null && now.verdict(hostInvites.access.value) == InviteVerdict.Unknown) {
            scope.launch { hostInvites.refreshAccess(key.chatId) }
        }
    }

    /** Whether [key], given to this screen next, would be a viewer known to have lost the permission. */
    fun denies(key: InviteAccessKey?): Boolean =
        seen.value.then(key).verdict(hostInvites.access.value) == InviteVerdict.Denied

    /**
     * Records the server's `DENIED` for [chatId] against the viewer state bound here, so a grant
     * stored at that version does not outlast the refusal.
     */
    fun refused(chatId: ChatId) {
        hostInvites.revokeAccess(chatId, seen.value.key?.takeIf { it.chatId == chatId }?.revision ?: 0)
    }
}
