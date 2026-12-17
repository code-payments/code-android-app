package com.flipcash.app.myaccount.internal.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Feeds the Privacy page's Blocked People count. [restart] drops the count shown, cancels any count
 * in flight and collects [counts] again; the Privacy page calls it each time it resumes, so a
 * change made elsewhere is picked up. [counts] emits null while counting or after a failure and the
 * complete total otherwise (D44). The Account and Advanced pages never call it, so they never page
 * the blocklist.
 */
internal class BlockedPeopleCount(
    private val scope: CoroutineScope,
    private val counts: () -> Flow<Int?>,
    private val onCount: (Int?) -> Unit,
) {
    private var job: Job? = null

    fun restart() {
        job?.cancel()
        onCount(null)
        job = scope.launch { counts().collect { onCount(it) } }
    }
}
