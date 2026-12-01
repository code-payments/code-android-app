package com.flipcash.services.internal.network.api

import com.codeinc.flipcash.gen.common.v1.Common
import com.codeinc.flipcash.gen.profile.v1.ProfileGrpcKt
import com.codeinc.flipcash.gen.profile.v1.ProfileService
import com.flipcash.services.internal.annotations.FlipcashManagedChannel
import com.flipcash.services.internal.network.extensions.asFiatPaymentAmount
import com.flipcash.services.internal.network.extensions.asUserId
import com.flipcash.services.internal.network.extensions.asUsername
import com.flipcash.services.internal.network.extensions.authenticate
import com.flipcash.services.internal.network.extensions.linkingToken
import com.flipcash.services.models.ProfileIdentifier
import com.flipcash.services.models.SocialAccountLinkRequest
import com.flipcash.services.models.SocialAccountUnlinkRequest
import com.flipcash.services.models.chat.BlobId
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.internal.network.core.GrpcApi
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Fiat
import com.flipcash.services.internal.network.extensions.toByteString
import com.codeinc.flipcash.gen.profile.v1.validate
import dev.bmcreations.protovalidate.orThrow
import io.grpc.ManagedChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@Singleton
internal class ProfileApi(
    managedChannel: ManagedChannel,
    private val batchDeadline: Duration,
) : GrpcApi(managedChannel) {

    @Inject
    constructor(@FlipcashManagedChannel managedChannel: ManagedChannel) : this(managedChannel, BATCH_DEADLINE)

    private val api = ProfileGrpcKt.ProfileCoroutineStub(managedChannel)
        .withWaitForReady()

    /**
     * Gets the profile for a user, keyed by either their user ID or their username.
     */
    suspend fun getProfile(
        identifier: ProfileIdentifier,
        owner: Ed25519.KeyPair,
    ): ProfileService.GetProfileResponse {
        val request = ProfileService.GetProfileRequest.newBuilder()
            .apply {
                when (identifier) {
                    is ProfileIdentifier.UserId -> setUserId(identifier.userId.asUserId())
                    is ProfileIdentifier.Username -> setUsername(identifier.username.asUsername())
                }
            }
            .apply { setAuth(authenticate(owner)) }
            .build()

        request.validate().orThrow()

        return withContext(Dispatchers.IO) {
            api.getProfile(request)
        }
    }

    /**
     * Gets the public profiles of up to 100 users in one call. The server answers each known user
     * once, in the order [userIds] first names them, and leaves unknown users out.
     */
    suspend fun getProfiles(
        userIds: List<ID>,
        owner: Ed25519.KeyPair,
    ): ProfileService.GetProfilesResponse {
        val request = ProfileService.GetProfilesRequest.newBuilder()
            .addAllUserIds(userIds.map { it.asUserId() })
            .apply { setAuth(authenticate(owner)) }
            .build()

        request.validate().orThrow()

        // Callers keep one batch in flight, so a batch that waits for a channel that never becomes
        // ready (offline) holds back every user asked for after it. The deadline turns that wait
        // into a failure their backoff can act on.
        return withContext(Dispatchers.IO) {
            api.withDeadlineAfter(batchDeadline.inWholeMilliseconds, TimeUnit.MILLISECONDS)
                .getProfiles(request)
        }
    }

    /**
     * Sets the display name for a user
     */
    suspend fun setDisplayName(
        displayName: String,
        owner: Ed25519.KeyPair
    ): ProfileService.SetDisplayNameResponse {
        val request = ProfileService.SetDisplayNameRequest.newBuilder()
            .setDisplayName(displayName)
            .apply { setAuth(authenticate(owner)) }
            .build()

        request.validate().orThrow()

        return withContext(Dispatchers.IO) {
            api.setDisplayName(request)
        }
    }

    /**
     * Sets the username for a user, replacing any username already set.
     */
    suspend fun setUsername(
        username: String,
        owner: Ed25519.KeyPair
    ): ProfileService.SetUsernameResponse {
        val request = ProfileService.SetUsernameRequest.newBuilder()
            .setUsername(username.asUsername())
            .apply { setAuth(authenticate(owner)) }
            .build()

        request.validate().orThrow()

        return withContext(Dispatchers.IO) {
            api.setUsername(request)
        }
    }

    /**
     * Sets the caller's profile picture to a blob they have already uploaded via
     * BlobStorage. The server derives the DISPLAY/THUMBNAIL renditions and returns
     * the full set.
     */
    suspend fun setProfilePicture(
        blobId: BlobId,
        owner: Ed25519.KeyPair,
    ): ProfileService.SetProfilePictureResponse {
        val request = ProfileService.SetProfilePictureRequest.newBuilder()
            .setBlobId(
                com.codeinc.flipcash.gen.blob.v1.Model.BlobId.newBuilder()
                    .setValue(blobId.bytes.toByteString())
            )
            .apply { setAuth(authenticate(owner)) }
            .build()

        request.validate().orThrow()

        return withContext(Dispatchers.IO) {
            api.setProfilePicture(request)
        }
    }

    /**
     * Sets the caller's cover picture to a blob they have already uploaded via BlobStorage,
     * replacing any cover picture already set.
     */
    suspend fun setCoverPicture(
        blobId: BlobId,
        owner: Ed25519.KeyPair,
    ): ProfileService.SetCoverPictureResponse {
        val request = ProfileService.SetCoverPictureRequest.newBuilder()
            .setBlobId(
                com.codeinc.flipcash.gen.blob.v1.Model.BlobId.newBuilder()
                    .setValue(blobId.bytes.toByteString())
            )
            .apply { setAuth(authenticate(owner)) }
            .build()

        request.validate().orThrow()

        return withContext(Dispatchers.IO) {
            api.setCoverPicture(request)
        }
    }

    /**
     * Sets the caller's bio, replacing any bio already set. An empty bio clears it.
     */
    suspend fun setBio(
        bio: String,
        owner: Ed25519.KeyPair,
    ): ProfileService.SetBioResponse {
        val request = ProfileService.SetBioRequest.newBuilder()
            .setBio(bio)
            .apply { setAuth(authenticate(owner)) }
            .build()

        request.validate().orThrow()

        return withContext(Dispatchers.IO) {
            api.setBio(request)
        }
    }

    /**
     * links a social account to a user
     */
    suspend fun linkSocialAccount(
        request: SocialAccountLinkRequest,
        owner: Ed25519.KeyPair
    ): ProfileService.LinkSocialAccountResponse {
        val apiRequest = ProfileService.LinkSocialAccountRequest.newBuilder()
            .setLinkingToken(request.linkingToken())
            .apply { setAuth(authenticate(owner)) }
            .build()

        return withContext(Dispatchers.IO) {
            api.linkSocialAccount(apiRequest)
        }
    }

    /**
     * Updates the caller's tip card customization with the given hex color.
     */
    suspend fun updateFlipcard(
        owner: Ed25519.KeyPair,
        hexColor: String,
    ): ProfileService.UpdateFlipcardResponse {
        val request = ProfileService.UpdateFlipcardRequest.newBuilder()
            .setColor(
                Common.Color.newBuilder()
                    .setHex(hexColor)
                    .build()
            )
            .apply { setAuth(authenticate(owner)) }
            .build()

        request.validate().orThrow()

        return withContext(Dispatchers.IO) {
            api.updateFlipcard(request)
        }
    }

    /**
     * Sets the minimum fee another user must pay to initialize a DM chat with
     * the caller, replacing any fee already set.
     */
    suspend fun setMinDmChatInitFee(
        owner: Ed25519.KeyPair,
        fee: Fiat,
    ): ProfileService.SetMinDmChatInitFeeResponse {
        val request = ProfileService.SetMinDmChatInitFeeRequest.newBuilder()
            .setMinDmChatInitFee(fee.asFiatPaymentAmount())
            .apply { setAuth(authenticate(owner)) }
            .build()

        request.validate().orThrow()

        return withContext(Dispatchers.IO) {
            api.setMinDmChatInitFee(request)
        }
    }

    /**
     * removes a social account link from a user
     */
    suspend fun unlinkSocialAccount(
        request: SocialAccountUnlinkRequest,
        owner: Ed25519.KeyPair
    ): ProfileService.UnlinkSocialAccountResponse {
        val builder = ProfileService.UnlinkSocialAccountRequest.newBuilder()

        when (request) {
            is SocialAccountUnlinkRequest.X -> builder.setXUserId(request.userId)
        }

        val apiRequest = builder.apply { setAuth(authenticate(owner)) }.build()

        return withContext(Dispatchers.IO) {
            api.unlinkSocialAccount(apiRequest)
        }
    }

    private companion object {
        val BATCH_DEADLINE = 15.seconds
    }
}