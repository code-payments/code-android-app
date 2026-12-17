package com.flipcash.app.messenger.internal.request

import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.IdempotencyKey
import com.flipcash.services.models.chat.StartChatParameters
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.amountEach
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.ChatDraftSnapshot
import com.flipcash.shared.chat.ChatDraftStore
import com.flipcash.shared.chat.DmChatResolver
import com.flipcash.shared.chat.GroupRosters
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Fiat.FormattingRule
import com.getcode.utils.trace
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pay Another Way: a payer who can't fund a collection messages the requester to arrange payment.
 *
 * The DM opens with a draft that states the amount; nothing is sent, and no chat is created, until
 * the payer sends it.
 */
internal object PayAnotherWay {

    /** The first message, as a draft: the request's amount in its own currency, as the app formats it. */
    fun draft(amount: Fiat): String =
        "Hey, can I send you the ${amount.formatted(FormattingRule.None)} another way?"

    /**
     * The DM to open for [request], or null when it has nobody to message or nothing to state: no
     * group to prove membership with, or a collection that doesn't ask for a fixed amount.
     */
    fun dm(request: PaymentRequest, recipientName: String): AppRoute.Messaging.PendingDm? {
        val chatId = request.requestChatId ?: return null
        val amount = request.collection?.amountEach ?: return null
        return AppRoute.Messaging.PendingDm(
            recipient = request.creator,
            recipientName = recipientName,
            rosterProof = chatId,
            draft = draft(amount),
        )
    }

    /** Whether [dm] can build a DM for [request]: the inputs exist, whatever the requester's name turns out to be. */
    fun canMessage(request: PaymentRequest): Boolean = dm(request, recipientName = "") != null

    /**
     * Where Pay Another Way goes. With no DM yet it opens the pending one. With one, it opens that
     * chat with the keyboard up and the draft in its composer, keeping a draft the payer had
     * already typed there, and the reply target of one that had no text yet.
     */
    suspend fun destination(
        dm: AppRoute.Messaging.PendingDm,
        existingDm: ChatId?,
        drafts: ChatDraftStore,
    ): AppRoute {
        if (existingDm == null) return dm
        val existing = drafts.load(existingDm)
        if (existing?.text.isNullOrBlank()) {
            // A draft that is only a reply strip keeps its target: the payer still means to answer it.
            drafts.save(existingDm, ChatDraftSnapshot(text = dm.draft, replyTarget = existing?.replyTarget))
        }
        return AppRoute.Messaging.Chat(
            identifier = ChatIdentifier.ByChatId(existingDm),
            openKeyboard = true,
        )
    }
}

/**
 * Where Pay Another Way goes, for a payer whose DM with the requester may already exist: the
 * resolver finds a DM held on this device, and a failed lookup reads as none.
 */
internal fun payAnotherWayRoute(
    dms: DmChatResolver,
    drafts: ChatDraftStore,
): suspend (AppRoute.Messaging.PendingDm) -> AppRoute = { dm ->
    PayAnotherWay.destination(dm, existingDm = dms.getChatId(dm.recipient).getOrNull(), drafts = drafts)
}

/** Starts a DM on the server. */
internal fun interface DmStarting {
    suspend fun startDm(recipient: ID, rosterProof: ChatId, idempotencyKey: IdempotencyKey): Result<ChatId>
}

internal class CoordinatorDmStarting(private val coordinator: ChatCoordinator) : DmStarting {
    override suspend fun startDm(
        recipient: ID,
        rosterProof: ChatId,
        idempotencyKey: IdempotencyKey,
    ): Result<ChatId> = coordinator
        .create(StartChatParameters.Dm(recipient = recipient, rosterProof = rosterProof), idempotencyKey)
        .map { it.chatId }
}

/**
 * Whether the group named as a pending DM's proof still lists the viewer and the recipient, judged
 * when the first message is sent: a removal after the composer opened must not start the DM.
 */
internal fun interface RosterProof {
    suspend fun holds(chatId: ChatId, viewer: ID, recipient: ID): Boolean
}

/** [RosterProof] read from [GroupRosters]: the confirmed roster, read again first when it is in doubt. */
internal class ConfirmedRosterProof(
    private val rosters: GroupRosters,
    private val viewer: () -> ID?,
) : RosterProof {
    override suspend fun holds(chatId: ChatId, viewer: ID, recipient: ID): Boolean {
        if (this.viewer() != viewer) return false
        val roster = rosters.confirmedRoster(chatId)
            ?: rosters.load(chatId).getOrNull()?.let { rosters.confirmedRoster(chatId) }
            ?: return false
        return roster.any { it.userId == viewer } && roster.any { it.userId == recipient }
    }
}

/**
 * Starting the pending DM: the one call that creates the chat. The idempotency key is minted once
 * and reused by every retry, so a retry after a lost response returns the chat the first attempt
 * made instead of a second one.
 *
 * A started chat stays [State.Started]: the first message is being queued and the screen is about
 * to be replaced, so the composer stays locked and a second tap can't enqueue the text again under
 * a fresh message id.
 */
internal class PendingDmStart(private val dm: AppRoute.Messaging.PendingDm) {

    enum class State { Idle, Starting, Started, Failed }

    private val key = IdempotencyKey.random()
    private val _state = MutableStateFlow(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /**
     * The started chat, or null when a start is already running or this one failed. With a [proof],
     * nothing is created unless the group still lists both people; a refusal reads as a failed start.
     */
    suspend fun start(using: DmStarting, proof: RosterProof? = null, viewer: ID? = null): ChatId? {
        if (!_state.compareAndSet(State.Idle, State.Starting) &&
            !_state.compareAndSet(State.Failed, State.Starting)
        ) {
            return null
        }
        if (proof != null && (viewer == null || !proof.holds(dm.rosterProof, viewer, dm.recipient))) {
            trace("not starting a DM - the roster no longer lists both people")
            _state.value = State.Failed
            return null
        }
        return using.startDm(dm.recipient, dm.rosterProof, key).fold(
            onSuccess = {
                _state.value = State.Started
                it
            },
            onFailure = {
                trace("failed to start a DM - ${it.localizedMessage}")
                _state.value = State.Failed
                null
            },
        )
    }
}
