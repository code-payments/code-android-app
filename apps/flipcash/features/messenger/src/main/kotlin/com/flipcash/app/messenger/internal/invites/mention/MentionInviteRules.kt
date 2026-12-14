package com.flipcash.app.messenger.internal.invites.mention

import com.flipcash.app.messenger.internal.payment.StartChattingPayer
import com.flipcash.services.models.ResolveContactError
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.ui.detectMentions
import com.flipcash.shared.chat.ui.detectUrls
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.core.errors.SubmitIntentError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The platform-free rules for offering an @-mentioned non-member a group's invite link over DM
 * (`docs/specs/groups/mention-invite-dm.md`), mirrored from iOS `MentionInvite`.
 */
internal object MentionInviteRules {

    /** The most of the sender's private groups the shared-group search reads. */
    const val CANDIDATE_LIMIT = 20

    /** The shared-group search's whole time budget; running out counts as a failed lookup. */
    val SEARCH_BUDGET: Duration = 5.seconds

    /**
     * How long Send Invite may spend making its link and looking up the DM before it stops and
     * gives the control back. The spec names no figure; this is the DM wait's.
     */
    val PREFLIGHT_BUDGET: Duration = 10.seconds

    /** A handle a sent message mentions: as the sender typed it, and as the lookup takes it. */
    data class Mention(val typed: String, val username: String)

    /**
     * Each distinct handle [text] mentions, in order of first appearance, skipping any inside a
     * link. Two spellings of one handle are one mention, typed as it first appears.
     */
    fun mentions(text: String): List<Mention> =
        detectMentions(text, detectUrls(text))
            .distinctBy { it.username }
            .map { Mention(typed = text.substring(it.start + 1, it.end), username = it.username) }

    /** One of the sender's chats, as the shared-group search weighs it. */
    data class Chat(
        val id: ChatId,
        val isGroup: Boolean,
        val isPrivate: Boolean,
        val lastActivity: Instant,
    )

    /**
     * The groups the search reads, in order: the private groups other than [current], most
     * recently active first, at most [CANDIDATE_LIMIT]. Equal activity orders by id bytes,
     * ascending, so both apps read the same groups in the same order. A group listed twice, by
     * two reads of the list, takes one place at its most recent activity.
     */
    fun candidates(chats: List<Chat>, current: ChatId): List<ChatId> =
        chats
            .filter { it.isGroup && it.isPrivate && it.id != current }
            .sortedWith { a, b ->
                val byActivity = b.lastActivity.compareTo(a.lastActivity)
                if (byActivity != 0) byActivity else compareUnsigned(a.id.bytes, b.id.bytes)
            }
            .distinctBy { it.id }
            .take(CANDIDATE_LIMIT)
            .map { it.id }

    private fun compareUnsigned(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val difference = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
            if (difference != 0) return difference
        }
        return a.size - b.size
    }

    /** A group's roster as `GetRoster` returned it, every page. */
    data class RosterRead(
        /** Everyone the read listed. */
        val members: Set<ID>,
        /** How many rows the read listed. */
        val listed: Int,
        /** How many members the roster summary says the group holds. */
        val memberCount: Long,
        /** Whether the pages were read to the end and all reported the same roster summary. */
        val coherent: Boolean = true,
    ) {
        /** Whether the read listed everyone the summary counts; a partial roster proves nothing. */
        val isWhole: Boolean get() = coherent && listed.toLong() == memberCount
    }

    /** The search ran past [SEARCH_BUDGET]. */
    class SearchTimedOut : Exception("Shared-group search timed out")

    private class Found<T>(val value: T)

    /**
     * [block]'s answer, or [SearchTimedOut] once [budget] has passed. The block is not a child of
     * the caller: one that ignores cancellation must not hold it past the budget, which waiting on
     * a child would.
     */
    suspend fun <T> withinBudget(budget: Duration, block: suspend () -> T): T {
        val work = CoroutineScope(currentCoroutineContext() + SupervisorJob()).async { block() }
        try {
            val found = withTimeoutOrNull(budget) { Found(work.await()) } ?: throw SearchTimedOut()
            return found.value
        } finally {
            work.cancel()
        }
    }

    /**
     * The first of [candidates] whose whole roster lists [person], read one at a time in order,
     * or null when none does. A partial roster is skipped. A read that throws, or a search that
     * runs past [budget], throws: a failed lookup never decides the route.
     */
    suspend fun sharedGroup(
        person: ID,
        candidates: List<ChatId>,
        budget: Duration = SEARCH_BUDGET,
        read: suspend (ChatId) -> RosterRead,
    ): ChatId? {
        if (candidates.isEmpty()) return null
        return withinBudget(budget) {
            candidates.firstOrNull { candidate ->
                val roster = read(candidate)
                roster.isWhole && person in roster.members
            }
        }
    }

    /** How the sender reaches the mentioned person's DM. */
    sealed interface Route {
        /** A DM with them is already open. */
        data class Existing(val chatId: ChatId) : Route

        /** No DM, but a private group both belong to lets `StartChat` open one free. */
        data class FreeStart(val rosterProof: ChatId) : Route

        /** No DM and no shared private group: the start-chat fee opens one. */
        data object PaidStart : Route
    }

    /**
     * The route to offer, or null when there is none to offer: Paid start is withheld from a
     * person whose paid tray already ended unknown or paid. [sharedGroup] runs only without an
     * existing DM; its error propagates, so a failed lookup never falls through to Paid start.
     */
    suspend fun route(
        existingDm: ChatId?,
        isPaidBlocked: () -> Boolean,
        sharedGroup: suspend () -> ChatId?,
    ): Route? {
        if (existingDm != null) return Route.Existing(existingDm)
        sharedGroup()?.let { return Route.FreeStart(it) }
        return if (isPaidBlocked()) null else Route.PaidStart
    }

    /** What a paid tray's failed payment means for the sender's money. */
    enum class PaymentFailure {
        /** A check stopped it before anything was submitted, and the payer already said why. */
        Declined,

        /** Nothing left the wallet: never submitted, or refused in a response. Can be retried. */
        NotCharged,

        /** The submission got no answer the app can read, so it may have settled. Never retried. */
        Unknown,
    }

    /**
     * Classifies what [StartChattingPayer.pay] failed with. Only a check that ran before the
     * payment, a failed recipient lookup, and an explicit refusal in the server's response are not
     * charged; anything else, cancellation and a closed stream included, is [PaymentFailure.Unknown].
     */
    fun classify(error: Throwable): PaymentFailure = when (error) {
        is StartChattingPayer.PaymentBlocked,
        // Nothing left the wallet, and the sender has to look again before swiping.
        is StartChattingPayer.ConsentChanged -> PaymentFailure.Declined
        is StartChattingPayer.NotSubmitted -> PaymentFailure.NotCharged
        // The recipient is resolved before anything is submitted.
        is ResolveContactError -> PaymentFailure.NotCharged
        is SubmitIntentError.Denied,
        is SubmitIntentError.InvalidIntent,
        is SubmitIntentError.Signature -> PaymentFailure.NotCharged
        // A retry of a submission that did land answers "intent already exists".
        is SubmitIntentError.StaleState ->
            if (error.isIntentAlreadyExists) PaymentFailure.Unknown else PaymentFailure.NotCharged
        else -> PaymentFailure.Unknown
    }
}
