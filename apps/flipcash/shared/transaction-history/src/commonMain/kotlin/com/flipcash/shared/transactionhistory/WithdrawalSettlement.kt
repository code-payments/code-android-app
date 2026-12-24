package com.flipcash.shared.transactionhistory

import com.flipcash.app.core.feed.MessageMetadata
import com.flipcash.app.core.feed.MessageState
import com.flipcash.app.core.feed.SwapState

/**
 * Where a withdrawal stands once its swap is taken into account.
 *
 * A withdrawal debits the account before the swap to the destination mint settles, so the outer
 * notification reads completed while the swap is still pending, failed, or unreadable. The feed
 * row and the details screen both read this rather than the outer state, so they cannot disagree.
 */
enum class WithdrawalSettlement { Pending, Failed, Completed, Unknown }

/**
 * The one reading of a withdrawal's settlement, shared by the row and the details screen.
 *
 * - A failed swap fails the entry, and a pending one keeps it pending, whatever the notification
 *   says.
 * - A confirmed swap, or one the server marked `NONE` (nothing to swap), follows the notification.
 * - An unreadable swap is never taken for success: with a completed notification it stays
 *   [WithdrawalSettlement.Unknown]; with a pending one it is still pending.
 * - A legacy withdrawal that never carried swap evidence follows the notification.
 *
 * Success is never inferred from the completed debit alone when the swap is unresolved.
 */
internal fun MessageMetadata.WithdrewCrypto.settlement(state: MessageState): WithdrawalSettlement {
    val outer = when (state) {
        MessageState.PENDING -> WithdrawalSettlement.Pending
        MessageState.COMPLETED -> WithdrawalSettlement.Completed
        MessageState.UNKNOWN -> WithdrawalSettlement.Unknown
    }
    return when (effectiveSwapState) {
        SwapState.FAILED -> WithdrawalSettlement.Failed
        SwapState.PENDING -> WithdrawalSettlement.Pending
        SwapState.UNKNOWN ->
            if (state == MessageState.PENDING) WithdrawalSettlement.Pending else WithdrawalSettlement.Unknown
        SwapState.SUCCEEDED, SwapState.NONE, null -> outer
    }
}

internal fun WithdrawalSettlement.toStatus(): TransactionStatus = when (this) {
    WithdrawalSettlement.Pending -> TransactionStatus.Pending
    WithdrawalSettlement.Failed -> TransactionStatus.Failed
    WithdrawalSettlement.Completed -> TransactionStatus.Completed
    WithdrawalSettlement.Unknown -> TransactionStatus.Unknown
}
