package com.flipcash.shared.payments.withdrawal

import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.solana.keys.PublicKey
import javax.inject.Inject

/**
 * The check Dollars → More → Withdraw makes immediately before it creates its USDF to USDC swap, so a
 * withdrawal from there and one from the Money flow can't both be listed for the same destination owner.
 *
 * It reads [owner]'s pending swaps through [WithdrawalTransport.pendingSwaps], the read the Money flow's own
 * check uses, so the same entries block, a `NOT_FOUND` is an empty list, and a list that can't be read, or has
 * an entry that can't be told from a withdrawal, fails the check. The first USDF to USDC entry to
 * [destinationOwner] blocks, whatever its amount. `GetPendingSwaps` lists only CREATED swaps, so a withdrawal
 * that is already funded isn't in it and doesn't block.
 *
 * It fails, and the caller must send nothing, when:
 *  - a pending withdrawal to [destinationOwner] is listed ([WithdrawalError.OtherWithdrawalPending]);
 *  - the list can't be read (the read's own error);
 *  - [owner]'s session is over, before or after the read ([WithdrawalError.AccountChanged]). A session that
 *    ended and began again for the same account is over: [WithdrawalTransport.isSignedIn] compares the session,
 *    not the account.
 *
 * It does not retry, wait for the listing to clear, adopt a swap it finds, or fund one. A blocked caller
 * starts over from its own confirmation.
 *
 * Limit: the server documents `GetPendingSwaps` as the swaps pending a client action (ocp_transaction_service.proto,
 * lines 91-93). That is not an atomic reservation and not a complete list of what the server holds for an owner,
 * so this narrows the window between two withdrawals and doesn't close it.
 */
class LegacyWithdrawalGuard @Inject constructor(
    private val transport: WithdrawalTransport,
) {
    suspend fun check(owner: AccountCluster, destinationOwner: PublicKey): Result<Unit> {
        if (!transport.isSignedIn(owner)) return Result.failure(WithdrawalError.AccountChanged())
        val pending = transport.pendingSwaps(owner).getOrElse { return Result.failure(it) }
        if (pending.any { it.withdrawalTo == destinationOwner }) {
            return Result.failure(WithdrawalError.OtherWithdrawalPending())
        }
        if (!transport.isSignedIn(owner)) return Result.failure(WithdrawalError.AccountChanged())
        return Result.success(Unit)
    }
}
