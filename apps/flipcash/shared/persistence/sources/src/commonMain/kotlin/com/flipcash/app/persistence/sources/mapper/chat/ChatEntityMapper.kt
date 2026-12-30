package com.flipcash.app.persistence.sources.mapper.chat

import com.flipcash.app.persistence.converters.ChatRuleRequirementSerialized
import com.flipcash.app.persistence.converters.ChatRulesSerialized
import com.flipcash.app.persistence.converters.EmojiReactionSerialized
import com.flipcash.app.persistence.converters.MessageContentSerialized
import com.flipcash.app.persistence.converters.MessagePointerSerialized
import com.flipcash.app.persistence.converters.ReactorSerialized
import com.flipcash.app.persistence.converters.ReactionSummarySerialized
import com.flipcash.app.persistence.converters.SocialAccountSerialized
import com.flipcash.app.persistence.converters.UserProfileSerialized
import com.flipcash.app.persistence.entities.ChatMemberEntity
import com.flipcash.app.persistence.entities.ChatMemberWithProfile
import com.flipcash.app.persistence.entities.ChatMessageEntity
import com.flipcash.app.persistence.entities.ChatMetadataEntity
import com.flipcash.app.persistence.entities.EncryptionState
import com.flipcash.app.persistence.entities.MessageStatus
import com.flipcash.app.persistence.entities.UserProfileEntity
import com.flipcash.app.persistence.entities.toSerialized
import com.flipcash.app.persistence.sources.mapper.toDomain
import com.flipcash.services.chat.MessageEncryption
import com.flipcash.services.chat.UndecryptableReason
import com.flipcash.services.models.SocialAccount
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ArchiveState
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.DeliveryStatus
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatRuleRequirement
import com.flipcash.services.models.chat.ChatRules
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.Emoji
import com.flipcash.services.models.chat.EmojiReaction
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.WidgetContent
import com.flipcash.services.models.chat.MessagePointer
import com.flipcash.services.models.chat.MuteState
import com.flipcash.services.models.chat.SilenceState
import com.flipcash.services.models.chat.PointerType
import com.flipcash.services.models.chat.Reactor
import com.flipcash.services.models.chat.ReactionSummary
import com.flipcash.services.models.chat.PinSummary
import com.flipcash.services.models.chat.RosterSummary
import com.flipcash.services.models.chat.fromStored
import com.flipcash.services.models.chat.ViewerState
import com.flipcash.services.models.chat.ClientMessageId
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import com.getcode.utils.base58
import com.getcode.utils.base64
import com.getcode.utils.decodeBase58
import com.getcode.utils.decodeBase64
import com.getcode.utils.hexEncodedString
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Clock
import kotlin.time.Instant

@Singleton
class ChatEntityMapper @Inject constructor() {

    private val reactionJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    // region ChatMetadata

    /**
     * Maps server truth onto the row. [ChatMetadata.latestEventSequence] is the server's
     * head, not something the client has applied, so it is deliberately not carried into
     * `latestEventSequence` — that column is the applied catch-up cursor, advanced only by
     * a message load or a delta sync. A fresh insert therefore starts at 0, meaning "this
     * transcript has never been fetched"; `ChatMetadataDao.upsert` leaves the column alone
     * on an existing row.
     *
     * [isMember] is not on [ChatMetadata]: every payload that carries a group today is one
     * the caller is in, so it is a property of the write, not of the metadata. The feed and
     * a join write `true`, which is why that is the default. A chat fetched by id for a gated
     * preview is not written at all — `GetChat` cannot say whether the viewer is in it, and the
     * column would have to hold a guess either way.
     */
    fun toEntity(metadata: ChatMetadata, isMember: Boolean = true): ChatMetadataEntity {
        return ChatMetadataEntity(
            chatIdHex = metadata.chatId.bytes.toList().hexEncodedString(),
            chatType = metadata.type.name,
            lastActivityEpochMs = metadata.lastActivity.toEpochMilliseconds(),
            lastMessageId = metadata.lastMessage?.messageId,
            isHidden = metadata.isHidden,
            title = metadata.title,
            description = metadata.description,
            pictureJson = metadata.picture,
            coverPictureJson = metadata.coverPicture,
            memberCount = metadata.rosterSummary.memberCount,
            rosterVersion = metadata.rosterSummary.version,
            rulesJson = metadata.rules?.toSerialized(),
            isMember = isMember,
            muteUntilEpochMs = muteUntilEpochMs(metadata.viewerState?.mute),
            muteForever = isMuteForever(metadata.viewerState?.mute),
            viewerStateVersion = metadata.viewerState?.version ?: 0,
            archivedAtEpochMs = archivedAtEpochMs(metadata.viewerState?.archive),
            canEdit = metadata.viewerState?.permissions?.canEdit ?: false,
            canInvite = metadata.viewerState?.permissions?.canInvite ?: false,
            canSilence = metadata.viewerState?.permissions?.moderation?.canSilence ?: false,
            canBan = metadata.viewerState?.permissions?.moderation?.canBan ?: false,
            canPin = metadata.viewerState?.permissions?.canPin ?: false,
            silenceUntilEpochMs = silenceUntilEpochMs(metadata.viewerState?.restrictions?.silence),
            silenceForever = isSilenceForever(metadata.viewerState?.restrictions?.silence),
            creatorHex = metadata.creator?.hexEncodedString(),
            useE2ee = metadata.useE2ee,
            isPrivate = metadata.isPrivate,
            pinCount = metadata.pinSummary?.count ?: 0,
            pinVersion = metadata.pinSummary?.version ?: 0,
            latestPin = metadata.pinSummary?.latestEncoded,
        )
    }

    fun toMetadata(
        entity: ChatMetadataEntity,
        members: List<ChatMember>,
        lastMessage: ChatMessage?,
    ): ChatMetadata {
        return ChatMetadata(
            chatId = chatIdFromHex(entity.chatIdHex),
            type = ChatType.entries.firstOrNull { it.name == entity.chatType } ?: ChatType.UNKNOWN,
            members = members,
            lastMessage = lastMessage,
            lastActivity = Instant.fromEpochMilliseconds(entity.lastActivityEpochMs),
            // The server's head is valid only at fetch time and is never stored, so a chat
            // rebuilt from the database reports 0 — "unknown", not "no events".
            latestEventSequence = 0,
            isHidden = entity.isHidden,
            title = entity.title,
            description = entity.description,
            picture = entity.pictureJson,
            coverPicture = entity.coverPictureJson,
            rosterSummary = RosterSummary(
                memberCount = entity.memberCount,
                version = entity.rosterVersion,
            ),
            rules = entity.rulesJson?.toDomain(),
            // Carried at its real version, unlike `latestEventSequence` above: the version is the
            // thing the write gate compares, so a metadata rebuilt from this row and pushed back
            // through an upsert is a no-op rather than a re-application of what is already there.
            viewerState = entity.toViewerState(),
            creator = entity.creatorHex?.hexToIdExt(),
            useE2ee = entity.useE2ee,
            isPrivate = entity.isPrivate,
            pinSummary = entity.toPinSummary(),
        )
    }

    /** The pin summary stored on the row; null for a chat that has never had a pin. */
    private fun ChatMetadataEntity.toPinSummary(): PinSummary? =
        if (pinVersion == 0L && pinCount == 0 && latestPin == null) null
        else PinSummary.fromStored(pinCount, pinVersion, latestPin)

    /** The `mute_until_epoch_ms` column a [mute] writes; null for forever and for no mute. */
    fun muteUntilEpochMs(mute: MuteState?): Long? =
        (mute as? MuteState.Until)?.until?.toEpochMilliseconds()

    /** The `mute_forever` column a [mute] writes. */
    fun isMuteForever(mute: MuteState?): Boolean = mute is MuteState.Forever

    fun archivedAtEpochMs(archive: ArchiveState?): Long? = archive?.archivedAt?.toEpochMilliseconds()

    /** The `silence_until_epoch_ms` column a [silence] writes; null for forever and for none. */
    fun silenceUntilEpochMs(silence: SilenceState?): Long? =
        (silence as? SilenceState.Until)?.until?.toEpochMilliseconds()

    /** The `silence_forever` column a [silence] writes. */
    fun isSilenceForever(silence: SilenceState?): Boolean = silence is SilenceState.Forever

    /**
     * The row's viewer state, or null when it holds nothing about the viewer.
     *
     * A lapsed deadline still reads back as a [MuteState.Until]; whether it is still in force is
     * `isActiveAt(now)`'s answer, asked at render time. Dropping it here would make the row and
     * the domain model disagree about what is stored, and a later write gate compare against a
     * version whose state had been silently rewritten.
     *
     * A granted `can_edit` or `can_invite` counts as state held about the viewer, so it keeps the row out of the
     * null case on its own: a chat nobody has muted still has to report that the viewer may edit
     * it, and returning null there would deny an edit the server allows.
     */
    private fun ChatMetadataEntity.toViewerState(): ViewerState? {
        // Read into a local first: a smart cast will not hold across a module boundary.
        val until = muteUntilEpochMs
        val mute = when {
            muteForever -> MuteState.Forever
            until != null -> MuteState.Until(Instant.fromEpochMilliseconds(until))
            else -> null
        }
        val silenceUntil = silenceUntilEpochMs
        val silence = when {
            silenceForever -> SilenceState.Forever
            silenceUntil != null -> SilenceState.Until(Instant.fromEpochMilliseconds(silenceUntil))
            else -> null
        }
        val archivedAt = archivedAtEpochMs
        val archive = archivedAt?.let { ArchiveState(archivedAt = Instant.fromEpochMilliseconds(it)) }
        if (mute == null && silence == null && archive == null && viewerStateVersion == 0L && !canEdit && !canInvite && !canSilence && !canBan && !canPin) {
            return null
        }
        return ViewerState(
            mute = mute,
            archive = archive,
            version = viewerStateVersion,
            permissions = ViewerState.Permissions(
                canEdit = canEdit,
                canInvite = canInvite,
                canPin = canPin,
                moderation = ViewerState.ModerationPermissions(canSilence = canSilence, canBan = canBan),
            ),
            restrictions = silence?.let { ViewerState.Restrictions(silence = it) },
        )
    }

    // endregion

    // region ChatMessage

    fun toEntity(chatIdHex: String, message: ChatMessage): ChatMessageEntity {
        return ChatMessageEntity(
            chatIdHex = chatIdHex,
            messageId = message.messageId,
            senderIdHex = message.senderId?.hexEncodedString(),
            contentJson = message.content.map { it.toSerialized() },
            timestampEpochMs = message.timestamp.toEpochMilliseconds(),
            unreadSeq = message.unreadSeq,
            eventSequence = message.eventSequence,
            lastEditedTsEpochMs = message.lastEditedTs?.toEpochMilliseconds(),
            reactionsJson = encodeReactions(message.reactions),
            isDeleted = message.content.any { it is MessageContent.Deleted },
            ciphertextJson = message.ciphertext()?.let { listOf(it.toSerialized()) },
            encryptionState = message.encryption?.toState(),
        )
    }

    fun toMessage(entity: ChatMessageEntity): ChatMessage {
        return ChatMessage(
            messageId = entity.messageId,
            senderId = entity.senderIdHex?.hexToId(),
            content = entity.contentJson?.map { it.toDomain() } ?: emptyList(),
            timestamp = Instant.fromEpochMilliseconds(entity.timestampEpochMs),
            unreadSeq = entity.unreadSeq,
            eventSequence = entity.eventSequence,
            lastEditedTs = entity.lastEditedTsEpochMs?.let { Instant.fromEpochMilliseconds(it) },
            reactions = decodeReactions(entity.reactionsJson),
            deliveryStatus = when (entity.status) {
                MessageStatus.SENDING, MessageStatus.SENDING_ONCE -> DeliveryStatus.SENDING
                MessageStatus.SENT -> DeliveryStatus.SENT
                MessageStatus.FAILED -> DeliveryStatus.FAILED
                MessageStatus.DENIED -> DeliveryStatus.DENIED
            },
            pendingClientIdHex = entity.pendingClientIdHex,
            encryption = entity.toEncryption(),
        )
    }

    fun toPendingEntity(
        chatIdHex: String,
        content: List<MessageContent>,
        senderId: ID,
        clientMessageId: ClientMessageId,
        ordinal: Int = 0,
    ): ChatMessageEntity {
        // [ordinal] separates rows inserted in the same millisecond, which a batch of photos is:
        // the placeholder id is the key, and a collision would replace the earlier row.
        val nowMs = Clock.System.now().toEpochMilliseconds() + ordinal
        return ChatMessageEntity(
            chatIdHex = chatIdHex,
            messageId = -nowMs,
            senderIdHex = senderId.hexEncodedString(),
            contentJson = content.map { it.toSerialized() },
            timestampEpochMs = nowMs,
            unreadSeq = 0,
            status = MessageStatus.SENDING,
            pendingClientIdHex = clientMessageId.bytes.toList().hexEncodedString(),
        )
    }

    /** Encodes a [ReactionSummary] for [ChatMessageEntity.reactionsJson], or `null` for none. */
    fun encodeReactions(summary: ReactionSummary?): String? =
        summary?.toSerialized()?.let { reactionJson.encodeToString(it) }

    /** Decodes [ChatMessageEntity.reactionsJson] back to a [ReactionSummary], or `null` for none. */
    fun decodeReactions(json: String?): ReactionSummary? =
        json?.let { reactionJson.decodeFromString<ReactionSummarySerialized>(it).toDomain() }

    /**
     * Merges [incoming] onto [stored], per emoji, keeping whichever entry carries the higher
     * `version` — mirrors [com.flipcash.shared.chat.reactions.ReactionState]'s accept-by-version
     * rule so a message upsert can't clobber a newer confirmed reaction with a stale one. An emoji
     * [stored] holds that [incoming] omits is kept: [incoming] is a live payload attached to one
     * message write, not an authoritative "this and only this" summary.
     */
    fun mergeReactions(stored: ReactionSummary?, incoming: ReactionSummary): ReactionSummary {
        if (stored == null) return incoming
        val storedByEmoji = stored.reactions.associateBy { it.emoji }
        val incomingByEmoji = incoming.reactions.associateBy { it.emoji }
        val merged = (storedByEmoji.keys + incomingByEmoji.keys).mapNotNull { emoji ->
            val storedEntry = storedByEmoji[emoji]
            val incomingEntry = incomingByEmoji[emoji]
            when {
                incomingEntry == null -> storedEntry
                storedEntry == null -> incomingEntry
                incomingEntry.version >= storedEntry.version -> incomingEntry
                else -> storedEntry
            }
        }
        return ReactionSummary(messageId = incoming.messageId, reactions = merged)
    }

    // endregion

    // region ChatMember

    fun toEntity(chatIdHex: String, member: ChatMember): ChatMemberEntity {
        return ChatMemberEntity(
            chatIdHex = chatIdHex,
            userIdHex = member.userId.hexEncodedString(),
            pointersJson = member.pointers.map { it.toSerialized() },
        )
    }

    /**
     * The member's profile, decomposed for the shared `user_profiles` table. Written
     * alongside [toEntity] so a member row and its normalized profile stay in sync — the
     * profile is authoritative (full) here, unlike the name+avatar-only blocklist write.
     */
    fun toProfileEntity(member: ChatMember): UserProfileEntity {
        val profile = member.userProfile
        return UserProfileEntity(
            userIdHex = member.userId.hexEncodedString(),
            displayName = profile.displayName,
            phoneValue = profile.phoneNumber?.value,
            phoneVerified = profile.phoneNumber?.verified,
            emailValue = profile.email?.value,
            emailVerified = profile.email?.verified,
            socialAccounts = profile.socialAccounts.map { it.toSerialized() },
            profilePicture = profile.profilePicture,
            username = profile.username,
        )
    }

    fun toMember(relation: ChatMemberWithProfile): ChatMember {
        return ChatMember(
            userId = relation.member.userIdHex.hexToId(),
            userProfile = relation.profile?.toSerialized()?.toDomain() ?: UserProfile.Empty,
            pointers = relation.member.pointersJson?.map { it.toDomain() } ?: emptyList(),
        )
    }

    // endregion

    // region Helpers

    fun rulesSerialized(rules: ChatRules): ChatRulesSerialized = rules.toSerialized()

    fun chatIdHex(chatId: ChatId): String = chatId.bytes.toList().hexEncodedString()

    fun chatIdFromHex(hex: String): ChatId = ChatId(hex.hexToByteArray())

    fun clientMessageIdHex(clientMessageId: ClientMessageId): String =
        clientMessageId.bytes.toList().hexEncodedString()

    fun clientMessageIdFromHex(hex: String): ClientMessageId =
        ClientMessageId(hex.hexToByteArray())

    fun pointerToJson(pointer: MessagePointer): String {
        return kotlinx.serialization.json.Json.encodeToString(
            listOf(pointer.toSerialized())
        )
    }

    fun pointers(member: ChatMemberEntity): List<MessagePointer> =
        member.pointersJson?.map { it.toDomain() } ?: emptyList()

    fun pointerSerialized(pointer: MessagePointer): MessagePointerSerialized =
        pointer.toSerialized()

    fun pointer(serialized: MessagePointerSerialized): MessagePointer =
        serialized.toDomain()

    fun pointersToJson(pointers: List<MessagePointerSerialized>): String =
        kotlinx.serialization.json.Json.encodeToString(pointers)

    fun userIdHex(userId: ID): String = userId.hexEncodedString()

    fun userIdFromHex(hex: String): ID = hex.hexToId()

    private fun String.hexToByteArray(): ByteArray {
        val len = length
        val data = ByteArray(len / 2)
        var i = 0
        while (i < len) {
            data[i / 2] = ((Character.digit(this[i], 16) shl 4) + Character.digit(this[i + 1], 16)).toByte()
            i += 2
        }
        return data
    }

    private fun String.hexToId(): List<Byte> = hexToByteArray().toList()

    /** The ciphertext the message arrived as; its content is the ciphertext unless it was opened. */
    private fun ChatMessage.ciphertext(): MessageContent.Encrypted? = when (val encryption = encryption) {
        null -> null
        is MessageEncryption.Decrypted -> encryption.sealed
        else -> content.singleOrNull() as? MessageContent.Encrypted
    }

    private fun MessageEncryption.toState(): EncryptionState = when (this) {
        is MessageEncryption.Decrypted -> EncryptionState.DECRYPTED
        MessageEncryption.KeyPending -> EncryptionState.KEY_PENDING
        is MessageEncryption.Undecryptable -> when (reason) {
            UndecryptableReason.Unsupported -> EncryptionState.UNSUPPORTED
            UndecryptableReason.Authentication -> EncryptionState.AUTH_FAILED
        }
    }

    private fun ChatMessageEntity.toEncryption(): MessageEncryption? = when (encryptionState) {
        null -> null
        EncryptionState.DECRYPTED -> {
            val sealed = ciphertextJson?.singleOrNull()?.toDomain() as? MessageContent.Encrypted
            // A decrypted row without its ciphertext can't have come from this client; read it as
            // plaintext rather than drop it.
            sealed?.let(MessageEncryption::Decrypted)
        }
        EncryptionState.KEY_PENDING -> MessageEncryption.KeyPending
        EncryptionState.UNSUPPORTED -> MessageEncryption.Undecryptable(UndecryptableReason.Unsupported)
        EncryptionState.AUTH_FAILED -> MessageEncryption.Undecryptable(UndecryptableReason.Authentication)
    }

    // endregion
}

// region Serialization helpers

private fun MessageContent.toSerialized(): MessageContentSerialized = when (this) {
    is MessageContent.Text -> MessageContentSerialized.Text(text, linkPreview)
    is MessageContent.Cash -> MessageContentSerialized.Cash(
        intentId = intentId.base58,
        quarks = amount.quarks,
        currencyCode = amount.currencyCode.name,
        mint = mint.base58(),
        tokenName = tokenName,
        tokenImageUrl = tokenImageUrl,
        action = action.name,
        tokenQuarks = tokenQuarks,
        receiver = receiver?.base58,
        multiReceiver = multiReceiver.map {
            MessageContentSerialized.CashPayment(
                receiver = it.receiver.base58,
                nativeAmount = it.nativeAmount,
                tokenQuarks = it.tokenQuarks,
            )
        },
        paymentRequestId = paymentRequestId?.base58,
        paymentReturn = paymentReturn?.let {
            MessageContentSerialized.CashPaymentReturn(
                offered = it.offer != null,
                returnOfMessageId = it.returnOf?.messageId,
            )
        },
    )
    is MessageContent.Reply -> MessageContentSerialized.Reply(
        repliedMessageId = repliedMessageId,
        content = content.map { it.toSerialized() },
    )
    is MessageContent.Media -> MessageContentSerialized.Media(
        items = items,
        caption = caption?.let { MessageContentSerialized.Text(it.text) },
    )
    is MessageContent.Widget -> when (val widget = widget) {
        is WidgetContent.PaymentRequest ->
            MessageContentSerialized.WidgetPaymentRequest(paymentRequestId = widget.id.base58)
        else -> MessageContentSerialized.WidgetShareProfile(
            username = (widget as? WidgetContent.ShareProfile)?.username,
        )
    }
    is MessageContent.System -> when (val event = event) {
        is MessageContent.SystemEvent.UserJoined -> MessageContentSerialized.System(
            fallbackText = fallbackText,
            joinedUser = event.userId.hexEncodedString(),
            admittedBy = event.admittedBy?.hexEncodedString(),
            invitedBy = event.invitedBy?.hexEncodedString(),
        )
        null -> MessageContentSerialized.System(fallbackText = fallbackText)
    }
    MessageContent.Unsupported -> MessageContentSerialized.Unsupported
    is MessageContent.Deleted -> MessageContentSerialized.Deleted(
        deletedAt = deletedTs.epochSeconds,
        deletedBy = deletedBy?.hexEncodedString(),
    )
    is MessageContent.Encrypted -> MessageContentSerialized.Encrypted(
        scheme = scheme,
        nonce = nonce.toList().hexEncodedString(),
        ciphertext = ciphertext.toList().hexEncodedString(),
    )
}

private fun MessageContentSerialized.toDomain(): MessageContent = when (this) {
    is MessageContentSerialized.WidgetShareProfile -> MessageContent.Widget(
        username?.let { WidgetContent.ShareProfile(it) } ?: WidgetContent.Unsupported,
    )
    is MessageContentSerialized.WidgetPaymentRequest -> MessageContent.Widget(
        WidgetContent.PaymentRequest(paymentRequestId.decodeBase58().toList()),
    )
    is MessageContentSerialized.Text -> MessageContent.Text(text, linkPreview)
    is MessageContentSerialized.Cash -> MessageContent.Cash(
        intentId = intentId.decodeBase58().toList(),
        amount = Fiat(
            quarks = quarks,
            currencyCode = CurrencyCode.tryValueOf(currencyCode) ?: CurrencyCode.USD,
        ),
        mint = Mint(mint.decodeBase58().toList()),
        tokenName = tokenName,
        tokenImageUrl = tokenImageUrl,
        action = MessageContent.Cash.Action.entries.firstOrNull { it.name == action }
            ?: MessageContent.Cash.Action.SENT,
        tokenQuarks = tokenQuarks,
        receiver = receiver?.decodeBase58()?.toList(),
        multiReceiver = multiReceiver.map {
            MessageContent.Cash.Payment(
                receiver = it.receiver.decodeBase58().toList(),
                nativeAmount = it.nativeAmount,
                tokenQuarks = it.tokenQuarks,
            )
        },
        paymentRequestId = paymentRequestId?.decodeBase58()?.toList(),
        paymentReturn = paymentReturn?.let {
            MessageContent.Cash.PaymentReturn(
                offer = if (it.offered) MessageContent.Cash.PaymentReturn.Offer else null,
                returnOf = it.returnOfMessageId?.let(MessageContent.Cash.PaymentReturn::ReturnOf),
            )
        },
    )
    is MessageContentSerialized.Reply -> MessageContent.Reply(
        repliedMessageId = repliedMessageId,
        content = content.map { it.toDomain() },
    )
    is MessageContentSerialized.Media -> MessageContent.Media(
        items = items,
        caption = caption?.let { MessageContent.Text(it.text) },
    )
    is MessageContentSerialized.System -> MessageContent.System(
        fallbackText = fallbackText,
        event = joinedUser?.let { MessageContent.SystemEvent.UserJoined(it.hexToIdExt(), admittedBy?.hexToIdExt(), invitedBy?.hexToIdExt()) },
    )
    MessageContentSerialized.Unsupported -> MessageContent.Unsupported
    is MessageContentSerialized.Deleted -> MessageContent.Deleted(
        deletedTs = Instant.fromEpochSeconds(deletedAt),
        deletedBy = deletedBy?.hexToIdExt(),
    )
    is MessageContentSerialized.Encrypted -> MessageContent.Encrypted(
        scheme = scheme,
        nonce = nonce.hexToIdExt().toByteArray(),
        ciphertext = ciphertext.hexToIdExt().toByteArray(),
    )
}

private fun MessagePointer.toSerialized(): MessagePointerSerialized = MessagePointerSerialized(
    type = type.name,
    userIdHex = userId.hexEncodedString(),
    value = value,
    timestampEpochSeconds = timestamp.epochSeconds,
    unreadSeq = unreadSeq,
)

private fun MessagePointerSerialized.toDomain(): MessagePointer = MessagePointer(
    type = PointerType.entries.firstOrNull { it.name == type } ?: PointerType.UNKNOWN,
    userId = userIdHex.hexToIdExt(),
    value = value,
    timestamp = Instant.fromEpochSeconds(timestampEpochSeconds),
    unreadSeq = unreadSeq,
)

private fun ChatRules.toSerialized(): ChatRulesSerialized = ChatRulesSerialized(
    listener = listener.map { it.toSerialized() },
    speaker = speaker.map { it.toSerialized() },
)

private fun ChatRuleRequirement.toSerialized(): ChatRuleRequirementSerialized = when (this) {
    is ChatRuleRequirement.MinimumBalance -> ChatRuleRequirementSerialized.MinimumBalance(
        quarks = amount.quarks,
        currencyCode = amount.currencyCode.name,
        mints = mints.map { it.base58() },
    )
    ChatRuleRequirement.Staff -> ChatRuleRequirementSerialized.Staff
    ChatRuleRequirement.Never -> ChatRuleRequirementSerialized.Never
    ChatRuleRequirement.Creator -> ChatRuleRequirementSerialized.Creator
    ChatRuleRequirement.UnsupportedSpeakerRule -> ChatRuleRequirementSerialized.UnsupportedSpeakerRule
}

private fun ChatRulesSerialized.toDomain(): ChatRules = ChatRules(
    listener = listener.map { it.toDomain() },
    speaker = speaker.map { it.toDomain() },
)

private fun ChatRuleRequirementSerialized.toDomain(): ChatRuleRequirement = when (this) {
    is ChatRuleRequirementSerialized.MinimumBalance -> ChatRuleRequirement.MinimumBalance(
        amount = Fiat(
            quarks = quarks,
            currencyCode = CurrencyCode.tryValueOf(currencyCode) ?: CurrencyCode.USD,
        ),
        mints = mints.map { PublicKey(it.decodeBase58().toList()) },
    )
    ChatRuleRequirementSerialized.Staff -> ChatRuleRequirement.Staff
    ChatRuleRequirementSerialized.Never -> ChatRuleRequirement.Never
    ChatRuleRequirementSerialized.Creator -> ChatRuleRequirement.Creator
    ChatRuleRequirementSerialized.UnsupportedSpeakerRule -> ChatRuleRequirement.UnsupportedSpeakerRule
}

private fun SocialAccount.toSerialized(): SocialAccountSerialized = when (this) {
    is SocialAccount.TwitterX -> SocialAccountSerialized.TwitterX(
        id = id,
        username = username,
        name = name,
        description = description,
        profilePicUrl = profilePicUrl,
        verifiedType = verifiedType?.name,
        followerCount = followerCount,
    )
}

private fun String.hexToIdExt(): List<Byte> {
    val len = length
    val data = ByteArray(len / 2)
    var i = 0
    while (i < len) {
        data[i / 2] = ((Character.digit(this[i], 16) shl 4) + Character.digit(this[i + 1], 16)).toByte()
        i += 2
    }
    return data.toList()
}

private fun ReactionSummary.toSerialized(): ReactionSummarySerialized = ReactionSummarySerialized(
    messageId = messageId,
    reactions = reactions.map { it.toSerialized() },
)

private fun EmojiReaction.toSerialized(): EmojiReactionSerialized = EmojiReactionSerialized(
    emoji = emoji.value,
    count = count,
    selfReactor = selfReactor?.toSerialized(),
    sampleReactors = sampleReactors.map { it.toSerialized() },
    version = version,
    boostCents = boostCents,
)

private fun Reactor.toSerialized(): ReactorSerialized = ReactorSerialized(
    userIdHex = userId.hexEncodedString(),
    reactedAtEpochSeconds = reactedAt.epochSeconds,
    version = version,
    boostCents = boostCents,
)

private fun ReactionSummarySerialized.toDomain(): ReactionSummary = ReactionSummary(
    messageId = messageId,
    reactions = reactions.map { it.toDomain() },
)

private fun EmojiReactionSerialized.toDomain(): EmojiReaction = EmojiReaction(
    emoji = Emoji(emoji),
    count = count,
    selfReactor = selfReactor?.toDomain(),
    sampleReactors = sampleReactors.map { it.toDomain() },
    version = version,
    boostCents = boostCents,
)

private fun ReactorSerialized.toDomain(): Reactor = Reactor(
    userId = userIdHex.hexToIdExt(),
    reactedAt = Instant.fromEpochSeconds(reactedAtEpochSeconds),
    version = version,
    boostCents = boostCents,
)

// endregion
