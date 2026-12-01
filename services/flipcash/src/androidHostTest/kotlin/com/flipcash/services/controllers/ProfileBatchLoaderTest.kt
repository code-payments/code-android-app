package com.flipcash.services.controllers

import com.flipcash.services.models.ProfileBatch
import com.flipcash.services.models.UserProfile
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProfileBatchLoaderTest {

    private val profiles = mockk<ProfileController>()

    private val ada = List(16) { 1.toByte() }
    private val adaProfile = UserProfile.Empty.copy(displayName = "Ada", userId = ada)

    @Test
    fun `a batch that throws answers its callers with null rather than leaving them waiting`() = runTest {
        coEvery { profiles.getProfilesForUsers(any()) } throws IOException("offline")
        val loader = ProfileBatchLoader(profiles, this)

        assertNull(loader.load(ada))
        coVerify(exactly = 0) { profiles.getProfileForUser(any()) }
    }

    @Test
    fun `an id asked for while its batch is in flight waits for that batch`() = runTest {
        val reply = CompletableDeferred<ProfileBatch>()
        coEvery { profiles.getProfilesForUsers(any()) } coAnswers { reply.await() }
        val loader = ProfileBatchLoader(profiles, this)

        val first = async { loader.load(ada) }
        advanceTimeBy(ProfileFetchQueue.DEFAULT_WINDOW * 2)
        runCurrent()
        val second = async { loader.load(ada) }
        runCurrent()
        reply.complete(ProfileBatch(found = mapOf(ada to adaProfile), missing = emptyList(), failed = emptyList()))

        assertEquals(adaProfile, first.await())
        assertEquals(adaProfile, second.await())
        coVerify(exactly = 1) { profiles.getProfilesForUsers(any()) }
    }
}
