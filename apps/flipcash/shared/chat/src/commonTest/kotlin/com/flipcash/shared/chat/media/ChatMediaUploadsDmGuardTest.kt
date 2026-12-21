package com.flipcash.shared.chat.media

import com.flipcash.app.blob.BlobStorageCoordinator
import com.flipcash.app.blob.ChatMediaEncoder
import com.flipcash.app.blob.ChatMediaSealing
import com.flipcash.app.persistence.entities.ChatMetadataEntity
import com.flipcash.app.persistence.sources.BlockedUserDataSource
import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.services.chat.ChatContentCrypto
import com.flipcash.services.chat.ChatKeySource
import com.flipcash.services.chat.E2eePolicy
import com.flipcash.services.chat.FakeChatCipher
import com.flipcash.services.chat.GroupContentCrypto
import com.flipcash.services.chat.GroupKeySource
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.blob.EncryptedConstraints
import com.flipcash.services.models.blob.MimeTypeConstraints
import com.flipcash.services.models.blob.UploadPolicy
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.RosterPage
import com.flipcash.services.models.chat.RosterSummary
import com.flipcash.services.user.AuthState
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.GroupRosters
import com.flipcash.shared.chat.internal.BlobSealer
import com.flipcash.shared.chat.internal.ChatIdGenerator
import com.flipcash.shared.chat.internal.DmOutgoingEncryption
import com.flipcash.shared.chat.internal.DmPhotoRefused
import com.flipcash.shared.chat.internal.OutgoingEncryption
import com.flipcash.shared.chat.testing.FakePhoto
import com.flipcash.shared.chat.testing.tempRoot
import com.getcode.ed25519kmp.KeyPair
import com.getcode.opencode.model.core.ID
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * A pending DM's first photo against the real [DmOutgoingEncryption] guard: the binding of owner,
 * recipient and canonical chat must hold at the sealer, after the waits before the store, and on a
 * retry of a restored chip. Each refusal is asserted as zero bytes stored.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatMediaUploadsDmGuardTest {

    private val owner: ID = List(16) { 1 }
    private val recipient: ID = List(16) { 2 }
    private val stranger: ID = List(16) { 3 }
    private val otherAccount: ID = List(16) { 4 }

    private val dmId = ChatIdGenerator().generate(ChatType.TIP_DM, owner, recipient)
    private val groupId = ChatId(ByteArray(32) { 7 })
    private val blobId = BlobId(byteArrayOf(9, 9))
    private val jpeg = byteArrayOf(1, 2, 3, 4)

    private var viewer: ID? = owner
    private var auth: AuthState = AuthState.Ready
    private val userManager = mockk<UserManager>(relaxed = true) {
        every { accountId } answers { viewer }
        every { authState } answers { auth }
    }

    private class Keys(private val own: KeyPair, private val peerPk: ByteArray) : ChatKeySource {
        override fun ownKeyPair() = own
        override suspend fun peerPublicKey(userId: ID) = Result.success(peerPk)
    }

    private val chatController = mockk<ChatController>(relaxed = true)
    private val metadata = mockk<ChatMetadataDataSource>(relaxed = true)
    private val members = mockk<ChatMemberDataSource>(relaxed = true)
    private var blocked = false
    private val blockedUsers = mockk<BlockedUserDataSource> {
        every { observeIsBlocked(any()) } answers { flowOf(blocked) }
    }
    private val rosters = GroupRosters(chatController)

    private val guard = DmOutgoingEncryption(
        policy = E2eePolicy(),
        crypto = ChatContentCrypto(
            FakeChatCipher,
            Keys(KeyPair(ByteArray(32) { 11 }, ByteArray(64) { 12 }), ByteArray(32) { 21 }),
        ),
        userManager = userManager,
        chatController = chatController,
        metadataDataSource = metadata,
        memberDataSource = members,
        groupCrypto = GroupContentCrypto(FakeChatCipher, GroupKeySource { error("no group keys") }),
        groupRosters = rosters,
        blockedUsers = blockedUsers,
        chatIdGenerator = ChatIdGenerator(),
    )

    private fun member(id: ID) = ChatMember(userId = id, userProfile = UserProfile.Empty, pointers = emptyList())

    private fun dm(vararg people: ID = arrayOf(owner, recipient), useE2ee: Boolean = true) = ChatMetadata(
        chatId = dmId,
        type = ChatType.TIP_DM,
        members = people.map(::member),
        lastMessage = null,
        lastActivity = Instant.fromEpochSeconds(0),
        useE2ee = useE2ee,
        isPrivate = false,
    )

    /** [chat] as the open account's database holds it for [dmId]; [onRead] runs as it is read. */
    private fun stored(chat: ChatMetadata, onRead: () -> Unit = {}) {
        val entity = mockk<ChatMetadataEntity>()
        every { metadata.observeById(dmId) } returns flow { onRead(); emit(entity) }
        coEvery { members.getMembersForChat(dmId) } returns chat.members
        every { metadata.toMetadata(any(), any(), any()) } returns chat
    }

    /** The private group the DM was started from, and what its roster reads return. */
    private fun group(vararg roster: ID, readable: Boolean = true) {
        every { metadata.observeById(groupId) } returns flowOf(null)
        coEvery { chatController.getChat(groupId, any()) } returns Result.success(
            ChatMetadata(
                chatId = groupId,
                type = ChatType.GROUP,
                members = emptyList(),
                lastMessage = null,
                lastActivity = Instant.fromEpochSeconds(0),
                useE2ee = false,
                isPrivate = true,
            )
        )
        coEvery { chatController.getRoster(groupId, any()) } returns
            if (readable) Result.success(RosterPage(roster.map(::member), RosterSummary(roster.size.toLong(), 5), null, hasMore = false))
            else Result.failure(IllegalStateException("offline"))
    }

    private fun binding(
        chatId: ChatId = dmId,
        mustSeal: Boolean = true,
        rosterProof: ChatId? = null,
    ) = DmPhotoBinding(owner, recipient, chatId, mustSeal, rosterProof)

    private suspend fun refused(binding: DmPhotoBinding = binding()) {
        assertIs<DmPhotoRefused>(guard.dmPhotoCleared(binding).exceptionOrNull())
        assertIs<DmPhotoRefused>(guard.dmPhotoSealer(binding).exceptionOrNull())
    }

    // The guard.

    @Test
    fun `the exact pair in its canonical DM gets a sealer for that pair`() = runTest {
        stored(dm())

        val sealer = assertNotNull(guard.dmPhotoSealer(binding()).getOrThrow())

        assertTrue(sealer.sealsFor(binding()))
        assertEquals(owner, sealer.sender)
        assertEquals(recipient, sealer.peer)
        assertTrue(guard.dmPhotoCleared(binding()).isSuccess)
    }

    @Test
    fun `a DM with a third member is refused`() = runTest {
        stored(dm(owner, recipient, stranger))
        refused()
    }

    @Test
    fun `a DM of the owner and someone else is refused`() = runTest {
        stored(dm(owner, stranger))
        refused()
    }

    @Test
    fun `a chat id that is not the pair's canonical DM is refused`() = runTest {
        stored(dm())
        refused(binding(chatId = ChatId(ByteArray(32) { 5 })))
    }

    @Test
    fun `a binding with an id missing, as a half-written row reads back, is refused`() = runTest {
        stored(dm())
        refused(DmPhotoBinding(owner, emptyList(), dmId, mustSeal = true, rosterProof = null))
        refused(DmPhotoBinding(emptyList(), recipient, dmId, mustSeal = true, rosterProof = null))
    }

    @Test
    fun `another account signed in, or the owner not ready, is refused`()= runTest {
        stored(dm())
        viewer = otherAccount
        refused()

        viewer = owner
        auth = AuthState.Authenticating
        refused()
    }

    @Test
    fun `an account switch during the chat read is refused`() = runTest {
        stored(dm()) { viewer = otherAccount }
        refused()
    }

    @Test
    fun `a blocked recipient is refused`() = runTest {
        stored(dm())
        blocked = true
        refused()
    }

    @Test
    fun `a plain DM is refused for a photo that must be sealed and allowed for one that need not`() = runTest {
        stored(dm(useE2ee = false))

        assertIs<DmPhotoRefused>(guard.dmPhotoSealer(binding(mustSeal = true)).exceptionOrNull())
        assertNull(guard.dmPhotoSealer(binding(mustSeal = false)).getOrThrow())
    }

    @Test
    fun `a roster proof needs a confirmed roster that lists both`() = runTest {
        stored(dm())
        val proven = binding(rosterProof = groupId)

        group(owner, recipient, readable = false)
        refused(proven)

        group(owner, recipient)
        assertTrue(guard.dmPhotoCleared(proven).isSuccess)

        // Removed since: the confirmed roster no longer lists the recipient.
        rosters.remove(groupId, recipient)
        refused(proven)
    }

    /** Holds the roster read open until the returned gate completes. */
    private fun deferredRoster(): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        coEvery { chatController.getRoster(groupId, any()) } coAnswers {
            gate.await()
            Result.success(RosterPage(listOf(member(owner), member(recipient)), RosterSummary(2, 5), null, hasMore = false))
        }
        return gate
    }

    @Test
    fun `a block that lands while the roster loads is refused`() = runTest {
        stored(dm())
        group(owner, recipient)
        val gate = deferredRoster()
        val cleared = async { guard.dmPhotoCleared(binding(rosterProof = groupId)) }
        val sealer = async { guard.dmPhotoSealer(binding(rosterProof = groupId)) }
        runCurrent()

        blocked = true
        gate.complete(Unit)

        assertIs<DmPhotoRefused>(cleared.await().exceptionOrNull())
        assertIs<DmPhotoRefused>(sealer.await().exceptionOrNull())
    }

    @Test
    fun `a member added to the DM while the roster loads is refused`() = runTest {
        stored(dm())
        group(owner, recipient)
        val gate = deferredRoster()
        val cleared = async { guard.dmPhotoCleared(binding(rosterProof = groupId)) }
        runCurrent()

        stored(dm(owner, recipient, stranger))
        gate.complete(Unit)

        assertIs<DmPhotoRefused>(cleared.await().exceptionOrNull())
    }

    @Test
    fun `an account switch while the roster loads is refused`() = runTest {
        stored(dm())
        group(owner, recipient)
        val gate = deferredRoster()
        val cleared = async { guard.dmPhotoCleared(binding(rosterProof = groupId)) }
        runCurrent()

        viewer = otherAccount
        gate.complete(Unit)

        assertIs<DmPhotoRefused>(cleared.await().exceptionOrNull())
    }

    @Test
    fun `a roster that lists the owner but not the recipient is refused`() = runTest {
        stored(dm())
        group(owner, stranger)
        refused(binding(rosterProof = groupId))
    }

    @Test
    fun `a roster proof that is not a private group is refused`() = runTest {
        stored(dm())
        group(owner, recipient)
        coEvery { chatController.getChat(groupId, any()) } returns Result.success(dm().copy(chatId = groupId))
        refused(binding(rosterProof = groupId))
    }

    @Test
    fun `the sealer refuses to seal once the account has switched`()= runTest {
        stored(dm())
        val sealer = assertNotNull(guard.dmPhotoSealer(binding()).getOrThrow())

        viewer = otherAccount

        assertFailsWith<DmPhotoRefused> { sealer.sealWith(blobId, jpeg) }
    }

    @Test
    fun `an encryption without the guard refuses every first-DM photo`() = runTest {
        assertIs<DmPhotoRefused>(OutgoingEncryption.None.dmPhotoSealer(binding()).exceptionOrNull())
        assertIs<DmPhotoRefused>(OutgoingEncryption.None.dmPhotoCleared(binding()).exceptionOrNull())
    }

    // The upload, with the guard in front of it.

    private val root = tempRoot()
    private var encodeGate: CompletableDeferred<Unit>? = null
    private val encoder = mockk<ChatMediaEncoder> {
        coEvery { encode(any(), any()) } coAnswers {
            encodeGate?.await()
            Result.success(ChatMediaEncoder.Encoded(jpeg, 100, 50))
        }
    }
    private val sealings = ArrayList<ChatMediaSealing?>()
    private val blobs = mockk<BlobStorageCoordinator> {
        every { policy } returns MutableStateFlow(
            UploadPolicy(
                version = "v1",
                ttl = 1.hours,
                mimeTypeConstraints = listOf(MimeTypeConstraints("image/jpeg", 1_000_000, null)),
                encrypted = EncryptedConstraints(1_000_000, null),
            )
        )
        coEvery { awaitChatMediaReady(any()) } returns Result.success(blobId)
        coEvery { storeChatMediaUnfinalized(any(), any(), any(), any(), any()) } coAnswers {
            sealings += secondArg<ChatMediaSealing?>()
            Result.success(blobId)
        }
    }

    private fun TestScope.uploads(outgoing: OutgoingEncryption = guard) = ChatMediaUploads(
        directory = { File(root, "pending-media") },
        encoder = encoder,
        blobs = blobs,
        outgoing = outgoing,
        sourceSize = { 4000 to 3000 },
        blurhashOf = { "HASH" },
        photos = { error("tests stage photos directly") },
        scope = backgroundScope,
        newId = { "chip" },
    )

    private fun ChatMediaUploads.failedRetryable(id: String) =
        assertTrue(assertIs<ChatMediaUploadState.Failed>(current(id)).retryable)

    private fun nothingStored() =
        coVerify(exactly = 0) { blobs.storeChatMediaUnfinalized(any(), any(), any(), any(), any()) }

    @Test
    fun `a bound photo is stored sealed for its DM`() = runTest {
        stored(dm())
        val uploads = uploads()

        val id = uploads.stage(dmId, FakePhoto("1"), dm = binding())
        runCurrent()

        val photo = assertIs<ChatMediaUploadState.Uploaded>(uploads.current(id)).photo
        assertEquals(dmId, photo.sealedFor)
        assertEquals(dmId, sealings.single()?.chatId)
    }

    @Test
    fun `an account switch while the photo encodes stores nothing`() = runTest {
        stored(dm())
        encodeGate = CompletableDeferred()
        val uploads = uploads()
        val id = uploads.stage(dmId, FakePhoto("1"), dm = binding())
        runCurrent()

        viewer = otherAccount
        encodeGate!!.complete(Unit)
        runCurrent()

        uploads.failedRetryable(id)
        nothingStored()
    }

    @Test
    fun `a roster removal while the photo encodes stores nothing`() = runTest {
        stored(dm())
        group(owner, recipient)
        encodeGate = CompletableDeferred()
        val uploads = uploads()
        val id = uploads.stage(dmId, FakePhoto("1"), dm = binding(rosterProof = groupId))
        runCurrent()

        rosters.remove(groupId, recipient)
        encodeGate!!.complete(Unit)
        runCurrent()

        uploads.failedRetryable(id)
        nothingStored()
    }

    @Test
    fun `a sealer made for another pair stores nothing`() = runTest {
        val wrong = object : OutgoingEncryption by OutgoingEncryption.None {
            override suspend fun dmPhotoCleared(binding: DmPhotoBinding) = Result.success(Unit)
            override suspend fun dmPhotoSealer(binding: DmPhotoBinding) =
                Result.success<BlobSealer?>(BlobSealer(dmId, sender = owner, peer = stranger) { _, b -> b })
        }
        val uploads = uploads(wrong)

        val id = uploads.stage(dmId, FakePhoto("1"), dm = binding())
        runCurrent()

        uploads.failedRetryable(id)
        nothingStored()
    }

    @Test
    fun `a photo staged under another chat than its binding stores nothing`() = runTest {
        stored(dm())
        val uploads = uploads()

        val id = uploads.stage(ChatId(ByteArray(32) { 5 }), FakePhoto("1"), dm = binding())
        runCurrent()

        assertIs<ChatMediaUploadState.Failed>(uploads.current(id))
        nothingStored()
    }

    @Test
    fun `a restored chip waits for its roster proof and stores once it holds`() = runTest {
        stored(dm())
        group(owner, recipient, readable = false)
        File(root, "pending-media").mkdirs()
        File(root, "pending-media/old.jpg").writeBytes(jpeg)
        val uploads = uploads()
        uploads.restore("old", dmId, "old.jpg", 100, 50, null, stored = null, dm = binding(rosterProof = groupId))

        // After a restart nothing is confirmed, and the roster can't be read.
        uploads.retry("old")
        runCurrent()
        uploads.failedRetryable("old")
        nothingStored()

        // The manual retry after the roster reads back with both.
        group(owner, recipient)
        uploads.retry("old")
        runCurrent()

        assertEquals(dmId, assertIs<ChatMediaUploadState.Uploaded>(uploads.current("old")).photo.sealedFor)
    }

    @Test
    fun `a restored chip retried under another account stores nothing`() = runTest {
        stored(dm())
        File(root, "pending-media").mkdirs()
        File(root, "pending-media/old.jpg").writeBytes(jpeg)
        val uploads = uploads()
        uploads.restore("old", dmId, "old.jpg", 100, 50, null, stored = null, dm = binding())
        viewer = otherAccount

        uploads.retry("old")
        runCurrent()

        uploads.failedRetryable("old")
        nothingStored()
    }
}
