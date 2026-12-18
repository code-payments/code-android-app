package com.flipcash.app.messenger.internal.invites

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.messenger.internal.trackInviteLinkCreated
import com.flipcash.app.messenger.internal.trackInviteLinkRevoked
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.HostInvite
import com.flipcash.shared.chat.HostInvites
import com.flipcash.shared.chat.HostInvites.Companion.isLostInviteAccess
import com.flipcash.shared.chat.InviteCreation
import com.flipcash.shared.chat.InviteSettings
import com.getcode.manager.BottomBarManager
import com.getcode.util.resources.ResourceHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.time.Clock

/** Frames 2a to 2e: the host's invite links, Active then Inactive. */
@HiltViewModel
internal class ManageInvitesViewModel @Inject constructor(
    private val hostInvites: HostInvites,
    private val resources: ResourceHelper,
    private val analytics: FlipcashAnalytics,
) : ViewModel() {

    data class State(
        val loading: Boolean = true,
        /** The first load failed, so an empty list means nothing was fetched rather than no links. */
        val failed: Boolean = false,
        val active: List<HostInvite> = emptyList(),
        val inactive: List<HostInvite> = emptyList(),
        /** The link the invite sheet shares; its row carries the Current chip. */
        val current: HostInvite? = null,
        val creating: Boolean = false,
    ) {
        val isEmpty: Boolean get() = !loading && !failed && active.isEmpty() && inactive.isEmpty()
    }

    sealed interface Effect {
        /** The viewer lost `can_invite`; back to the profile. */
        data object LostAccess : Effect
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _effects = Channel<Effect>(Channel.BUFFERED)
    val effects: Flow<Effect> = _effects.receiveAsFlow()

    private var chatId: ChatId? = null

    private val watch = InviteAccessWatch(hostInvites, viewModelScope)
    private var left = false

    /** The revoke confirmation this list put up, to take down with it. */
    private var confirmation: Long? = null

    init {
        // The permission was taken away with the list up: back to the profile, as a `DENIED` does.
        viewModelScope.launch { watch.lost.collect { leave() } }
    }

    /** The viewer's permission state as the chat holds it now, so a change under the screen is seen. */
    fun onViewer(key: InviteAccessKey?) = watch.bind(key)

    /**
     * Whether the viewer may still act on the list, read as a row's sheet or the new link sheet
     * hands its pick back. False, with the screen going back, once `can_invite` is known lost.
     */
    fun mayAct(): Boolean = !revoked()

    fun open(chatId: ChatId) {
        if (this.chatId == chatId) return
        this.chatId = chatId
        refresh()
    }

    fun refresh() {
        val chatId = chatId ?: return
        _state.update { it.copy(loading = true, failed = false) }
        viewModelScope.launch {
            hostInvites.load(chatId)
                .onSuccess { publish(chatId) }
                .onFailure { error ->
                    if (error.isLostInviteAccess()) {
                        lostAccess(chatId)
                    } else {
                        _state.update { it.copy(loading = false, failed = true) }
                        showInviteLinksNotLoaded(resources)
                    }
                }
        }
    }

    /** Asks first, because revoking cannot be undone (frame 2c). */
    fun confirmRevoke(invite: HostInvite) {
        if (revoked()) return
        val up = BottomBarManager.messages.value.mapTo(mutableSetOf()) { it.id }
        showRevokeInviteLink(resources) { revoke(invite) }
        confirmation = BottomBarManager.messages.value.lastOrNull { it.id !in up }?.id
    }

    private fun revoke(invite: HostInvite) {
        val chatId = chatId ?: return
        // Asked again here: the confirmation can sit open while the permission goes.
        if (revoked()) return
        viewModelScope.launch {
            hostInvites.revoke(chatId, invite.invite.id)
                .also { analytics.trackInviteLinkRevoked(it) }
                .onSuccess { publish(chatId) }
                .onFailure { error ->
                    if (error.isLostInviteAccess()) {
                        lostAccess(chatId)
                    } else {
                        BottomBarManager.showError(
                            title = resources.getString(R.string.title_inviteLinkNotRevoked),
                            message = resources.getString(R.string.description_inviteLinkNotCreated),
                        )
                    }
                }
        }
    }

    /** Frame 2d's Create Link, with the settings the sheet returned. The new link becomes the current one. */
    fun create(settings: InviteSettings) {
        val chatId = chatId ?: return
        if (revoked()) return
        if (_state.value.creating) return
        _state.update { it.copy(creating = true) }
        viewModelScope.launch {
            when (val result = hostInvites.create(chatId, settings).also { analytics.trackInviteLinkCreated(chatId, it) }) {
                is InviteCreation.Created -> {
                    _state.update { it.copy(creating = false) }
                    publish(chatId)
                }
                InviteCreation.TooMany -> {
                    _state.update { it.copy(creating = false) }
                    showTooManyInviteLinks(resources)
                }
                InviteCreation.NotAvailable -> {
                    _state.update { it.copy(creating = false) }
                    showInviteLinksNotAvailable(resources)
                }
                is InviteCreation.Failed -> {
                    _state.update { it.copy(creating = false) }
                    showInviteLinkNotCreated(resources)
                }
            }
        }
    }

    private fun publish(chatId: ChatId) {
        val (active, inactive) = HostInvites.sections(hostInvites.state.value[chatId].orEmpty(), Clock.System.now())
        _state.update {
            it.copy(
                loading = false,
                failed = false,
                active = active,
                inactive = inactive,
                current = hostInvites.current(chatId),
            )
        }
    }

    private fun lostAccess(chatId: ChatId) {
        watch.refused(chatId)
        leave()
    }

    /** Sends the screen back once, whether a call was refused or the viewer's state changed under it. */
    private fun leave() {
        if (left) return
        left = true
        confirmation?.let(BottomBarManager::setMessageShown)
        _effects.trySend(Effect.LostAccess)
    }

    /**
     * True, with the screen going back, when the viewer is known to have lost `can_invite`. A
     * screen that has left stays refused: the `DENIED` that sent it back may be all that is known.
     */
    private fun revoked(): Boolean {
        if (!left && !watch.denied) return false
        leave()
        return true
    }
}
