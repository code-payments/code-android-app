package com.flipcash.app.auth.internal.accounts

import com.getcode.utils.TraceType
import com.getcode.utils.trace
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One account list kept in several stores, each surviving a different loss: Block Store survives
 * uninstall when Backup is on, and the system account survives Clear storage, which deletes Block
 * Store's entry. Reads merge every store that answered, so either one alone is enough to bring the
 * list back.
 *
 * The whole entry is rewritten on every mutation, so concurrent writers would otherwise lose an
 * update. The mutex is the only thing standing between two coroutines and a clobbered list.
 */
internal class BlockStoreAccountStore(
    private val stores: List<BlockStoreBytes>,
    private val clock: () -> Long = System::currentTimeMillis,
) : AccountStore {

    constructor(bytes: BlockStoreBytes, clock: () -> Long = System::currentTimeMillis) :
        this(listOf(bytes), clock)

    private val mutex = Mutex()

    override suspend fun all(): List<AccountRecord> =
        allIncludingDeleted().filter { it.isActive }

    override suspend fun allIncludingDeleted(): List<AccountRecord> = mutex.withLock {
        merge(readAll().values)
    }

    override suspend fun upsert(entropy: String) = mutate { records ->
        val now = clock()
        val existing = records.firstOrNull { it.entropy == entropy }
        if (existing == null) {
            records + AccountRecord(entropy = entropy, creationDate = now, lastSeen = now)
        } else {
            records.map { record ->
                if (record.entropy == entropy) {
                    // Never earlier than the last sign-in, and later than the removal it undoes,
                    // even with the clock set back, so a store that still holds an older removal
                    // cannot outweigh this sign-in in a merge.
                    val lastSeen = maxOf(now, record.lastSeen, record.deletionDate?.plus(1) ?: now)
                    record.copy(lastSeen = lastSeen, deletionDate = null)
                } else {
                    record
                }
            }
        }
    }

    override suspend fun setDeleted(entropy: String, deleted: Boolean) = mutate { records ->
        records.map { record ->
            if (record.entropy == entropy) {
                // No earlier than the last sign-in, even with the clock set back, so a store that
                // still holds the sign-in cannot outweigh this removal in a merge.
                record.copy(deletionDate = if (deleted) maxOf(clock(), record.lastSeen) else null)
            } else {
                record
            }
        }
    }

    /** Every store, or a store left behind would bring the list back on the next merge. */
    override suspend fun clear() {
        mutex.withLock { stores.forEach { it.delete() } }
    }

    /**
     * A failed read and an empty store are indistinguishable once decoded, so a store that could
     * not be read is not written. Writing it anyway would replace whatever it really holds with a
     * list built without it. When no store could be read, the mutation is skipped.
     *
     * Every store that was read gets the merged result, which is also how a store emptied by a
     * wipe or a reinstall gets the list back.
     */
    private suspend fun mutate(block: (List<AccountRecord>) -> List<AccountRecord>) {
        mutex.withLock {
            val readable = readAll()
            if (readable.isEmpty()) return@withLock
            val encoded = AccountRecordCodec.encode(block(merge(readable.values)))
            readable.keys.forEach { store ->
                if (!store.write(encoded)) {
                    // The store's boundary traces the cause; this says what it cost. That store's
                    // list is unchanged, so the account keeps whatever place it already had there.
                    trace(
                        tag = TAG,
                        message = "Account list write did not land",
                        type = TraceType.Error,
                    )
                }
            }
        }
    }

    /** The decoded list of each store that could be read. */
    private suspend fun readAll(): Map<BlockStoreBytes, List<AccountRecord>> =
        stores.mapNotNull { store -> store.read()?.let { store to AccountRecordCodec.decode(it) } }
            .toMap()

    private companion object {
        const val TAG = "BlockStore"

        /**
         * One record per entropy, newest created first, matching how the selection screen lists
         * them.
         *
         * A store can lag the other when one of its writes failed, so each field takes the value
         * that reflects the most history: the earliest creation, the latest sighting, the latest
         * deletion.
         *
         * When the stores disagree on whether the account is removed, the removal stands only if
         * it is no earlier than the latest sighting, because signing in to an account undeletes it
         * and bumps `lastSeen` in the same write. When they agree, the timestamps are not compared,
         * so a device clock set backwards cannot bring a removed account back.
         */
        fun merge(lists: Collection<List<AccountRecord>>): List<AccountRecord> =
            lists.flatten()
                .groupBy { it.entropy }
                .map { (entropy, records) ->
                    val lastSeen = records.maxOf { it.lastSeen }
                    val deletions = records.map { it.deletionDate }
                    val latestDeletion = deletions.filterNotNull().maxOrNull()
                    val deletionDate = when {
                        latestDeletion == null -> null
                        null !in deletions -> latestDeletion
                        else -> latestDeletion.takeIf { it >= lastSeen }
                    }
                    AccountRecord(
                        entropy = entropy,
                        creationDate = records.minOf { it.creationDate },
                        lastSeen = lastSeen,
                        deletionDate = deletionDate,
                    )
                }
                .sortedByDescending { it.creationDate }
    }
}
