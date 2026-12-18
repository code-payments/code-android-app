package com.flipcash.app.messenger.internal.invites

import android.content.ClipboardManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.analytics.GroupInviteMethod
import com.flipcash.analytics.events.GroupEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.analytics.analyticsId
import com.flipcash.app.core.extensions.setSensitiveText
import com.flipcash.app.core.extensions.setText
import com.flipcash.app.messenger.internal.trackInviteLinkCreated
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.GroupCardLinks
import com.flipcash.shared.chat.HostInvite
import com.flipcash.shared.chat.HostInvites
import com.flipcash.shared.chat.HostInvites.Companion.isLostInviteAccess
import com.flipcash.shared.chat.InviteCreation
import com.getcode.opencode.model.core.ID
import com.getcode.util.resources.ResourceHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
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
import kotlin.time.Duration
import kotlin.time.Instant

/** The invite link the share sheet is showing (frames 1b and 1f). */
internal sealed interface InviteLinkState {
    /** Fetching the invite the sheet was opened on. */
    data object Loading : InviteLinkState

    /** Nothing to show: the sheet is about to close. */
    data object None : InviteLinkState

    /** Frame 1b: the tap on Share Invite Link is making the link. */
    data object Creating : InviteLinkState

    /**
     * Frame 1f. The link is as good as the chat key, so [toString] leaves it out and nothing
     * here ever logs it.
     */
    class Ready(
        val url: String,
        val expiresAt: Instant?,
        val useCount: Long,
        val maxUses: Long,
    ) : InviteLinkState {
        override fun toString(): String = "Ready(useCount=$useCount, maxUses=$maxUses)"
    }
}

/**
 * Backs the invite variant of the share-to-chats sheet: the host's current link, or one invite
 * picked in Manage Invites. The sheet opens from the tap on Share Invite Link, so opening it
 * with no current link makes one (spec Decision 9, Open 9); opening it for a specific invite
 * never creates.
 *
 * What happens after a tap is an [Effect] for the sheet to carry out, because sharing needs the
 * share controller and the group's picture, which only the composition has.
 */
@HiltViewModel
internal class InviteLinkViewModel @Inject constructor(
    private val hostInvites: HostInvites,
    private val resources: ResourceHelper,
    private val clipboardManager: ClipboardManager,
    private val analytics: FlipcashAnalytics,
    private val cardLinks: GroupCardLinks,
) : ViewModel() {

    enum class Action { Share, Copy, Send }

    sealed interface Effect {
        /** Hand [url] to the system share sheet. */
        class Share(val url: String) : Effect {
            override fun toString(): String = "Share"
        }

        /** Send [url] to the chats picked in Recent Chats. */
        class Send(val url: String) : Effect {
            override fun toString(): String = "Send"
        }

        /** The link is on the clipboard. */
        data object Copied : Effect

        /** Frame 1e's offer: switch to the plain join link. */
        data object OpenJoinLink : Effect

        /** Frame 1c's offer: the host revokes a link in Manage Invites. */
        data object OpenManageInvites : Effect

        /** There is nothing to show, or the error that said so is done with; go back. */
        data object Close : Effect
    }

    data class State(val link: InviteLinkState = InviteLinkState.Loading)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _effects = Channel<Effect>(Channel.BUFFERED)
    val effects: Flow<Effect> = _effects.receiveAsFlow()

    private var chatId: ChatId? = null
    private var specific: String? = null
    private var job: Job? = null

    private val watch = InviteAccessWatch(hostInvites, viewModelScope)
    private var lost = false

    init {
        // The permission was taken away with the sheet up: the link goes with it.
        viewModelScope.launch { watch.lost.collect { lose() } }
    }

    /** Group Info never shows a cached link while the list loads or after a failed refresh. */
    suspend fun loadGroupInfoLink(key: InviteAccessKey, viewer: ID?, authorized: () -> Boolean): InviteLinkState {
        if (!authorized()) return InviteLinkState.None
        val loaded = withContext(Dispatchers.Default) { hostInvites.load(key.chatId) }
        currentCoroutineContext().ensureActive()
        if (loaded.exceptionOrNull()?.isLostInviteAccess() == true) {
            hostInvites.revokeAccess(key.chatId, key.revision)
        }
        if (loaded.isFailure || !authorized()) return InviteLinkState.None
        val current = hostInvites.current(key.chatId) ?: run {
            val result = hostInvites.currentOrCreate(key.chatId)
            currentCoroutineContext().ensureActive()
            analytics.trackInviteLinkCreated(key.chatId, result)
            (result as? InviteCreation.Created)?.invite ?: return InviteLinkState.None
        }
        val ready = current.toState() as? InviteLinkState.Ready ?: return InviteLinkState.None
        return if (authorized() && isCurrent(key.chatId, viewer, ready)) ready else InviteLinkState.None
    }

    fun isCurrent(chatId: ChatId, viewer: ID?, link: InviteLinkState.Ready): Boolean {
        val current = hostInvites.current(chatId) ?: return false
        val invite = current.invite
        return current.isActive && invite.chatId == chatId && invite.createdBy == viewer && current.url == link.url &&
            (invite.maxUses == 0L || invite.useCount < invite.maxUses) &&
            invite.expiresAt == link.expiresAt && invite.expiresAt?.let { it > Clock.System.now() } != false
    }

    /** End this presentation if the current link changes. A replacement needs a new open. */
    suspend fun awaitGroupInfoLinkLoss(
        link: InviteLinkState.Ready,
        chat: Flow<*>,
        viewerIds: Flow<ID?>,
        answeredFor: Flow<InviteAccessKey?>,
        usable: () -> Boolean,
    ) {
        withTimeoutOrNull(link.expiresAt?.minus(Clock.System.now()) ?: Duration.INFINITE) {
            combine(hostInvites.access, hostInvites.state, chat, viewerIds, answeredFor) { _, _, _, _, _ ->
                usable()
            }.first { !it }
        }
    }

    fun copyGroupInfoLink(chatId: ChatId, link: InviteLinkState.Ready, isCreator: Boolean) {
        val label = resources.getString(R.string.title_clipboardLabelGroupInviteLink)
        if (isCreator) {
            clipboardManager.setSensitiveText(link.url, label)
        } else {
            clipboardManager.setText(link.url, label)
            analytics.track(GroupEvents.inviteShared(GroupInviteMethod.COPY, chatId = chatId.analyticsId))
        }
    }

    fun handOverGroupInfoCard(
        chatId: ChatId,
        link: InviteLinkState.Ready,
        isCreator: Boolean,
        access: GroupCardLinks.Access,
    ) {
        val card = GroupCardLinks.Link(link.url, isInvite = isCreator, expiresAt = link.expiresAt, access = access)
        cardLinks.put(chatId, card)
        // A navigation that never reaches the card must not retain the chat in the singleton.
        addCloseable("group-info-card") { cardLinks.discard(chatId, card) }
    }

    /**
     * Hands the link showing to the group card about to open, in memory (the card's route is
     * saved). False while there is no link yet, so the sheet opens no card. [viewer] as in [onShare].
     */
    fun handOverCard(viewer: InviteAccessKey?): Boolean {
        if (revoked(viewer)) return false
        val chatId = chatId ?: return false
        val link = _state.value.link as? InviteLinkState.Ready ?: return false
        cardLinks.put(chatId, GroupCardLinks.Link(link.url, isInvite = true, expiresAt = link.expiresAt))
        return true
    }

    /** The viewer's permission state as the chat holds it now, so a change under the sheet is seen. */
    fun onViewer(key: InviteAccessKey?) = watch.bind(key)

    /** Whether the viewer at [key] is known to have lost `can_invite`, read as this sheet hands on to Manage Invites. */
    fun isDenied(key: InviteAccessKey?): Boolean = watch.denies(key)

    /**
     * Starts on [chatId]'s current link, or on the invite [inviteIdHex] when Manage Invites picked
     * one. Opening on what is already showing does nothing; a different invite reloads.
     */
    fun open(chatId: ChatId, inviteIdHex: String?) {
        // A link already in memory is not shown to a viewer known to have lost the permission.
        if (revoked()) return
        if (this.chatId == chatId && specific == inviteIdHex) return
        this.chatId = chatId
        specific = inviteIdHex
        job?.cancel()
        val known = if (inviteIdHex == null) hostInvites.current(chatId)?.toState() else null
        _state.update {
            State(
                link = known
                    // No current link: the tap on the row made this sheet to make one.
                    ?: if (inviteIdHex == null) InviteLinkState.Creating else InviteLinkState.Loading,
            )
        }
        job = viewModelScope.launch { load(chatId, inviteIdHex) }
    }

    private suspend fun load(chatId: ChatId, inviteIdHex: String?) {
        val loaded = hostInvites.load(chatId)
        loaded.exceptionOrNull()?.let { error ->
            if (error.isLostInviteAccess()) {
                // The viewer is no longer allowed to invite: back to the profile, as Manage Invites does.
                watch.refused(chatId)
                lose()
                return
            }
        }
        if (inviteIdHex != null) {
            val picked = hostInvites.state.value[chatId].orEmpty().firstOrNull { it.invite.id.toHex() == inviteIdHex }
            val link = picked?.toState()
            if (link is InviteLinkState.Ready) {
                _state.update { it.copy(link = link) }
            } else {
                _state.update { it.copy(link = InviteLinkState.None) }
                _effects.send(Effect.Close)
            }
            return
        }
        if (loaded.isFailure) {
            // A load that failed could be hiding a link that exists; make none, or this would add a second.
            _state.update { it.copy(link = InviteLinkState.None) }
            showInviteLinksNotLoaded(resources) { _effects.trySend(Effect.Close) }
            return
        }
        val current = hostInvites.current(chatId)?.toState()
        if (current != null) {
            _state.update { it.copy(link = current) }
            return
        }
        _state.update { it.copy(link = InviteLinkState.Creating) }
        create(chatId)
    }

    private suspend fun create(chatId: ChatId) {
        when (val result = hostInvites.currentOrCreate(chatId).also { analytics.trackInviteLinkCreated(chatId, it) }) {
            is InviteCreation.Created -> {
                val link = result.invite.toState()
                _state.update { it.copy(link = link) }
                if (link !is InviteLinkState.Ready) failed()
            }
            InviteCreation.TooMany -> {
                _state.update { it.copy(link = InviteLinkState.None) }
                showTooManyInviteLinks(
                    resources,
                    onManageInvites = {
                        _effects.trySend(Effect.OpenManageInvites)
                    },
                    onCancel = { _effects.trySend(Effect.Close) },
                )
            }
            InviteCreation.NotAvailable -> {
                _state.update { it.copy(link = InviteLinkState.None) }
                showInviteLinksNotAvailable(
                    resources,
                    // 1e: share the plain link this once, leaving Approve New Members off.
                    onShareJoinLink = { _effects.trySend(Effect.OpenJoinLink) },
                    onCancel = { _effects.trySend(Effect.Close) },
                )
            }
            is InviteCreation.Failed -> failed()
        }
    }

    private fun failed() {
        _state.update { it.copy(link = InviteLinkState.None) }
        showInviteLinkNotCreated(resources) { _effects.trySend(Effect.Close) }
    }

    /**
     * A tap on Share. [viewer] is the chat's viewer state read at the tap: the sheet is given a
     * change through [onViewer] a frame after the chat has it, and a tap can land in between.
     */
    fun onShare(viewer: InviteAccessKey?) = act(Action.Share, revoked(viewer))

    /** A tap on Copy, with [viewer] as in [onShare]. */
    fun onCopy(viewer: InviteAccessKey?) = act(Action.Copy, revoked(viewer))

    fun onSend() = act(Action.Send, revoked())

    // The tiles are disabled until the link is ready, so a tap that gets here without one is a
    // stale gesture; it has nothing to act on.
    private fun act(action: Action, revoked: Boolean) {
        // Asked again at the tap: the link may be one held from before the permission went.
        if (revoked) return
        val link = _state.value.link as? InviteLinkState.Ready ?: return
        perform(action, link.url)
    }

    /** Drops the link and closes the sheet once, whether a call was refused or the viewer's state changed under it. */
    private fun lose() {
        if (lost) return
        lost = true
        job?.cancel()
        _state.update { it.copy(link = InviteLinkState.None) }
        _effects.trySend(Effect.Close)
    }

    /**
     * True, with the sheet closing, when the viewer is known to have lost `can_invite`. A sheet
     * that has lost its link stays refused: the `DENIED` that took it may be all that is known.
     */
    private fun revoked(): Boolean {
        if (!lost && !watch.denied) return false
        lose()
        return true
    }

    /** As [revoked], and also true when [viewer], which the sheet may not have been given yet, has lost it. */
    private fun revoked(viewer: InviteAccessKey?): Boolean {
        if (!watch.denies(viewer)) return revoked()
        lose()
        return true
    }

    private fun perform(action: Action, url: String) {
        when (action) {
            Action.Share -> {
                analytics.track(GroupEvents.inviteShared(GroupInviteMethod.SHARE, chatId = chatId?.analyticsId))
                _effects.trySend(Effect.Share(url))
            }
            Action.Send -> _effects.trySend(Effect.Send(url))
            Action.Copy -> {
                clipboardManager.setSensitiveText(
                    text = url,
                    label = resources.getString(R.string.title_clipboardLabelGroupInviteLink),
                )
                analytics.track(GroupEvents.inviteShared(GroupInviteMethod.COPY, chatId = chatId?.analyticsId))
                _effects.trySend(Effect.Copied)
            }
        }
    }

    private fun HostInvite.toState(): InviteLinkState =
        url?.let { InviteLinkState.Ready(it, invite.expiresAt, invite.useCount, invite.maxUses) }
            ?: InviteLinkState.None
}

/** An invite's id as hex: what a nav step carries in place of the link. The id is not the secret. */
internal fun com.flipcash.services.models.chat.InviteId.toHex(): String =
    bytes.joinToString("") { "%02x".format(it) }
