package com.flipcash.services.repository

import com.flipcash.services.models.ProfileIdentifier
import com.flipcash.services.models.SocialAccountLinkRequest
import com.flipcash.services.models.SocialAccount
import com.flipcash.services.models.SocialAccountUnlinkRequest
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.MediaItem
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Fiat

interface ProfileRepository {
    suspend fun getProfile(identifier: ProfileIdentifier, owner: Ed25519.KeyPair): Result<UserProfile>

    /**
     * The public profiles of up to 100 users: one per known user, in the order [userIds] first
     * names them, with unknown users left out. The result does not line up with [userIds] by index.
     *
     * Each profile is partial. The server sets only the user ID, display name, username, profile
     * picture, join time and flipcard color, so the bio reads as empty and the social accounts,
     * contact methods, cover picture and DM fee are absent even when the user has them, the
     * caller's own included. [getProfile] is the full read.
     */
    suspend fun getProfiles(userIds: List<ID>, owner: Ed25519.KeyPair): Result<List<UserProfile>>
    suspend fun setDisplayName(displayName: String, owner: Ed25519.KeyPair): Result<String?>
    suspend fun setUsername(username: String, owner: Ed25519.KeyPair): Result<Unit>
    suspend fun setProfilePicture(blobId: BlobId, owner: Ed25519.KeyPair): Result<MediaItem>
    suspend fun setCoverPicture(blobId: BlobId, owner: Ed25519.KeyPair): Result<MediaItem>
    suspend fun setBio(bio: String, owner: Ed25519.KeyPair): Result<Unit>
    suspend fun updateTipCard(owner: Ed25519.KeyPair, hexColor: String): Result<Unit>
    suspend fun setMinDmChatInitFee(owner: Ed25519.KeyPair, fee: Fiat): Result<Unit>
    suspend fun linkSocialAccount(request: SocialAccountLinkRequest, owner: Ed25519.KeyPair): Result<SocialAccount>
    suspend fun unlinkSocialAccount(request: SocialAccountUnlinkRequest, owner: Ed25519.KeyPair): Result<Unit>
}