package com.flipcash.services.internal.domain

import com.codeinc.flipcash.gen.blob.v1.Model as BlobModel
import com.codeinc.flipcash.gen.chat.v1.Model as ChatModel
import com.codeinc.flipcash.gen.common.v1.Common
import com.codeinc.flipcash.gen.common.v1.emailAddress
import com.codeinc.flipcash.gen.common.v1.phoneNumber
import com.codeinc.flipcash.gen.profile.v1.Model
import com.codeinc.flipcash.gen.profile.v1.socialProfile
import com.codeinc.flipcash.gen.profile.v1.xProfile
import com.flipcash.services.internal.network.extensions.toRestrictedUser
import com.flipcash.services.models.SocialAccount
import com.flipcash.services.models.chat.MediaItemRendition
import com.google.protobuf.ByteString
import com.google.protobuf.Timestamp
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

class UserProfileMapperTest {

    private val mapper = UserProfileMapper(socialMapper = SocialAccountMapper())

    private fun userProfile(block: Model.UserProfile.Builder.() -> Unit): Model.UserProfile =
        Model.UserProfile.newBuilder().apply(block).build()

    @Test
    fun `maps display name`() {
        val proto = userProfile { displayName = "Alice" }
        assertEquals("Alice", mapper.map(proto).displayName)
    }

    @Test
    fun `maps social profiles`() {
        val proto = userProfile {
            displayName = "Bob"
            addSocialProfiles(socialProfile {
                x = xProfile {
                    id = "x-123"
                    username = "bob"
                }
            })
        }

        val result = mapper.map(proto)
        assertEquals(1, result.socialAccounts.size)
        assertIs<SocialAccount.TwitterX>(result.socialAccounts.first())
        assertEquals("bob", (result.socialAccounts.first() as SocialAccount.TwitterX).username)
    }

    @Test
    fun `filters out null social profiles`() {
        val proto = userProfile {
            displayName = "Charlie"
            addSocialProfiles(socialProfile { }) // TYPE_NOT_SET -> null
        }

        val result = mapper.map(proto)
        assertEquals(0, result.socialAccounts.size)
    }

    @Test
    fun `maps verified phone number`() {
        val proto = userProfile {
            displayName = "Dave"
            phoneNumber = phoneNumber { value = "+15551234567" }
        }

        assertEquals("+15551234567", mapper.map(proto).verifiedPhoneNumber)
    }

    @Test
    fun `maps verified email address`() {
        val proto = userProfile {
            displayName = "Eve"
            emailAddress = emailAddress { value = "eve@example.com" }
            isEmailAddressVerified = true
        }

        assertEquals("eve@example.com", mapper.map(proto).verifiedEmailAddress)
    }

    // The on-ramp reads verifiedEmailAddress when requireCoinbaseEmailVerification is on and
    // email.value when it is off, so an address linked without a code satisfies only the latter.
    @Test
    fun `an email linked without a code is present but not verified`() {
        val proto = userProfile {
            emailAddress = emailAddress { value = "eve@example.com" }
            isEmailAddressVerified = false
        }

        val profile = mapper.map(proto)

        assertEquals("eve@example.com", profile.email?.value)
        assertEquals(false, profile.email?.verified)
        assertNull(profile.verifiedEmailAddress)
    }

    @Test
    fun `a chat member's email is verified only when the server says so`() {
        fun member(verified: Boolean) = ChatModel.RestrictedUser.newBuilder()
            .setUserProfile(userProfile {
                emailAddress = emailAddress { value = "eve@example.com" }
                isEmailAddressVerified = verified
            })
            .build()
            .toRestrictedUser()
            .userProfile

        assertNull(member(verified = false).verifiedEmailAddress)
        assertEquals("eve@example.com", member(verified = true).verifiedEmailAddress)
    }

    @Test
    fun `no phone or email returns null`() {
        val proto = userProfile { displayName = "Frank" }

        val result = mapper.map(proto)
        assertNull(result.verifiedPhoneNumber)
        assertNull(result.verifiedEmailAddress)
    }

    @Test
    fun `maps profile picture renditions`() {
        val proto = userProfile {
            displayName = "Grace"
            profilePicture = BlobModel.Media.newBuilder()
                .addRenditions(
                    BlobModel.Rendition.newBuilder()
                        .setRole(BlobModel.Rendition.Role.DISPLAY)
                        .setBlobId(BlobModel.BlobId.newBuilder().setValue(ByteString.copyFrom(ByteArray(4) { 1 })))
                )
                .build()
        }

        val result = mapper.map(proto)
        val picture = assertNotNull(result.profilePicture)
        assertEquals(1, picture.renditions.size)
        assertEquals(MediaItemRendition.Role.DISPLAY, picture.renditions.first().role)
    }

    @Test
    fun `no profile picture returns null`() {
        val proto = userProfile { displayName = "Heidi" }
        assertNull(mapper.map(proto).profilePicture)
    }

    @Test
    fun `maps is_username_auto_assigned`() {
        assertEquals(true, mapper.map(userProfile { isUsernameAutoAssigned = true }).isUsernameAutoAssigned)
        assertEquals(false, mapper.map(userProfile { displayName = "Ivan" }).isUsernameAutoAssigned)
    }

    @Test
    fun `maps is_email_address_verified`() {
        assertEquals(true, mapper.map(userProfile { isEmailAddressVerified = true }).isEmailAddressVerified)
        assertEquals(false, mapper.map(userProfile { displayName = "Judy" }).isEmailAddressVerified)
    }

    @Test
    fun `a GetProfiles profile maps its public fields and leaves the rest empty`() {
        // GetProfiles sets only these six fields on each profile.
        val proto = userProfile {
            userId = Common.UserId.newBuilder().setValue(ByteString.copyFrom(ByteArray(16) { 7 })).build()
            displayName = "Kim"
            username = Common.Username.newBuilder().setValue("kim").build()
            profilePicture = BlobModel.Media.newBuilder()
                .addRenditions(
                    BlobModel.Rendition.newBuilder()
                        .setRole(BlobModel.Rendition.Role.DISPLAY)
                        .setBlobId(BlobModel.BlobId.newBuilder().setValue(ByteString.copyFrom(ByteArray(4) { 2 })))
                )
                .build()
            joinTs = Timestamp.newBuilder().setSeconds(1_700_000_000).build()
            flipcardCustomization = Model.FlipcardCustomization.newBuilder()
                .setColor(Common.Color.newBuilder().setHex("#19191A"))
                .build()
        }

        val result = mapper.map(proto)

        assertEquals(List<Byte>(16) { 7 }, result.userId)
        assertEquals("Kim", result.displayName)
        assertEquals("kim", result.username)
        assertNotNull(result.profilePicture)
        assertEquals(Instant.fromEpochSeconds(1_700_000_000), result.joinedAt)
        assertEquals("#19191A", result.tipCardColor)
        // Unset on the wire, so these read as empty, not as the user's real values.
        assertEquals("", result.bio)
        assertEquals(emptyList(), result.socialAccounts)
        assertNull(result.phoneNumber)
        assertNull(result.email)
        assertNull(result.coverPicture)
        assertNull(result.minDmChatInitFee)
    }
}
