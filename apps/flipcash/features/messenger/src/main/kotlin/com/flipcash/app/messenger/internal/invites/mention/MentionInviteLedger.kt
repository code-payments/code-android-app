package com.flipcash.app.messenger.internal.invites.mention

import com.flipcash.services.models.chat.ChatId
import com.getcode.opencode.model.core.ID
import javax.inject.Inject
import javax.inject.Singleton

/** Each account can prompt once per group and pay at most once per person across groups. */
@Singleton
internal class MentionInviteLedger @Inject constructor() {

    /** One person in one group: offered at most once. */
    data class Key(val owner: ID, val group: ChatId, val user: ID) {
        val payee: Payee get() = Payee(owner, user)
    }

    data class Payee(val owner: ID, val user: ID)

    // Keep a reservation once presented. Only abandoned lookups and unseen offers release it.
    private val reserved = HashSet<Key>()
    private val paidBlocked = HashSet<Payee>()

    @Synchronized fun reserve(key: Key) = reserved.add(key)
    @Synchronized fun release(key: Key) { reserved.remove(key) }

    @Synchronized fun isPaidBlocked(payee: Payee) = payee in paidBlocked
    @Synchronized fun blockPaid(payee: Payee) = paidBlocked.add(payee)

    /** Release only when we know nothing left the wallet. */
    @Synchronized fun unblockPaid(payee: Payee) { paidBlocked.remove(payee) }
}
