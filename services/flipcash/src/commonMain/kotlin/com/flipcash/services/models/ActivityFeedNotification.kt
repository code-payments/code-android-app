package com.flipcash.services.models

import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.Emoji
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.solana.keys.PublicKey
import kotlin.time.Instant
import kotlinx.serialization.Serializable

/**
 *  Notification that is displayed in an activity feed
 *
 *  @param id The ID of the notification, which is guaranteed to be consistent for grouped
 *  events. Updates to a notification with the same ID should result in re-ordering
 *  within the activity feed using the latest content.
 *  @param text The localized title text for the notification
 *  @param amount If a payment applies, the amount that was paid
 *  @param timestamp The timestamp of this notification
 *  @param state The state of this notification
 *  @param metadata Additional metadata for this notification specific to the notification
 */
data class ActivityFeedNotification(
    val id: ID,
    val text: String,
    val amount: LocalFiat?,
    val timestamp: Instant,
    val state: NotificationState,
    val metadata: NotificationMetadata?,
    val textSubstitutions: List<Substitution> = emptyList(),
)

/**
 * Determines the mutability of a notification, and whether client should attempt to refetch state.
 */
enum class NotificationState {
    /**
     * ¯\_(ツ)_/¯
     */
    UNKNOWN,

    /**
     * Notification state will change based on some app action in the future
     */
    PENDING,

    /**
     * Notification state will not change
     */
    COMPLETED
}

@Serializable
sealed interface NotificationMetadata {
    @Serializable
    data object Unknown : NotificationMetadata

    @Serializable
    data class DirectlySentCrypto(
        val phoneNumber: String? = null,
        val userId: ID? = null,
        val boostedReaction: BoostedReaction? = null,
        // Mutually exclusive with [boostedReaction] (a oneof on the wire).
        val requestedPayment: RequestedPayment? = null,
        // Same `context` oneof as [boostedReaction] and [requestedPayment], so at most one is set.
        val returnedPayment: ReturnedPayment? = null,
    ) : NotificationMetadata

    /**
     * @param creator The vault of the gift card account that was created for the cash link
     * @param canCancel Whether the cancel action can be initiated by the user
     */
    @Serializable
    data class IndirectlySentCrypto(
        val creator: PublicKey,
        val canCancel: Boolean,
    ) : NotificationMetadata

    @Serializable
    data object DepositedCrypto : NotificationMetadata

    @Serializable
    data class ReceivedCrypto(
        val phoneNumber: String? = null,
        val userId: ID? = null,
        val boostedReaction: BoostedReaction? = null,
        // Mutually exclusive with [boostedReaction] (a oneof on the wire).
        val requestedPayment: RequestedPayment? = null,
        // Same `context` oneof as [boostedReaction] and [requestedPayment], so at most one is set.
        val returnedPayment: ReturnedPayment? = null,
    ) : NotificationMetadata

    /**
     * @param swapMetadata When the withdrawal was executed as a swap, the metadata for that swap.
     * Null for a plain withdrawal.
     * @param swapState The server's deprecated `swap_state`, carried as a fallback for a
     * notification whose [swapMetadata] is missing or unknown. Null when the server sent none
     * (the wire value 0), which is no evidence either way.
     * @param feeCarried Whether the server sent a readable fee for the swap. False when the fee is
     * unset or unreadable, in which case [SwappedCryptoMetadata.fee] is only a placeholder and the
     * fee is not shown. An explicit zero fee is carried. Defaults to true, the reading of a
     * withdrawal persisted before this field existed.
     */
    @Serializable
    data class WithdrewCrypto(
        val swapMetadata: SwappedCryptoMetadata? = null,
        val swapState: SwapState? = null,
        val feeCarried: Boolean = true,
    ) : NotificationMetadata

    // Superseded by [SwappedCrypto] (which models both halves of a swap as one event). Retained so
    // historical bought/sold notifications still map.
    @Serializable
    data object BoughtToken: NotificationMetadata
    @Serializable
    data object SoldToken: NotificationMetadata

    /**
     * A swap between two mints, modeled as a single event. Supersedes [BoughtToken]/[SoldToken].
     */
    @Serializable
    data class SwappedCrypto(
        val swap: SwappedCryptoMetadata,
    ) : NotificationMetadata
}

/**
 * The state of a swap as a whole.
 */
/**
 * Set on a sent/received payment notification when the payment boosted a reaction. A boost that
 * paid one person names them as the notification's counterparty; one that paid both the
 * message's sender and the group's creator names neither, and the notification amount is the
 * whole boost.
 */
@Serializable
data class BoostedReaction(
    val chatId: ChatId,
    val messageId: Long,
    val emoji: Emoji,
)

/**
 * Set on a sent/received payment notification when the payment paid a share of a payment request.
 * On a directly-sent payment the payer paid their share to the request's creator; on a received
 * one a debtor paid their share of the recipient's request.
 */
@Serializable
data class RequestedPayment(
    val chatId: ChatId,
    val paymentRequestId: ID,
)

/**
 * Set on a sent/received payment notification when the payment returned a payment made in a DM.
 * On a directly-sent payment the sender is giving back what the recipient paid them; on a received
 * one the payer returned the recipient's payment. Not kept up to date: [messageId] may since have
 * been deleted.
 */
@Serializable
data class ReturnedPayment(
    val chatId: ChatId,
    val messageId: Long,
)

enum class SwapState {
    UNKNOWN,
    PENDING,
    SUCCEEDED,
    FAILED,
    NONE,
}

/**
 * Details of a crypto swap between two mints.
 *
 * @param from The amount the user gave up in the source mint.
 * @param toMint The destination mint. Always known, even while the swap is pending.
 * @param toAmount The amount received in the destination mint. Null until the swap has executed.
 * @param fee The fee charged for the swap, known upfront regardless of swap state.
 * @param swapState The state of the swap as a whole.
 */
@Serializable
data class SwappedCryptoMetadata(
    val from: LocalFiat,
    val toMint: PublicKey,
    val toAmount: LocalFiat?,
    val fee: Fiat,
    val swapState: SwapState,
)