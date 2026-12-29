package com.flipcash.app.messenger.internal.invites.mention

import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ClientMessageId
import com.flipcash.services.models.chat.IdempotencyKey
import com.getcode.opencode.model.core.RandomId
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Token
import com.getcode.solana.keys.Mint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** One offer to send one person the invite link. */
internal class MentionInviteOffer(
    val key: MentionInviteLedger.Key,
    val typedName: String,
    val person: MentionInvitePerson,
    val route: MentionInviteRules.Route,
    val canInvite: Boolean,
) {
    enum class Phase { Ready, Sending, Sent, PaymentUnknown, PaymentSent }

    /** [failureId] changes with each known failure, so the shake plays once per failure. */
    data class State(val phase: Phase = Phase.Ready, val failureId: Int? = null)

    val isPaid: Boolean get() = route == MentionInviteRules.Route.PaidStart

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    internal var presented = false

    /** Set by the strip once it has played [State.failureId], so a remount doesn't replay it. */
    var playedFailureId: Int? = null
    var keyboardWasUp: Boolean? = null

    // Retrying reuses the link, payment and message id.
    internal var link: String? = null
    internal var dmId: ChatId? = null
    internal var paid = false
    internal val idempotencyKey = IdempotencyKey.random()

    internal val linkMessageId = ClientMessageId(RandomId.toByteArray())
    private var failures = 0

    internal fun ready() = _state.update { it.copy(phase = Phase.Ready) }
    internal fun move(phase: Phase) = _state.update { State(phase) }
    internal fun fail() = _state.update { State(Phase.Ready, failureId = ++failures) }
}

/** Silent leaves feedback to the tray, Failed offers a retry. */
internal enum class PaidSendOutcome { Sent, Failed, Silent }

/** Main-thread queue for one chat. The ledger spans chats and visits. */
internal class MentionInviteOffers(
    private val services: MentionInviteServices,
    private val ledger: MentionInviteLedger,
    private val scope: CoroutineScope,
    private val worker: CoroutineContext,
) {
    private val _strip = MutableStateFlow<MentionInviteOffer?>(null)
    val strip = _strip.asStateFlow()
    private val _tray = MutableStateFlow<MentionInviteOffer?>(null)
    val tray = _tray.asStateFlow()
    private val _announcements = MutableSharedFlow<MentionInviteOffer.Phase>(extraBufferCapacity = 8)
    val announcements = _announcements.asSharedFlow()

    private val queue = ArrayDeque<MentionInviteOffer>()
    private var passes = 0
    private var lastPass: Job? = null

    /** This visit's lookups, and the ledger claims they hold, so leaving can drop both. */
    private val running = mutableListOf<Job>()
    private val reserved = mutableSetOf<MentionInviteLedger.Key>()
    private var visit = 0
    private var trayClosing = false
    private var closed = false

    // Reserve send order now. The callback releases the pass when delivery is known.
    fun messageSending(text: String, chat: MentionInviteChat): (delivered: Boolean) -> Unit {
        if (!chat.isGroup || closed || '@' !in text) return {}

        val delivered = CompletableDeferred<Boolean>()
        val previous = lastPass
        val startVisit = visit
        passes++
        reportHold()
        val pass = scope.launch {
            try {
                previous?.join()
                if (!delivered.await()) return@launch
                val mentions = withContext(worker) { MentionInviteRules.mentions(text) }
                for (mention in mentions) {
                    if (visit != startVisit) break
                    evaluate(mention, chat, startVisit)?.let(::show)
                }
            } finally {
                // Leaving has already counted this pass out.
                if (visit == startVisit) passes--
                reportHold()
            }
        }
        lastPass = pass
        running.removeAll { it.isCompleted }
        running += pass
        return { delivered.complete(it) }
    }

    private suspend fun evaluate(
        mention: MentionInviteRules.Mention,
        chat: MentionInviteChat,
        startVisit: Int,
    ): MentionInviteOffer? {
        val owner = services.owner ?: return null
        val person = attempt { services.person(mention.username) } ?: return null
        if (person.isOwn) return null
        if (attempt { services.isBlocked(person.userId) } != false) return null

        val key = MentionInviteLedger.Key(owner, chat.id, person.userId)
        if (!ledger.reserve(key)) return null
        reserved += key
        var offered = false
        try {
            if (attempt { services.membership(person.userId, chat) } != Membership.NotMember) return null
            // Only a confirmed absence allows a paid start. A failed search drops the offer.
            val route = attempt {
                when (val dm = services.existingDm(person.userId)) {
                    is DmLookup.Found -> MentionInviteRules.Route.Existing(dm.chatId)
                    DmLookup.Unavailable -> null
                    DmLookup.Absent -> services.sharedGroup(person.userId, chat.id)
                        ?.let { MentionInviteRules.Route.FreeStart(it) }
                        ?: MentionInviteRules.Route.PaidStart.takeUnless { ledger.isPaidBlocked(key.payee) }
                }
            } ?: return null

            // A lookup that swallowed its cancellation must not offer into a screen since left.
            currentCoroutineContext().ensureActive()
            offered = true
            return MentionInviteOffer(key, mention.typed, person, route, chat.canInvite)
        } finally {
            // Leaving released this visit's claims; a later visit may hold this one by now.
            if (visit == startVisit) {
                reserved -= key
                if (!offered) ledger.release(key)
            }
        }
    }

    fun presented(offer: MentionInviteOffer) {
        if (_strip.value === offer) offer.presented = true
    }

    private fun show(offer: MentionInviteOffer) {
        if (offer.isPaid && ledger.isPaidBlocked(offer.key.payee)) {
            ledger.release(offer.key)
            return
        }
        if (_strip.value == null) _strip.value = offer else queue.addLast(offer)
    }

    fun fee(offer: MentionInviteOffer): Flow<Fiat?> = services.fee(offer.person)

    fun paymentToken(): Flow<Token> = services.paymentToken()

    fun openTray(offer: MentionInviteOffer) {
        if (!offer.isPaid || _strip.value !== offer || _tray.value != null) return
        presented(offer)
        _tray.value = offer
        trayClosing = false
        reportHold()
    }

    fun finish(offer: MentionInviteOffer) {
        if (_tray.value === offer) {
            _tray.value = null
            trayClosing = true
        }
        if (_strip.value === offer) {
            presented(offer)
            advance()
        }
        reportHold()
    }

    fun trayGone() {
        trayClosing = false
        reportHold()
    }

    fun leave() {
        visit++
        // Claims and the push hold go now, not whenever the cancelled lookups notice.
        running.forEach { it.cancel() }
        running.clear()
        lastPass = null
        passes = 0
        reserved.forEach(ledger::release)
        reserved.clear()
        _strip.value?.takeUnless { it.presented }?.let { ledger.release(it.key) }
        queue.forEach { ledger.release(it.key) }
        queue.clear()
        _strip.value = null
        _tray.value = null
        trayClosing = false
        reportHold()
    }

    fun close() {
        leave()
        closed = true
        reportHold()
    }

    private fun advance() {
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (next.isPaid && ledger.isPaidBlocked(next.key.payee)) {
                ledger.release(next.key)
                continue
            }
            _strip.value = next
            return
        }
        _strip.value = null
    }

    private fun reportHold() {
        val held = !closed && (passes > 0 || _tray.value != null || trayClosing)
        services.holdPushAsk(this, held)
    }

    fun sendFree(offer: MentionInviteOffer) {
        // Only the docked offer: a row still fading out after its X must not send.
        if (offer.isPaid || _strip.value !== offer) return
        if (offer.state.value.phase != MentionInviteOffer.Phase.Ready) return
        presented(offer)
        // Moved before anything suspends, so a second tap finds it sending.
        offer.announce(MentionInviteOffer.Phase.Sending)
        scope.launch {
            val ready = withinBudget {
                val link = linkFor(offer) ?: return@withinBudget null
                freeDm(offer)?.let { dm -> link to dm }
            }
            if (ready == null || !post(offer, ready.first, ready.second)) {
                offer.fail()
                return@launch
            }
            offer.announce(MentionInviteOffer.Phase.Sent)
            delay(500.milliseconds)
            finish(offer)
        }
    }

    private suspend fun freeDm(offer: MentionInviteOffer): ChatId? {
        offer.dmId?.let { return it }
        offer.dmId = when (val route = offer.route) {
            is MentionInviteRules.Route.Existing -> route.chatId
            // Not from an account signed in since the offer was made.
            is MentionInviteRules.Route.FreeStart -> attempt {
                if (services.owner != offer.key.owner) return@attempt null
                services.startDm(offer.person.userId, route.rosterProof, offer.idempotencyKey)
            }
            MentionInviteRules.Route.PaidStart -> null
        }
        return offer.dmId
    }

    suspend fun sendPaid(offer: MentionInviteOffer, fee: Fiat?, mint: Mint?): PaidSendOutcome {
        if (!offer.isPaid || offer.state.value.phase != MentionInviteOffer.Phase.Ready) {
            return PaidSendOutcome.Silent
        }
        offer.announce(MentionInviteOffer.Phase.Sending)

        val cleared = when (val checked = withinBudget { preflight(offer) }) {
            null -> return offer.failed()
            Preflight.OtherAccount -> {
                offer.ready()
                return PaidSendOutcome.Silent
            }
            is Preflight.Cleared -> checked
        }
        val link = cleared.link
        if (offer.dmId == null) offer.dmId = cleared.dm
        if (offer.dmId == null) {
            if (!offer.paid) {
                // Nothing is paid for a tray that went away while the link was being made.
                if (_tray.value !== offer) {
                    offer.ready()
                    return PaidSendOutcome.Silent
                }
                pay(offer, fee, mint)?.let { return it }
            }
            if (services.owner == offer.key.owner) {
                offer.dmId = attempt { services.waitForDm(offer.person.userId, 10.seconds) }
            }
        }
        val dm = offer.dmId ?: run {
            offer.announce(MentionInviteOffer.Phase.PaymentSent)
            return PaidSendOutcome.Silent
        }

        if (!post(offer, link, dm)) return offer.failed()

        offer.announce(MentionInviteOffer.Phase.Sent)
        return PaidSendOutcome.Sent
    }

    private sealed interface Preflight {
        data object OtherAccount : Preflight
        data class Cleared(val link: String, val dm: ChatId?) : Preflight
    }

    private suspend fun preflight(offer: MentionInviteOffer): Preflight? {
        val link = linkFor(offer) ?: return null
        if (!offer.paid && services.owner != offer.key.owner) return Preflight.OtherAccount
        offer.dmId?.let { return Preflight.Cleared(link, it) }
        // Asked again as the money would leave: a DM may have appeared, or the store gone.
        return when (val dm = attempt { services.existingDm(offer.person.userId) } ?: DmLookup.Unavailable) {
            is DmLookup.Found -> Preflight.Cleared(link, dm.chatId)
            DmLookup.Unavailable -> null
            DmLookup.Absent -> Preflight.Cleared(link, null)
        }
    }

    // Tie the work to the screen, but bound the swipe even when a lookup ignores cancellation.
    private suspend fun <T : Any> withinBudget(work: suspend () -> T?): T? {
        val job = scope.async(start = CoroutineStart.UNDISPATCHED) { work() }
        return try {
            withTimeoutOrNull(MentionInviteRules.PREFLIGHT_BUDGET) { job.await() }
        } catch (e: CancellationException) {
            // The scope ended under the work. A cancelled caller still throws.
            currentCoroutineContext().ensureActive()
            null
        } finally {
            job.cancel()
        }
    }

    private suspend fun post(offer: MentionInviteOffer, link: String, dm: ChatId): Boolean =
        services.owner == offer.key.owner && attempt { services.post(link, dm, offer.linkMessageId) } == true

    private fun MentionInviteOffer.failed(): PaidSendOutcome {
        fail()
        return PaidSendOutcome.Failed
    }

    /** Null when the fee was paid; otherwise how the swipe ends. */
    private suspend fun pay(offer: MentionInviteOffer, fee: Fiat?, mint: Mint?): PaidSendOutcome? {
        if (fee == null) {
            offer.ready()
            return PaidSendOutcome.Silent
        }
        val payee = offer.key.payee
        if (!ledger.blockPaid(payee)) return offer.unknown()

        // The block stays on every way out but an answer that nothing left the wallet.
        val result = try {
            services.pay(offer.person, PaymentQuote(offer.key.owner, mint, fee)) { _tray.value === offer }
        } catch (e: CancellationException) {
            offer.unknown()
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        val error = result.exceptionOrNull() ?: run {
            offer.paid = true
            return null
        }
        return when (MentionInviteRules.classify(error)) {
            MentionInviteRules.PaymentFailure.Declined -> {
                ledger.unblockPaid(payee)
                offer.ready()
                PaidSendOutcome.Silent
            }
            MentionInviteRules.PaymentFailure.NotCharged -> {
                ledger.unblockPaid(payee)
                offer.failed()
            }
            MentionInviteRules.PaymentFailure.Unknown -> offer.unknown()
        }
    }

    private fun MentionInviteOffer.unknown(): PaidSendOutcome {
        announce(MentionInviteOffer.Phase.PaymentUnknown)
        return PaidSendOutcome.Silent
    }

    private suspend fun linkFor(offer: MentionInviteOffer): String? {
        offer.link?.let { return it }
        if (services.owner != offer.key.owner) return null
        return attempt { services.inviteLink(offer.key.group, offer.canInvite) }
            ?.takeIf { services.owner == offer.key.owner }
            ?.also { offer.link = it }
    }

    private fun MentionInviteOffer.announce(phase: MentionInviteOffer.Phase) {
        move(phase)
        _announcements.tryEmit(phase)
    }

    private suspend fun <T> attempt(block: suspend () -> T): T? = try {
        block()
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }
}
