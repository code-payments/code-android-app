package com.flipcash.shared.chat.testing

import com.flipcash.libs.coroutines.DispatcherProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler

/** `:libs:test-utils` is Android-only, so the common tests carry their own copy of this. */
class TestDispatchers(
    scheduler: TestCoroutineScheduler
) : DispatcherProvider {
    val dispatcher = StandardTestDispatcher(scheduler)

    override val IO: CoroutineDispatcher = dispatcher
    override val Main: CoroutineDispatcher = dispatcher
    override val Default: CoroutineDispatcher = dispatcher
}

/**
 * Runs everything where it's called, for tests that block on real time with `runBlocking`, where a
 * test dispatcher's queue would never be run.
 */
object InlineDispatchers : DispatcherProvider {
    override val IO: CoroutineDispatcher = Dispatchers.Unconfined
    override val Main: CoroutineDispatcher = Dispatchers.Unconfined
    override val Default: CoroutineDispatcher = Dispatchers.Unconfined
}
