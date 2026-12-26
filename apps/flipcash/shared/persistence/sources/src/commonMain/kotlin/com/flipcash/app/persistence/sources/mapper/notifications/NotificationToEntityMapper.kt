package com.flipcash.app.persistence.sources.mapper.notifications

import com.flipcash.app.core.feed.MessageMetadata
import com.flipcash.app.core.feed.MessageSubstitution
import com.flipcash.app.core.feed.SwapState as MessageSwapState
import com.flipcash.app.core.feed.SwappedCryptoMetadata as MessageSwappedCryptoMetadata
import com.flipcash.app.persistence.entities.MessageEntity
import com.flipcash.services.models.ActivityFeedNotification
import com.flipcash.services.models.NotificationMetadata
import com.flipcash.services.models.Substitution
import com.flipcash.services.models.SwapState as ServiceSwapState
import com.flipcash.services.models.SwappedCryptoMetadata as ServiceSwappedCryptoMetadata
import com.getcode.opencode.mapper.Mapper
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import com.getcode.utils.base58
import kotlinx.serialization.json.Json
import javax.inject.Inject

class NotificationToEntityMapper @Inject constructor(
    private val singleMapper: SingleNotificationToEntityMapper
) : Mapper<List<ActivityFeedNotification>, List<MessageEntity>> {
    override fun map(from: List<ActivityFeedNotification>): List<MessageEntity> {
        return from.map { singleMapper.map(it) }
    }
}

class SingleNotificationToEntityMapper @Inject constructor(
    private val metadataMapper: MetadataMapper
) :
    Mapper<ActivityFeedNotification, MessageEntity> {
    override fun map(from: ActivityFeedNotification): MessageEntity {

        val (usdc, native, currency, fx, mint) = from.amount?.let { amount ->
            AmountHolder(
                usdc = amount.underlyingTokenAmount.quarks,
                native = amount.nativeAmount.quarks,
                currency = amount.nativeAmount.currencyCode.name,
                fx = amount.rate.fx,
                mint = amount.mint
            )
        } ?: AmountHolder()

        return MessageEntity(
            idBase58 = from.id.base58,
            // Persist the raw template + the substitutions; the title is resolved live at display.
            text = from.text,
            timestamp = from.timestamp.toEpochMilliseconds(),
            state = from.state.name,
            metadata = metadataMapper.map(from.metadata)?.let { Json.encodeToString(it) },
            textSubstitutions = from.textSubstitutions
                .map { it.toMessageSubstitution() }
                .takeIf { it.isNotEmpty() }
                ?.let { Json.encodeToString(it) },
            // financials
            amountUsdc = usdc,
            amountNative = native,
            nativeCurrency = currency,
            rate = fx,
            mintBase58 = mint?.base58()
        )
    }

    private fun Substitution.toMessageSubstitution(): MessageSubstitution = when (this) {
        is Substitution.Phone -> MessageSubstitution.Phone(fallback, phoneNumber)
        is Substitution.UserId -> MessageSubstitution.UserId(fallback, userId)
    }
}

class MetadataMapper @Inject constructor(): Mapper<NotificationMetadata?, MessageMetadata?> {
    override fun map(from: NotificationMetadata?): MessageMetadata? {
        from ?: return null
        return when (from) {
            is NotificationMetadata.DirectlySentCrypto -> MessageMetadata.DirectlySentCrypto(from.phoneNumber, from.userId, from.boostedReaction, from.requestedPayment, from.returnedPayment)
            is NotificationMetadata.ReceivedCrypto -> MessageMetadata.ReceivedCrypto(from.phoneNumber, from.userId, from.boostedReaction, from.requestedPayment, from.returnedPayment)
            is NotificationMetadata.IndirectlySentCrypto -> MessageMetadata.IndirectlySentCrypto(from.creator, from.canCancel)
            NotificationMetadata.Unknown -> MessageMetadata.Unknown
            is NotificationMetadata.WithdrewCrypto -> MessageMetadata.WithdrewCrypto(
                from.swapMetadata?.toMessage(),
                from.swapState?.toMessage(),
                from.feeCarried,
            )
            NotificationMetadata.DepositedCrypto -> MessageMetadata.DepositedCrypto
            NotificationMetadata.BoughtToken -> MessageMetadata.BoughtToken
            NotificationMetadata.SoldToken -> MessageMetadata.SoldToken
            is NotificationMetadata.SwappedCrypto -> MessageMetadata.SwappedCrypto(from.swap.toMessage())
        }
    }

    /** Translates the service swap model to its persisted app-core mirror (shared payload types copy across). */
    private fun ServiceSwappedCryptoMetadata.toMessage(): MessageSwappedCryptoMetadata =
        MessageSwappedCryptoMetadata(
            from = from,
            toMint = toMint,
            toAmount = toAmount,
            fee = fee,
            swapState = swapState.toMessage(),
        )

    private fun ServiceSwapState.toMessage(): MessageSwapState = when (this) {
        ServiceSwapState.UNKNOWN -> MessageSwapState.UNKNOWN
        ServiceSwapState.PENDING -> MessageSwapState.PENDING
        ServiceSwapState.SUCCEEDED -> MessageSwapState.SUCCEEDED
        ServiceSwapState.FAILED -> MessageSwapState.FAILED
        ServiceSwapState.NONE -> MessageSwapState.NONE
    }
}

private data class AmountHolder(
    val usdc: Long? = null,
    val native: Long? = null,
    val currency: String? = null,
    val fx: Double? = null,
    val mint: Mint? = null,
)