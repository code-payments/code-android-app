package com.flipcash.shared.chat.alerts

import com.flipcash.app.persistence.sources.UserProfileDataSource
import com.flipcash.services.controllers.ProfileController
import com.flipcash.services.models.ProfileBatch
import com.flipcash.services.models.UserProfile
import com.flipcash.shared.chat.testing.TestDispatchers
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class StoredReactionActorProfilesTest {

    private val dispatchers = TestDispatchers(TestCoroutineScheduler())

    private val profileController = mockk<ProfileController>()

    private val userProfiles = mockk<UserProfileDataSource>(relaxed = true) {
        coEvery { getCachedProfile(any()) } returns null
    }

    private fun id(n: Int) = ByteArray(16) { n.toByte() }.toList()

    private fun profile(id: List<Byte>) =
        UserProfile.Empty.copy(displayName = "User ${id.first()}", userId = id)

    private fun subject() = StoredReactionActorProfiles(userProfiles, profileController, dispatchers)

    @Test
    fun `reactions by five people the app has not met cost one GetProfiles call`() =
        runTest(dispatchers.dispatcher) {
            val actors = (1..5).map(::id)
            coEvery { profileController.getProfilesForUsers(any()) } returns ProfileBatch(
                found = actors.associateWith(::profile),
                missing = emptyList(),
                failed = emptyList(),
            )
            val profiles = subject()

            val resolved = actors.map { async { profiles.resolve(it) } }.awaitAll()

            assertEquals(actors.map(::profile), resolved)
            coVerify(exactly = 1) { profileController.getProfilesForUsers(actors) }
            coVerify(exactly = 0) { profileController.getProfileForUser(any()) }
            actors.forEach { coVerify(exactly = 1) { userProfiles.store(it, profile(it)) } }
        }

    @Test
    fun `two reactions by the same person at once ask for them once`() =
        runTest(dispatchers.dispatcher) {
            val actor = id(1)
            coEvery { profileController.getProfilesForUsers(any()) } returns ProfileBatch(
                found = mapOf(actor to profile(actor)),
                missing = emptyList(),
                failed = emptyList(),
            )
            val profiles = subject()

            val resolved = List(2) { async { profiles.resolve(actor) } }.awaitAll()

            assertEquals(listOf(profile(actor), profile(actor)), resolved)
            coVerify(exactly = 1) { profileController.getProfilesForUsers(listOf(actor)) }
        }

    @Test
    fun `a person the batch leaves out or fails on stays unresolved, with no single-profile fallback`() =
        runTest(dispatchers.dispatcher) {
            val kept = id(1)
            val gone = id(2)
            val failed = id(3)
            coEvery { profileController.getProfilesForUsers(any()) } returns ProfileBatch(
                found = mapOf(kept to profile(kept)),
                missing = listOf(gone),
                failed = listOf(failed),
            )
            val profiles = subject()

            val resolved = listOf(kept, gone, failed).map { async { profiles.resolve(it) } }.awaitAll()

            assertEquals(listOf(profile(kept), null, null), resolved)
            coVerify(exactly = 1) { profileController.getProfilesForUsers(any()) }
            coVerify(exactly = 0) { profileController.getProfileForUser(any()) }
            coVerify(exactly = 0) { userProfiles.store(gone, any()) }
            coVerify(exactly = 0) { userProfiles.store(failed, any()) }
        }

    @Test
    fun `a person the app already has is answered from the cache`() =
        runTest(dispatchers.dispatcher) {
            val actor = id(1)
            coEvery { userProfiles.getCachedProfile(actor) } returns profile(actor)

            assertEquals(profile(actor), subject().resolve(actor))
            coVerify(exactly = 0) { profileController.getProfilesForUsers(any()) }
        }
}
