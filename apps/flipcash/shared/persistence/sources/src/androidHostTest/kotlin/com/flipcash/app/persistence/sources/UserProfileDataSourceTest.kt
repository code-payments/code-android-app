package com.flipcash.app.persistence.sources

import app.cash.turbine.test
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.converters.SocialAccountSerialized
import com.flipcash.app.persistence.entities.UserProfileEntity
import com.flipcash.app.persistence.init
import com.flipcash.services.models.UserProfile
import com.getcode.utils.hexEncodedString
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.assertEquals

/**
 * A group preview is attributed from `user_profiles`. These pin the two properties the chat list's
 * launch behavior rests on: a name stored by one session is in the next session's first emission,
 * and re-storing an unchanged name does not make the list rebuild.
 */
@RunWith(RobolectricTestRunner::class)
class UserProfileDataSourceTest {

    private val dataSource = UserProfileDataSource()
    private val userId = ByteArray(16) { 3 }.toList()
    private val profile = UserProfile.Empty.copy(displayName = "Ada", userId = userId)

    @Before
    fun setUp() {
        FlipcashDatabase.init(RuntimeEnvironment.getApplication(), ENTROPY)
    }

    @After
    fun tearDown() {
        FlipcashDatabase.closeDb()
    }

    @Test
    fun `a name stored in one session is in the first emission of the next`() = runTest {
        dataSource.store(userId, profile)

        // Process restart: the database closes and the same account's file is reopened.
        FlipcashDatabase.closeDb()
        FlipcashDatabase.init(RuntimeEnvironment.getApplication(), ENTROPY)

        dataSource.observeProfiles().test {
            assertEquals("Ada", awaitItem()[userId.hexEncodedString()]?.displayName)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `storing the same name again does not re-emit`() = runTest {
        dataSource.store(userId, profile)

        dataSource.observeProfiles().test {
            assertEquals("Ada", awaitItem()[userId.hexEncodedString()]?.displayName)

            dataSource.store(userId, profile)
            expectNoEvents()

            dataSource.store(userId, profile.copy(displayName = "Ada L"))
            assertEquals("Ada L", awaitItem()[userId.hexEncodedString()]?.displayName)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `storeAll writes a batch profile's name and handle and keeps the rest of the cached row`() =
        runTest {
            dao().upsertFull(listOf(richRow(userId.hexEncodedString())))
            // What GetProfiles returns: no bio, social accounts or contact methods, even when the
            // user has them.
            val partial = UserProfile.Empty.copy(displayName = "Ada L", username = "adal", userId = userId)

            dataSource.storeAll(mapOf(userId to partial))

            val stored = dao().getByUserId(userId.hexEncodedString())!!
            assertEquals("Ada L", stored.displayName)
            assertEquals("adal", stored.username)
            assertEquals(richRow(userId.hexEncodedString()).copy(displayName = "Ada L", username = "adal"), stored)
        }

    @Test
    fun `storeAll leaves a user the batch did not return as it was`() = runTest {
        val other = ByteArray(16) { 4 }.toList()
        dao().upsertFull(listOf(richRow(other.hexEncodedString())))

        dataSource.storeAll(mapOf(userId to profile))

        assertEquals(richRow(other.hexEncodedString()), dao().getByUserId(other.hexEncodedString()))
        assertEquals("Ada", dao().getByUserId(userId.hexEncodedString())?.displayName)
    }

    private fun dao() = FlipcashDatabase.getInstance()!!.userProfileDao()

    private fun richRow(userIdHex: String) = UserProfileEntity(
        userIdHex = userIdHex,
        displayName = "Ada",
        phoneValue = "+15555550100",
        phoneVerified = true,
        emailValue = "ada@example.com",
        emailVerified = true,
        socialAccounts = listOf(
            SocialAccountSerialized.TwitterX(
                id = "1",
                username = "ada_x",
                name = "Ada",
                description = "Writes about engines",
                profilePicUrl = "",
                verifiedType = null,
                followerCount = 10,
            )
        ),
        profilePicture = null,
        username = "ada",
    )

    private companion object {
        const val ENTROPY = "dGVzdC1lbnRyb3B5LWZvci11c2VyLXByb2ZpbGVz"
    }
}
