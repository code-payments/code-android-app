package com.flipcash.shared.chat

import app.cash.turbine.test
import com.flipcash.shared.chat.testing.TestDispatchers
import com.flipcash.app.persistence.sources.UserProfileDataSource
import com.flipcash.services.controllers.ProfileController
import com.flipcash.services.models.ProfileBatch
import com.flipcash.services.models.UserProfile
import com.flipcash.shared.chat.internal.SenderResolver
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The transcript asks for senders one bubble at a time, and asks again on every emission that sees
 * a bubble from them — a page load, a pending mutation, any write to `user_profiles`. These tests
 * hold the resolver to one `GetProfiles` batch for the senders asked for together, and to asking
 * for each sender once rather than once per emission.
 *
 * The dedupe marks a user id as in-flight *before* queueing it, so the second request is dropped on
 * the calling thread. That makes the behaviour deterministic under `StandardTestDispatcher` rather
 * than dependent on when the coroutine happens to be scheduled.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SenderResolverTest {

    private val scheduler = TestCoroutineScheduler()
    private val dispatchers = TestDispatchers(scheduler)

    private val userId = ByteArray(16) { 3 }.toList()
    private val userIdHex = "03".repeat(16)
    private val profile = UserProfile.Empty.copy(displayName = "Ada", userId = userId)

    private val profileController = mockk<ProfileController>()

    private fun id(n: Int) = ByteArray(16) { n.toByte() }.toList()

    private fun found(vararg ids: List<Byte>) = ProfileBatch(
        found = ids.associateWith { profile.copy(displayName = "User ${it.first()}", userId = it) },
        missing = emptyList(),
        failed = emptyList(),
    )

    /** Past the queue's gathering window, well short of the retry backoff. */
    private fun TestScope.flush() {
        advanceTimeBy(1.seconds)
        runCurrent()
    }
    private val userProfileDataSource = mockk<UserProfileDataSource>(relaxed = true) {
        every { observeProfiles() } returns MutableStateFlow(emptyMap())
    }

    private fun subject() = SenderResolver(
        profileController = profileController,
        userProfileDataSource = userProfileDataSource,
        dispatchers = dispatchers,
    )

    @Test
    fun `cachedProfiles holds the persisted names as soon as the table is read`() =
        runTest(dispatchers.dispatcher) {
            every { userProfileDataSource.observeProfiles() } returns
                MutableStateFlow(mapOf(userIdHex to profile))
            val resolver = subject()
            assertEquals(null, resolver.cachedProfiles)

            runCurrent()

            assertEquals("Ada", resolver.cachedProfiles?.get(userIdHex)?.displayName)
        }

    @Test
    fun `a miss triggers one batch and is written to user_profiles`() = runTest(dispatchers.dispatcher) {
        coEvery { profileController.getProfilesForUsers(listOf(userId)) } returns found(userId)
        val resolver = subject()

        resolver.request(userId)
        advanceUntilIdle()

        coVerify(exactly = 1) { profileController.getProfilesForUsers(listOf(userId)) }
        coVerify(exactly = 1) { userProfileDataSource.storeAll(found(userId).found) }
        resolver.clear()
    }

    @Test
    fun `concurrent requests for the same sender are deduped`() = runTest(dispatchers.dispatcher) {
        coEvery { profileController.getProfilesForUsers(any()) } returns found(userId)
        val resolver = subject()

        resolver.request(userId)
        resolver.request(userId)
        resolver.request(userId)
        advanceUntilIdle()

        coVerify(exactly = 1) { profileController.getProfilesForUsers(listOf(userId)) }
        resolver.clear()
    }

    @Test
    fun `senders asked for one at a time in the same frame go out as one batch`() =
        runTest(dispatchers.dispatcher) {
            val senders = (0 until 20).map(::id)
            coEvery { profileController.getProfilesForUsers(any()) } returns found(*senders.toTypedArray())
            val resolver = subject()

            senders.forEach(resolver::request)
            advanceUntilIdle()

            coVerify(exactly = 1) { profileController.getProfilesForUsers(senders) }
            coVerify(exactly = 0) { profileController.getProfileForUser(any()) }
            resolver.clear()
        }

    @Test
    fun `one batch stores the found, drops the missing for good and backs off the failed`() =
        runTest(dispatchers.dispatcher) {
            val (kept, gone, failed) = Triple(id(1), id(2), id(3))
            coEvery { profileController.getProfilesForUsers(listOf(kept, gone, failed)) } returns
                found(kept).copy(missing = listOf(gone), failed = listOf(failed))
            coEvery { profileController.getProfilesForUsers(listOf(failed)) } returns found(failed)
            val resolver = subject()

            listOf(kept, gone, failed).forEach(resolver::request)
            flush()
            coVerify(exactly = 1) { userProfileDataSource.storeAll(found(kept).found) }

            advanceTimeBy(31.seconds)
            runCurrent()
            listOf(kept, gone, failed).forEach(resolver::request)
            flush()

            // Only the failed sender is asked for again: the found one is cached and the missing one
            // is an answer.
            coVerify(exactly = 1) { profileController.getProfilesForUsers(listOf(failed)) }
            coVerify(exactly = 2) { profileController.getProfilesForUsers(any()) }
            resolver.clear()
        }

    @Test
    fun `a sender is asked for again after clear`() = runTest(dispatchers.dispatcher) {
        coEvery { profileController.getProfilesForUsers(any()) } returns found(userId)
        val resolver = subject()

        resolver.request(userId)
        advanceUntilIdle()
        resolver.clear()
        resolver.request(userId)
        advanceUntilIdle()

        coVerify(exactly = 2) { profileController.getProfilesForUsers(listOf(userId)) }
        resolver.clear()
    }

    @Test
    fun `clear drops senders still waiting for their batch`() = runTest(dispatchers.dispatcher) {
        coEvery { profileController.getProfilesForUsers(any()) } returns found(id(2))
        val resolver = subject()

        resolver.request(id(1))
        resolver.clear()
        resolver.request(id(2))
        advanceUntilIdle()

        coVerify(exactly = 1) { profileController.getProfilesForUsers(any()) }
        coVerify(exactly = 1) { profileController.getProfilesForUsers(listOf(id(2))) }
        resolver.clear()
    }

    // region Failures

    @Test
    fun `a failed batch is held for the backoff window, then retried as a batch`() =
        runTest(dispatchers.dispatcher) {
            coEvery { profileController.getProfilesForUsers(any()) } answers {
                ProfileBatch(found = emptyMap(), missing = emptyList(), failed = firstArg<List<List<Byte>>>())
            }
            val resolver = subject()

            resolver.request(userId)
            flush()

            // A re-emission inside the window is not evidence the network came back, so it does
            // not buy another attempt.
            resolver.request(userId)
            flush()
            coVerify(exactly = 1) { profileController.getProfilesForUsers(listOf(userId)) }

            advanceTimeBy(31.seconds)
            runCurrent()
            resolver.request(userId)
            flush()

            coVerify(exactly = 2) { profileController.getProfilesForUsers(listOf(userId)) }
            // The failed batch is not retried as single calls.
            coVerify(exactly = 0) { profileController.getProfileForUser(any()) }
            coVerify(exactly = 0) { userProfileDataSource.storeAll(match { it.isNotEmpty() }) }
            resolver.clear()
        }

    @Test
    fun `a sender the server has no profile for is never asked about again`() =
        runTest(dispatchers.dispatcher) {
            coEvery { profileController.getProfilesForUsers(listOf(userId)) } returns
                ProfileBatch(found = emptyMap(), missing = listOf(userId), failed = emptyList())
            val resolver = subject()

            resolver.request(userId)
            advanceUntilIdle()

            // An OK response that leaves the sender out is an answer, not a failure to get one:
            // waiting out a backoff and asking again would get the same answer for as long as the
            // transcript keeps showing the bubble.
            advanceTimeBy(5.minutes)
            resolver.request(userId)
            advanceUntilIdle()

            coVerify(exactly = 1) { profileController.getProfilesForUsers(listOf(userId)) }
            resolver.clear()
        }

    // endregion

    @Test
    fun `resolved profiles are observed off the shared user_profiles table`() =
        runTest(dispatchers.dispatcher) {
            val table = MutableStateFlow<Map<String, UserProfile>>(emptyMap())
            every { userProfileDataSource.observeProfiles() } returns table
            val resolver = subject()

            resolver.profiles.test {
                assertEquals(emptyMap(), awaitItem())

                table.value = mapOf(userIdHex to profile)
                assertEquals("Ada", awaitItem()[userIdHex]?.displayName)

                cancelAndIgnoreRemainingEvents()
            }
            resolver.clear()
        }
}
