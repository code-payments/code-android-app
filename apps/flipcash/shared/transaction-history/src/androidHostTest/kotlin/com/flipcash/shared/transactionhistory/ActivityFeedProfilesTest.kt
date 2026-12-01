package com.flipcash.shared.transactionhistory

import com.flipcash.app.persistence.sources.UserProfileDataSource
import com.flipcash.services.controllers.ProfileController
import com.flipcash.services.models.ProfileBatch
import com.flipcash.services.models.UserProfile
import com.flipcash.services.user.UserManager
import com.getcode.opencode.model.core.ID
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertNull

/**
 * The feed resolves a page's counterparties in one `GetProfiles` batch instead of one call each.
 */
class ActivityFeedProfilesTest {

    private val cached = id(1)
    private val alice = id(2)
    private val bob = id(3)

    private val userProfiles = mockk<UserProfileDataSource>(relaxed = true) {
        coEvery { getCachedProfile(any()) } returns null
        coEvery { getCachedProfile(cached) } returns profile("Cached")
    }
    private val profileController = mockk<ProfileController>()

    private val coordinator = ActivityFeedCoordinator(
        activityFeedController = mockk(relaxed = true),
        dataSource = mockk(relaxed = true),
        mapper = mockk(relaxed = true),
        userManager = mockk { every { state } returns MutableStateFlow(UserManager.State()) },
        tokenProvider = mockk(relaxed = true),
        transactionItemMapper = mockk(relaxed = true),
        transactionDetailsMapper = mockk(relaxed = true),
        userProfiles = userProfiles,
        profileController = profileController,
        chats = mockk(relaxed = true),
    )

    @Test
    fun `a page's uncached counterparties go out in one batch, each id once`() = runTest {
        val batch = ProfileBatch(
            found = mapOf(alice to profile("Alice")),
            missing = listOf(bob),
            failed = emptyList(),
        )
        coEvery { profileController.getProfilesForUsers(any()) } returns batch

        coordinator.ensureProfiles(listOf(alice, cached, bob, alice))!!.join()

        coVerify(exactly = 1) { profileController.getProfilesForUsers(listOf(alice, bob)) }
        coVerify(exactly = 1) { userProfiles.storeAll(mapOf(alice to profile("Alice"))) }
    }

    @Test
    fun `ids an earlier page is still resolving are not asked for again`() = runTest {
        val gate = CompletableDeferred<Unit>()
        coEvery { profileController.getProfilesForUsers(any()) } coAnswers {
            gate.await()
            ProfileBatch.Empty
        }

        val first = coordinator.ensureProfiles(listOf(alice))!!

        assertNull(coordinator.ensureProfiles(listOf(alice)))
        gate.complete(Unit)
        first.join()
        coVerify(exactly = 1) { profileController.getProfilesForUsers(any()) }
    }

    @Test
    fun `counterparties rows ask for one at a time go out in one batch`() = runTest {
        coEvery { profileController.getProfilesForUsers(any()) } returns ProfileBatch.Empty

        // A paging transform maps the rows one by one; the same user can appear on several rows.
        listOf(alice, bob, alice, cached).forEach(coordinator::ensureProfile)

        // The queue runs on the coordinator's own Dispatchers.Default scope, so wait in real time.
        coVerify(timeout = 5_000) { profileController.getProfilesForUsers(listOf(alice, bob)) }
        coVerify(exactly = 1) { profileController.getProfilesForUsers(any()) }
    }

    @Test
    fun `a failed batch stores nothing`() = runTest {
        coEvery { profileController.getProfilesForUsers(any()) } returns
            ProfileBatch(found = emptyMap(), missing = emptyList(), failed = listOf(alice, bob))

        coordinator.ensureProfiles(listOf(alice, bob))!!.join()

        coVerify(exactly = 0) { profileController.getProfileForUser(any()) }
        coVerify(exactly = 1) { userProfiles.storeAll(emptyMap()) }
    }

    private fun id(seed: Int): ID = ByteArray(16) { seed.toByte() }.toList()

    private fun profile(name: String) = UserProfile.Empty.copy(displayName = name)
}
