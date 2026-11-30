package com.flipcash.shared.chat.internal

import com.flipcash.app.persistence.sources.UserProfileDataSource
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.controllers.ProfileController
import com.flipcash.services.controllers.ProfileFetchQueue
import com.flipcash.services.models.UserProfile
import com.getcode.opencode.model.core.ID
import com.getcode.utils.TraceType
import com.getcode.utils.hexEncodedString
import com.getcode.utils.trace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Resolves the profiles of message senders the roster does not cover.
 *
 * `ChatMetadata.members` is a subset for a large group, so a transcript bubble can carry a
 * `senderId` no local table has a name or picture for. This fetches that profile once and writes
 * it to `user_profiles` — the table every other avatar in the app already reads — rather than to
 * `chat_members`, because the fact is about the user, not about their membership of this chat.
 * `ChatMemberWithProfile.profile` is already nullable, so nothing needs a migration.
 *
 * [request] never blocks and never returns the answer. A bubble whose fetch is outstanding renders
 * a neutral avatar with no name line; when the write lands, [profiles] re-emits and the bubble
 * fills in. That is why there is no suspend `resolve(userId)` here: the transcript is a Paging
 * stream, and a per-item suspend call would stall page composition on the network.
 *
 * Callers ask one sender at a time, from a paging transform or a `combine` that never sees the
 * whole page, so [queue] gathers the ids asked for within a short window and sends them as one
 * `GetProfiles` call (see [ProfileFetchQueue]). `GetProfiles` returns only the name, username and
 * avatar of each sender, which is all `user_profiles` keeps for them; a screen that shows a bio or DM
 * fee fetches that profile on its own.
 *
 * The caller re-asks on every emission of the transcript's `combine`, which is once per page load,
 * per pending mutation, and per write to `user_profiles`. Three things keep that from turning into
 * a fetch per emission:
 *
 * - **A resolved sender stays marked.** Their profile is in `user_profiles`, so the transcript
 *   reads it from [profiles]. The transcript also asks again for a cached profile with no name,
 *   since that row may have come from a roster page rather than `GetProfile`; the mark is what
 *   stops an account that really has no name from being fetched on every emission.
 * - **An unresolvable sender stays marked.** See [unresolvable].
 * - **A sender whose batch failed is held for [RETRY_BACKOFF].** See [inFlight]. A failed batch is
 *   not retried as single `GetProfile` calls.
 *
 * Owns its own scope because [com.flipcash.shared.chat.internal.delegates.MessagingDelegate] — its
 * only caller — has no `initialize(scope)` and giving it one would churn `RealChatCoordinator` and
 * every construction of it in tests.
 */
@Singleton
class SenderResolver @Inject constructor(
    private val profileController: ProfileController,
    private val userProfileDataSource: UserProfileDataSource,
    private val dispatchers: DispatcherProvider,
) {
    private val scope = CoroutineScope(dispatchers.IO + SupervisorJob())

    /** Guards [inFlight] and [unresolvable], which are read and written together in [request]. */
    private val lock = Any()

    /**
     * User-id hexes queued, in a batch on the network, resolved, or cooling down after a failed
     * batch. Marked *before* they are queued, so two requests arriving in the same frame collapse on
     * the calling thread.
     *
     * A failed batch — being offline is the common cause — keeps its ids marked for [RETRY_BACKOFF]
     * rather than releasing them immediately. Releasing them immediately makes the retry cadence
     * "however often the transcript happens to re-emit", which is neither a policy nor bounded: a
     * scroll while offline is a burst of retries that cannot succeed.
     */
    private val inFlight = mutableSetOf<String>()

    /**
     * User-id hexes the server has no profile for, which are never asked for again.
     *
     * An OK `GetProfiles` response that leaves a sender out is an answer, not a failure to get one
     * — the account is gone, or was never visible to this viewer. Treating it as transient is what
     * made a single deleted sender in a group cost a fetch on every re-emission for the life of the
     * process.
     */
    private val unresolvable = mutableSetOf<String>()

    /**
     * Gathers requested senders into `GetProfiles` batches. Runs one batch at a time, so a group
     * whose loaded pages name 250 unknown senders makes three calls in a row rather than 250 at
     * once.
     */
    private val queue = ProfileFetchQueue(scope, fetch = ::resolve)

    /** Every profile this device holds, keyed by user-id hex. The transcript indexes into it. */
    val profiles: Flow<Map<String, UserProfile>> = userProfileDataSource.observeProfiles()

    @Volatile
    private var snapshot: Map<String, UserProfile>? = null

    /**
     * The last `user_profiles` read, or null before the first one lands. Lets a caller that must
     * draw synchronously (the chat list's first frame) name a group's last sender from names
     * persisted by an earlier session, instead of drawing it unattributed until [profiles] emits.
     * Kept in its own scope so [clear] does not stop it; [profiles] follows the open database.
     */
    val cachedProfiles: Map<String, UserProfile>? get() = snapshot

    init {
        CoroutineScope(dispatchers.IO + SupervisorJob()).launch {
            profiles.collect { snapshot = it }
        }
    }

    /**
     * Asks for [userId]'s profile if nothing has asked already. Returns immediately.
     */
    fun request(userId: ID) {
        val hex = userId.hexEncodedString()
        synchronized(lock) {
            if (hex in unresolvable) return
            if (!inFlight.add(hex)) return
        }
        queue.enqueue(userId)
    }

    /**
     * Drops what this process has asked for, so a re-login re-resolves against the new account.
     *
     * Outstanding work is cancelled rather than left to finish. A batch in flight was authorized by
     * the account that just went away, and a backoff still sleeping would wake to release an id the
     * next account may already be fetching. The queue is cleared after the cancel, so a request
     * arriving in between is dropped from both the queue and [inFlight] and can be asked again.
     */
    fun clear() {
        scope.coroutineContext.cancelChildren()
        queue.clear()
        synchronized(lock) {
            inFlight.clear()
            unresolvable.clear()
        }
    }

    private suspend fun resolve(userIds: List<ID>) {
        val batch = profileController.getProfilesForUsers(userIds)

        // Kept marked on success: the profile is in `user_profiles` now, so the transcript reads it
        // from [profiles] and never asks again.
        userProfileDataSource.storeAll(batch.found)

        if (batch.missing.isNotEmpty()) {
            synchronized(lock) { batch.missing.forEach { unresolvable.add(it.hexEncodedString()) } }
            trace(
                tag = TAG,
                message = "no profile exists for ${batch.missing.size} senders; will not ask again",
                type = TraceType.Silent,
            )
        }

        if (batch.failed.isNotEmpty()) {
            trace(
                tag = TAG,
                message = "failed to resolve ${batch.failed.size} senders",
                type = TraceType.Error,
            )
            // Held, not released: the next emission of the transcript is not a signal that the
            // network came back, and asking again on it would just fail again. Launched apart from
            // the queue so the backoff does not hold up the senders queued behind this batch.
            scope.launch {
                delay(RETRY_BACKOFF)
                synchronized(lock) { batch.failed.forEach { inFlight.remove(it.hexEncodedString()) } }
            }
        }
    }

    private companion object {
        const val TAG = "SenderResolver"

        /** How long a sender whose fetch failed is left alone before anything asks again. */
        val RETRY_BACKOFF: Duration = 30.seconds
    }
}
