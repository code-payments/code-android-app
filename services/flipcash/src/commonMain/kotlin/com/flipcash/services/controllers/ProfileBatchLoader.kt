package com.flipcash.services.controllers

import com.flipcash.services.models.ProfileBatch
import com.flipcash.services.models.UserProfile
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlin.time.Duration

/**
 * Answers one user's profile at a time for callers that need it back, sending the ids asked for
 * together through a [ProfileFetchQueue], so five link cards by five unknown authors cost one
 * [ProfileController.getProfilesForUsers] call instead of five `GetProfile` calls.
 *
 * An id already waiting or in flight is not asked for again: its caller waits for the same answer.
 * [load] answers null when the server leaves the user out or the call fails; there is no fallback
 * to `GetProfile`. The profile is the partial one GetProfiles returns (name, username, photo), so
 * a caller must not write it over a profile's bio, socials, cover or DM fee.
 *
 * Nothing is remembered once answered: checking a cache first is the caller's job.
 */
class ProfileBatchLoader(
    private val profiles: ProfileController,
    scope: CoroutineScope,
    window: Duration = ProfileFetchQueue.DEFAULT_WINDOW,
) {
    /** Guards [waiting]. */
    private val lock = Any()

    /** The answer each asked-for id is waiting on, from its first [load] until its batch returns. */
    private val waiting = HashMap<ID, CompletableDeferred<UserProfile?>>()

    private val queue = ProfileFetchQueue(scope, window, ::fetch)

    suspend fun load(userId: ID): UserProfile? {
        var isNew = false
        val answer = synchronized(lock) {
            waiting.getOrPut(userId) {
                isNew = true
                CompletableDeferred()
            }
        }
        if (isNew) queue.enqueue(userId)
        return answer.await()
    }

    private suspend fun fetch(userIds: List<ID>) {
        var batch: ProfileBatch? = null
        try {
            batch = profiles.getProfilesForUsers(userIds)
        } finally {
            // Also on a throw or cancellation, so no caller waits on a batch that will not answer.
            val found = batch?.found.orEmpty()
            synchronized(lock) {
                userIds.forEach { waiting.remove(it)?.complete(found[it]) }
            }
        }
    }
}
