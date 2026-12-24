package com.getcode.opencode.model.core.errors

import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.SubmitIntentResponse
import com.getcode.opencode.internal.bidi.grpcStatusCode
import com.getcode.opencode.model.core.errors.SubmitIntentError.Denied
import com.getcode.opencode.model.core.errors.SubmitIntentError.InvalidIntent
import com.getcode.opencode.model.core.errors.SubmitIntentError.Other
import com.getcode.opencode.model.core.errors.SubmitIntentError.Signature
import com.getcode.opencode.model.core.errors.SubmitIntentError.StaleState
import com.getcode.opencode.model.core.errors.SubmitIntentError.Unrecognized
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.opencode.model.transactions.TransactionMetadata
import com.getcode.utils.CodeServerError
import com.getcode.utils.ConditionallyNotifiable
import com.getcode.utils.NotifiableError
import com.getcode.utils.UnreportedError
import java.util.concurrent.TimeoutException
import kotlin.reflect.KClass

sealed class CodeAccountCheckError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    class NotFound : CodeAccountCheckError("Not found")
    class UnlockedTimelockAccount : CodeAccountCheckError("Unlocked timelock account"), NotifiableError
    class Unrecognized : CodeAccountCheckError("Unrecognized"), NotifiableError
    data class Other(override val cause: Throwable? = null) : CodeAccountCheckError(message = cause?.message, cause = cause), NotifiableError
}

sealed class GetAccountsError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    class NotFound : GetAccountsError("Not found")
    class Unrecognized : GetAccountsError("Unrecognized"), NotifiableError
    data class Other(override val cause: Throwable? = null) : GetAccountsError(message = cause?.message, cause = cause), NotifiableError
}

sealed class LinkAccountsError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    /**
     * The action has been denied (eg. owner account not phone verified)
     */
    class Denied : LinkAccountsError("Denied")

    /**
     * An account being linked is not valid
     */
    class InvalidAccount : LinkAccountsError("Invalid account"), NotifiableError
    class Unrecognized : LinkAccountsError("Unrecognized"), NotifiableError
    data class Other(override val cause: Throwable? = null) : LinkAccountsError(message = cause?.message, cause = cause), NotifiableError
}

sealed class GetRatesError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    /**
     * No currency data is available for the requested timestamp.
     */
    class MissingData : GetRatesError("Missing data")
    class Unrecognized : GetRatesError("Unrecognized"), NotifiableError
    data class Other(override val cause: Throwable? = null) : GetRatesError(message = cause?.message, cause = cause), NotifiableError
}

sealed class GetBalancesError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    class Denied : GetBalancesError("Denied")
    class Unrecognized : GetBalancesError("Unrecognized"), NotifiableError
    data class Other(override val cause: Throwable? = null) : GetBalancesError(message = cause?.message, cause = cause), NotifiableError
}

sealed class GetMintsError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    class NotFound : GetMintsError("Not found")
    class Unrecognized : GetMintsError("Unrecognized"), NotifiableError
    data class Other(override val cause: Throwable? = null) : GetMintsError(message = cause?.message, cause = cause), NotifiableError
}

sealed class GetHistoricalMintDataError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    class NotFound : GetHistoricalMintDataError("Not found")
    class Unrecognized : GetHistoricalMintDataError("Unrecognized"), NotifiableError
    class MissingData : GetHistoricalMintDataError("Missing data")
    data class Other(override val cause: Throwable? = null) : GetHistoricalMintDataError(message = cause?.message, cause = cause), NotifiableError
}

sealed class OpenMessageStreamError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    data class Other(override val cause: Throwable? = null) : OpenMessageStreamError(message = cause?.message, cause = cause), NotifiableError
}

sealed class PollMessagesError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    data class Other(override val cause: Throwable? = null) : PollMessagesError(message = cause?.message, cause = cause), NotifiableError
}

sealed class AckMessagesError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    class Unrecognized : AckMessagesError("Unrecognized"), NotifiableError
    data class Other(override val cause: Throwable? = null) : AckMessagesError(message = cause?.message, cause = cause), NotifiableError
}

sealed class SendMessageError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    class NoActiveStream : SendMessageError("No active stream")
    class Unrecognized : SendMessageError("Unrecognized"), NotifiableError
    data class Other(override val cause: Throwable? = null) : SendMessageError(message = cause?.message, cause = cause), NotifiableError
}

sealed class SubmitIntentError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    data class InvalidIntent(private val reasons: List<String>) :
        SubmitIntentError(message = reasons.joinToString()), ConditionallyNotifiable {
        val isPaymentNoOp: Boolean
            get() = reasons.any { it.contains("payment is a no-op") }

        val isExpected: Boolean
            get() = isPaymentNoOp

        override val isNotifiable: Boolean
            get() = !isExpected
    }

    data class Signature(private val details: List<String> = emptyList()) :
        SubmitIntentError(message = buildString {
            append("Signature error")
            if (details.isNotEmpty()) append(": ${details.joinToString()}")
        }), NotifiableError
    data class StaleState(private val reasons: List<String>) :
        SubmitIntentError(message = reasons.joinToString()), ConditionallyNotifiable {
        val isRaceCondition: Boolean
            get() = reasons.any { it.startsWith("race detected:") }
        val isGiftCardAlreadyClaimed: Boolean
            get() = reasons.any { it.contains("gift card balance has already been claimed") }
        val isGiftCardExpired: Boolean
            get() = reasons.any { it.contains("gift card is expired") }
        val isPoolAlreadyDistributed: Boolean
            get() = reasons.any { it.contains("pool balance has already been distributed") }
        val isIntentAlreadyExists: Boolean
            get() = reasons.any { it.contains("intent already exists") }
        val isAccountAlreadyOpened: Boolean
            get() = reasons.any { it.contains("account is already opened") }

        val isExpected: Boolean
            get() = isRaceCondition
                || isGiftCardAlreadyClaimed
                || isGiftCardExpired
                || isPoolAlreadyDistributed
                || isIntentAlreadyExists
                || isAccountAlreadyOpened

        override val isNotifiable: Boolean
            get() = !isExpected
    }

    data class Denied(private val reasons: List<String>) :
        SubmitIntentError(message = reasons.joinToString()) {
        val isUnexpectedOwnerAccount: Boolean
            get() = reasons.any { it.contains("unexpected owner account") }
    }

    class Unrecognized : SubmitIntentError("Unrecognized"), NotifiableError

    /** The caller withdrew its permission before the signatures were sent, so the intent moved nothing. */
    class Withheld : SubmitIntentError("Withheld by the caller before signing"), UnreportedError
    data class Other(override val cause: Throwable? = null) : SubmitIntentError(message = cause?.message, cause = cause), NotifiableError

    companion object {
        fun typed(proto: SubmitIntentResponse.Error): SubmitIntentError {
            val reasonStrings = proto.errorDetailsList.mapNotNull {
                when (it.typeCase) {
                    OcpTransactionService.ErrorDetails.TypeCase.REASON_STRING ->
                        it.reasonString.reason.takeIf { reason -> reason.isNotEmpty() }

                    else -> null
                }
            }
            return when (proto.code) {
                SubmitIntentResponse.Error.Code.DENIED -> {
                    val reasons = proto.errorDetailsList.mapNotNull {
                        if (!it.hasDenied()) return@mapNotNull null
                        it.denied.reason
                    }

                    Denied(reasons)
                }

                SubmitIntentResponse.Error.Code.INVALID_INTENT -> InvalidIntent(reasonStrings)
                SubmitIntentResponse.Error.Code.SIGNATURE_ERROR -> {
                    val details = proto.errorDetailsList.mapNotNull {
                        when (it.typeCase) {
                            OcpTransactionService.ErrorDetails.TypeCase.REASON_STRING ->
                                it.reasonString.reason.takeIf { reason -> reason.isNotEmpty() }
                            OcpTransactionService.ErrorDetails.TypeCase.INVALID_SIGNATURE ->
                                "action=${it.invalidSignature.actionId}"
                            else -> null
                        }
                    }
                    Signature(details)
                }
                SubmitIntentResponse.Error.Code.STALE_STATE -> StaleState(reasonStrings)
                SubmitIntentResponse.Error.Code.UNRECOGNIZED -> Unrecognized()
                else -> return Other(cause = Exception("Unknown error code: ${proto.code}"))
            }
        }
    }
}

/**
 * True when a submission ended without the server's answer, so the intent may or may not have
 * landed: its stream timed out, or the connection failed with a gRPC status. A refusal the server
 * sends on the stream arrives as a typed [SubmitIntentError] and is not counted.
 */
fun Throwable.isUnansweredSubmission(): Boolean {
    val failure = if (this is SubmitIntentError.Other) cause ?: return false else this
    return failure is TimeoutException || failure.grpcStatusCode() != null
}

sealed class GetIntentMetadataError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    class NotFound : GetIntentMetadataError("Not found")
    class Denied : GetIntentMetadataError("Denied")
    class Timeout : GetIntentMetadataError("Never received the desired metadata")
    class UnexpectedType(
        expected: KClass<out TransactionMetadata>,
        actual: KClass<out TransactionMetadata>,
    ) : GetIntentMetadataError("Expected ${expected.label()} metadata but received ${actual.label()}"), NotifiableError
    class Unrecognized : GetIntentMetadataError("Unrecognized"), NotifiableError
    data class Other(override val cause: Throwable? = null) : GetIntentMetadataError(message = cause?.message, cause = cause), NotifiableError
}

// R8 renames these classes in release builds, so the error message spells them out.
private fun KClass<out TransactionMetadata>.label(): String = when (this) {
    TransactionMetadata.OpenAccount::class -> "OpenAccount"
    TransactionMetadata.PublicPayment::class -> "PublicPayment"
    TransactionMetadata.SendPublicPayment::class -> "SendPublicPayment"
    TransactionMetadata.SendPublicMultiPayment::class -> "SendPublicMultiPayment"
    TransactionMetadata.ReceivePublicPayment::class -> "ReceivePublicPayment"
    TransactionMetadata.PublicDistribution::class -> "PublicDistribution"
    TransactionMetadata.Unknown::class -> "Unknown"
    else -> "TransactionMetadata"
}

sealed class GetLimitsError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    class Unrecognized : GetLimitsError("Unrecognized"), NotifiableError
    data class Other(override val cause: Throwable? = null) : GetLimitsError(message = cause?.message, cause = cause), NotifiableError
}

sealed class WithdrawalAvailabilityError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    data class Other(override val cause: Throwable? = null) : WithdrawalAvailabilityError(message = cause?.message, cause = cause), NotifiableError
}

sealed class VoidGiftCardError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    class Denied: VoidGiftCardError("Denied")
    class NotFound: VoidGiftCardError("Not found")
    class AlreadyClaimed: VoidGiftCardError("Already claimed")
    class Unrecognized: VoidGiftCardError("Unrecognized"), NotifiableError
    data class Other(override val cause: Throwable? = null) : VoidGiftCardError(message = cause?.message, cause = cause), NotifiableError
}

sealed class GetSwapError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    class Denied: GetSwapError("Denied")
    class NotFound: GetSwapError("Not found")
    class Unrecognized: GetSwapError("Unrecognized"), NotifiableError
    data class Other(override val cause: Throwable? = null) : GetSwapError(message = cause?.message, cause = cause), NotifiableError
}

sealed class GetPendingSwapsError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    class NotFound: GetPendingSwapsError("Not found")
    class Unrecognized: GetPendingSwapsError("Unrecognized"), NotifiableError
    /** An entry of the list could not be decoded, so what it was is unknown (see [com.getcode.opencode.repositories.SwapRepository.getEveryPendingSwap]). */
    class Undecodable(val undecoded: Int): GetPendingSwapsError("$undecoded pending swap(s) could not be decoded"), NotifiableError
    data class Other(override val cause: Throwable? = null) : GetPendingSwapsError(message = cause?.message, cause = cause), NotifiableError
}

sealed class SwapError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    data class Denied(private val reasons: List<String>) : SwapError(message = reasons.joinToString()) {
        val amountTooLowForFee = reasons.contains("swap would not generate a sell fee")
    }
    class Signature : SwapError(), NotifiableError
    class Unrecognized : SwapError("Unrecognized"), NotifiableError
    class InvalidSwap(reasons: List<String>): SwapError(message = reasons.joinToString()), NotifiableError {
        val insufficientBalance = reasons.contains("insufficient balance")
    }
    class TransactionFailed(reasons: List<String>): SwapError(message = reasons.joinToString()), NotifiableError

    /**
     * Poller exhausted all attempts without reaching the target state.
     * An expected outcome (slow finalization / backend delay), not an app defect —
     * deliberately NOT a NotifiableError so it is not reported to Bugsnag.
     */
    class Timeout : SwapError(message = "Polling timed out")

    /**
     * Backend moved the swap to a terminal non-target state (FAILED / CANCELLED).
     * An expected backend-driven outcome, not an app defect —
     * deliberately NOT a NotifiableError so it is not reported to Bugsnag.
     */
    class Terminal(val state: SwapState) : SwapError(message = "Swap reached terminal state: $state")

    /**
     * The backend reported [SwapState.UNKNOWN] while polling. Unlike [Other] this says nothing
     * about the swap's outcome, so callers treat it like a [Timeout] (keep waiting), never as a failure.
     */
    class UnknownState : SwapError(message = "Swap is in an unknown state"), NotifiableError

    /**
     * GetSwap will never succeed for this owner: the swap belongs to another owner (DENIED) or the
     * request failed authentication (UNAUTHENTICATED / PERMISSION_DENIED). Permanent, so the poller
     * stops instead of spending its attempt budget. Unexpected for a swap this client just created,
     * hence notifiable. [cause] is deliberately not carried: a wrapped gRPC status would make the
     * error reporter drop it as an ignorable status.
     */
    class AccessDenied(val swapId: String, val reason: String) :
        SwapError(message = "Access denied polling swap $swapId: $reason"), NotifiableError

    data class Other(override val cause: Throwable? = null) : SwapError(message = cause?.message, cause = cause), NotifiableError

    companion object {
        fun typed(proto: OcpTransactionService.StatefulSwapResponse.Error): SwapError {
            val reasonStrings = proto.errorDetailsList.mapNotNull {
                when (it.typeCase) {
                    OcpTransactionService.ErrorDetails.TypeCase.REASON_STRING ->
                        it.reasonString.reason.takeIf { reason -> reason.isNotEmpty() }

                    else -> null
                }
            }

            return when (proto.code) {
                OcpTransactionService.StatefulSwapResponse.Error.Code.DENIED -> {
                    val reasons = proto.errorDetailsList.mapNotNull {
                        if (!it.hasDenied()) return@mapNotNull null
                        it.denied.reason
                    }

                    Denied(reasons)
                }

                OcpTransactionService.StatefulSwapResponse.Error.Code.SIGNATURE_ERROR -> Signature()
                OcpTransactionService.StatefulSwapResponse.Error.Code.UNRECOGNIZED -> Unrecognized()
                OcpTransactionService.StatefulSwapResponse.Error.Code.INVALID_SWAP -> InvalidSwap(reasonStrings)
            }
        }

        fun typed(proto: OcpTransactionService.StatelessSwapResponse.Error): SwapError {
            val reasonStrings = proto.errorDetailsList.mapNotNull {
                when (it.typeCase) {
                    OcpTransactionService.ErrorDetails.TypeCase.REASON_STRING ->
                        it.reasonString.reason.takeIf { reason -> reason.isNotEmpty() }
                    else -> null
                }
            }

            return when (proto.code) {
                OcpTransactionService.StatelessSwapResponse.Error.Code.DENIED -> {
                    val reasons = proto.errorDetailsList.mapNotNull {
                        if (!it.hasDenied()) return@mapNotNull null
                        it.denied.reason
                    }
                    Denied(reasons)
                }
                OcpTransactionService.StatelessSwapResponse.Error.Code.SIGNATURE_ERROR -> Signature()
                OcpTransactionService.StatelessSwapResponse.Error.Code.INVALID_SWAP -> InvalidSwap(reasonStrings)
                OcpTransactionService.StatelessSwapResponse.Error.Code.TRANSACTION_FAILED -> TransactionFailed(reasonStrings)
                OcpTransactionService.StatelessSwapResponse.Error.Code.UNRECOGNIZED -> Unrecognized()
            }
        }
    }
}

sealed class CheckTokenAvailabilityError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    class Unavailable: CheckTokenAvailabilityError("Unavailable")
    class Unrecognized: CheckTokenAvailabilityError("Unrecognized"), NotifiableError
    data class Other(override val cause: Throwable? = null) : CheckTokenAvailabilityError(message = cause?.message, cause = cause), NotifiableError
}

sealed class LaunchTokenError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    class Denied: LaunchTokenError("Denied")
    class Exists: LaunchTokenError("Token Already Exists")
    class InvalidIcon: LaunchTokenError("Invalid icon")
    class Unrecognized: LaunchTokenError("Unrecognized"), NotifiableError
    data class Other(override val cause: Throwable? = null) : LaunchTokenError(message = cause?.message, cause = cause), NotifiableError
}

sealed class UpdateIconError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    class NotFound: UpdateIconError("Not found")
    class Denied: UpdateIconError("Denied")
    class InvalidIcon: UpdateIconError("Invalid icon")
    class Unrecognized: UpdateIconError("Unrecognized"), NotifiableError
    data class Other(override val cause: Throwable? = null) : UpdateIconError(message = cause?.message, cause = cause), NotifiableError

}

sealed class UpdateMetadataError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    class NotFound: UpdateMetadataError("Not found")
    class Denied: UpdateMetadataError("Denied")
    class Unrecognized: UpdateMetadataError("Unrecognized"), NotifiableError
    data class Other(override val cause: Throwable? = null) : UpdateMetadataError(message = cause?.message, cause = cause), NotifiableError
}

sealed class DiscoverTokensError(
    override val message: String? = null,
    override val cause: Throwable? = null
) : CodeServerError(message, cause) {
    class NotFound: DiscoverTokensError("Not found")
    class Unrecognized: DiscoverTokensError("Unrecognized"), NotifiableError
    data class Other(override val cause: Throwable? = null) : DiscoverTokensError(message = cause?.message, cause = cause), NotifiableError
}

sealed class ComputeVerifiedFiatError(
    override val message: String? = null,
    override val cause: Throwable? = null,
) : CodeServerError(message, cause) {
    class StaleRate : ComputeVerifiedFiatError("Reserve state unavailable or stale")
    data class ComputationFailed(override val cause: Throwable? = null) :
        ComputeVerifiedFiatError(message = cause?.message, cause = cause)
    class AmountBelowMinimum : ComputeVerifiedFiatError("Amount is too small to transfer")
}
