package com.flipcash.shared.chat.internal.delegates

import com.flipcash.app.persistence.sources.AccountStore
import com.flipcash.app.persistence.sources.inChatTransaction
import com.flipcash.app.persistence.sources.openAccountStore
import com.flipcash.services.user.UserManager
import com.getcode.opencode.model.accounts.AccountCluster

/**
 * The account a chat request is made for, fixed before the request leaves, and the database its
 * answer is stored in.
 *
 * Sign-in sets the account up before it opens its database, so the database open can still be the
 * previous account's while requests already sign as the next one. [pin] therefore asks for the
 * database of the account that will sign, and no request is made for an account whose database is
 * not open yet, or while no database is open at all: the account asks again at its next sync. That
 * keeps [store] the signer's own database, so an answer is never written to whichever one opens
 * while the request is out.
 */
internal class RequestAccount private constructor(
    private val userManager: UserManager,
    private val signer: AccountCluster,
    val store: AccountStore,
) {
    /**
     * Whether the answer to a request made as this account may still be stored: its account is
     * signed in, or nobody is, and the database it is stored in is the one it started with. A
     * different account signed in, even this one again, answers false.
     */
    fun holds(): Boolean {
        val signedIn = userManager.accountCluster
        if (signedIn != null && signedIn !== signer) return false
        return !store.replaced
    }

    /** One transaction on [store]. False when its database was replaced: nothing is stored then. */
    suspend fun transaction(block: suspend () -> Unit): Boolean = inChatTransaction(store, block)

    companion object {
        /**
         * The account signed in now with its own database open, or null when there is none, when
         * the database open is another's or none is, or when a sign-in lands while this reads.
         */
        fun pin(userManager: UserManager): RequestAccount? {
            val entropy = userManager.entropy ?: return null
            val signer = userManager.accountCluster ?: return null
            // The entropy and the signer are two reads: a sign-in between them leaves one account's
            // entropy beside another's signer.
            if (userManager.entropy != entropy || userManager.accountCluster !== signer) return null
            val store = openAccountStore(entropy)?.takeUnless { it.unbound } ?: return null
            return RequestAccount(userManager, signer, store)
        }
    }
}
