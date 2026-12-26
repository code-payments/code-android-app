package com.flipcash.shared.payments.withdrawal

import com.getcode.opencode.model.core.errors.GetPendingSwapsError

/**
 * True when [this] is the reason a withdrawal didn't start because another transaction is pending: a listed
 * withdrawal to the same destination owner, or a pending entry the list can't tell from one
 * ([GetPendingSwapsError.Undecodable] from the server read, [WithdrawalTransportError.UnreadablePendingSwap] from
 * the transport's own check of an entry). The person is told to wait for it to finish.
 *
 * A list that can't be fetched (a network error or a timeout) is not this: nothing says a transaction is
 * pending, so those keep their retry copy.
 */
fun Throwable?.blockedByPendingTransaction(): Boolean =
    this is WithdrawalError.OtherWithdrawalPending ||
        this is GetPendingSwapsError.Undecodable ||
        this is WithdrawalTransportError.UnreadablePendingSwap
