package com.flipcash.services.internal.domain

import com.codeinc.flipcash.gen.activity.v1.Model
import com.codeinc.flipcash.gen.activity.v1.paymentAmountOrNull
import com.codeinc.flipcash.gen.activity.v1.swapMetadataOrNull
import com.codeinc.flipcash.gen.common.v1.Common
import com.codeinc.flipcash.gen.common.v1.mintOrNull
import com.flipcash.libs.currency.math.units
import com.flipcash.services.internal.domain.mapper.Mapper
import com.flipcash.services.internal.extensions.toPublicKey
import com.flipcash.services.internal.network.extensions.asSubstitution
import com.flipcash.services.internal.network.extensions.toId
import com.flipcash.services.internal.network.extensions.toMint
import com.flipcash.services.internal.network.extensions.toPublicKey
import com.flipcash.services.models.ActivityFeedNotification
import com.flipcash.services.models.BoostedReaction
import com.flipcash.services.models.RequestedPayment
import com.flipcash.services.models.ReturnedPayment
import com.flipcash.services.models.NotificationMetadata
import com.flipcash.services.models.chat.Emoji
import com.flipcash.services.internal.network.extensions.toChatId
import com.flipcash.services.models.NotificationState
import com.flipcash.services.models.SwapState
import com.flipcash.services.models.SwappedCryptoMetadata
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.solana.keys.Mint
import kotlin.time.Instant
import java.math.BigDecimal
import javax.inject.Inject

internal class ActivityFeedMessageMapper @Inject constructor(
) : Mapper<Model.Notification, ActivityFeedNotification> {
    override fun map(from: Model.Notification): ActivityFeedNotification {
        return ActivityFeedNotification(
            id = from.id.toId(),
            text = from.localizedText,
            amount = from.paymentAmountOrNull?.let { localFiatOf(it) } ?: from.multiMintAmount(),
            timestamp = Instant.fromEpochSeconds(from.ts.seconds),
            state = when (from.state) {
                Model.NotificationState.NOTIFICATION_STATE_PENDING -> NotificationState.PENDING
                Model.NotificationState.NOTIFICATION_STATE_COMPLETED -> NotificationState.COMPLETED
                Model.NotificationState.NOTIFICATION_STATE_UNKNOWN,
                Model.NotificationState.UNRECOGNIZED,
                null -> NotificationState.UNKNOWN
            },
            metadata = when (from.additionalMetadataCase) {
                Model.Notification.AdditionalMetadataCase.DIRECTLY_SENT_CRYPTO -> {
                    val meta = from.directlySentCrypto
                    NotificationMetadata.DirectlySentCrypto(
                        phoneNumber = if (meta.destinationIdentifierCase ==
                            Model.DirectlySentCryptoNotificationMetadata.DestinationIdentifierCase.PHONE
                        ) meta.phone.value else null,
                        userId = if (meta.destinationIdentifierCase ==
                            Model.DirectlySentCryptoNotificationMetadata.DestinationIdentifierCase.USER_ID
                        ) meta.userId.value.toByteArray().toList() else null,
                        boostedReaction = if (meta.hasBoostedReaction()) meta.boostedReaction.toDomain() else null,
                        requestedPayment = if (meta.hasRequestedPayment()) meta.requestedPayment.toDomain() else null,
                        returnedPayment = if (meta.hasReturnedPayment()) meta.returnedPayment.toDomain() else null,
                    )
                }
                Model.Notification.AdditionalMetadataCase.RECEIVED_CRYPTO -> {
                    val meta = from.receivedCrypto
                    NotificationMetadata.ReceivedCrypto(
                        phoneNumber = if (meta.sourceIdentifierCase ==
                            Model.ReceivedCryptoNotificationMetadata.SourceIdentifierCase.PHONE
                        ) meta.phone.value else null,
                        userId = if (meta.sourceIdentifierCase ==
                            Model.ReceivedCryptoNotificationMetadata.SourceIdentifierCase.USER_ID
                        ) meta.userId.value.toByteArray().toList() else null,
                        boostedReaction = if (meta.hasBoostedReaction()) meta.boostedReaction.toDomain() else null,
                        requestedPayment = if (meta.hasRequestedPayment()) meta.requestedPayment.toDomain() else null,
                        returnedPayment = if (meta.hasReturnedPayment()) meta.returnedPayment.toDomain() else null,
                    )
                }
                Model.Notification.AdditionalMetadataCase.WITHDREW_CRYPTO -> from.withdrewCrypto.toDomain()
                Model.Notification.AdditionalMetadataCase.INDIRECTLY_SENT_CRYPTO -> NotificationMetadata.IndirectlySentCrypto(
                    creator = from.indirectlySentCrypto.vault.value.toByteArray().toPublicKey(),
                    canCancel = from.indirectlySentCrypto.canInitiateCancelAction
                )
                Model.Notification.AdditionalMetadataCase.DEPOSITED_CRYPTO -> NotificationMetadata.DepositedCrypto
                Model.Notification.AdditionalMetadataCase.BOUGHT_CRYPTO -> NotificationMetadata.BoughtToken
                Model.Notification.AdditionalMetadataCase.SOLD_CRYPTO -> NotificationMetadata.SoldToken
                Model.Notification.AdditionalMetadataCase.SWAPPED_CRYPTO -> NotificationMetadata.SwappedCrypto(
                    swap = from.swappedCrypto.toDomain(),
                )
                Model.Notification.AdditionalMetadataCase.ADDITIONALMETADATA_NOT_SET,
                null -> NotificationMetadata.Unknown
            },
            textSubstitutions = from.textSubstitutionsList.mapNotNull { it.asSubstitution() },
        )
    }
}

/**
 * The feed amount for a multi-mint operation.
 *
 * Swaps span two mints, so the server leaves the single-mint `payment_amount` unset and carries the
 * amounts in `additional_metadata` instead (see `activity/v1/model.proto`). The feed shows what the
 * user gave up, so the source (`from`) side is the row's amount — and, just as importantly, its mint,
 * which is what per-token surfaces filter on.
 *
 * A withdrawal that settles through a swap is the same shape: when the server sends no
 * `payment_amount`, the swap's source side is what left the account. A source that is absent, zero or
 * unreadable gives no amount rather than a made-up one.
 */
private fun Model.Notification.multiMintAmount(): LocalFiat? =
    when (additionalMetadataCase) {
        Model.Notification.AdditionalMetadataCase.SWAPPED_CRYPTO -> localFiatOf(swappedCrypto.from)
        Model.Notification.AdditionalMetadataCase.WITHDREW_CRYPTO ->
            withdrewCrypto.swapMetadataOrNull
                ?.takeIf { it.hasFrom() }
                ?.from
                ?.let { source -> runCatching { source.takeIf { it.isUsableSource() }?.let(::localFiatOf) }.getOrNull() }
        else -> null
    }

/**
 * A source amount can stand in for the feed amount only when it has quarks to show and a mint that
 * is either unset (usdf) or a full 32-byte key.
 */
private fun Common.CryptoPaymentAmount.isUsableSource(): Boolean =
    quarks > 0L && hasReadableNativeAmount() && (mintOrNull == null || mint.value.size() == MintKeyBytes)

/**
 * `Fiat(fiat: Double)` truncates `native * multiplier` to a Long: NaN reads as zero, +Inf as
 * `Long.MAX_VALUE` and a negative stays negative, each a fabricated amount. Only a finite,
 * non-negative native amount converts.
 */
private fun Double.isReadableNative(): Boolean = isFinite() && this >= 0.0

private fun Common.CryptoPaymentAmount.hasReadableNativeAmount(): Boolean = nativeAmount.isReadableNative()

/**
 * A withdrawal and the swap behind it. Fee and Amount sent show only when the entry carries the
 * value (Q49), so what the proto actually carried is read here, before any unreadable amount is
 * replaced by a placeholder that would look like a real zero:
 *
 * - the fee is carried when it is set and readable; an explicit zero is carried;
 * - an executed amount that cannot be read is no executed amount, so the row keeps the destination
 *   mint and state but has no payout.
 */
private fun Model.WithdrewCryptoNotificationMetadata.toDomain(): NotificationMetadata.WithdrewCrypto {
    val swap = swapMetadataOrNull
    return NotificationMetadata.WithdrewCrypto(
        swapMetadata = swap?.refusingUnreadableAmounts()?.toDomain(refuseUnreadableExecuted = true),
        // Wire value 0 is "not set", which says nothing; any other value, including one
        // this client does not recognise, is evidence of a state.
        swapState = swapStateValue
            .takeIf { it != 0 }
            ?.let { swapState.toDomain() },
        feeCarried = swap == null || (swap.hasFee() && swap.fee.nativeAmount.isReadableNative()),
    )
}

/**
 * The swap behind a withdrawal, with every unreadable source or fee amount replaced by an empty one
 * before anything is converted: the source by a zero-quark amount (the same shape an empty source
 * already takes), the fee by zero. The destination mint, the state and every readable amount are
 * untouched. An unreadable executed amount is left for [toDomain] to drop. Ordinary swap
 * notifications do not pass through here.
 */
private fun Model.SwappedCryptoNotificationMetadata.refusingUnreadableAmounts(): Model.SwappedCryptoNotificationMetadata {
    val sourceUnreadable = hasFrom() && !from.hasReadableNativeAmount()
    val feeUnreadable = hasFee() && !fee.nativeAmount.isReadableNative()
    if (!sourceUnreadable && !feeUnreadable) return this
    return toBuilder().apply {
        if (sourceUnreadable) from = from.emptied()
        if (feeUnreadable) fee = fee.toBuilder().setNativeAmount(0.0).build()
    }.build()
}

private fun Common.CryptoPaymentAmount.emptied(): Common.CryptoPaymentAmount =
    toBuilder().setQuarks(0L).setNativeAmount(0.0).build()

private const val MintKeyBytes = 32

/**
 * Builds a [LocalFiat] from a proto [Common.CryptoPaymentAmount]: usdf (or no mint) collapses to a
 * plain localized Fiat; any other mint carries its own token amount, mint, and derived rate.
 */
private fun localFiatOf(amount: Common.CryptoPaymentAmount): LocalFiat {
    val currencyCode = CurrencyCode.tryValueOf(amount.currency) ?: CurrencyCode.USD
    val tokenAmount = Fiat(quarks = amount.quarks)
    val nativeAmount = Fiat(fiat = amount.nativeAmount, currencyCode)
    // An empty amount has no rate to derive: quarks-per-unit over zero is infinite and native over
    // zero is NaN, and neither can be persisted. Read it as zero at one-to-one.
    if (amount.quarks <= 0L) {
        return LocalFiat(
            underlyingTokenAmount = tokenAmount,
            mint = Mint.usdf,
            rate = Rate(1.0, currencyCode),
            nativeAmount = nativeAmount,
        )
    }
    // if no mint, or it's usdf, then we can operate as a normal localized Fiat
    return if (amount.mintOrNull == Mint.usdf || amount.mintOrNull == null) {
        LocalFiat(
            usdf = tokenAmount,
            nativeAmount = nativeAmount,
        )
    } else {
        val units = BigDecimal(amount.quarks).units()
        val rate = Rate(
            1f / units.toDouble(),
            currencyCode,
        )
        LocalFiat(
            underlyingTokenAmount = tokenAmount,
            mint = amount.mint.toMint(),
            rate = rate,
            nativeAmount = nativeAmount,
        )
    }
}

private fun Common.FiatPaymentAmount.toFiat(): Fiat {
    val currencyCode = CurrencyCode.tryValueOf(currency) ?: CurrencyCode.USD
    return Fiat(fiat = nativeAmount, currencyCode)
}

/**
 * Maps a proto swap notification to [SwappedCryptoMetadata]. The destination mint is always known;
 * the received amount ([SwappedCryptoMetadata.toAmount]) is only present once the swap has executed
 * (proto `to_amount`), otherwise only the mint (`to_mint`) is carried.
 */
private fun Model.SwappedCryptoNotificationMetadata.toDomain(
    refuseUnreadableExecuted: Boolean = false,
): SwappedCryptoMetadata {
    val executed = toCase == Model.SwappedCryptoNotificationMetadata.ToCase.TO_AMOUNT
    return SwappedCryptoMetadata(
        from = localFiatOf(from),
        toMint = if (executed) {
            toAmount.mint.value.toByteArray().toPublicKey()
        } else {
            toMint.value.toByteArray().toPublicKey()
        },
        toAmount = when {
            !executed -> null
            refuseUnreadableExecuted && !toAmount.hasReadableNativeAmount() -> null
            else -> localFiatOf(toAmount)
        },
        fee = fee.toFiat(),
        swapState = swapState.toDomain(),
    )
}

private fun Model.SwapState.toDomain(): SwapState = when (this) {
    Model.SwapState.SWAP_STATE_PENDING -> SwapState.PENDING
    Model.SwapState.SWAP_STATE_SUCCEEDED -> SwapState.SUCCEEDED
    Model.SwapState.SWAP_STATE_FAILED -> SwapState.FAILED
    Model.SwapState.SWAP_STATE_NONE -> SwapState.NONE
    Model.SwapState.SWAP_STATE_UNKNOWN,
    Model.SwapState.UNRECOGNIZED,
    null -> SwapState.UNKNOWN
}
private fun Model.RequestedPayment.toDomain(): RequestedPayment = RequestedPayment(
    chatId = chatId.toChatId(),
    paymentRequestId = paymentRequestId.value.toByteArray().toList(),
)

private fun Model.BoostedReaction.toDomain(): BoostedReaction = BoostedReaction(
    chatId = chatId.toChatId(),
    messageId = messageId.value,
    emoji = Emoji(emoji.value),
)

private fun Model.ReturnedPayment.toDomain(): ReturnedPayment = ReturnedPayment(
    chatId = chatId.toChatId(),
    messageId = messageId.value,
)
