package com.flipcash.app.tokens

/** Detect selection changes while a caller suspends reading the store. */
internal class SelectionClock {
    private val lock = Any()
    private var revision = 0L
    private var writes = 0

    // A pending write may have landed before its caller resumes.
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
