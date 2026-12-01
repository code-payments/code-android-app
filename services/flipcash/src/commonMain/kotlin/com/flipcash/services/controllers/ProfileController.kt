package com.flipcash.services.controllers

import com.flipcash.services.models.GetUserProfileError
import com.flipcash.services.models.LinkingToken
import com.flipcash.services.models.ProfileBatch
import com.flipcash.services.models.ProfileIdentifier
import com.flipcash.services.models.SocialAccount
import com.flipcash.services.models.SocialAccountLinkRequest
import com.flipcash.services.models.SocialAccountUnlinkRequest
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.MediaItem
import com.flipcash.services.repository.ProfileRepository
import com.flipcash.services.user.UserManager
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Fiat
import com.getcode.utils.TraceType
import com.getcode.utils.trace
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ProfileController @Inject constructor(
    private val repository: ProfileRepository,
    private val userManager: UserManager,
) {
    suspend fun updateUserProfile(): Result<UserProfile> {
        val accountId = userManager.accountId ?: return Result.failure(Throwable("No account id in UserManager"))

        return getProfileForUser(accountId)
            .map { server ->
                // Preserve a locally-entered *unverified* contact when the server
                // response omits it, so it survives profile refreshes until the user
                // completes verification (or the server starts returning it).
                val local = userManager.profile
                server.copy(
                    phoneNumber = server.phoneNumber ?: local?.phoneNumber?.takeUnless { it.verified },
                    email = server.email ?: local?.email?.takeUnless { it.verified },
                )
            }.recoverCatching { error ->
                // The server has no profile for this user (NotFound). Any verified
                // contacts, display name, or social accounts were server-owned and no
                // longer exist, but the user may have locally entered a phone/email
                // that hasn't been verified yet. Preserve those unverified contacts so
                // they survive the refresh; otherwise there's nothing to keep.
                if (error !is GetUserProfileError.NotFound) throw error

                val local = userManager.profile
                val unverifiedPhone = local?.phoneNumber?.takeUnless { it.verified }
                val unverifiedEmail = local?.email?.takeUnless { it.verified }

                if (unverifiedPhone == null && unverifiedEmail == null) {
                    userManager.set(userProfile = null)
                    throw error
                }

                UserProfile.Empty.copy(
                    phoneNumber = unverifiedPhone,
                    email = unverifiedEmail,
                )
            }
            .onSuccess {
                trace(
                    tag = "Profile",
                    message = "Updated user profile",
                    type = TraceType.Process,
                )
                userManager.set(it)
            }
    }

    suspend fun getProfileForUser(
        userId: ID,
    ): Result<UserProfile> = getProfile(ProfileIdentifier.UserId(userId))

    /**
     * Fetches a profile by its owner's public Flipcash handle. The response carries
     * the user's ID, so a caller that only had the username learns it from here.
     */
    suspend fun getProfileForUsername(
        username: String,
    ): Result<UserProfile> = getProfile(ProfileIdentifier.Username(username))

    private suspend fun getProfile(identifier: ProfileIdentifier): Result<UserProfile> {
        val owner = userManager.accountCluster?.authority?.keyPair
            ?: return Result.failure(Throwable("No account cluster in UserManager"))

        return repository.getProfile(identifier, owner)
    }

    /**
     * Fetches the public profiles of [userIds] in as few `GetProfiles` calls as the server's
     * [MAX_PROFILES_PER_CALL] limit allows. A repeated id is asked for once. Chunks go out one
     * after another, and a failed chunk fails only its own ids.
     *
     * The profiles are partial (see [ProfileRepository.getProfiles]), so a caller that caches them
     * writes only the name, username and avatar. A screen that shows the bio, social accounts,
     * cover picture or DM fee reads them with [getProfileForUser].
     */
    suspend fun getProfilesForUsers(
        userIds: Collection<ID>,
    ): ProfileBatch {
        val requested = userIds.distinct()
        if (requested.isEmpty()) return ProfileBatch.Empty

        val owner = userManager.accountCluster?.authority?.keyPair
        if (owner == null) {
            trace(
                tag = TAG,
                message = "No account cluster in UserManager; ${requested.size} profiles not fetched",
                type = TraceType.Silent,
            )
            return ProfileBatch(found = emptyMap(), missing = emptyList(), failed = requested)
        }

        val found = LinkedHashMap<ID, UserProfile>()
        val missing = mutableListOf<ID>()
        val failed = mutableListOf<ID>()
        requested.chunked(MAX_PROFILES_PER_CALL).forEach { chunk ->
            trace(
                tag = TAG,
                message = "GetProfiles for ${chunk.size} users",
                type = TraceType.Silent,
            )
            repository.getProfiles(chunk, owner)
                .onSuccess { profiles ->
                    // The response leaves unknown users out, so it does not line up with the
                    // chunk by index.
                    val byId = profiles.associateBy { it.userId }
                    chunk.forEach { id ->
                        val profile = byId[id]
                        if (profile != null) found[id] = profile else missing += id
                    }
                }
                .onFailure { failed += chunk }
        }
        return ProfileBatch(found = found, missing = missing, failed = failed)
    }

    suspend fun setDisplayName(
        displayName: String,
    ): Result<String?> {
        val owner = userManager.accountCluster?.authority?.keyPair
            ?: return Result.failure(Throwable("No account cluster in UserManager"))

        return repository.setDisplayName(displayName, owner)
            // Reflect the change locally so anything observing the profile (e.g. a setup flow
            // deciding which steps remain) sees it without waiting for a refresh.
            .onSuccess { assigned ->
                mergeLocalProfile {
                    // Use the server-assigned username when it sent one, rather than assuming the
                    // existing username is unchanged.
                    it.copy(
                        displayName = displayName,
                        username = assigned ?: it.username,
                        // A username the server sent back was derived from the display name.
                        isUsernameAutoAssigned = if (assigned != null) true else it.isUsernameAutoAssigned,
                    )
                }
            }
    }

    /**
     * Claims [username] as the caller's public Flipcash handle, replacing any
     * username already set.
     */
    suspend fun setUsername(
        username: String,
    ): Result<Unit> {
        val owner = userManager.accountCluster?.authority?.keyPair
            ?: return Result.failure(Throwable("No account cluster in UserManager"))

        return repository.setUsername(username, owner)
            // Reflect the change locally so anything observing the profile (e.g. a setup flow
            // deciding which steps remain) sees it without waiting for a refresh.
            .onSuccess {
                // Choosing a username clears the auto-assigned flag.
                mergeLocalProfile { it.copy(username = username, isUsernameAutoAssigned = false) }
            }
    }

    /**
     * Updates the caller's tip card customization with the given hex color string.
     */
    suspend fun updateTipCard(hexColor: String): Result<Unit> {
        val owner = userManager.accountCluster?.authority?.keyPair
            ?: return Result.failure(Throwable("No account cluster in UserManager"))

        return repository.updateTipCard(owner, hexColor)
    }

    /**
     * Sets the minimum fee another user must pay to initialize a DM chat with
     * the caller, replacing any fee already set.
     */
    suspend fun setMinDmChatInitFee(fee: Fiat): Result<Unit> {
        val owner = userManager.accountCluster?.authority?.keyPair
            ?: return Result.failure(Throwable("No account cluster in UserManager"))

        return repository.setMinDmChatInitFee(owner, fee)
            .onSuccess { mergeLocalProfile { it.copy(minDmChatInitFee = fee) } }
    }

    /**
     * Sets the caller's profile picture to a blob already uploaded via BlobStorage.
     * Returns the full set of renditions the server derived from it.
     */
    suspend fun setProfilePicture(
        blobId: BlobId,
    ): Result<MediaItem> {
        val owner = userManager.accountCluster?.authority?.keyPair
            ?: return Result.failure(Throwable("No account cluster in UserManager"))

        return repository.setProfilePicture(blobId, owner)
            .onSuccess { media -> mergeLocalProfile { it.copy(profilePicture = media) } }
    }

    /**
     * Sets the caller's cover picture to a blob already uploaded via BlobStorage.
     * Returns the full set of renditions the server derived from it.
     */
    suspend fun setCoverPicture(
        blobId: BlobId,
    ): Result<MediaItem> {
        val owner = userManager.accountCluster?.authority?.keyPair
            ?: return Result.failure(Throwable("No account cluster in UserManager"))

        return repository.setCoverPicture(blobId, owner)
            .onSuccess { media -> mergeLocalProfile { it.copy(coverPicture = media) } }
    }

    /** Sets the caller's bio, up to 160 characters. An empty [bio] clears it. */
    suspend fun setBio(
        bio: String,
    ): Result<Unit> {
        val owner = userManager.accountCluster?.authority?.keyPair
            ?: return Result.failure(Throwable("No account cluster in UserManager"))

        return repository.setBio(bio, owner)
            .onSuccess { mergeLocalProfile { it.copy(bio = bio) } }
    }

    // Applies [transform] to the locally cached profile (or a minimal one if none is cached yet)
    // and publishes it through UserManager.
    private fun mergeLocalProfile(transform: (UserProfile) -> UserProfile) {
        val base = userManager.profile ?: UserProfile.Empty
        userManager.set(transform(base))
    }

    suspend fun linkTwitterXAccount(
        token: LinkingToken
    ): Result<SocialAccount> {
        val request = SocialAccountLinkRequest.X(token)
        return linkSocialAccount(request)
    }

    suspend fun unlinkTwitterXAccount(
        profile: SocialAccount.TwitterX
    ): Result<Unit> {
        val request = SocialAccountUnlinkRequest.X(profile.id)
        return unlinkSocialAccount(request)
    }

    private suspend fun linkSocialAccount(request: SocialAccountLinkRequest): Result<SocialAccount> {
        val owner = userManager.accountCluster?.authority?.keyPair
            ?: return Result.failure(Throwable("No account cluster in UserManager"))

        return repository.linkSocialAccount(request, owner)
    }

    private suspend fun unlinkSocialAccount(request: SocialAccountUnlinkRequest): Result<Unit> {
        val owner = userManager.accountCluster?.authority?.keyPair
            ?: return Result.failure(Throwable("No account cluster in UserManager"))
        return repository.unlinkSocialAccount(request, owner)
    }

    companion object {
        /** The most user ids one `GetProfiles` request may carry. */
        const val MAX_PROFILES_PER_CALL = 100

        private const val TAG = "Profile"
    }
}