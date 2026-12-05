package com.flipcash.app.core.backup

/**
 * Per-install push prompt state (spec B3, B4): whether the first-message ask has run, when the
 * notifications card first saw notifications off, and when it was last dismissed. Times are epoch
 * milliseconds. A restored backup must not bring any of it to a new install.
 */
interface PushPromptStore {
    suspend fun firstMessageAskDone(): Boolean
    suspend fun markFirstMessageAskDone()

    suspend fun deniedAt(): Long?
    suspend fun setDeniedAt(time: Long)

    suspend fun dismissedAt(): Long?
    suspend fun setDismissedAt(time: Long)

    /** Clears every value, for the debug "Reset Push Prompts" action. */
    suspend fun reset()
}
