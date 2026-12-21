package com.flipcash.shared.chat.media

import com.flipcash.app.blob.BlobStorageCoordinator
import com.flipcash.app.blob.ChatMediaEncoder
import com.flipcash.app.core.storage.PreferencesFiles
import com.flipcash.app.persistence.entities.ChatMetadataEntity
import com.flipcash.app.persistence.sources.BlockedUserDataSource
import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.BlobUploader
import com.flipcash.services.ForegroundGate
import com.getcode.chatcipher.ChatCipher
import com.flipcash.services.chat.ChatContentCrypto
import com.flipcash.services.chat.ChatKeySource
import com.flipcash.services.chat.E2eePolicy
import com.flipcash.services.chat.FakeChatCipher
import com.flipcash.services.chat.GroupContentCrypto
import com.flipcash.services.chat.GroupKeySource
import com.flipcash.services.controllers.BlobStorageController
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.models.InitiateExternalUploadError
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.blob.EncryptedConstraints
import com.flipcash.services.models.blob.MimeTypeConstraints
import com.flipcash.services.models.blob.UploadPolicy
import com.flipcash.services.models.blob.UploadReservation
import com.flipcash.services.models.blob.UploadTarget
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.BlobStatus
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.repository.BlobStorageRepository
import com.flipcash.services.user.AuthState
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.GroupRosters
import com.flipcash.shared.chat.internal.ChatIdGenerator
import com.flipcash.shared.chat.internal.DmOutgoingEncryption
import com.flipcash.shared.chat.internal.DmPhotoRefused
import com.flipcash.shared.chat.testing.FakePhoto
import com.flipcash.shared.chat.testing.tempRoot
import com.getcode.ed25519kmp.Ed25519
import com.getcode.ed25519kmp.KeyPair
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.ID
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * A pending DM's first photo through the real [BlobStorageCoordinator] retry loop and the real
 * [BlobStorageController]: the photo's binding is proven again after each backoff and right before
 * the bytes go up, after the reservation. Only the repository and the uploader are fakes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatMediaUploadsRetryGuardTest {

    private val owner: ID = List(16) { 1 }
    private val recipient: ID = List(16) { 2 }
    private val otherAccount: ID = List(16) { 4 }
    private val dmId = ChatIdGenerator().generate(ChatType.TIP_DM, owner, recipient)
    private val blobId = BlobId(ByteArray(16) { 9 })
    private val jpeg = byteArrayOf(1, 2, 3, 4)

    // The signed-in account, as both the guard and the controller read it.
    private val ownerKeys = mockk<Ed25519.KeyPair>(relaxed = true)
    private val otherKeys = mockk<Ed25519.KeyPair>(relaxed = true)
    private var viewer: ID? = owner
    private var keys: Ed25519.KeyPair = ownerKeys
    private val userManager = mockk<UserManager>(relaxed = true) {
        every { accountId } answers { viewer }
        every { authState } answers { AuthState.Ready }
        every { accountCluster } answers {
            val current = keys
            mockk<AccountCluster>(relaxed = true) {
                every { authority } returns mockk { every { keyPair } returns current }
            }
        }
    }

    // The guard, as in ChatMediaUploadsDmGuardTest.
    private class Keys(private val own: KeyPair, private val peerPk: ByteArray) : ChatKeySource {
        override fun ownKeyPair() = own
        override suspend fun peerPublicKey(userId: ID) = Result.success(peerPk)
    }

    /** Seals to exactly the size the controller reserves, so a store reaches its upload. */
    private val cipher = object : ChatCipher by FakeChatCipher {
        override fun encryptBlob(
            image: ByteArray,
            chatKey: ByteArray,
            senderPk: ByteArray,
            recipientPk: ByteArray,
            chatId: ByteArray,
            blobId: ByteArray,
        ) = ByteArray(BlobStorageController.SEAL_OVERHEAD) + image
    }

    private val chatController = mockk<ChatController>(relaxed = true)
    private val metadata = mockk<ChatMetadataDataSource>(relaxed = true)
    private val members = mockk<ChatMemberDataSource>(relaxed = true)
    private var blocked = false
    private val blockedUsers = mockk<BlockedUserDataSource> {
        every { observeIsBlocked(any()) } answers { flowOf(blocked) }
    }

    private val guard = DmOutgoingEncryption(
        policy = E2eePolicy(),
        crypto = ChatContentCrypto(cipher, Keys(KeyPair(ByteArray(32) { 11 }, ByteArray(64) { 12 }), ByteArray(32) { 21 })),
        userManager = userManager,
        chatController = chatController,
        metadataDataSource = metadata,
        memberDataSource = members,
        groupCrypto = GroupContentCrypto(cipher, GroupKeySource { error("no group keys") }),
        groupRosters = GroupRosters(chatController),
        blockedUsers = blockedUsers,
        chatIdGenerator = ChatIdGenerator(),
    )

    private fun member(id: ID) = ChatMember(userId = id, userProfile = UserProfile.Empty, pointers = emptyList())

    private fun stored(useE2ee: Boolean = true) {
        val chat = ChatMetadata(
            chatId = dmId,
            type = ChatType.TIP_DM,
            members = listOf(member(owner), member(recipient)),
            lastMessage = null,
            lastActivity = Instant.fromEpochSeconds(0),
            useE2ee = useE2ee,
            isPrivate = false,
        )
        val entity = mockk<ChatMetadataEntity>()
        every { metadata.observeById(dmId) } returns flow { emit(entity) }
        coEvery { members.getMembersForChat(dmId) } returns chat.members
        every { metadata.toMetadata(any(), any(), any()) } returns chat
    }

    // The real store path, with fake transport.
    private val target = UploadTarget(
        method = UploadTarget.Method.PUT,
        url = "https://storage.example/upload",
        headers = emptyMap(),
        formFields = emptyMap(),
        expiresAt = Instant.fromEpochSeconds(10_000),
    )
    private val repository = mockk<BlobStorageRepository> {
        coEvery { getUploadPolicy(any()) } returns Result.success(
            UploadPolicy(
                version = "v1",
                ttl = 1.hours,
                mimeTypeConstraints = listOf(MimeTypeConstraints("image/jpeg", 1_000_000, null)),
                encrypted = EncryptedConstraints(1_000_000, null),
            )
        )
        coEvery { initiateExternalUpload(any(), any(), any(), any()) } returns Result.success(UploadReservation(blobId, target))
        coEvery { completeExternalUpload(any(), any()) } returns Result.success(BlobStatus.PROCESSING)
    }
    private val uploader = mockk<BlobUploader> {
        coEvery { upload(any(), any(), any(), any()) } returns Result.success(Unit)
    }

    private val root = tempRoot()
    private val encoder = mockk<ChatMediaEncoder> {
        coEvery { encode(any(), any()) } returns Result.success(ChatMediaEncoder.Encoded(jpeg, 100, 50))
    }

    private fun TestScope.uploads(): ChatMediaUploads {
        val test = UnconfinedTestDispatcher(testScheduler)
        val dispatchers = object : DispatcherProvider {
            override val Default: CoroutineDispatcher = test
            override val Main: CoroutineDispatcher = test
            override val IO: CoroutineDispatcher = test
        }
        val coordinator = BlobStorageCoordinator(
            PreferencesFiles { name -> File(root, "$name.preferences_pb") },
            BlobStorageController(repository, uploader, userManager, ForegroundGate { }),
            dispatchers,
        )
        return ChatMediaUploads(
            directory = { File(root, "pending-media") },
            encoder = encoder,
            blobs = coordinator,
            outgoing = guard,
            sourceSize = { 4000 to 3000 },
            blurhashOf = { "HASH" },
            photos = { error("tests stage photos directly") },
            scope = backgroundScope,
            newId = { "chip" },
        )
    }

    private fun binding() = DmPhotoBinding(owner, recipient, dmId, mustSeal = true, rosterProof = null)

    /** The first reservation fails with an error the coordinator retries after a backoff. */
    private fun firstReservationFails() {
        var calls = 0
        coEvery { repository.initiateExternalUpload(any(), any(), any(), any()) } answers {
            if (calls++ == 0) Result.failure(InitiateExternalUploadError.Other(RuntimeException("offline")))
            else Result.success(UploadReservation(blobId, target))
        }
    }

    private fun refusedWithNothingUploaded(uploads: ChatMediaUploads, reservations: Int) {
        coVerify(exactly = 0) { uploader.upload(any(), any(), any(), any()) }
        coVerify(exactly = reservations) { repository.initiateExternalUpload(any(), any(), any(), any()) }
        val failed = assertIs<ChatMediaUploadState.Failed>(uploads.current("chip"))
        assertIs<DmPhotoRefused>(failed.cause)
        assertTrue(failed.retryable)
    }

    @Test
    fun `a retried store under the same binding uploads once, sealed`() = runTest {
        stored()
        firstReservationFails()
        val uploads = uploads()

        uploads.stage(dmId, FakePhoto("1"), dm = binding())
        runCurrent()
        advanceTimeBy(2.seconds)
        runCurrent()

        coVerify(exactly = 2) { repository.initiateExternalUpload(any(), any(), ownerKeys, dmId) }
        coVerify(exactly = 1) {
            uploader.upload(match { it.size == jpeg.size + BlobStorageController.SEAL_OVERHEAD }, BlobStorageController.MIME_SEALED, target, any())
        }
    }

    @Test
    fun `an account switch during the backoff stops the retries before another reservation`() = runTest {
        stored()
        firstReservationFails()
        val uploads = uploads()

        uploads.stage(dmId, FakePhoto("1"), dm = binding())
        runCurrent()
        viewer = otherAccount
        keys = otherKeys
        advanceTimeBy(10.seconds)
        runCurrent()

        refusedWithNothingUploaded(uploads, reservations = 1)
        coVerify(exactly = 0) { repository.initiateExternalUpload(any(), any(), otherKeys, any()) }
    }

    @Test
    fun `a DM that stops sealing during the backoff stops the retries`() = runTest {
        stored()
        firstReservationFails()
        val uploads = uploads()

        uploads.stage(dmId, FakePhoto("1"), dm = binding())
        runCurrent()
        stored(useE2ee = false)
        advanceTimeBy(10.seconds)
        runCurrent()

        refusedWithNothingUploaded(uploads, reservations = 1)
    }

    @Test
    fun `a block that lands during the reservation uploads nothing`() = runTest {
        stored()
        val reserving = CompletableDeferred<Unit>()
        coEvery { repository.initiateExternalUpload(any(), any(), any(), any()) } coAnswers {
            reserving.await()
            Result.success(UploadReservation(blobId, target))
        }
        val uploads = uploads()

        uploads.stage(dmId, FakePhoto("1"), dm = binding())
        runCurrent()
        blocked = true
        reserving.complete(Unit)
        advanceTimeBy(10.seconds)
        runCurrent()

        refusedWithNothingUploaded(uploads, reservations = 1)
    }

    @Test
    fun `an account switch during the reservation uploads nothing`() = runTest {
        stored()
        val reserving = CompletableDeferred<Unit>()
        coEvery { repository.initiateExternalUpload(any(), any(), any(), any()) } coAnswers {
            reserving.await()
            Result.success(UploadReservation(blobId, target))
        }
        val uploads = uploads()

        uploads.stage(dmId, FakePhoto("1"), dm = binding())
        runCurrent()
        viewer = otherAccount
        keys = otherKeys
        reserving.complete(Unit)
        advanceTimeBy(10.seconds)
        runCurrent()

        coVerify(exactly = 0) { uploader.upload(any(), any(), any(), any()) }
        coVerify(exactly = 1) { repository.initiateExternalUpload(any(), any(), any(), any()) }
        assertTrue(assertIs<ChatMediaUploadState.Failed>(uploads.current("chip")).retryable)
    }
}
