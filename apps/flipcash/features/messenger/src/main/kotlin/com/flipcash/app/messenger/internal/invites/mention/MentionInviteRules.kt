package com.flipcash.app.messenger.internal.invites.mention

import com.flipcash.app.messenger.internal.payment.StartChattingPayer
import com.flipcash.services.models.ResolveContactError
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.ui.detectMentions
import com.flipcash.shared.chat.ui.detectUrls
import com.getcode.opencode.model.core.ID
import com.flipcash.app.messenger.internal.payment.refusedByServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Shared with iOS. See docs/specs/groups/mention-invite-dm.md. */
internal object MentionInviteRules {
    const val CANDIDATE_LIMIT = 20
    val SEARCH_BUDGET = 5.seconds
    val PREFLIGHT_BUDGET = 10.seconds

    data class Mention(val typed: String, val username: String)

    fun mentions(text: String): List<Mention> =
        detectMentions(text, detectUrls(text))
            .distinctBy { it.username }
            .map { Mention(typed = text.substring(it.start + 1, it.end), username = it.username) }

    data class Chat(val id: ChatId, val isGroup: Boolean, val isPrivate: Boolean, val lastActivity: Instant)

    // Break ties by unsigned id bytes on both platforms. Deduplicate before applying the limit.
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

    data class RosterRead(val members: Set<ID>, val listed: Int, val memberCount: Long, val coherent: Boolean = true) {
        val isWhole get() = coherent && listed.toLong() == memberCount
    }

    class SearchTimedOut : Exception("Shared-group search timed out")

    private class Found<T>(val value: T)

    // Waiting for a child that ignores cancellation would extend the budget.
    suspend fun <T> withinBudget(budget: Duration, block: suspend () -> T): T {
        val work = CoroutineScope(currentCoroutineContext() + SupervisorJob()).async { block() }
        try {
            val found = withTimeoutOrNull(budget) { Found(work.await()) } ?: throw SearchTimedOut()
            return found.value
        } finally {
            work.cancel()
        }
    }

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

    sealed interface Route {
        data class Existing(val chatId: ChatId) : Route
        data class FreeStart(val rosterProof: ChatId) : Route
        data object PaidStart : Route
    }

    enum class PaymentFailure { Declined, NotCharged, Unknown }

    // Only an explicit refusal or a failure before submission is safe to retry.
    fun classify(error: Throwable): PaymentFailure = when (error) {
        is StartChattingPayer.PaymentBlocked,
        is StartChattingPayer.ConsentChanged -> PaymentFailure.Declined
        is StartChattingPayer.NotSubmitted, is ResolveContactError -> PaymentFailure.NotCharged
        else -> if (error.refusedByServer) PaymentFailure.NotCharged else PaymentFailure.Unknown
    }
}
