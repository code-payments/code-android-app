package com.flipcash.app.persistence.sources

import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.inTransaction
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * One account's database, held by work that started for that account and has to finish against
 * the same rows whoever is signed in by then.
 *
 * The data sources read the open database on every call, so a write that follows a suspension
 * lands in whichever account's database is open at that moment. A caller that passes its store
 * instead writes to the database it started with. Signing out leaves that database open, so the
 * write still lands; another account signing in closes it, and the write is then dropped.
 *
 * Handed out by [ChatMessageDataSource.storeOf], which names the [owner], and by
 * [openAccountStore], which holds the open one when it is the signed-in account's.
 */
class AccountStore internal constructor(
    private val db: FlipcashDatabase?,
    internal val owner: ID? = null,
) {

    /**
     * Whether this store's database is no longer the open one: another account signed in, or the
     * same account signed in again and opened it afresh. Nothing written through this store lands
     * from then on.
     *
     * True from the moment the database is closed, which is before the next one is open: see
     * [FlipcashDatabase.retired].
     */
    val replaced: Boolean
        get() = db != null && db.gone

    /** Whether the database open was another account's, so this store has none to write to. */
    val unbound: Boolean
        get() = db == null

    private val FlipcashDatabase.gone: Boolean
        get() = retired || FlipcashDatabase.getInstance() !== this

    /**
     * Runs [block] against this store's database; null when it never had one. A failure after
     * this database was closed is the closed database refusing the call, and answers null too.
     *
     * Room refuses a call on a closed database with a [CancellationException], which is also what
     * a caller cancelled mid-call sees. The two are told apart by the caller's own job: cancelled,
     * the exception is its own and goes on; still active, it came from the database.
     */
    internal suspend fun <T> use(block: suspend (FlipcashDatabase) -> T): T? {
        val db = db ?: return null
        // Signing in as another account closes this one's database and opens its own.
        if (db.gone) return null
        return try {
            block(db)
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (!db.gone) throw cancelled
            null
        } catch (e: Exception) {
            if (!db.gone) throw e
            null
        }
    }
}

/** [block] against this store, or against the database open now when there is no store. */
internal suspend fun <T> AccountStore?.orOpen(block: suspend (FlipcashDatabase) -> T): T? =
    if (this != null) use(block) else FlipcashDatabase.getInstance()?.let { block(it) }

/**
 * The store for a request made as the account with [entropy], taken before the request leaves
 * and passed to each read and write that follows it.
 *
 * Null when no database is open, and [AccountStore.unbound] when the one open is another
 * account's. Either way the request must not be made: a store-less call would write to whichever
 * database opens before the answer arrives.
 *
 * Sign-in opens the database after it sets the account up, so the open one can still be the
 * previous account's while requests already sign as the next.
 */
fun openAccountStore(entropy: String?): AccountStore? {
    val db = FlipcashDatabase.getInstance() ?: return null
    val mine = entropy != null && db.fileName == FlipcashDatabase.fileNameFor(entropy)
    return AccountStore(db.takeIf { mine })
}

/**
 * [inChatTransaction] on [store]'s database, so the reads and writes made through [store] inside
 * [block] share one transaction there.
 *
 * @return whether [block] ran to its commit. False when another database had replaced the store's,
 *   before the transaction or during it; nothing of [block] is stored then.
 */
suspend fun inChatTransaction(store: AccountStore?, block: suspend () -> Unit): Boolean {
    if (store == null) {
        inChatTransaction(block)
        return true
    }
    return store.use { it.inTransaction(block) } != null
}
