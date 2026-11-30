package com.flipcash.services.internal.network.services

import com.codeinc.flipcash.gen.common.v1.Common
import com.codeinc.flipcash.gen.profile.v1.Model
import com.codeinc.flipcash.gen.profile.v1.ProfileService as RpcProfileService
import com.flipcash.services.internal.network.api.ProfileApi
import com.flipcash.services.models.GetUserProfilesError
import com.getcode.ed25519kmp.Ed25519
import com.google.protobuf.ByteString
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ProfileServiceTest {

    private val api = mockk<ProfileApi>()
    private val service = ProfileService(api)
    private val owner = mockk<Ed25519.KeyPair>(relaxed = true)

    private fun profile(byte: Int, name: String) = Model.UserProfile.newBuilder()
        .setUserId(Common.UserId.newBuilder().setValue(ByteString.copyFrom(ByteArray(16) { byte.toByte() })))
        .setDisplayName(name)
        .build()

    // region getProfiles

    @Test
    fun `getProfiles OK returns the profiles in the server's order`() = runTest {
        val bob = profile(2, "Bob")
        val alice = profile(1, "Alice")
        coEvery { api.getProfiles(any(), any()) } returns RpcProfileService.GetProfilesResponse.newBuilder()
            .setResult(RpcProfileService.GetProfilesResponse.Result.OK)
            .addUserProfiles(bob)
            .addUserProfiles(alice)
            .build()

        val result = service.getProfiles(listOf(List(16) { 1 }, List(16) { 2 }), owner)

        assertEquals(listOf(bob, alice), result.getOrThrow())
    }

    @Test
    fun `getProfiles OK with no known users returns an empty list`() = runTest {
        coEvery { api.getProfiles(any(), any()) } returns RpcProfileService.GetProfilesResponse.newBuilder()
            .setResult(RpcProfileService.GetProfilesResponse.Result.OK)
            .build()

        val result = service.getProfiles(listOf(List(16) { 9 }), owner)

        assertEquals(emptyList(), result.getOrThrow())
    }

    @Test
    fun `getProfiles with an unknown result returns Unrecognized`() = runTest {
        coEvery { api.getProfiles(any(), any()) } returns RpcProfileService.GetProfilesResponse.newBuilder()
            .setResultValue(42)
            .build()

        val result = service.getProfiles(listOf(List(16) { 1 }), owner)

        assertIs<GetUserProfilesError.Unrecognized>(result.exceptionOrNull())
    }

    @Test
    fun `getProfiles transport failure returns Other`() = runTest {
        coEvery { api.getProfiles(any(), any()) } throws RuntimeException("boom")

        val result = service.getProfiles(listOf(List(16) { 1 }), owner)

        assertIs<GetUserProfilesError.Other>(result.exceptionOrNull())
    }

    // endregion
}
