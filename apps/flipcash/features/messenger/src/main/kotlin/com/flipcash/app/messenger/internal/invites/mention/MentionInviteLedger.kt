package com.flipcash.app.messenger.internal.invites.mention

import com.flipcash.services.models.chat.ChatId
import com.getcode.opencode.model.core.ID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What has been offered and what may not be paid for again, held for the app run so every chat
 * shares it. Keys carry the signed-in account, so another account on the same run starts clean.
 */
@Singleton
internal class MentionInviteLedger @Inject constructor() {

    /** One person in one group: offered at most once. */
    data class Key(val owner: ID, val group: ChatId, val user: ID) {
        val payee: Payee get() = Payee(owner, user)
    }

    /** One person across every group: what a paid block covers. */
    data class Payee(val owner: ID, val user: ID)

    private val evaluating = HashSet<Key>()
    private val prompted = HashSet<Key>()
    private val paidBlocked = HashSet<Payee>()

    /** Claims [key] while its lookups run. False when it was offered or is being looked up. */
    @Synchronized
    fun reserve(key: Key): Boolean = key !in prompted && evaluating.add(key)

    /** Gives up a claim that ended in no offer. */
    @Synchronized
    fun release(key: Key) {
        evaluating.remove(key)
    }

    /** Forgets an offer the sender never saw, so a later mention may raise it. */
    @Synchronized
    fun withdraw(key: Key) {
        evaluating.remove(key)
        prompted.remove(key)
    }

    @Synchronized
    fun markPrompted(key: Key) {
        evaluating.remove(key)
        prompted.add(key)
    }

    @Synchronized
    fun isPaidBlocked(payee: Payee): Boolean = payee in paidBlocked

    /** Takes the right to pay [payee]. False when another payment to them holds it. */
    @Synchronized
    fun blockPaid(payee: Payee): Boolean = paidBlocked.add(payee)

    /** Only for a payment that is known not to have left the wallet. */
    @Synchronized
    fun unblockPaid(payee: Payee) {
        paidBlocked.remove(payee)
    }
}
