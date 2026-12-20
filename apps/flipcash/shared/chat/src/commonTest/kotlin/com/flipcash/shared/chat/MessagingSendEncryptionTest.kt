package com.flipcash.shared.chat

import com.flipcash.shared.chat.internal.ChatIdGenerator
import com.flipcash.app.persistence.sources.BlockedUserDataSource
import com.flipcash.app.persistence.entities.ChatMetadataEntity
import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.app.persistence.sources.PendingMessage
import com.flipcash.services.chat.ChatContentCrypto
import com.flipcash.services.chat.ChatKeySource
import com.flipcash.services.chat.E2eePolicy
import com.flipcash.services.chat.FakeChatCipher
import com.flipcash.services.chat.GroupContentCrypto
import com.flipcash.services.chat.GroupKeySource
import com.flipcash.services.chat.OpenedBlob
import com.flipcash.services.chat.MessageEncryption
import com.flipcash.services.chat.OpenedContent
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.models.GetChatError
import com.flipcash.services.models.SendMessageError
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.BlobMetadata
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ImageMetadata
import com.flipcash.services.models.chat.MediaItem
import com.flipcash.services.models.chat.MediaItemRendition
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.ClientMessageId
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.WidgetContent
import com.flipcash.services.user.UserManager
import com.flipcash.app.core.backup.MessageSendObserver
import com.flipcash.shared.chat.internal.DmOutgoingEncryption
import com.flipcash.shared.chat.internal.sealing
import com.flipcash.shared.chat.internal.delegates.MessagingDelegate
import com.getcode.chatcipher.ChatEncryptionPolicy
import com.getcode.ed25519kmp.KeyPair
import com.getcode.opencode.model.core.ID
import com.getcode.utils.hexEncodedString
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Instant

/**
 * The send side of end-to-end encrypted DMs: what goes on the wire, what is stored, and what
 * happens when sealing can't be done.
 */
class MessagingSendEncryptionTest {

    private val chatId = ChatId(ByteArray(32) { 3 })
    private val selfId: ID = List(16) { 1 }
    private val peerId: ID = List(16) { 2 }
    private val flipcashId: ID = ChatEncryptionPolicy.FLIPCASH_USER_ID.toList()
    private val clientMessageId = ClientMessageId(ByteArray(16) { 9 })

    private val selfKeys = KeyPair(publicKey = ByteArray(32) { 11 }, privateKey = ByteArray(64) { 12 })
    private val peerKeys = KeyPair(publicKey = ByteArray(32) { 21 }, privateKey = ByteArray(64) { 22 })

    private class Keys(private val own: KeyPair, private val peerPk: ByteArray) : ChatKeySource {
        var peerFails: Throwable? = null
        override fun ownKeyPair() = own
        override suspend fun peerPublicKey(userId: ID) =
            peerFails?.let { Result.failure<ByteArray>(it) } ?: Result.success(peerPk)
    }

    private val keys = Keys(selfKeys, peerKeys.publicKey)
    private val peerCrypto = ChatContentCrypto(FakeChatCipher, Keys(peerKeys, selfKeys.publicKey))

    private val groupKey = ByteArray(32) { 5 }
    private var groupKeyResult: Result<ByteArray> = Result.success(groupKey)
    private val groupCrypto = GroupContentCrypto(FakeChatCipher, GroupKeySource { groupKeyResult })

    private val controller = mockk<ChatMessagingController>(relaxed = true)
    private val chatController = mockk<ChatController>(relaxed = true)
    private val blockedUsers = mockk<BlockedUserDataSource> {
        every { observeIsBlocked(any()) } returns flowOf(false)
    }
    private val messages = mockk<ChatMessageDataSource>(relaxed = true)
    private val metadata = mockk<ChatMetadataDataSource>(relaxed = true)
    private val members = mockk<ChatMemberDataSource>(relaxed = true)
    private val userManager = mockk<UserManager>(relaxed = true).also {
        every { it.accountId } returns selfId
    }

    private fun chat(
        type: ChatType = ChatType.CONTACT_DM,
        useE2ee: Boolean = true,
        peer: ID = peerId,
        isPrivate: Boolean = false,
    ) =
        ChatMetadata(
            chatId = chatId,
            type = type,
            members = listOf(member(selfId), member(peer)),
            lastMessage = null,
            lastActivity = Instant.fromEpochSeconds(0),
            useE2ee = useE2ee,
            isPrivate = isPrivate,
        )

    private fun member(id: ID) = ChatMember(userId = id, userProfile = UserProfile.Empty, pointers = emptyList())

    private fun storedChat(chat: ChatMetadata?) {
        val entity = chat?.let { mockk<ChatMetadataEntity>() }
        every { metadata.observeById(chatId) } returns flowOf(entity)
        coEvery { members.getMembersForChat(chatId) } returns chat?.members.orEmpty()
        if (chat != null) every { metadata.toMetadata(any(), any(), any()) } returns chat
    }

    private fun serverCopy(content: List<MessageContent>, messageId: Long = 10) = ChatMessage(
        messageId = messageId,
        senderId = selfId,
        content = content,
        timestamp = Instant.fromEpochSeconds(2_000),
        unreadSeq = 0,
        eventSequence = 5,
        isFromSelf = true,
    )

    private class CountingObserver(var failWith: Throwable? = null) : MessageSendObserver {
        var accepted = 0
        override suspend fun messageAccepted() {
            accepted++
            failWith?.let { throw it }
        }
    }

    private val observer = CountingObserver()

    private val delegate by lazy {
        MessagingDelegate(
            chatController = chatController,
            messagingController = controller,
            metadataDataSource = metadata,
            messageDataSource = messages,
            memberDataSource = members,
            notifications = mockk(relaxed = true),
            userManager = userManager,
            stateHolder = mockk(relaxed = true),
            analytics = mockk(relaxed = true),
            senderResolver = mockk(relaxed = true),
            sendObserver = observer,
            outgoing = DmOutgoingEncryption(
                policy = E2eePolicy(),
                crypto = ChatContentCrypto(FakeChatCipher, keys),
                userManager = userManager,
                chatController = chatController,
                metadataDataSource = metadata,
                memberDataSource = members,
                groupCrypto = groupCrypto,
                groupRosters = GroupRosters(chatController),
                blockedUsers = blockedUsers,
                chatIdGenerator = ChatIdGenerator(),
            ),
        )
    }

    /** Captures what the send put on the wire and answers with the server's copy of it. */
    private fun answerSends(): MutableList<List<MessageContent>> {
        val wires = mutableListOf<List<MessageContent>>()
        coEvery { messages.insertPending(chatId, any(), selfId) } answers {
            PendingMessage(serverCopy(secondArg()), clientMessageId)
        }
        coEvery { messages.retryPending(chatId, any()) } returns clientMessageId
        coEvery { controller.sendMessage(chatId, any(), any()) } answers {
            wires += secondArg<List<MessageContent>>()
            Result.success(serverCopy(secondArg()))
        }
        return wires
    }

    private suspend fun openAsPeer(wire: List<MessageContent>): MessageContent {
        val sealed = assertIs<MessageContent.Encrypted>(wire.single())
        val opened = peerCrypto.open(chatId, selfId = peerId, peerId = selfId, senderId = selfId, encrypted = sealed)
        return assertIs<OpenedContent.Plaintext>(opened).content
    }

    @Test
    fun `text in an encrypted DM goes out sealed and is stored as the plaintext`() = runTest {
        storedChat(chat())
        val wires = answerSends()

        delegate.sendMessage(chatId, "hello", replyToMessageId = null).getOrThrow()

        assertEquals(MessageContent.Text("hello"), openAsPeer(wires.single()))
        coVerify { messages.insertPending(chatId, listOf(MessageContent.Text("hello")), selfId) }
        val stored = slot<ChatMessage>()
        coVerify { messages.confirmPending(chatId, clientMessageId, capture(stored)) }
        assertEquals(listOf(MessageContent.Text("hello")), stored.captured.content)
        assertEquals(MessageEncryption.Decrypted(wires.single().single() as MessageContent.Encrypted), stored.captured.encryption)
    }

    @Test
    fun `B3 - a send the server accepts is reported to the observer`() = runTest {
        storedChat(chat())
        answerSends()

        delegate.sendMessage(chatId, "hello", replyToMessageId = null).getOrThrow()

        assertEquals(1, observer.accepted)
    }

    @Test
    fun `B3 - a send the server refuses is not reported to the observer`() = runTest {
        storedChat(chat())
        answerSends()
        coEvery { controller.sendMessage(chatId, any(), any()) } returns Result.failure(IllegalStateException("offline"))

        delegate.sendMessage(chatId, "hello", replyToMessageId = null)

        assertEquals(0, observer.accepted)
    }

    @Test
    fun `B3 - an observer that throws does not fail an accepted send`() = runTest {
        storedChat(chat())
        answerSends()
        observer.failWith = IllegalStateException("store unavailable")

        delegate.sendMessage(chatId, "hello", replyToMessageId = null).getOrThrow()

        assertEquals(1, observer.accepted)
    }

    @Test
    fun `a reply is sealed whole, quote id and all`() = runTest {
        storedChat(chat())
        val wires = answerSends()

        delegate.sendMessage(chatId, "yes", replyToMessageId = 4).getOrThrow()

        assertEquals(
            MessageContent.Reply(repliedMessageId = 4, content = listOf(MessageContent.Text("yes"))),
            openAsPeer(wires.single()),
        )
    }

    private val photo = MessageContent.Media(
        items = listOf(
            MediaItem(
                listOf(
                    MediaItemRendition(
                        role = MediaItemRendition.Role.ORIGINAL,
                        blobId = BlobId(ByteArray(16) { it.toByte() }),
                        blob = BlobMetadata(
                            mimeType = "image/jpeg",
                            sizeBytes = 10,
                            downloadUrl = "",
                            image = ImageMetadata(width = 4, height = 3, blurhash = ""),
                        ),
                    )
                )
            )
        ),
        caption = null,
    )

    private fun outgoing() = DmOutgoingEncryption(
        policy = E2eePolicy(),
        crypto = ChatContentCrypto(FakeChatCipher, keys),
        userManager = userManager,
        chatController = chatController,
        metadataDataSource = metadata,
        memberDataSource = members,
        groupCrypto = groupCrypto,
        groupRosters = GroupRosters(chatController),
        blockedUsers = blockedUsers,
        chatIdGenerator = ChatIdGenerator(),
    )

    @Test
    fun `a photo sealed for this chat goes out sealed`() = runTest {
        storedChat(chat())

        val result = outgoing().prepare(chatId, listOf(photo), blobSealedFor = chatId).getOrThrow()

        assertEquals(true, result.isSealed)
        assertEquals(photo, openAsPeer(result.wire))
    }

    @Test
    fun `a plain photo is refused in an encrypted chat`() = runTest {
        storedChat(chat())

        assertEquals(true, outgoing().prepare(chatId, listOf(photo), blobSealedFor = null).isFailure)
    }

    @Test
    fun `a sealed photo is refused in a chat that does not encrypt, or sealed for another chat`() = runTest {
        storedChat(chat(useE2ee = false))
        assertEquals(true, outgoing().prepare(chatId, listOf(photo), blobSealedFor = chatId).isFailure)

        storedChat(chat())
        val other = ChatId(ByteArray(32) { 4 })
        assertEquals(true, outgoing().prepare(chatId, listOf(photo), blobSealedFor = other).isFailure)
    }

    @Test
    fun `a plain photo goes out plain in a chat that does not encrypt`() = runTest {
        storedChat(chat(useE2ee = false))

        val result = outgoing().prepare(chatId, listOf(photo), blobSealedFor = null).getOrThrow()

        assertEquals(false, result.isSealed)
    }

    @Test
    fun `a DM without the flag goes out in plaintext`() = runTest {
        storedChat(chat(useE2ee = false))
        val wires = answerSends()

        delegate.sendMessage(chatId, "hello", replyToMessageId = null).getOrThrow()

        assertEquals(listOf(MessageContent.Text("hello")), wires.single())
        val stored = slot<ChatMessage>()
        coVerify { messages.confirmPending(chatId, clientMessageId, capture(stored)) }
        assertEquals(null, stored.captured.encryption)
    }

    @Test
    fun `the flipcash chat never encrypts`() = runTest {
        storedChat(chat(peer = flipcashId))
        val wires = answerSends()

        delegate.sendMessage(chatId, "hello", replyToMessageId = null).getOrThrow()

        assertEquals(listOf(MessageContent.Text("hello")), wires.single())
    }

    @Test
    fun `a group never encrypts`() = runTest {
        storedChat(chat(type = ChatType.GROUP))
        val wires = answerSends()

        delegate.sendMessage(chatId, "hello", replyToMessageId = null).getOrThrow()

        assertEquals(listOf(MessageContent.Text("hello")), wires.single())
    }

    @Test
    fun `a chat that isn't stored is read from the server`() = runTest {
        storedChat(null)
        coEvery { chatController.getChat(chatId, any()) } returns Result.success(chat())
        val wires = answerSends()

        delegate.sendMessage(chatId, "hello", replyToMessageId = null).getOrThrow()

        assertEquals(MessageContent.Text("hello"), openAsPeer(wires.single()))
    }

    @Test
    fun `a chat that can't be read fails the send instead of sending plaintext`() = runTest {
        storedChat(null)
        coEvery { chatController.getChat(chatId, any()) } returns Result.failure(GetChatError.Other())
        answerSends()

        val result = delegate.sendMessage(chatId, "hello", replyToMessageId = null)

        assertEquals(true, result.isFailure)
        coVerify(exactly = 0) { controller.sendMessage(any(), any(), any()) }
        coVerify { messages.failPending(chatId, clientMessageId) }
    }

    @Test
    fun `a failed key fetch fails the send so it can be retried`() = runTest {
        storedChat(chat())
        keys.peerFails = IOException("offline")
        answerSends()

        val result = delegate.sendMessage(chatId, "hello", replyToMessageId = null)

        assertIs<IOException>(result.exceptionOrNull())
        coVerify(exactly = 0) { controller.sendMessage(any(), any(), any()) }
        coVerify { messages.failPending(chatId, clientMessageId) }
    }

    @Test
    fun `a payment request widget in an encrypted DM goes out sealed`() = runTest {
        storedChat(chat())
        val wires = answerSends()

        delegate.sendPaymentRequest(chatId, requestId = List(16) { 4 }).getOrThrow()

        assertEquals(1, wires.size)
        assertIs<MessageContent.Encrypted>(wires.single().single())
        assertIs<MessageContent.Widget>(openAsPeer(wires.single()))
    }

    @Test
    fun `a payment request widget in an encrypted DM is never sent plain when sealing fails`() = runTest {
        storedChat(chat())
        keys.peerFails = IOException("offline")
        val wires = answerSends()

        val result = delegate.sendPaymentRequest(chatId, requestId = List(16) { 4 })

        assertEquals(true, result.isFailure)
        assertEquals(emptyList(), wires.filter { wire -> wire.none { it is MessageContent.Encrypted } })
        coVerify(exactly = 0) { controller.sendMessage(chatId, match { wire -> wire.none { it is MessageContent.Encrypted } }, any()) }
    }

    @Test
    fun `a payment request widget in a DM that does not encrypt is never sent plain`() = runTest {
        for (type in listOf(ChatType.CONTACT_DM, ChatType.TIP_DM)) {
            storedChat(chat(type = type, useE2ee = false))
            val wires = answerSends()

            val result = delegate.sendPaymentRequest(chatId, requestId = List(16) { 4 })

            assertIs<PaymentRequestNotSent>(result.exceptionOrNull(), "type=$type")
            assertEquals(emptyList(), wires, "type=$type")
        }
        coVerify(exactly = 0) { controller.sendMessage(chatId, any(), any()) }
    }

    @Test
    fun `retrying a payment request widget in a DM that does not encrypt fails and sends nothing plain`() = runTest {
        storedChat(chat(type = ChatType.TIP_DM, useE2ee = false))
        val wires = answerSends()
        val widget = listOf(MessageContent.Widget(WidgetContent.PaymentRequest(List(16) { 4 })))

        val result = delegate.retryMessage(chatId, "09", widget)

        assertEquals(true, result.isFailure)
        assertEquals(emptyList(), wires)
        coVerify(exactly = 0) { controller.sendMessage(chatId, any(), any()) }
        coVerify { messages.failPending(chatId, clientMessageId) }
    }

    @Test
    fun `EncryptionNotAllowed fails the send so it can be retried`() = runTest {
        storedChat(chat())
        answerSends()
        coEvery { controller.sendMessage(chatId, any(), any()) } returns
            Result.failure(SendMessageError.EncryptionNotAllowed())

        val result = delegate.sendMessage(chatId, "hello", replyToMessageId = null)

        assertIs<SendMessageError.EncryptionNotAllowed>(result.exceptionOrNull())
        coVerify { messages.failPending(chatId, clientMessageId) }
    }

    @Test
    fun `Denied settles the send without a retry`() = runTest {
        storedChat(chat())
        answerSends()
        coEvery { controller.sendMessage(chatId, any(), any()) } returns
            Result.failure(SendMessageError.Denied())
        coEvery { chatController.getChat(chatId, any()) } returns Result.failure(GetChatError.Other())

        val result = delegate.sendMessage(chatId, "hello", replyToMessageId = null)

        assertIs<SendMessageError.Denied>(result.exceptionOrNull())
        coVerify { messages.denyPending(chatId, clientMessageId) }
        coVerify(exactly = 0) { messages.failPending(any(), any()) }
    }

    @Test
    fun `a first message sent as retryable settles Denied as failed, so its row offers a retry`() = runTest {
        storedChat(chat())
        answerSends()
        coEvery { controller.sendMessage(chatId, any(), any()) } returns
            Result.failure(SendMessageError.Denied())
        coEvery { chatController.getChat(chatId, any()) } returns Result.failure(GetChatError.Other())

        val result = delegate.sendMessage(chatId, "hello", replyToMessageId = null, retryableIfDenied = true)

        assertIs<SendMessageError.Denied>(result.exceptionOrNull())
        coVerify { messages.failPending(chatId, clientMessageId) }
        coVerify(exactly = 0) { messages.denyPending(any(), any()) }
    }

    @Test
    fun `Denied re-reads the chat so its rules can hide the composer`() = runTest {
        val stored = chat()
        storedChat(stored)
        answerSends()
        coEvery { controller.sendMessage(chatId, any(), any()) } returns Result.failure(SendMessageError.Denied())
        coEvery { chatController.getChat(chatId, any()) } returns Result.success(stored)

        delegate.sendMessage(chatId, "hello", replyToMessageId = null)

        coVerify { metadata.upsertKeepingMembership(stored) }
        coVerify(exactly = 0) { metadata.upsert(any<ChatMetadata>()) }
        coVerify { members.upsert(chatId, stored.members) }
    }

    @Test
    fun `a failed re-read leaves the denial in place`() = runTest {
        storedChat(chat())
        answerSends()
        coEvery { controller.sendMessage(chatId, any(), any()) } returns Result.failure(SendMessageError.Denied())
        coEvery { chatController.getChat(chatId, any()) } returns Result.failure(GetChatError.Other())

        val result = delegate.sendMessage(chatId, "hello", replyToMessageId = null)

        assertIs<SendMessageError.Denied>(result.exceptionOrNull())
        coVerify { messages.denyPending(chatId, clientMessageId) }
        coVerify(exactly = 0) { metadata.upsertKeepingMembership(any()) }
    }

    @Test
    fun `EncryptionNotAllowed does not re-read the chat`() = runTest {
        storedChat(chat())
        answerSends()
        coEvery { controller.sendMessage(chatId, any(), any()) } returns
            Result.failure(SendMessageError.EncryptionNotAllowed())

        delegate.sendMessage(chatId, "hello", replyToMessageId = null)

        coVerify(exactly = 0) { metadata.upsertKeepingMembership(any()) }
    }

    @Test
    fun `a retry seals the stored plaintext again`() = runTest {
        storedChat(chat())
        val wires = answerSends()

        delegate.retryMessage(chatId, "09", listOf(MessageContent.Text("again"))).getOrThrow()

        assertEquals(MessageContent.Text("again"), openAsPeer(wires.single()))
        val stored = slot<ChatMessage>()
        coVerify { messages.confirmPending(chatId, clientMessageId, capture(stored)) }
        assertEquals(listOf(MessageContent.Text("again")), stored.captured.content)
    }

    private fun answerEdits(original: ChatMessage): MutableList<List<MessageContent>> {
        val wires = mutableListOf<List<MessageContent>>()
        coEvery { messages.getMessage(chatId, original.messageId) } returns original
        coEvery { controller.editMessage(chatId, original.messageId, any(), original.eventSequence) } answers {
            wires += thirdArg<List<MessageContent>>()
            Result.success(original.copy(content = thirdArg(), eventSequence = original.eventSequence + 1))
        }
        return wires
    }

    @Test
    fun `an encrypted message stays encrypted when edited after the chat stops encrypting`() = runTest {
        storedChat(chat(useE2ee = false))
        val original = serverCopy(listOf(MessageContent.Text("before")))
            .copy(encryption = MessageEncryption.Decrypted(MessageContent.Encrypted(1, ByteArray(24), ByteArray(8))))
        val wires = answerEdits(original)

        delegate.editMessage(chatId, original.messageId, "after").getOrThrow()

        assertEquals(MessageContent.Text("after"), openAsPeer(wires.single()))
        val stored = slot<List<ChatMessage>>()
        coVerify { messages.upsert(chatId, capture(stored)) }
        assertEquals(listOf(MessageContent.Text("after")), stored.captured.single().content)
        assertEquals(MessageEncryption.Decrypted(wires.single().single() as MessageContent.Encrypted), stored.captured.single().encryption)
    }

    @Test
    fun `a plaintext message is encrypted when edited in a chat that now encrypts`() = runTest {
        storedChat(chat())
        val original = serverCopy(listOf(MessageContent.Text("before")))
        val wires = answerEdits(original)

        delegate.editMessage(chatId, original.messageId, "after").getOrThrow()

        assertEquals(MessageContent.Text("after"), openAsPeer(wires.single()))
    }

    @Test
    fun `a sealed photo's caption edit goes out sealed with the same photo`() = runTest {
        storedChat(chat())
        val original = serverCopy(listOf(photo.copy(caption = MessageContent.Text("before"))))
            .copy(encryption = MessageEncryption.Decrypted(MessageContent.Encrypted(1, ByteArray(24), ByteArray(8))))
        val wires = answerEdits(original)

        delegate.editMessage(chatId, original.messageId, "after").getOrThrow()

        assertEquals(photo.copy(caption = MessageContent.Text("after")), openAsPeer(wires.single()))
    }

    @Test
    fun `an edit that can't be sealed is not sent and its overlay comes down`() = runTest {
        storedChat(chat())
        keys.peerFails = IOException("offline")
        val original = serverCopy(listOf(MessageContent.Text("before")))
        answerEdits(original)

        val result = delegate.editMessage(chatId, original.messageId, "after")

        assertIs<IOException>(result.exceptionOrNull())
        coVerify(exactly = 0) { controller.editMessage(any(), any(), any(), any()) }
        assertEquals(emptyMap(), delegate.observePendingMutations(chatId).first())
    }

    private fun privateGroup() = chat(type = ChatType.GROUP, isPrivate = true)

    private suspend fun openAsGroupMember(wire: List<MessageContent>): MessageContent {
        val sealed = assertIs<MessageContent.Encrypted>(wire.single())
        assertEquals(GroupContentCrypto.SCHEME_CHAT_KEY_XCHACHA20POLY1305, sealed.scheme)
        return assertIs<OpenedContent.Plaintext>(groupCrypto.open(chatId, selfId, sealed)).content
    }

    @Test
    fun `text in a private group goes out sealed under the group key`() = runTest {
        storedChat(privateGroup())
        val wires = answerSends()

        delegate.sendMessage(chatId, "hello group", replyToMessageId = null).getOrThrow()

        assertEquals(MessageContent.Text("hello group"), openAsGroupMember(wires.single()))
        val stored = slot<ChatMessage>()
        coVerify { messages.confirmPending(chatId, clientMessageId, capture(stored)) }
        assertEquals(listOf(MessageContent.Text("hello group")), stored.captured.content)
    }

    @Test
    fun `a photo in a private group goes out sealed under the group key`() = runTest {
        storedChat(privateGroup())

        val result = outgoing().prepare(chatId, listOf(photo), blobSealedFor = chatId).getOrThrow()

        assertEquals(true, result.isSealed)
        assertEquals(photo, openAsGroupMember(result.wire))
    }

    @Test
    fun `a private group's photo bytes are sealed under the group key`() = runTest {
        storedChat(privateGroup())
        val blobId = BlobId(ByteArray(16) { 7 })
        val bytes = byteArrayOf(1, 2, 3)

        val sealer = checkNotNull(outgoing().blobSealer(chatId).getOrThrow())
        val sealed = sealer.sealing(bytes).seal(blobId)

        val opened = groupCrypto.openBlob(chatId, selfId, blobId.bytes, bytes.size.toLong(), sealed)
        assertEquals(bytes.toList(), assertIs<OpenedBlob.Plaintext>(opened).bytes.toList())
    }

    @Test
    fun `a private group send without the group key fails so it can be retried`() = runTest {
        storedChat(privateGroup())
        groupKeyResult = Result.failure(IOException("offline"))
        answerSends()

        assertEquals(true, delegate.sendMessage(chatId, "hello group", replyToMessageId = null).isFailure)
        coVerify(exactly = 0) { controller.sendMessage(chatId, any(), any()) }
    }

    @Test
    fun `a payment request message that keeps failing is retried on its row, then names it`() = runTest {
        storedChat(privateGroup())
        answerSends()
        coEvery { controller.sendMessage(chatId, any(), any()) } returns Result.failure(IOException("offline"))

        val result = delegate.sendPaymentRequest(chatId, requestId = List(16) { 4 })

        // The first send and two retries, all on the same pending row; Create is not this layer's.
        coVerify(exactly = 3) { controller.sendMessage(chatId, any(), any()) }
        coVerify(exactly = 2) { messages.retryPending(chatId, any()) }
        coVerify(exactly = 1) { messages.insertPending(chatId, any(), selfId) }
        assertIs<PaymentRequestNotSent>(result.exceptionOrNull())
    }

    @Test
    fun `a payment request message that goes through on a retry succeeds`() = runTest {
        storedChat(privateGroup())
        answerSends()
        var calls = 0
        coEvery { controller.sendMessage(chatId, any(), any()) } answers {
            if (++calls == 1) Result.failure(IOException("offline")) else Result.success(serverCopy(secondArg()))
        }

        assertEquals(true, delegate.sendPaymentRequest(chatId, requestId = List(16) { 4 }).isSuccess)
        assertEquals(2, calls)
    }

    /**
     * The server matches its copy of a send to the pending row by the client id, and dedupes a
     * re-send on it. A retry under a new id would land as a second message beside the first.
     */
    private fun captureSentClientIds(failFirst: Int): MutableList<ClientMessageId> {
        val sent = mutableListOf<ClientMessageId>()
        coEvery { messages.insertPending(chatId, any(), selfId) } answers {
            PendingMessage(serverCopy(secondArg()), clientMessageId)
        }
        coEvery { messages.retryPending(chatId, any()) } answers {
            ClientMessageId(secondArg<String>().chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        }
        coEvery { controller.sendMessage(chatId, any(), any()) } answers {
            sent += thirdArg<ClientMessageId>()
            if (sent.size <= failFirst) Result.failure(IOException("offline")) else Result.success(serverCopy(secondArg()))
        }
        return sent
    }

    @Test
    fun `retrying a failed text sends it under the client id of its first attempt`() = runTest {
        storedChat(chat(useE2ee = false))
        val sent = captureSentClientIds(failFirst = 1)

        assertEquals(true, delegate.sendMessage(chatId, "hello", replyToMessageId = null).isFailure)
        val rowHex = clientMessageId.bytes.toList().hexEncodedString()
        delegate.retryMessage(chatId, rowHex, listOf(MessageContent.Text("hello"))).getOrThrow()

        assertEquals(listOf(clientMessageId, clientMessageId), sent)
    }

    @Test
    fun `each automatic retry of a payment request message reuses its client id`() = runTest {
        storedChat(privateGroup())
        val sent = captureSentClientIds(failFirst = 2)

        delegate.sendPaymentRequest(chatId, requestId = List(16) { 4 }).getOrThrow()

        assertEquals(List(3) { clientMessageId }, sent)
    }

    @Test
    fun `canSealDm is true only when encryption policy is on and the peer key resolves`() = runTest {
        storedChat(chat(type = ChatType.TIP_DM, useE2ee = true))
        assertEquals(true, delegate.canSealDm(chatId))

        keys.peerFails = IOException("key fetch failed")
        val freshCrypto = ChatContentCrypto(FakeChatCipher, keys)
        val failingOutgoing = DmOutgoingEncryption(
            policy = E2eePolicy(),
            crypto = freshCrypto,
            userManager = userManager,
            chatController = chatController,
            metadataDataSource = metadata,
            memberDataSource = members,
            groupCrypto = groupCrypto,
            groupRosters = GroupRosters(chatController),
            blockedUsers = blockedUsers,
            chatIdGenerator = ChatIdGenerator(),
        )
        assertEquals(false, failingOutgoing.canSealDm(chatId))

        storedChat(chat(type = ChatType.TIP_DM, useE2ee = false))
        assertEquals(false, delegate.canSealDm(chatId))
    }
}
