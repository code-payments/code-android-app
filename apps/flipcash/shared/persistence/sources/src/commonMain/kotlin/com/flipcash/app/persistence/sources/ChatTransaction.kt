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
