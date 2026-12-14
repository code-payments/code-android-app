package com.flipcash.app.messenger.internal.invites.mention

import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.CoroutineContext

/** Runs inline and counts, so a test can tell that work was handed to it. */
internal class RecordingDispatcher : CoroutineDispatcher() {
    var dispatched = 0
        private set

    /** Whether the caller is inside work this dispatcher is running. */
    var isRunning = false
        private set

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        dispatched++
        val outer = isRunning
        isRunning = true
        try {
            block.run()
        } finally {
            isRunning = outer
        }
    }
}
