package com.flipcash.app.persistence.sources

import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.inTransaction

/**
 * Runs [block] in one transaction on the per-user database, or plainly before that database opens.
 * The data sources' own writes join it, so a caller outside persistence can make a read and the
 * writes that depend on it atomic, as ChatFeedWriter does inline.
 */
suspend fun <R> inChatTransaction(block: suspend () -> R): R {
    val database = FlipcashDatabase.getInstance() ?: return block()
    return database.inTransaction(block)
}

/**
 * The per-user database that was open when [current] was called. A caller that checks the account
 * and then suspends passes this to its writes, so they land in that account's database even if a
 * switch opens another one in between. A write into it after the switch fails, because the switch
 * closed it.
 */
data class OpenDatabase internal constructor(internal val database: FlipcashDatabase) {

    /** Runs [block] in one transaction on this database; the data sources' writes to it join. */
    suspend fun <R> transaction(block: suspend () -> R): R = database.inTransaction(block)

    companion object {
        fun current(): OpenDatabase? = FlipcashDatabase.getInstance()?.let(::OpenDatabase)
    }
}
