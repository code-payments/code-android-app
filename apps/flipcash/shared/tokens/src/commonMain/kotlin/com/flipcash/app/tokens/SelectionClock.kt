package com.flipcash.app.tokens

/**
 * Tells a reader whether the selected token was written, or was being written, between two
 * instants, without the reader suspending.
 *
 * The selection lives in a store that only answers by suspending, so a caller that reads it and then
 * acts can be resumed with an answer that is already out of date. [stamp] is the part of the check
 * that can run at the instant the caller acts.
 */
internal class SelectionClock {
    private val lock = Any()
    private var revision = 0L
    private var writes = 0

    /**
     * A mark for "no write since". Two equal marks, neither null, mean no write began or was in
     * flight between the two reads. Null while a write is in flight: what the store holds is then
     * about to change, or has changed without its writer having been told.
     */
    fun stamp(): Long? = synchronized(lock) { if (writes > 0) null else revision }

    /** Runs [write] so that [stamp] sees it from before it starts until it has returned. */
    suspend fun <T> writing(write: suspend () -> T): T {
        synchronized(lock) {
            revision++
            writes++
        }
        try {
            return write()
        } finally {
            synchronized(lock) { writes-- }
        }
    }
}
