package com.flipcash.services.controllers

import com.getcode.opencode.model.core.ID
import com.getcode.utils.TraceType
import com.getcode.utils.trace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Gathers user ids that callers ask for one at a time and hands them to [fetch] together, so a
 * screen that finds 20 unknown users while mapping its rows makes one
 * [ProfileController.getProfilesForUsers] call instead of 20 `GetProfile` calls.
 *
 * The callers ask from a paging transform or a `combine`, one row at a time, and never see the
 * whole page. So the first id [enqueue]d while the queue is idle starts a [window] timer, and every
 * id asked for before it ends goes out in the same batch. Ids asked for while [fetch] runs wait for
 * it and go out in the next batch, so one queue never has two fetches on the network.
 *
 * The queue de-duplicates only the ids still waiting. Remembering what was fetched, what failed and
 * when to ask again is the caller's policy, applied before [enqueue] and inside [fetch].
 */
class ProfileFetchQueue(
    private val scope: CoroutineScope,
    private val window: Duration = DEFAULT_WINDOW,
    private val fetch: suspend (List<ID>) -> Unit,
) {
    /** Guards [pending] and [activeDrain]. */
    private val lock = Any()

    /** Ids waiting for the next batch, in the order first asked for. */
    private val pending = LinkedHashSet<ID>()

    /**
     * The running drain's token, or null when none runs. A drain releases only its own token when
     * it ends, so one cancelled before it started (a caller clearing its scope) cannot leave the
     * queue thinking a drain is still coming.
     */
    private var activeDrain: Any? = null

    fun enqueue(userId: ID) = enqueue(listOf(userId))

    fun enqueue(userIds: Collection<ID>) {
        if (userIds.isEmpty()) return
        synchronized(lock) {
            pending.addAll(userIds)
            if (activeDrain != null) return
            val token = Any()
            activeDrain = token
            scope.launch { drain(token) }.invokeOnCompletion {
                synchronized(lock) { if (activeDrain === token) activeDrain = null }
            }
        }
    }

    /**
     * Drops the ids not yet handed to [fetch], and stops a drain still waiting from sending any.
     * The next [enqueue] starts a fresh one.
     */
    fun clear() {
        synchronized(lock) {
            pending.clear()
            activeDrain = null
        }
    }

    private suspend fun drain(token: Any) {
        while (true) {
            delay(window)
            val batch = synchronized(lock) {
                if (activeDrain !== token) return
                pending.toList().also {
                    pending.clear()
                    if (it.isEmpty()) activeDrain = null
                }
            }
            if (batch.isEmpty()) return
            try {
                fetch(batch)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A throwing fetch must not end the drain: the ids queued behind it would wait for
                // a drain that never comes.
                trace(
                    tag = TAG,
                    message = "profile batch of ${batch.size} threw",
                    error = e,
                    type = TraceType.Error,
                )
            }
        }
    }

    companion object {
        /**
         * Long enough for a paging transform to map a page of rows, short next to the network
         * call it saves.
         */
        val DEFAULT_WINDOW: Duration = 50.milliseconds

        private const val TAG = "ProfileFetchQueue"
    }
}
