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

    /** The chat this entry started or adopted, kept so a retry reuses it instead of starting again. */
    @Volatile
    var chat: ChatId? = null
        private set

    /**
     * True once this entry has attempted to create the chat, set before the start is sent and never
     * cleared. A start whose response was lost may still have created it, and the chat can then
     * arrive through the feed; it is still this entry's creation. False means any chat found was
     * there before this entry tried to make one.
     */
    @Volatile
    var created: Boolean = false
        private set

    private fun claim(): Boolean =
        _state.compareAndSet(State.Idle, State.Starting) || _state.compareAndSet(State.Failed, State.Starting)

    private suspend fun begin(using: DmStarting, quiet: Boolean, accept: suspend (ChatId) -> Boolean): ChatId? {
        created = true
        val started = using.startDm(dm.recipient, dm.rosterProof, key)
        // The id is checked before it is stored, so one that fails is never reused by a later send.
        val result = started.map { it to accept(it) }
        return result.fold(
            onSuccess = { (id, accepted) ->
                if (!accepted) {
                    trace("started DM is not the expected chat")
                    _state.value = if (quiet) State.Idle else State.Failed
                    return@fold null
                }
                chat = id
                _state.value = State.Started
                id
            },
            onFailure = {
                trace("failed to start a DM - ${it.localizedMessage}")
                // A quiet failure returns to Idle: cash and photos report their own failure, and a
                // Failed phase would draw the text "not delivered" banner whose retry only resends text.
                _state.value = if (quiet) State.Idle else State.Failed
                null
            },
        )
    }

    /** The started chat, or null when a start is already running or this one failed. */
    suspend fun start(using: DmStarting): ChatId? = ensure(existing = { null }, using = using)

    /**
     * The chat the first content goes into: the one already stored here, else a DM [existing] finds
     * for the recipient, else a new one from the idempotent start. Null when another call holds the
     * claim or the start failed. A chat found or started stays on [chat], so a retry never starts a
     * second one and never skips past one that was already created.
     *
     * [permitStart] runs after the lookup found nothing and before the start, the only point where
     * this entry creates a chat; false ends the call as a failure without creating one.
     *
     * [accept] judges every chat before it is stored or returned, the stored one included, so a
     * chat that is not the expected one is never reused by a later send.
     */
    suspend fun ensure(
        existing: suspend () -> ChatId?,
        using: DmStarting,
        quiet: Boolean = false,
        permitStart: suspend () -> Boolean = { true },
        accept: suspend (ChatId) -> Boolean = { true },
    ): ChatId? {
        if (!claim()) return null
        val known = chat ?: existing()
        if (known != null) {
            if (!accept(known)) {
                trace("pending DM is not the expected chat")
                _state.value = if (quiet) State.Idle else State.Failed
                return null
            }
            chat = known
            _state.value = State.Started
            return known
        }
        if (!permitStart()) {
            _state.value = if (quiet) State.Idle else State.Failed
            return null
        }
        return begin(using, quiet, accept)
    }

    /**
     * Returns to a state where the composer takes a retry, after content could not be dispatched.
     * A chat that was already created stays stored for that retry.
     */
    fun release(failed: Boolean) {
        _state.value = if (failed) State.Failed else State.Idle
    }
}
