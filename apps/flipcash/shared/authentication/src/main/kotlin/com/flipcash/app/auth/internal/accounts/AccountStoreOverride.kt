package com.flipcash.app.auth.internal.accounts

import java.util.Optional

/**
 * An optional hook that lets a build swap the account list's backing stores.
 *
 * Nothing binds it in a release build, so the list always lives in Block Store and the system
 * account there.
 */
fun interface AccountStoreOverride {
    /** The store to use, or null when the app should build its usual one. */
    fun store(): AccountStore?
}

/** An account list that lives in this process only: nothing outlives it, nothing outside it is read. */
fun processMemoryAccountStore(): AccountStore = BlockStoreAccountStore(ProcessMemoryBytes())

/** Empty until written, never `null`: a `null` read would make the store skip every write. */
private class ProcessMemoryBytes : BlockStoreBytes {
    @Volatile
    private var stored = ByteArray(0)

    override suspend fun read(): ByteArray = stored

    override suspend fun write(bytes: ByteArray): Boolean {
        stored = bytes
        return true
    }

    override suspend fun delete() {
        stored = ByteArray(0)
    }
}

/**
 * The store the app uses. The backing stores come in as suppliers, so an override's store is
 * answered without constructing either of them, which would reach Play services or the account
 * manager.
 */
internal fun buildAccountStore(
    override: Optional<AccountStoreOverride>,
    blockStore: () -> BlockStoreBytes,
    systemAccountCopy: () -> BlockStoreBytes?,
): AccountStore =
    override.orElse(null)?.store()
        ?: BlockStoreAccountStore(listOfNotNull(blockStore(), systemAccountCopy()))
