package com.flipcash.app.core.feed

import com.flipcash.services.models.BoostedReaction
import com.flipcash.services.models.RequestedPayment
import com.flipcash.services.models.ReturnedPayment
import com.flipcash.services.models.chat.MediaItem
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Token
import com.getcode.solana.keys.PublicKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Instant

/**
 * A feed entry paired with the token metadata its row needs.
 *
 * [token] is the entry's own token (for a convert, the source side). [toToken] is only set for a
 * convert, which spans two mints and draws both logos; everything else leaves it null.
 */
data class ActivityFeedMessageWithToken(
    val message: ActivityFeedMessage,
    val token: Token?,
    val toToken: Token? = null,
    /**
     * The display name of the group a boost was sent in, from the local chat store; null when the
     * entry isn't a boost, the chat is a DM (stored without a title) or isn't stored at all (never
     * fetched).
     */
    val boostChatName: String? = null,
    /**
     * The display name of the group the entry happened in: the chat a boost was sent in or a
     * request payment paid into, from the local chat store. Null for every other entry, and for a
     * chat that is a DM (stored without a title) or isn't stored at all. Unlike [boostChatName] it
     * covers one-payee boosts and request payments too; the Money tab names its rows by it.
     */
    val chatName: String? = null,
    /** [chatName]'s group picture from the same store; null when the group has none stored. */
    val chatPicture: MediaItem? = null,
)

data class ActivityFeedMessage(
    val id: ID,
    val text: String,
    val amount: LocalFiat?,
    val timestamp: Instant,
    val state: MessageState,
    val metadata: MessageMetadata?,
    // Ordered substitutions for [text]'s indexed placeholders ({0}, {1}, …). Persisted so the
    // title can be resolved live at display time (see TransactionItemMapper), keeping it consistent
    // with the live-resolved counterparty avatar.
    val textSubstitutions: List<MessageSubstitution> = emptyList(),
) {
    val isTransaction: Boolean
        get() = amount != null

    val canCancel: Boolean
        get() {
            metadata ?: return false
            val metadata =
                (metadata as? MessageMetadata.IndirectlySentCrypto) ?: return false
            return metadata.canCancel
        }
}

/**
 * A substitution for an indexed placeholder in [ActivityFeedMessage.text]. The core-domain,
 * persisted mirror of `com.flipcash.services.models.Substitution` (mapped at the persistence
 * boundary, like [MessageMetadata]). [fallback] is the server-provided name; the client prefers
 * a live-resolved name for [UserId] where available.
 */
@Serializable
sealed interface MessageSubstitution {
    val fallback: String

    @Serializable
    data class Phone(
        override val fallback: String,
        val phoneNumber: String,
    ) : MessageSubstitution

    @Serializable
    data class UserId(
        override val fallback: String,
        val userId: ID,
    ) : MessageSubstitution

    companion object {
        /** Deserializes the persisted JSON list; empty (never throws) on null/garbage. */
        fun listFrom(json: String?): List<MessageSubstitution> {
            json ?: return emptyList()
            return try {
                Json.decodeFromString<List<MessageSubstitution>>(json)
            } catch (e: Exception) {
                emptyList()
            }
        }
    }
}

enum class MessageState {
    UNKNOWN,
    PENDING,
    COMPLETED;

    companion object {
        fun from(named: String) = try {
            valueOf(named.uppercase())
        } catch (e: IllegalArgumentException) {
            UNKNOWN
        }
    }
}

@Serializable
sealed interface MessageMetadata {
    @Serializable
    data object Unknown : MessageMetadata

    @Serializable
    data class DirectlySentCrypto(
        val phoneNumber: String? = null,
        val userId: ID? = null,
        // Defaulted so a row persisted before this field existed still decodes (as null).
        val boostedReaction: BoostedReaction? = null,
        // Defaulted like [boostedReaction]. A oneof with it on the wire, so at most one is set.
        val requestedPayment: RequestedPayment? = null,
        // Defaulted like [boostedReaction]; the same oneof on the wire.
        val returnedPayment: ReturnedPayment? = null,
    ) : MessageMetadata

    @Serializable
    data class IndirectlySentCrypto(
        val creator: PublicKey,
        val canCancel: Boolean,
    ) : MessageMetadata

    @Serializable
    data class ReceivedCrypto(
        val phoneNumber: String? = null,
        val userId: ID? = null,
        // Defaulted so a row persisted before this field existed still decodes (as null).
        val boostedReaction: BoostedReaction? = null,
        // Defaulted like [boostedReaction]. A oneof with it on the wire, so at most one is set.
        val requestedPayment: RequestedPayment? = null,
        // Defaulted like [boostedReaction]; the same oneof on the wire.
        val returnedPayment: ReturnedPayment? = null,
    ) : MessageMetadata

    /**
     * @param swapMetadata When the withdrawal was executed as a swap, the metadata for that swap;
     * null for a plain withdrawal.
     * @param swapState The server's deprecated per-withdrawal swap state, kept as a fallback for a
     * notification whose [swapMetadata] is missing or reads [SwapState.UNKNOWN]. Null when the
     * server sent no such state, and defaulted so a row persisted before this field existed still
     * decodes. Read it through [effectiveSwapState], never directly.
     * @param feeCarried Whether the server sent a readable fee for the swap. False when the fee was
     * unset or unreadable, so [SwappedCryptoMetadata.fee] is only a placeholder; an explicit zero
     * fee is carried. Defaulted so a row persisted before this field existed still decodes, as
     * carried.
     */
    @Serializable
    data class WithdrewCrypto(
        val swapMetadata: SwappedCryptoMetadata? = null,
        val swapState: SwapState? = null,
        val feeCarried: Boolean = true,
    ) : MessageMetadata {
        /**
         * What the entry knows about its swap: the swap metadata's own state when it is a known
         * one, else the deprecated state, else [SwapState.UNKNOWN] when swap metadata arrived but
         * could not be read, else null (a legacy withdrawal that never carried a swap).
         */
        val effectiveSwapState: SwapState?
            get() = swapMetadata?.swapState?.takeIf { it != SwapState.UNKNOWN }
                ?: swapState?.takeIf { it != SwapState.UNKNOWN }
                ?: swapMetadata?.let { SwapState.UNKNOWN }
                ?: swapState
    }

    @Serializable
    data object DepositedCrypto : MessageMetadata

    // Superseded by [SwappedCrypto]; retained so historical bought/sold messages still deserialize.
    @Serializable
    data object BoughtToken: MessageMetadata

    @Serializable
    data object SoldToken: MessageMetadata

    /**
     * A swap between two mints, modeled as a single event. Supersedes [BoughtToken]/[SoldToken].
     */
    @Serializable
    data class SwappedCrypto(
        val swap: SwappedCryptoMetadata,
    ): MessageMetadata

    @Serializable
    data class PaidCrypto(
        val poolId: ID,
    ): MessageMetadata

    companion object {
        fun from(named: String?): MessageMetadata? {
            named ?: return null
            return try {
                Json.decodeFromString<MessageMetadata>(named)
            } catch (e: IllegalArgumentException) {
                Unknown
            }
        }
    }
}

/**
 * The state of a swap as a whole. Persisted mirror of `com.flipcash.services.models.SwapState`.
 */
enum class SwapState {
    UNKNOWN,
    PENDING,
    SUCCEEDED,
    FAILED,
    NONE,
}

/**
 * Persisted mirror of `com.flipcash.services.models.SwappedCryptoMetadata`.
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