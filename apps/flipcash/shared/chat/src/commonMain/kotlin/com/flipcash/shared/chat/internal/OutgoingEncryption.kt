package com.flipcash.shared.chat.internal

import com.flipcash.app.persistence.sources.BlockedUserDataSource
import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.services.chat.ChatContentCrypto
import com.flipcash.services.chat.carriesMedia
import com.flipcash.services.chat.checkBlobSealing
import com.flipcash.services.chat.E2eePolicy
import com.flipcash.services.chat.GroupContentCrypto
import com.flipcash.services.chat.MessageEncryption
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.WidgetContent
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.GroupRosters
import com.flipcash.shared.chat.media.DmPhotoBinding
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * Decides what goes on the wire for a message the viewer sends or edits, and seals it when
 * [E2eePolicy] says so.
 *
 * The local copy of an outgoing message is always its plaintext; only the request carries
 * ciphertext. [Outgoing.echo] puts the plaintext back into the server's reply, so the stored row
 * never has to be decrypted from the viewer's own send.
 */
interface OutgoingEncryption {

    /**
     * What to send in [chatId] for [content].
     *
     * [wasEncrypted] is for an edit: an encrypted message is never rewritten in plaintext, even if
     * the chat has since stopped encrypting.
     *
     * Fails when the chat can't be read, since a chat that should be encrypted would otherwise go
     * out in plaintext, and when sealing fails. Either way the send is failed and can be retried.
     *
     * [blobSealedFor] is the chat a photo in [content] was sealed for, or null if it was uploaded
     * plain. A photo whose sealing doesn't match the chat's, see [checkBlobSealing], fails the send.
     */
    suspend fun prepare(
        chatId: ChatId,
        content: List<MessageContent>,
        wasEncrypted: Boolean = false,
        blobSealedFor: ChatId? = null,
    ): Result<Outgoing>

    /**
     * How photos bound for [chatId] are uploaded: a [BlobSealer] if the chat encrypts, null if they
     * go up plain. Fails when the chat can't be read, since guessing "plain" for a chat that
     * encrypts would hand the photo to the server.
     *
     * [BlobSealer.chatId] is what [prepare] expects as `blobSealedFor` when the message is posted.
     */
    suspend fun blobSealer(chatId: ChatId): Result<BlobSealer?>

    /**
     * How the first-DM photo bound by [binding] is uploaded, after [dmPhotoCleared] passes for it: a
     * [BlobSealer] for exactly [DmPhotoBinding.owner] to [DmPhotoBinding.recipient] in
     * [DmPhotoBinding.chatId], or null when the chat is plain and the binding allows that. Fails
     * when the binding no longer holds, and when it must be sealed and the chat is plain.
     */
    suspend fun dmPhotoSealer(binding: DmPhotoBinding): Result<BlobSealer?> =
        Result.failure(DmPhotoRefused("No first-DM photo guard"))

    /**
     * Whether the first-DM photo bound by [binding] may still be uploaded or posted: the signed-in
     * account is the owner, the chat is the canonical DM of exactly the owner and the recipient,
     * the recipient is not blocked locally, and, with [DmPhotoBinding.rosterProof], that group's
     * confirmed roster lists both. Anything it can't read is a refusal.
     */
    suspend fun dmPhotoCleared(binding: DmPhotoBinding): Result<Unit> =
        Result.failure(DmPhotoRefused("No first-DM photo guard"))

    /** Whether a DM payment request widget in [chatId] can be sealed right now (policy + peer key). */
    suspend fun canSealDm(chatId: ChatId): Boolean = false

    /** Sends everything in plaintext. What a delegate built without one -- a unit test -- is given. */
    object None : OutgoingEncryption {
        override suspend fun prepare(
            chatId: ChatId,
            content: List<MessageContent>,
            wasEncrypted: Boolean,
            blobSealedFor: ChatId?,
        ): Result<Outgoing> = Result.success(Outgoing(plaintext = content, wire = content, isSealed = false))

        override suspend fun blobSealer(chatId: ChatId): Result<BlobSealer?> = Result.success(null)
    }
}

/**
 * Seals a photo's bytes for [chatId] under the blob id the upload reserved. The Android upload path
 * turns [sealWith] into a `ChatMediaSealing` with `sealing`.
 */
class BlobSealer(
    val chatId: ChatId,
    /** The account that seals, when the sealer was made for one DM pair; null otherwise. */
    val sender: ID? = null,
    /** The one member the bytes are sealed to, when the sealer was made for one DM pair. */
    val peer: ID? = null,
    internal val sealWith: suspend (blobId: BlobId, plaintext: ByteArray) -> ByteArray,
) {
    /** Whether this seals for exactly [binding]'s chat, from its owner to its recipient. */
    fun sealsFor(binding: DmPhotoBinding): Boolean =
        chatId == binding.chatId && sender == binding.owner && peer == binding.recipient
}

/** A first-DM photo that may not be uploaded or posted, and why. */
class DmPhotoRefused(reason: String) : IllegalStateException(reason)

data class Outgoing(
    val plaintext: List<MessageContent>,
    val wire: List<MessageContent>,
    val isSealed: Boolean,
) {

    /** The server's copy of this message as it should be stored: with the plaintext it was sent from. */
    fun echo(serverMessage: ChatMessage): ChatMessage =
        when (val sealed = wire.singleOrNull()) {
            is MessageContent.Encrypted if isSealed -> serverMessage.copy(
                content = plaintext,
                encryption = MessageEncryption.Decrypted(sealed),
            )
            else -> serverMessage
        }
}

internal class DmOutgoingEncryption @Inject constructor(
    private val policy: E2eePolicy,
    private val crypto: ChatContentCrypto,
    private val userManager: UserManager,
    private val chatController: ChatController,
    private val metadataDataSource: ChatMetadataDataSource,
    private val memberDataSource: ChatMemberDataSource,
    private val groupCrypto: GroupContentCrypto,
    private val groupRosters: GroupRosters,
    private val blockedUsers: BlockedUserDataSource,
    private val chatIdGenerator: ChatIdGenerator,
) : OutgoingEncryption {

    override suspend fun prepare(
        chatId: ChatId,
        content: List<MessageContent>,
        wasEncrypted: Boolean,
        blobSealedFor: ChatId?,
    ): Result<Outgoing> {
        val chat = chat(chatId)
            ?: return Result.failure(IllegalStateException("Can't tell whether $chatId encrypts"))
        val seals = wasEncrypted || policy.shouldEncrypt(chat)
        if (content.any { it.carriesMedia() }) {
            checkBlobSealing(blobSealedFor, chatId, seals).onFailure { return Result.failure(it) }
        }
        if (!seals) {
            // A DM's payment request widget names a request between two people. It is never sent in
            // plaintext, even in a chat the policy doesn't encrypt, so the send fails and the row
            // offers a retry.
            if (chat.isDm() && content.any { it.isPaymentRequestWidget() }) {
                return Result.failure(
                    IllegalStateException("A payment request in $chatId can't go out unsealed"),
                )
            }
            return Result.success(Outgoing(plaintext = content, wire = content, isSealed = false))
        }

        val selfId = userManager.accountId
            ?: return Result.failure(IllegalStateException("No account to encrypt from"))
        // A sealed message is one Text, one photo, one Reply around either, or one payment request
        // widget. Anything else can't be sealed, and sending it in plaintext would break the
        // chat's promise.
        val single = content.singleOrNull()
            ?: return Result.failure(IllegalArgumentException("Can't encrypt ${content.size} content items"))

        val sealed = if (chat.isPrivate) {
            groupCrypto.seal(chatId, selfId, single)
        } else {
            val peerId = chat.members.firstOrNull { it.userId != selfId }?.userId
                ?: return Result.failure(IllegalStateException("No peer in $chatId to encrypt to"))
            crypto.seal(chatId, peerId, single)
        }
        return sealed.map { Outgoing(plaintext = content, wire = listOf(it), isSealed = true) }
    }

    private fun ChatMetadata.isDm() = type == ChatType.CONTACT_DM || type == ChatType.TIP_DM

    private fun MessageContent.isPaymentRequestWidget() =
        this is MessageContent.Widget && widget is WidgetContent.PaymentRequest

    override suspend fun canSealDm(chatId: ChatId): Boolean {
        val chat = chat(chatId) ?: return false
        if (!chat.isDm() || !policy.shouldEncrypt(chat)) return false
        val selfId = userManager.accountId ?: return false
        val peerId = chat.members.firstOrNull { it.userId != selfId }?.userId ?: return false
        return crypto.canSeal(chatId, peerId)
    }

    override suspend fun blobSealer(chatId: ChatId): Result<BlobSealer?> {
        val chat = chat(chatId)
            ?: return Result.failure(IllegalStateException("Can't tell whether $chatId encrypts"))
        if (!policy.shouldEncrypt(chat)) return Result.success(null)

        val selfId = userManager.accountId
            ?: return Result.failure(IllegalStateException("No account to encrypt from"))
        if (chat.isPrivate) {
            return Result.success(
                BlobSealer(chatId) { blobId, plaintext ->
                    groupCrypto.sealBlob(chatId, selfId, blobId.bytes, plaintext).getOrThrow()
                }
            )
        }
        val peerId = chat.members.firstOrNull { it.userId != selfId }?.userId
            ?: return Result.failure(IllegalStateException("No peer in $chatId to encrypt to"))
        return Result.success(
            BlobSealer(chatId) { blobId, plaintext ->
                crypto.sealBlob(chatId, peerId, blobId.bytes, plaintext).getOrThrow()
            }
        )
    }

    override suspend fun dmPhotoCleared(binding: DmPhotoBinding): Result<Unit> = clearedDm(binding).map { }

    override suspend fun dmPhotoSealer(binding: DmPhotoBinding): Result<BlobSealer?> {
        val chat = clearedDm(binding).getOrElse { return Result.failure(it) }
        if (!policy.shouldEncrypt(chat)) {
            return if (binding.mustSeal) Result.failure(DmPhotoRefused("${binding.chatId} is plain for a photo that must be sealed"))
            else Result.success(null)
        }
        if (!isViewer(binding.owner)) return Result.failure(DmPhotoRefused("The account changed"))
        val owner = binding.owner
        val recipient = binding.recipient
        return Result.success(
            BlobSealer(binding.chatId, sender = owner, peer = recipient) { blobId, plaintext ->
                // The keys are the signed-in account's, so a switch since this sealer was made
                // must not seal under the new one.
                if (!isViewer(owner)) throw DmPhotoRefused("The account changed before sealing")
                crypto.sealBlob(binding.chatId, recipient, blobId.bytes, plaintext).getOrThrow()
            }
        )
    }

    /**
     * [DmPhotoBinding]'s checks. The slow roster load runs first, so a block, a member change or a
     * switch that lands while it waits is still seen: the pair and the block are read after it, and
     * the roster and the account are checked last with nothing suspending between them and the
     * return. The account is re-read after every wait, since a block or a chat read goes to
     * whichever account's database is open now. Returns the DM's chat.
     */
    private suspend fun clearedDm(binding: DmPhotoBinding): Result<ChatMetadata> {
        fun refuse(reason: String) = Result.failure<ChatMetadata>(DmPhotoRefused(reason))
        val owner = binding.owner
        val recipient = binding.recipient
        if (!isViewer(owner)) return refuse("The account changed")
        if (owner == recipient) return refuse("A DM needs two people")
        if (chatIdGenerator.generate(ChatType.TIP_DM, owner, recipient) != binding.chatId) {
            return refuse("${binding.chatId} is not the DM of this pair")
        }
        val proof = binding.rosterProof
        if (proof != null && groupRosters.confirmedRoster(proof) == null) {
            val group = chat(proof) ?: return refuse("Can't read the roster's group")
            if (!isViewer(owner)) return refuse("The account changed")
            if (group.type != ChatType.GROUP || !group.isPrivate) return refuse("The roster proof is not a private group")
            withTimeoutOrNull(ROSTER_READ_MS) { groupRosters.load(proof).getOrNull() }
                ?: return refuse("Can't confirm the roster")
            if (!isViewer(owner)) return refuse("The account changed")
        }
        val chat = chat(binding.chatId) ?: return refuse("Can't read ${binding.chatId}")
        if (!isViewer(owner)) return refuse("The account changed")
        if (!chat.isDm() || chat.isPrivate) return refuse("${binding.chatId} is not a DM")
        val ids = chat.members.map { it.userId }
        if (ids.size != 2 || ids.toSet() != setOf(owner, recipient)) {
            return refuse("${binding.chatId} is not exactly the owner and the recipient")
        }
        if (blockedUsers.observeIsBlocked(recipient).first()) return refuse("The recipient is blocked")
        // Nothing suspends from here to the return: a removal since the load takes the roster out,
        // and a switch since the block read fails the account check.
        if (proof != null) {
            val listed = groupRosters.confirmedRoster(proof)?.map { it.userId }?.toSet()
                ?: return refuse("The roster is not confirmed")
            if (owner !in listed || recipient !in listed) return refuse("The roster doesn't list both")
        }
        if (!isViewer(owner)) return refuse("The account changed")
        return Result.success(chat)
    }

    /** Whether [owner] is the account signed in and able to call the server now. */
    private fun isViewer(owner: ID): Boolean =
        userManager.accountId == owner && userManager.authState.canAccessAuthenticatedApis

    private suspend fun chat(chatId: ChatId): ChatMetadata? {
        metadataDataSource.observeById(chatId).first()?.let { entity ->
            val members = memberDataSource.getMembersForChat(chatId)
            if (members.isNotEmpty()) return metadataDataSource.toMetadata(entity, members, null)
        }
        return chatController.getChat(chatId).getOrNull()
    }

    private companion object {
        /** How long a first-DM photo waits on its group's roster before it is refused. */
        const val ROSTER_READ_MS = 10_000L
    }
}
