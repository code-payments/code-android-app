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
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** One offer to send one person the invite link. */
internal class MentionInviteOffer(
    val key: MentionInviteLedger.Key,
    /** The handle as the sender typed it, without the `@`. */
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

    /** Whether the sender has had it in front of them; one they never saw may be raised again. */
    internal var presented = false

    /** Set by the strip once it has played [State.failureId], so a remount doesn't replay it. */
    var playedFailureId: Int? = null

    /** Whether the keyboard was up when the tray opened; kept here so a remounted tray still knows. */
    var keyboardWasUp: Boolean? = null

    // What a retry must not redo.
    internal var link: String? = null
    internal var dmId: ChatId? = null
    internal var paid = false
    internal val idempotencyKey = IdempotencyKey.random()

    /** The link message's id, the same on every try so the server keeps one copy. */
    internal val linkMessageId = ClientMessageId(RandomId.toByteArray())
    private var failures = 0

    internal fun ready() = _state.update { it.copy(phase = Phase.Ready) }
    internal fun sending() = _state.update { State(Phase.Sending) }
    internal fun move(phase: Phase) = _state.update { State(phase) }
    internal fun fail() = _state.update { State(Phase.Ready, failureId = ++failures) }
}

/** What a screen reader is told as an offer moves. */
internal enum class MentionInviteAnnouncement { Sending, Sent, PaymentUnknown, PaymentSent }

/** How a paid swipe ended, for the control that ran it. */
internal enum class PaidSendOutcome {
    Sent,

    /** A known failure the sender may swipe again. */
    Failed,

    /** The control rests: the tray's state says what happened, or there is nothing to say. */
    Silent,
}

/**
 * The offers one chat raises after its sends: which to make, in what order, and what Send Invite
 * does with each. Mirrors iOS `MentionInviteOffers` in its strip presentation.
 *
 * Every call is made on [scope]'s (main) dispatcher.
 */
internal class MentionInviteOffers(
    private val services: MentionInviteServices,
    private val ledger: MentionInviteLedger,
    private val scope: CoroutineScope,
    /** Where the message text is scanned, off the main thread. */
    private val worker: CoroutineContext,
    private val successHold: Duration = 500.milliseconds,
    private val dmTimeout: Duration = 10.seconds,
    /** How long a send may spend on its link and DM lookups before it gives the control back. */
    private val preflightBudget: Duration = MentionInviteRules.PREFLIGHT_BUDGET,
) {
    private val _strip = MutableStateFlow<MentionInviteOffer?>(null)

    /** The offer docked above the composer. */
    val strip: StateFlow<MentionInviteOffer?> = _strip.asStateFlow()

    private val _tray = MutableStateFlow<MentionInviteOffer?>(null)

    /** The paid offer whose tray is open. */
    val tray: StateFlow<MentionInviteOffer?> = _tray.asStateFlow()

    private val _announcements = MutableSharedFlow<MentionInviteAnnouncement>(extraBufferCapacity = 8)
    val announcements: SharedFlow<MentionInviteAnnouncement> = _announcements.asSharedFlow()

    private val queue = ArrayDeque<MentionInviteOffer>()
    private var passes = 0
    private var lastPass: Job? = null

    /** This visit's lookups, and the ledger claims they hold, so leaving can drop both. */
    private val running = mutableListOf<Job>()
    private val reserved = mutableSetOf<MentionInviteLedger.Key>()
    private var visit = 0
    private var trayClosing = false
    private var closed = false

    /**
     * Call as a text message leaves, and call the result with whether the server took it. The pass
     * takes its place in line now, so a later message's offers never overtake an earlier one's.
     */
    fun messageSending(text: String, chat: MentionInviteChat): (delivered: Boolean) -> Unit {
        // Only a cheap look here: the message is leaving, and the scan can wait for the answer.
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
            // Null on a failed lookup too: an error never decides the route.
            val route = attempt {
                val existing = when (val dm = services.existingDm(person.userId)) {
                    is DmLookup.Found -> dm.chatId
                    DmLookup.Absent -> null
                    // Not knowing is no reason to charge; a later mention asks again.
                    DmLookup.Unavailable -> return@attempt null
                }
                MentionInviteRules.route(
                    existingDm = existing,
                    isPaidBlocked = { ledger.isPaidBlocked(key.payee) },
                    sharedGroup = { services.sharedGroup(person.userId, chat.id) },
                )
            } ?: return null

            // A lookup that swallowed its cancellation must not offer into a screen since left.
            currentCoroutineContext().ensureActive()
            // The claim is kept until the offer is seen, or withdrawn unseen.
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

    /** The strip has [offer] on screen. */
    fun presented(offer: MentionInviteOffer) {
        if (offer.presented || _strip.value !== offer) return
        offer.presented = true
        ledger.markPrompted(offer.key)
    }

    private fun show(offer: MentionInviteOffer) {
        if (offer.isPaid && ledger.isPaidBlocked(offer.key.payee)) {
            ledger.withdraw(offer.key)
            return
        }
        if (_strip.value == null) _strip.value = offer else queue.addLast(offer)
    }

    /** What opening a chat with [offer]'s person costs, null until it is priced. */
    fun fee(offer: MentionInviteOffer): Flow<Fiat?> = services.fee(offer.person)

    /** The token the paid tray's swipe pays with. */
    fun paymentToken(): Flow<Token> = services.paymentToken()

    /** View Invite: the strip's paid offer moves into its tray. */
    fun openTray(offer: MentionInviteOffer) {
        if (!offer.isPaid || _strip.value !== offer || _tray.value != null) return
        presented(offer)
        _tray.value = offer
        trayClosing = false
        reportHold()
    }

    /** ×, a drag down, or a completed send. */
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

    /** The tray has finished leaving the screen. */
    fun trayGone() {
        trayClosing = false
        reportHold()
    }

    /** Leaving the chat: lookups stop and offers never seen may be raised again. */
    fun leave() {
        visit++
        // Claims and the push hold go now, not whenever the cancelled lookups notice.
        running.forEach { it.cancel() }
        running.clear()
        lastPass = null
        passes = 0
        reserved.forEach(ledger::release)
        reserved.clear()
        _strip.value?.takeUnless { it.presented }?.let { ledger.withdraw(it.key) }
        queue.forEach { ledger.withdraw(it.key) }
        queue.clear()
        _strip.value = null
        _tray.value = null
        trayClosing = false
        reportHold()
    }

    /** [leave], for good. */
    fun close() {
        leave()
        closed = true
        reportHold()
    }

    private fun advance() {
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (next.isPaid && ledger.isPaidBlocked(next.key.payee)) {
                ledger.withdraw(next.key)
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

    /** Send Invite on the strip, for the routes that cost nothing. */
    fun sendFree(offer: MentionInviteOffer) {
        // Only the docked offer: a row still fading out after its X must not send.
        if (offer.isPaid || _strip.value !== offer) return
        if (offer.state.value.phase != MentionInviteOffer.Phase.Ready) return
        presented(offer)
        // Moved before anything suspends, so a second tap finds it sending.
        offer.sending()
        announce(MentionInviteAnnouncement.Sending)
        scope.launch {
            val ready = withinBudget {
                val link = linkFor(offer) ?: return@withinBudget null
                freeDm(offer)?.let { dm -> link to dm }
            }
            if (ready == null || !post(offer, ready.first, ready.second)) {
                offer.fail()
                return@launch
            }
            offer.move(MentionInviteOffer.Phase.Sent)
            announce(MentionInviteAnnouncement.Sent)
            delay(successHold)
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

    /**
     * The paid tray's swipe, with the [fee] and token [mint] it was showing. The caller closes the
     * tray with [finish] after [PaidSendOutcome.Sent].
     */
    suspend fun sendPaid(offer: MentionInviteOffer, fee: Fiat?, mint: Mint?): PaidSendOutcome {
        if (!offer.isPaid || offer.state.value.phase != MentionInviteOffer.Phase.Ready) {
            return PaidSendOutcome.Silent
        }
        offer.sending()
        announce(MentionInviteAnnouncement.Sending)

        // Before the money and inside the budget, so a link or lookup that can't be had, or that
        // never answers, costs nothing and leaves the control for another swipe.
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
        // Nothing suspends from the budget's answer to the tray check and the payment below.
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
                offer.dmId = attempt { services.waitForDm(offer.person.userId, dmTimeout) }
            }
        }
        val dm = offer.dmId ?: run {
            offer.move(MentionInviteOffer.Phase.PaymentSent)
            announce(MentionInviteAnnouncement.PaymentSent)
            return PaidSendOutcome.Silent
        }

        if (!post(offer, link, dm)) return offer.failed()

        offer.move(MentionInviteOffer.Phase.Sent)
        announce(MentionInviteAnnouncement.Sent)
        return PaidSendOutcome.Sent
    }

    /** What a paid send learned before any money moves. */
    private sealed interface Preflight {
        /** Another account is signed in: it reads and pays nothing for this offer. */
        data object OtherAccount : Preflight

        /** The link to send, and the DM to send it to when one already exists. */
        data class Cleared(val link: String, val dm: ChatId?) : Preflight
    }

    /** The link and the DM lookup a paid send needs first; null when either can't be had. */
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

    /**
     * [work]'s answer, or null once [preflightBudget] has passed or [scope] has ended.
     *
     * The work runs as its own job and is only waited for, so a call that ignores cancellation
     * cannot hold the caller past the budget: its late answer goes to nobody. A swipe runs where it
     * can't be cancelled, which is why the bound is here and not left to the caller.
     */
    private suspend fun <T : Any> withinBudget(work: suspend () -> T?): T? {
        val job = scope.async(start = CoroutineStart.UNDISPATCHED) { work() }
        return try {
            withTimeoutOrNull(preflightBudget) { job.await() }
        } catch (e: CancellationException) {
            // The scope ended under the work. A cancelled caller still throws.
            currentCoroutineContext().ensureActive()
            null
        } finally {
            job.cancel()
        }
    }

    /** Sends [link] to [dm], but only from the account the offer was raised for. */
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
        move(MentionInviteOffer.Phase.PaymentUnknown)
        announce(MentionInviteAnnouncement.PaymentUnknown)
        return PaidSendOutcome.Silent
    }

    /** The offer's link, made only while the account it was raised for is signed in. */
    private suspend fun linkFor(offer: MentionInviteOffer): String? {
        offer.link?.let { return it }
        if (services.owner != offer.key.owner) return null
        return attempt { services.inviteLink(offer.key.group, offer.canInvite) }
            ?.takeIf { services.owner == offer.key.owner }
            ?.also { offer.link = it }
    }

    private fun announce(announcement: MentionInviteAnnouncement) {
        _announcements.tryEmit(announcement)
    }

    /** [block]'s answer, or null when it threw. Still throws when this coroutine is cancelled. */
    private suspend fun <T> attempt(block: suspend () -> T): T? = try {
        block()
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }
}
