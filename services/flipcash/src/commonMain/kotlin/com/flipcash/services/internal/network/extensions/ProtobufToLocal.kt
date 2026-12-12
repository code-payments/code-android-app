package com.flipcash.services.internal.network.extensions


import com.codeinc.flipcash.gen.common.v1.Common
import com.codeinc.flipcash.gen.push.v1.navigation
import com.codeinc.flipcash.gen.push.v1.navigationOrNull
import com.codeinc.flipcash.gen.push.v1.Model as PushModels
import com.flipcash.services.internal.extensions.toChecksum
import com.flipcash.services.internal.extensions.toMint
import com.flipcash.services.internal.extensions.toPublicKey
import com.flipcash.services.models.ModerationResult
import com.flipcash.services.models.NavigationTrigger
import com.flipcash.services.models.NotificationCategory
import com.flipcash.services.models.NotificationPayload
import com.flipcash.services.models.PushChatMetadata
import com.flipcash.services.models.PagingToken
import com.flipcash.services.models.Substitution
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.VerifiableContactMethod
import com.flipcash.services.models.chat.ChatEvent
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ClientMessageId
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatMutation
import com.flipcash.services.models.chat.ArchiveState
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.ChatUpdate
import com.flipcash.services.models.chat.HoldingsSummary
import com.flipcash.services.models.chat.Emoji
import com.flipcash.services.models.chat.KeyEnvelope
import com.flipcash.services.models.chat.LobbyMember
import com.flipcash.services.models.chat.LobbyUpdate
import com.flipcash.services.models.chat.EmojiReaction
import com.flipcash.services.models.blob.EncryptedConstraints
import com.flipcash.services.models.blob.ImageConstraints
import com.flipcash.services.models.blob.MimeTypeConstraints
import com.flipcash.services.models.blob.UploadPolicy
import com.flipcash.services.models.blob.UploadTarget
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.BlobMetadata
import com.flipcash.services.models.chat.BlobRejection
import com.flipcash.services.models.chat.BlobState
import com.flipcash.services.models.chat.BlobStatus
import com.flipcash.services.models.chat.BlobUpdate
import com.flipcash.services.models.chat.RejectionReason
import com.flipcash.services.models.chat.ImageMetadata
import com.flipcash.services.models.chat.MediaItem
import com.flipcash.services.models.chat.MediaItemRendition
import com.flipcash.services.models.chat.LinkPreview
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.isSystemBlank
import com.flipcash.services.models.chat.WidgetContent
import com.flipcash.services.models.chat.MessagePointer
import com.flipcash.services.models.chat.MetadataUpdate
import com.flipcash.services.models.chat.Pin
import com.flipcash.services.models.chat.PinChange
import com.flipcash.services.models.chat.PinSummary
import com.flipcash.services.models.paymentrequest.PaymentRequestUpdate
import com.flipcash.services.models.chat.MuteState
import com.flipcash.services.models.chat.BanState
import com.flipcash.services.models.chat.RestrictedUser
import com.flipcash.services.models.chat.SilenceState
import com.flipcash.services.models.chat.PointerType
import com.flipcash.services.models.chat.ChatRules
import com.flipcash.services.models.chat.ChatRuleRequirement
import com.flipcash.services.models.chat.RosterChange
import com.flipcash.services.models.chat.RosterSummary
import com.flipcash.services.models.chat.ReactionSummary
import com.flipcash.services.models.chat.ReactionUpdate
import com.flipcash.services.models.chat.Reactor
import com.flipcash.services.models.chat.TypingNotification
import com.flipcash.services.models.chat.TypingState
import com.flipcash.services.models.chat.ViewerState
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.solana.keys.Checksum
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.Signature
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import com.codeinc.flipcash.gen.activity.v1.Model as ActivityModels
import com.codeinc.flipcash.gen.chat.v1.Model as ChatModel
import com.codeinc.flipcash.gen.events.v1.Model as EventModel
import com.codeinc.flipcash.gen.messaging.v1.Model as MessagingModel
import com.codeinc.flipcash.gen.paymentrequest.v1.Model as PaymentRequestModel
import com.flipcash.services.models.paymentrequest.CollectionAmount
import com.flipcash.services.models.paymentrequest.PaidShare
import com.flipcash.services.models.paymentrequest.Payer
import com.flipcash.services.models.paymentrequest.PayerSummary
import com.flipcash.services.models.paymentrequest.PaymentCollection
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestStatus
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import com.flipcash.services.models.paymentrequest.Share
import com.flipcash.services.models.paymentrequest.Split
import com.flipcash.services.models.paymentrequest.nativeQuarks
import com.flipcash.services.models.paymentrequest.shareAmount

internal fun ActivityModels.NotificationId.toId(): ID = value.toByteArray().toList()
internal fun Common.UserId.toId(): ID = value.toByteArray().toList()
internal fun Common.Hash.toChecksum(): Checksum = value.toByteArray().toChecksum()
internal fun Common.PublicKey.toPublicKey(): PublicKey = value.toByteArray().toPublicKey()
internal fun Common.PublicKey.toMint(): Mint = value.toByteArray().toMint()
internal fun Common.FiatPaymentAmount.toFiat(): Fiat = Fiat(
    fiat = nativeAmount,
    currencyCode = CurrencyCode.tryValueOf(currency) ?: CurrencyCode.USD,
)

internal fun PushModels.Payload.asPayload(): NotificationPayload {
    val navigationTrigger = navigationOrNull?.typeCase?.let { type ->
        when (type) {
            PushModels.Navigation.TypeCase.CURRENCY_INFO -> {
                val mint = navigation.currencyInfo.toMint()
                NavigationTrigger.CurrencyInfo(mint)
            }
            PushModels.Navigation.TypeCase.CHAT_ID -> {
                val chatId = navigation.chatId.toChatId()
                NavigationTrigger.Chat.ById(chatId)
            }
            PushModels.Navigation.TypeCase.CHAT_CONTACT_PHONE_NUMBER -> {
                val phoneNumber = navigation.chatContactPhoneNumber.value
                NavigationTrigger.Chat.ByContact(phoneNumber)
            }
            PushModels.Navigation.TypeCase.TYPE_NOT_SET -> null
        }
    }

    val notificationCategory = when (category) {
        PushModels.Payload.Category.DEPOSIT_WITHDRAWAL -> NotificationCategory.DEPOSIT_WITHDRAWAL
        PushModels.Payload.Category.BUY_SELL -> NotificationCategory.BUY_SELL
        PushModels.Payload.Category.GAIN -> NotificationCategory.GAIN
        PushModels.Payload.Category.CHAT -> NotificationCategory.CHAT
        PushModels.Payload.Category.CONTACT_JOIN -> NotificationCategory.CONTACT_JOIN
        else -> NotificationCategory.DEFAULT
    }

    val titleSubs = titleSubstitutionsList.mapNotNull { it.asSubstitution() }
    val bodySubs = bodySubstitutionsList.mapNotNull { it.asSubstitution() }

    val pushChatMetadata = if (hasChatMetadata()) {
        PushChatMetadata(
            sendingUserId = if (chatMetadata.hasSendingUserId()) chatMetadata.sendingUserId.toId() else null,
            chatType = chatMetadata.type.toChatType(),
            message = if (chatMetadata.hasMessage()) chatMetadata.message.toChatMessage() else null,
            // push/v1 ChatMetadata.message_ref: a long message arrives as `message_id` only. The
            // notification fetches it with GetMessage to open an encrypted DM; storing it is left
            // to PushHandlingPlanner's LoadMessages sync.
            messageId = if (chatMetadata.hasMessageId()) chatMetadata.messageId.value else null,
            muted = chatMetadata.muted,
        )
    } else null

    return NotificationPayload(
        navigation = navigationTrigger,
        category = notificationCategory,
        groupKey = groupKey,
        titleSubstitutions = titleSubs,
        bodySubstitutions = bodySubs,
        chatMetadata = pushChatMetadata,
    )
}

internal fun Common.Substitution.asSubstitution(): Substitution? {
    return when (kindCase) {
        Common.Substitution.KindCase.PHONE_NUMBER_TO_CONTACT_NAME -> {
            val phoneNumber = phoneNumberToContactName.value
            Substitution.Phone(fallback = fallback, phoneNumber = phoneNumber)
        }

        Common.Substitution.KindCase.USER_ID_TO_DISPLAY_NAME -> {
            val userId = userIdToDisplayName.value.toByteArray().toList()
            Substitution.UserId(fallback = fallback, userId = userId)
        }

        else -> null
    }
}

internal fun Common.Signature.toSignature(): Signature {
    return Signature(value.toByteArray().toList())
}

// -- ChatId --

internal fun Common.ChatId.toChatId(): ChatId = ChatId(value.toByteArray())

// -- PagingToken (proto → domain) --

internal fun Common.PagingToken.toPagingToken(): PagingToken = value.toByteArray().toList()

// -- Messaging models --

internal fun MessagingModel.LinkPreview.toLinkPreview(): LinkPreview = LinkPreview(
    url = url,
    title = title,
    description = description,
    image = if (hasImage()) image.toMediaItem() else null,
)

internal fun MessagingModel.Content.toMessageContent(): MessageContent {
    return when (typeCase) {
        MessagingModel.Content.TypeCase.TEXT -> MessageContent.Text(
            text = text.text,
            // One is all this client renders; the contract has any further ones ignored.
            linkPreview = text.linkPreviewsList.firstOrNull()?.toLinkPreview(),
        )
        MessagingModel.Content.TypeCase.CASH -> MessageContent.Cash(
            intentId = cash.intentId.value.toByteArray().toList(),
            amount = Fiat(
                fiat = cash.totalAmount.nativeAmount,
                currencyCode = CurrencyCode.tryValueOf(cash.totalAmount.currency) ?: CurrencyCode.USD,
            ),
            mint = cash.totalAmount.mint.value.toByteArray().toMint(),
            action = when (cash.verb) {
                MessagingModel.CashContent.Verb.TIPPED -> MessageContent.Cash.Action.TIPPED
                else -> MessageContent.Cash.Action.SENT
            },
            receiver = if (cash.hasSingleReceiver()) cash.singleReceiver.value.toByteArray().toList() else null,
            tokenQuarks = cash.totalAmount.quarks,
            multiReceiver = if (cash.hasMultiReceiver()) {
                cash.multiReceiver.itemsList.map {
                    MessageContent.Cash.Payment(
                        receiver = it.receiver.toId(),
                        nativeAmount = it.nativeAmount,
                        tokenQuarks = it.quarks,
                    )
                }
            } else {
                emptyList()
            },
            paymentRequestId = if (cash.hasPaymentRequestId()) cash.paymentRequestId.value.toByteArray().toList() else null,
            paymentReturn = if (cash.hasPaymentReturn()) {
                MessageContent.Cash.PaymentReturn(
                    offer = if (cash.paymentReturn.hasOffer()) MessageContent.Cash.PaymentReturn.Offer else null,
                    returnOf = if (cash.paymentReturn.hasReturnOf()) {
                        MessageContent.Cash.PaymentReturn.ReturnOf(cash.paymentReturn.returnOf.messageId.value)
                    } else {
                        null
                    },
                )
            } else {
                null
            },
        )
        MessagingModel.Content.TypeCase.REPLY -> MessageContent.Reply(
            repliedMessageId = reply.repliedMessageId.value,
            content = reply.contentList.map { it.toMessageContent() },
        )
        MessagingModel.Content.TypeCase.MEDIA -> MessageContent.Media(
            items = media.itemsList.map { it.toMediaItem() },
            // An empty caption is no caption.
            caption = if (media.hasCaption() && media.caption.text.isNotEmpty()) MessageContent.Text(media.caption.text) else null,
        )
        MessagingModel.Content.TypeCase.SYSTEM -> MessageContent.System(
            fallbackText = system.fallbackText,
            event = system.toSystemEvent(),
        )
        MessagingModel.Content.TypeCase.DELETED -> MessageContent.Deleted(
            deletedTs = Instant.fromEpochSeconds(deleted.deletedTs.seconds, deleted.deletedTs.nanos),
            deletedBy = if (deleted.hasDeletedBy()) deleted.deletedBy.toId() else null,
        )
        // Kept as ciphertext here; ChatContentCrypto opens it before it's stored.
        MessagingModel.Content.TypeCase.ENCRYPTED -> MessageContent.Encrypted(
            scheme = encrypted.schemeValue,
            nonce = encrypted.nonce.toByteArray(),
            ciphertext = encrypted.ciphertext.toByteArray(),
        )
        // A widget variant this client doesn't know renders as unsupported rather than dropping.
        MessagingModel.Content.TypeCase.WIDGET -> MessageContent.Widget(
            when (widget.typeCase) {
                MessagingModel.WidgetContent.TypeCase.SHARE_PROFILE ->
                    WidgetContent.ShareProfile(widget.shareProfile.username.value)
                // Only the id travels; the card owns the chat/creator mismatch check.
                MessagingModel.WidgetContent.TypeCase.PAYMENT_REQUEST ->
                    WidgetContent.PaymentRequest(
                        widget.paymentRequest.paymentRequestId.value.toByteArray().toList()
                    )
                else -> WidgetContent.Unsupported
            }
        )
        // A content type added after this build renders as unsupported, not as an empty message.
        else -> MessageContent.Unsupported
    }
}

internal fun com.codeinc.flipcash.gen.blob.v1.Model.Media.toMediaItem(): MediaItem {
    return MediaItem(
        renditions = renditionsList.map { it.toMediaItemRendition() },
    )
}

internal fun com.codeinc.flipcash.gen.blob.v1.Model.Rendition.toMediaItemRendition(): MediaItemRendition {
    return MediaItemRendition(
        role = role.toRole(),
        blobId = BlobId(blobId.value.toByteArray()),
        blob = if (hasBlob()) blob.toBlobMetadata() else null,
    )
}

internal fun com.codeinc.flipcash.gen.blob.v1.Model.Rendition.Role.toRole(): MediaItemRendition.Role {
    return when (this) {
        com.codeinc.flipcash.gen.blob.v1.Model.Rendition.Role.ORIGINAL -> MediaItemRendition.Role.ORIGINAL
        com.codeinc.flipcash.gen.blob.v1.Model.Rendition.Role.DISPLAY -> MediaItemRendition.Role.DISPLAY
        com.codeinc.flipcash.gen.blob.v1.Model.Rendition.Role.THUMBNAIL -> MediaItemRendition.Role.THUMBNAIL
        else -> MediaItemRendition.Role.UNKNOWN
    }
}

internal fun com.codeinc.flipcash.gen.blob.v1.Model.BlobMetadata.toBlobMetadata(): BlobMetadata {
    return BlobMetadata(
        mimeType = mimeType,
        sizeBytes = sizeBytes,
        downloadUrl = downloadUrl.url,
        image = if (hasImage()) image.toImageMetadata() else null,
        // Carried, not dropped: this metadata gets persisted (profile pictures live in
        // `user_profiles`), so without the expiry a stored copy hands Coil a URL that has long
        // since 403'd, with nothing able to tell that it should re-resolve the id first.
        expiresAtMillis = downloadUrl.takeIf { it.hasExpiresAt() }
            ?.expiresAt
            ?.let { it.seconds * 1_000 + it.nanos / 1_000_000 },
    )
}

internal fun com.codeinc.flipcash.gen.blob.v1.Model.ImageMetadata.toImageMetadata(): ImageMetadata {
    return ImageMetadata(
        width = width,
        height = height,
        blurhash = blurhash,
    )
}

internal fun MessagingModel.Message.toChatMessage(): ChatMessage {
    return ChatMessage(
        messageId = messageId.value,
        senderId = if (hasSenderId()) senderId.toId() else null,
        // A notice with no text has nothing to draw. The content goes and the message stays: read
        // pointers, paging and the unread divider anchor on message ids.
        content = contentList.map { it.toMessageContent() }
            .filterNot { it is MessageContent.System && it.fallbackText.isSystemBlank() },
        timestamp = Instant.fromEpochSeconds(ts.seconds, ts.nanos),
        unreadSeq = unreadSeq,
        lastEditedTs = if (hasLastEditedTs()) Instant.fromEpochSeconds(lastEditedTs.seconds, lastEditedTs.nanos) else null,
        eventSequence = eventSequence,
        reactions = if (hasReactions()) reactions.toReactionSummary() else null,
        redacted = redacted,
        clientMessageId = if (hasClientMessageId()) ClientMessageId(clientMessageId.value.toByteArray()) else null,
    )
}

/**
 * A `boost_usd` wire value in whole cents. Rounded, not truncated: 0.29 * 100 is 28.999… in a
 * double.
 */
private fun Double.toUsdCents(): Long = Math.round(this * 100)

internal fun MessagingModel.ReactionSummary.toReactionSummary(): ReactionSummary {
    return ReactionSummary(
        messageId = messageId.value,
        reactions = reactionsList.map { it.toEmojiReaction() },
    )
}

internal fun MessagingModel.EmojiReaction.toEmojiReaction(): EmojiReaction {
    return EmojiReaction(
        emoji = Emoji(emoji.value),
        count = count,
        selfReactor = if (hasSelfReactor()) selfReactor.toReactor() else null,
        sampleReactors = sampleReactorsList.map { it.toReactor() },
        version = version,
        boostCents = boostUsd.toUsdCents(),
    )
}

internal fun MessagingModel.Reactor.toReactor(): Reactor {
    return Reactor(
        userId = userId.toId(),
        reactedAt = Instant.fromEpochSeconds(reactedTs.seconds, reactedTs.nanos),
        version = version,
        boostCents = boostUsd.toUsdCents(),
    )
}

internal fun MessagingModel.ReactionUpdate.toReactionUpdate(): ReactionUpdate {
    return ReactionUpdate(
        messageId = messageId.value,
        emoji = Emoji(emoji.value),
        actor = actor.toId(),
        action = when (action) {
            MessagingModel.ReactionUpdate.Action.ADDED -> ReactionUpdate.Action.ADDED
            MessagingModel.ReactionUpdate.Action.REMOVED -> ReactionUpdate.Action.REMOVED
            MessagingModel.ReactionUpdate.Action.BOOSTED -> ReactionUpdate.Action.BOOSTED
            else -> ReactionUpdate.Action.UNKNOWN
        },
        count = count,
        version = version,
        reactedAt = Instant.fromEpochSeconds(reactedTs.seconds, reactedTs.nanos),
        boostCents = boostUsd.toUsdCents(),
        actorBoostCents = actorBoostUsd.toUsdCents(),
    )
}

internal fun MessagingModel.Event.toChatEvent(): ChatEvent {
    return ChatEvent(
        sequence = sequence,
        count = count,
        ts = Instant.fromEpochSeconds(ts.seconds, ts.nanos),
        mutations = mutationsList.map { it.toChatMutation() },
    )
}

internal fun MessagingModel.Mutation.toChatMutation(): ChatMutation {
    return when (typeCase) {
        MessagingModel.Mutation.TypeCase.MESSAGE_SENT -> ChatMutation.MessageSent(messageSent.toChatMessage())
        MessagingModel.Mutation.TypeCase.MESSAGE_EDITED -> ChatMutation.MessageEdited(messageEdited.toChatMessage())
        MessagingModel.Mutation.TypeCase.MESSAGE_DELETED -> ChatMutation.MessageDeleted(messageDeleted.toChatMessage())
        else -> ChatMutation.MessageSent(MessagingModel.Message.getDefaultInstance().toChatMessage())
    }
}

internal fun MessagingModel.Pointer.toPointer(): MessagePointer {
    return MessagePointer(
        type = type.toPointerType(),
        userId = userId.toId(),
        value = value.value,
        timestamp = Instant.fromEpochSeconds(ts.seconds, ts.nanos),
        unreadSeq = if (hasUnreadSeq()) unreadSeq.value else null,
    )
}

internal fun MessagingModel.Pointer.Type.toPointerType(): PointerType {
    return when (this) {
        MessagingModel.Pointer.Type.SENT -> PointerType.SENT
        MessagingModel.Pointer.Type.DELIVERED -> PointerType.DELIVERED
        MessagingModel.Pointer.Type.READ -> PointerType.READ
        else -> PointerType.UNKNOWN
    }
}

internal fun MessagingModel.IsTypingNotification.toTypingNotification(): TypingNotification {
    return TypingNotification(
        userId = userId.toId(),
        state = state.toTypingState(),
    )
}

internal fun MessagingModel.IsTypingNotification.State.toTypingState(): TypingState {
    return when (this) {
        MessagingModel.IsTypingNotification.State.STARTED_TYPING -> TypingState.STARTED_TYPING
        MessagingModel.IsTypingNotification.State.STILL_TYPING -> TypingState.STILL_TYPING
        MessagingModel.IsTypingNotification.State.STOPPED_TYPING -> TypingState.STOPPED_TYPING
        MessagingModel.IsTypingNotification.State.TYPING_TIMED_OUT -> TypingState.TYPING_TIMED_OUT
        else -> TypingState.UNKNOWN
    }
}

// -- Chat metadata updates --

internal fun ChatModel.MetadataUpdate.toMetadataUpdate(
    metadataMapper: (ChatModel.Metadata) -> ChatMetadata,
): MetadataUpdate {
    return when (kindCase) {
        ChatModel.MetadataUpdate.KindCase.FULL_REFRESH ->
            MetadataUpdate.FullRefresh(metadataMapper(fullRefresh.metadata))
        ChatModel.MetadataUpdate.KindCase.LAST_ACTIVITY_CHANGED ->
            MetadataUpdate.LastActivityChanged(
                Instant.fromEpochSeconds(
                    lastActivityChanged.newLastActivity.seconds,
                    lastActivityChanged.newLastActivity.nanos,
                )
            )
        ChatModel.MetadataUpdate.KindCase.VIEWER_STATE_CHANGED ->
            MetadataUpdate.ViewerStateChanged(viewerStateChanged.viewerState.toViewerState())
        ChatModel.MetadataUpdate.KindCase.TITLE_CHANGED ->
            MetadataUpdate.TitleChanged(titleChanged.newTitle)
        ChatModel.MetadataUpdate.KindCase.DESCRIPTION_CHANGED ->
            MetadataUpdate.DescriptionChanged(descriptionChanged.newDescription)
        ChatModel.MetadataUpdate.KindCase.PROFILE_PICTURE_CHANGED ->
            MetadataUpdate.PictureChanged(profilePictureChanged.newProfilePicture.toMediaItem())
        ChatModel.MetadataUpdate.KindCase.COVER_PICTURE_CHANGED ->
            MetadataUpdate.CoverPictureChanged(coverPictureChanged.newCoverPicture.toMediaItem())
        ChatModel.MetadataUpdate.KindCase.RULES_CHANGED ->
            MetadataUpdate.RulesChanged(rulesChanged.newRules.toChatRules())
        ChatModel.MetadataUpdate.KindCase.PINS_CHANGED -> MetadataUpdate.PinsChanged(
            change = when (pinsChanged.changeCase) {
                ChatModel.MetadataUpdate.PinsChanged.ChangeCase.PINNED ->
                    PinChange.Pinned(pinsChanged.pinned.toPin())
                ChatModel.MetadataUpdate.PinsChanged.ChangeCase.UNPINNED ->
                    PinChange.Unpinned(pinsChanged.unpinned.value)
                else -> null
            },
            summary = pinsChanged.summary.toPinSummary(),
        )
        else -> MetadataUpdate.LastActivityChanged(Instant.fromEpochSeconds(0))
    }
}

// -- Chat type --

internal fun ChatModel.ChatType.toChatType(): ChatType {
    return when (this) {
        ChatModel.ChatType.CONTACT_DM -> ChatType.CONTACT_DM
        ChatModel.ChatType.DM -> ChatType.TIP_DM
        ChatModel.ChatType.GROUP -> ChatType.GROUP
        else -> ChatType.UNKNOWN
    }
}

// -- Chat metadata (simple, no injected mapper) --

internal fun ChatModel.Metadata.toChatMetadata(): ChatMetadata {
    return ChatMetadata(
        chatId = chatId.toChatId(),
        type = type.toChatType(),
        members = membersList.map { it.toChatMember() },
        lastMessage = if (hasLastMessage()) lastMessage.toChatMessage() else null,
        lastActivity = Instant.fromEpochSeconds(lastActivity.seconds, lastActivity.nanos),
        latestEventSequence = latestEventSequence,
        isHidden = isHidden,
        title = title.takeIf { it.isNotEmpty() },
        description = description.takeIf { it.isNotEmpty() },
        picture = if (hasProfilePicture()) profilePicture.toMediaItem() else null,
        coverPicture = if (hasCoverPicture()) coverPicture.toMediaItem() else null,
        rosterSummary = rosterSummary.toRosterSummary(),
        rules = if (hasRules()) rules.toChatRules() else null,
        viewerState = if (hasViewerState()) viewerState.toViewerState() else null,
        creator = if (hasCreator()) creator.toId() else null,
        // Transitional flag (see chat/v1 model.proto doc); ignored behaviourally for now.
        useE2ee = useE2Ee,
        isPrivate = isPrivate,
        inLobby = inLobby,
        holdingsSummary = if (hasHoldingsSummary()) holdingsSummary.toHoldingsSummary() else null,
        pinSummary = if (hasPinSummary()) pinSummary.toPinSummary() else null,
    )
}

// -- Pins --

internal fun ChatModel.Pin.toPin(): Pin = Pin(
    messageId = messageId.value,
    pinnedBy = pinnedBy.toId(),
    pinnedAt = Instant.fromEpochSeconds(pinnedAt.seconds, pinnedAt.nanos),
    message = message.toChatMessage(),
)

internal fun ChatModel.PinSummary.toPinSummary(): PinSummary = PinSummary(
    latest = if (hasLatest()) latest.toPin() else null,
    count = count,
    version = version,
    latestEncoded = if (hasLatest()) latest.toByteArray() else null,
)

internal fun ChatModel.HoldingsSummary.toHoldingsSummary(): HoldingsSummary {
    return HoldingsSummary(
        mint = mint.toMint(),
        quarks = quarks,
        holderCount = holderCount,
        asOf = Instant.fromEpochSeconds(asOf.seconds, asOf.nanos),
    )
}

// -- Viewer state / mute state --

internal fun ChatModel.ViewerState.toViewerState(): ViewerState {
    return ViewerState(
        mute = if (hasSettings() && settings.hasMute()) settings.mute.toMuteState() else null,
        archive = if (hasSettings() && settings.hasArchive()) {
            ArchiveState(
                archivedAt = Instant.fromEpochSeconds(
                    settings.archive.archivedAt.seconds,
                    settings.archive.archivedAt.nanos,
                ),
            )
        } else {
            null
        },
        version = version,
        permissions = if (hasPermissions()) {
            ViewerState.Permissions(
                canEdit = permissions.canEdit,
                canInvite = permissions.canInvite,
                canPin = permissions.canPin,
                moderation = if (permissions.hasModeration()) {
                    ViewerState.ModerationPermissions(
                        canSilence = permissions.moderation.canSilence,
                        canBan = permissions.moderation.canBan,
                    )
                } else {
                    ViewerState.ModerationPermissions()
                },
            )
        } else {
            ViewerState.Permissions()
        },
        restrictions = if (hasRestrictions()) {
            ViewerState.Restrictions(
                silence = if (restrictions.hasSilence()) restrictions.silence.toSilenceState() else null,
            )
        } else {
            null
        },
    )
}

internal fun ChatModel.SilenceState.toSilenceState(): SilenceState {
    return when (durationCase) {
        ChatModel.SilenceState.DurationCase.UNTIL ->
            SilenceState.Until(Instant.fromEpochSeconds(until.seconds, until.nanos))
        ChatModel.SilenceState.DurationCase.FOREVER -> SilenceState.Forever
        // A duration this client does not know is treated as the strictest one the user can see.
        else -> SilenceState.Forever
    }
}

internal fun ChatModel.RestrictedUser.toRestrictedUser(): RestrictedUser = RestrictedUser(
    userProfile = userProfile.toMemberUserProfile(fallbackUserId = userId.toId()),
    silence = if (hasSilence()) silence.toSilenceState() else null,
    ban = if (hasBan()) BanState(Instant.fromEpochSeconds(ban.bannedAt.seconds, ban.bannedAt.nanos)) else null,
)

internal fun ChatModel.MuteState.toMuteState(): MuteState {
    return when (durationCase) {
        ChatModel.MuteState.DurationCase.UNTIL ->
            MuteState.Until(Instant.fromEpochSeconds(until.seconds, until.nanos))
        ChatModel.MuteState.DurationCase.FOREVER -> MuteState.Forever
        else -> MuteState.Forever
    }
}

// -- Chat member --

internal fun ChatModel.Member.toChatMember(): ChatMember {
    return ChatMember(
        userId = userId.toId(),
        // Falls back to the member's own id: the server sets it on the member but
        // usually not again inside the nested profile, and this profile is by
        // definition that member's. Dropping it here leaves callers unable to name
        // the profile that authorizes re-minting the picture's download URL, so the
        // avatar can never recover once the stored URL expires.
        userProfile = userProfile.toMemberUserProfile(fallbackUserId = userId.toId()),
        pointers = pointersList.map { it.toPointer() },
        joinedAt = if (hasJoinedAt()) Instant.fromEpochSeconds(joinedAt.seconds, joinedAt.nanos) else null,
        version = version,
    )
}

private fun com.codeinc.flipcash.gen.profile.v1.Model.UserProfile.toMemberUserProfile(
    fallbackUserId: ID,
): UserProfile {
    return UserProfile(
        displayName = displayName,
        socialAccounts = emptyList(),
        phoneNumber = phoneNumber.value.takeIf { it.isNotEmpty() }?.let { VerifiableContactMethod(it, verified = true) },
        email = emailAddress.value.takeIf { it.isNotEmpty() }?.let {
            VerifiableContactMethod(it, verified = isEmailAddressVerified)
        },
        profilePicture = if (hasProfilePicture()) profilePicture.toMediaItem() else null,
        userId = if (hasUserId()) userId.toId() else fallbackUserId,
        username = if (hasUsername()) username.value else null,
        bio = bio,
        coverPicture = if (hasCoverPicture()) coverPicture.toMediaItem() else null,
    )
}

// -- Chat roster summary --

internal fun ChatModel.RosterSummary.toRosterSummary(): RosterSummary {
    return RosterSummary(
        memberCount = memberCount,
        version = version,
    )
}

// -- Chat roster changes --

/**
 * Maps a wire roster update onto [RosterChange]. A kind-not-set update is dropped rather than
 * defaulted, for the same reason malformed rules are: inventing a join would add a member the
 * server never sent, and inventing a leave would remove one.
 */
internal fun ChatModel.RosterUpdate.toRosterChangeOrNull(
    metadataMapper: (ChatModel.Metadata) -> ChatMetadata = { it.toChatMetadata() },
): RosterChange? {
    return when (kindCase) {
        ChatModel.RosterUpdate.KindCase.MEMBER_JOINED -> RosterChange.MemberJoined(
            member = memberJoined.member.toChatMember(),
            metadata = if (memberJoined.hasMetadata()) metadataMapper(memberJoined.metadata) else null,
            rosterSummary = rosterSummary.toRosterSummary(),
        )

        ChatModel.RosterUpdate.KindCase.MEMBER_LEFT -> RosterChange.MemberLeft(
            userId = memberLeft.userId.toId(),
            rosterSummary = rosterSummary.toRosterSummary(),
        )

        ChatModel.RosterUpdate.KindCase.MEMBERSHIP_CHANGED -> RosterChange.MembershipChanged(
            rosterSummary = rosterSummary.toRosterSummary(),
        )

        else -> null
    }
}

// -- Chat participation rules --

internal fun ChatModel.Rules.toChatRules(): ChatRules {
    return ChatRules(
        listener = listenerList.mapNotNull { it.toRuleRequirementOrNull() },
        speaker = speakerList.map { it.toSpeakerRequirement() },
    )
}

// Malformed (kind-not-set) entries are dropped rather than defaulted: fabricating a requirement
// the server never sent would wrongly gate the chat, and inventing "no requirement" would wrongly
// open it. Both ListenerRules and SpeakerRules mark `kind` as validate.required, so the server
// is not expected to send one, but a client should not crash decoding an older/newer wire shape.
internal fun ChatModel.ListenerRules.toRuleRequirementOrNull(): ChatRuleRequirement? {
    return when (kindCase) {
        ChatModel.ListenerRules.KindCase.MINIMUM_BALANCE -> minimumBalance.toRuleRequirement()
        ChatModel.ListenerRules.KindCase.STAFF -> ChatRuleRequirement.Staff
        else -> null
    }
}

internal fun ChatModel.SpeakerRules.toRuleRequirementOrNull(): ChatRuleRequirement? {
    return when (kindCase) {
        ChatModel.SpeakerRules.KindCase.MINIMUM_BALANCE -> minimumBalance.toRuleRequirement()
        ChatModel.SpeakerRules.KindCase.STAFF -> ChatRuleRequirement.Staff
        ChatModel.SpeakerRules.KindCase.NEVER -> ChatRuleRequirement.Never
        ChatModel.SpeakerRules.KindCase.CREATOR -> ChatRuleRequirement.Creator
        else -> null
    }
}

// Unlike listener rules, an unrecognised speaker rule is kept: RULE_NOT_SET is also what a case from
// a newer contract decodes to, and dropping it would read as "no requirement" and open posting.
internal fun ChatModel.SpeakerRules.toSpeakerRequirement(): ChatRuleRequirement =
    toRuleRequirementOrNull() ?: ChatRuleRequirement.UnsupportedSpeakerRule

internal fun ChatModel.MinimumBalanceRequirement.toRuleRequirement(): ChatRuleRequirement.MinimumBalance {
    return ChatRuleRequirement.MinimumBalance(
        amount = amount.toFiat(),
        mints = mintsList.map { it.toPublicKey() },
    )
}

// -- EventModel.ChatUpdate --

internal fun EventModel.ChatUpdate.toChatUpdate(
    metadataMapper: (ChatModel.Metadata) -> ChatMetadata = { it.toChatMetadata() },
): ChatUpdate {
    return ChatUpdate(
        chatId = chat.toChatId(),
        pointerUpdates = if (hasPointerUpdates()) pointerUpdates.pointersList.map { it.toPointer() } else emptyList(),
        typingNotifications = if (hasIsTypingNotifications()) isTypingNotifications.isTypingNotificationsList.map { it.toTypingNotification() } else emptyList(),
        metadataUpdates = metadataUpdatesList.map { it.toMetadataUpdate(metadataMapper) },
        events = if (hasEvents()) events.eventsList.map { it.toChatEvent() } else emptyList(),
        reactionUpdates = if (hasReactionUpdates()) reactionUpdates.reactionUpdatesList.map { it.toReactionUpdate() } else emptyList(),
        rosterUpdates = if (hasRosterUpdates()) {
            rosterUpdates.rosterUpdatesList.mapNotNull { it.toRosterChangeOrNull(metadataMapper) }
        } else emptyList(),
        lobbyUpdates = if (hasLobbyUpdates()) {
            lobbyUpdates.lobbyUpdatesList.mapNotNull { it.toLobbyUpdateOrNull() }
        } else emptyList(),
        paymentRequestUpdates = if (hasPaymentRequestUpdates()) {
            paymentRequestUpdates.paymentRequestUpdatesList.map { it.toPaymentRequestUpdate() }
        } else emptyList(),
    )
}

// -- Lobby / key envelope --

internal fun ChatModel.KeyEnvelope.toKeyEnvelope(): KeyEnvelope = KeyEnvelope(
    scheme = schemeValue,
    nonce = nonce.toByteArray(),
    ciphertext = ciphertext.toByteArray(),
)

internal fun ChatModel.LobbyMember.toLobbyMember(): LobbyMember = LobbyMember(
    // The server always sets the id on a lobby member's profile.
    userProfile = userProfile.toMemberUserProfile(fallbackUserId = userProfile.userId.toId()),
    publicKey = publicKey.toPublicKey(),
    enteredAt = Instant.fromEpochSeconds(enteredAt.seconds, enteredAt.nanos),
)

/** Null for a lobby update kind this client does not know, so the rest of the batch still applies. */
internal fun ChatModel.LobbyUpdate.toLobbyUpdateOrNull(): LobbyUpdate? {
    return when (kindCase) {
        ChatModel.LobbyUpdate.KindCase.MEMBER_ENTERED -> LobbyUpdate.MemberEntered(memberEntered.member.toLobbyMember())
        ChatModel.LobbyUpdate.KindCase.MEMBER_LEFT -> LobbyUpdate.MemberLeft(memberLeft.userId.toId())
        else -> null
    }
}

// -- EventModel.BlobUpdate --

internal fun EventModel.BlobUpdate.toBlobUpdate(): BlobUpdate {
    return BlobUpdate(
        blobs = blobs.blobsList.mapNotNull { it.toBlobState() },
    )
}

/**
 * Maps a proto blob to its terminal [BlobState], or null while non-terminal. The status alone
 * decides, per the cross-platform `blob_status.json` vectors: READY is final with or without
 * metadata, REJECTED is final with or without a reason, and PENDING/PROCESSING/UNKNOWN (including a
 * status this client doesn't know) collapse to null, so callers keep polling / waiting for the next
 * update.
 */
internal fun com.codeinc.flipcash.gen.blob.v1.Model.Blob.toBlobState(): BlobState? {
    val blobId = BlobId(id.value.toByteArray())
    return when (status.toBlobStatus()) {
        BlobStatus.READY ->
            BlobState.Ready(blobId, if (hasMetadata()) metadata.toBlobMetadata() else null)
        BlobStatus.REJECTED ->
            BlobState.Rejected(blobId, if (hasRejection()) rejection.toBlobRejection() else UNKNOWN_REJECTION)
        BlobStatus.UNKNOWN,
        BlobStatus.PENDING,
        BlobStatus.PROCESSING -> null
    }
}

// A REJECTED blob is terminal even if the server omitted the reason; fall back rather than drop it.
private val UNKNOWN_REJECTION = BlobRejection(
    reason = RejectionReason.UNKNOWN,
    flaggedCategory = ModerationResult.FlaggedCategory.NONE,
)

internal fun com.codeinc.flipcash.gen.blob.v1.Model.UploadPolicy.toUploadPolicy(): UploadPolicy {
    return UploadPolicy(
        version = version.value,
        ttl = ttl.seconds.seconds + ttl.nanos.nanoseconds,
        mimeTypeConstraints = mimeTypeConstraintsList.map { constraint ->
            MimeTypeConstraints(
                mimeTypePattern = constraint.mimeTypePattern,
                maxSizeBytes = constraint.maxSizeBytes,
                image = if (constraint.hasImage()) {
                    ImageConstraints(
                        maxWidth = constraint.image.maxWidth,
                        maxHeight = constraint.image.maxHeight,
                        maxPixels = constraint.image.maxPixels,
                    )
                } else null,
            )
        },
        encrypted = if (hasEncrypted()) {
            EncryptedConstraints(
                maxSizeBytes = encrypted.maxSizeBytes,
                image = if (encrypted.hasImage()) {
                    ImageConstraints(
                        maxWidth = encrypted.image.maxWidth,
                        maxHeight = encrypted.image.maxHeight,
                        maxPixels = encrypted.image.maxPixels,
                    )
                } else null,
            )
        } else null,
    )
}

internal fun com.codeinc.flipcash.gen.blob.v1.Model.UploadTarget.toUploadTarget(): UploadTarget {
    return UploadTarget(
        method = when (method) {
            com.codeinc.flipcash.gen.blob.v1.Model.UploadTarget.Method.PUT -> UploadTarget.Method.PUT
            com.codeinc.flipcash.gen.blob.v1.Model.UploadTarget.Method.POST -> UploadTarget.Method.POST
            else -> UploadTarget.Method.UNKNOWN
        },
        url = url,
        headers = headersMap,
        formFields = formFieldsMap,
        expiresAt = Instant.fromEpochSeconds(expiresAt.seconds, expiresAt.nanos.toLong()),
    )
}

internal fun com.codeinc.flipcash.gen.blob.v1.Model.BlobStatus.toBlobStatus(): BlobStatus {
    return when (this) {
        com.codeinc.flipcash.gen.blob.v1.Model.BlobStatus.BLOB_STATUS_PENDING -> BlobStatus.PENDING
        com.codeinc.flipcash.gen.blob.v1.Model.BlobStatus.BLOB_STATUS_PROCESSING -> BlobStatus.PROCESSING
        com.codeinc.flipcash.gen.blob.v1.Model.BlobStatus.BLOB_STATUS_READY -> BlobStatus.READY
        com.codeinc.flipcash.gen.blob.v1.Model.BlobStatus.BLOB_STATUS_REJECTED -> BlobStatus.REJECTED
        else -> BlobStatus.UNKNOWN
    }
}

internal fun com.codeinc.flipcash.gen.blob.v1.Model.RejectionMetadata.toBlobRejection(): BlobRejection {
    return BlobRejection(
        reason = reason.toRejectionReason(),
        flaggedCategory = flaggedCategory.toFlaggedCategory(),
    )
}

internal fun com.codeinc.flipcash.gen.blob.v1.Model.RejectionReason.toRejectionReason(): RejectionReason {
    return when (this) {
        com.codeinc.flipcash.gen.blob.v1.Model.RejectionReason.REJECTION_REASON_MODERATION -> RejectionReason.MODERATION
        com.codeinc.flipcash.gen.blob.v1.Model.RejectionReason.REJECTION_REASON_UNSUPPORTED_TYPE -> RejectionReason.UNSUPPORTED_TYPE
        com.codeinc.flipcash.gen.blob.v1.Model.RejectionReason.REJECTION_REASON_MISMATCHED_TYPE -> RejectionReason.MISMATCHED_TYPE
        com.codeinc.flipcash.gen.blob.v1.Model.RejectionReason.REJECTION_REASON_TOO_LARGE -> RejectionReason.TOO_LARGE
        com.codeinc.flipcash.gen.blob.v1.Model.RejectionReason.REJECTION_REASON_CORRUPT -> RejectionReason.CORRUPT
        com.codeinc.flipcash.gen.blob.v1.Model.RejectionReason.REJECTION_REASON_INTERNAL -> RejectionReason.INTERNAL
        com.codeinc.flipcash.gen.blob.v1.Model.RejectionReason.REJECTION_REASON_PRIVACY_METADATA -> RejectionReason.PRIVACY_METADATA
        else -> RejectionReason.UNKNOWN
    }
}

internal fun com.codeinc.flipcash.gen.moderation.v1.Model.FlaggedCategory.toFlaggedCategory(): ModerationResult.FlaggedCategory {
    return ModerationResult.FlaggedCategory.entries.firstOrNull { it.name == name }
        ?: ModerationResult.FlaggedCategory.OTHER
}

// A variant this client doesn't know, or one missing the user it names, draws as its fallback text.
private fun MessagingModel.SystemContent.toSystemEvent(): MessageContent.SystemEvent? = when (typeCase) {
    MessagingModel.SystemContent.TypeCase.USER_JOINED -> userJoined
        .takeIf { it.hasUserId() }
        ?.let { joined ->
            MessageContent.SystemEvent.UserJoined(
                userId = joined.userId.toId(),
                // An unset method renders as a plain join, as a direct one does.
                admittedBy = joined.admitted
                    .takeIf { joined.methodCase == MessagingModel.SystemContent.UserJoined.MethodCase.ADMITTED && it.hasAdmittedBy() }
                    ?.admittedBy?.toId(),
                invitedBy = joined.invited
                    .takeIf { joined.methodCase == MessagingModel.SystemContent.UserJoined.MethodCase.INVITED && it.hasInvitedBy() }
                    ?.invitedBy?.toId(),
            )
        }
    else -> null
}

internal fun PaymentRequestModel.PaymentRequestMetadata.toPaymentRequest(): PaymentRequest = PaymentRequest(
    id = paymentRequestId.value.toByteArray().toList(),
    creator = creator.toId(),
    createdAt = Instant.fromEpochSeconds(createdAt.seconds, createdAt.nanos),
    status = status.toDomain(),
    closedAt = if (hasClosedAt()) Instant.fromEpochSeconds(closedAt.seconds, closedAt.nanos) else null,
    version = version,
    kind = when {
        hasGroupChat() -> groupChat.toKind()
        hasDm() -> dm.toKind()
        else -> PaymentRequest.Kind.Unsupported
    },
    payerSummary = if (hasPayerSummary()) payerSummary.toPayerSummary() else null,
)

private fun PaymentRequestModel.PaymentRequestStatus.toDomain(): PaymentRequestStatus = when (this) {
    PaymentRequestModel.PaymentRequestStatus.PAYMENT_REQUEST_STATUS_OPEN -> PaymentRequestStatus.Open
    PaymentRequestModel.PaymentRequestStatus.PAYMENT_REQUEST_STATUS_COMPLETED -> PaymentRequestStatus.Completed
    PaymentRequestModel.PaymentRequestStatus.PAYMENT_REQUEST_STATUS_CLOSED -> PaymentRequestStatus.Closed
    PaymentRequestModel.PaymentRequestStatus.PAYMENT_REQUEST_STATUS_EXPIRED -> PaymentRequestStatus.Expired
    else -> PaymentRequestStatus.Unknown
}

internal fun PaymentRequestModel.PaymentRequestUpdate.toPaymentRequestUpdate(): PaymentRequestUpdate =
    PaymentRequestUpdate(
        paymentRequestId = paymentRequestId.value.toByteArray().toList(),
        kind = when (kindCase) {
            PaymentRequestModel.PaymentRequestUpdate.KindCase.CREATED ->
                PaymentRequestUpdate.Kind.Created(created.toPaymentRequest())
            PaymentRequestModel.PaymentRequestUpdate.KindCase.UPDATES ->
                PaymentRequestUpdate.Kind.Updates(
                    version = updates.version,
                    changes = updates.updatesList.map { it.toChange() },
                )
            else -> PaymentRequestUpdate.Kind.Unknown
        },
    )

// An unknown update kind, or a share or payer update with no payload, maps to Unknown so the store
// refetches rather than applying a partial change.
private fun PaymentRequestModel.PaymentRequestUpdate.Update.toChange(): PaymentRequestUpdate.Change =
    when (kindCase) {
        PaymentRequestModel.PaymentRequestUpdate.Update.KindCase.SHARE_PAYMENT_UPDATE ->
            sharePaymentUpdate.takeIf { it.hasShare() }?.share?.let { share ->
                PaymentRequestUpdate.Change.SharePaid(
                    userId = share.userId.toId(),
                    paid = if (share.hasPaid()) share.paid.toPaidShare() else null,
                )
            } ?: PaymentRequestUpdate.Change.Unknown
        PaymentRequestModel.PaymentRequestUpdate.Update.KindCase.PAYER_UPDATE ->
            payerUpdate.takeIf { it.hasPayer() }?.payer?.let { PaymentRequestUpdate.Change.PayerChanged(it.toPayer()) }
                ?: PaymentRequestUpdate.Change.Unknown
        PaymentRequestModel.PaymentRequestUpdate.Update.KindCase.PAYER_SUMMARY_UPDATE ->
            payerSummaryUpdate.takeIf { it.hasPayerSummary() }?.payerSummary
                ?.let { PaymentRequestUpdate.Change.PayerSummaryChanged(it.toPayerSummary()) }
                ?: PaymentRequestUpdate.Change.Unknown
        PaymentRequestModel.PaymentRequestUpdate.Update.KindCase.STATUS_UPDATE ->
            PaymentRequestUpdate.Change.StatusChanged(
                status = statusUpdate.status.toDomain(),
                closedAt = if (statusUpdate.hasClosedAt()) {
                    Instant.fromEpochSeconds(statusUpdate.closedAt.seconds, statusUpdate.closedAt.nanos)
                } else null,
            )
        else -> PaymentRequestUpdate.Change.Unknown
    }

// A type arm, currency or payment amount the app doesn't know renders the request as unsupported.
private fun PaymentRequestModel.GroupChatPaymentRequest.toKind(): PaymentRequest.Kind = when {
    hasSplit() -> split.toSplit()?.let { PaymentRequest.Kind.GroupSplit(chatId.toChatId(), it) }
    hasCollection() -> collection.toCollection()?.let { PaymentRequest.Kind.GroupCollection(chatId.toChatId(), it) }
    else -> null
} ?: PaymentRequest.Kind.Unsupported

// A DM request is only ever a collection; any other arm, currency or amount renders as unsupported.
private fun PaymentRequestModel.DmPaymentRequest.toKind(): PaymentRequest.Kind = when {
    hasCollection() -> collection.toCollection()?.let { PaymentRequest.Kind.DmCollection(chatId.toChatId(), it) }
    else -> null
} ?: PaymentRequest.Kind.Unsupported

private fun PaymentRequestModel.Split.toSplit(): Split? {
    val currency = CurrencyCode.tryValueOf(currency) ?: return null
    return Split(
        text = paymentRequestText(
            plaintext = plaintext.takeIf { hasPlaintext() },
            encrypted = encrypted.takeIf { hasEncrypted() },
        ),
        currency = currency,
        endsAt = Instant.fromEpochSeconds(endsAt.seconds, endsAt.nanos),
        shares = sharesList.map { share ->
            Share(
                userId = share.userId.toId(),
                amount = shareAmount(share.nativeAmount, currency),
                paid = if (share.hasPaid()) share.paid.toPaidShare() else null,
            )
        },
    )
}

private fun PaymentRequestModel.Collection.toCollection(): PaymentCollection? {
    val currency = CurrencyCode.tryValueOf(currency) ?: return null
    val amount = when (paymentAmountCase) {
        PaymentRequestModel.Collection.PaymentAmountCase.FIXED ->
            CollectionAmount.Fixed(shareAmount(fixed.nativeAmount, currency))
        else -> return null
    }
    return PaymentCollection(
        text = paymentRequestText(
            plaintext = plaintext.takeIf { hasPlaintext() },
            encrypted = encrypted.takeIf { hasEncrypted() },
        ),
        currency = currency,
        // No ends_at: the collection has no deadline and never expires.
        endsAt = if (hasEndsAt()) Instant.fromEpochSeconds(endsAt.seconds, endsAt.nanos) else null,
        amount = amount,
    )
}

// Text is optional on both types: unset means the request has neither title nor description.
private fun paymentRequestText(
    plaintext: PaymentRequestModel.PaymentRequestText?,
    encrypted: PaymentRequestModel.EncryptedPaymentRequestText?,
): PaymentRequestText = when {
    plaintext != null -> PaymentRequestText.Plain(plaintext.title, plaintext.description)
    encrypted != null -> PaymentRequestText.Encrypted(
        scheme = encrypted.schemeValue,
        nonce = encrypted.nonce.toByteArray(),
        ciphertext = encrypted.ciphertext.toByteArray(),
    )
    else -> PaymentRequestText.Plain(title = "", description = "")
}

internal fun PaymentRequestModel.Payer.toPayer(): Payer = Payer(
    userId = userId.toId(),
    amountDueQuarks = nativeQuarks(nativeAmountDue),
    amountPaidQuarks = nativeQuarks(nativeAmountPaid),
    status = when (statusCase) {
        PaymentRequestModel.Payer.StatusCase.UNPAID -> Payer.Status.Unpaid
        PaymentRequestModel.Payer.StatusCase.PAID -> Payer.Status.Paid(paid.toPaidShare())
        else -> Payer.Status.Unknown
    },
)

private fun PaymentRequestModel.PayerSummary.toPayerSummary(): PayerSummary = PayerSummary(
    payerCount = payerCount,
    paidCount = paidCount,
    amountDueQuarks = nativeQuarks(nativeAmountDue),
    amountPaidQuarks = nativeQuarks(nativeAmountPaid),
)

private fun PaymentRequestModel.Paid.toPaidShare(): PaidShare = PaidShare(
    paidAt = Instant.fromEpochSeconds(paidAt.seconds, paidAt.nanos),
    how = when (howCase) {
        PaymentRequestModel.Paid.HowCase.INTENT -> PaidShare.How.Payment
        PaymentRequestModel.Paid.HowCase.MANUAL -> PaidShare.How.Manual
        PaymentRequestModel.Paid.HowCase.CREATOR -> PaidShare.How.Creator
        else -> PaidShare.How.Unknown
    },
)
