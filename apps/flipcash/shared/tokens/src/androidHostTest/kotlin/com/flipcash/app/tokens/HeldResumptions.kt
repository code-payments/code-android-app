package com.flipcash.app.tokens

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds

/**
 * A dispatcher that holds each resumption of the coroutine it runs until the test runs it, so a
 * test can stop one call at a suspension point, let other calls finish, and then let it go on.
 *
 * Start the call with `async(held, start = CoroutineStart.UNDISPATCHED)`: it runs to its first
 * suspension on the test's thread, and [next] then hands the test the resumption it is waiting on.
 */
internal class HeldResumptions(private val afterwards: CoroutineDispatcher) : CoroutineDispatcher() {

    private val held = Channel<Runnable>(Channel.UNLIMITED)

    @Volatile
    private var released = false

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (released) afterwards.dispatch(context, block) else held.trySend(block)
    }

    /** The next resumption the held call is waiting on, once it has one. */
    suspend fun next(): Runnable = withinRealTime("a resumption of the held call") { held.receive() }

    /** Runs [resumption] and anything held behind it, and holds nothing from then on. */
    fun release(resumption: Runnable) {
        released = true
        resumption.run()
        while (true) (held.tryReceive().getOrNull() ?: break).run()
    }
}

/**
 * [block], failing the test when it has not finished within 20 seconds of real time. A wait on a
 * held call would otherwise hang the run when the call stops somewhere the test did not expect:
 * the test scheduler's clock does not move while the test waits on another thread.
 */
internal suspend fun <T : Any> withinRealTime(what: String, block: suspend () -> T): T =
    withContext(Dispatchers.Default) { withTimeoutOrNull(20.seconds) { block() } }
        ?: error("Waited 20 seconds for $what")
